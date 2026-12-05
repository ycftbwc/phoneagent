package dev.phoneagent.app.gemini

import dev.phoneagent.app.tools.AgentToolDispatcher
import dev.phoneagent.app.tools.ToolCallInput
import dev.phoneagent.app.tools.ToolDeclarationSpec
import dev.phoneagent.app.tools.ToolExecutionResult
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GeminiTextAgentTest {

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OkHttpClient.Builder()
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    @After
    fun tearDown() {
        server.shutdown()
        client.dispatcher.executorService.shutdown()
    }

    @Test
    fun multiStepFunctionCalling_preservesThoughtSignatureAndSendsFunctionResponse() = runTest {
        val step1Response = """
            {
              "candidates": [
                {
                  "content": {
                    "role": "model",
                    "parts": [
                      {
                        "thought": true,
                        "text": "Checking battery status first."
                      },
                      {
                        "functionCall": {
                          "id": "call_1",
                          "name": "get_battery",
                          "args": { "verbose": true }
                        },
                        "thoughtSignature": "sig_xyz_999"
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val step2Response = """
            {
              "candidates": [
                {
                  "content": {
                    "role": "model",
                    "parts": [
                      {
                        "thought": true,
                        "text": "Now I can answer."
                      },
                      {
                        "text": "Battery is at 87%."
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        server.enqueue(MockResponse().setResponseCode(200).setBody(step1Response))
        server.enqueue(MockResponse().setResponseCode(200).setBody(step2Response))

        val fakeDispatcher = object : AgentToolDispatcher {
            override fun toolDeclarations(): List<ToolDeclarationSpec> = listOf(
                ToolDeclarationSpec(
                    name = "get_battery",
                    description = "Gets battery level",
                    parametersSchema = buildJsonObject {
                        put("type", "OBJECT")
                    },
                )
            )

            override suspend fun executeTool(call: ToolCallInput): ToolExecutionResult {
                assertEquals("call_1", call.id)
                assertEquals("get_battery", call.name)
                return ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject { put("level", 87) },
                    displaySummary = "Battery 87%",
                    usedBackend = "Native",
                )
            }
        }

        val startedTools = mutableListOf<String>()
        val finishedTools = mutableListOf<ToolTraceItem>()

        val agent = GeminiTextAgent(client, baseUrl = server.url("/").toString().trimEnd('/'))
        val result = agent.runTurn(
            apiKey = "test-secret-key",
            model = "gemini-flash-lite-latest",
            userMessage = "What is my battery level?",
            toolDispatcher = fakeDispatcher,
            onToolStart = { startedTools.add(it) },
            onToolFinish = { finishedTools.add(it) },
        )

        assertEquals("Battery is at 87%.", result.text)
        assertEquals("gemini-flash-lite-latest", result.modelUsed)
        assertEquals(1, result.toolTraces.size)
        assertEquals(listOf("get_battery"), startedTools)
        assertEquals(1, finishedTools.size)
        assertTrue(finishedTools.first().ok)

        val req1 = server.takeRequest()
        assertEquals("test-secret-key", req1.getHeader("x-goog-api-key"))
        assertFalse(req1.path.orEmpty().contains("test-secret-key"))
        assertTrue(req1.path.orEmpty().endsWith("/v1beta/models/gemini-flash-lite-latest:generateContent"))
        val req1Body = json.parseToJsonElement(req1.body.readUtf8()).jsonObject
        val req1Thinking = req1Body["generationConfig"]!!.jsonObject["thinkingConfig"]!!
            .jsonObject["thinkingLevel"]!!.jsonPrimitive.content
        assertEquals("medium", req1Thinking)

        val req2 = server.takeRequest()
        val req2Body = json.parseToJsonElement(req2.body.readUtf8()).jsonObject
        val contents = req2Body["contents"]!!.jsonArray
        assertEquals(3, contents.size)

        // Turn 1: preserved model content with thought + thoughtSignature
        val modelTurn = contents[1].jsonObject
        assertEquals("model", modelTurn["role"]!!.jsonPrimitive.content)
        val modelParts = modelTurn["parts"]!!.jsonArray
        assertEquals("sig_xyz_999", modelParts[1].jsonObject["thoughtSignature"]!!.jsonPrimitive.content)

        // Turn 2: user turn with functionResponse
        val toolResponseTurn = contents[2].jsonObject
        assertEquals("user", toolResponseTurn["role"]!!.jsonPrimitive.content)
        val fr = toolResponseTurn["parts"]!!.jsonArray[0].jsonObject["functionResponse"]!!.jsonObject
        assertEquals("get_battery", fr["name"]!!.jsonPrimitive.content)
        assertEquals("call_1", fr["id"]!!.jsonPrimitive.content)
        assertEquals("87", fr["response"]!!.jsonObject["level"]!!.jsonPrimitive.content)
    }

    @Test
    fun apiKeyValidator_passesHeaderAndNeverLeaksKeyInErrors() = runTest {
        val rawKey = "AIzaSySecret123456"

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"models":[{"name":"models/gemini-flash-lite-latest"},{"name":"models/gemini-3.8-live"}]}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":{"code":401,"message":"API key $rawKey is invalid"}}""")
        )

        val validator = GeminiApiKeyValidator(client, baseUrl = server.url("/").toString().trimEnd('/'))

        val okResult = validator.validateKey(rawKey)
        assertTrue(okResult.isSuccess)
        assertEquals("Valid key (2 models available)", okResult.getOrNull())

        val req1 = server.takeRequest()
        assertEquals("/v1beta/models", req1.path)
        assertEquals(rawKey, req1.getHeader("x-goog-api-key"))

        val failResult = validator.validateKey(rawKey)
        assertTrue(failResult.isFailure)
        val errMsg = failResult.exceptionOrNull()?.message.orEmpty()
        assertTrue(errMsg.contains("HTTP 401"))
        assertFalse("Raw key must never appear in error message", errMsg.contains(rawKey))
        assertTrue(errMsg.contains("[REDACTED]"))
    }

    @Test
    fun liveVoiceClient_buildsValidSetupJsonWithoutInvalidFields() {
        val liveClient = GeminiLiveVoiceClient(client, wsBaseUrl = "wss://generativelanguage.googleapis.com")
        val setupJsonText = liveClient.buildSetupJson(
            model = "gemini-3.8-live",
            voiceName = "Kore",
            systemInstruction = "You are a helpful phone agent.",
            toolDeclarations = listOf(
                ToolDeclarationSpec(
                    name = "ping",
                    description = "Ping test",
                    parametersSchema = buildJsonObject { put("type", "OBJECT") },
                )
            ),
        )

        val root = json.parseToJsonElement(setupJsonText).jsonObject
        val setup = root["setup"]!!.jsonObject
        assertEquals("models/gemini-3.8-live", setup["model"]!!.jsonPrimitive.content)

        // inputAudioTranscription and outputAudioTranscription MUST be top-level inside setup
        assertTrue(setup.containsKey("inputAudioTranscription"))
        assertTrue(setup.containsKey("outputAudioTranscription"))

        val genConfig = setup["generationConfig"]!!.jsonObject
        assertFalse(genConfig.containsKey("inputAudioTranscription"))
        assertFalse(genConfig.containsKey("outputAudioTranscription"))
        assertEquals("AUDIO", genConfig["responseModalities"]!!.jsonArray[0].jsonPrimitive.content)
        val voiceName = genConfig["speechConfig"]!!
            .jsonObject["voiceConfig"]!!
            .jsonObject["prebuiltVoiceConfig"]!!
            .jsonObject["voiceName"]!!
            .jsonPrimitive.content
        assertEquals("Kore", voiceName)

        // Forbidden fields for gemini-3.8-live must NOT be present
        val forbidden = listOf("thinkingConfig", "thinkingLevel", "proactiveAudio", "enableAffectiveDialog")
        for (key in forbidden) {
            assertFalse("Forbidden key $key in setup", setup.containsKey(key))
            assertFalse("Forbidden key $key in generationConfig", genConfig.containsKey(key))
        }
    }

    @Test
    fun liveVoiceClient_extendedThinkingConfiguresNonBlockingToolsAndThinkingConfig() {
        val liveClient = GeminiLiveVoiceClient(client, wsBaseUrl = "wss://generativelanguage.googleapis.com")
        val setupJsonText = liveClient.buildSetupJson(
            model = "gemini-3.8-live-extended-thinking",
            voiceName = "Kore",
            systemInstruction = "Think carefully.",
            toolDeclarations = listOf(
                ToolDeclarationSpec(
                    name = "run_shell",
                    description = "Run shell command",
                    parametersSchema = buildJsonObject { put("type", "OBJECT") },
                )
            ),
            thinkingLevel = "MEDIUM",
        )

        val setup = json.parseToJsonElement(setupJsonText).jsonObject["setup"]!!.jsonObject
        assertEquals("models/gemini-3.8-live-extended-thinking", setup["model"]!!.jsonPrimitive.content)

        val genConfig = setup["generationConfig"]!!.jsonObject
        val thinkingLevel = genConfig["thinkingConfig"]!!.jsonObject["thinkingLevel"]!!.jsonPrimitive.content
        assertEquals("MEDIUM", thinkingLevel)

        val fnDecl = setup["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray[0].jsonObject
        assertEquals("NON_BLOCKING", fnDecl["behavior"]!!.jsonPrimitive.content)
    }

    @Test
    fun liveVoiceClient_webSocketHandshakeAndToolCall() = runBlocking(Dispatchers.Default) {
        withTimeout(10_000) {
            val setupReceived = CompletableFuture<JsonObject>()
            val toolResponseReceived = CompletableFuture<JsonObject>()

            server.enqueue(
                MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    private var msgCount = 0

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val parsed = json.parseToJsonElement(text).jsonObject
                        if (msgCount == 0) {
                            setupReceived.complete(parsed)
                            webSocket.send("""{"setupComplete":{}}""")
                            webSocket.send("""{"toolCall":{"functionCalls":[{"id":"tc_1","name":"get_battery","args":{}}]}}""")
                        } else if (parsed.containsKey("toolResponse")) {
                            toolResponseReceived.complete(parsed)
                            webSocket.close(1000, "done")
                        }
                        msgCount++
                    }
                })
            )

            val fakeDispatcher = object : AgentToolDispatcher {
                override fun toolDeclarations(): List<ToolDeclarationSpec> = emptyList()
                override suspend fun executeTool(call: ToolCallInput): ToolExecutionResult {
                    return ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject { put("level", 95) },
                        displaySummary = "Battery 95%",
                    )
                }
            }

            val liveClient = GeminiLiveVoiceClient(client, wsBaseUrl = server.url("/").toString().trimEnd('/'))
            val collected = mutableListOf<LiveVoiceEvent>()
            val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
                liveClient.events.take(3).toList(collected)
            }

            liveClient.connect(
                apiKey = "ws-test-key",
                model = "gemini-3.8-live",
                voiceName = "Kore",
                systemInstruction = "Be concise.",
                toolDispatcher = fakeDispatcher,
                scope = this,
            )

            val setupFrame = setupReceived.get(5, TimeUnit.SECONDS)
            assertNotNull(setupFrame["setup"])

            val toolRespFrame = toolResponseReceived.get(5, TimeUnit.SECONDS)
            val fnResps = toolRespFrame["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray
            assertEquals(1, fnResps.size)
            assertEquals("get_battery", fnResps[0].jsonObject["name"]!!.jsonPrimitive.content)
            assertEquals("tc_1", fnResps[0].jsonObject["id"]!!.jsonPrimitive.content)

            collectJob.join()
            assertTrue(collected.any { it is LiveVoiceEvent.Connected })
            assertTrue(collected.any { it is LiveVoiceEvent.SetupComplete })
            assertTrue(collected.any { it is LiveVoiceEvent.ToolActivity && it.name == "get_battery" && it.ok })
            liveClient.disconnect()
        }
    }
}
