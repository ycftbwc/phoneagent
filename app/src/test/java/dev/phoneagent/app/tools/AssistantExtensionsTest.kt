package dev.phoneagent.app.tools

import dev.phoneagent.app.data.AssistantMemorySnapshot
import dev.phoneagent.app.data.AssistantMemoryStore
import dev.phoneagent.app.data.ChatHistoryStore
import dev.phoneagent.app.data.SavedChatMessage
import dev.phoneagent.app.gemini.ChatRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantExtensionsTest {
    @Test
    fun `memory store manages notes reminders routines saved info gems schedules and canvas`() {
        val store = AssistantMemoryStore(context = null)

        val defaultRoutines = store.listRoutines()
        assertEquals(AssistantMemorySnapshot.defaultRoutines().size, defaultRoutines.size)
        assertNotNull(store.findRoutine("Morning Briefing"))

        val note = store.addOrUpdateNote("Groceries", "Milk and coffee", "shopping")
        assertEquals(1, store.listNotes(listName = "shopping").size)
        assertTrue(store.listNotes(query = "coffee").isNotEmpty())
        assertTrue(store.deleteNote(note.id))
        assertTrue(store.listNotes().isEmpty())

        val rem = store.addReminder("Pay bill", System.currentTimeMillis() + 60_000L)
        assertEquals(1, store.listReminders().size)
        assertTrue(store.completeReminder(rem.id))
        assertTrue(store.listReminders(includeCompleted = false).isEmpty())
        assertEquals(1, store.listReminders(includeCompleted = true).size)

        store.saveRoutine("Night Wind Down", "Set ringer to vibrate and lower brightness")
        assertNotNull(store.findRoutine("night wind"))
        assertTrue(store.deleteRoutine("Night Wind Down"))
        assertNull(store.findRoutine("Night Wind Down"))

        val mem = store.addSavedMemory("Prefer metric units", "preference")
        assertTrue(store.savedMemoryPromptBlock().contains("Prefer metric units"))
        assertTrue(store.deleteSavedMemory(mem.id))
        assertTrue(store.listSavedMemories().isEmpty())

        val customGem = store.saveCustomGem("SysAdmin", "Linux helper", "Use concise CLI diagnostics.")
        assertEquals(customGem.id, store.activeGem().id)
        assertFalse(store.deleteGem("coding"))
        assertTrue(store.deleteGem(customGem.id))
        assertEquals("default", store.activeGem().id)

        val sched = store.saveScheduledAction("Morning Brief", "Summarize weather and news", "daily")
        assertEquals(1, store.listScheduledActions().size)
        assertFalse(store.toggleScheduledAction(sched.id, false)!!.enabled)
        assertTrue(store.deleteScheduledAction(sched.id))

        val doc = store.saveCanvasDoc("Launch Checklist", "markdown", "# Step 1")
        assertEquals(1, store.state.value.canvasDocs.size)
        assertTrue(store.deleteCanvasDoc(doc.id))
    }

    @Test
    fun `chat history store saves selects searches and deletes sessions`() {
        val chatStore = ChatHistoryStore(context = null)
        val s1 = chatStore.createNewSession("Commute", "chat")
        chatStore.saveActiveMessages(
            listOf(
                SavedChatMessage(role = ChatRole.USER, text = "Check tram delay"),
                SavedChatMessage(role = ChatRole.ASSISTANT, text = "Tram T1 is running on time"),
            )
        )
        val s2 = chatStore.createNewSession("Coding", "voice")
        chatStore.saveActiveMessages(
            listOf(SavedChatMessage(role = ChatRole.USER, text = "Fix Kotlin coroutine bug"))
        )
        val hits = chatStore.searchChats("tram")
        assertEquals(2, hits.size)
        assertTrue(hits.all { it.first.id == s1.id })
        assertTrue(chatStore.deleteSession(s2.id))
    }

    @Test
    fun `web url validator blocks private local metadata and non http urls`() {
        assertNull(WebToolsHelper.validatePublicHttpUrl("https://8.8.8.8/dns-query"))
        assertNotNull(WebToolsHelper.validatePublicHttpUrl("http://localhost:8080/"))
        assertNotNull(WebToolsHelper.validatePublicHttpUrl("http://127.0.0.1/admin"))
        assertNotNull(WebToolsHelper.validatePublicHttpUrl("http://169.254.169.254/latest/meta-data"))
        assertNotNull(WebToolsHelper.validatePublicHttpUrl("http://10.0.0.1/status"))
        assertNotNull(WebToolsHelper.validatePublicHttpUrl("file:///etc/passwd"))
        assertNotNull(WebToolsHelper.validatePublicHttpUrl("https://user:pass@8.8.8.8/"))
        assertFalse(WebToolsHelper.validatePublicHttpUrl("not a url").isNullOrBlank())
    }

    @Test
    fun `free web parsers decode ddg urls html results and google news rss`() {
        val unwrapped = WebToolsHelper.decodeDuckDuckGoUrl("//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.org%2Fnews&rut=abc")
        assertEquals("https://example.org/news", unwrapped)

        val html = """
            <div class="result">
              <a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fkotlinlang.org%2F">Kotlin Docs &amp; Guide</a>
              <a class="result__snippet">Official Kotlin documentation &amp; API reference.</a>
            </div>
        """.trimIndent()
        val parsed = WebToolsHelper.parseDuckDuckGoHtml(html)
        assertEquals(1, parsed.size)
        assertEquals("https://kotlinlang.org/", parsed[0].url)
        assertEquals("Kotlin Docs & Guide", parsed[0].title)
        assertEquals("Official Kotlin documentation & API reference.", parsed[0].snippet)

        val rss = """
            <rss><channel>
              <item>
                <title>Android 16 Update - TechWire</title>
                <link>https://example.org/a16</link>
                <pubDate>Thu, 05 Dec 2026 10:00:00 GMT</pubDate>
                <source>TechWire</source>
              </item>
            </channel></rss>
        """.trimIndent()
        val items = WebToolsHelper.parseRssItems(rss)
        assertEquals(1, items.size)
        assertEquals("TechWire", items[0].source)
        assertTrue(WebToolsHelper.buildGoogleNewsRssUrl("tech").contains("/topic/TECHNOLOGY"))
    }

    @Test
    fun `local math evaluator unit converter random utility and activity class normalizer work`() {
        assertEquals(20.0, LocalUtilitiesHelper.evaluateMath("(2 + 3) * sqrt(16)").getOrThrow(), 1e-6)
        assertTrue(LocalUtilitiesHelper.evaluateMath("1 / 0").isFailure)

        assertEquals(6.21371, LocalUtilitiesHelper.convertUnit(10.0, "km", "miles").getOrThrow(), 1e-3)
        assertEquals(212.0, LocalUtilitiesHelper.convertUnit(100.0, "C", "F").getOrThrow(), 1e-4)
        assertEquals(2048.0, LocalUtilitiesHelper.convertUnit(2.0, "gb", "mb").getOrThrow(), 1e-3)
        assertTrue(LocalUtilitiesHelper.convertUnit(5.0, "kg", "km").isFailure)

        assertTrue(LocalUtilitiesHelper.randomUtility("coin", count = 3).ok)
        assertTrue(LocalUtilitiesHelper.randomUtility("dice", count = 2, sides = 6).ok)
        assertTrue(LocalUtilitiesHelper.randomUtility("pick", choices = listOf("A", "B")).ok)

        assertEquals(
            "com.android.settings.Settings\$WifiSettingsActivity",
            AndroidSystemExtraTools.normalizeComponentClassName("com.android.settings", ".Settings\$WifiSettingsActivity"),
        )
        assertEquals(
            "com.example.MainActivity",
            AndroidSystemExtraTools.normalizeComponentClassName("com.example", "com.example/.MainActivity"),
        )
    }
}
