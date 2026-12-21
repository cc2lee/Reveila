package com.reveila.aegin.marketplace

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Shared OkHttp transport for Android and Desktop Marketplace API calls.
 */
internal object JvmMarketplaceHttp {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun get(url: String, bearerToken: String? = null): Pair<Int, String> = withContext(Dispatchers.IO) {
        try {
            val reqBuilder = Request.Builder().url(url).get()
            if (!bearerToken.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer $bearerToken")
            }
            client.newCall(reqBuilder.build()).execute().use { resp ->
                resp.code to (resp.body?.string().orEmpty())
            }
        } catch (e: Exception) {
            0 to (e.message ?: "Network error")
        }
    }

    suspend fun postJson(url: String, jsonBody: String, bearerToken: String? = null): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            try {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody(jsonMediaType))
                if (!bearerToken.isNullOrBlank()) {
                    reqBuilder.header("Authorization", "Bearer $bearerToken")
                }
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    resp.code to (resp.body?.string().orEmpty())
                }
            } catch (e: Exception) {
                0 to (e.message ?: "Network error")
            }
        }
}
