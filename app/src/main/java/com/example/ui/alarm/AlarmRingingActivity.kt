package com.example.ui.alarm

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Vibrator
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.example.R
import com.example.databinding.ActivityAlarmRingingBinding
import com.example.service.PinWakeService
import com.example.util.AlarmVibrationHelper
import com.example.util.DistanceFormatter
import com.example.util.PreAlertPreferences
import com.example.util.ThemeManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class AlarmRingingActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAlarmRingingBinding
    private var mediaPlayer: MediaPlayer? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var savedAlarmStreamVolume: Int? = null
    private var vibrator: Vibrator? = null
    private var crescendoJob: Job? = null
    private var badgePulseAnimator: ObjectAnimator? = null

    private var alarmId: Long = -1L
    private var currentDistanceMeters: Float = 0f

    private val finishRingingReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == PinWakeService.ACTION_FINISH_RINGING_UI) {
                stopAudioAndVibration()
                finish()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Night-safe alarm UI: never blind a sleeping commuter with bright Daylight colors
        delegate.localNightMode = AppCompatDelegate.MODE_NIGHT_YES
        super.onCreate(savedInstanceState)
        configureLockScreenBehavior()
        WindowCompat.setDecorFitsSystemWindows(window, false)

        binding = ActivityAlarmRingingBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ThemeManager.applySystemBarIcons(this, isLightBackground = false, isLightNavBar = false)
        applySystemBarInsets()

        // Prevent accidental back-button dismissal while half-asleep
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Intentionally blocked: user must slide to dismiss or tap Snooze
            }
        })

        ContextCompat.registerReceiver(
            this,
            finishRingingReceiver,
            IntentFilter(PinWakeService.ACTION_FINISH_RINGING_UI),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        bindAlarmIntent(intent)

        binding.slideToDismiss.onDismissListener = {
            handleDismiss()
        }

        binding.btnSnooze200m.setOnClickListener { handleSnoozeMeters(200) }
        binding.btnSnooze500m.setOnClickListener { handleSnoozeMeters(500) }
        binding.btnSnooze1km.setOnClickListener { handleSnoozeMeters(1000) }
        attachSnoozePressFeedback(binding.btnSnooze200m)
        attachSnoozePressFeedback(binding.btnSnooze500m)
        attachSnoozePressFeedback(binding.btnSnooze1km)
        startRingingBadgePulse()
    }

    override fun onStart() {
        super.onStart()
        isRingingUiActive = true
        PinWakeService.stopFallbackAudioIfNeeded(this)
    }

    override fun onResume() {
        super.onResume()
        isRingingUiActive = true
        ThemeManager.applySystemBarIcons(this, isLightBackground = false, isLightNavBar = false)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        stopAudioAndVibration()
        bindAlarmIntent(intent)
    }

    private fun bindAlarmIntent(alarmIntent: android.content.Intent) {
        alarmId = alarmIntent.getLongExtra(PinWakeService.EXTRA_ALARM_ID, -1L)
        val title = alarmIntent.getStringExtra(PinWakeService.EXTRA_ALARM_TITLE)
            ?: getString(R.string.app_name)
        val address = alarmIntent.getStringExtra(PinWakeService.EXTRA_ALARM_ADDRESS) ?: ""
        val radius = alarmIntent.getIntExtra(PinWakeService.EXTRA_ALARM_RADIUS, 500)
        val vibrateEnabled = alarmIntent.getBooleanExtra(PinWakeService.EXTRA_ALARM_VIBRATE, true)
        val customRingtoneUri = alarmIntent.getStringExtra(PinWakeService.EXTRA_ALARM_RINGTONE_URI)
        currentDistanceMeters = alarmIntent.getFloatExtra(PinWakeService.EXTRA_DISTANCE_METERS, -1f)

        binding.tvAlarmTitle.text = title
        binding.tvAlarmAddress.text = address
        binding.tvAlarmSubtitle.text = getString(R.string.alarm_ringing_subtitle, radius)
        binding.tvDistanceRemaining.text = if (currentDistanceMeters >= 0f) {
            DistanceFormatter.formatCompactDistance(this, currentDistanceMeters)
        } else {
            getString(R.string.badge_inside_zone)
        }

        startAlarmAudioWithCrescendo(customRingtoneUri)
        if (vibrateEnabled) {
            startAlarmVibration()
        }
    }

    private fun applySystemBarInsets() {
        val baseBadgeTopMargin = (24f * resources.displayMetrics.density).toInt()
        val baseDockBottomPadding = binding.alarmBottomDock.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.alarmRoot) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val badgeLp = binding.tvRingingBadge.layoutParams as
                androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
            val targetTopMargin = baseBadgeTopMargin + bars.top
            if (badgeLp.topMargin != targetTopMargin) {
                badgeLp.topMargin = targetTopMargin
                binding.tvRingingBadge.layoutParams = badgeLp
            }
            val targetBottomPad = baseDockBottomPadding + bars.bottom
            if (binding.alarmBottomDock.paddingBottom != targetBottomPad) {
                binding.alarmBottomDock.updatePadding(bottom = targetBottomPad)
            }
            insets
        }
    }

    private fun configureLockScreenBehavior() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun startAlarmAudioWithCrescendo(customRingtoneUriRaw: String?) {
        val parsedCustomUri = customRingtoneUriRaw
            ?.takeIf {
                it.startsWith("content://") || it.startsWith("android.resource://")
            }
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }

        val candidateUris = listOfNotNull(
            parsedCustomUri,
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        ).distinct()
        if (candidateUris.isEmpty()) return

        val alarmAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val manager = getSystemService(AudioManager::class.java)
        audioManager = manager

        // Forced alert: boost alarm stream even when device ringer is in Silent / Vibrate / DND
        if (manager != null && PreAlertPreferences.isForceSilentOverrideEnabled(this)) {
            runCatching {
                val maxVol = manager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                val currentVol = manager.getStreamVolume(AudioManager.STREAM_ALARM)
                val targetVol = (maxVol * 0.90f).roundToInt().coerceAtLeast(1)
                if (currentVol < targetVol) {
                    if (savedAlarmStreamVolume == null) {
                        savedAlarmStreamVolume = currentVol
                    }
                    manager.setStreamVolume(AudioManager.STREAM_ALARM, targetVol, 0)
                }
            }
        }

        val focusReq = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(alarmAttrs)
            .setAcceptsDelayedFocusGain(false)
            .build()
        audioFocusRequest = focusReq
        runCatching { manager?.requestAudioFocus(focusReq) }

        startPlayerWithFallback(candidateUris, index = 0, alarmAttrs = alarmAttrs)
    }

    private fun startPlayerWithFallback(
        uris: List<android.net.Uri>,
        index: Int,
        alarmAttrs: AudioAttributes
    ) {
        if (index >= uris.size || isDestroyed || isFinishing) return
        val started = runCatching {
            val player = MediaPlayer().apply {
                setAudioAttributes(alarmAttrs)
                setDataSource(applicationContext, uris[index])
                isLooping = true
                setVolume(0.15f, 0.15f)
                setOnPreparedListener { preparedPlayer ->
                    if (isDestroyed || isFinishing || mediaPlayer !== preparedPlayer) {
                        runCatching { preparedPlayer.release() }
                        return@setOnPreparedListener
                    }
                    val playOk = runCatching {
                        preparedPlayer.start()
                        true
                    }.getOrDefault(false)
                    if (!playOk) {
                        runCatching { preparedPlayer.release() }
                        if (mediaPlayer === preparedPlayer) mediaPlayer = null
                        startPlayerWithFallback(uris, index + 1, alarmAttrs)
                        return@setOnPreparedListener
                    }
                    crescendoJob?.cancel()
                    crescendoJob = lifecycleScope.launch {
                        var step = 1
                        val totalSteps = 15
                        while (isActive && step <= totalSteps && mediaPlayer === preparedPlayer) {
                            delay(1000L)
                            val vol = (0.15f + (0.85f * step / totalSteps)).coerceIn(0.15f, 1.0f)
                            runCatching { preparedPlayer.setVolume(vol, vol) }
                            step++
                        }
                    }
                }
                setOnErrorListener { failedPlayer, _, _ ->
                    runCatching { failedPlayer.release() }
                    if (mediaPlayer === failedPlayer) {
                        mediaPlayer = null
                    }
                    startPlayerWithFallback(uris, index + 1, alarmAttrs)
                    true
                }
                prepareAsync()
            }
            mediaPlayer = player
            true
        }.getOrDefault(false)

        if (!started) {
            startPlayerWithFallback(uris, index + 1, alarmAttrs)
        }
    }

    private fun startAlarmVibration() {
        vibrator = AlarmVibrationHelper.startLoopingArrivalVibration(this)
    }

    private fun handleSnoozeMeters(meters: Int) {
        stopAudioAndVibration()
        val id = alarmId
        if (id > 0L) {
            if (com.example.util.PermissionHelper.hasTrackingLocation(this)) {
                PinWakeService.snoozeMeters(this, id, currentDistanceMeters, meters)
            } else {
                PinWakeService.stopFallbackAudioIfNeeded(this)
                val nm = getSystemService(android.app.NotificationManager::class.java)
                nm?.cancel(PinWakeService.NOTIFICATION_ALARM_ID)
                nm?.cancel(PinWakeService.alarmNotificationIdFor(id))
                nm?.cancel(PinWakeService.preAlertNotificationIdFor(id))
                val repo = (application as com.example.PinWakeApplication).container.repository
                val distOrNull = currentDistanceMeters.takeIf { it >= 0f }
                lifecycleScope.launch(kotlinx.coroutines.NonCancellable) {
                    repo.getAlarmById(id)?.let { alarm ->
                        repo.applySnooze(alarm, distOrNull, meters)
                    }
                }
            }
        }
        Toast.makeText(
            this,
            getString(R.string.alarm_snooze_toast_meters, meters),
            Toast.LENGTH_SHORT
        ).show()
        finish()
    }

    private fun handleDismiss() {
        stopAudioAndVibration()
        PinWakeService.dismissAlarm(this, alarmId)
        if (!com.example.util.PermissionHelper.hasTrackingLocation(this)) {
            val id = alarmId
            val repo = (application as com.example.PinWakeApplication).container.repository
            lifecycleScope.launch(kotlinx.coroutines.NonCancellable) {
                if (id > 0L) {
                    repo.getAlarmById(id)?.let { alarm ->
                        repo.recordTripOutcome(alarm, com.example.data.local.entity.TripOutcome.ARRIVED)
                    }
                    repo.setAlarmActive(id = id, active = false, lastDistanceMeters = null)
                }
                if (repo.getActiveAlarmsOnce().isEmpty()) {
                    PinWakeService.stopTracking(applicationContext)
                }
            }
        }
        val keyguardManager = getSystemService(KeyguardManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && keyguardManager?.isKeyguardLocked == true) {
            keyguardManager.requestDismissKeyguard(this, null)
        }
        Toast.makeText(this, R.string.alarm_dismissed_toast, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun stopAudioAndVibration() {
        crescendoJob?.cancel()
        crescendoJob = null
        runCatching {
            mediaPlayer?.let {
                if (it.isPlaying) it.stop()
                it.release()
            }
        }
        mediaPlayer = null
        savedAlarmStreamVolume?.let { prevVol ->
            savedAlarmStreamVolume = null
            runCatching { audioManager?.setStreamVolume(AudioManager.STREAM_ALARM, prevVol, 0) }
        }
        audioFocusRequest?.let { req ->
            runCatching { audioManager?.abandonAudioFocusRequest(req) }
        }
        audioFocusRequest = null
        AlarmVibrationHelper.cancelVibrator(vibrator)
        AlarmVibrationHelper.cancelVibration(this)
        vibrator = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachSnoozePressFeedback(view: View) {
        view.setOnTouchListener { target, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    target.animate().cancel()
                    target.animate()
                        .scaleX(0.96f)
                        .scaleY(0.96f)
                        .setDuration(80L)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    target.animate().cancel()
                    target.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(180L)
                        .setInterpolator(OvershootInterpolator(1.6f))
                        .start()
                }
            }
            false
        }
    }

    private fun startRingingBadgePulse() {
        badgePulseAnimator?.cancel()
        badgePulseAnimator = ObjectAnimator.ofFloat(
            binding.tvRingingBadge,
            View.ALPHA,
            1f,
            0.45f
        ).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            duration = 650L
            start()
        }
    }

    override fun onStop() {
        isRingingUiActive = false
        if (isFinishing) {
            stopAudioAndVibration()
        }
        super.onStop()
    }

    override fun onDestroy() {
        isRingingUiActive = false
        badgePulseAnimator?.cancel()
        badgePulseAnimator = null
        runCatching { unregisterReceiver(finishRingingReceiver) }
        stopAudioAndVibration()
        super.onDestroy()
    }

    companion object {
        @Volatile
        var isRingingUiActive: Boolean = false
    }
}
