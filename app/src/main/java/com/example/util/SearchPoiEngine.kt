package com.example.util

import com.example.data.remote.dto.NominatimAddressDto
import com.example.data.remote.dto.NominatimPlaceDto
import com.example.data.remote.dto.OverpassElementDto
import com.example.data.remote.dto.OverpassResponseDto
import com.example.data.remote.dto.PhotonFeatureDto
import com.example.data.remote.dto.PhotonResponseDto
import java.text.Normalizer
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class PoiCategory(val key: String) {
    MOSQUE("mosque"),
    PARKING("parking"),
    FUEL("fuel"),
    RESTAURANT("restaurant"),
    PHARMACY("pharmacy"),
    HOSPITAL("hospital")
}

object SearchPoiEngine {

    const val DEFAULT_MAX_POI_RADIUS_METERS = 25_000f
    const val DEDUPLICATE_POI_RADIUS_METERS = 45f
    const val DEDUPLICATE_SEARCH_RADIUS_METERS = 65f

    private val DIACRITICS_REGEX = Regex("\\p{Mn}+")
    private val ARABIC_DIACRITICS_REGEX = Regex("[\u064B-\u065F\u0670\u0640]")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val NON_WORD_REGEX = Regex("[^\\p{L}\\p{Nd}\\s]")

    private val FILLER_TOKENS = setOf(
        "near", "nearby", "nearest", "closest", "around", "me", "here", "the", "a", "an",
        "proche", "pres", "de", "du", "des", "la", "le", "les", "moi", "ici",
        "قريب", "قريبه", "قريبين", "بالقرب", "مني", "اقرب", "حولي", "هنا", "في", "من", "الي", "الى"
    )

    private val MOSQUE_TOKENS = setOf(
        "mosque", "mosques", "mosquee", "mosquees", "masjid", "masjed", "jami", "jamia",
        "مسجد", "المسجد", "مساجد", "المساجد", "جامع", "الجامع", "مصلي", "مصلى", "المصلي", "المصلى"
    )

    private val PARKING_TOKENS = setOf(
        "parking", "parkings", "park", "carpark", "garage", "stationnement",
        "موقف", "الموقف", "مواقف", "المواقف", "سيارات", "السيارات", "ركن", "باركينغ", "باركينج", "حظيره", "الحظيره"
    )

    private val FUEL_TOKENS = setOf(
        "fuel", "gas", "petrol", "diesel", "gasoline", "station", "essence", "carburant", "naftal",
        "وقود", "الوقود", "بنزين", "البنزين", "محطه", "المحطه", "محطات", "مازوت", "غاز"
    )

    private val RESTAURANT_TOKENS = setOf(
        "restaurant", "restaurants", "food", "cafe", "cafes", "coffee", "bistro", "snack", "fastfood",
        "مطعم", "المطعم", "مطاعم", "المطاعم", "مقهي", "مقهى", "المقهي", "اكل", "طعام", "وجبه"
    )

    private val PHARMACY_TOKENS = setOf(
        "pharmacy", "pharmacies", "pharmacie", "drugstore", "chemist",
        "صيدليه", "الصيدليه", "صيدليات", "الصيدليات", "دواء"
    )

    private val HOSPITAL_TOKENS = setOf(
        "hospital", "hospitals", "clinic", "clinics", "hopital", "clinique", "doctor", "doctors", "medical", "emergency",
        "مستشفي", "المستشفي", "مستشفيات", "عياده", "العياده", "عيادات", "طوارئ", "مصحه", "طبيب"
    )

    fun categoryFromKeyOrQuery(categoryKey: String?, query: String): PoiCategory? {
        val fromKey = categoryKey?.trim()?.lowercase(Locale.US)?.let { key ->
            PoiCategory.entries.firstOrNull { it.key == key }
        }
        if (fromKey != null) return fromKey
        return detectGenericPoiCategory(query) ?: detectHintPoiCategory(query)
    }

    /**
     * Returns non-null ONLY when the entire user query expresses a generic POI category request
     * (e.g., "mosque", "مسجد", "اقرب مسجد", "مواقف السيارات", "parking").
     * Named queries like "مسجد النور" or "Parking Didouche" return null so specific name search still runs.
     */
    fun detectGenericPoiCategory(rawQuery: String): PoiCategory? {
        val tokens = tokenize(rawQuery)
        if (tokens.isEmpty()) return null
        val meaningful = tokens.filterNot { it in FILLER_TOKENS }
        if (meaningful.isEmpty()) return null

        val matchingSets = listOf(
            PoiCategory.MOSQUE to MOSQUE_TOKENS,
            PoiCategory.PARKING to PARKING_TOKENS,
            PoiCategory.FUEL to FUEL_TOKENS,
            PoiCategory.RESTAURANT to RESTAURANT_TOKENS,
            PoiCategory.PHARMACY to PHARMACY_TOKENS,
            PoiCategory.HOSPITAL to HOSPITAL_TOKENS
        )
        for ((category, vocab) in matchingSets) {
            if (meaningful.all { it in vocab }) {
                return category
            }
        }
        return null
    }

    /**
     * Returns a category hint even when the query also contains specific proper-noun tokens
     * (e.g., "مسجد الرحمة" -> MOSQUE), useful for boosting matching OSM entities.
     */
    fun detectHintPoiCategory(rawQuery: String): PoiCategory? {
        val tokens = tokenize(rawQuery)
        if (tokens.isEmpty()) return null
        return when {
            tokens.any { it in MOSQUE_TOKENS } -> PoiCategory.MOSQUE
            tokens.any { it in PARKING_TOKENS } -> PoiCategory.PARKING
            tokens.any { it in PHARMACY_TOKENS } -> PoiCategory.PHARMACY
            tokens.any { it in HOSPITAL_TOKENS } -> PoiCategory.HOSPITAL
            tokens.any { it in RESTAURANT_TOKENS } -> PoiCategory.RESTAURANT
            tokens.any { it in FUEL_TOKENS } -> PoiCategory.FUEL
            else -> null
        }
    }

    private fun categoryVocabulary(category: PoiCategory): Set<String> = when (category) {
        PoiCategory.MOSQUE -> MOSQUE_TOKENS
        PoiCategory.PARKING -> PARKING_TOKENS
        PoiCategory.FUEL -> FUEL_TOKENS
        PoiCategory.RESTAURANT -> RESTAURANT_TOKENS
        PoiCategory.PHARMACY -> PHARMACY_TOKENS
        PoiCategory.HOSPITAL -> HOSPITAL_TOKENS
    }

    /**
     * Checks an already category-constrained Overpass POI against a named POI query
     * (e.g., "مسجد عمر" where OSM tags name="عمر" + amenity=place_of_worship & religion=muslim).
     * Category vocabulary and filler words are stripped before checking proper-noun tokens.
     */
    fun matchesNamedOverpassCandidate(
        rawQuery: String,
        hintCategory: PoiCategory,
        place: NominatimPlaceDto
    ): Boolean {
        val tokens = tokenize(rawQuery)
        if (tokens.isEmpty()) return true
        val vocab = categoryVocabulary(hintCategory)
        val properTokens = tokens.filterNot { it in FILLER_TOKENS || it in vocab }
        if (properTokens.isEmpty()) return true
        val placeNorm = normalizeForMatch("${place.shortTitle()} ${place.displayName}")
        return properTokens.all { tok -> placeNorm.contains(tok) }
    }

    fun buildOverpassQuery(
        category: PoiCategory,
        centerLat: Double,
        centerLon: Double,
        radiusMeters: Int,
        limit: Int = 40
    ): String {
        val r = radiusMeters.coerceIn(500, 35_000)
        val latStr = String.format(Locale.US, "%.6f", centerLat)
        val lonStr = String.format(Locale.US, "%.6f", centerLon)
        val clauses = when (category) {
            PoiCategory.MOSQUE -> """
                nwr["amenity"="place_of_worship"]["religion"="muslim"](around:$r,$latStr,$lonStr);
                nwr["building"="mosque"](around:$r,$latStr,$lonStr);
                nwr["amenity"="place_of_worship"]["name"~"(مسجد|مصلى|جامع|mosqu|masjid)",i](around:$r,$latStr,$lonStr);
            """.trimIndent()

            PoiCategory.PARKING -> """
                nwr["amenity"="parking"](around:$r,$latStr,$lonStr);
                nwr["amenity"="parking_space"](around:$r,$latStr,$lonStr);
            """.trimIndent()

            PoiCategory.FUEL -> """
                nwr["amenity"="fuel"](around:$r,$latStr,$lonStr);
                nwr["shop"="gas"](around:$r,$latStr,$lonStr);
            """.trimIndent()

            PoiCategory.RESTAURANT -> """
                nwr["amenity"~"^(restaurant|cafe|fast_food)$"](around:$r,$latStr,$lonStr);
            """.trimIndent()

            PoiCategory.PHARMACY -> """
                nwr["amenity"="pharmacy"](around:$r,$latStr,$lonStr);
                nwr["healthcare"="pharmacy"](around:$r,$latStr,$lonStr);
            """.trimIndent()

            PoiCategory.HOSPITAL -> """
                nwr["amenity"~"^(hospital|clinic|doctors)$"](around:$r,$latStr,$lonStr);
                nwr["healthcare"~"^(hospital|clinic|centre)$"](around:$r,$latStr,$lonStr);
            """.trimIndent()
        }

        return """
            [out:json][timeout:10];
            (
            $clauses
            );
            out center tags qt ${limit.coerceIn(10, 60)};
        """.trimIndent()
    }

    fun fallbackNominatimQueries(category: PoiCategory, languageCode: String): List<String> {
        val isAr = languageCode.startsWith("ar", ignoreCase = true)
        val isFr = languageCode.startsWith("fr", ignoreCase = true)
        return when (category) {
            PoiCategory.MOSQUE -> when {
                isAr -> listOf("مسجد", "جامع", "mosque", "mosquée")
                isFr -> listOf("mosquée", "mosque", "مسجد")
                else -> listOf("mosque", "مسجد", "mosquée")
            }
            PoiCategory.PARKING -> when {
                isAr -> listOf("موقف سيارات", "موقف", "parking")
                isFr -> listOf("parking", "stationnement")
                else -> listOf("parking", "car park")
            }
            PoiCategory.FUEL -> when {
                isAr -> listOf("محطة وقود", "بنزين", "fuel station", "station service")
                isFr -> listOf("station service", "essence", "fuel")
                else -> listOf("fuel station", "gas station", "petrol")
            }
            PoiCategory.RESTAURANT -> when {
                isAr -> listOf("مطعم", "مقهى", "restaurant")
                else -> listOf("restaurant", "cafe")
            }
            PoiCategory.PHARMACY -> when {
                isAr -> listOf("صيدلية", "pharmacy", "pharmacie")
                isFr -> listOf("pharmacie", "pharmacy")
                else -> listOf("pharmacy", "pharmacie")
            }
            PoiCategory.HOSPITAL -> when {
                isAr -> listOf("مستشفى", "عيادة", "hospital", "clinic")
                isFr -> listOf("hôpital", "clinique", "hospital")
                else -> listOf("hospital", "clinic")
            }
        }
    }

    fun parseOverpassPois(
        response: OverpassResponseDto,
        category: PoiCategory,
        centerLat: Double,
        centerLon: Double,
        languageCode: String,
        maxDistanceMeters: Float = DEFAULT_MAX_POI_RADIUS_METERS
    ): List<NominatimPlaceDto> {
        val parsed = response.elements.mapNotNull { el ->
            overpassElementToPlace(
                el = el,
                category = category,
                centerLat = centerLat,
                centerLon = centerLon,
                languageCode = languageCode
            )?.takeIf { (it.distanceMeters ?: Float.MAX_VALUE) <= maxDistanceMeters }
        }
        return rankAndDeduplicatePois(
            candidates = parsed,
            category = category,
            centerLat = centerLat,
            centerLon = centerLon,
            maxDistanceMeters = maxDistanceMeters
        )
    }

    fun overpassElementToPlace(
        el: OverpassElementDto,
        category: PoiCategory,
        centerLat: Double,
        centerLon: Double,
        languageCode: String
    ): NominatimPlaceDto? {
        val tags = el.tags.orEmpty()
        if (tags.containsKey("disused:amenity") ||
            tags.containsKey("abandoned:amenity") ||
            tags.containsKey("demolished:building") ||
            tags["amenity"] == "disused"
        ) {
            return null
        }

        val lat = el.lat ?: el.center?.lat ?: return null
        val lon = el.lon ?: el.center?.lon ?: return null
        if (!isValidCoordinate(lat, lon)) return null

        val localizedName = pickLocalizedTagName(tags, languageCode)
        val street = NominatimPlaceDto.stripUnsupportedGlyphs(tags["addr:street"])
        val neighbourhood = NominatimPlaceDto.stripUnsupportedGlyphs(
            tags["addr:neighbourhood"] ?: tags["addr:suburb"] ?: tags["addr:quarter"]
        )
        val city = NominatimPlaceDto.stripUnsupportedGlyphs(
            tags["addr:city"] ?: tags["addr:town"] ?: tags["addr:village"]
        )

        val fallbackLabel = defaultCategoryTitle(category, languageCode)
        val title = when {
            localizedName.isNotBlank() -> localizedName
            street.isNotBlank() -> "$fallbackLabel · $street"
            neighbourhood.isNotBlank() -> "$fallbackLabel · $neighbourhood"
            else -> fallbackLabel
        }

        val accessTag = tags["access"]?.lowercase(Locale.US)
        val extraInfo = buildList {
            if (category == PoiCategory.PARKING) {
                if (accessTag == "private") {
                    add(if (languageCode.startsWith("ar", true)) "خاص" else "Private")
                } else if (tags["parking"] == "underground" || tags["location"] == "underground") {
                    add(if (languageCode.startsWith("ar", true)) "تحت الأرض" else "Underground")
                } else if (tags["parking"] == "multi-storey") {
                    add(if (languageCode.startsWith("ar", true)) "متعدد الطوابق" else "Multi-storey")
                }
            }
            if (street.isNotBlank() && !title.contains(street)) add(street)
            if (neighbourhood.isNotBlank() && !title.contains(neighbourhood)) add(neighbourhood)
            if (city.isNotBlank() && !title.contains(city)) add(city)
        }.distinct()

        val displayName = buildList {
            add(title)
            addAll(extraInfo)
        }.joinToString(", ")

        val typeValue = tags["amenity"] ?: tags["building"] ?: tags["healthcare"] ?: category.key
        val distMeters = haversineMeters(centerLat, centerLon, lat, lon)

        val typeCode = when (el.type) {
            "way" -> 2_000_000_000_000L
            "relation" -> 3_000_000_000_000L
            else -> 1_000_000_000_000L
        }

        return NominatimPlaceDto(
            placeId = -(typeCode + kotlin.math.abs(el.id)),
            displayName = displayName,
            name = title,
            lat = String.format(Locale.US, "%.7f", lat),
            lon = String.format(Locale.US, "%.7f", lon),
            type = if (accessTag == "private") "${typeValue}_private" else typeValue,
            category = category.key,
            address = NominatimAddressDto(
                road = street.ifBlank { null },
                neighbourhood = neighbourhood.ifBlank { null },
                city = city.ifBlank { null },
                amenity = fallbackLabel
            ),
            distanceMeters = distMeters
        )
    }

    fun parsePhotonResponse(
        response: PhotonResponseDto,
        biasLat: Double?,
        biasLon: Double?
    ): List<NominatimPlaceDto> {
        return response.features.mapNotNull { feature ->
            photonFeatureToPlace(feature, biasLat, biasLon)
        }
    }

    fun photonFeatureToPlace(
        feature: PhotonFeatureDto,
        biasLat: Double?,
        biasLon: Double?
    ): NominatimPlaceDto? {
        val coords = feature.geometry?.coordinates ?: return null
        if (coords.size < 2) return null
        val lon = coords[0]
        val lat = coords[1]
        if (!isValidCoordinate(lat, lon)) return null

        val props = feature.properties ?: return null
        val rawName = NominatimPlaceDto.stripUnsupportedGlyphs(props.name)
        val street = NominatimPlaceDto.stripUnsupportedGlyphs(
            listOfNotNull(props.street?.takeIf { it.isNotBlank() }, props.housenumber?.takeIf { it.isNotBlank() })
                .joinToString(" ")
        )
        val district = NominatimPlaceDto.stripUnsupportedGlyphs(
            props.district ?: props.suburb ?: props.locality
        )
        val city = NominatimPlaceDto.stripUnsupportedGlyphs(props.city ?: props.county)
        val state = NominatimPlaceDto.stripUnsupportedGlyphs(props.state)
        val country = NominatimPlaceDto.stripUnsupportedGlyphs(props.country)

        val primaryTitle = listOf(rawName, street, district, city, state, country)
            .firstOrNull { it.isNotBlank() } ?: return null

        val parts = listOf(primaryTitle, street, district, city, state, country)
            .filter { it.isNotBlank() }
            .distinct()

        val displayName = parts.joinToString(", ")
        val distMeters = if (biasLat != null && biasLon != null) {
            haversineMeters(biasLat, biasLon, lat, lon)
        } else {
            null
        }

        val osmSeed = (props.osmId ?: displayName.hashCode().toLong())
        val syntheticId = -(4_000_000_000_000L + kotlin.math.abs(osmSeed))

        return NominatimPlaceDto(
            placeId = syntheticId,
            displayName = displayName,
            name = primaryTitle,
            lat = String.format(Locale.US, "%.7f", lat),
            lon = String.format(Locale.US, "%.7f", lon),
            type = props.osmValue,
            category = props.osmKey,
            address = NominatimAddressDto(
                road = street.ifBlank { null },
                neighbourhood = district.ifBlank { null },
                city = city.ifBlank { null },
                state = state.ifBlank { null },
                country = country.ifBlank { null },
                amenity = props.osmValue
            ),
            distanceMeters = distMeters
        )
    }

    /**
     * Strictly ranks POI candidates nearest-first within [maxDistanceMeters], demoting private access
     * or secondary sub-nodes (like individual parking_space), and merging duplicates within ~45m.
     */
    fun rankAndDeduplicatePois(
        candidates: List<NominatimPlaceDto>,
        category: PoiCategory,
        centerLat: Double,
        centerLon: Double,
        maxDistanceMeters: Float = DEFAULT_MAX_POI_RADIUS_METERS,
        limit: Int = 25
    ): List<NominatimPlaceDto> {
        val withDistances = candidates.mapNotNull { place ->
            val lat = place.latitudeDouble()
            val lon = place.longitudeDouble()
            if (!isValidCoordinate(lat, lon)) return@mapNotNull null
            val dist = place.distanceMeters ?: haversineMeters(centerLat, centerLon, lat, lon)
            if (dist > maxDistanceMeters) return@mapNotNull null
            place.copy(distanceMeters = dist)
        }

        val hasNonPrivate = withDistances.any { !(it.type.orEmpty().endsWith("_private")) }
        val nonPrivate = if (hasNonPrivate) {
            withDistances.filterNot { it.type.orEmpty().endsWith("_private") }
        } else {
            withDistances
        }

        val hasFullParkingLot = category == PoiCategory.PARKING && nonPrivate.any {
            it.type.orEmpty().equals("parking", ignoreCase = true)
        }
        val filtered = if (hasFullParkingLot) {
            nonPrivate.filterNot { it.type.orEmpty().equals("parking_space", ignoreCase = true) }
        } else {
            nonPrivate
        }

        val sorted = filtered.sortedBy { it.distanceMeters ?: Float.MAX_VALUE }

        val deduped = ArrayList<NominatimPlaceDto>(min(sorted.size, limit))
        for (candidate in sorted) {
            val duplicateIdx = deduped.indexOfFirst { existing ->
                haversineMeters(
                    existing.latitudeDouble(),
                    existing.longitudeDouble(),
                    candidate.latitudeDouble(),
                    candidate.longitudeDouble()
                ) <= DEDUPLICATE_POI_RADIUS_METERS
            }
            if (duplicateIdx == -1) {
                deduped.add(candidate)
            } else {
                val existing = deduped[duplicateIdx]
                if (isRicherPoiCandidate(candidate, existing)) {
                    // Keep the closer coordinate/distance if existing was slightly closer, or upgrade label
                    val minDist = min(
                        existing.distanceMeters ?: Float.MAX_VALUE,
                        candidate.distanceMeters ?: Float.MAX_VALUE
                    )
                    deduped[duplicateIdx] = candidate.copy(distanceMeters = minDist)
                }
            }
        }
        return deduped.sortedBy { it.distanceMeters ?: Float.MAX_VALUE }.take(limit)
    }

    /**
     * Ranks free-text search results using text relevance + proximity bias toward (biasLat, biasLon),
     * deduplicates overlapping results (~65m), and annotates every result with [NominatimPlaceDto.distanceMeters].
     */
    fun rankAndDeduplicateSearchResults(
        query: String,
        candidates: List<NominatimPlaceDto>,
        biasLat: Double?,
        biasLon: Double?,
        limit: Int = 12
    ): List<NominatimPlaceDto> {
        val queryNorm = normalizeForMatch(query)
        val queryTokens = tokenize(query)
        val hintCategory = detectHintPoiCategory(query)

        val annotated = candidates.mapNotNull { item ->
            val lat = item.latitudeDouble()
            val lon = item.longitudeDouble()
            if (!isValidCoordinate(lat, lon)) return@mapNotNull null
            val dist = if (biasLat != null && biasLon != null) {
                item.distanceMeters ?: haversineMeters(biasLat, biasLon, lat, lon)
            } else {
                item.distanceMeters
            }
            item.copy(distanceMeters = dist)
        }

        val scored = annotated.map { place ->
            val score = computeSearchRelevanceScore(
                queryNorm = queryNorm,
                queryTokens = queryTokens,
                hintCategory = hintCategory,
                place = place
            )
            place to score
        }.sortedWith(
            compareByDescending<Pair<NominatimPlaceDto, Double>> { it.second }
                .thenBy { it.first.distanceMeters ?: Float.MAX_VALUE }
        )

        val deduped = ArrayList<NominatimPlaceDto>(min(scored.size, limit))
        for ((candidate, _) in scored) {
            val duplicateIdx = deduped.indexOfFirst { existing ->
                val sameCoords = haversineMeters(
                    existing.latitudeDouble(),
                    existing.longitudeDouble(),
                    candidate.latitudeDouble(),
                    candidate.longitudeDouble()
                ) <= DEDUPLICATE_SEARCH_RADIUS_METERS
                sameCoords && namesCompatible(existing.shortTitle(), candidate.shortTitle())
            }
            if (duplicateIdx == -1) {
                deduped.add(candidate)
                if (deduped.size >= limit) break
            }
        }
        return deduped
    }

    /**
     * Checks whether a free-text Nominatim/Photon POI candidate actually represents the requested
     * POI category rather than an unrelated residential street or distant namesake.
     */
    fun matchesPoiCategory(place: NominatimPlaceDto, category: PoiCategory): Boolean {
        val type = place.type.orEmpty().lowercase(Locale.US)
        val cat = place.category.orEmpty().lowercase(Locale.US)
        val text = normalizeForMatch("${place.name.orEmpty()} ${place.displayName}")

        // Reject plain highway/residential streets unless their type matches the POI
        val isGenericStreetOnly = (cat == "highway" || type == "residential" || type == "tertiary" || type == "secondary")
        val typeMatches = when (category) {
            PoiCategory.MOSQUE ->
                type.contains("place_of_worship") || type.contains("mosque") ||
                    (cat == "amenity" && tokenize(text).any { it in MOSQUE_TOKENS })
            PoiCategory.PARKING ->
                type.contains("parking") || cat == "parking"
            PoiCategory.FUEL ->
                type == "fuel" || type == "gas" || type == "charging_station"
            PoiCategory.RESTAURANT ->
                type in setOf("restaurant", "cafe", "fast_food", "food_court")
            PoiCategory.PHARMACY ->
                type.contains("pharmacy")
            PoiCategory.HOSPITAL ->
                type in setOf("hospital", "clinic", "doctors", "healthcare")
        }
        if (typeMatches) return true
        if (isGenericStreetOnly) return false

        val tokens = tokenize(text)
        val vocab = when (category) {
            PoiCategory.MOSQUE -> MOSQUE_TOKENS
            PoiCategory.PARKING -> PARKING_TOKENS
            PoiCategory.FUEL -> FUEL_TOKENS
            PoiCategory.RESTAURANT -> RESTAURANT_TOKENS
            PoiCategory.PHARMACY -> PHARMACY_TOKENS
            PoiCategory.HOSPITAL -> HOSPITAL_TOKENS
        }
        return tokens.any { it in vocab }
    }

    fun computeViewbox(centerLat: Double, centerLon: Double, radiusKm: Double): String {
        val deltaLat = (radiusKm / 111.0).coerceIn(0.01, 2.5)
        val cosLat = cos(Math.toRadians(centerLat)).coerceAtLeast(0.25)
        val deltaLon = (deltaLat / cosLat).coerceIn(0.01, 3.5)
        val minLon = (centerLon - deltaLon).coerceIn(-180.0, 180.0)
        val maxLat = (centerLat + deltaLat).coerceIn(-89.9, 89.9)
        val maxLon = (centerLon + deltaLon).coerceIn(-180.0, 180.0)
        val minLat = (centerLat - deltaLat).coerceIn(-89.9, 89.9)
        return String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", minLon, maxLat, maxLon, minLat)
    }

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
        val r = 6_371_008.8
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2.0).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2.0).pow(2)
        val c = 2.0 * asin(min(1.0, sqrt(max(0.0, a))))
        return (r * c).toFloat()
    }

    private fun poiQualityTier(place: NominatimPlaceDto, category: PoiCategory): Int {
        val type = place.type.orEmpty().lowercase(Locale.US)
        if (type.endsWith("_private")) return 3
        if (category == PoiCategory.PARKING && type == "parking_space") return 2
        val hasRealName = !place.name.isNullOrBlank() &&
            !place.name.equals(place.address?.amenity, ignoreCase = true)
        return if (hasRealName) 0 else 1
    }

    private fun isRicherPoiCandidate(candidate: NominatimPlaceDto, existing: NominatimPlaceDto): Boolean {
        val candHasName = !candidate.name.isNullOrBlank() &&
            !candidate.name.equals(candidate.address?.amenity, ignoreCase = true)
        val existHasName = !existing.name.isNullOrBlank() &&
            !existing.name.equals(existing.address?.amenity, ignoreCase = true)
        if (candHasName != existHasName) return candHasName
        return candidate.displayName.length > existing.displayName.length
    }

    private fun computeSearchRelevanceScore(
        queryNorm: String,
        queryTokens: List<String>,
        hintCategory: PoiCategory?,
        place: NominatimPlaceDto
    ): Double {
        var score = 0.0
        val titleNorm = normalizeForMatch(place.shortTitle())
        val fullNorm = normalizeForMatch(
            "${place.shortTitle()} ${place.displayName} ${place.address?.amenity.orEmpty()}"
        )

        // 1. Text accuracy score
        if (queryNorm.isNotBlank()) {
            when {
                titleNorm == queryNorm -> score += 110.0
                titleNorm.startsWith(queryNorm) -> score += 85.0
                titleNorm.contains(queryNorm) -> score += 65.0
                fullNorm.contains(queryNorm) -> score += 42.0
            }
            if (queryTokens.isNotEmpty()) {
                val matchedInTitle = queryTokens.count { titleNorm.contains(it) }
                val matchedInFull = queryTokens.count { fullNorm.contains(it) }
                score += (matchedInTitle.toDouble() / queryTokens.size) * 40.0
                score += (matchedInFull.toDouble() / queryTokens.size) * 20.0
            }
        }

        // 2. Category consistency boost if query hinted a POI type
        if (hintCategory != null && matchesPoiCategory(place, hintCategory)) {
            score += 38.0
        }

        // 3. Geographic proximity score (strong local bias without hiding exact global cities)
        val dist = place.distanceMeters
        if (dist != null) {
            score += when {
                dist <= 1_500f -> 95.0
                dist <= 5_000f -> 78.0
                dist <= 15_000f -> 58.0
                dist <= 40_000f -> 38.0
                dist <= 120_000f -> 18.0
                dist <= 350_000f -> 4.0
                else -> -24.0
            }
        }

        return score
    }

    private fun namesCompatible(a: String, b: String): Boolean {
        val na = normalizeForMatch(a)
        val nb = normalizeForMatch(b)
        return na == nb || na.contains(nb) || nb.contains(na)
    }

    private fun pickLocalizedTagName(tags: Map<String, String>, languageCode: String): String {
        val keys = when {
            languageCode.startsWith("ar", ignoreCase = true) -> listOf(
                "name:ar", "name", "official_name:ar", "alt_name:ar", "brand:ar",
                "brand", "name:fr", "name:en", "operator"
            )
            languageCode.startsWith("fr", ignoreCase = true) -> listOf(
                "name:fr", "name", "official_name:fr", "brand:fr",
                "brand", "name:en", "name:ar", "operator"
            )
            else -> listOf(
                "name:en", "name", "int_name", "official_name:en",
                "brand", "name:fr", "name:ar", "operator"
            )
        }
        return keys.firstNotNullOfOrNull { key ->
            NominatimPlaceDto.stripUnsupportedGlyphs(tags[key]).takeIf { it.isNotBlank() }
        }.orEmpty()
    }

    private fun defaultCategoryTitle(category: PoiCategory, languageCode: String): String {
        val isAr = languageCode.startsWith("ar", ignoreCase = true)
        val isFr = languageCode.startsWith("fr", ignoreCase = true)
        return when (category) {
            PoiCategory.MOSQUE -> when {
                isAr -> "مسجد"
                isFr -> "Mosquée"
                else -> "Mosque"
            }
            PoiCategory.PARKING -> when {
                isAr -> "موقف سيارات"
                isFr -> "Parking"
                else -> "Parking"
            }
            PoiCategory.FUEL -> when {
                isAr -> "محطة وقود"
                isFr -> "Station-service"
                else -> "Fuel Station"
            }
            PoiCategory.RESTAURANT -> when {
                isAr -> "مطعم"
                isFr -> "Restaurant"
                else -> "Restaurant"
            }
            PoiCategory.PHARMACY -> when {
                isAr -> "صيدلية"
                isFr -> "Pharmacie"
                else -> "Pharmacy"
            }
            PoiCategory.HOSPITAL -> when {
                isAr -> "مستشفى"
                isFr -> "Hôpital"
                else -> "Hospital"
            }
        }
    }

    fun normalizeForMatch(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return decomposed
            .replace(DIACRITICS_REGEX, "")
            .replace(ARABIC_DIACRITICS_REGEX, "")
            .replace('أ', 'ا')
            .replace('إ', 'ا')
            .replace('آ', 'ا')
            .replace('ٱ', 'ا')
            .replace('ة', 'ه')
            .replace('ى', 'ي')
            .replace('ؤ', 'و')
            .replace('ئ', 'ي')
            .lowercase(Locale.US)
            .replace(NON_WORD_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
    }

    fun tokenize(raw: String): List<String> =
        normalizeForMatch(raw).split(' ').filter { it.isNotBlank() }

    private fun isValidCoordinate(lat: Double, lon: Double): Boolean {
        if (!lat.isFinite() || !lon.isFinite()) return false
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return false
        return !(lat == 0.0 && lon == 0.0)
    }
}
