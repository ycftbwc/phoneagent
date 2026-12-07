package dev.phoneagent.app.tools

import dev.phoneagent.app.data.AssistantMemoryStore
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WritingAndSafariAiToolsTest {

    @Test
    fun localProofread_fixesSpellingDoubleSpacesRepeatedWordsAndPunctuation() {
        val (corrected, issues) = WritingAndSafariAiTools.localProofread(
            "Teh quick  brown fox fox will recieve it",
        )
        assertEquals("the quick brown fox will receive it.", corrected)
        assertTrue(issues.any { it.type == "spacing" })
        assertTrue(issues.any { it.type == "repeated_word" })
        assertTrue(issues.any { it.type == "spelling" })
        assertTrue(issues.any { it.type == "punctuation" })
    }

    @Test
    fun extractQuestionsFromText_returnsAllQuestions() {
        val questions = WritingAndSafariAiTools.extractQuestionsFromText(
            "Hey! Are we still on for 3pm? Also, can you send the deck? Thanks.",
        )
        assertEquals(
            listOf("Are we still on for 3pm?", "Also, can you send the deck?"),
            questions,
        )
    }

    @Test
    fun generateSmartRepliesOffline_returnsThreeContextualReplies() {
        val replies = WritingAndSafariAiTools.generateSmartRepliesOffline(
            text = "Can you review the PR today?",
            tone = "friendly",
            recipient = "Alex",
        )
        assertEquals(3, replies.size)
        assertTrue(replies.all { it.contains("Alex") })
    }

    @Test
    fun summarizeTextOffline_supportsParagraphKeyPointsAndTable() {
        val sample = "First sentence here. Second sentence follows. Third sentence concludes. Fourth extra sentence."
        val paragraph = WritingAndSafariAiTools.summarizeTextOffline(sample, "paragraph")
        assertTrue(paragraph.contains("First sentence here."))
        assertFalse(paragraph.contains("Fourth extra sentence."))

        val bullets = WritingAndSafariAiTools.summarizeTextOffline(sample, "key_points")
        assertTrue(bullets.lines().all { it.startsWith("• ") })

        val table = WritingAndSafariAiTools.summarizeTextOffline(sample, "table")
        assertTrue(table.contains("| # | Key Point |"))
        assertTrue(table.contains("| 1 |"))
    }

    @Test
    fun clusterLinksByTopic_groupsKnownDomainsAndOther() {
        val grouped = WritingAndSafariAiTools.clusterLinksByTopic(
            listOf(
                "https://github.com/kotlin/kotlinx.coroutines",
                "https://www.amazon.com/dp/B000123",
                "https://www.bbc.com/news/world",
                "https://example.org/misc",
            ),
        )
        assertEquals(listOf("https://github.com/kotlin/kotlinx.coroutines"), grouped["dev"])
        assertEquals(listOf("https://www.amazon.com/dp/B000123"), grouped["shopping"])
        assertEquals(listOf("https://www.bbc.com/news/world"), grouped["news"])
        assertEquals(listOf("https://example.org/misc"), grouped["other"])
    }

    @Test
    fun computeSha256Hex_isDeterministic() {
        val hash1 = WritingAndSafariAiTools.computeSha256Hex("hello world")
        val hash2 = WritingAndSafariAiTools.computeSha256Hex("hello world")
        val hash3 = WritingAndSafariAiTools.computeSha256Hex("hello world!")
        assertEquals(64, hash1.length)
        assertEquals(hash1, hash2)
        assertFalse(hash1 == hash3)
    }

    @Test
    fun buildUserscriptTemplate_containsMetadataAndDescription() {
        val script = WritingAndSafariAiTools.buildUserscriptTemplate(
            title = "Hide Ads",
            matchPattern = "https://example.com/*",
            description = "Remove banner elements",
        )
        assertTrue(script.contains("// @name         Hide Ads"))
        assertTrue(script.contains("// @match        https://example.com/*"))
        assertTrue(script.contains("// @description  Remove banner elements"))
    }

    @Test
    fun writingTools_allActionsWorkOfflineWithNullTextGenerator() = runBlocking {
        val memoryStore = AssistantMemoryStore(context = null)
        val webHelper = WebToolsHelper(OkHttpClient())
        val tools = WritingAndSafariAiTools(baseTools = null, memoryStore = memoryStore, webToolsHelper = webHelper, textGenerator = null)

        val proofread = tools.writingTools("proofread", "teh  test")
        assertTrue(proofread.ok)
        assertEquals("Native", proofread.usedBackend)

        val rewrite = tools.writingTools("rewrite", "Please send the file.", tone = "friendly", recipient = "Sam")
        assertTrue(rewrite.ok)
        assertTrue(rewrite.output["rewrittenText"]!!.jsonPrimitive.content.contains("Sam"))

        val summarize = tools.writingTools("summarize", "One. Two. Three. Four.", format = "list")
        assertTrue(summarize.ok)

        val compose = tools.writingTools("compose", "project kickoff", tone = "professional", recipient = "Team")
        assertTrue(compose.ok)
        assertTrue(compose.output["draft"]!!.jsonPrimitive.content.contains("Team"))

        val smartReply = tools.writingTools("smart_reply", "Are you free tomorrow?")
        assertTrue(smartReply.ok)
        assertEquals(3, smartReply.output["replies"]!!.jsonArray.size)

        val feedback = tools.writingTools("feedback", "Short clear sentence. Another one.")
        assertTrue(feedback.ok)
        assertEquals(5, feedback.output["wordCount"]!!.jsonPrimitive.int)

        val journal = tools.writingTools("journal_prompt", "Finished the release today")
        assertTrue(journal.ok)
        assertTrue(journal.output["prompt"]!!.jsonPrimitive.content.isNotBlank())
    }

    @Test
    fun safariAiTools_groupLinksAndUserscriptAndNotifyListWorkOffline() = runBlocking {
        val memoryStore = AssistantMemoryStore(context = null)
        val webHelper = WebToolsHelper(OkHttpClient())
        val tools = WritingAndSafariAiTools(baseTools = null, memoryStore = memoryStore, webToolsHelper = webHelper, textGenerator = null)

        val grouped = tools.safariAiTools(
            action = "group_links",
            linksCsv = "https://github.com/a/b, https://arxiv.org/abs/1234",
        )
        assertTrue(grouped.ok)
        assertEquals(2, grouped.output["totalLinks"]!!.jsonPrimitive.int)
        assertTrue(grouped.output["groups"]!!.jsonObject.containsKey("dev"))
        assertTrue(grouped.output["groups"]!!.jsonObject.containsKey("research"))

        val scriptResult = tools.safariAiTools(
            action = "describe_userscript",
            url = "https://news.ycombinator.com/*",
            title = "HN Helper",
            description = "Highlight top stories",
        )
        assertTrue(scriptResult.ok)
        assertTrue(scriptResult.output["script"]!!.jsonPrimitive.content.contains("HN Helper"))

        val listResult = tools.safariAiTools(action = "notify_list")
        assertTrue(listResult.ok)
        assertEquals(0, listResult.output["count"]!!.jsonPrimitive.int)
    }
}
