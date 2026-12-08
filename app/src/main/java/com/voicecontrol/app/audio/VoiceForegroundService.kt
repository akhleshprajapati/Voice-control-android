package com.voicecontrol.app.audio

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.voicecontrol.app.accessibility.ActionResult
import com.voicecontrol.app.data.ModelStorageManager
import com.voicecontrol.app.data.UserPreferencesRepo
import com.voicecontrol.app.nlu.Tier1FastRouter
import com.voicecontrol.app.ui.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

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
    private var keywordSpotter: KeywordSpotter? = null
    private var kwsStream: OnlineStream? = null
    private var recognizer: OnlineRecognizer? = null
    private var sttStream: OnlineStream? = null

    private val engineLock = Any()

    private enum class ListenMode {
        WAITING_FOR_WAKE_WORD,
        LISTENING_FOR_COMMAND,
        AWAITING_CONFIRMATION
    }

    @Volatile private var mode = ListenMode.WAITING_FOR_WAKE_WORD
    @Volatile private var modeStartedAtMs = 0L
    @Volatile private var pendingConfirmCommand: String? = null
    @Volatile private var activeWakeName = ""

    companion object {
        const val ACTION_START = "com.voicecontrol.app.action.START_VOICE"
        const val ACTION_STOP = "com.voicecontrol.app.action.STOP_VOICE"
        private const val CHANNEL_ID = "voice_control_channel"
        private const val NOTIFICATION_ID = 1001
        private const val SAMPLE_RATE = 16000
        private const val COMMAND_TIMEOUT_MS = 6500L
        private const val CONFIRM_TIMEOUT_MS = 6000L
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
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

        if (audioJob?.isActive != true) {
            tts.initialize()
            serviceState.setRunning(true)
            startVoicePipeline()
        }

        return START_STICKY
    }

    private fun startVoicePipeline() {
        audioJob = serviceScope.launch {
            try {
                serviceState.setStatus("Loading offline models...")
                val initialConfig = prefsRepo.assistantConfig.first()
                activeWakeName = initialConfig.name.ifBlank { "hey atlas" }

                initEngines(activeWakeName, initialConfig.wakeThreshold)
                watchWakeNameChanges()

                serviceState.setStatus("Listening for \"$activeWakeName\"")
                updateNotification("Say \"$activeWakeName\" to wake")
                runAudioLoop()
            } catch (e: Exception) {
                serviceState.setStatus("Engine error: ${e.message}")
                serviceState.setRunning(false)
                stopSelf()
            }
        }
    }

    private fun watchWakeNameChanges() {
        configWatchJob?.cancel()
        configWatchJob = serviceScope.launch {
            prefsRepo.assistantConfig
                .distinctUntilChanged()
                .collect { config ->
                    val newName = config.name.trim()
                    if (newName.isNotEmpty() && newName != activeWakeName) {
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

    private fun initEngines(wakeName: String, threshold: Float) {
        modelStorage.ensureModelsCopied()
        reloadKeywordSpotter(wakeName, threshold)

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

    @SuppressLint("MissingPermission")
    private suspend fun runAudioLoop() {
        val minBufBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val chunkShorts = 1600 // 100 ms chunks at 16 kHz
        val bufferBytes = maxOf(minBufBytes, chunkShorts * 2 * 4)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferBytes
        )
        audioRecord = recorder
        recorder.startRecording()

        val pcmBuffer = ShortArray(chunkShorts)
        val floatBuffer = FloatArray(chunkShorts)

        while (serviceScope.isActive && recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            val readCount = recorder.read(pcmBuffer, 0, pcmBuffer.size)
            if (readCount <= 0) continue

            for (i in 0 until readCount) {
                floatBuffer[i] = pcmBuffer[i] / 32768.0f
            }
            val samples = if (readCount == floatBuffer.size) floatBuffer else floatBuffer.copyOf(readCount)

            when (mode) {
                ListenMode.WAITING_FOR_WAKE_WORD -> processWakeWord(samples)
                ListenMode.LISTENING_FOR_COMMAND -> processSpeechCommand(samples)
                ListenMode.AWAITING_CONFIRMATION -> processConfirmation(samples)
            }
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
                val result = spotter.getResult(stream)
                if (result.keyword.isNotBlank()) {
                    spotter.reset(stream)
                    detected = true
                    break
                }
            }
            if (detected) {
                sttStream?.let { recognizer?.reset(it) }
            }
        }

        if (detected) {
            mode = ListenMode.LISTENING_FOR_COMMAND
            modeStartedAtMs = System.currentTimeMillis()
            serviceState.setTranscript("")
            serviceState.setStatus("Heard \"$activeWakeName\" — speak your command")
            updateNotification("Listening for command...")
            tts.speak("Listening")
        }
    }

    private suspend fun processSpeechCommand(samples: FloatArray) {
        var partialText = ""
        var endpointReached = false

        synchronized(engineLock) {
            val rec = recognizer ?: return
            val stream = sttStream ?: return
            stream.acceptWaveform(samples, SAMPLE_RATE)
            while (rec.isReady(stream)) {
                rec.decode(stream)
            }
            partialText = rec.getResult(stream).text.trim()
            endpointReached = rec.isEndpoint(stream)
            if (endpointReached) {
                rec.reset(stream)
            }
        }

        if (partialText.isNotEmpty()) {
            serviceState.setTranscript(partialText)
        }

        val timedOut = System.currentTimeMillis() - modeStartedAtMs >= COMMAND_TIMEOUT_MS
        if (!endpointReached && !timedOut) return

        if (timedOut) {
            synchronized(engineLock) { sttStream?.let { recognizer?.reset(it) } }
        }

        if (partialText.isEmpty()) {
            returnToWakeMode("No command heard.")
            return
        }

        val lower = partialText.lowercase()
        if (lower == "stop" || lower == "cancel") {
            tts.speak("Cancelled")
            returnToWakeMode("Cancelled.")
            return
        }

        val result = withContext(Dispatchers.Main) {
            tier1Router.execute(partialText, confirmed = false)
        }

        when (result) {
            is ActionResult.Success -> {
                tts.speak(result.message)
                returnToWakeMode(result.message)
            }
            is ActionResult.Blocked -> {
                tts.speak("Blocked. ${result.reason}")
                returnToWakeMode("Blocked: ${result.reason}")
            }
            is ActionResult.NeedsConfirmation -> {
                pendingConfirmCommand = partialText
                mode = ListenMode.AWAITING_CONFIRMATION
                modeStartedAtMs = System.currentTimeMillis()
                serviceState.setStatus("Confirm action? Say Confirm or Cancel")
                serviceState.setResult(result.reason)
                tts.speak("${result.reason} Say confirm or cancel.")
            }
            is ActionResult.Failed -> {
                tts.speak(result.reason)
                returnToWakeMode(result.reason)
            }
        }
    }

    private suspend fun processConfirmation(samples: FloatArray) {
        var reply = ""
        var endpointReached = false

        synchronized(engineLock) {
            val rec = recognizer ?: return
            val stream = sttStream ?: return
            stream.acceptWaveform(samples, SAMPLE_RATE)
            while (rec.isReady(stream)) {
                rec.decode(stream)
            }
            reply = rec.getResult(stream).text.trim().lowercase()
            endpointReached = rec.isEndpoint(stream)
            if (endpointReached) {
                rec.reset(stream)
            }
        }

        val timedOut = System.currentTimeMillis() - modeStartedAtMs >= CONFIRM_TIMEOUT_MS
        if (!endpointReached && !timedOut) return

        if (timedOut) {
            synchronized(engineLock) { sttStream?.let { recognizer?.reset(it) } }
        }

        val commandToRun = pendingConfirmCommand
        pendingConfirmCommand = null

        if (commandToRun != null && (reply.contains("confirm") || reply.contains("yes"))) {
            val result = withContext(Dispatchers.Main) {
                tier1Router.execute(commandToRun, confirmed = true)
            }
            val msg = when (result) {
                is ActionResult.Success -> result.message
                is ActionResult.Blocked -> "Blocked: ${result.reason}"
                is ActionResult.Failed -> result.reason
                is ActionResult.NeedsConfirmation -> "Cancelled."
            }
            tts.speak(msg)
            returnToWakeMode(msg)
        } else {
            tts.speak("Action cancelled")
            returnToWakeMode("Action cancelled for safety.")
        }
    }

    private fun returnToWakeMode(resultMessage: String) {
        pendingConfirmCommand = null
        mode = ListenMode.WAITING_FOR_WAKE_WORD
        serviceState.setResult(resultMessage)
        serviceState.setStatus("Listening for \"$activeWakeName\"")
        updateNotification("Say \"$activeWakeName\" to wake")
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Offline Voice Control",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps offline wake-word listening active"
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(content: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingOpen = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, VoiceForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val pendingStop = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Voice Control (Offline)")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pendingOpen)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "Stop",
                    pendingStop
                ).build()
            )
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(content: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(content))
    }

    override fun onDestroy() {
        serviceState.setRunning(false)
        serviceState.setStatus("Stopped")

        configWatchJob?.cancel()
        audioJob?.cancel()

        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null

        synchronized(engineLock) {
            kwsStream?.release()
            keywordSpotter?.release()
            sttStream?.release()
            recognizer?.release()
            kwsStream = null
            keywordSpotter = null
            sttStream = null
            recognizer = null
        }

        tts.stop()
        serviceScope.cancel()
        super.onDestroy()
    }
}
