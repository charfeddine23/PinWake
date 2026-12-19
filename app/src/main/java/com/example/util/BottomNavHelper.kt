package com.example.util

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.view.View
import android.widget.ImageView
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import com.example.MainActivity
import com.example.R
import com.example.ui.alarms.AlarmsActivity
import com.example.ui.history.TripsHistoryActivity
import com.example.ui.map.MapPickerActivity
import com.example.ui.settings.SettingsActivity
import com.example.util.liquidglass.GlassSelectionPillAnimator
import com.example.util.liquidglass.LiquidGlassHelper
import com.example.util.liquidglass.LiquidGlassSettings
import com.example.util.liquidglass.LiquidGlassSpec

enum class BottomNavTab {
    HOME,
    ALARMS,
    PIN_NEW,
    HISTORY,
    SETTINGS
}

object BottomNavHelper {

    fun bind(
        activity: Activity,
        rootView: View,
        activeTab: BottomNavTab,
        onPinNewClick: (() -> Unit)? = null,
        onHomeReclicked: (() -> Unit)? = null
    ) {
        val dock = rootView.findViewById<View>(R.id.bottomNavDock) ?: return
        val density = rootView.resources.displayMetrics.density
        val glassSnap = LiquidGlassSettings.getSnapshot(activity)
        val useGlass = glassSnap.liquidGlass
        val isDark = ThemeManager.isNightModeActive(activity)

        if (useGlass) {
            LiquidGlassHelper.applySurface(
                view = dock,
                isDark = isDark,
                cornerRadiusDp = 999f,
                shadowSpec = LiquidGlassSpec.ShadowSpec.Default
            )
        } else {
            dock.setBackgroundResource(R.drawable.bg_bottom_nav_dock)
            LiquidGlassHelper.clearRenderEffect(dock)
        }

        val activeBg = R.drawable.bg_bottom_nav_active
        val activeIconColor = if (useGlass) {
            LiquidGlassSpec.contentColor(isDark)
        } else {
            ContextCompat.getColor(activity, R.color.bottom_nav_icon_active)
        }
        val inactiveIconColor = if (useGlass) {
            android.graphics.Color.argb(
                158,
                android.graphics.Color.red(activeIconColor),
                android.graphics.Color.green(activeIconColor),
                android.graphics.Color.blue(activeIconColor)
            )
        } else {
            ContextCompat.getColor(activity, R.color.bottom_nav_icon_inactive)
        }
        val centerActionIconColor = ContextCompat.getColor(activity, R.color.uber_cta_ink)

        val homeTab = rootView.findViewById<View>(R.id.navTabHome)
        val homeBg = rootView.findViewById<View>(R.id.navTabHomeBg)
        val homeIcon = rootView.findViewById<ImageView>(R.id.ivNavTabHome)
        val homeLabel = rootView.findViewById<android.widget.TextView>(R.id.tvNavTabHome)

        val alarmsTab = rootView.findViewById<View>(R.id.navTabAlarms)
        val alarmsBg = rootView.findViewById<View>(R.id.navTabAlarmsBg)
        val alarmsIcon = rootView.findViewById<ImageView>(R.id.ivNavTabAlarms)
        val alarmsLabel = rootView.findViewById<android.widget.TextView>(R.id.tvNavTabAlarms)

        val pinTab = rootView.findViewById<View>(R.id.navTabPinNew)
        val pinBg = rootView.findViewById<View>(R.id.navTabPinNewBg)
        val pinIcon = rootView.findViewById<ImageView>(R.id.ivNavTabPinNew)
        val pinLabel = rootView.findViewById<android.widget.TextView>(R.id.tvNavTabPinNew)

        val historyTab = rootView.findViewById<View>(R.id.navTabHistory)
        val historyBg = rootView.findViewById<View>(R.id.navTabHistoryBg)
        val historyIcon = rootView.findViewById<ImageView>(R.id.ivNavTabHistory)
        val historyLabel = rootView.findViewById<android.widget.TextView>(R.id.tvNavTabHistory)

        val settingsTab = rootView.findViewById<View>(R.id.navTabSettings)
        val settingsBg = rootView.findViewById<View>(R.id.navTabSettingsBg)
        val settingsIcon = rootView.findViewById<ImageView>(R.id.ivNavTabSettings)
        val settingsLabel = rootView.findViewById<android.widget.TextView>(R.id.tvNavTabSettings)

        val tabVerticalPad = if (useGlass) (LiquidGlassSpec.TAB_VERTICAL_PADDING_DP * density).toInt() else 0
        val iconSizePx = if (useGlass) (LiquidGlassSpec.TAB_ICON_SIZE_DP * density).toInt() else (22f * density).toInt()
        val pillInsetPx = if (useGlass) (LiquidGlassSpec.PILL_INSET_DP * density).toInt() else 0

        listOf(homeTab, alarmsTab, pinTab, historyTab, settingsTab).forEach { tab ->
            tab?.setPadding(pillInsetPx, tabVerticalPad, pillInsetPx, tabVerticalPad)
        }
        listOf(homeIcon, alarmsIcon, historyIcon, settingsIcon).forEach { icon ->
            icon?.layoutParams?.let { lp ->
                if (lp.width != iconSizePx || lp.height != iconSizePx) {
                    lp.width = iconSizePx
                    lp.height = iconSizePx
                    icon.layoutParams = lp
                }
            }
        }

        fun styleTab(
            bg: View?,
            icon: ImageView?,
            label: android.widget.TextView?,
            isSelected: Boolean,
            isCenterAction: Boolean = false
        ) {
            if (isCenterAction) {
                bg?.setBackgroundResource(R.drawable.bg_luxury_glass_pill_active)
                icon?.let { ImageViewCompat.setImageTintList(it, ColorStateList.valueOf(centerActionIconColor)) }
                label?.setTextColor(activeIconColor)
            } else if (isSelected) {
                if (useGlass && bg != null) {
                    LiquidGlassHelper.applySurface(
                        view = bg,
                        isDark = isDark,
                        cornerRadiusDp = 999f,
                        shadowSpec = LiquidGlassSpec.ShadowSpec.Pill,
                        isIndicatorPill = true
                    )
                } else {
                    bg?.setBackgroundResource(activeBg)
                }
                icon?.let { ImageViewCompat.setImageTintList(it, ColorStateList.valueOf(activeIconColor)) }
                label?.setTextColor(activeIconColor)
            } else {
                bg?.background = null
                bg?.elevation = 0f
                bg?.let { LiquidGlassHelper.clearRenderEffect(it) }
                icon?.let { ImageViewCompat.setImageTintList(it, ColorStateList.valueOf(inactiveIconColor)) }
                label?.setTextColor(inactiveIconColor)
            }
        }

        styleTab(homeBg, homeIcon, homeLabel, activeTab == BottomNavTab.HOME)
        styleTab(alarmsBg, alarmsIcon, alarmsLabel, activeTab == BottomNavTab.ALARMS)
        styleTab(pinBg, pinIcon, pinLabel, activeTab == BottomNavTab.PIN_NEW, isCenterAction = true)
        styleTab(historyBg, historyIcon, historyLabel, activeTab == BottomNavTab.HISTORY)
        styleTab(settingsBg, settingsIcon, settingsLabel, activeTab == BottomNavTab.SETTINGS)

        homeTab?.let { TransitionHelper.attachLuxuryPressFeedback(it) }
        alarmsTab?.let { TransitionHelper.attachLuxuryPressFeedback(it) }
        pinTab?.let { TransitionHelper.attachLuxuryPressFeedback(it) }
        historyTab?.let { TransitionHelper.attachLuxuryPressFeedback(it) }
        settingsTab?.let { TransitionHelper.attachLuxuryPressFeedback(it) }

        homeTab?.setOnClickListener {
            if (useGlass && homeBg != null) GlassSelectionPillAnimator.pulseSelection(homeBg, isDark)
            if (activeTab == BottomNavTab.HOME) {
                onHomeReclicked?.invoke()
            } else {
                val intent = Intent(activity, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                TransitionHelper.startActivitySmooth(activity, intent)
                if (activity !is MainActivity) activity.finish()
            }
        }

        alarmsTab?.setOnClickListener {
            if (useGlass && alarmsBg != null) GlassSelectionPillAnimator.pulseSelection(alarmsBg, isDark)
            if (activeTab != BottomNavTab.ALARMS) {
                TransitionHelper.startActivitySmooth(activity, Intent(activity, AlarmsActivity::class.java))
                if (activity !is MainActivity) activity.finish()
            }
        }

        pinTab?.setOnClickListener {
            if (useGlass && pinBg != null) GlassSelectionPillAnimator.animatePillTransition(pinBg, isPressed = true)
            if (onPinNewClick != null) {
                onPinNewClick.invoke()
            } else {
                TransitionHelper.startActivitySmooth(activity, Intent(activity, MapPickerActivity::class.java))
            }
        }

        historyTab?.setOnClickListener {
            if (useGlass && historyBg != null) GlassSelectionPillAnimator.pulseSelection(historyBg, isDark)
            if (activeTab != BottomNavTab.HISTORY) {
                TransitionHelper.startActivitySmooth(activity, Intent(activity, TripsHistoryActivity::class.java))
                if (activity !is MainActivity) activity.finish()
            }
        }

        settingsTab?.setOnClickListener {
            if (useGlass && settingsBg != null) GlassSelectionPillAnimator.pulseSelection(settingsBg, isDark)
            if (activeTab != BottomNavTab.SETTINGS) {
                TransitionHelper.startActivitySmooth(activity, Intent(activity, SettingsActivity::class.java))
                if (activity !is MainActivity) activity.finish()
            }
        }
    }

    fun applyBottomInset(rootView: View, sysBottomInset: Int) {
        val dock = rootView.findViewById<View>(R.id.bottomNavDock) ?: return
        val density = rootView.resources.displayMetrics.density
        val useGlass = LiquidGlassSettings.isLiquidGlassEnabled(rootView.context)
        val lp = dock.layoutParams as? android.view.ViewGroup.MarginLayoutParams

        if (useGlass) {
            val gutterPx = (LiquidGlassSpec.NAV_BAR_GUTTER_DP * density).toInt()
            val liftPx = (LiquidGlassSpec.NAV_BAR_LIFT_DP * density).toInt()
            val floorPx = (LiquidGlassSpec.GESTURE_BAR_FLOOR_DP * density).toInt()
            val targetBottomMargin = maxOf(sysBottomInset, floorPx) + liftPx
            val targetHeight = (64f * density).toInt()

            if (lp != null) {
                var changed = false
                if (lp.height != targetHeight) {
                    lp.height = targetHeight
                    changed = true
                }
                if (lp.leftMargin != gutterPx || lp.rightMargin != gutterPx) {
                    lp.leftMargin = gutterPx
                    lp.rightMargin = gutterPx
                    changed = true
                }
                if (lp.bottomMargin != targetBottomMargin) {
                    lp.bottomMargin = targetBottomMargin
                    changed = true
                }
                if (changed) {
                    dock.layoutParams = lp
                }
            }
            val insetPad = (LiquidGlassSpec.PILL_INSET_DP * density).toInt()
            if (dock.paddingLeft != insetPad || dock.paddingRight != insetPad ||
                dock.paddingTop != 0 || dock.paddingBottom != 0
            ) {
                dock.setPadding(insetPad, 0, insetPad, 0)
            }
            return
        }

        val baseHeight = (64f * density).toInt()
        val targetHeight = baseHeight + sysBottomInset
        if (lp != null) {
            var changed = false
            if (lp.height != targetHeight) {
                lp.height = targetHeight
                changed = true
            }
            if (lp.leftMargin != 0 || lp.rightMargin != 0) {
                lp.leftMargin = 0
                lp.rightMargin = 0
                changed = true
            }
            if (lp.bottomMargin != 0) {
                lp.bottomMargin = 0
                changed = true
            }
            if (changed) {
                dock.layoutParams = lp
            }
        }
        if (dock.paddingBottom != sysBottomInset) {
            dock.setPadding((6f * density).toInt(), dock.paddingTop, (6f * density).toInt(), sysBottomInset)
        }
    }
}
