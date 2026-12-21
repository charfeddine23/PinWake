package com.example.util

import android.content.Context
import android.content.Intent
import com.example.R
import com.example.data.local.entity.GeoAlarmEntity
import java.util.Locale

object ShareTripHelper {

    fun buildAlarmShareText(
        context: Context,
        alarm: GeoAlarmEntity
    ): String {
        return buildDestinationShareText(
            context = context,
            title = alarm.title,
            latitude = alarm.latitude,
            longitude = alarm.longitude,
            radiusMeters = alarm.radiusMeters,
            distanceMeters = if (alarm.isActive) alarm.lastDistanceMeters else null
        )
    }

    fun buildDestinationShareText(
        context: Context,
        title: String,
        latitude: Double,
        longitude: Double,
        radiusMeters: Int,
        distanceMeters: Float? = null
    ): String {
        val mapUrl = String.format(
            Locale.US,
            "https://maps.google.com/?q=%.6f,%.6f",
            latitude,
            longitude
        )
        val radiusText = DistanceFormatter.formatRadiusBadge(context, radiusMeters)
        val safeTitle = title.ifBlank { context.getString(R.string.app_name) }
        return if (distanceMeters != null) {
            val remaining = DistanceFormatter.formatCompactDistance(context, distanceMeters)
            context.getString(R.string.share_trip_live_template, safeTitle, remaining, radiusText, mapUrl)
        } else {
            context.getString(R.string.share_destination_template, safeTitle, radiusText, mapUrl)
        }
    }

    fun buildLiveEtaShareText(
        context: Context,
        destinationTitle: String,
        destLatitude: Double,
        destLongitude: Double,
        remainingDistanceMeters: Float,
        etaText: String,
        arrivalClockText: String
    ): String {
        val mapUrl = String.format(
            Locale.US,
            "https://maps.google.com/?q=%.6f,%.6f",
            destLatitude,
            destLongitude
        )
        val safeTitle = destinationTitle.ifBlank { context.getString(R.string.app_name) }
        val remainingText = DistanceFormatter.formatCompactDistance(context, remainingDistanceMeters)
        return context.getString(
            R.string.share_live_eta_template,
            safeTitle,
            etaText,
            arrivalClockText,
            remainingText,
            mapUrl
        )
    }

    fun launchShareSheet(
        context: Context,
        text: String,
        chooserTitle: String
    ) {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
            if (context !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        runCatching {
            context.startActivity(chooser)
        }
    }
}
