package com.voicecontrol.app.audio

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.*
import android.media.audiofx.*
import android.os.Build
import android.os.IBinder
import android.widget.Toast
import com.k2fsa.sherpa.onnx.*
import com.voicecontrol.app.accessibility.ActionResult
import com.voicecontrol.app.data.*
import com.voicecontrol.app.nlu.Tier1FastRouter
import com.voicecontrol.app.ui.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import javax.inject.Inject
import kotlin.math.sqrt

@AndroidEntryPoint
class VoiceForegroundService : Service() {

    @Inject lateinit var prefsRepo: UserPreferencesRepo
    @Inject lateinit var modelStorage: ModelStorageManager
    @Inject lateinit var tier1Router: Tier1FastRouter
    @Inject lateinit var tts: TtsFeedbackManager
    @Inject lateinit var serviceState: VoiceServiceState

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var audioJob: Job? = null
    private var configWatchJob: Job? = null

    private var audioRecord: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var autoGainControl: AutomaticGainControl? = null
    private var toneGenerator: ToneGenerator? = null

    private var keywordSpotter: KeywordSpotter? = null
    private var kwsStream: OnlineStream? = null
    private var recognizer: OnlineRecognizer? = null
    private var sttStream: OnlineStream? = null

    private val engineLock = Any()

    private enum class ListenMode { WAITING_FOR_WAKE_WORD, LISTENING_FOR_COMMAND, AWAITING_CONFIRMATION }

    @Volatile private var mode = ListenMode.WAITING_FOR_WAKE_WORD
    @Volatile private var modeStartedAtMs = 0L
    @Volatile private var ignoreAudioUntilMs = 0L
    @Volatile private var heardVoiceInCommand = false
    @Volatile private var pendingConfirmCommand: String? = null
    @Volatile private var activeWakeName = ""
    @Volatile private var activeOutputMode = OutputMode.BOTH
    @Volatile private var isOneShotSession = false

    companion object {
        const val ACTION_START = "com.voicecontrol.app.action.START_VOICE"
        const val ACTION_LISTEN_ONCE = "com.voicecontrol.app.action.LISTEN_ONCE"
        const val ACTION_STOP = "com.voicecontrol.app.action.STOP_VOICE"
        private const val CHANNEL_ID = "voice_control_channel"
        private const val NOTIFICATION_ID = 1001
        private const val SAMPLE_RATE = 16000
        private const val COMMAND_TIMEOUT_MS = 6500L
        private const val CONFIRM_TIMEOUT_MS = 6000L
        private const val NOISE_GATE_RMS = 0.012f
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        if (action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            serviceState.setStatus("Microphone permission required")
            serviceState.setRunning(false)
            stopSelf()
            return START_NOT_STICKY
        }

        createNotificationChannel()
        val notification = buildNotification("Starting offline voice engine...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (audioJob?.isActive == true) {
            if (action == ACTION_LISTEN_ONCE) enterCommandMode()
            return START_STICKY
        }

        tts.initialize()
        serviceState.setRunning(true)
        startVoicePipeline(forceOneShot = (action == ACTION_LISTEN_ONCE))
        return START_STICKY
    }

    private fun startVoicePipeline(forceOneShot: Boolean) {
        audioJob = serviceScope.launch {
            try {
                serviceState.setStatus("Loading offline models...")
                val initialConfig = prefsRepo.assistantConfig.first()
                activeWakeName = initialConfig.name.ifBlank { "hey atlas" }
                activeOutputMode = initialConfig.outputMode
                isOneShotSession = forceOneShot || initialConfig.triggerMode == ListenTriggerMode.ON_DEMAND

                initEngines(activeWakeName, initialConfig.wakeThreshold, loadWakeWord = !isOneShotSession)
                watchConfigChanges()

                if (isOneShotSession) {
                    enterCommandMode()
                } else {
                    mode = ListenMode.WAITING_FOR_WAKE_WORD
                    serviceState.setStatus("Listening for \"$activeWakeName\"")
                    updateNotification("Say \"$activeWakeName\" to wake")
                }

                runAudioLoop()
            } catch (e: Exception) {
                serviceState.setStatus("Engine error: ${e.message}")
                serviceState.setRunning(false)
                stopSelf()
            }
        }
    }

    private fun watchConfigChanges() {
        configWatchJob?.cancel()
        configWatchJob = serviceScope.launch {
            prefsRepo.assistantConfig.distinctUntilChanged().collect { config ->
                activeOutputMode = config.outputMode
                val newName = config.name.trim()
                if (!isOneShotSession && newName.isNotEmpty() && newName != activeWakeName) {
                    activeWakeName = newName
                    reloadKeywordSpotter(newName, config.wakeThreshold)
                    if (mode == ListenMode.WAITING_FOR_WAKE_WORD) {
                        serviceState.setStatus("Listening for \"$activeWakeName\"")
                        updateNotification("Say \"$activeWakeName\" to wake")
                    }
                }
            }
        }
    }

    private fun initEngines(wakeName: String, threshold: Float, loadWakeWord: Boolean) {
        modelStorage.ensureModelsCopied()
        if (loadWakeWord) reloadKeywordSpotter(wakeName, threshold)

        val sttDir = modelStorage.sttDir
        val sttConfig = OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = File(sttDir, "encoder.onnx").absolutePath,
                    decoder = File(sttDir, "decoder.onnx").absolutePath,
                    joiner = File(sttDir, "joiner.onnx").absolutePath
                ),
                tokens = File(sttDir, "tokens.txt").absolutePath,
                numThreads = 2
            ),
            enableEndpoint = true
        )
        synchronized(engineLock) {
            sttStream?.release()
            recognizer?.release()
            recognizer = OnlineRecognizer(assetManager = null, config = sttConfig)
            sttStream = recognizer?.createStream()
        }
    }

    private fun reloadKeywordSpotter(wakeName: String, threshold: Float) {
        val keywordsFile = modelStorage.writeCustomWakeWord(wakeName)
        val kwsDir = modelStorage.kwsDir
        val kwsConfig = KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = File(kwsDir, "encoder.onnx").absolutePath,
                    decoder = File(kwsDir, "decoder.onnx").absolutePath,
                    joiner = File(kwsDir, "joiner.onnx").absolutePath
                ),
                tokens = File(kwsDir, "tokens.txt").absolutePath,
                numThreads = 2
            ),
            keywordsFile = keywordsFile.absolutePath,
            keywordsScore = 1.5f,
            keywordsThreshold = threshold
        )
        synchronized(engineLock) {
            kwsStream?.release()
            keywordSpotter?.release()
            keywordSpotter = KeywordSpotter(assetManager = null, config = kwsConfig)
            kwsStream = keywordSpotter?.createStream()
        }
    }

    private fun enterCommandMode() {
        synchronized(engineLock) { sttStream?.let { recognizer?.reset(it) } }
        if (activeOutputMode != OutputMode.TEXT) {
            runCatching {
                if (toneGenerator == null) toneGenerator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 65)
                toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 110)
            }
        }
        ignoreAudioUntilMs = System.currentTimeMillis() + 300L
        heardVoiceInCommand = false
        mode = ListenMode.LISTENING_FOR_COMMAND
        modeStartedAtMs = System.currentTimeMillis()
        serviceState.setTranscript("")
        serviceState.setStatus("Speak your command now...")
        updateNotification("Listening for command...")
    }

    @SuppressLint("MissingPermission")
    private suspend fun runAudioLoop() {
        val minBufBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val chunkShorts = 1600
        val bufferBytes = maxOf(minBufBytes, chunkShorts * 2 * 4)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes
        )
        audioRecord = recorder
        attachAudioEffects(recorder.audioSessionId)
        recorder.startRecording()

        val pcmBuffer = ShortArray(chunkShorts)
        val floatBuffer = FloatArray(chunkShorts)

        while (serviceScope.isActive && recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            val readCount = recorder.read(pcmBuffer, 0, pcmBuffer.size)
            if (readCount <= 0 || System.currentTimeMillis() < ignoreAudioUntilMs) continue

            var sumSquares = 0.0
            for (i in 0 until readCount) {
                val v = pcmBuffer[i] / 32768.0f
                floatBuffer[i] = v
                sumSquares += (v * v).toDouble()
            }
            val rms = sqrt(sumSquares / readCount).toFloat()
            val samples = if (readCount == floatBuffer.size) floatBuffer else floatBuffer.copyOf(readCount)

            when (mode) {
                ListenMode.WAITING_FOR_WAKE_WORD -> processWakeWord(samples)
                ListenMode.LISTENING_FOR_COMMAND -> processSpeechCommand(samples, rms)
                ListenMode.AWAITING_CONFIRMATION -> processConfirmation(samples, rms)
            }
        }
    }

    private fun attachAudioEffects(sessionId: Int) {
        runCatching {
            if (NoiseSuppressor.isAvailable()) noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            if (AcousticEchoCanceler.isAvailable()) echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            if (AutomaticGainControl.isAvailable()) autoGainControl = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
        }
    }

    private fun processWakeWord(samples: FloatArray) {
        var detected = false
        synchronized(engineLock) {
            val spotter = keywordSpotter ?: return
            val stream = kwsStream ?: return
            stream.acceptWaveform(samples, SAMPLE_RATE)
            while (spotter.isReady(stream)) {
                spotter.decode(stream)
                if (spotter.getResult(stream).keyword.isNotBlank()) {
                    spotter.reset(stream)
                    detected = true
                    break
                }
            }
        }
        if (detected) enterCommandMode()
    }

    private suspend fun processSpeechCommand(samples: FloatArray, rms: Float) {
        val timedOut = System.currentTimeMillis() - modeStartedAtMs >= COMMAND_TIMEOUT_MS
        if (!heardVoiceInCommand && rms < NOISE_GATE_RMS && !timedOut) return
        if (rms >= NOISE_GATE_RMS) heardVoiceInCommand = true

        var partialText = ""
        var endpointReached = false
        synchronized(engineLock) {
            val rec = recognizer ?: return
            val stream = sttStream ?: return
            stream.acceptWaveform(samples, SAMPLE_RATE)
            while (rec.isReady(stream)) rec.decode(stream)
            partialText = rec.getResult(stream).text.trim()
            endpointReached = rec.isEndpoint(stream)
            if (endpointReached) rec.reset(stream)
        }

        if (partialText.isNotEmpty()) serviceState.setTranscript(partialText)
        if (!endpointReached && !timedOut) return
        if (timedOut) synchronized(engineLock) { sttStream?.let { recognizer?.reset(it) } }

        if (partialText.isEmpty()) {
            deliverOutput("No command heard.")
            finishOrReturnToWake("No command heard.")
            return
        }

        val lower = partialText.lowercase()
        if (lower == "stop" || lower == "cancel") {
            deliverOutput("Cancelled")
            finishOrReturnToWake("Cancelled.")
            return
        }

        val result = withContext(Dispatchers.Main) {
            tier1Router.execute(partialText, confirmed = false, wakeName = activeWakeName)
        }
        when (result) {
            is ActionResult.Success -> { deliverOutput(result.message); finishOrReturnToWake(result.message) }
            is ActionResult.Blocked -> { deliverOutput("Blocked: ${result.reason}"); finishOrReturnToWake("Blocked: ${result.reason}") }
            is ActionResult.Failed -> { deliverOutput(result.reason); finishOrReturnToWake(result.reason) }
            is ActionResult.NeedsConfirmation -> {
                pendingConfirmCommand = partialText
                heardVoiceInCommand = false
                mode = ListenMode.AWAITING_CONFIRMATION
                modeStartedAtMs = System.currentTimeMillis()
                serviceState.setStatus("Confirm action? Say Confirm or Cancel")
                deliverOutput("${result.reason} Say confirm or cancel.")
            }
        }
    }

    private suspend fun processConfirmation(samples: FloatArray, rms: Float) {
        val timedOut = System.currentTimeMillis() - modeStartedAtMs >= CONFIRM_TIMEOUT_MS
        if (!heardVoiceInCommand && rms < NOISE_GATE_RMS && !timedOut) return
        if (rms >= NOISE_GATE_RMS) heardVoiceInCommand = true

        var reply = ""
        var endpointReached = false
        synchronized(engineLock) {
            val rec = recognizer ?: return
            val stream = sttStream ?: return
            stream.acceptWaveform(samples, SAMPLE_RATE)
            while (rec.isReady(stream)) rec.decode(stream)
            reply = rec.getResult(stream).text.trim().lowercase()
            endpointReached = rec.isEndpoint(stream)
            if (endpointReached) rec.reset(stream)
        }

        if (!endpointReached && !timedOut) return
        if (timedOut) synchronized(engineLock) { sttStream?.let { recognizer?.reset(it) } }

        val commandToRun = pendingConfirmCommand
        pendingConfirmCommand = null

        if (commandToRun != null && (reply.contains("confirm") || reply.contains("yes"))) {
            val result = withContext(Dispatchers.Main) {
                tier1Router.execute(commandToRun, confirmed = true, wakeName = activeWakeName)
            }
            val msg = when (result) {
                is ActionResult.Success -> result.message
                is ActionResult.Blocked -> "Blocked: ${result.reason}"
                is ActionResult.Failed -> result.reason
                is ActionResult.NeedsConfirmation -> "Cancelled."
            }
            deliverOutput(msg)
            finishOrReturnToWake(msg)
        } else {
            deliverOutput("Action cancelled for safety.")
            finishOrReturnToWake("Action cancelled for safety.")
        }
    }

    private suspend fun deliverOutput(message: String) {
        serviceState.setResult(message)
        if (activeOutputMode == OutputMode.TEXT || activeOutputMode == OutputMode.BOTH) {
            withContext(Dispatchers.Main) { Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show() }
        }
        if (activeOutputMode == OutputMode.VOICE || activeOutputMode == OutputMode.BOTH) {
            ignoreAudioUntilMs = System.currentTimeMillis() + minOf(2500L, 650L + message.length * 55L)
            tts.speak(message)
        }
    }

    private suspend fun finishOrReturnToWake(resultMessage: String) {
        pendingConfirmCommand = null
        serviceState.setResult(resultMessage)
        if (isOneShotSession) {
            serviceState.setStatus("Task done — Mic Off")
            if (activeOutputMode == OutputMode.VOICE || activeOutputMode == OutputMode.BOTH) delay(1400L)
            stopSelf()
            return
        }
        mode = ListenMode.WAITING_FOR_WAKE_WORD
        serviceState.setStatus("Listening for \"$activeWakeName\"")
        updateNotification("Say \"$activeWakeName\" to wake")
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Offline Voice Control", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotification(content: String): Notification {
        val pendingOpen = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val pendingStop = PendingIntent.getService(
            this, 1, Intent(this, VoiceForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Voice Control (Offline)")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pendingOpen)
            .addAction(Notification.Action.Builder(null, "Stop", pendingStop).build())
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(content: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(content))
    }

    override fun onDestroy() {
        serviceState.setRunning(false)
        if (!isOneShotSession) serviceState.setStatus("Stopped")
        configWatchJob?.cancel()
        audioJob?.cancel()
        runCatching { noiseSuppressor?.release() }
        runCatching { echoCanceler?.release() }
        runCatching { autoGainControl?.release() }
        runCatching { toneGenerator?.release() }
        runCatching { audioRecord?.stop(); audioRecord?.release() }
        synchronized(engineLock) {
            kwsStream?.release(); keywordSpotter?.release()
            sttStream?.release(); recognizer?.release()
            kwsStream = null; keywordSpotter = null; sttStream = null; recognizer = null
        }
        serviceScope.cancel()
        super.onDestroy()
    }
}
