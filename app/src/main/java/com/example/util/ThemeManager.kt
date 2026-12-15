package com.example.util

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.WindowCompat

enum class AppThemeMode(val prefValue: String) {
    DARK("dark"),
    LIGHT("light"),
    SYSTEM("system")
}

object ThemeManager {

    private const val PREFS_NAME = "pin_wake_prefs"
    private const val KEY_APP_THEME = "app_theme_mode"

    fun getSavedThemeMode(context: Context): AppThemeMode {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_APP_THEME, AppThemeMode.DARK.prefValue)
        return when (raw) {
            AppThemeMode.LIGHT.prefValue -> AppThemeMode.LIGHT
            AppThemeMode.SYSTEM.prefValue -> AppThemeMode.SYSTEM
            else -> AppThemeMode.DARK
        }
    }

    fun saveThemeMode(context: Context, mode: AppThemeMode, syncMapStyle: Boolean = true) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_APP_THEME, mode.prefValue)
            .apply()

        applyDelegateNightMode(mode)

        if (syncMapStyle && !OpenFreeMapStyles.isAutoDayNightEnabled(context)) {
            val targetMapStyle = when (mode) {
                AppThemeMode.LIGHT -> OpenFreeMapStyle.GOOGLE_LIGHT
                AppThemeMode.DARK -> OpenFreeMapStyle.GOOGLE_DARK
                AppThemeMode.SYSTEM -> {
                    val sysNight = (context.resources.configuration.uiMode and
                        Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
                    if (sysNight) OpenFreeMapStyle.GOOGLE_DARK else OpenFreeMapStyle.GOOGLE_LIGHT
                }
            }
            OpenFreeMapStyles.saveStyle(context, targetMapStyle)
        }
    }

    fun applySavedTheme(context: Context) {
        applyDelegateNightMode(getSavedThemeMode(context))
    }

    fun isNightModeActive(context: Context): Boolean {
        return when (getSavedThemeMode(context)) {
            AppThemeMode.DARK -> true
            AppThemeMode.LIGHT -> false
            AppThemeMode.SYSTEM ->
                (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
        }
    }

    fun applySystemBarIcons(
        activity: Activity,
        isLightBackground: Boolean = !isNightModeActive(activity),
        isLightNavBar: Boolean = isLightBackground
    ) {
        val window = activity.window ?: return
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = isLightBackground
        controller.isAppearanceLightNavigationBars = isLightNavBar
    }

    private fun applyDelegateNightMode(mode: AppThemeMode) {
        val delegateMode = when (mode) {
            AppThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
            AppThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            AppThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(delegateMode)
    }
}
