package com.example.data.remote

import com.example.data.remote.dto.NominatimPlaceDto
import retrofit2.http.GET
import retrofit2.http.Query

interface NominatimApiService {

    @GET("search")
    suspend fun searchPlaces(
        @Query("q") query: String,
        @Query("format") format: String = "jsonv2",
        @Query("addressdetails") addressDetails: Int = 1,
        @Query("limit") limit: Int = 8,
        @Query("accept-language") acceptLanguage: String = "en",
        @Query("viewbox") viewbox: String? = null,
        @Query("bounded") bounded: Int? = null
    ): List<NominatimPlaceDto>

    @GET("reverse")
    suspend fun reverseGeocode(
        @Query("lat") latitude: Double,
        @Query("lon") longitude: Double,
        @Query("format") format: String = "jsonv2",
        @Query("addressdetails") addressDetails: Int = 1,
        @Query("zoom") zoom: Int = 18,
        @Query("accept-language") acceptLanguage: String = "en"
    ): NominatimPlaceDto

    companion object {
        private const val BASE_URL = "https://nominatim.openstreetmap.org/"
        const val USER_AGENT = "PinWake-Android/1.0 (https://pinwake.app; contact@pinwake.app)"

        fun create(): NominatimApiService = ApiClientFactory.createService(
            serviceClass = NominatimApiService::class.java,
            baseUrl = BASE_URL,
            connectTimeoutSec = 10L,
            readTimeoutSec = 15L,
            logTag = "NominatimHttp",
            logSanitizer = { msg ->
                msg.replace(Regex("([?&](?:lat|lon|q)=)[^&\\s]+"), "$1<redacted>")
            }
        )
    }
}
