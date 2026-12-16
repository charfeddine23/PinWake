package com.example.data.remote

import com.example.data.remote.dto.OsrmRouteResponseDto
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

interface OsrmRoutingApiService {

    @GET("route/v1/{profile}/{coordinates}")
    suspend fun getRoute(
        @Path("profile") profile: String,
        @Path(value = "coordinates", encoded = true) coordinates: String,
        @Query("overview") overview: String = "full",
        @Query("geometries") geometries: String = "geojson",
        @Query("steps") steps: Boolean = true,
        @Query("annotations") annotations: Boolean = false,
        @Query("alternatives") alternatives: Boolean = false
    ): OsrmRouteResponseDto

    companion object {
        private const val BASE_URL = "https://router.project-osrm.org/"

        fun create(): OsrmRoutingApiService = ApiClientFactory.createService(
            serviceClass = OsrmRoutingApiService::class.java,
            baseUrl = BASE_URL,
            connectTimeoutSec = 10L,
            readTimeoutSec = 15L,
            logTag = "OsrmHttp",
            logSanitizer = { msg ->
                msg.replace(Regex("/route/v1/[^/]+/[^?\\s]+"), "/route/v1/<profile>/<coords>")
            }
        )
    }
}
