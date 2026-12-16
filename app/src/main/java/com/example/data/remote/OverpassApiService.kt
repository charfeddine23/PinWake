package com.example.data.remote

import com.example.data.remote.dto.OverpassResponseDto
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.POST
import retrofit2.http.Url

interface OverpassApiService {

    @FormUrlEncoded
    @POST
    suspend fun queryPois(
        @Url url: String,
        @Field("data") overpassQl: String
    ): OverpassResponseDto

    companion object {
        val ENDPOINT_MIRRORS: List<String> = listOf(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter",
            "https://maps.mail.ru/osm/tools/overpass/api/interpreter"
        )

        fun create(): OverpassApiService = ApiClientFactory.createService(
            serviceClass = OverpassApiService::class.java,
            baseUrl = "https://overpass-api.de/",
            connectTimeoutSec = 7L,
            readTimeoutSec = 11L,
            logTag = "OverpassHttp",
            logSanitizer = { msg -> msg.take(240) }
        )
    }
}
