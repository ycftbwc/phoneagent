package dev.phoneagent.app.tools

import dev.phoneagent.app.data.AssistantMemoryStore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

class WritingAndSafariAiTools(
    private val baseTools: AssistantTools? = null,
    private val memoryStore: AssistantMemoryStore,
    private val webToolsHelper: WebToolsHelper,
    private val textGenerator: (suspend (String) -> String?)? = null,
) {
    private fun fail(message: String): ToolExecutionResult =
        baseTools?.failureResult(message) ?: ToolExecutionResult(
            ok = false,
            output = buildJsonObject { put("error", message) },
            displaySummary = message,
            usedBackend = "Native",
        )
    suspend fun writingTools(
        action: String,
        text: String,
        tone: String? = null,
        customPrompt: String? = null,
        format: String? = null,
        recipient: String? = null,
    ): ToolExecutionResult {
        val normalizedAction = action.trim().lowercase(Locale.US)
        val trimmedText = text.trim()

        if (normalizedAction != "compose" && normalizedAction != "journal_prompt" && trimmedText.isBlank()) {
            return fail("Text cannot be blank for action '$normalizedAction'.")
        }

        return when (normalizedAction) {
            "proofread" -> handleProofread(trimmedText)
            "rewrite" -> handleRewrite(trimmedText, tone, customPrompt, recipient)
            "summarize" -> handleSummarize(trimmedText, format)
            "compose" -> handleCompose(trimmedText, tone, customPrompt, recipient)
            "smart_reply" -> handleSmartReply(trimmedText, tone, recipient)
            "feedback" -> handleFeedback(trimmedText)
            "journal_prompt" -> handleJournalPrompt(trimmedText)
            else -> fail(
                "Unsupported writingTools action '$action'. Supported: proofread, rewrite, summarize, compose, smart_reply, feedback, journal_prompt.",
            )
        }
    }

    suspend fun safariAiTools(
        action: String,
        url: String? = null,
        title: String? = null,
        keyword: String? = null,
        description: String? = null,
        linksCsv: String? = null,
    ): ToolExecutionResult {
        return when (action.trim().lowercase(Locale.US)) {
            "summarize_page" -> handleSummarizePage(url)
            "group_links" -> handleGroupLinks(linksCsv)
            "notify_add" -> handleNotifyAdd(url, title, keyword)
            "notify_list" -> handleNotifyList()
            "notify_check" -> handleNotifyCheck()
            "notify_remove" -> handleNotifyRemove(url, title, keyword)
            "describe_userscript" -> handleDescribeUserscript(url, title, description)
            else -> fail(
                "Unsupported safariAiTools action '$action'. Supported: summarize_page, group_links, notify_add, notify_list, notify_check, notify_remove, describe_userscript.",
            )
        }
    }

    private suspend fun handleProofread(text: String): ToolExecutionResult {
        val (offlineText, issues) = localProofread(text)
        val aiPolished = textGenerator?.invoke(
            "Proofread and fix grammar, spelling, punctuation, and clarity while preserving meaning. Return only the corrected text:\n\n$text",
        )?.trim()?.takeIf { it.isNotBlank() }

        val finalText = aiPolished ?: offlineText
        val backend = if (aiPolished != null) "AI+Native" else "Native"

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("action", "proofread")
                put("originalText", text)
                put("correctedText", finalText)
                put("issueCount", issues.size)
                put(
                    "issues",
                    buildJsonArray {
                        issues.forEach { issue -> add(issue.toJson()) }
                    },
                )
            },
            displaySummary = if (issues.isEmpty() && finalText == text) {
                "Proofread complete: no obvious issues found."
            } else {
                "Proofread complete: ${issues.size} issue(s) detected."
            },
            usedBackend = backend,
        )
    }

    private suspend fun handleRewrite(
        text: String,
        tone: String?,
        customPrompt: String?,
        recipient: String?,
    ): ToolExecutionResult {
        val normalizedTone = tone?.trim()?.lowercase(Locale.US).orEmpty().ifBlank { "professional" }
        val aiRewritten = textGenerator?.invoke(
            buildString {
                append("Rewrite the following text")
                append(" in a $normalizedTone tone")
                if (!recipient.isNullOrBlank()) append(" for recipient '$recipient'")
                if (!customPrompt.isNullOrBlank()) append(". Custom instruction: $customPrompt")
                append(". Return only the rewritten text:\n\n$text")
            },
        )?.trim()?.takeIf { it.isNotBlank() }

        val offlineRewritten = rewriteOffline(text, normalizedTone, customPrompt, recipient)
        val finalText = aiRewritten ?: offlineRewritten
        val backend = if (aiRewritten != null) "AI+Native" else "Native"

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("action", "rewrite")
                put("tone", normalizedTone)
                put("rewrittenText", finalText)
                if (!recipient.isNullOrBlank()) put("recipient", recipient)
                if (!customPrompt.isNullOrBlank()) put("customPrompt", customPrompt)
            },
            displaySummary = "Rewrote text in $normalizedTone tone.",
            usedBackend = backend,
        )
    }

    private suspend fun handleSummarize(text: String, format: String?): ToolExecutionResult {
        val normalizedFormat = format?.trim()?.lowercase(Locale.US).orEmpty().ifBlank { "paragraph" }
        val aiSummary = textGenerator?.invoke(
            "Summarize the following text in '$normalizedFormat' format:\n\n$text",
        )?.trim()?.takeIf { it.isNotBlank() }

        val offlineSummary = summarizeTextOffline(text, normalizedFormat)
        val finalSummary = aiSummary ?: offlineSummary
        val backend = if (aiSummary != null) "AI+Native" else "Native"

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("action", "summarize")
                put("format", normalizedFormat)
                put("summary", finalSummary)
                put("wordCount", countWords(text))
            },
            displaySummary = "Summarized text ($normalizedFormat).",
            usedBackend = backend,
        )
    }

    private suspend fun handleCompose(
        promptOrSeed: String,
        tone: String?,
        customPrompt: String?,
        recipient: String?,
    ): ToolExecutionResult {
        val topic = listOfNotNull(
            promptOrSeed.takeIf { it.isNotBlank() },
            customPrompt?.takeIf { it.isNotBlank() },
        ).joinToString(" — ").ifBlank { "a quick update" }
        val normalizedTone = tone?.trim()?.lowercase(Locale.US).orEmpty().ifBlank { "professional" }

        val aiDraft = textGenerator?.invoke(
            buildString {
                append("Compose a $normalizedTone message")
                if (!recipient.isNullOrBlank()) append(" to $recipient")
                append(" about: $topic")
            },
        )?.trim()?.takeIf { it.isNotBlank() }

        val offlineDraft = buildString {
            val greeting = when (normalizedTone) {
                "friendly", "casual" -> if (!recipient.isNullOrBlank()) "Hey $recipient," else "Hey there,"
                else -> if (!recipient.isNullOrBlank()) "Hi $recipient," else "Hello,"
            }
            appendLine(greeting)
            appendLine()
            appendLine("I'm writing regarding $topic.")
            appendLine("Please let me know your thoughts or if you need any additional details.")
            appendLine()
            append(if (normalizedTone == "casual") "Thanks!" else "Best regards,")
        }

        val finalDraft = aiDraft ?: offlineDraft
        val backend = if (aiDraft != null) "AI+Native" else "Native"

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("action", "compose")
                put("tone", normalizedTone)
                put("draft", finalDraft)
            },
            displaySummary = "Composed $normalizedTone draft.",
            usedBackend = backend,
        )
    }

    private suspend fun handleSmartReply(
        text: String,
        tone: String?,
        recipient: String?,
    ): ToolExecutionResult {
        val questions = extractQuestionsFromText(text)
        val offlineReplies = generateSmartRepliesOffline(text, tone, recipient)

        val aiRepliesRaw = textGenerator?.invoke(
            "Generate 3 concise contextual reply options (separated by '---') for this message:\n\n$text",
        )?.trim()?.takeIf { it.isNotBlank() }

        val replies = if (aiRepliesRaw != null) {
            aiRepliesRaw.split("---").map { it.trim() }.filter { it.isNotBlank() }.take(3)
                .ifEmpty { offlineReplies }
        } else {
            offlineReplies
        }
        val backend = if (aiRepliesRaw != null) "AI+Native" else "Native"

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("action", "smart_reply")
                put(
                    "identifiedQuestions",
                    buildJsonArray { questions.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } },
                )
                put(
                    "replies",
                    buildJsonArray { replies.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } },
                )
            },
            displaySummary = "Generated ${replies.size} smart reply option(s).",
            usedBackend = backend,
        )
    }

    private suspend fun handleFeedback(text: String): ToolExecutionResult {
        val words = countWords(text)
        val sentences = splitSentences(text).size.coerceAtLeast(1)
        val avgWordsPerSentence = (words.toDouble() / sentences.toDouble())
        val readability = when {
            avgWordsPerSentence <= 12.0 -> "Easy to read"
            avgWordsPerSentence <= 20.0 -> "Clear and balanced"
            else -> "Dense — consider splitting long sentences"
        }

        val tips = mutableListOf<String>()
        if (avgWordsPerSentence > 20.0) {
            tips += "Break up sentences averaging ${avgWordsPerSentence.roundToInt()} words for better flow."
        }
        if (text.contains("  ")) {
            tips += "Remove extra double spaces."
        }
        if (words < 15) {
            tips += "Consider adding a bit more context if this is for an unfamiliar reader."
        }
        if (tips.isEmpty()) {
            tips += "Tone and pacing look solid."
        }

        val aiFeedback = textGenerator?.invoke(
            "Give brief, constructive writing feedback ('How does this sound?') on clarity, tone, and structure:\n\n$text",
        )?.trim()?.takeIf { it.isNotBlank() }

        val backend = if (aiFeedback != null) "AI+Native" else "Native"

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("action", "feedback")
                put("wordCount", words)
                put("sentenceCount", sentences)
                put("avgWordsPerSentence", (avgWordsPerSentence * 10.0).roundToInt() / 10.0)
                put("readability", readability)
                put(
                    "tips",
                    buildJsonArray { tips.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } },
                )
                if (aiFeedback != null) put("aiCritique", aiFeedback)
            },
            displaySummary = "Feedback: $readability ($words words, $sentences sentences).",
            usedBackend = backend,
        )
    }

    private suspend fun handleJournalPrompt(text: String): ToolExecutionResult {
        val recentNotes = memoryStore.listNotes().take(3).map { it.title }
        val savedMemories = memoryStore.listSavedMemories().take(3).map { it.content }

        val offlinePrompt = buildString {
            append("Reflection prompt: ")
            if (text.isNotBlank()) {
                append("What stands out most to you about \"$text\", and what small step can you take tomorrow?")
            } else if (recentNotes.isNotEmpty()) {
                append("Looking at your recent note \"${recentNotes.first()}\", what progress or feeling do you want to capture today?")
            } else {
                append("What is one win from today, one challenge you navigated, and one thing you're grateful for?")
            }
        }

        val aiPrompt = textGenerator?.invoke(
            buildString {
                appendLine("Create a thoughtful, concise journal reflection prompt.")
                if (text.isNotBlank()) appendLine("Context: $text")
                if (recentNotes.isNotEmpty()) appendLine("Recent notes: ${recentNotes.joinToString(", ")}")
                if (savedMemories.isNotEmpty()) appendLine("Memories: ${savedMemories.joinToString(", ")}")
            },
        )?.trim()?.takeIf { it.isNotBlank() }

        val finalPrompt = aiPrompt ?: offlinePrompt
        val backend = if (aiPrompt != null) "AI+Native" else "Native"

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("action", "journal_prompt")
                put("prompt", finalPrompt)
                put("contextNotesUsed", recentNotes.size)
                put("contextMemoriesUsed", savedMemories.size)
            },
            displaySummary = finalPrompt,
            usedBackend = backend,
        )
    }

    private suspend fun handleSummarizePage(url: String?): ToolExecutionResult {
        val rawUrl = url?.trim().orEmpty()
        if (rawUrl.isBlank()) return fail("URL is required for summarize_page.")

        val pageResult = webToolsHelper.readWebpage(rawUrl)
        if (!pageResult.ok) return pageResult

        val content = pageResult.output["content"]?.jsonPrimitive?.contentOrNull
            ?: pageResult.output["text"]?.jsonPrimitive?.contentOrNull
            ?: pageResult.displaySummary
        val pageTitle = pageResult.output["title"]?.jsonPrimitive?.contentOrNull ?: rawUrl

        val words = countWords(content)
        val readingTimeMinutes = max(1, (words / 200.0).roundToInt())
        val offlineSummary = summarizeTextOffline(content, "key_points")

        val aiPolish = textGenerator?.invoke(
            "Summarize this webpage titled '$pageTitle' in 3-5 concise bullet points:\n\n${content.take(4000)}",
        )?.trim()?.takeIf { it.isNotBlank() }

        val finalSummary = aiPolish ?: offlineSummary
        val backend = if (aiPolish != null) "AI+Native" else "Native"

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("action", "summarize_page")
                put("url", rawUrl)
                put("title", pageTitle)
                put("wordCount", words)
                put("readingTimeMinutes", readingTimeMinutes)
                put("summary", finalSummary)
            },
            displaySummary = "Summarized '$pageTitle' (~$readingTimeMinutes min read).",
            usedBackend = backend,
        )
    }

    private fun handleGroupLinks(linksCsv: String?): ToolExecutionResult {
        val raw = linksCsv?.trim().orEmpty()
        if (raw.isBlank()) return fail("linksCsv is required for group_links.")

        val entries = raw.split(",", "\n", ";")
            .map { it.trim() }
            .filter { it.isNotBlank() }
        val grouped = clusterLinksByTopic(entries)

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("action", "group_links")
                put("totalLinks", entries.size)
                put(
                    "groups",
                    buildJsonObject {
                        grouped.forEach { (topic, items) ->
                            put(
                                topic,
                                buildJsonArray {
                                    items.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                                },
                            )
                        }
                    },
                )
            },
            displaySummary = "Grouped ${entries.size} link(s) into ${grouped.size} topic(s).",
            usedBackend = "Native",
        )
    }

    private suspend fun handleNotifyAdd(url: String?, title: String?, keyword: String?): ToolExecutionResult {
        val rawUrl = url?.trim().orEmpty()
        val validatedUrl = WebToolsHelper.validatePublicHttpUrl(rawUrl)
            ?: return fail("Invalid or non-public HTTP/HTTPS URL: '$rawUrl'.")

        val pageResult = webToolsHelper.readWebpage(validatedUrl)
        val snippet = if (pageResult.ok) {
            (pageResult.output["content"]?.jsonPrimitive?.contentOrNull
                ?: pageResult.output["text"]?.jsonPrimitive?.contentOrNull
                ?: pageResult.displaySummary).take(240)
        } else {
            ""
        }
        val hash = computeSha256Hex(snippet)
        val monitorTitle = title?.trim()?.takeIf { it.isNotBlank() } ?: validatedUrl
        val saved = memoryStore.saveWebMonitor(
            title = monitorTitle,
            url = validatedUrl,
            keyword = keyword?.trim().orEmpty(),
            lastHash = hash,
            lastSnippet = snippet,
        )

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("action", "notify_add")
                put("id", saved.id)
                put("title", saved.title)
                put("url", saved.url)
                put("keyword", saved.keyword)
                put("lastHash", saved.lastHash)
            },
            displaySummary = "Added web monitor for '${saved.title}'.",
            usedBackend = "Native",
        )
    }

    private fun handleNotifyList(): ToolExecutionResult {
        val monitors = memoryStore.listWebMonitors()
        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("action", "notify_list")
                put("count", monitors.size)
                put(
                    "monitors",
                    buildJsonArray {
                        monitors.forEach { item ->
                            add(
                                buildJsonObject {
                                    put("id", item.id)
                                    put("title", item.title)
                                    put("url", item.url)
                                    put("keyword", item.keyword)
                                    put("enabled", item.enabled)
                                    put("lastHash", item.lastHash)
                                },
                            )
                        }
                    },
                )
            },
            displaySummary = "Found ${monitors.size} web monitor(s).",
            usedBackend = "Native",
        )
    }

    private suspend fun handleNotifyCheck(): ToolExecutionResult {
        val monitors = memoryStore.listWebMonitors().filter { it.enabled }
        val results = mutableListOf<JsonObject>()
        var changedCount = 0

        for (monitor in monitors) {
            val pageResult = webToolsHelper.readWebpage(monitor.url)
            if (!pageResult.ok) {
                results += buildJsonObject {
                    put("id", monitor.id)
                    put("url", monitor.url)
                    put("ok", false)
                    put("changed", false)
                }
                continue
            }

            val content = pageResult.output["content"]?.jsonPrimitive?.contentOrNull
                ?: pageResult.output["text"]?.jsonPrimitive?.contentOrNull
                ?: pageResult.displaySummary
            val newSnippet = content.take(240)
            val newHash = computeSha256Hex(newSnippet)
            val keywordMatched = monitor.keyword.isBlank() ||
                content.contains(monitor.keyword, ignoreCase = true)
            val changed = newHash != monitor.lastHash && keywordMatched

            if (changed) changedCount++
            memoryStore.updateWebMonitorState(
                id = monitor.id,
                newHash = newHash,
                newSnippet = newSnippet,
                changed = changed,
            )

            results += buildJsonObject {
                put("id", monitor.id)
                put("title", monitor.title)
                put("url", monitor.url)
                put("ok", true)
                put("changed", changed)
                put("keywordMatched", keywordMatched)
            }
        }

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("action", "notify_check")
                put("checkedCount", monitors.size)
                put("changedCount", changedCount)
                put("results", JsonArray(results))
            },
            displaySummary = "Checked ${monitors.size} monitor(s); $changedCount changed.",
            usedBackend = "Native",
        )
    }

    private fun handleNotifyRemove(url: String?, title: String?, keyword: String?): ToolExecutionResult {
        val target = listOfNotNull(url, title, keyword)
            .map { it.trim() }
            .firstOrNull { it.isNotBlank() }
            ?: return fail("Provide url, title, or id to remove a web monitor.")

        val removed = memoryStore.deleteWebMonitor(target)
        return ToolExecutionResult(
            ok = removed,
            output = buildJsonObject {
                put("action", "notify_remove")
                put("target", target)
                put("removed", removed)
            },
            displaySummary = if (removed) "Removed web monitor '$target'." else "No web monitor matched '$target'.",
            usedBackend = "Native",
        )
    }

    private fun handleDescribeUserscript(url: String?, title: String?, description: String?): ToolExecutionResult {
        val desc = description?.trim().orEmpty()
        if (desc.isBlank()) return fail("description is required for describe_userscript.")

        val scriptTitle = title?.trim()?.takeIf { it.isNotBlank() } ?: "Custom Userscript"
        val matchPattern = url?.trim()?.takeIf { it.isNotBlank() } ?: "*://*/*"
        val script = buildUserscriptTemplate(scriptTitle, matchPattern, desc)
        val savedDoc = memoryStore.saveCanvasDoc(
            title = scriptTitle,
            format = "code",
            content = script,
        )

        return ToolExecutionResult(
            ok = true,
            output = buildJsonObject {
                put("action", "describe_userscript")
                put("docId", savedDoc.id)
                put("title", savedDoc.title)
                put("match", matchPattern)
                put("script", script)
            },
            displaySummary = "Generated userscript '${savedDoc.title}' and saved to Canvas.",
            usedBackend = "Native",
        )
    }

    data class ProofreadIssue(
        val type: String,
        val original: String,
        val suggestion: String,
        val explanation: String,
    ) {
        fun toJson(): JsonObject = buildJsonObject {
            put("type", type)
            put("original", original)
            put("suggestion", suggestion)
            put("explanation", explanation)
        }
    }

    companion object {
        private val COMMON_TYPOS = mapOf(
            "teh" to "the",
            "recieve" to "receive",
            "seperate" to "separate",
            "definately" to "definitely",
            "occured" to "occurred",
            "untill" to "until",
            "thier" to "their",
            "wierd" to "weird",
        )

        fun localProofread(text: String): Pair<String, List<ProofreadIssue>> {
            val issues = mutableListOf<ProofreadIssue>()
            var updated = text

            if (updated.contains("  ")) {
                issues += ProofreadIssue(
                    type = "spacing",
                    original = "  ",
                    suggestion = " ",
                    explanation = "Collapsed multiple consecutive spaces into a single space.",
                )
                updated = updated.replace(Regex(" {2,}"), " ")
            }

            val repeatedWordRegex = Regex("\\b([A-Za-z]+)\\s+\\1\\b", RegexOption.IGNORE_CASE)
            repeatedWordRegex.findAll(updated).forEach { match ->
                issues += ProofreadIssue(
                    type = "repeated_word",
                    original = match.value,
                    suggestion = match.groupValues[1],
                    explanation = "Removed repeated word '${match.groupValues[1]}'.",
                )
            }
            updated = updated.replace(repeatedWordRegex, "$1")

            COMMON_TYPOS.forEach { (typo, fix) ->
                val regex = Regex("\\b$typo\\b", RegexOption.IGNORE_CASE)
                if (regex.containsMatchIn(updated)) {
                    issues += ProofreadIssue(
                        type = "spelling",
                        original = typo,
                        suggestion = fix,
                        explanation = "Replaced common misspelling '$typo' with '$fix'.",
                    )
                    updated = updated.replace(regex, fix)
                }
            }

            val trimmedEnd = updated.trim()
            if (trimmedEnd.isNotEmpty() && trimmedEnd.last() !in setOf('.', '!', '?', ':', ';')) {
                issues += ProofreadIssue(
                    type = "punctuation",
                    original = trimmedEnd.takeLast(1),
                    suggestion = "${trimmedEnd.last()}.",
                    explanation = "Added ending punctuation.",
                )
                updated = "$trimmedEnd."
            }

            return updated to issues
        }

        fun extractQuestionsFromText(text: String): List<String> {
            if (text.isBlank()) return emptyList()
            return Regex("[^.!?\\n]+\\?")
                .findAll(text)
                .map { it.value.trim() }
                .filter { it.isNotBlank() }
                .toList()
        }

        fun generateSmartRepliesOffline(
            text: String,
            tone: String? = null,
            recipient: String? = null,
        ): List<String> {
            val questions = extractQuestionsFromText(text)
            val prefix = if (!recipient.isNullOrBlank()) "Hi $recipient, " else ""
            val isCasual = tone?.equals("casual", ignoreCase = true) == true ||
                tone?.equals("friendly", ignoreCase = true) == true

            return if (questions.isNotEmpty()) {
                listOf(
                    "${prefix}Yes, that works for me. Let's go ahead!",
                    "${prefix}Thanks for asking—let me double-check and get back to you shortly.",
                    if (isCasual) "${prefix}Can we circle back on this tomorrow?" else "${prefix}Could we revisit this tomorrow? I'll follow up with details.",
                )
            } else {
                listOf(
                    if (isCasual) "${prefix}Got it, thanks for the update!" else "${prefix}Thank you for the update. Noted.",
                    "${prefix}Sounds good—appreciate you sharing this.",
                    "${prefix}Thanks! Let me know if you need anything from my side.",
                )
            }
        }

        fun summarizeTextOffline(text: String, format: String = "paragraph"): String {
            val sentences = splitSentences(text)
            if (sentences.isEmpty()) return text.trim()

            val selected = sentences.take(3)
            return when (format.lowercase(Locale.US)) {
                "key_points", "list" -> selected.joinToString("\n") { "• $it" }
                "table" -> buildString {
                    appendLine("| # | Key Point |")
                    appendLine("|---|---|")
                    selected.forEachIndexed { idx, s ->
                        appendLine("| ${idx + 1} | ${s.replace("|", "\\|")} |")
                    }
                }.trim()
                else -> selected.joinToString(" ")
            }
        }

        fun clusterLinksByTopic(links: List<String>): Map<String, List<String>> {
            val buckets = linkedMapOf<String, MutableList<String>>()
            for (link in links) {
                val lower = link.lowercase(Locale.US)
                val topic = when {
                    listOf("github.com", "gitlab.com", "stackoverflow.com", "kotlin", "dev", "docs.").any { lower.contains(it) } -> "dev"
                    listOf("amazon.", "ebay.", "shop", "store", "cart", "product").any { lower.contains(it) } -> "shopping"
                    listOf("airbnb.", "booking.", "flight", "hotel", "travel", "trip").any { lower.contains(it) } -> "travel"
                    listOf("news", "bbc.", "cnn.", "nytimes.", "reuters.", "apnews.").any { lower.contains(it) } -> "news"
                    listOf("bank", "finance", "invest", "stock", "crypto", "irs.").any { lower.contains(it) } -> "finance"
                    listOf("youtube.", "netflix.", "spotify.", "twitch.", "movie", "music").any { lower.contains(it) } -> "entertainment"
                    listOf("arxiv.", "scholar.", "wikipedia.", "edu", "research", "paper").any { lower.contains(it) } -> "research"
                    else -> "other"
                }
                buckets.getOrPut(topic) { mutableListOf() }.add(link)
            }
            return buckets
        }

        fun computeSha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun buildUserscriptTemplate(title: String, matchPattern: String, description: String): String {
            val safeTitle = title.replace("\n", " ").trim()
            val safeMatch = matchPattern.replace("\n", " ").trim()
            val safeDesc = description.replace("\n", " ").trim()
            return """
                // ==UserScript==
                // @name         $safeTitle
                // @namespace    https://phoneagent.dev/userscripts
                // @version      1.0.0
                // @description  $safeDesc
                // @match        $safeMatch
                // @grant        none
                // ==/UserScript==

                (function() {
                    'use strict';
                    // Goal: $safeDesc
                    console.log('[PhoneAgent Userscript] Loaded:', '$safeTitle');
                })();
            """.trimIndent()
        }

        private fun rewriteOffline(
            text: String,
            tone: String,
            customPrompt: String?,
            recipient: String?,
        ): String {
            val clean = text.trim()
            return when (tone) {
                "friendly" -> {
                    val prefix = if (!recipient.isNullOrBlank()) "Hi $recipient! " else "Hi there! "
                    "$prefix$clean Hope you're having a great day!"
                }
                "casual" -> {
                    val prefix = if (!recipient.isNullOrBlank()) "Hey $recipient, " else "Hey, "
                    "$prefix$clean"
                }
                "concise" -> summarizeTextOffline(clean, "paragraph")
                "recipient_match" -> {
                    val prefix = if (!recipient.isNullOrBlank()) "Dear $recipient,\n\n" else ""
                    "$prefix$clean"
                }
                "describe_change" -> {
                    if (!customPrompt.isNullOrBlank()) {
                        "$clean\n\n[Applied note: $customPrompt]"
                    } else {
                        clean
                    }
                }
                else -> {
                    val prefix = if (!recipient.isNullOrBlank()) "Hello $recipient,\n\n" else ""
                    "$prefix$clean"
                }
            }
        }

        private fun splitSentences(text: String): List<String> =
            text.split(Regex("(?<=[.!?])\\s+"))
                .map { it.trim() }
                .filter { it.isNotBlank() }

        private fun countWords(text: String): Int =
            text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
    }
}
