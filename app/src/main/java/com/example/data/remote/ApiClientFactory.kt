package com.example.data.remote

import com.example.BuildConfig
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit

object ApiClientFactory {

    val sharedMoshi: Moshi by lazy {
        Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()
    }

    private val sharedBaseClient: OkHttpClient by lazy {
        OkHttpClient.Builder().build()
    }

    fun <T> createService(
        serviceClass: Class<T>,
        baseUrl: String,
        connectTimeoutSec: Long = 10L,
        readTimeoutSec: Long = 15L,
        acceptHeader: String = "application/json",
        logTag: String? = null,
        logSanitizer: ((String) -> String)? = null
    ): T {
        val headerInterceptor = Interceptor { chain ->
            val request = chain.request().newBuilder()
                .header("User-Agent", NominatimApiService.USER_AGENT)
                .header("Accept", acceptHeader)
                .build()
            chain.proceed(request)
        }

        val clientBuilder = sharedBaseClient.newBuilder()
            .addInterceptor(headerInterceptor)
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)

        if (logTag != null) {
            val loggingInterceptor = HttpLoggingInterceptor { message ->
                if (BuildConfig.DEBUG) {
                    val output = logSanitizer?.invoke(message) ?: message
                    android.util.Log.d(logTag, output)
                }
            }.apply {
                level = if (BuildConfig.DEBUG) {
                    HttpLoggingInterceptor.Level.BASIC
                } else {
                    HttpLoggingInterceptor.Level.NONE
                }
            }
            clientBuilder.addInterceptor(loggingInterceptor)
        }

        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(clientBuilder.build())
            .addConverterFactory(MoshiConverterFactory.create(sharedMoshi))
            .build()
            .create(serviceClass)
    }
}
