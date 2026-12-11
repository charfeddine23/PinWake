package com.example.util

import android.content.Context
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.util.Locale

class NavigationRouteCache(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val listAdapter = moshi.adapter(CachedRouteBundle::class.java)

    @JsonClass(generateAdapter = true)
    data class CachedRouteBundle(
        val savedAtMs: Long,
        val routes: List<NavRoute>
    )

    fun save(
        points: List<NavPoint>,
        profile: TravelProfile,
        routes: List<NavRoute>
    ) {
        if (points.size < 2 || routes.isEmpty()) return
        val realRoutes = routes.filter { !it.isOfflineDirectFallback }
        if (realRoutes.isEmpty()) return

        val key = buildCacheKey(points, profile)
        val bundle = CachedRouteBundle(
            savedAtMs = System.currentTimeMillis(),
            routes = realRoutes.take(3)
        )
        runCatching {
            val json = listAdapter.toJson(bundle)
            val editor = prefs.edit()
            val allEntries = prefs.all
            val otherEntries = allEntries.entries
                .filter { it.key != KEY_LAST_KEY && it.key != key }
            if (otherEntries.size >= MAX_CACHED_ROUTES) {
                val sortedByOldest = otherEntries
                    .map { entry ->
                        val rawJson = entry.value as? String
                        val savedAt = rawJson?.let {
                            runCatching { listAdapter.fromJson(it)?.savedAtMs }.getOrNull()
                        } ?: 0L
                        entry.key to savedAt
                    }
                    .sortedBy { it.second }
                val evictCount = otherEntries.size - MAX_CACHED_ROUTES + 1
                sortedByOldest.take(evictCount).forEach { (oldKey, _) ->
                    editor.remove(oldKey)
                }
            }
            editor.putString(key, json)
                .putString(KEY_LAST_KEY, key)
                .apply()
        }
    }

    fun load(
        points: List<NavPoint>,
        profile: TravelProfile,
        maxAgeMs: Long = DEFAULT_MAX_AGE_MS
    ): List<NavRoute>? {
        if (points.size < 2) return null
        val key = buildCacheKey(points, profile)
        val raw = prefs.getString(key, null) ?: return null
        val bundle = runCatching { listAdapter.fromJson(raw) }.getOrNull() ?: return null
        if (System.currentTimeMillis() - bundle.savedAtMs > maxAgeMs) return null
        return bundle.routes.takeIf { it.isNotEmpty() }
    }

    companion object {
        private const val PREFS_NAME = "pin_wake_route_cache"
        private const val KEY_LAST_KEY = "last_route_key"
        private const val MAX_CACHED_ROUTES = 25
        private const val DEFAULT_MAX_AGE_MS = 24L * 60L * 60L * 1000L

        fun buildCacheKey(points: List<NavPoint>, profile: TravelProfile): String {
            val coordsKey = points.joinToString(";") { pt ->
                String.format(Locale.US, "%.4f,%.4f", pt.latitude, pt.longitude)
            }
            return "${profile.osrmProfile}:$coordsKey"
        }
    }
}
