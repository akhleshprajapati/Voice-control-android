package com.voicecontrol.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

class VoiceEngineService : Service() {

    companion object {
        const val ACTION_START = "com.voicecontrol.app.START"
        const val ACTION_LISTEN_ONCE = "com.voicecontrol.app.LISTEN_ONCE"
        const val ACTION_REFRESH = "com.voicecontrol.app.REFRESH"
        const val ACTION_STOP = "com.voicecontrol.app.STOP"
        private const val CHANNEL_ID = "voice_engine_channel"
        private const val NOTIF_ID = 101
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private var isTtsSpeaking = false
    private var isCapturingCommand = false
    private var oneShotMode = false
    private var busyRetries = 0
    private var listenJob: Job? = null
    private var restartJob: Job? = null
    private var hideHudJob: Job? = null

    private var windowManager: WindowManager? = null
    private var orbView: View? = null
    private var hudView: View? = null
    private var hudStatusView: TextView? = null
    private var hudBodyView: TextView? = null
    private var hudActionsRow: LinearLayout? = null
    private var pendingCommand: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        AppPrefs.init(this)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.getDefault()
                ttsReady = true
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        isTtsSpeaking = true
                    }
                    override fun onDone(utteranceId: String?) {
                        mainHandler.postDelayed({
                            isTtsSpeaking = false
                            if (pendingCommand == null) resumeIdleState()
                        }, 300L)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        mainHandler.post {
                            isTtsSpeaking = false
                            if (pendingCommand == null) resumeIdleState()
                        }
                    }
                })
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        if (action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(NOTIF_ID, buildNotification("Voice Control active"))
        EngineState.isServiceRunning.value = true
        val prefs = AppPrefs.init(this)
        updateOrb(prefs.orbAlwaysOn)

        when (action) {
            ACTION_LISTEN_ONCE -> {
                oneShotMode = true
                beginCommandCapture()
            }
            ACTION_REFRESH -> {
                if (!prefs.wakeAlwaysOn && !prefs.orbAlwaysOn && !isCapturingCommand) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!isCapturingCommand && !isTtsSpeaking) resumeIdleState()
            }
            else -> {
                oneShotMode = false
                if (!prefs.wakeAlwaysOn && !prefs.orbAlwaysOn) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                resumeIdleState()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        listenJob?.cancel()
        restartJob?.cancel()
        hideHudJob?.cancel()
        destroyRecognizer()
        runCatching { tts?.stop(); tts?.shutdown() }
        removeOrb()
        removeHud()
        EngineState.isServiceRunning.value = false
        EngineState.isCapturingCommand.value = false
        EngineState.statusText.value = "Stopped"
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "Voice Control", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, VoiceEngineService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Voice Control")
            .setContentText(text)
            .setContentIntent(openApp)
            .addAction(0, "Stop", stopIntent)
            .setOngoing(true)
            .build()
    }

    private fun resumeIdleState() {
        val prefs = AppPrefs.state.value
        isCapturingCommand = false
        EngineState.isCapturingCommand.value = false
        updateOrb(prefs.orbAlwaysOn)

        if (oneShotMode && !prefs.wakeAlwaysOn && !prefs.orbAlwaysOn) {
            stopSelf()
            return
        }
        oneShotMode = false

        if (prefs.wakeAlwaysOn && prefs.isNameSet && !isTtsSpeaking) {
            EngineState.statusText.value = "Waiting for \"${prefs.wakeName}\""
            startListening(forCommand = false, delayMs = 350L)
        } else {
            listenJob?.cancel()
            destroyRecognizer()
            EngineState.statusText.value = if (prefs.orbAlwaysOn) "Tap Floating Orb" else "Idle"
        }
    }

    private fun beginCommandCapture() {
        listenJob?.cancel()
        restartJob?.cancel()
        hideHudJob?.cancel()
        pendingCommand = null
        busyRetries = 0
        runCatching { tts?.stop() }
        isTtsSpeaking = false

        isCapturingCommand = true
        EngineState.isCapturingCommand.value = true
        EngineState.liveTranscript.value = ""
        EngineState.statusText.value = "Opening mic..."
        showHud(status = "Opening mic...", body = "Wait a split second...", showConfirm = false)
        startListening(forCommand = true, delayMs = 350L)
    }

    private fun destroyRecognizer() {
        runCatching {
            recognizer?.setRecognitionListener(null)
            recognizer?.cancel()
            recognizer?.destroy()
        }
        recognizer = null
    }

    private fun startListening(forCommand: Boolean, delayMs: Long = 350L) {
        listenJob?.cancel()
        if (isTtsSpeaking) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            EngineState.statusText.value = "Speech service unavailable"
            return
        }
        destroyRecognizer()

        listenJob = serviceScope.launch {
            if (delayMs > 0L) delay(delayMs)
            if (isTtsSpeaking) return@launch

            val sr = SpeechRecognizer.createSpeechRecognizer(this@VoiceEngineService)
            recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    busyRetries = 0
                    if (forCommand) {
                        EngineState.statusText.value = "Listening..."
                        showHud("Listening...", "Speak your command now", showConfirm = false)
                    }
                }
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit

                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (text.isEmpty()) return

                    if (forCommand) {
                        EngineState.liveTranscript.value = text
                        showHud("Listening...", text, showConfirm = false)
                    } else {
                        val wake = AppPrefs.state.value.wakeName.trim().lowercase()
                        if (wake.isNotEmpty() && text.lowercase().contains(wake)) {
                            EngineState.liveTranscript.value = text
                        }
                    }
                }

                override fun onResults(results: Bundle?) {
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (forCommand) {
                        if (spoken.isEmpty()) {
                            finishExecution(ExecResult.Failed("Didn't catch that."))
                        } else {
                            EngineState.liveTranscript.value = spoken
                            executeSpokenCommand(spoken, confirmed = false)
                        }
                    } else {
                        handleWakePhrase(spoken)
                    }
                }

                override fun onError(error: Int) {
                    if (forCommand) {
                        if ((error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                                error == SpeechRecognizer.ERROR_CLIENT) && busyRetries < 2) {
                            busyRetries++
                            startListening(forCommand = true, delayMs = 450L)
                            return
                        }
                        val msg = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No command heard."
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Mic busy (code 8). Close apps using mic."
                            SpeechRecognizer.ERROR_AUDIO -> "Mic audio error (code 3)."
                            else -> "Speech error (code $error)."
                        }
                        finishExecution(ExecResult.Failed(msg))
                    } else {
                        val backoff = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 900L else 400L
                        scheduleWakeRestart(backoff)
                    }
                }
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            sr.startListening(intent)
        }
    }

    private fun handleWakePhrase(spoken: String) {
        val wake = AppPrefs.state.value.wakeName.trim().lowercase()
        val low = spoken.lowercase()
        val idx = if (wake.isNotEmpty()) low.indexOf(wake) else -1
        if (idx < 0) {
            scheduleWakeRestart(380L)
            return
        }
        val trailing = spoken.substring(idx + wake.length).trim()
        if (trailing.length >= 2) {
            EngineState.liveTranscript.value = trailing
            executeSpokenCommand(trailing, confirmed = false)
        } else {
            beginCommandCapture()
        }
    }

    private fun scheduleWakeRestart(delayMs: Long = 380L) {
        restartJob?.cancel()
        restartJob = serviceScope.launch {
            delay(delayMs)
            if (!isCapturingCommand && !isTtsSpeaking && pendingCommand == null) {
                resumeIdleState()
            }
        }
    }

    private fun executeSpokenCommand(command: String, confirmed: Boolean) {
        listenJob?.cancel()
        destroyRecognizer()
        isCapturingCommand = false
        EngineState.isCapturingCommand.value = false
        EngineState.statusText.value = "Running..."
        showHud("Running...", command, showConfirm = false)

        serviceScope.launch {
            val res = CommandRouter.run(this@VoiceEngineService, command, confirmed)
            finishExecution(res)
        }
    }

    private fun finishExecution(res: ExecResult) {
        val mode = AppPrefs.state.value.outputMode
        when (res) {
            is ExecResult.Confirm -> {
                pendingCommand = res.command
                EngineState.statusText.value = "Confirmation required"
                EngineState.lastResult.value = res.reason
                showHud("Confirm Action", res.reason, showConfirm = true)
                if (mode != OutputMode.TEXT) speakOut("${res.reason}. Tap confirm or cancel.")
                hideHudJob?.cancel()
                hideHudJob = serviceScope.launch {
                    delay(12000L)
                    if (pendingCommand != null) {
                        pendingCommand = null
                        removeHud()
                        resumeIdleState()
                    }
                }
            }
            is ExecResult.Success -> deliverFeedback("Done", res.message, mode)
            is ExecResult.Blocked -> deliverFeedback("Blocked", res.reason, mode)
            is ExecResult.Failed -> deliverFeedback("Notice", res.reason, mode)
        }
    }

    private fun deliverFeedback(title: String, msg: String, mode: OutputMode) {
        EngineState.statusText.value = title
        EngineState.lastResult.value = msg

        if (mode == OutputMode.TEXT || mode == OutputMode.BOTH) {
            if (Settings.canDrawOverlays(this)) {
                showHud(title, msg, showConfirm = false)
                scheduleHudHide(2800L)
            } else {
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        } else {
            removeHud()
        }

        if ((mode == OutputMode.VOICE || mode == OutputMode.BOTH) && ttsReady) {
            speakOut(msg)
        } else {
            resumeIdleState()
        }
    }

    private fun speakOut(text: String) {
        listenJob?.cancel()
        destroyRecognizer()
        isTtsSpeaking = true
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vc_${System.currentTimeMillis()}")
    }

    private fun showHud(status: String, body: String, showConfirm: Boolean) {
        if (!Settings.canDrawOverlays(this)) return
        mainHandler.post {
            if (hudView == null) {
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(36, 26, 36, 26)
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#F20D101B"))
                        cornerRadius = 36f
                        setStroke(2, Color.parseColor("#997C4DFF"))
                    }
                }
                val topRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                val st = TextView(this).apply {
                    setTextColor(Color.parseColor("#00E676"))
                    textSize = 12f
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val closeBtn = TextView(this).apply {
                    text = "✕"
                    setTextColor(Color.LTGRAY)
                    textSize = 14f
                    setPadding(16, 0, 4, 0)
                    setOnClickListener {
                        pendingCommand = null
                        listenJob?.cancel()
                        destroyRecognizer()
                        removeHud()
                        resumeIdleState()
                    }
                }
                topRow.addView(st)
                topRow.addView(closeBtn)

                val bd = TextView(this).apply {
                    setTextColor(Color.WHITE)
                    textSize = 15f
                    setPadding(0, 8, 0, 4)
                }
                val btnRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, 12, 0, 0)
                }
                val yesBtn = Button(this).apply {
                    text = "Confirm"
                    setOnClickListener {
                        val cmd = pendingCommand ?: return@setOnClickListener
                        pendingCommand = null
                        executeSpokenCommand(cmd, confirmed = true)
                    }
                }
                val noBtn = Button(this).apply {
                    text = "Cancel"
                    setOnClickListener {
                        pendingCommand = null
                        removeHud()
                        resumeIdleState()
                    }
                }
                btnRow.addView(yesBtn)
                btnRow.addView(noBtn)

                card.addView(topRow)
                card.addView(bd)
                card.addView(btnRow)

                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = 95
                }
                runCatching {
                    windowManager?.addView(card, lp)
                    hudView = card
                    hudStatusView = st
                    hudBodyView = bd
                    hudActionsRow = btnRow
                }
            }
            hudStatusView?.text = status
            hudBodyView?.text = body
            hudActionsRow?.visibility = if (showConfirm) View.VISIBLE else View.GONE
        }
    }

    private fun scheduleHudHide(delayMs: Long) {
        hideHudJob?.cancel()
        hideHudJob = serviceScope.launch {
            delay(delayMs)
            if (pendingCommand == null && !isCapturingCommand) removeHud()
        }
    }

    private fun removeHud() {
        mainHandler.post {
            hudView?.let { runCatching { windowManager?.removeView(it) } }
            hudView = null
            hudStatusView = null
            hudBodyView = null
            hudActionsRow = null
        }
    }

    private fun updateOrb(show: Boolean) {
        if (!show || !Settings.canDrawOverlays(this)) {
            removeOrb()
            return
        }
        mainHandler.post {
            if (orbView != null) return@post
            val orb = TextView(this).apply {
                text = "🎙"
                textSize = 20f
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#EE161B2E"))
                    setStroke(4, Color.parseColor("#7C4DFF"))
                }
            }
            val lp = WindowManager.LayoutParams(
                132, 132,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                x = 24
                y = 120
            }

            var startX = 0; var startY = 0
            var touchX = 0f; var touchY = 0f
            var moved = false
            orb.setOnTouchListener { _, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = lp.x; startY = lp.y
                        touchX = ev.rawX; touchY = ev.rawY
                        moved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (touchX - ev.rawX).toInt()
                        val dy = (ev.rawY - touchY).toInt()
                        if (abs(dx) > 10 || abs(dy) > 10) moved = true
                        lp.x = startX + dx
                        lp.y = startY + dy
                        runCatching { windowManager?.updateViewLayout(orb, lp) }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) beginCommandCapture()
                        true
                    }
                    else -> false
                }
            }

            runCatching {
                windowManager?.addView(orb, lp)
                orbView = orb
            }
        }
    }

    private fun removeOrb() {
        mainHandler.post {
            orbView?.let { runCatching { windowManager?.removeView(it) } }
            orbView = null
        }
    }
}
