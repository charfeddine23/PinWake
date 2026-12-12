package com.example.data.remote.dto

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class PhotonGeometryDto(
    val type: String = "Point",
    val coordinates: List<Double> = emptyList() // [lon, lat]
)

@JsonClass(generateAdapter = true)
data class PhotonPropertiesDto(
    @Json(name = "osm_id") val osmId: Long? = null,
    @Json(name = "osm_type") val osmType: String? = null,
    @Json(name = "osm_key") val osmKey: String? = null,
    @Json(name = "osm_value") val osmValue: String? = null,
    val name: String? = null,
    val street: String? = null,
    val housenumber: String? = null,
    val locality: String? = null,
    val district: String? = null,
    val suburb: String? = null,
    val city: String? = null,
    val county: String? = null,
    val state: String? = null,
    val country: String? = null
)

@JsonClass(generateAdapter = true)
data class PhotonFeatureDto(
    val geometry: PhotonGeometryDto? = null,
    val properties: PhotonPropertiesDto? = null
)

@JsonClass(generateAdapter = true)
data class PhotonResponseDto(
    val features: List<PhotonFeatureDto> = emptyList()
)
