package com.example.util

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.telephony.TelephonyManager
import android.view.LayoutInflater
import android.widget.TextView
import androidx.core.location.LocationManagerCompat
import com.example.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale
import java.util.TimeZone

object GpsEnforcementHelper {

    private const val STALE_THRESHOLD_NS = 90_000_000_000L // 90 seconds
    private const val HIGH_ACCURACY_THRESHOLD_METERS = 30f
    private const val MAX_ACCEPTABLE_ACCURACY_METERS = 250f
    private const val COARSE_SETTLE_WINDOW_MS = 1_800L

    fun interface SingleFixHandle {
        fun cancel()
    }

    fun isLocationEnabled(context: Context): Boolean {
        val lm = context.getSystemService(LocationManager::class.java) ?: return false
        return runCatching { LocationManagerCompat.isLocationEnabled(lm) }.getOrDefault(false)
    }

    fun isGpsProviderEnabled(context: Context): Boolean {
        val lm = context.getSystemService(LocationManager::class.java) ?: return false
        if (!isLocationEnabled(context)) return false
        return runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
    }

    fun isOffline(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return true
        val caps = cm.getNetworkCapabilities(network) ?: return true
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun buildLocationSettingsIntent(): Intent {
        return Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
    }

    fun isValidCoordinate(location: Location?): Boolean {
        if (location == null) return false
        val lat = location.latitude
        val lon = location.longitude
        return lat.isFinite() &&
            lon.isFinite() &&
            lat in -90.0..90.0 &&
            lon in -180.0..180.0 &&
            (lat != 0.0 || lon != 0.0)
    }

    fun isHighPrecisionProvider(provider: String?): Boolean {
        if (provider == null) return false
        return provider == LocationManager.GPS_PROVIDER ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && provider == LocationManager.FUSED_PROVIDER)
    }

    fun locationAgeMs(location: Location): Long {
        val elapsedNanos = location.elapsedRealtimeNanos
        if (elapsedNanos > 0L) {
            val nowNs = SystemClock.elapsedRealtimeNanos()
            if (nowNs >= elapsedNanos) {
                return (nowNs - elapsedNanos) / 1_000_000L
            }
        }
        val wallDelta = System.currentTimeMillis() - location.time
        return wallDelta.coerceAtLeast(0L)
    }

    fun isFreshHighPrecision(
        location: Location?,
        maxAgeMs: Long = 20_000L,
        maxAccuracyMeters: Float = HIGH_ACCURACY_THRESHOLD_METERS
    ): Boolean {
        if (!isValidCoordinate(location) || location == null) return false
        val ageOk = locationAgeMs(location) <= maxAgeMs
        val accOk = location.hasAccuracy() && location.accuracy > 0f && location.accuracy <= maxAccuracyMeters
        return ageOk && accOk
    }

    /**
     * Evaluates whether [candidate] should replace [currentBest] based on monotonic age,
     * horizontal accuracy in meters, and satellite/fused provider priority.
     */
    fun isBetterLocation(candidate: Location?, currentBest: Location?): Boolean {
        if (!isValidCoordinate(candidate) || candidate == null) return false
        if (!isValidCoordinate(currentBest) || currentBest == null) return true

        val timeDeltaNs = if (candidate.elapsedRealtimeNanos > 0L && currentBest.elapsedRealtimeNanos > 0L) {
            candidate.elapsedRealtimeNanos - currentBest.elapsedRealtimeNanos
        } else {
            (candidate.time - currentBest.time) * 1_000_000L
        }

        val isSignificantlyNewer = timeDeltaNs > STALE_THRESHOLD_NS
        val isSignificantlyOlder = timeDeltaNs < -STALE_THRESHOLD_NS
        val isNewer = timeDeltaNs > 0L

        if (isSignificantlyNewer) return true
        if (isSignificantlyOlder) return false

        val candAcc = if (candidate.hasAccuracy() && candidate.accuracy > 0f) candidate.accuracy else 999f
        val curAcc = if (currentBest.hasAccuracy() && currentBest.accuracy > 0f) currentBest.accuracy else 999f
        val accDelta = candAcc - curAcc

        val isMuchMoreAccurate = accDelta < -15f
        val isMoreAccurate = accDelta <= 0f
        val isSignificantlyLessAccurate = accDelta > 40f ||
            (candAcc > MAX_ACCEPTABLE_ACCURACY_METERS && curAcc <= 80f)

        val candHighPrec = isHighPrecisionProvider(candidate.provider)
        val curHighPrec = isHighPrecisionProvider(currentBest.provider)

        // Never replace a recent crisp GPS/Fused fix with a noisier Network/Passive fix
        if (curHighPrec && !candHighPrec && timeDeltaNs < 35_000_000_000L && candAcc > curAcc) {
            return false
        }

        return when {
            isMuchMoreAccurate && timeDeltaNs >= -20_000_000_000L -> true
            isMoreAccurate && isNewer -> true
            isNewer && !isSignificantlyLessAccurate && candHighPrec -> true
            isNewer && !isSignificantlyLessAccurate && (candHighPrec == curHighPrec) -> true
            isNewer && accDelta <= 25f && curAcc > 80f -> true
            else -> false
        }
    }

    fun pickBestLocation(candidates: Iterable<Location?>): Location? {
        var best: Location? = null
        for (candidate in candidates) {
            if (isBetterLocation(candidate, best)) {
                best = candidate
            }
        }
        return best
    }

    fun supportedProviders(lm: LocationManager, includePassive: Boolean = false): List<String> {
        val ordered = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            if (includePassive) {
                add(LocationManager.PASSIVE_PROVIDER)
            }
        }
        return ordered.distinct().filter { provider ->
            runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)
        }
    }

    /**
     * Queries all hardware and cached providers (prioritizing FUSED & satellite GPS_PROVIDER
     * scored by freshness + horizontal accuracy).
     */
    @SuppressLint("MissingPermission")
    fun getBestLocation(context: Context): Location? {
        if (!PermissionHelper.hasTrackingLocation(context)) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null

        val fused = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { lm.getLastKnownLocation(LocationManager.FUSED_PROVIDER) }.getOrNull()
        } else {
            null
        }
        val gps = runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()
        val net = runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()
        val passive = runCatching { lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER) }.getOrNull()

        return pickBestLocation(listOf(fused, gps, net, passive))
    }

    /**
     * Requests a single high-accuracy fix with an optional short settle window if only a coarse
     * network fix responds before GPS/Fused locks on, plus deterministic cancellation so user
     * gestures or button taps are never overridden by late location callbacks.
     */
    @SuppressLint("MissingPermission")
    fun requestHighAccuracySingleFix(
        context: Context,
        timeoutMs: Long = 12_000L,
        onFix: (Location) -> Unit,
        onTimeout: (() -> Unit)? = null
    ): SingleFixHandle? {
        if (!PermissionHelper.hasTrackingLocation(context)) return null
        val appContext = context.applicationContext
        val lm = appContext.getSystemService(LocationManager::class.java) ?: return null
        val providers = supportedProviders(lm, includePassive = false)
        if (providers.isEmpty()) return null

        val handler = Handler(Looper.getMainLooper())
        var finished = false
        var bestCandidate: Location? = null
        var settleRunnable: Runnable? = null
        var timeoutRunnable: Runnable? = null
        var listener: LocationListener? = null

        fun cleanup() {
            settleRunnable?.let { handler.removeCallbacks(it) }
            settleRunnable = null
            timeoutRunnable?.let { handler.removeCallbacks(it) }
            timeoutRunnable = null
            listener?.let { runCatching { lm.removeUpdates(it) } }
            listener = null
        }

        fun completeWith(location: Location) {
            if (finished) return
            finished = true
            cleanup()
            onFix(location)
        }

        val activeListener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (finished || !isValidCoordinate(location)) return
                if (isBetterLocation(location, bestCandidate)) {
                    bestCandidate = location
                }
                val currentBest = bestCandidate ?: return
                val acc = if (currentBest.hasAccuracy() && currentBest.accuracy > 0f) {
                    currentBest.accuracy
                } else {
                    999f
                }
                if (isHighPrecisionProvider(currentBest.provider) && acc <= HIGH_ACCURACY_THRESHOLD_METERS) {
                    completeWith(currentBest)
                } else if (settleRunnable == null) {
                    // Wait briefly for GPS/FUSED to sharpen a coarse NETWORK fix
                    val settle = Runnable {
                        bestCandidate?.let { completeWith(it) }
                    }
                    settleRunnable = settle
                    handler.postDelayed(settle, COARSE_SETTLE_WINDOW_MS)
                }
            }

            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        listener = activeListener

        val timeout = Runnable {
            if (finished) return@Runnable
            val best = bestCandidate
            if (best != null) {
                completeWith(best)
            } else {
                finished = true
                cleanup()
                onTimeout?.invoke()
            }
        }
        timeoutRunnable = timeout
        handler.postDelayed(timeout, timeoutMs)

        var anyRegistered = false
        providers.forEach { providerName ->
            runCatching {
                lm.requestLocationUpdates(
                    providerName,
                    0L,
                    0f,
                    activeListener,
                    Looper.getMainLooper()
                )
                anyRegistered = true
            }
        }
        if (!anyRegistered) {
            finished = true
            cleanup()
            return null
        }

        return SingleFixHandle {
            if (!finished) {
                finished = true
                cleanup()
            }
        }
    }

    /**
     * Shared flow for centering on the user's current location: uses a recent cached fix
     * immediately, upgrades with a high-accuracy single fix when needed, and ignores late
     * fixes that are worse than the cached fix.
     */
    @SuppressLint("MissingPermission")
    fun requestSmartCurrentLocation(
        context: Context,
        timeoutMs: Long = 12_000L,
        onImmediateCached: (Location) -> Unit,
        onFreshFix: (location: Location, shouldMoveCamera: Boolean) -> Unit,
        onRejectedWorseFix: (() -> Unit)? = null,
        onNoProviders: (usedCached: Boolean) -> Unit,
        onOfflineWaiting: () -> Unit,
        onTimeoutFallback: (cachedFallback: Location?) -> Unit,
        onHandleFinished: () -> Unit
    ): SingleFixHandle? {
        if (!PermissionHelper.hasTrackingLocation(context)) return null
        val appContext = context.applicationContext
        val lm = appContext.getSystemService(LocationManager::class.java) ?: run {
            onNoProviders(false)
            return null
        }

        val best = getBestLocation(appContext)
        val bestAcc = if (best != null && best.hasAccuracy() && best.accuracy > 0f) best.accuracy else 999f
        val bestAgeMs = if (best != null) locationAgeMs(best) else Long.MAX_VALUE
        val cachedImmediate = best?.takeIf { bestAgeMs <= 90_000L && bestAcc <= 100f }

        if (cachedImmediate != null) {
            onImmediateCached(cachedImmediate)
            if (isFreshHighPrecision(cachedImmediate, maxAgeMs = 15_000L, maxAccuracyMeters = 25f)) {
                return null
            }
        }

        val providers = supportedProviders(lm, includePassive = false)
        if (providers.isEmpty()) {
            onNoProviders(cachedImmediate != null)
            return null
        }

        if (cachedImmediate == null && isOffline(appContext)) {
            onOfflineWaiting()
        }

        return requestHighAccuracySingleFix(
            context = appContext,
            timeoutMs = timeoutMs,
            onFix = { location ->
                onHandleFinished()
                if (best != null && !isBetterLocation(location, best)) {
                    onRejectedWorseFix?.invoke()
                    return@requestHighAccuracySingleFix
                }
                val distMoved = if (cachedImmediate != null) {
                    val result = FloatArray(1)
                    Location.distanceBetween(
                        cachedImmediate.latitude,
                        cachedImmediate.longitude,
                        location.latitude,
                        location.longitude,
                        result
                    )
                    result[0]
                } else {
                    Float.MAX_VALUE
                }
                onFreshFix(location, cachedImmediate == null || distMoved >= 12f)
            },
            onTimeout = {
                onHandleFinished()
                if (cachedImmediate == null) {
                    onTimeoutFallback(best)
                }
            }
        )
    }

    /**
     * Resolves an intelligent starting center when live/cached GPS is unavailable,
     * checking cached fixes first, then device network/SIM/timezone region, and
     * finally falling back to Dubai (25.2048, 55.2708).
     */
    fun resolveFallbackStartCoordinates(context: Context): Pair<Double, Double> {
        getBestLocation(context)?.let { loc ->
            val lat = loc.latitude
            val lon = loc.longitude
            if (lat.isFinite() && lon.isFinite() && (lat != 0.0 || lon != 0.0)) {
                return lat to lon
            }
        }

        val tm = runCatching { context.getSystemService(TelephonyManager::class.java) }.getOrNull()
        val country = listOfNotNull(
            tm?.networkCountryIso?.trim()?.uppercase(Locale.US)?.takeIf { it.length == 2 },
            tm?.simCountryIso?.trim()?.uppercase(Locale.US)?.takeIf { it.length == 2 },
            Locale.getDefault().country.trim().uppercase(Locale.US).takeIf { it.length == 2 }
        ).firstOrNull().orEmpty()

        val tzId = TimeZone.getDefault().id
        return when {
            tzId == "Africa/Algiers" || country == "DZ" -> 36.7538 to 3.0588
            tzId == "Asia/Riyadh" || country == "SA" -> 24.7136 to 46.6753
            tzId == "Africa/Cairo" || country == "EG" -> 30.0444 to 31.2357
            tzId == "Africa/Casablanca" || country == "MA" -> 33.5731 to -7.5898
            tzId == "Africa/Tunis" || country == "TN" -> 36.8065 to 10.1815
            tzId == "Asia/Qatar" || country == "QA" -> 25.2854 to 51.5310
            tzId == "Asia/Kuwait" || country == "KW" -> 29.3759 to 47.9774
            tzId == "Europe/London" || country == "GB" -> 51.5072 to -0.1276
            tzId == "Europe/Paris" || country == "FR" -> 48.8566 to 2.3522
            else -> 25.2048 to 55.2708
        }
    }

    fun showEnableGpsDialog(
        context: Context,
        mandatoryForActiveTracking: Boolean = false,
        onOpenSettings: (() -> Unit)? = null,
        onDismissed: (() -> Unit)? = null
    ) {
        val msgRes = if (mandatoryForActiveTracking) {
            R.string.gps_mandatory_dialog_message
        } else {
            R.string.gps_enable_dialog_message
        }
        val contentView = LayoutInflater.from(context)
            .inflate(R.layout.dialog_gps_disabled_alert, null)
        contentView.findViewById<TextView>(R.id.tvGpsDialogTitle).setText(R.string.gps_disabled_banner_title)
        contentView.findViewById<TextView>(R.id.tvGpsDialogMessage).setText(msgRes)
        val btnTurnOn = contentView.findViewById<TextView>(R.id.btnGpsDialogTurnOn)
        val btnCancel = contentView.findViewById<TextView>(R.id.btnGpsDialogCancel)
        TransitionHelper.attachLuxuryPressFeedback(btnTurnOn)
        TransitionHelper.attachLuxuryPressFeedback(btnCancel)

        val dialog = MaterialAlertDialogBuilder(context)
            .setView(contentView)
            .setCancelable(!mandatoryForActiveTracking)
            .create()

        dialog.setOnCancelListener {
            onDismissed?.invoke()
        }
        btnTurnOn.setOnClickListener {
            dialog.dismiss()
            onOpenSettings?.invoke()
            runCatching {
                context.startActivity(buildLocationSettingsIntent())
            }
        }
        btnCancel.setOnClickListener {
            dialog.dismiss()
            onDismissed?.invoke()
        }

        val hostActivity = context as? Activity
        if (hostActivity == null || hostActivity.isFinishing || hostActivity.isDestroyed) {
            onDismissed?.invoke()
            return
        }

        dialog.show()
        dialog.window?.let { win ->
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val dm = context.resources.displayMetrics
            val maxW = (380f * dm.density).toInt()
            val horizMargin = (40f * dm.density).toInt()
            val targetW = minOf(maxW, (dm.widthPixels - horizMargin).coerceAtLeast((260f * dm.density).toInt()))
            win.setLayout(targetW, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }
}
