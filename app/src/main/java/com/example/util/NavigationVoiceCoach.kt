package com.example.util

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.R
import java.util.Locale
import kotlin.math.roundToInt

class NavigationVoiceCoach(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private var tts: TextToSpeech? = null
    private var isReady = false
    private var lastAppliedLocaleTag: String? = null
    private var focusRequest: AudioFocusRequest? = null

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            runCatching { tts?.stop() }
        }
    }

    var isMuted: Boolean = false
        set(value) {
            field = value
            if (value) {
                runCatching { tts?.stop() }
                abandonAudioFocus()
            }
        }

    private var lastStepIndex: Int = -1
    private var lastDistanceBand: Int = -1
    private var announcedArrival = false

    init {
        runCatching {
            val engine = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    applyLocaleIfNeeded()
                    isReady = true
                }
            }
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    abandonAudioFocus()
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    abandonAudioFocus()
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    abandonAudioFocus()
                }
            })
            tts = engine
        }
    }

    private fun applyLocaleIfNeeded() {
        val lang = LanguageManager.getCurrentLanguageCode(appContext)
        if (lang == lastAppliedLocaleTag) return
        lastAppliedLocaleTag = lang
        val locale = if (lang == "ar") Locale("ar") else Locale.US
        runCatching {
            val res = tts?.setLanguage(locale)
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.language = Locale.US
            }
        }
    }

    fun maybeAnnounceProgress(
        step: NavStep,
        distanceToTurnMeters: Float,
        hasArrived: Boolean,
        spokenInstruction: String
    ) {
        if (isMuted || !isReady || spokenInstruction.isBlank()) return

        if (hasArrived) {
            if (!announcedArrival) {
                announcedArrival = true
                speak(spokenInstruction, TextToSpeech.QUEUE_FLUSH)
            }
            return
        }

        val band = when {
            distanceToTurnMeters <= 35f -> 3
            distanceToTurnMeters <= 120f -> 2
            distanceToTurnMeters <= 320f -> 1
            else -> 0
        }

        val phrase = formatPhraseWithDistance(
            spokenInstruction = spokenInstruction,
            distanceToTurnMeters = distanceToTurnMeters,
            band = band
        )

        if (step.index != lastStepIndex) {
            lastStepIndex = step.index
            lastDistanceBand = band
            speak(phrase, TextToSpeech.QUEUE_FLUSH)
            return
        }

        if (band > lastDistanceBand && band >= 2) {
            lastDistanceBand = band
            speak(phrase, TextToSpeech.QUEUE_FLUSH)
        }
    }

    private fun formatPhraseWithDistance(
        spokenInstruction: String,
        distanceToTurnMeters: Float,
        band: Int
    ): String {
        if (band >= 3 || distanceToTurnMeters <= 35f) {
            return spokenInstruction
        }
        val safeMeters = distanceToTurnMeters.coerceAtLeast(36f)
        val roundedMeters = if (safeMeters >= 1000f) {
            ((safeMeters / 100f).roundToInt() * 100f)
        } else {
            ((safeMeters / 50f).roundToInt() * 50f).coerceAtLeast(50f)
        }
        val distText = DistanceFormatter.formatCompactDistance(appContext, roundedMeters)
        return appContext.getString(R.string.nav_voice_in_distance_format, distText, spokenInstruction)
    }

    fun resetForNewRoute() {
        lastStepIndex = -1
        lastDistanceBand = -1
        announcedArrival = false
    }

    private var lastAlertSpokenMs: Long = 0L

    fun speakAlert(text: String, minCooldownMs: Long = 10_000L) {
        if (isMuted || !isReady || text.isBlank()) return
        val now = System.currentTimeMillis()
        if (now - lastAlertSpokenMs < minCooldownMs) return
        lastAlertSpokenMs = now
        speak(text, TextToSpeech.QUEUE_ADD)
    }

    private fun speak(text: String, queueMode: Int) {
        applyLocaleIfNeeded()
        requestAudioFocus()
        runCatching {
            tts?.speak(text, queueMode, null, "pinwake_nav_${System.currentTimeMillis()}")
        }
    }

    private fun requestAudioFocus() {
        val am = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(audioFocusListener)
                    .build()
                    .also { focusRequest = it }
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    audioFocusListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(audioFocusListener)
            }
        }
    }

    fun shutdown() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        abandonAudioFocus()
        tts = null
        isReady = false
    }
}
