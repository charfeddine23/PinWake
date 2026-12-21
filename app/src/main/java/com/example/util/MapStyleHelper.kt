package com.example.util

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import com.example.R
import com.example.data.local.entity.FavoriteCategory
import com.example.data.local.entity.GeoAlarmEntity
import com.example.data.local.entity.RoadAlertEntity
import com.example.data.local.entity.RoadAlertType
import com.example.data.remote.dto.NominatimPlaceDto
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

object MapStyleHelper {

    const val BUILDINGS_3D_LAYER_ID = "pinwake-3d-buildings"
    private const val SOURCE_OPENMAPTILES = "openmaptiles"
    private const val SOURCE_LAYER_BUILDING = "building"
    private val styleFontStackCache = java.util.WeakHashMap<Style, Array<String>>()

    /**
     * Configures MapLibre for flagship Google Maps-like responsiveness, full-DPI sharpness,
     * zoom depth up to 21.0, smooth fling inertia, tilt, and rotation gestures.
     */
    fun configureHighPrecisionMap(
        context: Context,
        mapView: MapView,
        map: MapLibreMap,
        allowGestures: Boolean = true
    ) {
        map.setMinZoomPreference(2.0)
        map.setMaxZoomPreference(21.0)

        // Ensure view renders crisp full-density visuals without software-layer blurring
        mapView.isHorizontalScrollBarEnabled = false
        mapView.isVerticalScrollBarEnabled = false

        val density = context.resources.displayMetrics.density
        map.uiSettings.apply {
            isCompassEnabled = false
            isLogoEnabled = false
            isAttributionEnabled = false
            if (allowGestures) {
                isScrollGesturesEnabled = true
                isZoomGesturesEnabled = true
                isDoubleTapGesturesEnabled = true
                isQuickZoomGesturesEnabled = true
                isTiltGesturesEnabled = true
                isRotateGesturesEnabled = true
                isScaleVelocityAnimationEnabled = true
                isFlingVelocityAnimationEnabled = true
                isRotateVelocityAnimationEnabled = true
                setFocalPoint(null)
            } else {
                setAllGesturesEnabled(false)
            }
            // Keep pixelRatio awareness in mind via density; hardware acceleration handles native DPR
            if (density > 0f) {
                isDeselectMarkersOnTap = true
            }
        }
    }

    /**
     * Smooth 800ms EaseInOut-style camera jump to search results or user GPS location.
     */
    fun animateCameraSmooth(
        map: MapLibreMap,
        lat: Double,
        lon: Double,
        zoom: Double = 15.8,
        tilt: Double = 0.0,
        durationMs: Int = 800
    ) {
        val position = CameraPosition.Builder()
            .target(LatLng(lat, lon))
            .zoom(zoom.coerceIn(2.0, 21.0))
            .tilt(tilt)
            .build()
        map.animateCamera(
            CameraUpdateFactory.newCameraPosition(position),
            durationMs
        )
    }

    @SuppressLint("MissingPermission")
    fun disableLocationComponentSafely(context: Context, map: MapLibreMap?) {
        if (!PermissionHelper.hasTrackingLocation(context)) return
        runCatching {
            map?.locationComponent?.takeIf { it.isLocationComponentActivated }?.isLocationComponentEnabled = false
        }
    }

    /**
     * Transforms OpenFreeMap Liberty vector layers at runtime into Google Maps Dark or
     * Classic Light visual hierarchy with optional 3D extruded buildings.
     */
    fun applyGoogleNavigationStyling(
        style: Style,
        mode: OpenFreeMapStyle,
        enable3dBuildings: Boolean
    ) {
        if (!style.isFullyLoaded) return
        val isDark = mode.isDark

        if (isDark) {
            applyGoogleDarkPalette(style)
        } else {
            applyGoogleLightPalette(style)
        }

        configure3dBuildingsLayer(style, isDark = isDark, enabled = enable3dBuildings)
    }

    private fun applyGoogleDarkPalette(style: Style) {
        // Uber Night Obsidian canvas (#111317 base)
        style.getLayerAs<RasterLayer>("natural_earth")?.setProperties(
            PropertyFactory.visibility(Property.NONE)
        )

        style.getLayerAs<BackgroundLayer>("background")?.setProperties(
            PropertyFactory.backgroundColor("#111317")
        )

        // Urban land & subtle obsidian city blocks (#161920)
        setFillColor(style, "landuse_residential", "#161920", opacity = 0.85f)
        setFillColor(style, "landcover_sand", "#181B22")
        setFillColor(style, "aeroway_fill", "#171A21")
        setFillColor(style, "landuse_hospital", "#1C1A1D")
        setFillColor(style, "landuse_school", "#181B23")
        setFillColor(style, "landuse_cemetery", "#141D18")
        setFillColor(style, "landuse_track", "#181C24")

        // Deep midnight slate water bodies (#0B1726)
        setFillColor(style, "water", "#0B1726")
        setFillColor(style, "landcover_ice", "#142030")
        setLineColor(style, "waterway_river", "#122338")
        setLineColor(style, "waterway_other", "#112034")
        setLineColor(style, "waterway_tunnel", "#0E1B2B")

        // Muted dark emerald-charcoal parks (#132119)
        setFillColor(style, "park", "#132119")
        setFillColor(style, "landcover_wood", "#111E17")
        setFillColor(style, "landcover_grass", "#15241C")
        setFillColor(style, "landuse_pitch", "#16261E")
        setLineColor(style, "park_outline", "#1E3227")

        // Airport runways
        setLineColor(style, "aeroway_runway", "#262B36")
        setLineColor(style, "aeroway_taxiway", "#20242E")

        // Highways & Main Arteries (#2F3542 with #1D212A casings)
        val highwayFills = listOf(
            "road_motorway", "bridge_motorway", "tunnel_motorway",
            "road_trunk_primary", "bridge_trunk_primary", "tunnel_trunk_primary",
            "road_motorway_link", "bridge_motorway_link", "tunnel_motorway_link"
        )
        highwayFills.forEach { id ->
            val opacity = if (id.startsWith("tunnel_")) 0.70f else 1.0f
            setLineColor(style, id, "#2F3542", opacity = opacity)
        }

        val majorHighwayCasings = listOf(
            "road_motorway_casing", "bridge_motorway_casing", "tunnel_motorway_casing",
            "road_trunk_primary_casing", "bridge_trunk_primary_casing", "tunnel_trunk_primary_casing"
        )
        majorHighwayCasings.forEach { id ->
            setLineColor(style, id, "#1D212A", opacity = 0.85f)
        }

        val linkCasings = listOf(
            "road_motorway_link_casing", "bridge_motorway_link_casing", "tunnel_motorway_link_casing",
            "road_link_casing", "bridge_link_casing", "tunnel_link_casing"
        )
        linkCasings.forEach { id ->
            setLineColor(style, id, "#1A1E26", opacity = 0.80f)
        }

        // Secondary & Local Roads (#252A34 with #171A21 casings)
        val secondaryFills = listOf(
            "road_secondary_tertiary", "bridge_secondary_tertiary", "tunnel_secondary_tertiary",
            "road_minor", "bridge_street", "tunnel_minor",
            "road_link", "bridge_link", "tunnel_link",
            "road_service_track", "bridge_service_track", "tunnel_service_track"
        )
        secondaryFills.forEach { id ->
            val opacity = if (id.startsWith("tunnel_")) 0.65f else 1.0f
            setLineColor(style, id, "#252A34", opacity = opacity)
        }

        val secondaryCasings = listOf(
            "road_secondary_tertiary_casing", "bridge_secondary_tertiary_casing", "tunnel_secondary_tertiary_casing",
            "road_minor_casing", "bridge_street_casing", "tunnel_street_casing",
            "road_service_track_casing", "bridge_service_track_casing", "tunnel_service_track_casing",
            "bridge_path_pedestrian_casing"
        )
        secondaryCasings.forEach { id ->
            setLineColor(style, id, "#171A21", opacity = 0.85f)
        }

        val pedestrianPaths = listOf(
            "road_path_pedestrian", "bridge_path_pedestrian", "tunnel_path_pedestrian"
        )
        pedestrianPaths.forEach { id ->
            setLineColor(style, id, "#1E222B", opacity = 0.85f)
        }

        val railLayers = listOf(
            "road_major_rail", "bridge_major_rail", "tunnel_major_rail",
            "road_transit_rail", "bridge_transit_rail", "tunnel_transit_rail"
        )
        railLayers.forEach { id ->
            setLineColor(style, id, "#2A2F3B", opacity = 0.65f)
        }

        // Administrative boundaries
        listOf("boundary_2", "boundary_3", "boundary_disputed").forEach { id ->
            setLineColor(style, id, "#383F4E", opacity = 0.55f)
        }

        // 2D building footprint subtle fill (#1A1E26)
        setFillColor(style, "building", "#1A1E26", opacity = 0.90f)

        // Subtle high-legibility labels (#E5E7EB text, #111317 halo)
        style.layers.forEach { layer ->
            if (layer is SymbolLayer && !layer.id.startsWith("pinwake-")) {
                val textColor = when {
                    layer.id.startsWith("water") -> "#7CB3F4"
                    else -> "#E5E7EB"
                }
                val isHighwayName = layer.id.startsWith("highway-name") || layer.id.startsWith("highway_name")
                if (isHighwayName) {
                    layer.setProperties(
                        PropertyFactory.textColor(textColor),
                        PropertyFactory.textOpacity(0.92f),
                        PropertyFactory.textHaloColor("#111317"),
                        PropertyFactory.textHaloWidth(1.8f),
                        PropertyFactory.textHaloBlur(0.4f)
                    )
                } else {
                    layer.setProperties(
                        PropertyFactory.textColor(textColor),
                        PropertyFactory.textOpacity(0.92f),
                        PropertyFactory.textHaloColor("#111317"),
                        PropertyFactory.textHaloWidth(2.0f),
                        PropertyFactory.textHaloBlur(0.3f),
                        PropertyFactory.textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_VIEWPORT),
                        PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT)
                    )
                }
            }
        }
    }

    private fun applyGoogleLightPalette(style: Style) {
        // Uber Rider crisp neutral grey-white map canvas (#F2F3F5)
        style.getLayerAs<RasterLayer>("natural_earth")?.setProperties(
            PropertyFactory.visibility(Property.NONE)
        )

        style.getLayerAs<BackgroundLayer>("background")?.setProperties(
            PropertyFactory.backgroundColor("#F2F3F5")
        )

        setFillColor(style, "landuse_residential", "#EAECEF", opacity = 0.80f)
        setFillColor(style, "landcover_sand", "#F2EFE8")
        setFillColor(style, "aeroway_fill", "#E6E8ED")
        setFillColor(style, "landuse_hospital", "#F9EAEB")
        setFillColor(style, "landuse_school", "#EEEFF4")
        setFillColor(style, "landuse_cemetery", "#E1EFE7")
        setFillColor(style, "landuse_track", "#EAECEF")

        // Crisp sky-blue water bodies
        setFillColor(style, "water", "#C2DCFC")
        setFillColor(style, "landcover_ice", "#EAF3FE")
        setLineColor(style, "waterway_river", "#B0D1FB")
        setLineColor(style, "waterway_other", "#BCD9FC")
        setLineColor(style, "waterway_tunnel", "#D3E6FD")

        // Subtle mint parks
        setFillColor(style, "park", "#DDF2E5")
        setFillColor(style, "landcover_wood", "#D3ECDD")
        setFillColor(style, "landcover_grass", "#E4F5EB")
        setFillColor(style, "landuse_pitch", "#D8EFE2")
        setLineColor(style, "park_outline", "#BBE0CB")

        setLineColor(style, "aeroway_runway", "#D4D7DF")
        setLineColor(style, "aeroway_taxiway", "#E2E5EC")

        // Crisp Pure White Motorways & Streets with neutral casings so Uber Blue routes pop
        listOf(
            "road_motorway", "bridge_motorway", "tunnel_motorway",
            "road_motorway_link", "bridge_motorway_link", "tunnel_motorway_link"
        ).forEach { id ->
            val isTunnel = id.startsWith("tunnel_")
            setLineColor(style, id, "#FFFFFF", opacity = if (isTunnel) 0.78f else 1.0f)
        }

        listOf(
            "road_motorway_casing", "bridge_motorway_casing", "tunnel_motorway_casing",
            "road_motorway_link_casing", "bridge_motorway_link_casing", "tunnel_motorway_link_casing"
        ).forEach { id ->
            setLineColor(style, id, "#D6DBE3", opacity = 0.96f)
        }

        listOf(
            "road_trunk_primary", "bridge_trunk_primary", "tunnel_trunk_primary"
        ).forEach { id ->
            val isTunnel = id.startsWith("tunnel_")
            setLineColor(style, id, "#FFFFFF", opacity = if (isTunnel) 0.78f else 1.0f)
        }

        listOf(
            "road_trunk_primary_casing", "bridge_trunk_primary_casing", "tunnel_trunk_primary_casing"
        ).forEach { id ->
            setLineColor(style, id, "#DCE0E7", opacity = 0.94f)
        }

        listOf(
            "road_secondary_tertiary", "bridge_secondary_tertiary", "tunnel_secondary_tertiary",
            "road_minor", "bridge_street", "tunnel_minor",
            "road_link", "bridge_link", "tunnel_link",
            "road_service_track", "bridge_service_track", "tunnel_service_track"
        ).forEach { id ->
            val opacity = if (id.startsWith("tunnel_")) 0.72f else 1.0f
            setLineColor(style, id, "#FFFFFF", opacity = opacity)
        }

        listOf(
            "road_secondary_tertiary_casing", "bridge_secondary_tertiary_casing", "tunnel_secondary_tertiary_casing",
            "road_link_casing", "bridge_link_casing", "tunnel_link_casing"
        ).forEach { id ->
            setLineColor(style, id, "#E0E4EB", opacity = 1.0f)
        }

        listOf(
            "road_minor_casing", "bridge_street_casing", "tunnel_street_casing",
            "road_service_track_casing", "bridge_service_track_casing", "tunnel_service_track_casing",
            "bridge_path_pedestrian_casing"
        ).forEach { id ->
            setLineColor(style, id, "#E6E9EF", opacity = 1.0f)
        }

        listOf("road_path_pedestrian", "bridge_path_pedestrian", "tunnel_path_pedestrian").forEach { id ->
            setLineColor(style, id, "#F7F8FA", opacity = 0.95f)
        }

        listOf(
            "road_major_rail", "bridge_major_rail", "tunnel_major_rail",
            "road_transit_rail", "bridge_transit_rail", "tunnel_transit_rail"
        ).forEach { id ->
            setLineColor(style, id, "#CED4DF", opacity = 0.78f)
        }

        listOf("boundary_2", "boundary_3", "boundary_disputed").forEach { id ->
            setLineColor(style, id, "#B8BFC9", opacity = 0.65f)
        }

        setFillColor(style, "building", "#E5E8EE", opacity = 0.90f)

        style.layers.forEach { layer ->
            if (layer is SymbolLayer && !layer.id.startsWith("pinwake-")) {
                val isHighwayName = layer.id.startsWith("highway-name") || layer.id.startsWith("highway_name")
                val textColor = when {
                    layer.id.startsWith("water") -> "#276EF1"
                    layer.id.contains("park") -> "#05944F"
                    isHighwayName -> "#545454"
                    layer.id.startsWith("place") || layer.id.startsWith("label_city") -> "#1F2937"
                    else -> "#545454"
                }
                if (isHighwayName) {
                    layer.setProperties(
                        PropertyFactory.textColor(textColor),
                        PropertyFactory.textOpacity(0.95f),
                        PropertyFactory.textHaloColor("#FFFFFF"),
                        PropertyFactory.textHaloWidth(1.9f),
                        PropertyFactory.textHaloBlur(0.35f)
                    )
                } else {
                    layer.setProperties(
                        PropertyFactory.textColor(textColor),
                        PropertyFactory.textOpacity(0.95f),
                        PropertyFactory.textHaloColor("#FFFFFF"),
                        PropertyFactory.textHaloWidth(2.0f),
                        PropertyFactory.textHaloBlur(0.3f),
                        PropertyFactory.textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_VIEWPORT),
                        PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT)
                    )
                }
            }
        }
    }

    private fun configure3dBuildingsLayer(style: Style, isDark: Boolean, enabled: Boolean) {
        // Hide stock Liberty 3D building layer to prevent duplicate z-fighting extrusions
        style.getLayer("building-3d")?.setProperties(
            PropertyFactory.visibility(Property.NONE)
        )

        if (style.getSource(SOURCE_OPENMAPTILES) == null) return

        val extrusionColor = if (isDark) "#222732" else "#E3E6EC"
        val extrusionOpacity = if (isDark) 0.60f else 0.72f
        val firstSymbolLayerId = style.layers.firstOrNull { it is SymbolLayer }?.id

        val existing = style.getLayerAs<FillExtrusionLayer>(BUILDINGS_3D_LAYER_ID)
        if (existing != null) {
            existing.minZoom = 15f
            existing.setProperties(
                PropertyFactory.visibility(if (enabled) Property.VISIBLE else Property.NONE),
                PropertyFactory.fillExtrusionColor(extrusionColor),
                PropertyFactory.fillExtrusionOpacity(extrusionOpacity),
                PropertyFactory.fillExtrusionVerticalGradient(true)
            )
            // Ensure 3D extrusions stay strictly below ALL SymbolLayers so names never get buried
            if (firstSymbolLayerId != null) {
                val currentIdx = style.layers.indexOfFirst { it.id == BUILDINGS_3D_LAYER_ID }
                val firstSymbolIdx = style.layers.indexOfFirst { it.id == firstSymbolLayerId }
                if (currentIdx >= 0 && firstSymbolIdx >= 0 && currentIdx > firstSymbolIdx) {
                    style.removeLayer(BUILDINGS_3D_LAYER_ID)
                    style.addLayerBelow(existing, firstSymbolLayerId)
                }
            }
            return
        }

        val extrusionLayer = FillExtrusionLayer(BUILDINGS_3D_LAYER_ID, SOURCE_OPENMAPTILES).apply {
            sourceLayer = SOURCE_LAYER_BUILDING
            minZoom = 15f
            setProperties(
                PropertyFactory.visibility(if (enabled) Property.VISIBLE else Property.NONE),
                PropertyFactory.fillExtrusionColor(extrusionColor),
                PropertyFactory.fillExtrusionOpacity(extrusionOpacity),
                PropertyFactory.fillExtrusionHeight(
                    Expression.coalesce(
                        Expression.get("render_height"),
                        Expression.literal(10.0)
                    )
                ),
                PropertyFactory.fillExtrusionBase(
                    Expression.coalesce(
                        Expression.get("render_min_height"),
                        Expression.literal(0.0)
                    )
                ),
                PropertyFactory.fillExtrusionVerticalGradient(true)
            )
        }

        // Insert strictly below the first SymbolLayer so ALL road, building & POI names render on top
        when {
            firstSymbolLayerId != null ->
                style.addLayerBelow(extrusionLayer, firstSymbolLayerId)
            style.getLayer("boundary_3") != null ->
                style.addLayerBelow(extrusionLayer, "boundary_3")
            else ->
                style.addLayer(extrusionLayer)
        }
    }

    /**
     * Installs or updates a translucent cyan (Dark) or Google Maps blue (Day) geofence circle.
     */
    fun ensureGeofenceCircleLayers(
        style: Style,
        sourceId: String,
        fillLayerId: String,
        lineLayerId: String,
        features: FeatureCollection,
        isDark: Boolean = true
    ) {
        val fillColorHex = if (isDark) "#4A88F5" else "#276EF1"
        val lineColorHex = if (isDark) "#6BA0F8" else "#1E54B7"

        val existingSource = style.getSourceAs<GeoJsonSource>(sourceId)
        if (existingSource == null) {
            style.addSource(GeoJsonSource(sourceId, features))
        } else {
            existingSource.setGeoJson(features)
        }

        val firstMapLabelId = style.layers.firstOrNull {
            it is SymbolLayer && !it.id.startsWith("pinwake-")
        }?.id

        val existingFill = style.getLayerAs<FillLayer>(fillLayerId)
        if (existingFill == null) {
            val fillLayer = FillLayer(fillLayerId, sourceId).apply {
                setProperties(
                    PropertyFactory.fillColor(fillColorHex),
                    PropertyFactory.fillOpacity(0.16f)
                )
            }
            if (firstMapLabelId != null) {
                style.addLayerBelow(fillLayer, firstMapLabelId)
            } else {
                style.addLayer(fillLayer)
            }
        } else {
            existingFill.setProperties(PropertyFactory.fillColor(fillColorHex))
        }

        val existingLine = style.getLayerAs<LineLayer>(lineLayerId)
        if (existingLine == null) {
            val lineLayer = LineLayer(lineLayerId, sourceId).apply {
                setProperties(
                    PropertyFactory.lineColor(lineColorHex),
                    PropertyFactory.lineWidth(2.6f),
                    PropertyFactory.lineOpacity(0.95f)
                )
            }
            if (firstMapLabelId != null) {
                style.addLayerBelow(lineLayer, firstMapLabelId)
            } else {
                style.addLayer(lineLayer)
            }
        } else {
            existingLine.setProperties(PropertyFactory.lineColor(lineColorHex))
        }
    }

    /**
     * Installs, updates, or hides a dynamic route LineLayer between current user GPS
     * coordinates and the destination pin. Hidden with zero geometry when disabled.
     */
    fun ensureNavigationRouteLineLayer(
        style: Style,
        sourceId: String,
        lineLayerId: String,
        fromLat: Double?,
        fromLon: Double?,
        toLat: Double?,
        toLon: Double?,
        visible: Boolean,
        belowLayerId: String? = null,
        isDark: Boolean = true
    ) {
        if (!style.isFullyLoaded) return
        val routeColorHex = if (isDark) "#4A88F5" else "#276EF1"

        val hasValidRoute = visible &&
            fromLat != null &&
            fromLon != null &&
            toLat != null &&
            toLon != null &&
            !fromLat.isNaN() &&
            !fromLon.isNaN() &&
            !toLat.isNaN() &&
            !toLon.isNaN()

        val collection = if (
            visible &&
            fromLat != null &&
            fromLon != null &&
            toLat != null &&
            toLon != null &&
            !fromLat.isNaN() &&
            !fromLon.isNaN() &&
            !toLat.isNaN() &&
            !toLon.isNaN()
        ) {
            val line = LineString.fromLngLats(
                listOf(
                    Point.fromLngLat(fromLon, fromLat),
                    Point.fromLngLat(toLon, toLat)
                )
            )
            FeatureCollection.fromFeature(Feature.fromGeometry(line))
        } else {
            FeatureCollection.fromFeatures(emptyList())
        }

        val existingSource = style.getSourceAs<GeoJsonSource>(sourceId)
        if (existingSource == null) {
            style.addSource(GeoJsonSource(sourceId, collection))
        } else {
            existingSource.setGeoJson(collection)
        }

        val visibilityProp = PropertyFactory.visibility(
            if (hasValidRoute) Property.VISIBLE else Property.NONE
        )
        val existingLayer = style.getLayerAs<LineLayer>(lineLayerId)
        if (existingLayer != null) {
            existingLayer.setProperties(
                visibilityProp,
                PropertyFactory.lineColor(routeColorHex),
                PropertyFactory.lineOpacity(if (hasValidRoute) 0.92f else 0f)
            )
            return
        }

        val routeLayer = LineLayer(lineLayerId, sourceId).apply {
            setProperties(
                PropertyFactory.lineColor(routeColorHex),
                PropertyFactory.lineWidth(3.6f),
                PropertyFactory.lineOpacity(if (hasValidRoute) 0.92f else 0f),
                PropertyFactory.lineDasharray(arrayOf(2.4f, 1.4f)),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                visibilityProp
            )
        }

        val anchorBelowId = belowLayerId?.takeIf { style.getLayer(it) != null }
            ?: style.layers.firstOrNull {
                it is SymbolLayer && !it.id.startsWith("pinwake-")
            }?.id

        if (anchorBelowId != null) {
            style.addLayerBelow(routeLayer, anchorBelowId)
        } else {
            style.addLayer(routeLayer)
        }
    }

    /**
     * Installs or updates a multi-point turn-by-turn route polyline with dark casing
     * (#0E7490 Dark / #0D47A1 Day) and bright foreground (#22D3EE Dark / #1A73E8 Google Nav Blue Day),
     * or dashed styling for offline direct mode.
     */
    fun ensureNavigationPolylineLayers(
        style: Style,
        sourceId: String,
        casingLayerId: String,
        lineLayerId: String,
        points: List<Point>,
        isDashed: Boolean,
        visible: Boolean,
        belowLayerId: String? = null,
        isDark: Boolean = true
    ) {
        if (!style.isFullyLoaded) return
        val casingColorHex = if (isDark) "#1646A6" else "#1E40AF"
        val lineColorHex = if (isDark) "#4A88F5" else "#276EF1"

        val hasValidRoute = visible && points.size >= 2
        val collection = if (hasValidRoute) {
            FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(points)))
        } else {
            FeatureCollection.fromFeatures(emptyList())
        }

        val existingSource = style.getSourceAs<GeoJsonSource>(sourceId)
        if (existingSource == null) {
            style.addSource(GeoJsonSource(sourceId, collection))
        } else {
            existingSource.setGeoJson(collection)
        }

        val visibilityProp = PropertyFactory.visibility(
            if (hasValidRoute) Property.VISIBLE else Property.NONE
        )

        val anchorBelowId = belowLayerId?.takeIf { style.getLayer(it) != null }
            ?: style.layers.firstOrNull {
                it is SymbolLayer && !it.id.startsWith("pinwake-")
            }?.id

        val existingCasing = style.getLayerAs<LineLayer>(casingLayerId)
        if (existingCasing != null) {
            existingCasing.setProperties(
                visibilityProp,
                PropertyFactory.lineColor(casingColorHex),
                PropertyFactory.lineOpacity(if (hasValidRoute && !isDashed) 0.90f else 0f)
            )
        } else {
            val casingLayer = LineLayer(casingLayerId, sourceId).apply {
                setProperties(
                    PropertyFactory.lineColor(casingColorHex),
                    PropertyFactory.lineWidth(8.0f),
                    PropertyFactory.lineOpacity(if (hasValidRoute && !isDashed) 0.90f else 0f),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    visibilityProp
                )
            }
            if (anchorBelowId != null) {
                style.addLayerBelow(casingLayer, anchorBelowId)
            } else {
                style.addLayer(casingLayer)
            }
        }

        val dashArray = if (isDashed) arrayOf(2.4f, 1.5f) else arrayOf(1f, 0f)
        val existingLine = style.getLayerAs<LineLayer>(lineLayerId)
        if (existingLine != null) {
            existingLine.setProperties(
                visibilityProp,
                PropertyFactory.lineColor(lineColorHex),
                PropertyFactory.lineOpacity(if (hasValidRoute) 0.96f else 0f),
                PropertyFactory.lineWidth(if (isDashed) 3.8f else 4.8f),
                PropertyFactory.lineDasharray(dashArray)
            )
        } else {
            val routeLayer = LineLayer(lineLayerId, sourceId).apply {
                setProperties(
                    PropertyFactory.lineColor(lineColorHex),
                    PropertyFactory.lineWidth(if (isDashed) 3.8f else 4.8f),
                    PropertyFactory.lineOpacity(if (hasValidRoute) 0.96f else 0f),
                    PropertyFactory.lineDasharray(dashArray),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    visibilityProp
                )
            }
            if (anchorBelowId != null) {
                style.addLayerBelow(routeLayer, anchorBelowId)
            } else {
                style.addLayer(routeLayer)
            }
        }
    }

    fun createGeodesicCircleFeature(
        lat: Double,
        lon: Double,
        radiusMeters: Int,
        steps: Int = 72
    ): Feature {
        val earthRadiusMeters = 6371008.8
        val latRad = Math.toRadians(lat)
        val lonRad = Math.toRadians(lon)
        val angularDistance = radiusMeters.toDouble() / earthRadiusMeters

        val ring = ArrayList<Point>(steps + 1)
        for (i in 0..steps) {
            val bearing = 2.0 * Math.PI * (i % steps) / steps
            val pointLat = asin(
                sin(latRad) * cos(angularDistance) +
                    cos(latRad) * sin(angularDistance) * cos(bearing)
            )
            val pointLon = lonRad + atan2(
                sin(bearing) * sin(angularDistance) * cos(latRad),
                cos(angularDistance) - sin(latRad) * sin(pointLat)
            )
            ring.add(Point.fromLngLat(Math.toDegrees(pointLon), Math.toDegrees(pointLat)))
        }
        return Feature.fromGeometry(Polygon.fromLngLats(listOf(ring)))
    }

    /**
     * Renders permanent pin symbols on the map for all pinned destinations (Home, Work, Station,
     * Custom, and standard Wake Pins) with category-specific icons and colors.
     */
    fun ensureSavedPlaceMarkersLayer(
        context: Context,
        style: Style,
        sourceId: String,
        haloLayerId: String,
        symbolLayerId: String,
        favorites: List<GeoAlarmEntity>,
        isDark: Boolean
    ) {
        if (!style.isFullyLoaded) return

        registerFavoriteMarkerImages(context, style)

        val features = favorites.map { place ->
            val customIconOpt = PlaceIconCatalog.optionForKey(place.customIconKey)
            val iconId = if (customIconOpt != null) {
                "$MARKER_IMAGE_CUSTOM_PREFIX${customIconOpt.key}"
            } else {
                when (place.favoriteCategory) {
                    FavoriteCategory.HOME -> MARKER_IMAGE_HOME
                    FavoriteCategory.WORK -> MARKER_IMAGE_WORK
                    FavoriteCategory.STATION -> MARKER_IMAGE_STATION
                    FavoriteCategory.CUSTOM -> MARKER_IMAGE_CUSTOM
                    FavoriteCategory.NONE -> MARKER_IMAGE_ALARM
                }
            }
            val label = buildSavedPlaceLabel(context, place)
            Feature.fromGeometry(Point.fromLngLat(place.longitude, place.latitude)).apply {
                addStringProperty("icon", iconId)
                addStringProperty("label", label)
                addStringProperty("category", place.favoriteCategory.name)
                addStringProperty("activeState", if (place.isActive) "1" else "0")
                addNumberProperty("alarmId", place.id)
            }
        }
        val collection = FeatureCollection.fromFeatures(features)

        val existingSource = style.getSourceAs<GeoJsonSource>(sourceId)
        if (existingSource == null) {
            style.addSource(GeoJsonSource(sourceId, collection))
        } else {
            existingSource.setGeoJson(collection)
        }

        val categoryHaloColorExpr = Expression.match(
            Expression.get("category"),
            Expression.color(Color.parseColor("#E11900")),
            Expression.stop("HOME", Expression.color(Color.parseColor("#05944F"))),
            Expression.stop("WORK", Expression.color(Color.parseColor("#276EF1"))),
            Expression.stop("STATION", Expression.color(Color.parseColor("#000000"))),
            Expression.stop("CUSTOM", Expression.color(Color.parseColor("#05944F")))
        )
        val haloRadiusExpr = Expression.match(
            Expression.get("activeState"),
            Expression.literal(16f),
            Expression.stop("1", Expression.literal(22f))
        )
        val haloOpacityExpr = Expression.match(
            Expression.get("activeState"),
            Expression.literal(0.14f),
            Expression.stop("1", Expression.literal(0.24f))
        )

        if (style.getLayer(haloLayerId) == null) {
            style.addLayer(
                CircleLayer(haloLayerId, sourceId).apply {
                    setProperties(
                        PropertyFactory.circleRadius(haloRadiusExpr),
                        PropertyFactory.circleColor(categoryHaloColorExpr),
                        PropertyFactory.circleOpacity(haloOpacityExpr),
                        PropertyFactory.circleStrokeWidth(1.5f),
                        PropertyFactory.circleStrokeColor(categoryHaloColorExpr),
                        PropertyFactory.circleStrokeOpacity(0.68f)
                    )
                }
            )
        } else {
            style.getLayerAs<CircleLayer>(haloLayerId)?.setProperties(
                PropertyFactory.circleRadius(haloRadiusExpr),
                PropertyFactory.circleColor(categoryHaloColorExpr),
                PropertyFactory.circleOpacity(haloOpacityExpr),
                PropertyFactory.circleStrokeColor(categoryHaloColorExpr)
            )
        }

        // 1. Icon-only SymbolLayer: crisp pure-white disc pin matching reference screenshot
        val existingIconLayer = style.getLayerAs<SymbolLayer>(symbolLayerId)
        if (existingIconLayer == null) {
            style.addLayer(
                SymbolLayer(symbolLayerId, sourceId).apply {
                    setProperties(
                        PropertyFactory.iconImage(Expression.get("icon")),
                        PropertyFactory.iconAnchor(Property.ICON_ANCHOR_CENTER),
                        PropertyFactory.iconOffset(arrayOf(0f, 0f)),
                        PropertyFactory.iconAllowOverlap(true),
                        PropertyFactory.iconIgnorePlacement(true)
                    )
                }
            )
        } else {
            existingIconLayer.setProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_CENTER),
                PropertyFactory.iconOffset(arrayOf(0f, 0f)),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
        }

        // 2. Text-only SymbolLayer above the circular pin marker
        val labelLayerId = "$symbolLayerId-labels"
        val textColor = if (isDark) "#FFFFFF" else "#000000"
        val haloColor = if (isDark) "#111317" else "#FFFFFF"
        val styleFontStack = resolveStyleFontStack(style)
        val existingLabelLayer = style.getLayerAs<SymbolLayer>(labelLayerId)
        if (existingLabelLayer == null) {
            style.addLayer(
                SymbolLayer(labelLayerId, sourceId).apply {
                    setProperties(
                        PropertyFactory.textField(Expression.get("label")),
                        PropertyFactory.textFont(styleFontStack),
                        PropertyFactory.textAnchor(Property.TEXT_ANCHOR_BOTTOM),
                        PropertyFactory.textOffset(arrayOf(0f, -1.45f)),
                        PropertyFactory.textSize(12f),
                        PropertyFactory.textColor(textColor),
                        PropertyFactory.textHaloColor(haloColor),
                        PropertyFactory.textHaloWidth(1.8f),
                        PropertyFactory.textHaloBlur(0.3f),
                        PropertyFactory.textAllowOverlap(true),
                        PropertyFactory.textIgnorePlacement(true),
                        PropertyFactory.textOptional(true)
                    )
                }
            )
        } else {
            existingLabelLayer.setProperties(
                PropertyFactory.textFont(styleFontStack),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_BOTTOM),
                PropertyFactory.textOffset(arrayOf(0f, -1.45f)),
                PropertyFactory.textColor(textColor),
                PropertyFactory.textHaloColor(haloColor)
            )
        }
    }

    private fun resolveStyleFontStack(style: Style): Array<String> {
        synchronized(styleFontStackCache) {
            styleFontStackCache[style]?.let { return it }
        }
        for (layer in style.layers) {
            if (layer is SymbolLayer && !layer.id.startsWith("pinwake-")) {
                val fonts = layer.textFont.value
                if (fonts != null && fonts.isNotEmpty()) {
                    synchronized(styleFontStackCache) {
                        styleFontStackCache[style] = fonts
                    }
                    return fonts
                }
            }
        }
        val fallback = arrayOf("Noto Sans Bold", "Noto Sans Regular")
        synchronized(styleFontStackCache) {
            styleFontStackCache[style] = fallback
        }
        return fallback
    }

    private fun buildSavedPlaceLabel(context: Context, place: GeoAlarmEntity): String {
        val categoryLabel = when (place.favoriteCategory) {
            FavoriteCategory.HOME -> context.getString(R.string.fav_home)
            FavoriteCategory.WORK -> context.getString(R.string.fav_work)
            FavoriteCategory.STATION -> context.getString(R.string.fav_station)
            FavoriteCategory.CUSTOM -> context.getString(R.string.fav_custom)
            FavoriteCategory.NONE -> ""
        }
        val cleanTitle = NominatimPlaceDto.stripUnsupportedGlyphs(place.title)
            .ifBlank { place.title.trim() }
        return when {
            categoryLabel.isBlank() -> cleanTitle
            cleanTitle.isBlank() || cleanTitle.equals(categoryLabel, ignoreCase = true) -> categoryLabel
            else -> "$categoryLabel · $cleanTitle"
        }
    }

    private fun registerFavoriteMarkerImages(context: Context, style: Style) {
        val uberInk = ContextCompat.getColor(context, R.color.black)
        val greenMarker = ContextCompat.getColor(context, R.color.map_poi_mosque)
        val blueMarker = ContextCompat.getColor(context, R.color.map_marker_blue_day)
        val redMarker = ContextCompat.getColor(context, R.color.map_poi_hospital)
        val specs = listOf(
            Triple(MARKER_IMAGE_HOME, R.drawable.ic_home, greenMarker),
            Triple(MARKER_IMAGE_WORK, R.drawable.ic_work, blueMarker),
            Triple(MARKER_IMAGE_STATION, R.drawable.ic_train, uberInk),
            Triple(MARKER_IMAGE_CUSTOM, R.drawable.ic_star, greenMarker),
            Triple(MARKER_IMAGE_ALARM, R.drawable.ic_pin_wake, redMarker)
        )
        specs.forEach { (id, drawableRes, ringAccentColor) ->
            if (style.getImage(id) == null) {
                style.addImage(id, buildMarkerBitmap(context, drawableRes, uberInk, ringAccentColor))
            }
        }
        PlaceIconCatalog.options.forEach { opt ->
            val id = "$MARKER_IMAGE_CUSTOM_PREFIX${opt.key}"
            if (style.getImage(id) == null) {
                val ringColor = ContextCompat.getColor(context, opt.tintColorRes)
                style.addImage(id, buildMarkerBitmap(context, opt.drawableRes, uberInk, ringColor))
            }
        }
    }

    private fun buildMarkerBitmap(
        context: Context,
        drawableRes: Int,
        iconTint: Int,
        ringColor: Int
    ): Bitmap {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1.5f)
        val sizePx = (42f * density).toInt()
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val cx = sizePx / 2f
        val cy = sizePx / 2f
        val discRadius = 15.5f * density

        // Subtle dark indigo drop shadow
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(80, 14, 17, 38)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy + 2.0f * density, discRadius + 1.0f * density, shadowPaint)

        // Crisp pure-white circular badge (#FFFFFF) matching reference destination pin
        val whiteFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, discRadius, whiteFillPaint)

        // Delicate outer rim ring
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ringColor
            alpha = 185
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
        }
        canvas.drawCircle(cx, cy, discRadius - 0.8f * density, rimPaint)

        val drawable = ContextCompat.getDrawable(context, drawableRes)
        if (drawable != null) {
            val wrapped = DrawableCompat.wrap(drawable).mutate()
            DrawableCompat.setTint(wrapped, iconTint)
            val iconHalf = (8.2f * density).toInt()
            wrapped.setBounds(
                cx.toInt() - iconHalf,
                cy.toInt() - iconHalf,
                cx.toInt() + iconHalf,
                cy.toInt() + iconHalf
            )
            wrapped.draw(canvas)
        }
        return bitmap
    }

    private fun setFillColor(style: Style, layerId: String, hex: String, opacity: Float? = null) {
        val layer = style.getLayerAs<FillLayer>(layerId) ?: return
        if (opacity != null) {
            layer.setProperties(
                PropertyFactory.fillColor(hex),
                PropertyFactory.fillOpacity(opacity)
            )
        } else {
            layer.setProperties(PropertyFactory.fillColor(hex))
        }
    }

    private fun setLineColor(style: Style, layerId: String, hex: String, opacity: Float? = null) {
        val layer = style.getLayerAs<LineLayer>(layerId) ?: return
        if (opacity != null) {
            layer.setProperties(
                PropertyFactory.lineColor(hex),
                PropertyFactory.lineOpacity(opacity)
            )
        } else {
            layer.setProperties(PropertyFactory.lineColor(hex))
        }
    }

    /**
     * Renders up to 2 alternative route polylines in muted slate below the active route.
     */
    fun ensureAlternativeRoutesLayer(
        style: Style,
        sourceId: String,
        lineLayerId: String,
        alternativePolylines: List<List<Point>>,
        belowLayerId: String? = null,
        isDark: Boolean = true
    ) {
        if (!style.isFullyLoaded) return
        val altColorHex = if (isDark) "#64748B" else "#94A3B8"
        val validLines = alternativePolylines.filter { it.size >= 2 }
        val features = validLines.mapIndexed { idx, pts ->
            Feature.fromGeometry(LineString.fromLngLats(pts)).apply {
                addNumberProperty("altIndex", idx)
            }
        }
        val collection = FeatureCollection.fromFeatures(features)
        val existingSource = style.getSourceAs<GeoJsonSource>(sourceId)
        if (existingSource == null) {
            style.addSource(GeoJsonSource(sourceId, collection))
        } else {
            existingSource.setGeoJson(collection)
        }

        val visibilityProp = PropertyFactory.visibility(
            if (features.isNotEmpty()) Property.VISIBLE else Property.NONE
        )
        val existingLine = style.getLayerAs<LineLayer>(lineLayerId)
        if (existingLine != null) {
            existingLine.setProperties(
                visibilityProp,
                PropertyFactory.lineColor(altColorHex),
                PropertyFactory.lineOpacity(if (features.isNotEmpty()) 0.72f else 0f)
            )
            return
        }

        val layer = LineLayer(lineLayerId, sourceId).apply {
            setProperties(
                PropertyFactory.lineColor(altColorHex),
                PropertyFactory.lineWidth(4.0f),
                PropertyFactory.lineOpacity(if (features.isNotEmpty()) 0.72f else 0f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                visibilityProp
            )
        }
        val anchorBelowId = belowLayerId?.takeIf { style.getLayer(it) != null }
            ?: style.layers.firstOrNull {
                it is SymbolLayer && !it.id.startsWith("pinwake-")
            }?.id
        if (anchorBelowId != null) {
            style.addLayerBelow(layer, anchorBelowId)
        } else {
            style.addLayer(layer)
        }
    }

    /**
     * Renders interactive Waze-style road alerts on the map (TRAFFIC, POLICE, ACCIDENT, ROADWORK, HAZARD).
     */
    fun ensureRoadAlertsLayer(
        context: Context,
        style: Style,
        sourceId: String,
        symbolLayerId: String,
        alerts: List<RoadAlertEntity>,
        isDark: Boolean = true
    ) {
        if (!style.isFullyLoaded) return
        registerAlertMarkerImages(context, style)

        val features = alerts.map { alert ->
            val iconId = when (alert.type) {
                RoadAlertType.TRAFFIC -> MARKER_ALERT_TRAFFIC
                RoadAlertType.POLICE -> MARKER_ALERT_POLICE
                RoadAlertType.ACCIDENT -> MARKER_ALERT_ACCIDENT
                RoadAlertType.ROADWORK -> MARKER_ALERT_ROADWORK
                RoadAlertType.HAZARD -> MARKER_ALERT_HAZARD
            }
            Feature.fromGeometry(Point.fromLngLat(alert.longitude, alert.latitude)).apply {
                addStringProperty("icon", iconId)
                addStringProperty("alertType", alert.type.name)
                addNumberProperty("alertId", alert.id)
            }
        }
        val collection = FeatureCollection.fromFeatures(features)
        val existingSource = style.getSourceAs<GeoJsonSource>(sourceId)
        if (existingSource == null) {
            style.addSource(GeoJsonSource(sourceId, collection))
        } else {
            existingSource.setGeoJson(collection)
        }

        val vis = PropertyFactory.visibility(if (features.isNotEmpty()) Property.VISIBLE else Property.NONE)
        val existingLayer = style.getLayerAs<SymbolLayer>(symbolLayerId)
        if (existingLayer != null) {
            existingLayer.setProperties(vis)
        } else {
            style.addLayer(
                SymbolLayer(symbolLayerId, sourceId).apply {
                    setProperties(
                        PropertyFactory.iconImage(Expression.get("icon")),
                        PropertyFactory.iconAnchor(Property.ICON_ANCHOR_CENTER),
                        PropertyFactory.iconAllowOverlap(true),
                        PropertyFactory.iconIgnorePlacement(true),
                        vis
                    )
                }
            )
        }
    }

    /**
     * Renders clickable POI search markers on the map (Fuel, Restaurant, Mosque, Parking, Pharmacy, Hospital).
     */
    fun ensurePoiMarkersLayer(
        context: Context,
        style: Style,
        sourceId: String,
        symbolLayerId: String,
        pois: List<NominatimPlaceDto>,
        iconRes: Int,
        categoryKey: String,
        isDark: Boolean = true
    ) {
        if (!style.isFullyLoaded) return
        val imgId = "pinwake-poi-${categoryKey.ifBlank { "default" }}"
        if (style.getImage(imgId) == null) {
            val accentColor = ContextCompat.getColor(
                context,
                when (categoryKey) {
                    "fuel" -> R.color.map_poi_fuel
                    "restaurant" -> R.color.map_poi_restaurant
                    "mosque" -> R.color.map_poi_mosque
                    "parking" -> R.color.map_marker_blue_day
                    "pharmacy", "hospital" -> R.color.map_poi_hospital
                    else -> R.color.map_marker_blue_day
                }
            )
            style.addImage(
                imgId,
                buildCircularBadgeBitmap(
                    context = context,
                    drawableRes = iconRes,
                    fillColor = accentColor,
                    iconTint = Color.WHITE,
                    strokeColor = Color.WHITE,
                    sizeDp = 34f
                )
            )
        }

        val features = pois.mapIndexed { idx, poi ->
            Feature.fromGeometry(Point.fromLngLat(poi.longitudeDouble(), poi.latitudeDouble())).apply {
                addStringProperty("icon", imgId)
                addStringProperty("label", poi.shortTitle())
                addNumberProperty("poiIndex", idx)
            }
        }
        val collection = FeatureCollection.fromFeatures(features)
        val existingSource = style.getSourceAs<GeoJsonSource>(sourceId)
        if (existingSource == null) {
            style.addSource(GeoJsonSource(sourceId, collection))
        } else {
            existingSource.setGeoJson(collection)
        }

        val vis = PropertyFactory.visibility(if (features.isNotEmpty()) Property.VISIBLE else Property.NONE)
        val existingLayer = style.getLayerAs<SymbolLayer>(symbolLayerId)
        if (existingLayer != null) {
            existingLayer.setProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                vis
            )
        } else {
            style.addLayer(
                SymbolLayer(symbolLayerId, sourceId).apply {
                    setProperties(
                        PropertyFactory.iconImage(Expression.get("icon")),
                        PropertyFactory.iconAnchor(Property.ICON_ANCHOR_CENTER),
                        PropertyFactory.iconAllowOverlap(true),
                        PropertyFactory.iconIgnorePlacement(true),
                        vis
                    )
                }
            )
        }

        val labelLayerId = "$symbolLayerId-labels"
        val textColor = if (isDark) "#FFFFFF" else "#000000"
        val haloColor = if (isDark) "#111317" else "#FFFFFF"
        val fontStack = resolveStyleFontStack(style)
        val existingLabel = style.getLayerAs<SymbolLayer>(labelLayerId)
        if (existingLabel != null) {
            existingLabel.setProperties(
                PropertyFactory.textColor(textColor),
                PropertyFactory.textHaloColor(haloColor),
                vis
            )
        } else {
            style.addLayer(
                SymbolLayer(labelLayerId, sourceId).apply {
                    setProperties(
                        PropertyFactory.textField(Expression.get("label")),
                        PropertyFactory.textFont(fontStack),
                        PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
                        PropertyFactory.textOffset(arrayOf(0f, 1.3f)),
                        PropertyFactory.textSize(11f),
                        PropertyFactory.textColor(textColor),
                        PropertyFactory.textHaloColor(haloColor),
                        PropertyFactory.textHaloWidth(1.6f),
                        PropertyFactory.textOptional(true),
                        vis
                    )
                }
            )
        }
    }

    /**
     * Renders intermediate route stopovers as high-contrast numbered pins on the map.
     */
    fun ensureWaypointMarkersLayer(
        context: Context,
        style: Style,
        sourceId: String,
        symbolLayerId: String,
        waypoints: List<NavWaypoint>,
        isDark: Boolean = true
    ) {
        if (!style.isFullyLoaded) return
        if (style.getImage(MARKER_WAYPOINT_STOP) == null) {
            style.addImage(
                MARKER_WAYPOINT_STOP,
                buildCircularBadgeBitmap(
                    context = context,
                    drawableRes = R.drawable.ic_add_stop,
                    fillColor = ContextCompat.getColor(context, R.color.map_marker_blue_day),
                    iconTint = Color.WHITE,
                    strokeColor = Color.WHITE,
                    sizeDp = 32f
                )
            )
        }

        val features = waypoints.mapIndexed { idx, wp ->
            Feature.fromGeometry(Point.fromLngLat(wp.longitude, wp.latitude)).apply {
                addStringProperty("icon", MARKER_WAYPOINT_STOP)
                addStringProperty("label", wp.label.ifBlank { "${idx + 1}" })
            }
        }
        val collection = FeatureCollection.fromFeatures(features)
        val existingSource = style.getSourceAs<GeoJsonSource>(sourceId)
        if (existingSource == null) {
            style.addSource(GeoJsonSource(sourceId, collection))
        } else {
            existingSource.setGeoJson(collection)
        }

        val vis = PropertyFactory.visibility(if (features.isNotEmpty()) Property.VISIBLE else Property.NONE)
        val existingLayer = style.getLayerAs<SymbolLayer>(symbolLayerId)
        if (existingLayer != null) {
            existingLayer.setProperties(vis)
        } else {
            style.addLayer(
                SymbolLayer(symbolLayerId, sourceId).apply {
                    setProperties(
                        PropertyFactory.iconImage(Expression.get("icon")),
                        PropertyFactory.iconAnchor(Property.ICON_ANCHOR_CENTER),
                        PropertyFactory.iconAllowOverlap(true),
                        PropertyFactory.iconIgnorePlacement(true),
                        vis
                    )
                }
            )
        }
    }

    /**
     * Fits the map camera cleanly around a polyline or list of coordinates with padding.
     */
    fun fitCameraToPoints(
        map: MapLibreMap,
        points: List<NavPoint>,
        paddingLeft: Int = 72,
        paddingTop: Int = 220,
        paddingRight: Int = 72,
        paddingBottom: Int = 260,
        animate: Boolean = true
    ) {
        if (points.isEmpty()) return
        if (points.size == 1) {
            animateCameraSmooth(map, points[0].latitude, points[0].longitude, zoom = 15.2, durationMs = if (animate) 650 else 0)
            return
        }
        val lats = points.map { it.latitude }
        val lons = points.map { it.longitude }
        val latSpan = (lats.maxOrNull() ?: 0.0) - (lats.minOrNull() ?: 0.0)
        val lonSpan = (lons.maxOrNull() ?: 0.0) - (lons.minOrNull() ?: 0.0)
        if (latSpan < 0.0005 && lonSpan < 0.0005) {
            animateCameraSmooth(map, points.first().latitude, points.first().longitude, zoom = 15.5, durationMs = if (animate) 650 else 0)
            return
        }
        val builder = LatLngBounds.Builder()
        points.forEach { builder.include(LatLng(it.latitude, it.longitude)) }
        val bounds = builder.build()
        val update = CameraUpdateFactory.newLatLngBounds(
            bounds,
            paddingLeft,
            paddingTop,
            paddingRight,
            paddingBottom
        )
        if (animate) {
            map.animateCamera(update, 700)
        } else {
            map.moveCamera(update)
        }
    }

    /**
     * Frames the nearest POIs around `(centerLat, centerLon)` without letting faraway points zoom
     * the map across whole cities/countries. When [preserveCenter] is true, mirrors nearest offsets
     * symmetrically so the map stays centered on the user's searched pin.
     */
    fun fitCameraToPoiCluster(
        map: MapLibreMap,
        centerLat: Double,
        centerLon: Double,
        pois: List<NominatimPlaceDto>,
        preserveCenter: Boolean = false,
        paddingLeft: Int = 88,
        paddingTop: Int = 220,
        paddingRight: Int = 88,
        paddingBottom: Int = 280,
        animate: Boolean = true
    ) {
        if (pois.isEmpty()) return
        val nearest = pois
            .sortedBy {
                it.distanceMeters ?: SearchPoiEngine.haversineMeters(
                    centerLat,
                    centerLon,
                    it.latitudeDouble(),
                    it.longitudeDouble()
                )
            }
        val localSubset = nearest.filter {
            val d = it.distanceMeters ?: SearchPoiEngine.haversineMeters(
                centerLat,
                centerLon,
                it.latitudeDouble(),
                it.longitudeDouble()
            )
            d <= 4_500f
        }.take(6).ifEmpty { nearest.take(3) }

        val framePoints = ArrayList<NavPoint>(localSubset.size * 2 + 1)
        framePoints.add(NavPoint(centerLat, centerLon))
        localSubset.forEach { poi ->
            val pLat = poi.latitudeDouble()
            val pLon = poi.longitudeDouble()
            framePoints.add(NavPoint(pLat, pLon))
            if (preserveCenter) {
                val mirrorLat = (2.0 * centerLat - pLat).coerceIn(-85.0, 85.0)
                val mirrorLon = (2.0 * centerLon - pLon).coerceIn(-180.0, 180.0)
                framePoints.add(NavPoint(mirrorLat, mirrorLon))
            }
        }
        fitCameraToPoints(
            map = map,
            points = framePoints,
            paddingLeft = paddingLeft,
            paddingTop = paddingTop,
            paddingRight = paddingRight,
            paddingBottom = paddingBottom,
            animate = animate
        )
    }

    data class RouteEtaBubble(
        val routeIndex: Int,
        val point: Point,
        val label: String,
        val isSelected: Boolean
    )

    private val trackedEtaBubbleImages = java.util.WeakHashMap<Style, MutableSet<String>>()

    /**
     * Renders Google Maps / Waze style floating ETA time bubbles directly over active & alternative routes.
     */
    fun ensureRouteEtaBubblesLayer(
        context: Context,
        style: Style,
        sourceId: String,
        symbolLayerId: String,
        bubbles: List<RouteEtaBubble>,
        isDark: Boolean = true
    ) {
        if (!style.isFullyLoaded) return
        val activeIds = HashSet<String>(bubbles.size)
        val features = bubbles.map { b ->
            val imageId = "pinwake-route-eta-${b.routeIndex}-${if (b.isSelected) "sel" else "alt"}-${b.label.hashCode()}"
            activeIds.add(imageId)
            if (style.getImage(imageId) == null) {
                style.addImage(
                    imageId,
                    buildRouteEtaPillBitmap(
                        context = context,
                        label = b.label,
                        isSelected = b.isSelected,
                        isDark = isDark
                    )
                )
            }
            Feature.fromGeometry(b.point).apply {
                addStringProperty("icon", imageId)
                addNumberProperty("routeIndex", b.routeIndex)
            }
        }
        synchronized(trackedEtaBubbleImages) {
            val previous = trackedEtaBubbleImages.getOrPut(style) { HashSet() }
            val stale = previous.filter { !activeIds.contains(it) }
            stale.forEach { oldId -> runCatching { style.removeImage(oldId) } }
            previous.clear()
            previous.addAll(activeIds)
        }
        val collection = FeatureCollection.fromFeatures(features)
        val existingSource = style.getSourceAs<GeoJsonSource>(sourceId)
        if (existingSource == null) {
            style.addSource(GeoJsonSource(sourceId, collection))
        } else {
            existingSource.setGeoJson(collection)
        }

        val vis = PropertyFactory.visibility(if (features.isNotEmpty()) Property.VISIBLE else Property.NONE)
        val existingLayer = style.getLayerAs<SymbolLayer>(symbolLayerId)
        if (existingLayer != null) {
            existingLayer.setProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                vis
            )
        } else {
            style.addLayer(
                SymbolLayer(symbolLayerId, sourceId).apply {
                    setProperties(
                        PropertyFactory.iconImage(Expression.get("icon")),
                        PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                        PropertyFactory.iconAllowOverlap(true),
                        PropertyFactory.iconIgnorePlacement(true),
                        vis
                    )
                }
            )
        }
    }

    private fun buildRouteEtaPillBitmap(
        context: Context,
        label: String,
        isSelected: Boolean,
        isDark: Boolean
    ): Bitmap {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1.5f)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when {
                isSelected -> Color.WHITE
                isDark -> Color.WHITE
                else -> Color.BLACK
            }
            textSize = 11.5f * density
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val padH = 10f * density
        val textW = textPaint.measureText(label)
        val pillW = (textW + padH * 2f).coerceAtLeast(46f * density)
        val pillH = 24f * density
        val tailH = 5f * density
        val shadowPad = 3f * density

        val bmpW = (pillW + shadowPad * 2f).toInt()
        val bmpH = (pillH + tailH + shadowPad * 2f).toInt()
        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val rect = RectF(shadowPad, shadowPad, shadowPad + pillW, shadowPad + pillH)
        val radius = pillH / 2f

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(85, 0, 0, 0)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(
            RectF(rect.left, rect.top + 1.5f * density, rect.right, rect.bottom + 1.5f * density),
            radius,
            radius,
            shadowPaint
        )

        val fillColor = when {
            isSelected -> ContextCompat.getColor(
                context,
                if (isDark) R.color.map_marker_blue_night else R.color.map_marker_blue_day
            )
            isDark -> ContextCompat.getColor(context, R.color.map_eta_dark_fill)
            else -> Color.WHITE
        }
        val strokeColor = when {
            isSelected -> Color.WHITE
            isDark -> ContextCompat.getColor(context, R.color.map_eta_dark_stroke)
            else -> ContextCompat.getColor(context, R.color.map_eta_light_stroke)
        }

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fillColor
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(rect, radius, radius, bgPaint)

        // Tiny pointer tail at bottom center
        val cx = bmpW / 2f
        val tailPath = Path().apply {
            moveTo(cx - 4.5f * density, rect.bottom - 1f * density)
            lineTo(cx, rect.bottom + tailH)
            lineTo(cx + 4.5f * density, rect.bottom - 1f * density)
            close()
        }
        canvas.drawPath(tailPath, bgPaint)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = strokeColor
            style = Paint.Style.STROKE
            strokeWidth = 1.4f * density
        }
        canvas.drawRoundRect(rect, radius, radius, strokePaint)

        val fm = textPaint.fontMetrics
        val textY = rect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, cx, textY, textPaint)
        return bitmap
    }

    private fun registerAlertMarkerImages(context: Context, style: Style) {
        val specs = listOf(
            Triple(MARKER_ALERT_TRAFFIC, R.drawable.ic_traffic, ContextCompat.getColor(context, R.color.map_alert_traffic)),
            Triple(MARKER_ALERT_POLICE, R.drawable.ic_shield_police, ContextCompat.getColor(context, R.color.map_marker_blue_day)),
            Triple(MARKER_ALERT_ACCIDENT, R.drawable.ic_warning_amber, ContextCompat.getColor(context, R.color.map_poi_hospital)),
            Triple(MARKER_ALERT_ROADWORK, R.drawable.ic_construction, ContextCompat.getColor(context, R.color.map_poi_fuel)),
            Triple(MARKER_ALERT_HAZARD, R.drawable.ic_warning_amber, ContextCompat.getColor(context, R.color.map_alert_hazard))
        )
        specs.forEach { (id, drawableRes, fillColor) ->
            if (style.getImage(id) == null) {
                style.addImage(
                    id,
                    buildWazeAlertPinBitmap(
                        context = context,
                        drawableRes = drawableRes,
                        fillColor = fillColor
                    )
                )
            }
        }
    }

    private fun buildWazeAlertPinBitmap(
        context: Context,
        drawableRes: Int,
        fillColor: Int
    ): Bitmap {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1.5f)
        val sizePx = (44f * density).toInt()
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = sizePx / 2f
        val cy = sizePx * 0.44f
        val radius = sizePx * 0.34f

        // Soft ambient colored glow halo matching Waze pin identity
        val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fillColor
            alpha = 58
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius + 4.5f * density, auraPaint)

        // Drop pointer tail
        val pointerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val pointerPath = Path().apply {
            moveTo(cx - radius * 0.52f, cy + radius * 0.55f)
            lineTo(cx, cy + radius + 5.5f * density)
            lineTo(cx + radius * 0.52f, cy + radius * 0.55f)
            close()
        }
        canvas.drawPath(pointerPath, pointerPaint)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fillColor
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius, bgPaint)

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2.1f * density
        }
        canvas.drawCircle(cx, cy, radius - 0.6f * density, ringPaint)

        val drawable = ContextCompat.getDrawable(context, drawableRes)
        if (drawable != null) {
            val wrapped = DrawableCompat.wrap(drawable).mutate()
            DrawableCompat.setTint(wrapped, Color.WHITE)
            val iconHalf = (radius * 0.56f).toInt()
            wrapped.setBounds(
                cx.toInt() - iconHalf,
                cy.toInt() - iconHalf,
                cx.toInt() + iconHalf,
                cy.toInt() + iconHalf
            )
            wrapped.draw(canvas)
        }
        return bitmap
    }

    private fun buildCircularBadgeBitmap(
        context: Context,
        drawableRes: Int,
        fillColor: Int,
        iconTint: Int,
        strokeColor: Int,
        sizeDp: Float
    ): Bitmap {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1.5f)
        val sizePx = (sizeDp * density).toInt()
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = sizePx / 2f
        val cy = sizePx / 2f
        val radius = (sizePx * 0.42f)

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(90, 10, 12, 28)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy + 1.5f * density, radius + 0.5f * density, shadowPaint)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fillColor
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius, bgPaint)

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = strokeColor
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * density
        }
        canvas.drawCircle(cx, cy, radius - 0.8f * density, ringPaint)

        val drawable = ContextCompat.getDrawable(context, drawableRes)
        if (drawable != null) {
            val wrapped = DrawableCompat.wrap(drawable).mutate()
            DrawableCompat.setTint(wrapped, iconTint)
            val iconHalf = (radius * 0.55f).toInt()
            wrapped.setBounds(
                cx.toInt() - iconHalf,
                cy.toInt() - iconHalf,
                cx.toInt() + iconHalf,
                cy.toInt() + iconHalf
            )
            wrapped.draw(canvas)
        }
        return bitmap
    }

    fun fitCameraToCircle(
        map: MapLibreMap,
        lat: Double,
        lon: Double,
        radiusMeters: Int,
        paddingLeft: Int = 64,
        paddingTop: Int = 200,
        paddingRight: Int = 64,
        paddingBottom: Int = 340,
        animate: Boolean = true
    ) {
        val circleFeature = createGeodesicCircleFeature(
            lat = lat,
            lon = lon,
            radiusMeters = radiusMeters.coerceAtLeast(30),
            steps = 36
        )
        val polygon = circleFeature.geometry() as? Polygon ?: return
        val outerRing = polygon.coordinates().firstOrNull().orEmpty()
        val navPoints = outerRing.map { NavPoint(it.latitude(), it.longitude()) }
        if (navPoints.size < 2) return
        fitCameraToPoints(
            map = map,
            points = navPoints,
            paddingLeft = paddingLeft,
            paddingTop = paddingTop,
            paddingRight = paddingRight,
            paddingBottom = paddingBottom,
            animate = animate
        )
    }

    /**
     * Renders the crisp Pin Wake logo teardrop pin standing vertically at a tapped coordinate.
     * Anchored at ICON_ANCHOR_BOTTOM so the emerald ground dot rests directly on (lat, lon).
     */
    fun ensureLollipopPinLayer(
        context: Context,
        style: Style,
        sourceId: String,
        haloLayerId: String,
        symbolLayerId: String,
        latitude: Double?,
        longitude: Double?,
        isDark: Boolean
    ) {
        if (!style.isFullyLoaded) return
        val imageId = if (isDark) MARKER_LOLLIPOP_DARK else MARKER_LOLLIPOP_LIGHT
        if (style.getImage(imageId) == null) {
            style.addImage(imageId, buildLollipopPinBitmap(context, isDark))
        }

        val features = if (latitude != null && longitude != null) {
            listOf(
                Feature.fromGeometry(Point.fromLngLat(longitude, latitude)).apply {
                    addStringProperty("icon", imageId)
                    addNumberProperty("lat", latitude)
                    addNumberProperty("lon", longitude)
                }
            )
        } else {
            emptyList()
        }
        val collection = FeatureCollection.fromFeatures(features)

        val existingSource = style.getSourceAs<GeoJsonSource>(sourceId)
        if (existingSource == null) {
            style.addSource(GeoJsonSource(sourceId, collection))
        } else {
            existingSource.setGeoJson(collection)
        }

        if (style.getLayer(haloLayerId) == null) {
            style.addLayer(
                CircleLayer(haloLayerId, sourceId).apply {
                    setProperties(
                        PropertyFactory.circleRadius(10f),
                        PropertyFactory.circleColor("#06C167"),
                        PropertyFactory.circleOpacity(0.20f),
                        PropertyFactory.circleStrokeWidth(1.5f),
                        PropertyFactory.circleStrokeColor("#FFFFFF"),
                        PropertyFactory.circleStrokeOpacity(0.75f)
                    )
                }
            )
        }

        val existingSymbol = style.getLayerAs<SymbolLayer>(symbolLayerId)
        if (existingSymbol == null) {
            style.addLayer(
                SymbolLayer(symbolLayerId, sourceId).apply {
                    setProperties(
                        PropertyFactory.iconImage(Expression.get("icon")),
                        PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                        PropertyFactory.iconAllowOverlap(true),
                        PropertyFactory.iconIgnorePlacement(true)
                    )
                }
            )
        } else {
            existingSymbol.setProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
        }
    }

    private fun buildLollipopPinBitmap(context: Context, isDark: Boolean): Bitmap {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1.5f)
        val widthPx = (48f * density).toInt()
        val heightPx = (62f * density).toInt()
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val cx = widthPx / 2f
        val dotY = heightPx - 5.5f * density
        val dotRadius = 3.2f * density

        // 1. Subtle white ring + crisp emerald ground dot directly underneath pin tip (app logo signature)
        val dotRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.argb(210, 15, 23, 42) else Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, dotY, dotRadius + 1.3f * density, dotRingPaint)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#06C167")
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, dotY, dotRadius, dotPaint)

        // 2. Classic tangent teardrop silhouette matching ic_launcher_uber_pin
        val headRadius = 17.5f * density
        val headCenterY = 4.5f * density + headRadius
        val tipY = dotY - 6.5f * density
        val dist = tipY - headCenterY
        val sinAlpha = (headRadius / dist).coerceIn(-0.99f, 0.99f)
        val cosAlpha = kotlin.math.sqrt(1f - sinAlpha * sinAlpha)
        val startAngleDeg = Math.toDegrees(kotlin.math.asin(sinAlpha.toDouble())).toFloat()
        val sweepDeg = 180f + 2f * startAngleDeg

        val headRect = RectF(
            cx - headRadius,
            headCenterY - headRadius,
            cx + headRadius,
            headCenterY + headRadius
        )
        val rightTanX = cx + headRadius * cosAlpha
        val tanY = headCenterY + headRadius * sinAlpha

        val pinPath = Path().apply {
            moveTo(rightTanX, tanY)
            arcTo(headRect, startAngleDeg, -sweepDeg, false)
            lineTo(cx, tipY)
            lineTo(rightTanX, tanY)
            close()
        }

        // Soft drop shadow for clean map legibility
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(if (isDark) 130 else 80, 0, 0, 0)
            style = Paint.Style.FILL
        }
        canvas.save()
        canvas.translate(0f, 2f * density)
        canvas.drawPath(pinPath, shadowPaint)
        canvas.restore()

        val outerColor = if (isDark) Color.WHITE else Color.parseColor("#0B0D12")
        val innerColor = if (isDark) Color.parseColor("#0B0D12") else Color.WHITE
        val borderStrokeColor = if (isDark) Color.argb(200, 11, 13, 18) else Color.WHITE

        val pinFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = outerColor
            style = Paint.Style.FILL
        }
        canvas.drawPath(pinPath, pinFillPaint)

        val pinStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = borderStrokeColor
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(pinPath, pinStrokePaint)

        // 3. Bold contrasting inner circular disk
        val innerRadius = headRadius * 0.64f
        val innerCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = innerColor
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, headCenterY, innerRadius, innerCirclePaint)

        // 4. Crisp app-logo bell icon centered inside the circular disk
        val bellDrawable = ContextCompat.getDrawable(context, R.drawable.ic_logo_bell)?.mutate()
        if (bellDrawable != null) {
            DrawableCompat.setTint(bellDrawable, outerColor)
            val bellHalf = (innerRadius * 0.64f).toInt()
            bellDrawable.setBounds(
                cx.toInt() - bellHalf,
                headCenterY.toInt() - bellHalf,
                cx.toInt() + bellHalf,
                headCenterY.toInt() + bellHalf
            )
            bellDrawable.draw(canvas)
        }

        return bitmap
    }

    private const val MARKER_IMAGE_HOME = "pinwake-marker-home"
    private const val MARKER_IMAGE_WORK = "pinwake-marker-work"
    private const val MARKER_IMAGE_STATION = "pinwake-marker-station"
    private const val MARKER_IMAGE_CUSTOM = "pinwake-marker-custom"
    private const val MARKER_IMAGE_ALARM = "pinwake-marker-alarm"
    private const val MARKER_IMAGE_CUSTOM_PREFIX = "pinwake-marker-opt-"
    private const val MARKER_LOLLIPOP_LIGHT = "pinwake-lollipop-light"
    private const val MARKER_LOLLIPOP_DARK = "pinwake-lollipop-dark"
    private const val MARKER_ALERT_TRAFFIC = "pinwake-alert-traffic"
    private const val MARKER_ALERT_POLICE = "pinwake-alert-police"
    private const val MARKER_ALERT_ACCIDENT = "pinwake-alert-accident"
    private const val MARKER_ALERT_ROADWORK = "pinwake-alert-roadwork"
    private const val MARKER_ALERT_HAZARD = "pinwake-alert-hazard"
    private const val MARKER_WAYPOINT_STOP = "pinwake-waypoint-stop"
}
