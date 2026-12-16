package com.example.data.remote

import com.example.data.remote.dto.PhotonResponseDto
import retrofit2.http.GET
import retrofit2.http.Query

interface PhotonApiService {

    @GET("api")
    suspend fun searchPlaces(
        @Query("q") query: String,
        @Query("lat") latitude: Double? = null,
        @Query("lon") longitude: Double? = null,
        @Query("limit") limit: Int = 12,
        @Query("lang") lang: String? = null,
        @Query("location_bias_scale") locationBiasScale: Double? = null
    ): PhotonResponseDto

    companion object {
        private const val BASE_URL = "https://photon.komoot.io/"

        /**
         * Photon API supports only a fixed set of lang values (default, en, de, fr, it);
         * passing "ar" causes HTTP 400. Use "default" for Arabic so local OSM names still match.
         */
        fun safePhotonLang(languageCode: String): String? = when (languageCode.lowercase()) {
            "en", "fr", "de", "it" -> languageCode.lowercase()
            else -> null
        }

        fun create(): PhotonApiService = ApiClientFactory.createService(
            serviceClass = PhotonApiService::class.java,
            baseUrl = BASE_URL,
            connectTimeoutSec = 7L,
            readTimeoutSec = 10L,
            logTag = "PhotonHttp",
            logSanitizer = { msg ->
                msg.replace(Regex("([?&](?:lat|lon|q)=)[^&\\s]+"), "$1<redacted>")
            }
        )
    }
}
