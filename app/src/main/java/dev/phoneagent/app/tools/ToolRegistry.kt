package dev.phoneagent.app.tools

import android.content.Context
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.AuditEntry
import dev.phoneagent.app.data.AuditLogStore
import dev.phoneagent.app.data.AuditOutcome
import dev.phoneagent.app.privilege.CommandExecutor
import dev.phoneagent.app.security.CommandRiskClassifier
import dev.phoneagent.app.security.ConfirmationDecision
import dev.phoneagent.app.security.ConfirmationGate
import dev.phoneagent.app.security.SecretRedactor
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

class ToolRegistry(
    context: Context,
    private val commandExecutor: CommandExecutor,
    private val confirmationGate: ConfirmationGate,
    permissionBroker: PermissionBroker,
    contextCollector: DeviceContextCollector,
    private val auditLogStore: AuditLogStore,
    private val settingsProvider: () -> AgentSettings,
    screenCaptureManager: ScreenCaptureManager? = null,
    liveScreenFrameSink: ((ByteArray) -> Boolean)? = null,
    visionScreenAnalyzer: (suspend (ByteArray, String) -> String?)? = null,
) : AgentToolDispatcher {

    private val tools = AssistantTools(
        context = context.applicationContext,
        commandExecutor = commandExecutor,
        permissionBroker = permissionBroker,
        contextCollector = contextCollector,
        settingsProvider = settingsProvider,
        screenCaptureManager = screenCaptureManager,
        liveScreenFrameSink = liveScreenFrameSink,
        visionScreenAnalyzer = visionScreenAnalyzer,
    )

    override fun toolDeclarations(): List<ToolDeclarationSpec> = listOf(
        ToolDeclarationSpec(
            name = "get_device_status",
            description = "Get current device status including battery, network, volume, brightness, DND, memory, storage, and privilege backend.",
            parametersSchema = schema(),
        ),
        ToolDeclarationSpec(
            name = "volume_control",
            description = "Get, set, mute, or unmute device volume for a given audio stream.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "Action: get, set, mute, or unmute"),
                    "stream" to prop("string", "Audio stream: media, ring, alarm, notification, or call"),
                    "percent" to prop("integer", "Target volume percentage (0-100) when action is set"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "media_control",
            description = "Control media playback (play_pause, play, pause, next, previous, stop).",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "Media action: play_pause, play, pause, next, previous, stop"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "set_flashlight",
            description = "Turn the device flashlight/torch on or off.",
            parametersSchema = schema(
                properties = mapOf(
                    "enabled" to prop("boolean", "True to turn flashlight on, false to turn off"),
                ),
                required = listOf("enabled"),
            ),
        ),
        ToolDeclarationSpec(
            name = "set_brightness",
            description = "Set screen brightness percentage (0-100) and/or auto-brightness mode.",
            parametersSchema = schema(
                properties = mapOf(
                    "percent" to prop("integer", "Brightness percentage 0-100"),
                    "auto" to prop("boolean", "Enable or disable automatic brightness"),
                ),
            ),
        ),
        ToolDeclarationSpec(
            name = "set_dnd",
            description = "Set Do Not Disturb mode (off, priority, alarms, total_silence).",
            parametersSchema = schema(
                properties = mapOf(
                    "mode" to prop("string", "DND mode: off, priority, alarms, or total_silence"),
                ),
                required = listOf("mode"),
            ),
        ),
        ToolDeclarationSpec(
            name = "set_alarm",
            description = "Set an alarm for a specific hour and minute.",
            parametersSchema = schema(
                properties = mapOf(
                    "hour" to prop("integer", "Hour in 24-hour format (0-23)"),
                    "minute" to prop("integer", "Minute (0-59)"),
                    "message" to prop("string", "Optional alarm label"),
                ),
                required = listOf("hour", "minute"),
            ),
        ),
        ToolDeclarationSpec(
            name = "set_timer",
            description = "Set a countdown timer for a number of seconds.",
            parametersSchema = schema(
                properties = mapOf(
                    "seconds" to prop("integer", "Timer duration in seconds"),
                    "message" to prop("string", "Optional timer label"),
                ),
                required = listOf("seconds"),
            ),
        ),
        ToolDeclarationSpec(
            name = "list_apps",
            description = "List installed launchable apps, optionally filtered by query.",
            parametersSchema = schema(
                properties = mapOf(
                    "query" to prop("string", "Optional search filter for app name or package"),
                    "include_system" to prop("boolean", "Whether to include system apps (default false)"),
                ),
            ),
        ),
        ToolDeclarationSpec(
            name = "launch_app",
            description = "Launch an app by name or package name.",
            parametersSchema = schema(
                properties = mapOf(
                    "app" to prop("string", "App name or package name"),
                ),
                required = listOf("app"),
            ),
        ),
        ToolDeclarationSpec(
            name = "open_url",
            description = "Open an http or https URL in the default browser.",
            parametersSchema = schema(
                properties = mapOf(
                    "url" to prop("string", "HTTP or HTTPS URL to open"),
                ),
                required = listOf("url"),
            ),
        ),
        ToolDeclarationSpec(
            name = "search_contacts",
            description = "Search device contacts by name or phone number.",
            parametersSchema = schema(
                properties = mapOf(
                    "query" to prop("string", "Name or phone number query"),
                ),
                required = listOf("query"),
            ),
        ),
        ToolDeclarationSpec(
            name = "query_calendar",
            description = "Query upcoming calendar events.",
            parametersSchema = schema(
                properties = mapOf(
                    "hours_ahead" to prop("integer", "How many hours ahead to look (default 24)"),
                ),
            ),
        ),
        ToolDeclarationSpec(
            name = "add_calendar_event",
            description = "Add a new calendar event.",
            parametersSchema = schema(
                properties = mapOf(
                    "title" to prop("string", "Event title"),
                    "start_epoch_ms" to prop("integer", "Start time in epoch milliseconds"),
                    "duration_minutes" to prop("integer", "Duration in minutes (default 60)"),
                    "location" to prop("string", "Optional event location"),
                ),
                required = listOf("title", "start_epoch_ms"),
            ),
        ),
        ToolDeclarationSpec(
            name = "place_call",
            description = "Dial or place a phone call to a number or contact name.",
            parametersSchema = schema(
                properties = mapOf(
                    "target" to prop("string", "Phone number or contact name"),
                    "direct_call" to prop("boolean", "True to place call immediately, false to open dialer"),
                ),
                required = listOf("target"),
            ),
        ),
        ToolDeclarationSpec(
            name = "send_sms",
            description = "Send an SMS message or open an SMS draft.",
            parametersSchema = schema(
                properties = mapOf(
                    "phone_number" to prop("string", "Recipient phone number"),
                    "message" to prop("string", "SMS message text"),
                    "send_directly" to prop("boolean", "True to send directly, false to open SMS app draft"),
                ),
                required = listOf("phone_number", "message"),
            ),
        ),
        ToolDeclarationSpec(
            name = "read_notifications",
            description = "Read recent notifications from the device.",
            parametersSchema = schema(
                properties = mapOf(
                    "limit" to prop("integer", "Maximum number of notifications to return (default 15)"),
                ),
            ),
        ),
        ToolDeclarationSpec(
            name = "see_screen",
            description = "Capture a fresh screenshot of the user's screen and send it visually to Gemini Live (or analyze it visually in chat), falling back to UI hierarchy.",
            parametersSchema = schema(
                properties = mapOf(
                    "question" to prop("string", "Optional specific question about what is on the screen"),
                ),
            ),
        ),
        ToolDeclarationSpec(
            name = "get_screen_ui",
            description = "Inspect the current screen UI hierarchy and visible elements.",
            parametersSchema = schema(),
        ),
        ToolDeclarationSpec(
            name = "ui_interact",
            description = "Interact with the screen UI (tap, swipe, back, home, recents, notifications, input_text).",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "Action: tap, swipe, back, home, recents, notifications, input_text"),
                    "x" to prop("number", "X coordinate for tap or swipe start"),
                    "y" to prop("number", "Y coordinate for tap or swipe start"),
                    "x2" to prop("number", "End X coordinate for swipe"),
                    "y2" to prop("number", "End Y coordinate for swipe"),
                    "text" to prop("string", "Text to input when action is input_text"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "toggle_connectivity",
            description = "Toggle Wi-Fi, mobile data, Bluetooth, or airplane mode.",
            parametersSchema = schema(
                properties = mapOf(
                    "target" to prop("string", "Target: wifi, data, bluetooth, or airplane"),
                    "enabled" to prop("boolean", "True to enable, false to disable"),
                ),
                required = listOf("target", "enabled"),
            ),
        ),
        ToolDeclarationSpec(
            name = "run_shell",
            description = "Execute a shell command via Shizuku or Root.",
            parametersSchema = schema(
                properties = mapOf(
                    "command" to prop("string", "Shell command to execute"),
                    "timeout_ms" to prop("integer", "Timeout in milliseconds (default 15000)"),
                ),
                required = listOf("command"),
            ),
        ),
    )

    override suspend fun executeTool(call: ToolCallInput): ToolExecutionResult {
        val toolName = call.name.trim().lowercase()
        val args = call.args
        val settings = settingsProvider()
        val detail = if (toolName == "run_shell") {
            args.str("command").orEmpty()
        } else {
            args.toString()
        }
        val redactedDetail = SecretRedactor.redact(detail)

        val agentMarkedRisky = args.bool("agent_marked_risky") == true
        val agentRiskReason = args.str("agent_risk_reason")

        val assessment = if (toolName == "run_shell") {
            CommandRiskClassifier.classifyShellCommand(detail)
        } else {
            CommandRiskClassifier.classifyToolAction(
                toolName = toolName,
                argsSummary = redactedDetail,
                agentMarkedRisky = agentMarkedRisky,
                agentReason = agentRiskReason,
            )
        }

        val backendLabel = commandExecutor.status.value.identityLabel
        val decision = confirmationGate.checkAndAwait(
            actionName = toolName,
            detail = redactedDetail,
            assessment = assessment,
            securityMode = settings.securityMode,
            backendLabel = backendLabel,
            agentMarkedRisky = agentMarkedRisky,
            agentRiskReason = agentRiskReason,
        )

        if (decision == ConfirmationDecision.DENY) {
            val deniedMsg = "Action '$toolName' denied by user"
            auditLogStore.record(
                AuditEntry(
                    actionName = toolName,
                    detail = redactedDetail,
                    backend = backendLabel,
                    riskLevel = assessment.level.name,
                    outcome = AuditOutcome.DENIED_BY_USER,
                    resultSummary = deniedMsg,
                )
            )
            return ToolExecutionResult(
                ok = false,
                output = buildJsonObject { put("error", deniedMsg) },
                displaySummary = deniedMsg,
                usedBackend = "Policy",
            )
        }

        val rawResult = dispatchTool(toolName, args)
        val redactedResult = rawResult.copy(
            output = redactJsonObject(rawResult.output),
            displaySummary = SecretRedactor.redact(rawResult.displaySummary),
        )

        auditLogStore.record(
            AuditEntry(
                actionName = toolName,
                detail = redactedDetail,
                backend = redactedResult.usedBackend,
                riskLevel = assessment.level.name,
                outcome = if (redactedResult.ok) AuditOutcome.ALLOWED else AuditOutcome.FAILED,
                resultSummary = redactedResult.displaySummary,
            )
        )

        return redactedResult
    }

    private suspend fun dispatchTool(toolName: String, args: JsonObject): ToolExecutionResult {
        return when (toolName) {
            "get_device_status" -> tools.getDeviceStatus()
            "volume_control" -> tools.volumeControl(
                action = args.str("action") ?: "get",
                stream = args.str("stream") ?: "media",
                percent = args.int("percent"),
            )
            "media_control" -> tools.mediaControl(
                action = args.str("action") ?: "play_pause",
            )
            "set_flashlight" -> tools.setFlashlight(
                enabled = args.bool("enabled") ?: false,
            )
            "set_brightness" -> tools.setBrightness(
                percent = args.int("percent"),
                auto = args.bool("auto"),
            )
            "set_dnd" -> tools.setDnd(
                mode = args.str("mode") ?: "off",
            )
            "set_alarm" -> tools.setAlarm(
                hour = args.int("hour") ?: 8,
                minute = args.int("minute") ?: 0,
                message = args.str("message"),
            )
            "set_timer" -> tools.setTimer(
                seconds = args.int("seconds") ?: 60,
                message = args.str("message"),
            )
            "list_apps" -> tools.listApps(
                query = args.str("query"),
                includeSystem = args.bool("include_system") ?: false,
            )
            "launch_app" -> tools.launchApp(
                app = args.str("app").orEmpty(),
            )
            "open_url" -> tools.openUrl(
                url = args.str("url").orEmpty(),
            )
            "search_contacts" -> tools.searchContacts(
                query = args.str("query").orEmpty(),
            )
            "query_calendar" -> tools.queryCalendar(
                hoursAhead = args.int("hours_ahead") ?: 24,
            )
            "add_calendar_event" -> tools.addCalendarEvent(
                title = args.str("title") ?: "Event",
                startEpochMs = args.long("start_epoch_ms") ?: System.currentTimeMillis(),
                durationMinutes = args.int("duration_minutes") ?: 60,
                location = args.str("location"),
            )
            "place_call" -> tools.placeCall(
                target = args.str("target").orEmpty(),
                directCall = args.bool("direct_call") ?: false,
            )
            "send_sms" -> tools.sendSms(
                phoneNumber = args.str("phone_number").orEmpty(),
                message = args.str("message").orEmpty(),
                sendDirectly = args.bool("send_directly") ?: false,
            )
            "read_notifications" -> tools.readNotifications(
                limit = args.int("limit") ?: 15,
            )
            "see_screen" -> tools.seeScreen(
                question = args.str("question"),
            )
            "get_screen_ui" -> tools.getScreenUi()
            "ui_interact" -> tools.uiInteract(
                action = args.str("action").orEmpty(),
                x = args.float("x"),
                y = args.float("y"),
                x2 = args.float("x2"),
                y2 = args.float("y2"),
                text = args.str("text"),
            )
            "toggle_connectivity" -> tools.toggleConnectivity(
                target = args.str("target").orEmpty(),
                enabled = args.bool("enabled") ?: true,
            )
            "run_shell" -> tools.runShell(
                command = args.str("command").orEmpty(),
                timeoutMs = args.long("timeout_ms") ?: 15_000L,
            )
            else -> ToolExecutionResult(
                ok = false,
                output = buildJsonObject { put("error", "Unknown tool: $toolName") },
                displaySummary = "Unknown tool: $toolName",
                usedBackend = "Native",
            )
        }
    }

    private fun redactJsonObject(obj: JsonObject): JsonObject = buildJsonObject {
        obj.forEach { (key, value) ->
            put(key, redactJsonElement(value))
        }
    }

    private fun redactJsonElement(element: JsonElement): JsonElement = when (element) {
        is JsonPrimitive -> if (element.isString) {
            JsonPrimitive(SecretRedactor.redact(element.content))
        } else {
            element
        }
        is JsonObject -> redactJsonObject(element)
        is JsonArray -> buildJsonArray {
            element.forEach { add(redactJsonElement(it)) }
        }
    }

    private fun schema(
        properties: Map<String, JsonObject> = emptyMap(),
        required: List<String> = emptyList(),
    ): JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            properties.forEach { (k, v) -> put(k, v) }
        })
        if (required.isNotEmpty()) {
            put("required", buildJsonArray {
                required.forEach { add(JsonPrimitive(it)) }
            })
        }
    }

    private fun prop(type: String, description: String): JsonObject = buildJsonObject {
        put("type", type)
        put("description", description)
    }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.int(key: String): Int? = this[key]?.jsonPrimitive?.intOrNull
    private fun JsonObject.long(key: String): Long? = this[key]?.jsonPrimitive?.longOrNull
    private fun JsonObject.float(key: String): Float? = this[key]?.jsonPrimitive?.floatOrNull
    private fun JsonObject.bool(key: String): Boolean? = this[key]?.jsonPrimitive?.booleanOrNull
}
