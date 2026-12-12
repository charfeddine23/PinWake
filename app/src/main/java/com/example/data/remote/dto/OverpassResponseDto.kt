package com.example.data.remote.dto

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class OverpassCenterDto(
    val lat: Double = 0.0,
    val lon: Double = 0.0
)

@JsonClass(generateAdapter = true)
data class OverpassElementDto(
    val type: String = "node",
    val id: Long = 0L,
    val lat: Double? = null,
    val lon: Double? = null,
    val center: OverpassCenterDto? = null,
    val tags: Map<String, String>? = null
)

@JsonClass(generateAdapter = true)
data class OverpassResponseDto(
    val elements: List<OverpassElementDto> = emptyList()
)
