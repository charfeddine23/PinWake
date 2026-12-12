package com.example.data.remote

import com.example.BuildConfig
import com.example.data.remote.dto.PhotonResponseDto
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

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

        fun create(): PhotonApiService {
            val userAgentInterceptor = Interceptor { chain ->
                val request = chain.request().newBuilder()
                    .header("User-Agent", NominatimApiService.USER_AGENT)
                    .header("Accept", "application/json")
                    .build()
                chain.proceed(request)
            }

            val loggingInterceptor = HttpLoggingInterceptor { message ->
                if (BuildConfig.DEBUG) {
                    val sanitized = message
                        .replace(Regex("([?&](?:lat|lon|q)=)[^&\\s]+"), "$1<redacted>")
                    android.util.Log.d("PhotonHttp", sanitized)
                }
            }.apply {
                level = if (BuildConfig.DEBUG) {
                    HttpLoggingInterceptor.Level.BASIC
                } else {
                    HttpLoggingInterceptor.Level.NONE
                }
            }

            val okHttpClient = OkHttpClient.Builder()
                .addInterceptor(userAgentInterceptor)
                .addInterceptor(loggingInterceptor)
                .connectTimeout(7, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()

            val moshi = Moshi.Builder()
                .addLast(KotlinJsonAdapterFactory())
                .build()

            return Retrofit.Builder()
                .baseUrl(BASE_URL)
                .client(okHttpClient)
                .addConverterFactory(MoshiConverterFactory.create(moshi))
                .build()
                .create(PhotonApiService::class.java)
        }
    }
}
