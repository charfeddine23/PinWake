package com.example.util

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.example.R
import com.example.data.local.entity.FavoriteCategory
import com.example.data.local.entity.GeoAlarmEntity

data class PlaceIconOption(
    val key: String,
    @DrawableRes val drawableRes: Int,
    @ColorRes val tintColorRes: Int,
    @StringRes val labelRes: Int
)

object PlaceIconCatalog {

    val options: List<PlaceIconOption> = listOf(
        PlaceIconOption("pin", R.drawable.ic_pin_wake, R.color.uber_blue, R.string.icon_label_pin),
        PlaceIconOption("home", R.drawable.ic_home, R.color.uber_green, R.string.icon_label_home),
        PlaceIconOption("work", R.drawable.ic_work, R.color.uber_amber_ink, R.string.icon_label_work),
        PlaceIconOption("station", R.drawable.ic_train, R.color.uber_blue, R.string.icon_label_station),
        PlaceIconOption("star", R.drawable.ic_star, R.color.uber_amber_ink, R.string.icon_label_star),
        PlaceIconOption("restaurant", R.drawable.ic_restaurant, R.color.uber_red, R.string.icon_label_restaurant),
        PlaceIconOption("fuel", R.drawable.ic_local_gas_station, R.color.uber_green, R.string.icon_label_fuel),
        PlaceIconOption("mosque", R.drawable.ic_mosque, R.color.uber_green, R.string.icon_label_mosque),
        PlaceIconOption("parking", R.drawable.ic_local_parking, R.color.uber_blue, R.string.icon_label_parking),
        PlaceIconOption("hospital", R.drawable.ic_local_hospital, R.color.uber_red, R.string.icon_label_hospital),
        PlaceIconOption("bell", R.drawable.ic_alarm_bell, R.color.text_primary, R.string.icon_label_bell)
    )

    fun optionForKey(key: String?): PlaceIconOption? {
        val clean = key?.trim()?.lowercase().orEmpty()
        if (clean.isEmpty()) return null
        return options.firstOrNull { it.key == clean }
    }

    fun resolveForAlarm(alarm: GeoAlarmEntity): PlaceIconOption {
        optionForKey(alarm.customIconKey)?.let { return it }
        return when (alarm.favoriteCategory) {
            FavoriteCategory.HOME -> options[1]
            FavoriteCategory.WORK -> options[2]
            FavoriteCategory.STATION -> options[3]
            FavoriteCategory.CUSTOM -> options[4]
            FavoriteCategory.NONE -> options[0]
        }
    }

    fun defaultKeyForCategory(category: FavoriteCategory): String = when (category) {
        FavoriteCategory.HOME -> "home"
        FavoriteCategory.WORK -> "work"
        FavoriteCategory.STATION -> "station"
        FavoriteCategory.CUSTOM -> "star"
        FavoriteCategory.NONE -> "pin"
    }
}
