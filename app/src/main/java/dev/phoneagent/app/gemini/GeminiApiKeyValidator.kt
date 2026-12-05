package dev.phoneagent.app.gemini

import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

class GeminiApiKeyValidator(
    private val client: OkHttpClient,
    private val baseUrl: String = "https://generativelanguage.googleapis.com",
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun validateKey(apiKey: String): Result<String> {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            return Result.failure(IllegalArgumentException("API key is empty"))
        }

        val normalizedBase = baseUrl.trimEnd('/')
        val request = Request.Builder()
            .url("$normalizedBase/v1beta/models")
            .header("x-goog-api-key", trimmedKey)
            .get()
            .build()

        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation {
                call.cancel()
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!continuation.isActive) return
                    val safeMsg = redactApiKey(e.message ?: "Network error", trimmedKey)
                    continuation.resume(
                        Result.failure(GeminiApiException("Network error validating API key: $safeMsg", cause = e))
                    )
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { resp ->
                        if (!continuation.isActive) return
                        val bodyText = resp.body?.string().orEmpty()
                        if (resp.isSuccessful) {
                            val modelCount = runCatching {
                                val root = json.parseToJsonElement(bodyText).jsonObject
                                root["models"]?.jsonArray?.size ?: 0
                            }.getOrDefault(0)
                            continuation.resume(Result.success("Valid key ($modelCount models available)"))
                        } else {
                            val apiErrorMsg = extractErrorMessage(bodyText)
                            val safeDetail = redactApiKey(apiErrorMsg, trimmedKey)
                            val prefix = when (resp.code) {
                                400 -> "Invalid API key or bad request (HTTP 400)"
                                401 -> "Unauthorized API key (HTTP 401)"
                                403 -> "API key rejected or lacks permissions (HTTP 403)"
                                else -> "API key validation failed (HTTP ${resp.code})"
                            }
                            val fullMessage = if (safeDetail.isNotBlank()) "$prefix: $safeDetail" else prefix
                            continuation.resume(
                                Result.failure(GeminiApiException(fullMessage, statusCode = resp.code))
                            )
                        }
                    }
                }
            })
        }
    }

    private fun extractErrorMessage(bodyText: String): String {
        if (bodyText.isBlank()) return ""
        return runCatching {
            val root = json.parseToJsonElement(bodyText).jsonObject
            root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty()
        }.getOrDefault("")
    }
}
