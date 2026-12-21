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

        val backdropParent = dock.parent as? android.view.ViewGroup
        val backdropSource: View? = rootView.findViewById<View>(R.id.scrollSettings)
            ?: rootView.findViewById<View>(R.id.rvAlarmsPage)
            ?: rootView.findViewById<View>(R.id.rvTripsHistoryPage)

        if (useGlass) {
            LiquidGlassHelper.applySurface(
                view = dock,
                isDark = isDark,
                cornerRadiusDp = 999f,
                shadowSpec = LiquidGlassSpec.ShadowSpec.Default
            )
            if (backdropParent != null && backdropSource != null) {
                LiquidGlassHelper.attachOrUpdateLiveBackdrop(
                    parent = backdropParent,
                    overlayView = dock,
                    sourceView = backdropSource,
                    cornerRadiusDp = 999f
                )
            }
        } else {
            LiquidGlassHelper.resetSurface(dock, R.drawable.bg_bottom_nav_dock)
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
        val bgHeightPx = if (useGlass) (34f * density).toInt() else (30f * density).toInt()
        val pinBgHeightPx = if (useGlass) (34f * density).toInt() else (32f * density).toInt()
        val pillInsetPx = if (useGlass) (LiquidGlassSpec.PILL_INSET_DP * density).toInt() else 0

        listOf(homeTab, alarmsTab, pinTab, historyTab, settingsTab).forEach { tab ->
            if (tab != null && (tab.paddingLeft != pillInsetPx || tab.paddingRight != pillInsetPx ||
                    tab.paddingTop != tabVerticalPad || tab.paddingBottom != tabVerticalPad)
            ) {
                tab.setPadding(pillInsetPx, tabVerticalPad, pillInsetPx, tabVerticalPad)
            }
        }
        listOf(homeBg, alarmsBg, historyBg, settingsBg).forEach { bg ->
            bg?.layoutParams?.let { lp ->
                if (lp.height != bgHeightPx) {
                    lp.height = bgHeightPx
                    bg.layoutParams = lp
                }
            }
        }
        pinBg?.layoutParams?.let { lp ->
            if (lp.height != pinBgHeightPx) {
                lp.height = pinBgHeightPx
                pinBg.layoutParams = lp
            }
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
            bg?.let { GlassSelectionPillAnimator.cancelAndReset(it) }
            if (isCenterAction) {
                bg?.let { LiquidGlassHelper.resetSurface(it, R.drawable.bg_luxury_glass_pill_active) }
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
                    bg?.let { LiquidGlassHelper.resetSurface(it, activeBg) }
                }
                icon?.let { ImageViewCompat.setImageTintList(it, ColorStateList.valueOf(activeIconColor)) }
                label?.setTextColor(activeIconColor)
            } else {
                bg?.let {
                    it.background = null
                    LiquidGlassHelper.resetSurface(it, null)
                }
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
            if (activeTab == BottomNavTab.HOME) {
                if (useGlass && homeBg != null) GlassSelectionPillAnimator.pulseSelection(homeBg, isDark)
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
            if (activeTab == BottomNavTab.ALARMS) {
                if (useGlass && alarmsBg != null) GlassSelectionPillAnimator.pulseSelection(alarmsBg, isDark)
            } else {
                TransitionHelper.startActivitySmooth(activity, Intent(activity, AlarmsActivity::class.java))
                if (activity !is MainActivity) activity.finish()
            }
        }

        pinTab?.setOnClickListener {
            if (onPinNewClick != null) {
                onPinNewClick.invoke()
            } else {
                TransitionHelper.startActivitySmooth(activity, Intent(activity, MapPickerActivity::class.java))
            }
        }

        historyTab?.setOnClickListener {
            if (activeTab == BottomNavTab.HISTORY) {
                if (useGlass && historyBg != null) GlassSelectionPillAnimator.pulseSelection(historyBg, isDark)
            } else {
                TransitionHelper.startActivitySmooth(activity, Intent(activity, TripsHistoryActivity::class.java))
                if (activity !is MainActivity) activity.finish()
            }
        }

        settingsTab?.setOnClickListener {
            if (activeTab == BottomNavTab.SETTINGS) {
                if (useGlass && settingsBg != null) GlassSelectionPillAnimator.pulseSelection(settingsBg, isDark)
            } else {
                TransitionHelper.startActivitySmooth(activity, Intent(activity, SettingsActivity::class.java))
                if (activity !is MainActivity) activity.finish()
            }
        }
    }

    private const val CLASSIC_DOCK_HEIGHT_DP = 64f
    private const val GLASS_DOCK_HEIGHT_DP = 72f

    /**
     * Total vertical space (in px) occupied by the bottom nav dock from the bottom edge of the
     * screen, accounting for LiquidGlass floating lift/floor when enabled.
     */
    fun computeOccupiedBottomPx(context: android.content.Context, sysBottomInset: Int): Int {
        val density = context.resources.displayMetrics.density
        val useGlass = LiquidGlassSettings.isLiquidGlassEnabled(context)
        return if (useGlass) {
            val liftPx = (LiquidGlassSpec.NAV_BAR_LIFT_DP * density).toInt()
            val floorPx = (LiquidGlassSpec.GESTURE_BAR_FLOOR_DP * density).toInt()
            maxOf(sysBottomInset, floorPx) + liftPx + (GLASS_DOCK_HEIGHT_DP * density).toInt()
        } else {
            (CLASSIC_DOCK_HEIGHT_DP * density).toInt() + sysBottomInset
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
            val targetHeight = (GLASS_DOCK_HEIGHT_DP * density).toInt()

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

        val baseHeight = (CLASSIC_DOCK_HEIGHT_DP * density).toInt()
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
        val sidePad = (6f * density).toInt()
        if (dock.paddingLeft != sidePad || dock.paddingRight != sidePad || dock.paddingBottom != sysBottomInset) {
            dock.setPadding(sidePad, dock.paddingTop, sidePad, sysBottomInset)
        }
    }
}
