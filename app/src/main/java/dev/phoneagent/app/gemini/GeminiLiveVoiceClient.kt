package dev.phoneagent.app.gemini

import dev.phoneagent.app.tools.AgentToolDispatcher
import dev.phoneagent.app.tools.ToolCallInput
import dev.phoneagent.app.tools.ToolDeclarationSpec
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

class GeminiLiveVoiceClient(
    private val client: OkHttpClient,
    private val wsBaseUrl: String = "wss://generativelanguage.googleapis.com",
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _events = MutableSharedFlow<LiveVoiceEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<LiveVoiceEvent> = _events.asSharedFlow()

    private val _isSetupComplete = MutableStateFlow(false)
    val isSetupComplete: StateFlow<Boolean> = _isSetupComplete.asStateFlow()

    @Volatile
    private var webSocket: WebSocket? = null

    fun connect(
        apiKey: String,
        model: String,
        voiceName: String,
        systemInstruction: String,
        toolDispatcher: AgentToolDispatcher,
        scope: CoroutineScope,
        thinkingLevel: String = "LOW",
        interruptLiveResponses: Boolean = true,
    ) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            _events.tryEmit(LiveVoiceEvent.Error("API key is empty"))
            return
        }

        disconnect()
        _isSetupComplete.value = false

        val normalizedBase = wsBaseUrl.trimEnd('/')
        val wsUrl = "$normalizedBase/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$trimmedKey"
        val setupJson = buildSetupJson(
            model = model,
            voiceName = voiceName,
            systemInstruction = systemInstruction,
            toolDeclarations = toolDispatcher.toolDeclarations(),
            thinkingLevel = thinkingLevel,
            interruptLiveResponses = interruptLiveResponses,
        )

        val request = Request.Builder()
            .url(wsUrl)
            .build()

        webSocket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    _events.tryEmit(LiveVoiceEvent.Connected)
                    webSocket.send(setupJson)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleServerMessage(
                        rawText = text,
                        webSocket = webSocket,
                        toolDispatcher = toolDispatcher,
                        scope = scope,
                        apiKey = trimmedKey,
                    )
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    handleServerMessage(
                        rawText = bytes.utf8(),
                        webSocket = webSocket,
                        toolDispatcher = toolDispatcher,
                        scope = scope,
                        apiKey = trimmedKey,
                    )
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    _isSetupComplete.value = false
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    _isSetupComplete.value = false
                    if (this@GeminiLiveVoiceClient.webSocket === webSocket) {
                        this@GeminiLiveVoiceClient.webSocket = null
                    }
                    val safeReason = redactApiKey(reason.ifBlank { "Closed ($code)" }, trimmedKey)
                    _events.tryEmit(LiveVoiceEvent.Disconnected(safeReason))
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    _isSetupComplete.value = false
                    if (this@GeminiLiveVoiceClient.webSocket === webSocket) {
                        this@GeminiLiveVoiceClient.webSocket = null
                    }
                    val respDetail = runCatching {
                        response?.let { r ->
                            val body = r.body?.string()?.take(300).orEmpty()
                            if (body.isNotBlank()) "HTTP ${r.code}: $body" else "HTTP ${r.code} ${r.message}"
                        }
                    }.getOrNull().orEmpty()
                    val rawMsg = listOfNotNull(
                        t.message?.takeIf { it.isNotBlank() },
                        respDetail.takeIf { it.isNotBlank() }
                    ).joinToString(" — ").ifBlank { "WebSocket connection failed" }
                    val safeMessage = redactApiKey(rawMsg, trimmedKey)
                    _events.tryEmit(LiveVoiceEvent.Error(safeMessage))
                    _events.tryEmit(LiveVoiceEvent.Disconnected(safeMessage))
                }
            },
        )
    }

    fun sendAudioChunk(pcm16kMono: ByteArray) {
        if (pcm16kMono.isEmpty()) return
        val encoded = Base64.getEncoder().encodeToString(pcm16kMono)
        val payload = buildJsonObject {
            put(
                "realtimeInput",
                buildJsonObject {
                    put(
                        "audio",
                        buildJsonObject {
                            put("data", encoded)
                            put("mimeType", "audio/pcm;rate=16000")
                        }
                    )
                }
            )
        }
        webSocket?.send(json.encodeToString(payload))
    }

    fun sendText(text: String) {
        if (text.isBlank()) return
        val payload = buildJsonObject {
            put(
                "realtimeInput",
                buildJsonObject {
                    put("text", text)
                }
            )
        }
        webSocket?.send(json.encodeToString(payload))
    }

    fun sendVideoFrame(jpegBytes: ByteArray) {
        if (jpegBytes.isEmpty()) return
        val encoded = Base64.getEncoder().encodeToString(jpegBytes)
        val payload = buildJsonObject {
            put(
                "realtimeInput",
                buildJsonObject {
                    put(
                        "video",
                        buildJsonObject {
                            put("data", encoded)
                            put("mimeType", "image/jpeg")
                        }
                    )
                }
            )
        }
        webSocket?.send(json.encodeToString(payload))
    }

    fun disconnect() {
        val current = webSocket
        webSocket = null
        _isSetupComplete.value = false
        current?.close(1000, "Client disconnected")
    }

    internal fun buildSetupJson(
        model: String,
        voiceName: String,
        systemInstruction: String,
        toolDeclarations: List<ToolDeclarationSpec>,
        thinkingLevel: String = "LOW",
        interruptLiveResponses: Boolean = true,
    ): String {
        val bareModel = model.trim().removePrefix("models/")
        val normalizedModel = "models/$bareModel"
        val lowerModel = bareModel.lowercase()
        val normalizedLevel = thinkingLevel.trim().uppercase()
        val isExtendedThinkingModel = lowerModel.contains("extended-thinking")
        val isUnifiedThinkingModel = lowerModel.startsWith("gemini-4-live")
        val useAsyncThinking = isExtendedThinkingModel ||
            (isUnifiedThinkingModel && normalizedLevel in setOf("LOW", "MEDIUM", "HIGH"))
        val effectiveThinkingLevel = if (normalizedLevel in setOf("LOW", "MEDIUM", "HIGH")) {
            normalizedLevel
        } else {
            "LOW"
        }

        val setupObj = buildJsonObject {
            put(
                "setup",
                buildJsonObject {
                    put("model", normalizedModel)
                    put(
                        "generationConfig",
                        buildJsonObject {
                            put(
                                "responseModalities",
                                buildJsonArray {
                                    add(kotlinx.serialization.json.JsonPrimitive("AUDIO"))
                                }
                            )
                            put(
                                "speechConfig",
                                buildJsonObject {
                                    put(
                                        "voiceConfig",
                                        buildJsonObject {
                                            put(
                                                "prebuiltVoiceConfig",
                                                buildJsonObject {
                                                    put("voiceName", voiceName)
                                                }
                                            )
                                        }
                                    )
                                }
                            )
                            if (useAsyncThinking) {
                                put(
                                    "thinkingConfig",
                                    buildJsonObject {
                                        put("thinkingLevel", effectiveThinkingLevel)
                                    }
                                )
                            }
                        }
                    )
                    if (systemInstruction.isNotBlank()) {
                        put(
                            "systemInstruction",
                            buildJsonObject {
                                put(
                                    "parts",
                                    buildJsonArray {
                                        add(buildJsonObject { put("text", systemInstruction) })
                                    }
                                )
                            }
                        )
                    }
                    if (toolDeclarations.isNotEmpty()) {
                        put(
                            "tools",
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
                                                            if (useAsyncThinking) {
                                                                put("behavior", "NON_BLOCKING")
                                                            }
                                                            put("parameters", spec.parametersSchema)
                                                        }
                                                    )
                                                }
                                            }
                                        )
                                    }
                                )
                            }
                        )
                    }
                    put("inputAudioTranscription", buildJsonObject {})
                    put("outputAudioTranscription", buildJsonObject {})
                    if (!interruptLiveResponses) {
                        put(
                            "realtimeInputConfig",
                            buildJsonObject {
                                put("activityHandling", "NO_INTERRUPTION")
                            }
                        )
                    }
                }
            )
        }
        return json.encodeToString(setupObj)
    }

    private fun handleServerMessage(
        rawText: String,
        webSocket: WebSocket,
        toolDispatcher: AgentToolDispatcher,
        scope: CoroutineScope,
        apiKey: String,
    ) {
        val root = runCatching { json.parseToJsonElement(rawText).jsonObject }
            .getOrElse { err ->
                val safeMsg = redactApiKey(err.message ?: "Invalid server frame", apiKey)
                _events.tryEmit(LiveVoiceEvent.Error("Failed to parse Live API frame: $safeMsg"))
                return
            }

        val serverError = root["error"]?.jsonObject
        if (serverError != null) {
            val errMsg = serverError["message"]?.jsonPrimitive?.contentOrNull ?: serverError.toString()
            _events.tryEmit(LiveVoiceEvent.Error(redactApiKey(errMsg, apiKey)))
            return
        }

        if (root.containsKey("setupComplete")) {
            _isSetupComplete.value = true
            _events.tryEmit(LiveVoiceEvent.SetupComplete)
        }

        val serverContent = root["serverContent"]?.jsonObject
        if (serverContent != null) {
            if (serverContent["interrupted"]?.jsonPrimitive?.booleanOrNull == true) {
                _events.tryEmit(LiveVoiceEvent.Interrupted)
            }

            val interactionStatus = serverContent["interactionStatus"]?.jsonPrimitive?.contentOrNull
            if (!interactionStatus.isNullOrBlank()) {
                _events.tryEmit(LiveVoiceEvent.InteractionStatusChanged(interactionStatus))
            }

            val modelTurn = serverContent["modelTurn"]?.jsonObject
            val parts = modelTurn?.get("parts")?.jsonArray.orEmpty()
            for (partElement in parts) {
                val partObj = partElement.jsonObject
                if (partObj["thought"]?.jsonPrimitive?.booleanOrNull == true) continue
                val inlineData = partObj["inlineData"]?.jsonObject ?: continue
                val base64Data = inlineData["data"]?.jsonPrimitive?.contentOrNull ?: continue
                if (base64Data.isNotEmpty()) {
                    runCatching { Base64.getDecoder().decode(base64Data) }
                        .onSuccess { pcmBytes ->
                            _events.tryEmit(LiveVoiceEvent.AudioOutputChunk(pcmBytes))
                        }
                }
            }

            val interimText = serverContent["interimInputTranscription"]
                ?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
            if (!interimText.isNullOrEmpty()) {
                _events.tryEmit(LiveVoiceEvent.InputTranscript(interimText, isInterim = true))
            }

            val inputText = serverContent["inputTranscription"]
                ?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
            if (!inputText.isNullOrEmpty()) {
                _events.tryEmit(LiveVoiceEvent.InputTranscript(inputText, isInterim = false))
            }

            val outputText = serverContent["outputTranscription"]
                ?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
            if (!outputText.isNullOrEmpty()) {
                _events.tryEmit(LiveVoiceEvent.OutputTranscript(outputText))
            }

            if (serverContent["turnComplete"]?.jsonPrimitive?.booleanOrNull == true) {
                _events.tryEmit(LiveVoiceEvent.TurnComplete)
            }
        }

        val toolCall = root["toolCall"]?.jsonObject
        val functionCalls = toolCall?.get("functionCalls")?.jsonArray.orEmpty()
        if (functionCalls.isNotEmpty()) {
            scope.launch {
                executeAndRespondToolCalls(
                    functionCalls = functionCalls.map { it.jsonObject },
                    webSocket = webSocket,
                    toolDispatcher = toolDispatcher,
                    apiKey = apiKey,
                )
            }
        }
    }

    private suspend fun executeAndRespondToolCalls(
        functionCalls: List<JsonObject>,
        webSocket: WebSocket,
        toolDispatcher: AgentToolDispatcher,
        apiKey: String,
    ) {
        val responses = mutableListOf<JsonObject>()
        for (fc in functionCalls) {
            val name = fc["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val id = fc["id"]?.jsonPrimitive?.contentOrNull
            val args = fc["args"]?.jsonObject ?: buildJsonObject {}

            val result = try {
                toolDispatcher.executeTool(ToolCallInput(id = id, name = name, args = args))
            } catch (err: Throwable) {
                val safeMsg = redactApiKey(err.message ?: "Tool execution failed", apiKey)
                _events.tryEmit(LiveVoiceEvent.ToolActivity(name = name, summary = safeMsg, ok = false))
                responses.add(
                    buildJsonObject {
                        put("name", name)
                        if (id != null) put("id", id)
                        put("response", buildJsonObject { put("error", safeMsg) })
                    }
                )
                continue
            }

            _events.tryEmit(
                LiveVoiceEvent.ToolActivity(
                    name = name,
                    summary = result.displaySummary,
                    ok = result.ok,
                )
            )
            responses.add(
                buildJsonObject {
                    put("name", name)
                    if (id != null) put("id", id)
                    put("response", result.output)
                }
            )
        }

        val toolResponsePayload = buildJsonObject {
            put(
                "toolResponse",
                buildJsonObject {
                    put(
                        "functionResponses",
                        buildJsonArray {
                            for (resp in responses) {
                                add(resp)
                            }
                        }
                    )
                }
            )
        }
        webSocket.send(json.encodeToString(toolResponsePayload))
    }
}
