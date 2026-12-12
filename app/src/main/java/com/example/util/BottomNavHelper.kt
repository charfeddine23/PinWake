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
import eightbitlab.com.blurview.BlurTarget
import eightbitlab.com.blurview.BlurView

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
        blurTarget: BlurTarget?,
        activeTab: BottomNavTab,
        onPinNewClick: (() -> Unit)? = null,
        onHomeReclicked: (() -> Unit)? = null
    ) {
        val dock = rootView.findViewById<BlurView>(R.id.bottomNavDock) ?: return

        if (blurTarget != null) {
            dock.setupLiquidGlass(
                blurTarget = blurTarget,
                glassBackgroundRes = R.drawable.bg_bottom_nav_dock_glass,
                fallbackBackgroundRes = R.drawable.bg_bottom_nav_dock
            )
        } else {
            dock.setBackgroundResource(R.drawable.bg_bottom_nav_dock)
        }

        val activeBg = R.drawable.bg_bottom_nav_active
        val activeIconColor = ContextCompat.getColor(activity, R.color.bottom_nav_icon_active)
        val inactiveIconColor = ContextCompat.getColor(activity, R.color.bottom_nav_icon_inactive)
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

        fun styleTab(
            bg: View?,
            icon: ImageView?,
            label: android.widget.TextView?,
            isSelected: Boolean,
            isCenterAction: Boolean = false
        ) {
            if (isCenterAction) {
                bg?.setBackgroundResource(R.drawable.bg_pill_white_cta)
                icon?.let { ImageViewCompat.setImageTintList(it, ColorStateList.valueOf(centerActionIconColor)) }
                label?.setTextColor(activeIconColor)
            } else if (isSelected) {
                bg?.setBackgroundResource(activeBg)
                icon?.let { ImageViewCompat.setImageTintList(it, ColorStateList.valueOf(activeIconColor)) }
                label?.setTextColor(activeIconColor)
            } else {
                bg?.background = null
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
            if (activeTab != BottomNavTab.ALARMS) {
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
            if (activeTab != BottomNavTab.HISTORY) {
                TransitionHelper.startActivitySmooth(activity, Intent(activity, TripsHistoryActivity::class.java))
                if (activity !is MainActivity) activity.finish()
            }
        }

        settingsTab?.setOnClickListener {
            if (activeTab != BottomNavTab.SETTINGS) {
                TransitionHelper.startActivitySmooth(activity, Intent(activity, SettingsActivity::class.java))
                if (activity !is MainActivity) activity.finish()
            }
        }
    }

    fun applyBottomInset(rootView: View, sysBottomInset: Int) {
        val dock = rootView.findViewById<View>(R.id.bottomNavDock) ?: return
        val density = rootView.resources.displayMetrics.density
        val baseHeight = (64f * density).toInt()
        val targetHeight = baseHeight + sysBottomInset
        val lp = dock.layoutParams as? android.view.ViewGroup.MarginLayoutParams
        if (lp != null) {
            var changed = false
            if (lp.height != targetHeight) {
                lp.height = targetHeight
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
            dock.setPadding(dock.paddingLeft, dock.paddingTop, dock.paddingRight, sysBottomInset)
        }
    }
}
