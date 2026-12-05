package dev.phoneagent.app.tools

import android.Manifest
import android.annotation.SuppressLint
import android.app.SearchManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.AssistantMemoryStore
import dev.phoneagent.app.data.ChatHistoryStore
import dev.phoneagent.app.privilege.CommandExecutor
import dev.phoneagent.app.privilege.PrivilegeBackend
import dev.phoneagent.app.security.SecretRedactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AssistantExtendedTools(
    private val context: Context,
    private val baseTools: AssistantTools,
    private val commandExecutor: CommandExecutor,
    private val permissionBroker: PermissionBroker,
    private val memoryStore: AssistantMemoryStore,
    private val webToolsHelper: WebToolsHelper,
    private val screenCaptureManager: ScreenCaptureManager?,
    private val settingsProvider: () -> AgentSettings,
    private val chatHistoryStore: ChatHistoryStore? = null,
) {
    suspend fun webSearch(query: String): ToolExecutionResult = webToolsHelper.webSearch(query)

    suspend fun deepResearch(topic: String, focusAngles: String? = null): ToolExecutionResult {
        val angles = focusAngles?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        return webToolsHelper.deepResearch(topic, angles)
    }

    suspend fun readWebpage(url: String): ToolExecutionResult = webToolsHelper.readWebpage(url)

    suspend fun searchPlaces(query: String): ToolExecutionResult {
        val coords = resolveLastLocation()
        return webToolsHelper.searchPlaces(query, lat = coords?.first, lon = coords?.second)
    }

    suspend fun youtubeInfo(urlOrQuery: String): ToolExecutionResult = webToolsHelper.youtubeInfo(urlOrQuery)

    suspend fun newsBriefing(
        topicOrQuery: String? = null,
        cryptoIds: String? = null,
        stockSymbol: String? = null,
    ): ToolExecutionResult = webToolsHelper.newsBriefing(topicOrQuery, cryptoIds, stockSymbol)

    suspend fun dictionaryLookup(word: String): ToolExecutionResult = webToolsHelper.dictionaryLookup(word)

    suspend fun calculateAndConvert(
        expression: String? = null,
        value: Double? = null,
        fromUnit: String? = null,
        toUnit: String? = null,
        fromCurrency: String? = null,
        toCurrency: String? = null,
    ): ToolExecutionResult {
        if (!expression.isNullOrBlank()) {
            return LocalUtilitiesHelper.evaluateMath(expression).fold(
                onSuccess = { res ->
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("expression", expression)
                            put("result", res)
                        },
                        displaySummary = "$expression = $res",
                        usedBackend = "Calculator",
                    )
                },
                onFailure = { err -> baseTools.failureResult(err.message ?: "Math evaluation error") },
            )
        }
        val numeric = value ?: 1.0
        if (!fromCurrency.isNullOrBlank() && !toCurrency.isNullOrBlank()) {
            return webToolsHelper.convertCurrency(numeric, fromCurrency, toCurrency)
        }
        if (!fromUnit.isNullOrBlank() && !toUnit.isNullOrBlank()) {
            return LocalUtilitiesHelper.convertUnit(numeric, fromUnit, toUnit).fold(
                onSuccess = { res ->
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject {
                            put("value", numeric)
                            put("from", fromUnit)
                            put("to", toUnit)
                            put("result", res)
                        },
                        displaySummary = "$numeric $fromUnit = ${String.format(Locale.US, "%.4f", res)} $toUnit",
                        usedBackend = "UnitConverter",
                    )
                },
                onFailure = { err -> baseTools.failureResult(err.message ?: "Unit conversion error") },
            )
        }
        return baseTools.failureResult("Provide a math expression, unit pair, or currency pair.")
    }

    fun randomUtility(
        mode: String,
        count: Int = 1,
        sides: Int = 6,
        min: Int = 1,
        max: Int = 100,
        choicesCsv: String? = null,
    ): ToolExecutionResult {
        val choices = choicesCsv?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        return LocalUtilitiesHelper.randomUtility(mode, count, sides, min, max, choices)
    }

    fun manageSavedInfo(action: String, fact: String? = null, category: String? = null, idOrKeyword: String? = null): ToolExecutionResult {
        return when (action.trim().lowercase()) {
            "add", "save", "remember" -> {
                val clean = fact?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return baseTools.failureResult("Specify fact or preference to remember")
                val saved = memoryStore.addSavedMemory(clean, category ?: "preference")
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("id", saved.id)
                        put("fact", saved.fact)
                        put("category", saved.category)
                    },
                    displaySummary = "Remembered: ${saved.fact}",
                    usedBackend = "MemoryStore",
                )
            }

            "list", "get" -> {
                val items = memoryStore.listSavedMemories()
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("count", items.size)
                        put("memories", buildJsonArray {
                            items.forEach { m ->
                                add(buildJsonObject {
                                    put("id", m.id)
                                    put("category", m.category)
                                    put("fact", m.fact)
                                })
                            }
                        })
                    },
                    displaySummary = "${items.size} saved memory item(s)",
                    usedBackend = "MemoryStore",
                )
            }

            "delete", "forget", "remove" -> {
                val needle = idOrKeyword ?: fact.orEmpty()
                if (memoryStore.deleteSavedMemory(needle)) {
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject { put("removed", needle) },
                        displaySummary = "Forgot '$needle'",
                        usedBackend = "MemoryStore",
                    )
                } else {
                    baseTools.failureResult("No saved memory matched '$needle'")
                }
            }

            else -> baseTools.failureResult("Unsupported saved info action: $action (add, list, delete)")
        }
    }

    fun manageGems(action: String, name: String? = null, description: String? = null, instructions: String? = null): ToolExecutionResult {
        return when (action.trim().lowercase()) {
            "list" -> {
                val gems = memoryStore.listGems()
                val activeId = memoryStore.activeGem().id
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("activeGemId", activeId)
                        put("gems", buildJsonArray {
                            gems.forEach { g ->
                                add(buildJsonObject {
                                    put("id", g.id)
                                    put("name", g.name)
                                    put("description", g.description)
                                    put("active", g.id == activeId)
                                    put("builtIn", g.builtIn)
                                })
                            }
                        })
                    },
                    displaySummary = "${gems.size} Gem persona(s) available",
                    usedBackend = "MemoryStore",
                )
            }

            "select", "activate", "use" -> {
                val target = name?.trim().orEmpty()
                val gem = memoryStore.selectActiveGem(target)
                    ?: return baseTools.failureResult("Gem not found: $target")
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("activeGemId", gem.id)
                        put("name", gem.name)
                        put("instructions", gem.instructions)
                    },
                    displaySummary = "Activated Gem: ${gem.name}",
                    usedBackend = "MemoryStore",
                )
            }

            "create", "save" -> {
                val gName = name?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return baseTools.failureResult("Gem name required")
                val gInst = instructions?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return baseTools.failureResult("Gem instructions required")
                val gem = memoryStore.saveCustomGem(gName, description ?: "", gInst)
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("id", gem.id)
                        put("name", gem.name)
                    },
                    displaySummary = "Created & activated Gem '${gem.name}'",
                    usedBackend = "MemoryStore",
                )
            }

            "delete", "remove" -> {
                val target = name?.trim().orEmpty()
                if (memoryStore.deleteGem(target)) {
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject { put("deleted", target) },
                        displaySummary = "Deleted custom Gem '$target'",
                        usedBackend = "MemoryStore",
                    )
                } else {
                    baseTools.failureResult("Custom Gem not found (built-in Gems cannot be deleted)")
                }
            }

            else -> baseTools.failureResult("Unsupported Gem action: $action (list, select, create, delete)")
        }
    }

    fun manageScheduledActions(
        action: String,
        title: String? = null,
        prompt: String? = null,
        cadence: String? = null,
        idOrTitle: String? = null,
        enabled: Boolean? = null,
    ): ToolExecutionResult {
        return when (action.trim().lowercase()) {
            "add", "create", "schedule" -> {
                val p = prompt?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return baseTools.failureResult("Prompt for scheduled action is required")
                val item = memoryStore.saveScheduledAction(title ?: p.take(36), p, cadence ?: "daily")
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("id", item.id)
                        put("title", item.title)
                        put("cadence", item.cadence)
                        put("enabled", item.enabled)
                    },
                    displaySummary = "Scheduled '${item.title}' (${item.cadence})",
                    usedBackend = "WorkManager",
                )
            }

            "list" -> {
                val items = memoryStore.listScheduledActions()
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("count", items.size)
                        put("scheduledActions", buildJsonArray {
                            items.forEach { a ->
                                add(buildJsonObject {
                                    put("id", a.id)
                                    put("title", a.title)
                                    put("cadence", a.cadence)
                                    put("enabled", a.enabled)
                                    put("prompt", a.prompt)
                                    a.lastResultSummary?.let { put("lastResult", it) }
                                })
                            }
                        })
                    },
                    displaySummary = "${items.size} scheduled AI action(s)",
                    usedBackend = "MemoryStore",
                )
            }

            "pause", "resume", "toggle" -> {
                val target = idOrTitle ?: title.orEmpty()
                val desired = when (action.trim().lowercase()) {
                    "pause" -> false
                    "resume" -> true
                    else -> enabled
                }
                val toggled = memoryStore.toggleScheduledAction(target, desired)
                    ?: return baseTools.failureResult("Scheduled action not found: $target")
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("id", toggled.id)
                        put("enabled", toggled.enabled)
                    },
                    displaySummary = "${toggled.title}: ${if (toggled.enabled) "Active" else "Paused"}",
                    usedBackend = "WorkManager",
                )
            }

            "delete", "remove" -> {
                val target = idOrTitle ?: title.orEmpty()
                if (memoryStore.deleteScheduledAction(target)) {
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject { put("deleted", target) },
                        displaySummary = "Deleted scheduled action '$target'",
                        usedBackend = "WorkManager",
                    )
                } else {
                    baseTools.failureResult("Scheduled action not found: $target")
                }
            }

            else -> baseTools.failureResult("Unsupported schedule action: $action (add, list, pause, resume, delete)")
        }
    }

    fun createCanvas(title: String, format: String, content: String): ToolExecutionResult {
        val doc = memoryStore.saveCanvasDoc(title, format, content)
        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("id", doc.id)
                put("title", doc.title)
                put("format", doc.format)
                put("chars", doc.content.length)
            },
            displaySummary = "Saved to Canvas: '${doc.title}' (${doc.format})",
            usedBackend = "Canvas",
        )
    }

    fun searchPastChats(query: String): ToolExecutionResult {
        val store = chatHistoryStore ?: return baseTools.failureResult("Chat history unavailable")
        val hits = store.searchChats(query)
        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("query", query)
                put("count", hits.size)
                put("matches", buildJsonArray {
                    hits.forEach { (sess, msg) ->
                        add(buildJsonObject {
                            put("sessionTitle", sess.title)
                            put("source", sess.source)
                            put("role", msg.role.name)
                            put("excerpt", SecretRedactor.redact(msg.text.take(400)))
                        })
                    }
                })
            },
            displaySummary = "Found ${hits.size} past chat match(es) for '$query'",
            usedBackend = "ChatHistory",
        )
    }

    suspend fun getWeather(location: String? = null): ToolExecutionResult {
        val cleanLoc = location?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanLoc != null) {
            return webToolsHelper.getWeather(cleanLoc)
        }
        val coords = resolveLastLocation()
        if (coords != null) {
            return webToolsHelper.getWeather(
                locationName = "Current location",
                lat = coords.first,
                lon = coords.second,
            )
        }
        return webToolsHelper.getWeather(null)
    }

    suspend fun getLocation(): ToolExecutionResult {
        val granted = permissionBroker.requestRuntimePermissions(
            permissions = listOf(Manifest.permission.ACCESS_COARSE_LOCATION),
            title = "Location access",
            rationale = "Allow PhoneAgent to read your current location for weather and navigation.",
        )
        if (!granted) return baseTools.failureResult("Location permission denied")
        val coords = resolveLastLocation()
            ?: return baseTools.failureResult("No cached GPS or network location is available right now.")
        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("latitude", coords.first)
                put("longitude", coords.second)
            },
            displaySummary = "Location: %.4f, %.4f".format(Locale.US, coords.first, coords.second),
            usedBackend = "Native",
        )
    }

    fun manageNotes(
        action: String,
        title: String? = null,
        content: String? = null,
        listName: String? = null,
        idOrTitle: String? = null,
    ): ToolExecutionResult {
        return when (action.trim().lowercase()) {
            "add", "create", "save" -> {
                val note = memoryStore.addOrUpdateNote(
                    title = title ?: content?.take(32) ?: "Note",
                    content = content ?: title.orEmpty(),
                    listName = listName ?: "general",
                )
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("id", note.id)
                        put("title", note.title)
                        put("content", note.content)
                        put("listName", note.listName)
                    },
                    displaySummary = "Saved note '${note.title}' (${note.listName})",
                    usedBackend = "MemoryStore",
                )
            }

            "list", "search", "get" -> {
                val notes = memoryStore.listNotes(query = content ?: title, listName = listName)
                val arr = buildJsonArray {
                    notes.take(30).forEach { n ->
                        add(
                            buildJsonObject {
                                put("id", n.id)
                                put("title", n.title)
                                put("content", n.content)
                                put("listName", n.listName)
                            }
                        )
                    }
                }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("count", notes.size)
                        put("notes", arr)
                    },
                    displaySummary = "Found ${notes.size} note(s)",
                    usedBackend = "MemoryStore",
                )
            }

            "delete", "remove" -> {
                val target = idOrTitle ?: title ?: content ?: ""
                val ok = memoryStore.deleteNote(target)
                if (ok) {
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject { put("deleted", target) },
                        displaySummary = "Deleted note '$target'",
                        usedBackend = "MemoryStore",
                    )
                } else {
                    baseTools.failureResult("Note not found: $target")
                }
            }

            else -> baseTools.failureResult("Unsupported note action: $action")
        }
    }

    fun manageReminders(
        action: String,
        title: String? = null,
        minutesFromNow: Int? = null,
        triggerEpochMs: Long? = null,
        idOrTitle: String? = null,
    ): ToolExecutionResult {
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        return when (action.trim().lowercase()) {
            "add", "create", "set" -> {
                val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return baseTools.failureResult("Reminder title is required")
                val triggerAt = triggerEpochMs
                    ?: (System.currentTimeMillis() + (minutesFromNow ?: 30).coerceAtLeast(1) * 60_000L)
                val item = memoryStore.addReminder(cleanTitle, triggerAt)
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("id", item.id)
                        put("title", item.title)
                        put("triggerAt", df.format(Date(item.triggerAtMs)))
                        put("triggerEpochMs", item.triggerAtMs)
                    },
                    displaySummary = "Reminder '${item.title}' at ${df.format(Date(item.triggerAtMs))}",
                    usedBackend = "MemoryStore",
                )
            }

            "list", "get" -> {
                val list = memoryStore.listReminders(includeCompleted = false)
                val arr = buildJsonArray {
                    list.take(30).forEach { r ->
                        add(
                            buildJsonObject {
                                put("id", r.id)
                                put("title", r.title)
                                put("triggerAt", df.format(Date(r.triggerAtMs)))
                                put("triggerEpochMs", r.triggerAtMs)
                            }
                        )
                    }
                }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("count", list.size)
                        put("reminders", arr)
                    },
                    displaySummary = "${list.size} active reminder(s)",
                    usedBackend = "MemoryStore",
                )
            }

            "complete", "done" -> {
                val target = idOrTitle ?: title ?: ""
                if (memoryStore.completeReminder(target)) {
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject { put("completed", target) },
                        displaySummary = "Completed reminder '$target'",
                        usedBackend = "MemoryStore",
                    )
                } else {
                    baseTools.failureResult("Reminder not found: $target")
                }
            }

            "delete", "remove" -> {
                val target = idOrTitle ?: title ?: ""
                if (memoryStore.deleteReminder(target)) {
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject { put("deleted", target) },
                        displaySummary = "Deleted reminder '$target'",
                        usedBackend = "MemoryStore",
                    )
                } else {
                    baseTools.failureResult("Reminder not found: $target")
                }
            }

            else -> baseTools.failureResult("Unsupported reminder action: $action")
        }
    }

    fun manageRoutines(
        action: String,
        name: String? = null,
        instructions: String? = null,
    ): ToolExecutionResult {
        return when (action.trim().lowercase()) {
            "list" -> {
                val routines = memoryStore.listRoutines()
                val arr = buildJsonArray {
                    routines.forEach { r ->
                        add(
                            buildJsonObject {
                                put("id", r.id)
                                put("name", r.name)
                                put("instructions", r.instructions)
                            }
                        )
                    }
                }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("count", routines.size)
                        put("routines", arr)
                    },
                    displaySummary = "${routines.size} routine(s) available",
                    usedBackend = "MemoryStore",
                )
            }

            "run", "get" -> {
                val target = name?.trim().orEmpty()
                val routine = memoryStore.findRoutine(target)
                    ?: return baseTools.failureResult("Routine not found: $target")
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("name", routine.name)
                        put("instructionsToExecuteNow", routine.instructions)
                    },
                    displaySummary = "Loaded routine '${routine.name}'",
                    usedBackend = "MemoryStore",
                )
            }

            "save", "add", "create" -> {
                val cleanName = name?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return baseTools.failureResult("Routine name is required")
                val cleanInst = instructions?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return baseTools.failureResult("Routine instructions are required")
                val saved = memoryStore.saveRoutine(cleanName, cleanInst)
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("id", saved.id)
                        put("name", saved.name)
                        put("instructions", saved.instructions)
                    },
                    displaySummary = "Saved routine '${saved.name}'",
                    usedBackend = "MemoryStore",
                )
            }

            "delete", "remove" -> {
                val target = name?.trim().orEmpty()
                if (memoryStore.deleteRoutine(target)) {
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject { put("deleted", target) },
                        displaySummary = "Deleted routine '$target'",
                        usedBackend = "MemoryStore",
                    )
                } else {
                    baseTools.failureResult("Routine not found: $target")
                }
            }

            else -> baseTools.failureResult("Unsupported routine action: $action")
        }
    }

    suspend fun navigateTo(destination: String, mode: String = "transit"): ToolExecutionResult {
        val dest = destination.trim()
        if (dest.isEmpty()) return baseTools.failureResult("Destination is required")
        val travelMode = when (mode.trim().lowercase()) {
            "walk", "walking" -> "walking"
            "drive", "driving", "car" -> "driving"
            "bike", "bicycling", "cycling" -> "bicycling"
            else -> "transit"
        }
        val uriStr = "https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(dest)}&travelmode=$travelMode"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uriStr)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return baseTools.startIntentSafely(
            intent = intent,
            summary = "Directions to $dest ($travelMode)",
            output = buildJsonObject {
                put("destination", dest)
                put("mode", travelMode)
            },
            privilegedShellCmd = "am start --user 0 -a android.intent.action.VIEW -d ${baseTools.shellQuote(uriStr)}",
        )
    }

    suspend fun playMedia(query: String, app: String = "any"): ToolExecutionResult {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return baseTools.failureResult("Media search query is required")
        val targetPkg = when (app.trim().lowercase()) {
            "spotify" -> "com.spotify.music"
            "youtube_music", "ytmusic", "youtube music" -> "com.google.android.apps.youtube.music"
            "youtube", "yt" -> "com.google.android.youtube"
            else -> null
        }

        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            putExtra(SearchManager.QUERY, cleanQuery)
            if (targetPkg != null) setPackage(targetPkg)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val pm = context.packageManager
        val canResolve = pm.resolveActivity(intent, 0) != null
        return if (canResolve) {
            val pkgFlag = if (targetPkg != null) " -p ${baseTools.shellQuote(targetPkg)}" else ""
            baseTools.startIntentSafely(
                intent = intent,
                summary = "Playing '$cleanQuery'",
                output = buildJsonObject {
                    put("query", cleanQuery)
                    if (targetPkg != null) put("package", targetPkg)
                },
                privilegedShellCmd = "am start --user 0 -a ${MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH} --es query ${baseTools.shellQuote(cleanQuery)}$pkgFlag",
            )
        } else {
            val ytUrl = "https://www.youtube.com/results?search_query=${Uri.encode(cleanQuery)}"
            val fallback = Intent(Intent.ACTION_VIEW, Uri.parse(ytUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            baseTools.startIntentSafely(
                intent = fallback,
                summary = "Opened search for '$cleanQuery'",
                output = buildJsonObject { put("query", cleanQuery) },
                privilegedShellCmd = "am start --user 0 -a android.intent.action.VIEW -d ${baseTools.shellQuote(ytUrl)}",
            )
        }
    }

    suspend fun sendAppMessage(
        app: String,
        recipient: String,
        message: String,
        subject: String? = null,
    ): ToolExecutionResult {
        val targetApp = app.trim().lowercase()
        val to = recipient.trim()
        val body = message.trim()
        if (to.isEmpty() || body.isEmpty()) {
            return baseTools.failureResult("Recipient and message are required")
        }

        return when (targetApp) {
            "whatsapp", "wa" -> {
                val digits = to.filter { it.isDigit() }
                val uri = if (digits.length >= 6) {
                    "https://api.whatsapp.com/send?phone=$digits&text=${Uri.encode(body)}"
                } else {
                    "https://api.whatsapp.com/send?text=${Uri.encode("$to: $body")}"
                }
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                baseTools.startIntentSafely(
                    intent = intent,
                    summary = "Opened WhatsApp message to $to",
                    output = buildJsonObject { put("app", "whatsapp"); put("recipient", to) },
                    privilegedShellCmd = "am start --user 0 -a android.intent.action.VIEW -d ${baseTools.shellQuote(uri)}",
                )
            }

            "telegram", "tg" -> {
                val handle = to.removePrefix("@")
                val uri = "https://t.me/$handle?text=${Uri.encode(body)}"
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                baseTools.startIntentSafely(
                    intent = intent,
                    summary = "Opened Telegram message to $to",
                    output = buildJsonObject { put("app", "telegram"); put("recipient", to) },
                    privilegedShellCmd = "am start --user 0 -a android.intent.action.VIEW -d ${baseTools.shellQuote(uri)}",
                )
            }

            "email", "mail", "gmail" -> {
                val uri = "mailto:${Uri.encode(to)}?subject=${Uri.encode(subject.orEmpty())}&body=${Uri.encode(body)}"
                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse(uri)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                baseTools.startIntentSafely(
                    intent = intent,
                    summary = "Opened email draft to $to",
                    output = buildJsonObject { put("app", "email"); put("recipient", to) },
                    privilegedShellCmd = "am start --user 0 -a android.intent.action.SENDTO -d ${baseTools.shellQuote(uri)}",
                )
            }

            else -> baseTools.failureResult("Unsupported messaging app: $app (use whatsapp, telegram, or email)")
        }
    }

    suspend fun openCamera(mode: String = "photo"): ToolExecutionResult {
        val normalized = mode.trim().lowercase()
        val action = when (normalized) {
            "video", "record" -> MediaStore.INTENT_ACTION_VIDEO_CAMERA
            else -> MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
        }
        val intent = Intent(action).apply {
            if (normalized == "selfie") {
                putExtra("android.intent.extras.CAMERA_FACING", 1)
                putExtra("com.google.assistant.extra.USE_FRONT_CAMERA", true)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return baseTools.startIntentSafely(
            intent = intent,
            summary = "Opened camera ($normalized)",
            output = buildJsonObject { put("mode", normalized) },
            privilegedShellCmd = "am start --user 0 -a $action",
        )
    }

    suspend fun manageClock(action: String): ToolExecutionResult {
        val normalized = action.trim().lowercase()
        val clockAction = when (normalized) {
            "show_alarms" -> AlarmClock.ACTION_SHOW_ALARMS
            "show_timers" -> AlarmClock.ACTION_SHOW_TIMERS
            "dismiss_alarm" -> AlarmClock.ACTION_DISMISS_ALARM
            "dismiss_timer" -> AlarmClock.ACTION_DISMISS_TIMER
            else -> return baseTools.failureResult("Unsupported clock action: $action")
        }
        val intent = Intent(clockAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return baseTools.startIntentSafely(
            intent = intent,
            summary = "Clock action: $normalized",
            output = buildJsonObject { put("action", normalized) },
            privilegedShellCmd = "am start --user 0 -a $clockAction",
        )
    }

    suspend fun setRingerMode(mode: String): ToolExecutionResult {
        val normalized = mode.trim().lowercase()
        val ringerMode = when (normalized) {
            "normal", "sound", "ring" -> AudioManager.RINGER_MODE_NORMAL
            "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
            "silent", "mute" -> AudioManager.RINGER_MODE_SILENT
            else -> return baseTools.failureResult("Unsupported ringer mode: $mode (use normal, vibrate, or silent)")
        }

        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val applied = runCatching {
            audio.ringerMode = ringerMode
            true
        }.getOrDefault(false)

        if (applied) {
            return ToolExecutionResult(
                ok = true,
                output = buildJsonObject { put("mode", normalized) },
                displaySummary = "Ringer mode set to $normalized",
                usedBackend = "Native",
            )
        }

        val pref = settingsProvider().privilegePreference
        val backend = commandExecutor.resolveBackend(pref)
        if (backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT) {
            val (used, res) = commandExecutor.exec("cmd audio set-ringer-mode $normalized", pref)
            if (res.exitCode == 0) {
                return ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject { put("mode", normalized) },
                    displaySummary = "Ringer mode set to $normalized via ${used.name}",
                    usedBackend = used.name,
                )
            }
        }

        permissionBroker.requestSpecialPermission(
            kind = SpecialPermissionKind.NOTIFICATION_POLICY,
            title = "Do Not Disturb access",
            rationale = "Allow PhoneAgent to change silent/ringer mode.",
        )
        return baseTools.failureResult("Unable to set ringer mode to $normalized without DND access or Shizuku/Root")
    }

    suspend fun setBatterySaver(enabled: Boolean): ToolExecutionResult {
        val pref = settingsProvider().privilegePreference
        val backend = commandExecutor.resolveBackend(pref)
        if (backend == PrivilegeBackend.SHIZUKU || backend == PrivilegeBackend.ROOT) {
            val valInt = if (enabled) 1 else 0
            val (used, res) = commandExecutor.exec("settings put global low_power $valInt", pref)
            if (res.exitCode == 0) {
                return ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject { put("enabled", enabled) },
                    displaySummary = "Battery Saver ${if (enabled) "enabled" else "disabled"} via ${used.name}",
                    usedBackend = used.name,
                )
            }
        }
        val intent = Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return baseTools.startIntentSafely(
            intent = intent,
            summary = "Opened Battery Saver settings",
            output = buildJsonObject { put("openedSettings", true) },
            privilegedShellCmd = "am start --user 0 -a ${Settings.ACTION_BATTERY_SAVER_SETTINGS}",
        )
    }

    suspend fun clipboardControl(action: String, text: String? = null): ToolExecutionResult =
        withContext(Dispatchers.Main) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            when (action.trim().lowercase()) {
                "get", "read" -> {
                    val clip = cm.primaryClip?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject { put("text", SecretRedactor.redact(clip)) },
                        displaySummary = if (clip.isBlank()) "Clipboard is empty" else "Read clipboard (${clip.length} chars)",
                        usedBackend = "Native",
                    )
                }

                "set", "write", "copy" -> {
                    val toCopy = text.orEmpty()
                    cm.setPrimaryClip(ClipData.newPlainText("PhoneAgent", toCopy))
                    ToolExecutionResult(
                        ok = true,
                        output = buildJsonObject { put("copiedChars", toCopy.length) },
                        displaySummary = "Copied ${toCopy.length} chars to clipboard",
                        usedBackend = "Native",
                    )
                }

                else -> baseTools.failureResult("Unsupported clipboard action: $action")
            }
        }

    suspend fun takeScreenshot(saveToGallery: Boolean = true): ToolExecutionResult {
        val manager = screenCaptureManager
            ?: return baseTools.failureResult("Screen capture manager unavailable")
        val cap = manager.captureOnce(maxDim = 1920, quality = 90)
        val bytes = cap.jpegBytes
        if (!cap.ok || bytes == null || bytes.isEmpty()) {
            return baseTools.failureResult(cap.error ?: "Failed to capture screenshot")
        }
        if (!saveToGallery) {
            return ToolExecutionResult(
                ok = true,
                output = buildJsonObject {
                    put("captured", true)
                    put("bytes", bytes.size)
                    put("source", cap.source)
                },
                displaySummary = "Captured screenshot via ${cap.source}",
                usedBackend = cap.source,
            )
        }
        val fileName = "PhoneAgent_${System.currentTimeMillis()}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/PhoneAgent")
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            }
        }
        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("saved", uri != null)
                put("uri", uri?.toString().orEmpty())
                put("source", cap.source)
            },
            displaySummary = "Saved screenshot via ${cap.source}",
            usedBackend = cap.source,
        )
    }

    suspend fun devicePower(action: String): ToolExecutionResult {
        val normalized = action.trim().lowercase()
        val cmd = when (normalized) {
            "lock", "lock_screen", "sleep" -> "input keyevent 26"
            "reboot", "restart" -> "svc power reboot || reboot"
            "shutdown", "power_off", "poweroff" -> "svc power shutdown || reboot -p"
            else -> return baseTools.failureResult("Unsupported power action: $action")
        }
        val pref = settingsProvider().privilegePreference
        val (backend, res) = commandExecutor.exec(cmd, pref)
        return if (res.exitCode == 0) {
            ToolExecutionResult(
                ok = true,
                output = buildJsonObject { put("action", normalized) },
                displaySummary = "Executed power action '$normalized' via ${backend.name}",
                usedBackend = backend.name,
            )
        } else {
            baseTools.failureResult("Power action '$normalized' failed (${backend.name}): ${res.stderr}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun resolveLastLocation(): Pair<Double, Double>? {
        if (!permissionBroker.hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION) &&
            !permissionBroker.hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        ) {
            return null
        }
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
        )
        var best: Location? = null
        for (provider in providers) {
            val loc = runCatching { lm.getLastKnownLocation(provider) }.getOrNull() ?: continue
            if (best == null || loc.time > best.time) {
                best = loc
            }
        }
        return best?.let { it.latitude to it.longitude }
    }
}
