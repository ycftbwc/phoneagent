package dev.phoneagent.app.gemini

import dev.phoneagent.app.tools.AgentToolDispatcher
import dev.phoneagent.app.tools.ToolCallInput
import java.io.IOException
import java.util.Base64
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

class GeminiTextAgent(
    private val client: OkHttpClient,
    private val baseUrl: String = "https://generativelanguage.googleapis.com",
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun runTurn(
        apiKey: String,
        model: String,
        userMessage: String,
        history: List<ChatMessage> = emptyList(),
        systemInstruction: String? = null,
        thinkingLevel: String? = "medium",
        imageAttachment: ImageAttachment? = null,
        attachments: List<ImageAttachment> = emptyList(),
        toolDispatcher: AgentToolDispatcher? = null,
        maxSteps: Int = 10,
        onToolStart: (name: String) -> Unit = {},
        onToolFinish: (ToolTraceItem) -> Unit = {},
    ): ChatTurnResult {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            throw GeminiApiException("API key is empty")
        }

        val normalizedModel = model.trim().removePrefix("models/")
        val normalizedBase = baseUrl.trimEnd('/')
        val endpoint = "$normalizedBase/v1beta/models/$normalizedModel:generateContent"

        val contents = mutableListOf<JsonElement>()
        for (msg in history) {
            if (msg.role == ChatRole.SYSTEM) continue
            val role = when (msg.role) {
                ChatRole.USER, ChatRole.TOOL -> "user"
                ChatRole.ASSISTANT -> "model"
                ChatRole.SYSTEM -> continue
            }
            val msgAttachments = buildList {
                msg.image?.let { add(it) }
                addAll(msg.attachments)
            }
            val parts = buildMessageParts(msg.text, msgAttachments)
            if (parts.isNotEmpty()) {
                contents.add(
                    buildJsonObject {
                        put("role", role)
                        put("parts", JsonArray(parts))
                    }
                )
            }
        }

        val currentAttachments = buildList {
            imageAttachment?.let { add(it) }
            addAll(attachments)
        }
        val currentUserParts = buildMessageParts(userMessage, currentAttachments)
        if (currentUserParts.isNotEmpty()) {
            contents.add(
                buildJsonObject {
                    put("role", "user")
                    put("parts", JsonArray(currentUserParts))
                }
            )
        }

        val effectiveSystemInstruction = systemInstruction?.takeIf { it.isNotBlank() }
            ?: history.filter { it.role == ChatRole.SYSTEM && it.text.isNotBlank() }
                .joinToString("\n") { it.text }
                .takeIf { it.isNotBlank() }

        val toolDeclarations = toolDispatcher?.toolDeclarations().orEmpty()
        val toolsJson = if (toolDeclarations.isNotEmpty()) {
            buildJsonArray {
                add(
                    buildJsonObject {
                        put(
                            "functionDeclarations",
                            buildJsonArray {
                                for (spec in toolDeclarations) {
                                    add(
                                        buildJsonObject {
                                            put("name", spec.name)
                                            put("description", spec.description)
                                            put("parameters", spec.parametersSchema)
                                        }
                                    )
                                }
                            }
                        )
                    }
                )
            }
        } else {
            null
        }

        val toolTraces = mutableListOf<ToolTraceItem>()
        var activeThinkingLevel = thinkingLevel?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it != "off" }

        for (step in 0 until maxSteps.coerceAtLeast(1)) {
            fun buildPayload(level: String?): String {
                val requestBodyObj = buildJsonObject {
                    put("contents", JsonArray(contents))
                    if (effectiveSystemInstruction != null) {
                        put(
                            "systemInstruction",
                            buildJsonObject {
                                put(
                                    "parts",
                                    buildJsonArray {
                                        add(buildJsonObject { put("text", effectiveSystemInstruction) })
                                    }
                                )
                            }
                        )
                    }
                    if (level != null) {
                        put(
                            "generationConfig",
                            buildJsonObject {
                                put(
                                    "thinkingConfig",
                                    buildJsonObject {
                                        put("thinkingLevel", level)
                                    }
                                )
                            }
                        )
                    }
                    if (toolsJson != null) {
                        put("tools", toolsJson)
                    }
                }
                return json.encodeToString(requestBodyObj)
            }

            val responseJson = try {
                postGenerateContent(
                    endpoint = endpoint,
                    apiKey = trimmedKey,
                    payload = buildPayload(activeThinkingLevel),
                )
            } catch (e: GeminiApiException) {
                val msgLower = e.message.orEmpty().lowercase()
                if (e.statusCode == 400 && activeThinkingLevel != null &&
                    (msgLower.contains("thinking") || msgLower.contains("thinking_level") || msgLower.contains("thinkinglevel"))
                ) {
                    activeThinkingLevel = null
                    postGenerateContent(
                        endpoint = endpoint,
                        apiKey = trimmedKey,
                        payload = buildPayload(null),
                    )
                } else {
                    throw e
                }
            }

            val candidate = responseJson["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: throw GeminiApiException("Gemini returned no candidates")

            val modelContent = candidate["content"]?.jsonObject
                ?: throw GeminiApiException("Gemini candidate contained no content")

            // Preserve the raw model turn JsonObject verbatim (including thought / thoughtSignature).
            contents.add(modelContent)

            val parts = modelContent["parts"]?.jsonArray.orEmpty()
            val functionCallParts = parts.mapNotNull { element ->
                val obj = element.jsonObject
                obj["functionCall"]?.jsonObject?.let { obj to it }
            }

            if (functionCallParts.isEmpty() || toolDispatcher == null) {
                val text = parts.mapNotNull { element ->
                    val obj = element.jsonObject
                    val isThought = obj["thought"]?.jsonPrimitive?.booleanOrNull == true
                    if (isThought) null else obj["text"]?.jsonPrimitive?.contentOrNull
                }.joinToString("").trim()

                return ChatTurnResult(
                    text = text,
                    toolTraces = toolTraces.toList(),
                    modelUsed = normalizedModel,
                )
            }

            val functionResponseParts = mutableListOf<JsonElement>()
            for ((_, fcObj) in functionCallParts) {
                val name = fcObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val id = fcObj["id"]?.jsonPrimitive?.contentOrNull
                val args = fcObj["args"]?.jsonObject ?: buildJsonObject {}

                onToolStart(name)
                val execResult = toolDispatcher.executeTool(
                    ToolCallInput(id = id, name = name, args = args)
                )
                val trace = ToolTraceItem(
                    name = name,
                    backend = execResult.usedBackend,
                    summary = execResult.displaySummary,
                    ok = execResult.ok,
                )
                toolTraces.add(trace)
                onToolFinish(trace)

                functionResponseParts.add(
                    buildJsonObject {
                        put(
                            "functionResponse",
                            buildJsonObject {
                                put("name", name)
                                if (id != null) {
                                    put("id", id)
                                }
                                put("response", execResult.output)
                            }
                        )
                    }
                )
            }

            contents.add(
                buildJsonObject {
                    put("role", "user")
                    put("parts", JsonArray(functionResponseParts))
                }
            )
        }

        throw GeminiApiException("Exceeded maximum tool-calling steps ($maxSteps)")
    }

    private fun buildMessageParts(text: String, attachments: List<ImageAttachment>): List<JsonElement> {
        val parts = mutableListOf<JsonElement>()
        if (text.isNotEmpty()) {
            parts.add(buildJsonObject { put("text", text) })
        }
        for (att in attachments) {
            if (att.mimeType.startsWith("text/") && att.bytes.size <= 180_000) {
                val label = att.fileName.ifBlank { "attachment.txt" }
                val textBody = att.bytes.toString(Charsets.UTF_8)
                parts.add(buildJsonObject { put("text", "--- Attached File: $label ---\n$textBody") })
            } else {
                val encoded = Base64.getEncoder().encodeToString(att.bytes)
                parts.add(
                    buildJsonObject {
                        put(
                            "inlineData",
                            buildJsonObject {
                                put("mimeType", att.mimeType)
                                put("data", encoded)
                            }
                        )
                    }
                )
            }
        }
        return parts
    }

    private suspend fun postGenerateContent(
        endpoint: String,
        apiKey: String,
        payload: String,
    ): JsonObject {
        val request = Request.Builder()
            .url(endpoint)
            .header("x-goog-api-key", apiKey)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation {
                call.cancel()
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!continuation.isActive) return
                    val safeMsg = redactApiKey(e.message ?: "Network error", apiKey)
                    continuation.resumeWithException(
                        GeminiApiException("Gemini request failed: $safeMsg", cause = e)
                    )
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { resp ->
                        if (!continuation.isActive) return
                        val bodyText = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            val detail = extractErrorMessage(bodyText)
                            val safeDetail = redactApiKey(detail, apiKey)
                            val msg = if (safeDetail.isNotBlank()) {
                                "Gemini API error (HTTP ${resp.code}): $safeDetail"
                            } else {
                                "Gemini API error (HTTP ${resp.code})"
                            }
                            continuation.resumeWithException(
                                GeminiApiException(msg, statusCode = resp.code)
                            )
                            return
                        }

                        try {
                            val parsed = json.parseToJsonElement(bodyText).jsonObject
                            continuation.resume(parsed)
                        } catch (t: Throwable) {
                            val safeMsg = redactApiKey(t.message, apiKey)
                            continuation.resumeWithException(
                                GeminiApiException("Failed to parse Gemini response: $safeMsg", cause = t)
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
            json.parseToJsonElement(bodyText).jsonObject["error"]
                ?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty()
        }.getOrDefault("")
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
