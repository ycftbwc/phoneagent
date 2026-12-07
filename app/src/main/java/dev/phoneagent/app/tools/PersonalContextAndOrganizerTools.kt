package dev.phoneagent.app.tools

import android.Manifest
import android.content.Context
import android.os.Build
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Telephony
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.AssistantMemoryStore
import dev.phoneagent.app.data.ChatHistoryStore
import dev.phoneagent.app.data.UserProfileCard
import dev.phoneagent.app.service.PhoneAgentNotificationListener
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class PersonalContextAndOrganizerTools(
    private val context: Context,
    private val baseTools: AssistantTools,
    private val memoryStore: AssistantMemoryStore,
    private val chatHistoryStore: ChatHistoryStore?,
    private val permissionBroker: PermissionBroker,
    private val settingsProvider: () -> AgentSettings,
    private val onUpdateExcludedApps: (suspend (Set<String>) -> Unit)? = null,
) {

    fun manageMyCard(
        action: String,
        displayName: String? = null,
        pronunciation: String? = null,
        homeAddress: String? = null,
        workAddress: String? = null,
        schoolAddress: String? = null,
        emergencyContact: String? = null,
        relation: String? = null,
        contactName: String? = null,
    ): ToolExecutionResult {
        return when (action.trim().lowercase(Locale.ROOT)) {
            "get" -> {
                val card = memoryStore.getUserProfile()
                ToolExecutionResult(
                    ok = true,
                    output = card.toJsonObject(),
                    displaySummary = "Loaded My Card (${card.displayName.ifBlank { "unnamed" }})",
                )
            }

            "update" -> {
                val updated = memoryStore.updateUserProfile { current ->
                    current.copy(
                        displayName = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: current.displayName,
                        pronunciation = pronunciation?.trim()?.takeIf { it.isNotEmpty() } ?: current.pronunciation,
                        homeAddress = homeAddress?.trim()?.takeIf { it.isNotEmpty() } ?: current.homeAddress,
                        workAddress = workAddress?.trim()?.takeIf { it.isNotEmpty() } ?: current.workAddress,
                        schoolAddress = schoolAddress?.trim()?.takeIf { it.isNotEmpty() } ?: current.schoolAddress,
                        emergencyContact = emergencyContact?.trim()?.takeIf { it.isNotEmpty() } ?: current.emergencyContact,
                    )
                }
                ToolExecutionResult(
                    ok = true,
                    output = updated.toJsonObject(),
                    displaySummary = "Updated My Card",
                )
            }

            "set_relationship" -> {
                val rel = relation?.trim().orEmpty()
                val name = contactName?.trim().orEmpty()
                if (rel.isEmpty() || name.isEmpty()) {
                    return baseTools.failureResult("Both relation and contactName are required for set_relationship.")
                }
                val updated = memoryStore.setRelationship(rel, name)
                ToolExecutionResult(
                    ok = true,
                    output = updated.toJsonObject(),
                    displaySummary = "Saved relationship: $rel -> $name",
                )
            }

            "remove_relationship" -> {
                val rel = relation?.trim().orEmpty()
                if (rel.isEmpty()) {
                    return baseTools.failureResult("relation is required for remove_relationship.")
                }
                val removed = memoryStore.removeRelationship(rel)
                val profile = memoryStore.getUserProfile()
                ToolExecutionResult(
                    ok = removed,
                    output = profile.toJsonObject(),
                    displaySummary = if (removed) "Removed relationship: $rel" else "No relationship matched '$rel'",
                )
            }

            "resolve" -> {
                val alias = relation?.trim()?.takeIf { it.isNotEmpty() }
                    ?: contactName?.trim().orEmpty()
                if (alias.isEmpty()) {
                    return baseTools.failureResult("relation or contactName alias is required for resolve.")
                }
                val resolved = memoryStore.resolveRelationship(alias)
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("alias", alias)
                        put("resolved", resolved ?: "")
                        put("found", resolved != null)
                    },
                    displaySummary = if (resolved != null) {
                        "Resolved '$alias' -> $resolved"
                    } else {
                        "No relationship alias found for '$alias'"
                    },
                )
            }

            else -> baseTools.failureResult("Unsupported manage_my_card action: $action")
        }
    }

    suspend fun manageExcludedApps(
        action: String,
        appPackageOrName: String? = null,
    ): ToolExecutionResult {
        val current = settingsProvider().excludedApps
        return when (action.trim().lowercase(Locale.ROOT)) {
            "list" -> {
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("excludedApps", JsonArray(current.sorted().map { JsonPrimitive(it) }))
                        put("count", current.size)
                    },
                    displaySummary = "Excluded apps (${current.size}): ${current.sorted().joinToString(", ").ifEmpty { "none" }}",
                )
            }

            "add" -> {
                val target = appPackageOrName?.trim().orEmpty()
                if (target.isEmpty()) {
                    return baseTools.failureResult("appPackageOrName is required for add.")
                }
                val updated = current + target
                onUpdateExcludedApps?.invoke(updated)
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("excludedApps", JsonArray(updated.sorted().map { JsonPrimitive(it) }))
                        put("added", target)
                    },
                    displaySummary = "Added '$target' to excluded apps",
                )
            }

            "remove" -> {
                val target = appPackageOrName?.trim().orEmpty()
                if (target.isEmpty()) {
                    return baseTools.failureResult("appPackageOrName is required for remove.")
                }
                val updated = current.filterNot { it.equals(target, ignoreCase = true) }.toSet()
                onUpdateExcludedApps?.invoke(updated)
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("excludedApps", JsonArray(updated.sorted().map { JsonPrimitive(it) }))
                        put("removed", target)
                    },
                    displaySummary = "Removed '$target' from excluded apps",
                )
            }

            "clear" -> {
                onUpdateExcludedApps?.invoke(emptySet())
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("excludedApps", JsonArray(emptyList()))
                        put("count", 0)
                    },
                    displaySummary = "Cleared excluded apps",
                )
            }

            else -> baseTools.failureResult("Unsupported manage_excluded_apps action: $action")
        }
    }

    suspend fun searchPersonalContext(
        query: String,
        limit: Int = 20,
    ): ToolExecutionResult {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return baseTools.failureResult("query cannot be empty.")
        }
        val cappedLimit = limit.coerceIn(1, 50)
        val resolvedAlias = memoryStore.resolveRelationship(cleanQuery)
        val searchTerms = listOfNotNull(cleanQuery, resolvedAlias).distinct()
        val excludedApps = settingsProvider().excludedApps

        val contacts = queryContacts(searchTerms, cappedLimit)
        val calendarEvents = queryCalendarEvents(searchTerms, cappedLimit)
        val smsMessages = querySms(searchTerms, cappedLimit)
        val callLogs = queryCallLogs(searchTerms, cappedLimit)
        val notifications = queryNotifications(searchTerms, excludedApps, cappedLimit)
        val files = queryMediaFiles(searchTerms, cappedLimit)
        val images = queryMediaImages(searchTerms, cappedLimit)
        val memoryMatches = queryMemory(searchTerms, cappedLimit)
        val chatMatches = queryChatHistory(searchTerms, cappedLimit)

        val totalCount = contacts.size + calendarEvents.size + smsMessages.size +
            callLogs.size + notifications.size + files.size + images.size +
            memoryMatches.size + chatMatches.size

        val output = buildJsonObject {
            put("query", cleanQuery)
            if (resolvedAlias != null) put("resolvedAlias", resolvedAlias)
            put("totalMatches", totalCount)
            put("contacts", JsonArray(contacts))
            put("calendar", JsonArray(calendarEvents))
            put("sms", JsonArray(smsMessages))
            put("callLog", JsonArray(callLogs))
            put("notifications", JsonArray(notifications))
            put("files", JsonArray(files))
            put("images", JsonArray(images))
            put("memory", JsonArray(memoryMatches))
            put("chats", JsonArray(chatMatches))
        }

        return ToolExecutionResult(
            ok = true,
            output = output,
            displaySummary = "Found $totalCount personal context matches for '$cleanQuery'",
        )
    }

    suspend fun getCallContext(target: String): ToolExecutionResult {
        val cleanTarget = target.trim()
        if (cleanTarget.isEmpty()) {
            return baseTools.failureResult("target cannot be empty.")
        }
        val resolvedAlias = memoryStore.resolveRelationship(cleanTarget)
        val terms = listOfNotNull(cleanTarget, resolvedAlias).distinct()
        val excludedApps = settingsProvider().excludedApps

        val snippets = mutableListOf<String>()
        queryContacts(terms, 5).forEach { snippets.add("Contact: $it") }
        queryCalendarEvents(terms, 10).forEach { snippets.add("Calendar: $it") }
        queryNotifications(terms, excludedApps, 15).forEach { snippets.add("Notification: $it") }
        querySms(terms, 15).forEach { snippets.add("SMS: $it") }
        queryMemory(terms, 15).forEach { snippets.add("Memory: $it") }

        val extracted = extractCallContextMatches(snippets)
        val output = buildJsonObject {
            put("target", cleanTarget)
            if (resolvedAlias != null) put("resolvedAlias", resolvedAlias)
            put("snippetCount", snippets.size)
            put("extractedCodes", JsonArray(extracted.map { JsonPrimitive(it) }))
            put("snippets", JsonArray(snippets.take(20).map { JsonPrimitive(it) }))
        }
        return ToolExecutionResult(
            ok = true,
            output = output,
            displaySummary = "Call context for '$cleanTarget': ${extracted.size} key codes/details from ${snippets.size} records",
        )
    }

    suspend fun organizeRemindersAndCalendar(
        action: String,
        text: String? = null,
        itemsCsv: String? = null,
        listName: String? = null,
        includeAll: Boolean = true,
    ): ToolExecutionResult {
        return when (action.trim().lowercase(Locale.ROOT)) {
            "extract_reminders" -> {
                val source = text?.trim().orEmpty()
                if (source.isEmpty()) {
                    return baseTools.failureResult("text is required for extract_reminders.")
                }
                val extracted = extractActionItemsFromText(source)
                val now = System.currentTimeMillis()
                extracted.forEach { item ->
                    val category = categorizeReminderText(item)
                    memoryStore.addReminderWithCategory(
                        title = item,
                        triggerAtMs = now + 3_600_000L,
                        category = category,
                    )
                }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("extractedCount", extracted.size)
                        put("items", JsonArray(extracted.map {
                            buildJsonObject {
                                put("title", it)
                                put("category", categorizeReminderText(it))
                            }
                        }))
                    },
                    displaySummary = "Extracted and saved ${extracted.size} reminders",
                )
            }

            "auto_categorize" -> {
                val reminders = memoryStore.state.value.reminders
                val targetList = if (includeAll) {
                    reminders
                } else {
                    reminders.filter { it.category.equals("general", ignoreCase = true) }
                }
                var updatedCount = 0
                val categorized = targetList.map { r ->
                    val cat = categorizeReminderText(r.title)
                    if (cat != r.category) {
                        memoryStore.updateReminderCategory(r.id, cat)
                        updatedCount++
                    }
                    buildJsonObject {
                        put("id", r.id)
                        put("title", r.title)
                        put("category", cat)
                    }
                }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("processed", categorized.size)
                        put("updated", updatedCount)
                        put("reminders", JsonArray(categorized))
                    },
                    displaySummary = "Auto-categorized $updatedCount/${categorized.size} reminders",
                )
            }

            "sort_grocery" -> {
                val rawItems = itemsCsv?.split(",", "\n", ";")
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    .orEmpty()
                if (rawItems.isEmpty()) {
                    return baseTools.failureResult("itemsCsv is required for sort_grocery.")
                }
                val grouped = rawItems.groupBy { classifyGroceryAisle(it) }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("listName", listName ?: "Grocery")
                        put("aisles", buildJsonObject {
                            grouped.toSortedMap().forEach { (aisle, items) ->
                                put(aisle, JsonArray(items.map { JsonPrimitive(it) }))
                            }
                        })
                    },
                    displaySummary = "Sorted ${rawItems.size} items into ${grouped.size} aisles",
                )
            }

            "parse_event" -> {
                val source = text?.trim().orEmpty()
                if (source.isEmpty()) {
                    return baseTools.failureResult("text is required for parse_event.")
                }
                val parsed = parseNaturalDateTimeRange(source)
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("title", parsed.title)
                        put("startMs", parsed.startMs)
                        put("endMs", parsed.endMs)
                        put("recurrenceRule", parsed.recurrenceRule ?: "")
                    },
                    displaySummary = "Parsed event '${parsed.title}'",
                )
            }

            "check_conflicts" -> {
                val source = text?.trim().orEmpty()
                if (source.isEmpty()) {
                    return baseTools.failureResult("text is required for check_conflicts.")
                }
                val parsed = parseNaturalDateTimeRange(source)
                val conflicts = queryCalendarConflicts(parsed.startMs, parsed.endMs)
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("startMs", parsed.startMs)
                        put("endMs", parsed.endMs)
                        put("conflictCount", conflicts.size)
                        put("conflicts", JsonArray(conflicts))
                    },
                    displaySummary = if (conflicts.isEmpty()) {
                        "No calendar conflicts found"
                    } else {
                        "Found ${conflicts.size} calendar conflict(s)"
                    },
                )
            }

            "suggest_filenames" -> {
                val rawNames = itemsCsv?.split(",", "\n", ";")
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    ?: listOfNotNull(text?.trim()?.takeIf { it.isNotEmpty() })
                if (rawNames.isEmpty()) {
                    return baseTools.failureResult("itemsCsv or text is required for suggest_filenames.")
                }
                val datePrefix = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(System.currentTimeMillis())
                val suggestions = rawNames.map { raw ->
                    buildJsonObject {
                        put("original", raw)
                        put("suggested", normalizeCleanFileName(raw, datePrefix))
                    }
                }
                ToolExecutionResult(
                    ok = true,
                    output = buildJsonObject {
                        put("suggestions", JsonArray(suggestions))
                    },
                    displaySummary = "Suggested ${suggestions.size} clean filename(s)",
                )
            }

            else -> baseTools.failureResult("Unsupported organize_reminders_and_calendar action: $action")
        }
    }

    private fun queryContacts(terms: List<String>, limit: Int): List<JsonObject> {
        if (!permissionBroker.hasPermission(Manifest.permission.READ_CONTACTS)) return emptyList()
        val results = mutableListOf<JsonObject>()
        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext() && results.size < limit) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val num = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else ""
                    if (matchesAny(name, terms) || matchesAny(num, terms)) {
                        results.add(buildJsonObject {
                            put("name", name)
                            put("phone", num)
                        })
                    }
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return results
    }

    private fun queryCalendarEvents(terms: List<String>, limit: Int): List<JsonObject> {
        if (!permissionBroker.hasPermission(Manifest.permission.READ_CALENDAR)) return emptyList()
        val results = mutableListOf<JsonObject>()
        try {
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                arrayOf(
                    CalendarContract.Events._ID,
                    CalendarContract.Events.TITLE,
                    CalendarContract.Events.DESCRIPTION,
                    CalendarContract.Events.DTSTART,
                    CalendarContract.Events.EVENT_LOCATION,
                ),
                null,
                null,
                "${CalendarContract.Events.DTSTART} DESC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(CalendarContract.Events._ID)
                val titleIdx = cursor.getColumnIndex(CalendarContract.Events.TITLE)
                val descIdx = cursor.getColumnIndex(CalendarContract.Events.DESCRIPTION)
                val startIdx = cursor.getColumnIndex(CalendarContract.Events.DTSTART)
                val locIdx = cursor.getColumnIndex(CalendarContract.Events.EVENT_LOCATION)
                while (cursor.moveToNext() && results.size < limit) {
                    val eventId = if (idIdx >= 0) cursor.getLong(idIdx) else -1L
                    val title = if (titleIdx >= 0) cursor.getString(titleIdx).orEmpty() else ""
                    val desc = if (descIdx >= 0) cursor.getString(descIdx).orEmpty() else ""
                    val loc = if (locIdx >= 0) cursor.getString(locIdx).orEmpty() else ""
                    val startMs = if (startIdx >= 0) cursor.getLong(startIdx) else 0L
                    val attendees = if (eventId >= 0) queryEventAttendees(eventId) else emptyList()
                    val attendeeText = attendees.joinToString(" ")
                    if (matchesAny(title, terms) || matchesAny(desc, terms) ||
                        matchesAny(loc, terms) || matchesAny(attendeeText, terms)
                    ) {
                        results.add(buildJsonObject {
                            put("title", title)
                            put("description", desc)
                            put("location", loc)
                            put("startMs", startMs)
                            put("attendees", JsonArray(attendees.map { JsonPrimitive(it) }))
                        })
                    }
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return results
    }

    private fun queryEventAttendees(eventId: Long): List<String> {
        val list = mutableListOf<String>()
        try {
            context.contentResolver.query(
                CalendarContract.Attendees.CONTENT_URI,
                arrayOf(
                    CalendarContract.Attendees.ATTENDEE_NAME,
                    CalendarContract.Attendees.ATTENDEE_EMAIL,
                ),
                "${CalendarContract.Attendees.EVENT_ID} = ?",
                arrayOf(eventId.toString()),
                null,
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(CalendarContract.Attendees.ATTENDEE_NAME)
                val emailIdx = cursor.getColumnIndex(CalendarContract.Attendees.ATTENDEE_EMAIL)
                while (cursor.moveToNext()) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val email = if (emailIdx >= 0) cursor.getString(emailIdx).orEmpty() else ""
                    val combined = listOf(name, email).filter { it.isNotBlank() }.joinToString(" ")
                    if (combined.isNotBlank()) list.add(combined)
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return list
    }

    private fun queryCalendarConflicts(startMs: Long, endMs: Long): List<JsonObject> {
        if (!permissionBroker.hasPermission(Manifest.permission.READ_CALENDAR)) return emptyList()
        val conflicts = mutableListOf<JsonObject>()
        try {
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                arrayOf(
                    CalendarContract.Events.TITLE,
                    CalendarContract.Events.DTSTART,
                    CalendarContract.Events.DTEND,
                ),
                "${CalendarContract.Events.DTSTART} < ? AND ${CalendarContract.Events.DTEND} > ?",
                arrayOf(endMs.toString(), startMs.toString()),
                null,
            )?.use { cursor ->
                val titleIdx = cursor.getColumnIndex(CalendarContract.Events.TITLE)
                val sIdx = cursor.getColumnIndex(CalendarContract.Events.DTSTART)
                val eIdx = cursor.getColumnIndex(CalendarContract.Events.DTEND)
                while (cursor.moveToNext()) {
                    conflicts.add(buildJsonObject {
                        put("title", if (titleIdx >= 0) cursor.getString(titleIdx).orEmpty() else "")
                        put("startMs", if (sIdx >= 0) cursor.getLong(sIdx) else 0L)
                        put("endMs", if (eIdx >= 0) cursor.getLong(eIdx) else 0L)
                    })
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return conflicts
    }

    private fun querySms(terms: List<String>, limit: Int): List<JsonObject> {
        if (!permissionBroker.hasPermission(Manifest.permission.READ_SMS)) return emptyList()
        val results = mutableListOf<JsonObject>()
        try {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                null,
                null,
                "${Telephony.Sms.DATE} DESC",
            )?.use { cursor ->
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)
                while (cursor.moveToNext() && results.size < limit) {
                    val addr = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty() else ""
                    val body = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty() else ""
                    val date = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                    if (matchesAny(addr, terms) || matchesAny(body, terms)) {
                        results.add(buildJsonObject {
                            put("address", addr)
                            put("body", body)
                            put("dateMs", date)
                        })
                    }
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return results
    }

    private fun queryCallLogs(terms: List<String>, limit: Int): List<JsonObject> {
        if (!permissionBroker.hasPermission(Manifest.permission.READ_CALL_LOG)) return emptyList()
        val results = mutableListOf<JsonObject>()
        try {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(
                    CallLog.Calls.CACHED_NAME,
                    CallLog.Calls.NUMBER,
                    CallLog.Calls.DATE,
                    CallLog.Calls.DURATION,
                ),
                null,
                null,
                "${CallLog.Calls.DATE} DESC",
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
                val numIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER)
                val dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE)
                val durIdx = cursor.getColumnIndex(CallLog.Calls.DURATION)
                while (cursor.moveToNext() && results.size < limit) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val num = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else ""
                    if (matchesAny(name, terms) || matchesAny(num, terms)) {
                        results.add(buildJsonObject {
                            put("name", name)
                            put("number", num)
                            put("dateMs", if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L)
                            put("durationSec", if (durIdx >= 0) cursor.getLong(durIdx) else 0L)
                        })
                    }
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return results
    }

    private fun queryNotifications(
        terms: List<String>,
        excludedApps: Set<String>,
        limit: Int,
    ): List<JsonObject> {
        return PhoneAgentNotificationListener.getNotificationHistory(
            limit = 60,
            excludedApps = excludedApps,
        ).filter { n ->
            matchesAny(n.title, terms) || matchesAny(n.text, terms) || matchesAny(n.packageName, terms)
        }.take(limit).map { n ->
            buildJsonObject {
                put("packageName", n.packageName)
                put("appLabel", n.appLabel)
                put("title", n.title)
                put("text", n.text)
                put("postTimeMs", n.postTimeMs)
            }
        }
    }

    private fun queryMediaFiles(terms: List<String>, limit: Int): List<JsonObject> {
        val results = mutableListOf<JsonObject>()
        val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Files.FileColumns.RELATIVE_PATH
        } else {
            @Suppress("DEPRECATION")
            MediaStore.MediaColumns.DATA
        }
        try {
            context.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    pathCol,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val pathIdx = cursor.getColumnIndex(pathCol)
                while (cursor.moveToNext() && results.size < limit) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val relPath = if (pathIdx >= 0) cursor.getString(pathIdx).orEmpty() else ""
                    val inDocsOrDownloads = relPath.contains("Download", ignoreCase = true) ||
                        relPath.contains("Document", ignoreCase = true)
                    if (inDocsOrDownloads && (matchesAny(name, terms) || matchesAny(relPath, terms))) {
                        results.add(buildJsonObject {
                            put("name", name)
                            put("relativePath", relPath)
                        })
                    }
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return results
    }

    private fun queryMediaImages(terms: List<String>, limit: Int): List<JsonObject> {
        val results = mutableListOf<JsonObject>()
        val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Images.Media.RELATIVE_PATH
        } else {
            @Suppress("DEPRECATION")
            MediaStore.Images.Media.DATA
        }
        try {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(
                    MediaStore.Images.Media.DISPLAY_NAME,
                    pathCol,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                val pathIdx = cursor.getColumnIndex(pathCol)
                while (cursor.moveToNext() && results.size < limit) {
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val relPath = if (pathIdx >= 0) cursor.getString(pathIdx).orEmpty() else ""
                    if (matchesAny(name, terms) || matchesAny(relPath, terms)) {
                        results.add(buildJsonObject {
                            put("name", name)
                            put("relativePath", relPath)
                        })
                    }
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return results
    }

    private fun queryMemory(terms: List<String>, limit: Int): List<JsonObject> {
        val state = memoryStore.state.value
        val results = mutableListOf<JsonObject>()
        state.notes.forEach { n ->
            if (results.size < limit && (matchesAny(n.title, terms) || matchesAny(n.content, terms))) {
                results.add(buildJsonObject {
                    put("type", "note")
                    put("title", n.title)
                    put("content", n.content)
                })
            }
        }
        state.reminders.forEach { r ->
            if (results.size < limit && (matchesAny(r.title, terms) || matchesAny(r.category, terms))) {
                results.add(buildJsonObject {
                    put("type", "reminder")
                    put("title", r.title)
                    put("category", r.category)
                })
            }
        }
        state.savedMemories.forEach { m ->
            if (results.size < limit && (matchesAny(m.fact, terms) || matchesAny(m.category, terms))) {
                results.add(buildJsonObject {
                    put("type", "saved_memory")
                    put("category", m.category)
                    put("fact", m.fact)
                })
            }
        }
        return results
    }

    private fun queryChatHistory(terms: List<String>, limit: Int): List<JsonObject> {
        val store = chatHistoryStore ?: return emptyList()
        val seen = mutableSetOf<String>()
        val results = mutableListOf<JsonObject>()
        terms.forEach { term ->
            store.searchChats(term, limit).forEach { (session, msg) ->
                val key = "${session.id}:${msg.id}"
                if (seen.add(key) && results.size < limit) {
                    results.add(buildJsonObject {
                        put("sessionTitle", session.title)
                        put("role", msg.role.name)
                        put("text", msg.text)
                    })
                }
            }
        }
        return results
    }

    private fun matchesAny(text: String, terms: List<String>): Boolean {
        if (text.isBlank()) return false
        return terms.any { term -> text.contains(term, ignoreCase = true) }
    }

    private fun UserProfileCard.toJsonObject(): JsonObject = buildJsonObject {
        put("displayName", displayName)
        put("pronunciation", pronunciation)
        put("homeAddress", homeAddress)
        put("workAddress", workAddress)
        put("schoolAddress", schoolAddress)
        put("emergencyContact", emergencyContact)
        put("relationships", buildJsonObject {
            relationships.forEach { (k, v) -> put(k, v) }
        })
    }

    data class ParsedDateTimeRange(
        val title: String,
        val startMs: Long,
        val endMs: Long,
        val recurrenceRule: String? = null,
    )

    companion object {
        private val CODE_REGEX = Regex(
            """\b(?:booking|confirmation|conf|order|flight|pnr|ref|reservation)\s*(?:code|id|#|no\.?)?\s*[:#-]?\s*([A-Z0-9-]{4,14})\b""",
            RegexOption.IGNORE_CASE,
        )
        private val FLIGHT_REGEX = Regex("""\b([A-Z]{2}\s?\d{2,4})\b""")
        private val BIRTHDAY_REGEX = Regex("""\b(birthday|bday|doğum günü)\b""", RegexOption.IGNORE_CASE)

        fun classifyGroceryAisle(item: String): String {
            val lower = item.trim().lowercase(Locale.ROOT)
            return when {
                listOf("apple", "banana", "tomato", "onion", "potato", "lettuce", "domates", "salatalık", "elma", "muz", "biber", "soğan")
                    .any { lower.contains(it) } -> "Produce"
                listOf("milk", "cheese", "yogurt", "butter", "egg", "süt", "peynir", "yoğurt", "tereyağı", "yumurta")
                    .any { lower.contains(it) } -> "Dairy & Eggs"
                listOf("bread", "bagel", "croissant", "ekmek", "simit", "poğaça")
                    .any { lower.contains(it) } -> "Bakery"
                listOf("chicken", "beef", "fish", "salmon", "tavuk", "et", "kıyma", "balık")
                    .any { lower.contains(it) } -> "Meat & Seafood"
                listOf("water", "coffee", "tea", "juice", "su", "kahve", "çay", "meyve suyu")
                    .any { lower.contains(it) } -> "Beverages"
                listOf("soap", "shampoo", "detergent", "sabun", "şampuan", "deterjan", "kağıt havlu")
                    .any { lower.contains(it) } -> "Household"
                else -> "Pantry & Other"
            }
        }

        private fun containsKeyword(text: String, keywords: List<String>): Boolean {
            return keywords.any { kw ->
                val pattern = if (kw.length <= 3) {
                    """(?:^|[^\p{L}\p{N}])${Regex.escape(kw)}(?:[^\p{L}\p{N}]|$)"""
                } else {
                    """(?:^|[^\p{L}\p{N}])${Regex.escape(kw)}"""
                }
                Regex(pattern).containsMatchIn(text)
            }
        }

        fun categorizeReminderText(title: String): String {
            val lower = title.trim().lowercase(Locale.ROOT)
            return when {
                containsKeyword(lower, listOf("buy", "milk", "grocery", "groceries", "market", "al", "ekmek", "alışveriş")) -> "shopping"
                containsKeyword(lower, listOf("pay", "bill", "invoice", "bank", "tax", "fatura", "öde")) -> "finance"
                containsKeyword(lower, listOf("doctor", "dentist", "pill", "medicine", "gym", "randevu", "ilaç")) -> "health"
                containsKeyword(lower, listOf("meeting", "email", "report", "submit", "deadline", "toplantı", "sunum")) -> "work"
                containsKeyword(lower, listOf("call", "text", "mom", "dad", "ara", "annem", "babam")) -> "people"
                else -> "general"
            }
        }

        fun extractActionItemsFromText(text: String): List<String> {
            return text.lines()
                .map { it.trim().removePrefix("-").removePrefix("*").removePrefix("•").trim() }
                .filter { line ->
                    line.length >= 4 && (
                        line.startsWith("TODO", ignoreCase = true) ||
                            line.contains("remind me", ignoreCase = true) ||
                            line.contains("need to", ignoreCase = true) ||
                            line.contains("don't forget", ignoreCase = true) ||
                            line.contains("buy ", ignoreCase = true) ||
                            line.contains("call ", ignoreCase = true) ||
                            line.contains("pay ", ignoreCase = true)
                        )
                }
                .distinct()
        }

        fun parseNaturalDateTimeRange(
            text: String,
            nowMs: Long = System.currentTimeMillis(),
        ): ParsedDateTimeRange {
            val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
            val lower = text.lowercase(Locale.ROOT)

            if (lower.contains("tomorrow") || lower.contains("yarın")) {
                cal.add(Calendar.DAY_OF_YEAR, 1)
            } else if (lower.contains("next week") || lower.contains("gelecek hafta")) {
                cal.add(Calendar.DAY_OF_YEAR, 7)
            }

            val timeMatch = Regex("""\b(\d{1,2})(?::(\d{2}))?\s*(am|pm)?\b""", RegexOption.IGNORE_CASE).find(lower)
            if (timeMatch != null) {
                var hour = timeMatch.groupValues[1].toIntOrNull() ?: 9
                val minute = timeMatch.groupValues[2].toIntOrNull() ?: 0
                val amPm = timeMatch.groupValues[3].lowercase(Locale.ROOT)
                if (amPm == "pm" && hour in 1..11) hour += 12
                if (amPm == "am" && hour == 12) hour = 0
                cal.set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
                cal.set(Calendar.MINUTE, minute.coerceIn(0, 59))
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
            } else {
                cal.set(Calendar.HOUR_OF_DAY, 9)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
            }

            val recurrence = when {
                lower.contains("every day") || lower.contains("daily") || lower.contains("her gün") -> "FREQ=DAILY"
                lower.contains("every week") || lower.contains("weekly") || lower.contains("her hafta") -> "FREQ=WEEKLY"
                lower.contains("every month") || lower.contains("monthly") || lower.contains("her ay") -> "FREQ=MONTHLY"
                else -> null
            }

            val startMs = cal.timeInMillis
            val endMs = startMs + 3_600_000L
            return ParsedDateTimeRange(
                title = text.trim(),
                startMs = startMs,
                endMs = endMs,
                recurrenceRule = recurrence,
            )
        }

        fun extractCallContextMatches(snippets: List<String>): List<String> {
            val matches = linkedSetOf<String>()
            snippets.forEach { snippet ->
                CODE_REGEX.findAll(snippet).forEach { m ->
                    matches.add(m.value.trim())
                }
                FLIGHT_REGEX.findAll(snippet).forEach { m ->
                    matches.add("Flight ${m.groupValues[1].trim()}")
                }
                if (BIRTHDAY_REGEX.containsMatchIn(snippet)) {
                    matches.add("Birthday mention")
                }
            }
            return matches.toList()
        }

        fun normalizeCleanFileName(rawName: String, datePrefix: String): String {
            val trimmed = rawName.trim()
            val dotIdx = trimmed.lastIndexOf('.')
            val base = if (dotIdx > 0) trimmed.substring(0, dotIdx) else trimmed
            val ext = if (dotIdx > 0 && dotIdx < trimmed.length - 1) {
                trimmed.substring(dotIdx + 1).lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
            } else {
                "txt"
            }
            val cleanTopic = base
                .lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
                .ifEmpty { "document" }
            return "${datePrefix}_${cleanTopic}.$ext"
        }
    }
}
