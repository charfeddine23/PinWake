package com.example.util

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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

    /**
     * Queries all hardware and cached providers (prioritizing offline hardware GPS_PROVIDER).
     */
    @SuppressLint("MissingPermission")
    fun getBestLocation(context: Context): Location? {
        if (!PermissionHelper.hasTrackingLocation(context)) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null

        val gps = runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()
        val net = runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()
        val passive = runCatching { lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER) }.getOrNull()

        val candidates = listOfNotNull(gps, net, passive)
        if (candidates.isEmpty()) return null

        // Prefer freshest fix; break close ties in favor of direct satellite GPS
        val newest = candidates.maxByOrNull { it.time }!!
        return if (gps != null && newest.time - gps.time <= 15_000L) {
            gps
        } else {
            newest
        }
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
