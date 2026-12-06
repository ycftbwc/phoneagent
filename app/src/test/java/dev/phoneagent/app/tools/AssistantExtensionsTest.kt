package dev.phoneagent.app.tools

import dev.phoneagent.app.data.AssistantMemorySnapshot
import dev.phoneagent.app.data.AssistantMemoryStore
import dev.phoneagent.app.data.ChatHistoryStore
import dev.phoneagent.app.data.SavedChatMessage
import dev.phoneagent.app.gemini.ChatRole
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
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

    @Test
    fun `mapNormalizedToPx maps corners center clamping and orientation accurately`() {
        // Portrait 1080x2400 (maxW = 1079, maxH = 2399)
        assertEquals(0 to 0, AssistantTools.mapNormalizedToPx(0f, 0f, 1080, 2400))
        assertEquals(540 to 1200, AssistantTools.mapNormalizedToPx(500f, 500f, 1080, 2400))
        assertEquals(1079 to 2399, AssistantTools.mapNormalizedToPx(1000f, 1000f, 1080, 2400))
        assertEquals(0 to 0, AssistantTools.mapNormalizedToPx(-25f, -25f, 1080, 2400))
        assertEquals(1079 to 2399, AssistantTools.mapNormalizedToPx(1250f, 1250f, 1080, 2400))

        // Landscape 2400x1080 (maxW = 2399, maxH = 1079)
        assertEquals(0 to 0, AssistantTools.mapNormalizedToPx(0f, 0f, 2400, 1080))
        assertEquals(1200 to 540, AssistantTools.mapNormalizedToPx(500f, 500f, 2400, 1080))
        assertEquals(2399 to 1079, AssistantTools.mapNormalizedToPx(1000f, 1000f, 2400, 1080))
        assertEquals(0 to 1079, AssistantTools.mapNormalizedToPx(-25f, 1250f, 2400, 1080))
    }

    @Test
    fun `worldClock resolves known cities computes offset diff and rejects unknown zones`() {
        val fixedEpochMs = 1_765_000_000_000L

        val tokyoVsLondon = SiriParityTools.worldClock(
            cityOrZone = "Tokyo",
            compareWithZone = "London",
            nowEpochMs = fixedEpochMs,
        )
        assertTrue(tokyoVsLondon.ok)
        assertEquals("Asia/Tokyo", tokyoVsLondon.output["zoneId"]?.jsonPrimitive?.content)
        assertEquals("+09:00", tokyoVsLondon.output["utcOffset"]?.jsonPrimitive?.content)
        assertEquals("Europe/London", tokyoVsLondon.output["compareZoneId"]?.jsonPrimitive?.content)
        assertEquals(9.0, tokyoVsLondon.output["hourDifference"]?.jsonPrimitive?.double ?: Double.NaN, 1e-6)

        val nyVsUtc = SiriParityTools.worldClock(
            cityOrZone = "New York",
            compareWithZone = "UTC",
            nowEpochMs = fixedEpochMs,
        )
        assertTrue(nyVsUtc.ok)
        assertEquals("America/New_York", nyVsUtc.output["zoneId"]?.jsonPrimitive?.content)
        assertEquals("-05:00", nyVsUtc.output["utcOffset"]?.jsonPrimitive?.content)
        assertEquals("UTC", nyVsUtc.output["compareZoneId"]?.jsonPrimitive?.content)
        assertEquals(-5.0, nyVsUtc.output["hourDifference"]?.jsonPrimitive?.double ?: Double.NaN, 1e-6)

        val invalidTarget = SiriParityTools.worldClock(
            cityOrZone = "Atlantis/UnknownCity",
            nowEpochMs = fixedEpochMs,
        )
        assertFalse(invalidTarget.ok)

        val invalidCompare = SiriParityTools.worldClock(
            cityOrZone = "Tokyo",
            compareWithZone = "Atlantis/UnknownCity",
            nowEpochMs = fixedEpochMs,
        )
        assertFalse(invalidCompare.ok)
    }

    @Test
    fun `stopwatch transitions reset start lap stop status deterministically`() {
        val resetSnap = SiriParityTools.computeStopwatchState("reset", nowMs = 1000L)
        assertFalse(resetSnap.running)
        assertEquals(0L, resetSnap.elapsedMs)
        assertTrue(resetSnap.lapsMs.isEmpty())

        val startSnap = SiriParityTools.computeStopwatchState("start", nowMs = 1000L)
        assertTrue(startSnap.running)
        assertEquals(0L, startSnap.elapsedMs)

        val lapSnap = SiriParityTools.computeStopwatchState("lap", nowMs = 6000L)
        assertTrue(lapSnap.running)
        assertEquals(5000L, lapSnap.elapsedMs)
        assertEquals(listOf(5000L), lapSnap.lapsMs)

        val stopSnap = SiriParityTools.computeStopwatchState("stop", nowMs = 11000L)
        assertFalse(stopSnap.running)
        assertEquals(10000L, stopSnap.elapsedMs)
        assertEquals(listOf(5000L), stopSnap.lapsMs)

        val statusRes = SiriParityTools.stopwatch("status", nowMs = 15000L)
        assertTrue(statusRes.ok)
        assertEquals(false, statusRes.output["running"]?.jsonPrimitive?.boolean)
        assertEquals(10000L, statusRes.output["elapsedMs"]?.jsonPrimitive?.long)
        assertEquals("00:10.000", statusRes.output["formattedElapsed"]?.jsonPrimitive?.content)
        assertEquals(1, statusRes.output["lapsMs"]?.jsonArray?.size)

        val invalidRes = SiriParityTools.stopwatch("bogus", nowMs = 15000L)
        assertFalse(invalidRes.ok)

        // Clean up shared stopwatch state
        SiriParityTools.computeStopwatchState("reset", nowMs = 15000L)
    }

    @Test
    fun `parseFocusProfile and toNatoPhonetic handle valid and edge inputs`() {
        assertEquals(FocusProfile.WORK, SiriParityTools.parseFocusProfile("Work"))
        assertEquals(FocusProfile.SLEEP, SiriParityTools.parseFocusProfile("SLEEP"))
        assertEquals(FocusProfile.DRIVING, SiriParityTools.parseFocusProfile("driving"))
        assertEquals(FocusProfile.GAMING, SiriParityTools.parseFocusProfile("gaming"))
        assertEquals(FocusProfile.NORMAL, SiriParityTools.parseFocusProfile("normal"))
        assertNull(SiriParityTools.parseFocusProfile("unknown_profile"))
        assertNull(SiriParityTools.parseFocusProfile("   "))

        assertEquals("Sierra Oscar Sierra Niner", SiriParityTools.toNatoPhonetic("SOS 9"))
        assertEquals("", SiriParityTools.toNatoPhonetic("   "))
    }
}
