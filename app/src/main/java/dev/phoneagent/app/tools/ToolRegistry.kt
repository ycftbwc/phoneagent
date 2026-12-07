package dev.phoneagent.app.tools

import android.app.KeyguardManager
import android.content.Context
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.AssistantMemoryStore
import dev.phoneagent.app.data.AuditEntry
import dev.phoneagent.app.data.AuditLogStore
import dev.phoneagent.app.data.AuditOutcome
import dev.phoneagent.app.data.ChatHistoryStore
import dev.phoneagent.app.data.SettingsRepository
import dev.phoneagent.app.privilege.CommandExecutor
import dev.phoneagent.app.security.CommandRiskClassifier
import dev.phoneagent.app.security.ConfirmationDecision
import dev.phoneagent.app.security.ConfirmationGate
import dev.phoneagent.app.security.RiskLevel
import dev.phoneagent.app.security.SecretRedactor
import dev.phoneagent.app.voice.SpeechReadAloudManager
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

class ToolRegistry(
    private val appContext: Context,
    private val commandExecutor: CommandExecutor,
    private val confirmationGate: ConfirmationGate,
    permissionBroker: PermissionBroker,
    contextCollector: DeviceContextCollector,
    private val auditLogStore: AuditLogStore,
    private val settingsProvider: () -> AgentSettings,
    screenCaptureManager: ScreenCaptureManager? = null,
    memoryStore: AssistantMemoryStore = AssistantMemoryStore(appContext.applicationContext),
    chatHistoryStore: ChatHistoryStore? = null,
    httpClient: okhttp3.OkHttpClient = okhttp3.OkHttpClient(),
    settingsRepository: SettingsRepository = SettingsRepository(appContext.applicationContext),
    readAloudManager: SpeechReadAloudManager = SpeechReadAloudManager(appContext.applicationContext),
    webToolsHelper: WebToolsHelper = WebToolsHelper(client = httpClient),
    liveScreenFrameSink: ((ByteArray) -> Boolean)? = null,
    visionScreenAnalyzer: (suspend (ByteArray, String) -> String?)? = null,
    var onCloseAssistant: ((String) -> Unit)? = null,
    private val textGenerator: (suspend (String) -> String?)? = null,
    private val onUpdateExcludedApps: (suspend (Set<String>) -> Unit)? = null,
    private val onToggleReduceInterruptions: (suspend (Boolean) -> Unit)? = null,
) : AgentToolDispatcher {

    private val tools = AssistantTools(
        context = appContext.applicationContext,
        commandExecutor = commandExecutor,
        permissionBroker = permissionBroker,
        contextCollector = contextCollector,
        settingsProvider = settingsProvider,
        screenCaptureManager = screenCaptureManager,
        liveScreenFrameSink = liveScreenFrameSink,
        visionScreenAnalyzer = visionScreenAnalyzer,
        relationshipResolver = { alias -> memoryStore.resolveRelationship(alias) },
    )

    private val extendedTools = AssistantExtendedTools(
        context = appContext.applicationContext,
        baseTools = tools,
        commandExecutor = commandExecutor,
        permissionBroker = permissionBroker,
        memoryStore = memoryStore,
        webToolsHelper = webToolsHelper,
        screenCaptureManager = screenCaptureManager,
        settingsProvider = settingsProvider,
        chatHistoryStore = chatHistoryStore,
    )

    private val systemExtraTools = AndroidSystemExtraTools(
        context = appContext.applicationContext,
        baseTools = tools,
        commandExecutor = commandExecutor,
        permissionBroker = permissionBroker,
        httpClient = httpClient,
        settingsRepository = settingsRepository,
        readAloudManager = readAloudManager,
        settingsProvider = settingsProvider,
    )

    private val siriParityTools = SiriParityTools(
        context = appContext.applicationContext,
        baseTools = tools,
        commandExecutor = commandExecutor,
        permissionBroker = permissionBroker,
        settingsProvider = settingsProvider,
    )

    private val writingAndSafariAiTools = WritingAndSafariAiTools(
        baseTools = tools,
        memoryStore = memoryStore,
        webToolsHelper = webToolsHelper,
        textGenerator = textGenerator,
    )

    private val personalContextTools = PersonalContextAndOrganizerTools(
        context = appContext.applicationContext,
        baseTools = tools,
        memoryStore = memoryStore,
        chatHistoryStore = chatHistoryStore,
        permissionBroker = permissionBroker,
        settingsProvider = settingsProvider,
        onUpdateExcludedApps = onUpdateExcludedApps,
    )

    private val notificationIntelTools = NotificationIntelAndProactiveTools(
        context = appContext.applicationContext,
        baseTools = tools,
        memoryStore = memoryStore,
        webToolsHelper = webToolsHelper,
        readAloudManager = readAloudManager,
        settingsProvider = settingsProvider,
        onToggleReduceInterruptions = onToggleReduceInterruptions,
    )

    private val siriAccessibilityAndTimersTools = SiriAccessibilityAndTimersTools(
        context = appContext.applicationContext,
        baseTools = tools,
        commandExecutor = commandExecutor,
        permissionBroker = permissionBroker,
        memoryStore = memoryStore,
        settingsProvider = settingsProvider,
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
            description = "Capture a fresh screenshot of the user's screen and send it visually to Gemini Live (or analyze it visually in chat), along with compact multi-window clickable UI nodes and displayWidthPx/displayHeightPx pixel dimensions. Falls back to UI hierarchy if capture is unavailable.",
            parametersSchema = schema(
                properties = mapOf(
                    "question" to prop("string", "Optional specific question about what is on the screen"),
                ),
            ),
        ),
        ToolDeclarationSpec(
            name = "get_screen_ui",
            description = "Inspect the current multi-window screen UI hierarchy (including dialogs, popups, and keyboards) via Accessibility or uiautomator, returning exact centerX/centerY pixel coordinates, bounds, viewId, text, contentDescription, and displayWidthPx/displayHeightPx.",
            parametersSchema = schema(),
        ),
        ToolDeclarationSpec(
            name = "ui_interact",
            description = "Interact with the screen UI using semantic selectors (click_text, click_id, input_text with target_hint) or exact coordinates, plus gestures and system navigation. Mutating actions return postActionUiNodes for immediate post-action verification. Prefer click_text/click_id or exact centerX/centerY from get_screen_ui/see_screen; only use visual estimates when normalized=true (0..1000 grid).",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "Action: click_text, click_id, tap, long_click, swipe, scroll_down, scroll_up, input_text, keyevent, back, home, recents, notifications"),
                    "x" to prop("number", "X coordinate for tap, long_click, or swipe start (pixels, or 0..1000 if normalized=true)"),
                    "y" to prop("number", "Y coordinate for tap, long_click, or swipe start (pixels, or 0..1000 if normalized=true)"),
                    "x2" to prop("number", "End X coordinate for swipe"),
                    "y2" to prop("number", "End Y coordinate for swipe"),
                    "text" to prop("string", "Target text/contentDescription for click_text/long_click, or text to type for input_text"),
                    "view_id" to prop("string", "Android resource viewId (e.g. 'com.app:id/btn' or 'btn') for click_id/click_text/tap"),
                    "target_hint" to prop("string", "Optional hint (label, placeholder, or viewId) to focus the target field before input_text"),
                    "match_index" to prop("integer", "Zero-based index when multiple UI nodes match text/view_id (default 0)"),
                    "normalized" to prop("boolean", "Set true if x/y/x2/y2 are on a 0..1000 normalized grid instead of raw screen pixels (default false)"),
                    "key_code" to prop("integer", "Android KeyEvent keyCode when action is keyevent (e.g. 66 for ENTER, 4 for BACK)"),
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
            name = "web_search",
            description = "Search the live web (free open web search, DuckDuckGo + Wikipedia) for current facts, articles, and general answers.",
            parametersSchema = schema(
                properties = mapOf("query" to prop("string", "Search query")),
                required = listOf("query"),
            ),
        ),
        ToolDeclarationSpec(
            name = "deep_research",
            description = "Run multi-angle web research on a complex topic, reading multiple public sources in parallel and returning cited excerpts.",
            parametersSchema = schema(
                properties = mapOf(
                    "topic" to prop("string", "Research topic"),
                    "focus_angles" to prop("string", "Optional comma-separated subtopics"),
                ),
                required = listOf("topic"),
            ),
        ),
        ToolDeclarationSpec(
            name = "read_webpage",
            description = "Fetch and read text from a public HTTP/HTTPS webpage URL.",
            parametersSchema = schema(
                properties = mapOf("url" to prop("string", "Public https:// or http:// URL")),
                required = listOf("url"),
            ),
        ),
        ToolDeclarationSpec(
            name = "get_weather",
            description = "Get live weather and 3-day forecast for a city or current device location.",
            parametersSchema = schema(
                properties = mapOf("location" to prop("string", "City or place name (omit for current location)")),
            ),
        ),
        ToolDeclarationSpec(
            name = "get_location",
            description = "Get the phone's current latitude and longitude coordinates.",
            parametersSchema = schema(emptyMap()),
        ),
        ToolDeclarationSpec(
            name = "manage_notes",
            description = "Create, list, search, or delete notes and shopping/to-do lists.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "Action: add, list, search, delete"),
                    "title" to prop("string", "Note title"),
                    "content" to prop("string", "Note body or search query"),
                    "list_name" to prop("string", "List name such as shopping, todo, general"),
                    "id_or_title" to prop("string", "ID or title when deleting"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "manage_reminders",
            description = "Create, list, complete, or delete timed reminders that fire real Android notifications.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "Action: add, list, complete, delete"),
                    "title" to prop("string", "Reminder text"),
                    "minutes_from_now" to prop("integer", "Minutes from now to trigger"),
                    "trigger_epoch_ms" to prop("integer", "Exact epoch ms to trigger"),
                    "id_or_title" to prop("string", "ID or title for complete/delete"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "manage_routines",
            description = "List, load/run, save, or delete multi-step assistant routines (e.g. Commute Mode, Morning Briefing, Quiet Transit).",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "Action: list, run, save, delete"),
                    "name" to prop("string", "Routine name"),
                    "instructions" to prop("string", "Instructions for saving a routine"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "navigate_to",
            description = "Launch Maps directions to a destination by transit, walking, driving, or cycling.",
            parametersSchema = schema(
                properties = mapOf(
                    "destination" to prop("string", "Address or place name"),
                    "mode" to prop("string", "Travel mode: transit, walking, driving, bicycling"),
                ),
                required = listOf("destination"),
            ),
        ),
        ToolDeclarationSpec(
            name = "play_media",
            description = "Play a specific song, artist, playlist, podcast, or video via Spotify, YouTube Music, or YouTube.",
            parametersSchema = schema(
                properties = mapOf(
                    "query" to prop("string", "Song, artist, album, or video query"),
                    "app" to prop("string", "Optional app: any, spotify, youtube_music, youtube"),
                ),
                required = listOf("query"),
            ),
        ),
        ToolDeclarationSpec(
            name = "send_app_message",
            description = "Open a prefilled message draft in WhatsApp, Telegram, or Email.",
            parametersSchema = schema(
                properties = mapOf(
                    "app" to prop("string", "App: whatsapp, telegram, or email"),
                    "recipient" to prop("string", "Phone, @username, or email address"),
                    "message" to prop("string", "Message body"),
                    "subject" to prop("string", "Optional email subject"),
                ),
                required = listOf("app", "recipient", "message"),
            ),
        ),
        ToolDeclarationSpec(
            name = "open_camera",
            description = "Open the phone camera for photo, selfie, or video.",
            parametersSchema = schema(
                properties = mapOf("mode" to prop("string", "Camera mode: photo, selfie, or video")),
            ),
        ),
        ToolDeclarationSpec(
            name = "manage_clock",
            description = "Show or dismiss active alarms and timers in the Clock app.",
            parametersSchema = schema(
                properties = mapOf("action" to prop("string", "Action: show_alarms, show_timers, dismiss_alarm, dismiss_timer")),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "set_ringer_mode",
            description = "Switch phone ringer between normal, vibrate, or silent.",
            parametersSchema = schema(
                properties = mapOf("mode" to prop("string", "Mode: normal, vibrate, or silent")),
                required = listOf("mode"),
            ),
        ),
        ToolDeclarationSpec(
            name = "set_battery_saver",
            description = "Enable/disable Battery Saver via Shizuku/Root or open Battery Saver settings.",
            parametersSchema = schema(
                properties = mapOf("enabled" to prop("boolean", "True to enable, false to disable")),
                required = listOf("enabled"),
            ),
        ),
        ToolDeclarationSpec(
            name = "clipboard_control",
            description = "Read or write the Android clipboard.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "Action: get or set"),
                    "text" to prop("string", "Text to copy when action is set"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "take_screenshot",
            description = "Capture a screenshot of the current screen and save it to Pictures/PhoneAgent.",
            parametersSchema = schema(
                properties = mapOf("save_to_gallery" to prop("boolean", "Whether to save to Pictures/PhoneAgent (default true)")),
            ),
        ),
        ToolDeclarationSpec(
            name = "device_power",
            description = "Lock the screen, reboot, or shut down the device via Shizuku/Root.",
            parametersSchema = schema(
                properties = mapOf("action" to prop("string", "Action: lock_screen, reboot, or shutdown")),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "search_places",
            description = "Find nearby places, businesses, addresses, coordinates, hours, and restaurants via free OpenStreetMap lookup.",
            parametersSchema = schema(
                properties = mapOf("query" to prop("string", "Place name or category (e.g. 'pharmacy near Kadikoy' or 'coffee')")),
                required = listOf("query"),
            ),
        ),
        ToolDeclarationSpec(
            name = "youtube_info",
            description = "Look up YouTube videos or extract title, channel, description, and public captions/transcript for a YouTube URL.",
            parametersSchema = schema(
                properties = mapOf("url_or_query" to prop("string", "YouTube video URL or video search query")),
                required = listOf("url_or_query"),
            ),
        ),
        ToolDeclarationSpec(
            name = "news_briefing",
            description = "Get latest news headlines by topic/query plus optional live crypto & stock price quotes.",
            parametersSchema = schema(
                properties = mapOf(
                    "topic_or_query" to prop("string", "News section (world, business, tech, science, sports, health) or search query"),
                    "crypto_ids" to prop("string", "Optional CoinGecko IDs comma-separated (e.g. 'bitcoin,ethereum')"),
                    "stock_symbol" to prop("string", "Optional ticker symbol (e.g. 'GOOGL', 'AAPL')"),
                ),
            ),
        ),
        ToolDeclarationSpec(
            name = "dictionary_lookup",
            description = "Look up English definitions, phonetics, and usage examples for a word.",
            parametersSchema = schema(
                properties = mapOf("word" to prop("string", "English word to define")),
                required = listOf("word"),
            ),
        ),
        ToolDeclarationSpec(
            name = "calculate_and_convert",
            description = "Evaluate math expressions accurately, convert physical units (length/mass/temp/volume/speed/data/time/area/energy/pressure/angle), or convert 160+ live currencies.",
            parametersSchema = schema(
                properties = mapOf(
                    "expression" to prop("string", "Optional math expression, e.g. '(1250 * 1.18) / sqrt(16)'"),
                    "value" to prop("number", "Numeric value to convert"),
                    "from_unit" to prop("string", "Source unit (e.g. km, miles, C, kg, mb, usd)"),
                    "to_unit" to prop("string", "Target unit"),
                    "from_currency" to prop("string", "3-letter source ISO currency code (e.g. USD)"),
                    "to_currency" to prop("string", "3-letter target ISO currency code (e.g. TRY, EUR)"),
                ),
            ),
        ),
        ToolDeclarationSpec(
            name = "random_utility",
            description = "Flip a coin, roll NdM dice, pick a random number, choose from options, or shuffle a list.",
            parametersSchema = schema(
                properties = mapOf(
                    "mode" to prop("string", "Mode: coin, dice, number, pick, shuffle"),
                    "count" to prop("integer", "Number of coins/dice (default 1)"),
                    "sides" to prop("integer", "Dice sides (default 6)"),
                    "min" to prop("integer", "Range min (default 1)"),
                    "max" to prop("integer", "Range max (default 100)"),
                    "choices" to prop("string", "Comma-separated options for pick/shuffle"),
                ),
                required = listOf("mode"),
            ),
        ),
        ToolDeclarationSpec(
            name = "reply_to_notification",
            description = "Send an inline reply directly to an incoming chat notification (WhatsApp, Messages, Telegram, Slack, etc.) without opening the app.",
            parametersSchema = schema(
                properties = mapOf(
                    "target" to prop("string", "Sender name, title, app name, or notification key"),
                    "message" to prop("string", "Reply text to send"),
                ),
                required = listOf("target", "message"),
            ),
        ),
        ToolDeclarationSpec(
            name = "dismiss_notification",
            description = "Dismiss a matching notification or clear all notifications ('all').",
            parametersSchema = schema(
                properties = mapOf("target" to prop("string", "App/sender name, notification key, or 'all'")),
                required = listOf("target"),
            ),
        ),
        ToolDeclarationSpec(
            name = "get_now_playing",
            description = "Inspect currently playing track/artist/album and playback state via Android MediaSession.",
            parametersSchema = schema(emptyMap()),
        ),
        ToolDeclarationSpec(
            name = "search_device_photos",
            description = "Search local photos and screenshots on the phone by filename, album, or date.",
            parametersSchema = schema(
                properties = mapOf(
                    "query" to prop("string", "Optional keyword or YYYY-MM date filter"),
                    "album" to prop("string", "Optional album name filter (e.g. Screenshots, Camera)"),
                    "limit" to prop("integer", "Max results (default 15)"),
                ),
            ),
        ),
        ToolDeclarationSpec(
            name = "manage_calendar",
            description = "Update or delete/cancel an existing calendar event by ID or title.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "Action: update or delete"),
                    "event_id" to prop("integer", "Calendar event ID if known"),
                    "title" to prop("string", "Existing event title substring to match"),
                    "new_title" to prop("string", "Updated title"),
                    "new_location" to prop("string", "Updated location"),
                    "start_epoch_ms" to prop("integer", "Updated start epoch ms"),
                    "end_epoch_ms" to prop("integer", "Updated end epoch ms"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "phone_call_action",
            description = "Answer an incoming ringing call, end the active call, or silence the ringer.",
            parametersSchema = schema(
                properties = mapOf("action" to prop("string", "Action: answer, end, or silence")),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "toggle_system_setting",
            description = "Toggle system settings such as nfc, auto_rotate, dark_mode, location, or open hotspot settings.",
            parametersSchema = schema(
                properties = mapOf(
                    "setting" to prop("string", "Setting: nfc, auto_rotate, dark_mode, location, hotspot"),
                    "enabled" to prop("boolean", "True to turn on, false to turn off"),
                ),
                required = listOf("setting", "enabled"),
            ),
        ),
        ToolDeclarationSpec(
            name = "open_settings",
            description = "Open a specific Android Settings page (wifi, bluetooth, display, sound, battery, storage, apps, notifications, accessibility, security, privacy, language, location, nfc, default_assistant, about).",
            parametersSchema = schema(
                properties = mapOf("section" to prop("string", "Settings section name")),
                required = listOf("section"),
            ),
        ),
        ToolDeclarationSpec(
            name = "find_my_phone",
            description = "Ring the phone at alarm volume and blink the flashlight to help locate the device.",
            parametersSchema = schema(
                properties = mapOf("seconds" to prop("integer", "Ring duration in seconds (2-12, default 5)")),
            ),
        ),
        ToolDeclarationSpec(
            name = "launch_song_search",
            description = "Launch Sound/Song recognition to identify music playing nearby.",
            parametersSchema = schema(emptyMap()),
        ),
        ToolDeclarationSpec(
            name = "get_device_diagnostics",
            description = "Inspect RAM, internal storage, step counter (if permitted), and specific app version/permissions.",
            parametersSchema = schema(
                properties = mapOf("package_name" to prop("string", "Optional package ID to inspect")),
            ),
        ),
        ToolDeclarationSpec(
            name = "smart_home_control",
            description = "Control smart home devices via configured Home Assistant REST API or open Google Home.",
            parametersSchema = schema(
                properties = mapOf(
                    "domain" to prop("string", "Home Assistant domain (e.g. light, switch, climate, scene, lock)"),
                    "service" to prop("string", "Service name (e.g. turn_on, turn_off, toggle, set_temperature)"),
                    "entity_id" to prop("string", "Optional entity ID (e.g. light.living_room)"),
                ),
                required = listOf("domain", "service"),
            ),
        ),
        ToolDeclarationSpec(
            name = "custom_mcp_call",
            description = "Invoke the user's configured custom MCP / Webhook integration URL.",
            parametersSchema = schema(
                properties = mapOf(
                    "method" to prop("string", "Method/action name"),
                    "arguments_json" to prop("string", "JSON arguments string"),
                ),
                required = listOf("method"),
            ),
        ),
        ToolDeclarationSpec(
            name = "manage_saved_info",
            description = "Save, list, or delete long-term personal facts/preferences ('Saved Info' memory) that persist across all chats.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "Action: add, list, delete"),
                    "fact" to prop("string", "Preference or personal fact to remember"),
                    "category" to prop("string", "Optional category (preference, bio, work, transit)"),
                    "id_or_keyword" to prop("string", "ID or keyword to forget"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "manage_gems",
            description = "List, select/switch, create, or delete AI Personas ('Gems') such as Coding Partner, Study Coach, or Travel Planner.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "Action: list, select, create, delete"),
                    "name" to prop("string", "Gem name or ID"),
                    "description" to prop("string", "Short description when creating"),
                    "instructions" to prop("string", "Persona system instructions when creating"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "manage_scheduled_actions",
            description = "Schedule recurring or one-shot automated AI prompts (once, hourly, daily, weekly) that run in background and notify the user.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "Action: add, list, pause, resume, delete"),
                    "title" to prop("string", "Short title for the scheduled task"),
                    "prompt" to prop("string", "The prompt to execute on schedule"),
                    "cadence" to prop("string", "Frequency: once, hourly, daily, weekly"),
                    "id_or_title" to prop("string", "Target ID or title"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "create_canvas",
            description = "Create or save a structured Markdown document, code file, or HTML mini-app into the user's editable Canvas workspace.",
            parametersSchema = schema(
                properties = mapOf(
                    "title" to prop("string", "Document/Artifact title"),
                    "format" to prop("string", "Format: markdown, html, code, or text"),
                    "content" to prop("string", "Full document/code/HTML contents"),
                ),
                required = listOf("title", "content"),
            ),
        ),
        ToolDeclarationSpec(
            name = "search_past_chats",
            description = "Search previous text and Live voice chat transcripts for past answers or topics.",
            parametersSchema = schema(
                properties = mapOf("query" to prop("string", "Keyword or topic to recall")),
                required = listOf("query"),
            ),
        ),
        ToolDeclarationSpec(
            name = "speak_aloud",
            description = "Read text aloud immediately using Android Text-to-Speech.",
            parametersSchema = schema(
                properties = mapOf(
                    "text" to prop("string", "Text to speak aloud"),
                    "rate" to prop("number", "Optional speech rate (0.6-2.0, default 1.0)"),
                ),
                required = listOf("text"),
            ),
        ),
        ToolDeclarationSpec(
            name = "list_app_activities",
            description = "Inspect all activities (both exported and hidden internal activities) inside any installed Android app or system package, like Activity Launcher.",
            parametersSchema = schema(
                properties = mapOf(
                    "package_or_app" to prop("string", "Package name (e.g. com.android.settings) or app name"),
                    "filter" to prop("string", "Optional keyword filter on activity class name or label"),
                    "include_unexported" to prop("boolean", "Include hidden/unexported activities (default true)"),
                ),
                required = listOf("package_or_app"),
            ),
        ),
        ToolDeclarationSpec(
            name = "launch_app_activity",
            description = "Launch a specific Android Activity screen directly (exported natively, or hidden/unexported system screens via Shizuku/Root), with optional extras and URI.",
            parametersSchema = schema(
                properties = mapOf(
                    "package_or_app" to prop("string", "Target package name or app name"),
                    "activity_name" to prop("string", "Full or .short activity class name"),
                    "extras_json" to prop("string", "Optional JSON object of extras (e.g. {\"key\":\"value\"})"),
                    "data_uri" to prop("string", "Optional Intent data URI"),
                    "action" to prop("string", "Optional Intent action"),
                ),
                required = listOf("package_or_app", "activity_name"),
            ),
        ),
        ToolDeclarationSpec(
            name = "close_assistant",
            description = "Stop listening, close the voice assistant session, and/or dismiss the assistant overlay when the user asks to stop, close, or says goodbye.",
            parametersSchema = schema(
                properties = mapOf(
                    "mode" to prop("string", "Shutdown scope: voice, overlay, or all (default all)"),
                ),
            ),
        ),
        ToolDeclarationSpec(
            name = "world_clock",
            description = "Get the current local time in any city or IANA time zone, optionally comparing the hour difference with another zone.",
            parametersSchema = schema(
                properties = mapOf(
                    "city_or_zone" to prop("string", "City name or IANA zone ID (e.g. 'Tokyo', 'London', 'America/New_York')"),
                    "compare_with_zone" to prop("string", "Optional second city or zone ID to compare time difference"),
                ),
                required = listOf("city_or_zone"),
            ),
        ),
        ToolDeclarationSpec(
            name = "stopwatch",
            description = "Control the built-in stopwatch (start, lap, stop, reset, or check status).",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "Stopwatch action: start, lap, stop, reset, or status"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "sleep_timer",
            description = "Set, cancel, or check a sleep timer that pauses media playback and dims screen brightness when it expires.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "Sleep timer action: start, cancel, or status"),
                    "minutes" to prop("integer", "Duration in minutes (1-720, default 30) when action is start"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "flashlight_brightness",
            description = "Set flashlight/torch brightness level from 0% (off) to 100% (max), using variable torch strength on supported devices.",
            parametersSchema = schema(
                properties = mapOf(
                    "level_percent" to prop("integer", "Flashlight brightness percentage (0-100)"),
                ),
                required = listOf("level_percent"),
            ),
        ),
        ToolDeclarationSpec(
            name = "focus_profile",
            description = "Apply a device Focus profile (work, sleep, driving, gaming, or normal) adjusting DND, ringer, and brightness.",
            parametersSchema = schema(
                properties = mapOf(
                    "profile" to prop("string", "Focus profile: work, sleep, driving, gaming, or normal"),
                ),
                required = listOf("profile"),
            ),
        ),
        ToolDeclarationSpec(
            name = "call_audio_route",
            description = "Route active call audio to speakerphone, Bluetooth headset, or phone earpiece.",
            parametersSchema = schema(
                properties = mapOf(
                    "route" to prop("string", "Audio route: speaker, bluetooth, or earpiece"),
                ),
                required = listOf("route"),
            ),
        ),
        ToolDeclarationSpec(
            name = "screen_record",
            description = "Start or stop screen recording (via Shizuku/Root screenrecord).",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "Action: start or stop"),
                    "duration_sec" to prop("integer", "Optional recording duration in seconds (default 30)"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "spell_nato",
            description = "Spell out text, codes, or confirmation IDs in NATO phonetic alphabet (Alpha, Bravo, Charlie...).",
            parametersSchema = schema(
                properties = mapOf(
                    "text" to prop("string", "Text or code to spell in NATO phonetic alphabet"),
                ),
                required = listOf("text"),
            ),
        ),
        ToolDeclarationSpec(
            name = "emergency_check_in",
            description = "Prepare an emergency check-in message for a contact with optional GPS coordinates and Google Maps link (never auto-sends without confirmation).",
            parametersSchema = schema(
                properties = mapOf(
                    "contact" to prop("string", "Recipient contact name or phone number"),
                    "message" to prop("string", "Optional custom check-in message"),
                    "include_gps" to prop("boolean", "Include last known GPS location link (default true)"),
                ),
                required = listOf("contact"),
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
        ToolDeclarationSpec(
            name = "writing_tools",
            description = "Apple Intelligence Writing Tools: proofread grammar/typos, rewrite in a tone (friendly/professional/concise) or custom prompt, summarize/key points/table/list, compose text, smart reply options, rubric feedback, or journal reflection prompts.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "proofread, rewrite, summarize, compose, smart_reply, feedback, or journal_prompt"),
                    "text" to prop("string", "Input text, draft, prompt, or message to process"),
                    "tone" to prop("string", "Optional tone: friendly, professional, concise, empathetic, formal"),
                    "custom_prompt" to prop("string", "Optional custom transformation instruction (Describe Your Change)"),
                    "format" to prop("string", "Optional summarize format: summary, key_points, list, table"),
                    "recipient" to prop("string", "Optional recipient name/relationship for compose or smart_reply"),
                ),
                required = listOf("action", "text"),
            ),
        ),
        ToolDeclarationSpec(
            name = "safari_ai_tools",
            description = "Browser AI: summarize a webpage URL into Reader Highlights/TOC, group URLs/tabs into categories, manage Notify Me webpage monitors (notify_add, notify_list, notify_check, notify_remove), or draft userscript/automation snippets (describe_userscript).",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "summarize_page, group_links, notify_add, notify_list, notify_check, notify_remove, or describe_userscript"),
                    "url" to prop("string", "Target URL"),
                    "title" to prop("string", "Optional monitor title or page title"),
                    "keyword" to prop("string", "Optional watch keyword or price token for notify_add"),
                    "description" to prop("string", "Optional script goal or monitor ID to remove"),
                    "links_csv" to prop("string", "Comma/newline-separated URLs or labels for group_links"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "manage_my_card",
            description = "Manage the user's personal My Card profile (display name, phonetic pronunciation, home/work/school addresses, emergency contact) and relationship aliases ('mom', 'wife', 'boss', etc.).",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "get, update_profile, set_relationship, remove_relationship, or resolve_relationship"),
                    "display_name" to prop("string", "User's name"),
                    "pronunciation" to prop("string", "Phonetic spelling of user's name"),
                    "home_address" to prop("string", "Home street address"),
                    "work_address" to prop("string", "Work street address"),
                    "school_address" to prop("string", "School address"),
                    "emergency_contact" to prop("string", "Emergency contact name/number"),
                    "relation" to prop("string", "Relationship alias (e.g. mom, partner, doctor)"),
                    "contact_name" to prop("string", "Real contact name or phone number mapped to the relation"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "manage_excluded_apps",
            description = "Per-app Siri privacy exclusion list: hide specific apps from notifications, screen capture, UI dumps, and context learning.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "list, add, or remove"),
                    "app_package_or_name" to prop("string", "Package name or app name to exclude/include"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "search_personal_context",
            description = "On-device Semantic Index search across reminders, notes, saved memory, relationships, notifications, calendar, contacts, SMS, call log, chat history, and media/files.",
            parametersSchema = schema(
                properties = mapOf(
                    "query" to prop("string", "Search query (person, topic, tracking number, date, keyword)"),
                    "limit" to prop("integer", "Max results per category or overall (default 20)"),
                ),
                required = listOf("query"),
            ),
        ),
        ToolDeclarationSpec(
            name = "get_call_context",
            description = "Pre-call / Who is calling dossier: searches call log, contacts, SMS, notifications, and memories for a person or phone number.",
            parametersSchema = schema(
                properties = mapOf(
                    "target" to prop("string", "Contact name, relationship alias, or phone number"),
                ),
                required = listOf("target"),
            ),
        ),
        ToolDeclarationSpec(
            name = "organize_reminders_calendar",
            description = "Smart Reminder & Calendar organizer: auto-categorize grocery/task items into sections, bulk add grocery lists, parse unstructured text into multiple dated events/reminders, or inspect upcoming schedule gaps/load.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "auto_categorize, bulk_add, extract_dates, or schedule_gaps"),
                    "text" to prop("string", "Natural text containing dates/tasks for extract_dates"),
                    "items_csv" to prop("string", "Comma/newline-separated reminder items for auto_categorize or bulk_add"),
                    "list_name" to prop("string", "Target list name (e.g. Groceries)"),
                    "include_all" to prop("boolean", "Include all lists when auto-categorizing"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "notification_intelligence",
            description = "Smart Notification summaries, Priority Notifications breakthrough scoring, Shipment/Order tracking extraction, OTP code finder, Smart Suggestions, and Reduce Interruptions toggle.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "digest, priority, orders, otps, suggestions, or set_reduce_interruptions"),
                    "target" to prop("string", "Optional filter app/sender or 'true'/'false' for set_reduce_interruptions"),
                    "limit" to prop("integer", "Max notifications to inspect (default 50)"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "manage_parked_car",
            description = "Remember, inspect, navigate back to, or clear the user's parked car GPS spot and parking floor/note.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "save, locate, navigate, or clear"),
                    "note" to prop("string", "Optional note (e.g. 'Near elevator B')"),
                    "floor" to prop("string", "Optional garage level/section (e.g. 'P2 Orange')"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "navigate_with_options",
            description = "Start turn-by-turn navigation with travel mode (driving/walking/cycling/transit), avoid options (tolls/highways/ferries), multi-stop waypoints, and optional Share ETA draft.",
            parametersSchema = schema(
                properties = mapOf(
                    "destination" to prop("string", "Destination address, business, or 'home'/'work'"),
                    "mode" to prop("string", "driving, walking, cycling, or transit"),
                    "avoid" to prop("string", "Optional avoid flags: tolls, highways, ferries"),
                    "stops_csv" to prop("string", "Optional comma-separated intermediate stops"),
                    "share_eta_minutes" to prop("integer", "Optional ETA minutes to compose Share ETA message"),
                ),
                required = listOf("destination"),
            ),
        ),
        ToolDeclarationSpec(
            name = "accessibility_reader",
            description = "Listen to Page / Speak Screen: read a webpage URL, provided text, or current screen UI text aloud with adjustable speed or stop playback.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "speak_page, speak_text, speak_screen, or stop"),
                    "text" to prop("string", "Text to speak for speak_text"),
                    "url" to prop("string", "URL to fetch and read for speak_page"),
                    "rate" to prop("number", "Speech rate multiplier 0.6-2.0"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "manage_multi_timers",
            description = "Manage multiple concurrent labeled timers (pasta, laundry, tea, etc.): start, pause, resume, add_time, cancel, delete, status, or list.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "start, pause, resume, add_time, cancel, delete, status, or list"),
                    "label" to prop("string", "Timer label (e.g. 'Pizza', 'Tea')"),
                    "seconds" to prop("integer", "Duration or increment in seconds"),
                    "minutes" to prop("integer", "Duration or increment in minutes"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "set_repeating_alarm",
            description = "Set a recurring/repeating alarm on specific weekdays (e.g. 'Mon,Tue,Wed,Thu,Fri' or 'weekdays' / 'weekends').",
            parametersSchema = schema(
                properties = mapOf(
                    "hour" to prop("integer", "Hour in 24h format (0-23)"),
                    "minute" to prop("integer", "Minute (0-59)"),
                    "label" to prop("string", "Optional alarm label"),
                    "days_csv" to prop("string", "Days: mon,tue,wed,thu,fri,sat,sun or weekdays/weekends/daily"),
                ),
                required = listOf("hour", "minute"),
            ),
        ),
        ToolDeclarationSpec(
            name = "manage_vocal_shortcuts",
            description = "Create, list, delete, or test custom Vocal Shortcuts — user-defined spoken/typed phrases mapped to prompts, apps, or activities.",
            parametersSchema = schema(
                properties = mapOf(
                    "action" to prop("string", "list, add, delete, or match"),
                    "phrase" to prop("string", "Trigger phrase (e.g. 'bedtime check')"),
                    "action_type" to prop("string", "prompt, launch_app, or launch_activity"),
                    "target" to prop("string", "Prompt instruction, package/app name, or pkg/activity target"),
                ),
                required = listOf("action"),
            ),
        ),
        ToolDeclarationSpec(
            name = "device_help",
            description = "Android/PhoneAgent Product Knowledge & How-To assistant for common settings, battery, permissions, Shizuku, hotspots, DND, or Siri-equivalent workflows.",
            parametersSchema = schema(
                properties = mapOf(
                    "query" to prop("string", "User's device or assistant question"),
                ),
                required = listOf("query"),
            ),
        ),
        ToolDeclarationSpec(
            name = "extended_system_control",
            description = "Extended Siri-parity device & accessibility controls: font_scale, dark_mode, auto_rotate, screen_timeout, hotspot, battery_saver, airplane_mode, color_inversion, high_contrast, live_caption, animation_scale, one_handed_mode, data_saver.",
            parametersSchema = schema(
                properties = mapOf(
                    "setting" to prop("string", "Setting key to control"),
                    "value" to prop("string", "Optional value (e.g. '1.3', '120', '0.5')"),
                    "enabled" to prop("boolean", "Optional true/false toggle"),
                ),
                required = listOf("setting"),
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

        val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val isLocked = km?.isKeyguardLocked == true
        if (isLocked && !settings.allowLockScreenSensitive && assessment.level != RiskLevel.SAFE) {
            val lockedMsg = "Device is locked. Unlock phone or enable 'Sensitive actions on lock screen' in Settings."
            auditLogStore.record(
                AuditEntry(
                    actionName = toolName,
                    detail = redactedDetail,
                    backend = "LockScreenGuard",
                    riskLevel = assessment.level.name,
                    outcome = AuditOutcome.DENIED_BY_USER,
                    resultSummary = lockedMsg,
                )
            )
            return ToolExecutionResult(
                ok = false,
                output = buildJsonObject { put("error", lockedMsg); put("requiresUnlock", true) },
                displaySummary = lockedMsg,
                usedBackend = "Policy",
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
                viewId = args.str("view_id"),
                targetHint = args.str("target_hint"),
                matchIndex = args.int("match_index") ?: 0,
                normalized = args.bool("normalized") ?: false,
                keyCode = args.int("key_code"),
            )
            "toggle_connectivity" -> tools.toggleConnectivity(
                target = args.str("target").orEmpty(),
                enabled = args.bool("enabled") ?: true,
            )
            "web_search" -> extendedTools.webSearch(
                query = args.str("query").orEmpty(),
            )
            "deep_research" -> extendedTools.deepResearch(
                topic = args.str("topic").orEmpty(),
                focusAngles = args.str("focus_angles"),
            )
            "read_webpage" -> extendedTools.readWebpage(
                url = args.str("url").orEmpty(),
            )
            "get_weather" -> extendedTools.getWeather(
                location = args.str("location"),
            )
            "get_location" -> extendedTools.getLocation()
            "manage_notes" -> extendedTools.manageNotes(
                action = args.str("action") ?: "list",
                title = args.str("title"),
                content = args.str("content"),
                listName = args.str("list_name"),
                idOrTitle = args.str("id_or_title"),
            )
            "manage_reminders" -> extendedTools.manageReminders(
                action = args.str("action") ?: "list",
                title = args.str("title"),
                minutesFromNow = args.int("minutes_from_now"),
                triggerEpochMs = args.long("trigger_epoch_ms"),
                idOrTitle = args.str("id_or_title"),
            )
            "manage_routines" -> extendedTools.manageRoutines(
                action = args.str("action") ?: "list",
                name = args.str("name"),
                instructions = args.str("instructions"),
            )
            "navigate_to" -> extendedTools.navigateTo(
                destination = args.str("destination").orEmpty(),
                mode = args.str("mode") ?: "transit",
            )
            "play_media" -> extendedTools.playMedia(
                query = args.str("query").orEmpty(),
                app = args.str("app") ?: "any",
            )
            "send_app_message" -> extendedTools.sendAppMessage(
                app = args.str("app").orEmpty(),
                recipient = args.str("recipient").orEmpty(),
                message = args.str("message").orEmpty(),
                subject = args.str("subject"),
            )
            "open_camera" -> extendedTools.openCamera(
                mode = args.str("mode") ?: "photo",
            )
            "manage_clock" -> extendedTools.manageClock(
                action = args.str("action") ?: "show_alarms",
            )
            "set_ringer_mode" -> extendedTools.setRingerMode(
                mode = args.str("mode") ?: "vibrate",
            )
            "set_battery_saver" -> extendedTools.setBatterySaver(
                enabled = args.bool("enabled") ?: true,
            )
            "clipboard_control" -> extendedTools.clipboardControl(
                action = args.str("action") ?: "get",
                text = args.str("text"),
            )
            "take_screenshot" -> extendedTools.takeScreenshot(
                saveToGallery = args.bool("save_to_gallery") ?: true,
            )
            "device_power" -> extendedTools.devicePower(
                action = args.str("action").orEmpty(),
            )
            "search_places" -> extendedTools.searchPlaces(
                query = args.str("query").orEmpty(),
            )
            "youtube_info" -> extendedTools.youtubeInfo(
                urlOrQuery = args.str("url_or_query").orEmpty(),
            )
            "news_briefing" -> extendedTools.newsBriefing(
                topicOrQuery = args.str("topic_or_query"),
                cryptoIds = args.str("crypto_ids"),
                stockSymbol = args.str("stock_symbol"),
            )
            "dictionary_lookup" -> extendedTools.dictionaryLookup(
                word = args.str("word").orEmpty(),
            )
            "calculate_and_convert" -> extendedTools.calculateAndConvert(
                expression = args.str("expression"),
                value = args.double("value"),
                fromUnit = args.str("from_unit"),
                toUnit = args.str("to_unit"),
                fromCurrency = args.str("from_currency"),
                toCurrency = args.str("to_currency"),
            )
            "random_utility" -> extendedTools.randomUtility(
                mode = args.str("mode") ?: "coin",
                count = args.int("count") ?: 1,
                sides = args.int("sides") ?: 6,
                min = args.int("min") ?: 1,
                max = args.int("max") ?: 100,
                choicesCsv = args.str("choices"),
            )
            "reply_to_notification" -> systemExtraTools.replyToNotification(
                target = args.str("target").orEmpty(),
                message = args.str("message").orEmpty(),
            )
            "dismiss_notification" -> systemExtraTools.dismissNotification(
                target = args.str("target").orEmpty(),
            )
            "get_now_playing" -> systemExtraTools.getNowPlaying()
            "search_device_photos" -> systemExtraTools.searchDevicePhotos(
                query = args.str("query"),
                album = args.str("album"),
                limit = args.int("limit") ?: 15,
            )
            "manage_calendar" -> systemExtraTools.manageCalendarEvent(
                action = args.str("action") ?: "update",
                eventId = args.long("event_id"),
                title = args.str("title"),
                newTitle = args.str("new_title"),
                newLocation = args.str("new_location"),
                startEpochMs = args.long("start_epoch_ms"),
                endEpochMs = args.long("end_epoch_ms"),
            )
            "phone_call_action" -> systemExtraTools.phoneCallAction(
                action = args.str("action") ?: "end",
            )
            "toggle_system_setting" -> systemExtraTools.toggleSystemSetting(
                setting = args.str("setting").orEmpty(),
                enabled = args.bool("enabled") ?: true,
            )
            "open_settings" -> systemExtraTools.openSettingsPanel(
                section = args.str("section") ?: "settings",
            )
            "find_my_phone" -> systemExtraTools.findMyPhone(
                ringSeconds = args.int("seconds") ?: 5,
            )
            "launch_song_search" -> systemExtraTools.launchSongSearch()
            "get_device_diagnostics" -> systemExtraTools.getDeviceDiagnostics(
                appPackageOrName = args.str("package_name"),
            )
            "smart_home_control" -> systemExtraTools.smartHomeControl(
                domain = args.str("domain") ?: "homeassistant",
                service = args.str("service") ?: "toggle",
                entityId = args.str("entity_id"),
            )
            "custom_mcp_call" -> systemExtraTools.callCustomWebhook(
                methodName = args.str("method").orEmpty(),
                jsonArgs = args.str("arguments_json") ?: "{}",
            )
            "manage_saved_info" -> extendedTools.manageSavedInfo(
                action = args.str("action") ?: "list",
                fact = args.str("fact"),
                category = args.str("category"),
                idOrKeyword = args.str("id_or_keyword"),
            )
            "manage_gems" -> extendedTools.manageGems(
                action = args.str("action") ?: "list",
                name = args.str("name"),
                description = args.str("description"),
                instructions = args.str("instructions"),
            )
            "manage_scheduled_actions" -> extendedTools.manageScheduledActions(
                action = args.str("action") ?: "list",
                title = args.str("title"),
                prompt = args.str("prompt"),
                cadence = args.str("cadence"),
                idOrTitle = args.str("id_or_title"),
                enabled = args.bool("enabled"),
            )
            "create_canvas" -> extendedTools.createCanvas(
                title = args.str("title") ?: "Canvas Doc",
                format = args.str("format") ?: "markdown",
                content = args.str("content").orEmpty(),
            )
            "search_past_chats" -> extendedTools.searchPastChats(
                query = args.str("query").orEmpty(),
            )
            "speak_aloud" -> systemExtraTools.speakAloud(
                text = args.str("text").orEmpty(),
                rate = args.float("rate") ?: 1.0f,
            )
            "list_app_activities" -> systemExtraTools.listAppActivities(
                packageOrApp = args.str("package_or_app").orEmpty(),
                filter = args.str("filter"),
                includeUnexported = args.bool("include_unexported") ?: true,
            )
            "launch_app_activity" -> systemExtraTools.launchAppActivity(
                packageOrApp = args.str("package_or_app").orEmpty(),
                activityName = args.str("activity_name").orEmpty(),
                extrasJson = args.str("extras_json"),
                dataUri = args.str("data_uri"),
                action = args.str("action"),
            )
            "close_assistant" -> {
                val mode = args.str("mode")?.trim()?.lowercase()?.ifBlank { "all" } ?: "all"
                onCloseAssistant?.invoke(mode)
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("mode", mode)
                        put("closing", true)
                    },
                    displaySummary = "Closing assistant ($mode)...",
                    usedBackend = "Native",
                )
            }
            "world_clock" -> SiriParityTools.worldClock(
                cityOrZone = args.str("city_or_zone").orEmpty(),
                compareWithZone = args.str("compare_with_zone"),
            )
            "stopwatch" -> SiriParityTools.stopwatch(
                action = args.str("action") ?: "status",
            )
            "sleep_timer" -> siriParityTools.sleepTimer(
                action = args.str("action") ?: "status",
                minutes = args.int("minutes"),
            )
            "flashlight_brightness" -> siriParityTools.setFlashlightBrightness(
                levelPercent = args.int("level_percent") ?: 100,
            )
            "focus_profile" -> siriParityTools.applyFocusProfile(
                profile = args.str("profile") ?: "normal",
            )
            "call_audio_route" -> siriParityTools.setCallAudioRoute(
                route = args.str("route") ?: "speaker",
            )
            "screen_record" -> siriParityTools.screenRecord(
                action = args.str("action") ?: "start",
                durationSec = args.int("duration_sec") ?: 30,
            )
            "spell_nato" -> siriParityTools.spellAndPronounce(
                text = args.str("text").orEmpty(),
            )
            "emergency_check_in" -> siriParityTools.emergencyCheckIn(
                contact = args.str("contact").orEmpty(),
                message = args.str("message"),
                includeGps = args.bool("include_gps") ?: true,
            )
            "run_shell" -> tools.runShell(
                command = args.str("command").orEmpty(),
                timeoutMs = args.long("timeout_ms") ?: 15_000L,
            )
            "writing_tools" -> writingAndSafariAiTools.writingTools(
                action = args.str("action").orEmpty(),
                text = args.str("text").orEmpty(),
                tone = args.str("tone"),
                customPrompt = args.str("custom_prompt"),
                format = args.str("format"),
                recipient = args.str("recipient"),
            )
            "safari_ai_tools" -> writingAndSafariAiTools.safariAiTools(
                action = args.str("action").orEmpty(),
                url = args.str("url"),
                title = args.str("title"),
                keyword = args.str("keyword"),
                description = args.str("description"),
                linksCsv = args.str("links_csv"),
            )
            "manage_my_card" -> personalContextTools.manageMyCard(
                action = args.str("action").orEmpty(),
                displayName = args.str("display_name"),
                pronunciation = args.str("pronunciation"),
                homeAddress = args.str("home_address"),
                workAddress = args.str("work_address"),
                schoolAddress = args.str("school_address"),
                emergencyContact = args.str("emergency_contact"),
                relation = args.str("relation"),
                contactName = args.str("contact_name"),
            )
            "manage_excluded_apps" -> personalContextTools.manageExcludedApps(
                action = args.str("action").orEmpty(),
                appPackageOrName = args.str("app_package_or_name"),
            )
            "search_personal_context" -> personalContextTools.searchPersonalContext(
                query = args.str("query").orEmpty(),
                limit = args.int("limit") ?: 20,
            )
            "get_call_context" -> personalContextTools.getCallContext(
                target = args.str("target").orEmpty(),
            )
            "organize_reminders_calendar" -> personalContextTools.organizeRemindersAndCalendar(
                action = args.str("action").orEmpty(),
                text = args.str("text"),
                itemsCsv = args.str("items_csv"),
                listName = args.str("list_name"),
                includeAll = args.bool("include_all") ?: true,
            )
            "notification_intelligence" -> notificationIntelTools.notificationIntelligence(
                action = args.str("action").orEmpty(),
                target = args.str("target"),
                limit = args.int("limit") ?: 50,
            )
            "manage_parked_car" -> notificationIntelTools.manageParkedCar(
                action = args.str("action").orEmpty(),
                note = args.str("note"),
                floor = args.str("floor"),
            )
            "navigate_with_options" -> notificationIntelTools.navigateWithOptions(
                destination = args.str("destination").orEmpty(),
                mode = args.str("mode") ?: "driving",
                avoid = args.str("avoid"),
                stopsCsv = args.str("stops_csv"),
                shareEtaMinutes = args.int("share_eta_minutes"),
            )
            "accessibility_reader" -> notificationIntelTools.accessibilityReader(
                action = args.str("action").orEmpty(),
                text = args.str("text"),
                url = args.str("url"),
                rate = args.float("rate"),
            )
            "manage_multi_timers" -> siriAccessibilityAndTimersTools.manageMultiTimers(
                action = args.str("action").orEmpty(),
                label = args.str("label"),
                seconds = args.int("seconds"),
                minutes = args.int("minutes"),
            )
            "set_repeating_alarm" -> siriAccessibilityAndTimersTools.setRepeatingAlarm(
                hour = args.int("hour") ?: 7,
                minute = args.int("minute") ?: 0,
                label = args.str("label"),
                daysCsv = args.str("days_csv"),
            )
            "manage_vocal_shortcuts" -> siriAccessibilityAndTimersTools.manageVocalShortcuts(
                action = args.str("action").orEmpty(),
                phrase = args.str("phrase"),
                actionType = args.str("action_type"),
                target = args.str("target"),
            )
            "device_help" -> siriAccessibilityAndTimersTools.deviceHelp(
                query = args.str("query").orEmpty(),
            )
            "extended_system_control" -> siriAccessibilityAndTimersTools.extendedSystemControl(
                setting = args.str("setting").orEmpty(),
                value = args.str("value"),
                enabled = args.bool("enabled"),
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
    private fun JsonObject.double(key: String): Double? = this[key]?.jsonPrimitive?.doubleOrNull
    private fun JsonObject.bool(key: String): Boolean? = this[key]?.jsonPrimitive?.booleanOrNull

    fun listInstalledPackages(query: String? = null, includeSystem: Boolean = true): List<AppPackageSummary> =
        systemExtraTools.queryInstalledPackages(query, includeSystem)

    fun listActivitiesForPackage(packageOrApp: String, filter: String? = null): Pair<String?, List<AppActivityEntry>> =
        systemExtraTools.queryPackageActivities(packageOrApp, filter, includeUnexported = true)

    fun pinActivityShortcut(entry: AppActivityEntry): Boolean =
        systemExtraTools.pinActivityShortcut(entry)
}
