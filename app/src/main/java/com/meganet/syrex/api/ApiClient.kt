package com.meganet.syrex.api

import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

object ApiClient {

    @Volatile
    private var cachedBaseUrl: String? = null

    @Volatile
    private var api: SyrexApi? = null

    fun get(baseUrl: String): SyrexApi {
        val normalized = normalizeBaseUrl(baseUrl)
        val existing = api
        if (existing != null && cachedBaseUrl == normalized) {
            return existing
        }
        synchronized(this) {
            val again = api
            if (again != null && cachedBaseUrl == normalized) {
                return again
            }
            val client = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()

            val retrofit = Retrofit.Builder()
                .baseUrl(normalized)
                .client(client)
                .addConverterFactory(GsonConverterFactory.create())
                .build()

            val created = retrofit.create(SyrexApi::class.java)
            api = created
            cachedBaseUrl = normalized
            return created
        }
    }

    private fun normalizeBaseUrl(url: String): String {
        var u = url.trim()
        if (!u.endsWith("/")) u += "/"
        return u
    }
}
