package com.example.util

import android.content.Context

object CircleAlarmPreferences {

    private const val PREFS_NAME = "pin_wake_circle_alarm_prefs"
    private const val KEY_ACTIVE_CIRCLE_ALARM_ID = "active_circle_alarm_id"
    private const val KEY_ACTIVE_CIRCLE_IDS_CSV = "active_circle_alarm_ids_csv"
    private const val KEY_CUSTOM_LIST_NAMES = "custom_saved_list_names_v1"

    fun getActiveCircleAlarmId(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getLong(KEY_ACTIVE_CIRCLE_ALARM_ID, -1L)
    }

    fun setActiveCircleAlarmId(context: Context, alarmId: Long) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val updatedSet = getCircleAlarmIds(context).toMutableSet()
        if (alarmId > 0L) {
            updatedSet.add(alarmId)
        }
        prefs.edit()
            .putLong(KEY_ACTIVE_CIRCLE_ALARM_ID, alarmId)
            .putString(KEY_ACTIVE_CIRCLE_IDS_CSV, updatedSet.joinToString(","))
            .apply()
    }

    fun markCircleAlarmId(context: Context, alarmId: Long, isCircle: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val set = getCircleAlarmIds(context).toMutableSet()
        if (alarmId > 0L) {
            if (isCircle) set.add(alarmId) else set.remove(alarmId)
        }
        val activeId = getActiveCircleAlarmId(context)
        val nextActive = if (!isCircle && activeId == alarmId) -1L else if (isCircle) alarmId else activeId
        prefs.edit()
            .putLong(KEY_ACTIVE_CIRCLE_ALARM_ID, nextActive)
            .putString(KEY_ACTIVE_CIRCLE_IDS_CSV, set.joinToString(","))
            .apply()
    }

    fun clearActiveCircleAlarmId(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putLong(KEY_ACTIVE_CIRCLE_ALARM_ID, -1L).apply()
    }

    fun clearActiveCircleAlarmIdIfMatches(context: Context, alarmId: Long) {
        if (alarmId > 0L && getActiveCircleAlarmId(context) == alarmId) {
            clearActiveCircleAlarmId(context)
        }
    }

    fun getCircleAlarmIds(context: Context): Set<Long> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_ACTIVE_CIRCLE_IDS_CSV, "").orEmpty()
        val result = linkedSetOf<Long>()
        raw.split(',').forEach { token ->
            token.trim().toLongOrNull()?.takeIf { it > 0L }?.let { result.add(it) }
        }
        val primary = prefs.getLong(KEY_ACTIVE_CIRCLE_ALARM_ID, -1L)
        if (primary > 0L) result.add(primary)
        return result
    }

    fun isBuiltInDefaultListName(context: Context, rawName: String): Boolean {
        val clean = rawName.replace('\n', ' ').trim()
        if (clean.isEmpty()) return true
        val defaults = listOf(
            context.getString(com.example.R.string.lollipop_list_default),
            context.getString(com.example.R.string.lollipop_list_trips),
            context.getString(com.example.R.string.lollipop_list_food),
            context.getString(com.example.R.string.lollipop_list_shopping)
        )
        return defaults.any { it.equals(clean, ignoreCase = true) }
    }

    fun getCustomListNames(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_CUSTOM_LIST_NAMES, "").orEmpty()
        return raw.split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !isBuiltInDefaultListName(context, it) }
            .distinctBy { it.lowercase() }
    }

    fun addCustomListName(context: Context, rawName: String): String {
        val clean = rawName.replace('\n', ' ').trim().take(48)
        if (clean.isEmpty() || isBuiltInDefaultListName(context, clean)) return clean
        val existing = getCustomListNames(context).toMutableList()
        if (existing.none { it.equals(clean, ignoreCase = true) }) {
            existing.add(0, clean)
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CUSTOM_LIST_NAMES, existing.take(25).joinToString("\n"))
            .apply()
        return clean
    }
}
