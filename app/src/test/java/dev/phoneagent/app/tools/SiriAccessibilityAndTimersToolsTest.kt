package dev.phoneagent.app.tools

import dev.phoneagent.app.data.AssistantMemoryStore
import dev.phoneagent.app.data.NamedTimerItem
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class SiriAccessibilityAndTimersToolsTest {

    @Test
    fun `computeRemainingTimerMs and formatDurationReadable handle running paused and expired timers`() {
        val running = NamedTimerItem(
            id = "t1",
            label = "Pasta",
            totalMs = 600_000L,
            remainingMs = 600_000L,
            running = true,
            targetEndEpochMs = 1_600_000L,
            createdAtMs = 1_000_000L,
        )
        assertEquals(450_000L, SiriAccessibilityAndTimersTools.computeRemainingTimerMs(running, 1_150_000L))
        assertEquals(0L, SiriAccessibilityAndTimersTools.computeRemainingTimerMs(running, 1_700_000L))

        val paused = running.copy(running = false, remainingMs = 125_000L, targetEndEpochMs = 0L)
        assertEquals(125_000L, SiriAccessibilityAndTimersTools.computeRemainingTimerMs(paused, 9_999_999L))

        assertEquals("0s", SiriAccessibilityAndTimersTools.formatDurationReadable(0L))
        assertEquals("45s", SiriAccessibilityAndTimersTools.formatDurationReadable(45_000L))
        assertEquals("2m 5s", SiriAccessibilityAndTimersTools.formatDurationReadable(125_000L))
        assertEquals("1h", SiriAccessibilityAndTimersTools.formatDurationReadable(3_600_000L))
        assertEquals("1h 1m 5s", SiriAccessibilityAndTimersTools.formatDurationReadable(3_665_000L))
    }

    @Test
    fun `multi-timer lifecycle supports simultaneous timers pause resume add_time status and cancel`() {
        val store = AssistantMemoryStore(context = null)
        val t0 = 1_000_000L

        // Start two simultaneous timers
        val startPasta = SiriAccessibilityAndTimersTools.manageMultiTimersWithStore(
            memoryStore = store,
            action = "start",
            label = "Pasta",
            minutes = 10,
            nowEpochMs = t0,
        )
        assertTrue(startPasta.ok)

        val startTea = SiriAccessibilityAndTimersTools.manageMultiTimersWithStore(
            memoryStore = store,
            action = "start",
            label = "Tea",
            seconds = 180,
            nowEpochMs = t0,
        )
        assertTrue(startTea.ok)

        // Check status 60 seconds later
        val t1 = t0 + 60_000L
        val statusRes = SiriAccessibilityAndTimersTools.manageMultiTimersWithStore(
            memoryStore = store,
            action = "status",
            nowEpochMs = t1,
        )
        assertTrue(statusRes.ok)
        assertEquals(2, statusRes.output["count"]?.jsonPrimitive?.int)

        // Pause Pasta at t1 -> should freeze at 9 minutes (540_000 ms)
        val pauseRes = SiriAccessibilityAndTimersTools.manageMultiTimersWithStore(
            memoryStore = store,
            action = "pause",
            label = "Pasta",
            nowEpochMs = t1,
        )
        assertTrue(pauseRes.ok)
        val pausedPasta = store.listNamedTimers().first { it.label == "Pasta" }
        assertFalse(pausedPasta.running)
        assertEquals(540_000L, pausedPasta.remainingMs)

        // Advance another 120 seconds (t2 = t0 + 180_000L): Tea expires, Pasta stays at 540_000 ms
        val t2 = t1 + 120_000L
        val statusAtT2 = SiriAccessibilityAndTimersTools.manageMultiTimersWithStore(
            memoryStore = store,
            action = "list",
            nowEpochMs = t2,
        )
        assertTrue(statusAtT2.ok)
        val teaAfterExpiry = store.listNamedTimers().first { it.label == "Tea" }
        assertFalse(teaAfterExpiry.running)
        assertEquals(0L, teaAfterExpiry.remainingMs)

        // Resume Pasta at t2, then add 2 minutes
        val resumeRes = SiriAccessibilityAndTimersTools.manageMultiTimersWithStore(
            memoryStore = store,
            action = "resume",
            label = "Pasta",
            nowEpochMs = t2,
        )
        assertTrue(resumeRes.ok)

        val addRes = SiriAccessibilityAndTimersTools.manageMultiTimersWithStore(
            memoryStore = store,
            action = "add_time",
            label = "Pasta",
            minutes = 2,
            nowEpochMs = t2,
        )
        assertTrue(addRes.ok)
        val extendedPasta = store.listNamedTimers().first { it.label == "Pasta" }
        assertTrue(extendedPasta.running)
        assertEquals(660_000L, SiriAccessibilityAndTimersTools.computeRemainingTimerMs(extendedPasta, t2))

        // Cancel Tea, then cancel all
        val cancelTea = SiriAccessibilityAndTimersTools.manageMultiTimersWithStore(
            memoryStore = store,
            action = "cancel",
            label = "Tea",
            nowEpochMs = t2,
        )
        assertTrue(cancelTea.ok)
        assertEquals(1, store.listNamedTimers().size)

        val cancelAll = SiriAccessibilityAndTimersTools.manageMultiTimersWithStore(
            memoryStore = store,
            action = "delete",
            label = "all",
            nowEpochMs = t2,
        )
        assertTrue(cancelAll.ok)
        assertTrue(store.listNamedTimers().isEmpty())
    }

    @Test
    fun `parseAlarmDays parses weekdays weekends daily and explicit day lists`() {
        assertEquals(
            listOf(
                Calendar.MONDAY,
                Calendar.TUESDAY,
                Calendar.WEDNESDAY,
                Calendar.THURSDAY,
                Calendar.FRIDAY,
            ),
            SiriAccessibilityAndTimersTools.parseAlarmDays("weekdays"),
        )
        assertEquals(
            listOf(Calendar.SATURDAY, Calendar.SUNDAY),
            SiriAccessibilityAndTimersTools.parseAlarmDays("weekends"),
        )
        assertEquals(7, SiriAccessibilityAndTimersTools.parseAlarmDays("daily").size)
        assertEquals(7, SiriAccessibilityAndTimersTools.parseAlarmDays("every day").size)
        assertEquals(
            listOf(Calendar.MONDAY, Calendar.FRIDAY),
            SiriAccessibilityAndTimersTools.parseAlarmDays("mon,fri"),
        )
        assertEquals(
            listOf(Calendar.TUESDAY, Calendar.THURSDAY, Calendar.SUNDAY),
            SiriAccessibilityAndTimersTools.parseAlarmDays("Tues, Thursday, sun"),
        )
        assertTrue(SiriAccessibilityAndTimersTools.parseAlarmDays(null).isEmpty())
        assertTrue(SiriAccessibilityAndTimersTools.parseAlarmDays("   ").isEmpty())
        assertTrue(SiriAccessibilityAndTimersTools.parseAlarmDays("invalidday").isEmpty())
    }

    @Test
    fun `manageVocalShortcuts performs CRUD and utterance matching`() {
        val store = AssistantMemoryStore(context = null)

        val addRes = SiriAccessibilityAndTimersTools.manageVocalShortcutsWithStore(
            memoryStore = store,
            action = "add",
            phrase = "Heading out",
            actionType = "routine",
            target = "Leave Home",
        )
        assertTrue(addRes.ok)
        assertEquals("Heading out", addRes.output["phrase"]?.jsonPrimitive?.content)

        val listRes = SiriAccessibilityAndTimersTools.manageVocalShortcutsWithStore(
            memoryStore = store,
            action = "list",
        )
        assertTrue(listRes.ok)
        assertEquals(1, listRes.output["count"]?.jsonPrimitive?.int)

        val testMatch = SiriAccessibilityAndTimersTools.manageVocalShortcutsWithStore(
            memoryStore = store,
            action = "test",
            phrase = "  heading out! ",
        )
        assertTrue(testMatch.ok)
        assertTrue(testMatch.output["matched"]?.jsonPrimitive?.boolean == true)
        assertEquals("Leave Home", testMatch.output["target"]?.jsonPrimitive?.content)

        val testMiss = SiriAccessibilityAndTimersTools.manageVocalShortcutsWithStore(
            memoryStore = store,
            action = "test",
            phrase = "Goodnight",
        )
        assertTrue(testMiss.ok)
        assertFalse(testMiss.output["matched"]?.jsonPrimitive?.boolean ?: true)

        val deleteRes = SiriAccessibilityAndTimersTools.manageVocalShortcutsWithStore(
            memoryStore = store,
            action = "delete",
            phrase = "Heading out",
        )
        assertTrue(deleteRes.ok)
        assertTrue(store.listVocalShortcuts().isEmpty())

        val deleteMissing = SiriAccessibilityAndTimersTools.manageVocalShortcutsWithStore(
            memoryStore = store,
            action = "delete",
            phrase = "Heading out",
        )
        assertFalse(deleteMissing.ok)
    }

    @Test
    fun `deviceHelp and searchHelpTopics find relevant PhoneAgent features`() {
        val shizuku = SiriAccessibilityAndTimersTools.searchHelpTopics("How do I set up Shizuku?")
        assertTrue(shizuku.isNotEmpty())
        assertEquals("shizuku_setup", shizuku.first().topic.id)

        val parked = SiriAccessibilityAndTimersTools.deviceHelpResponse("how do i find my parked car")
        assertTrue(parked.ok)
        val firstTopic = parked.output["topics"]?.jsonArray?.firstOrNull()?.jsonObject
        assertEquals("parked_car", firstTopic?.get("id")?.jsonPrimitive?.content)

        val timers = SiriAccessibilityAndTimersTools.searchHelpTopics("multiple named timers")
        assertEquals("named_timers", timers.first().topic.id)

        val excluded = SiriAccessibilityAndTimersTools.searchHelpTopics("exclude banking apps privacy")
        assertEquals("excluded_apps", excluded.first().topic.id)

        val unmatched = SiriAccessibilityAndTimersTools.deviceHelpResponse("quantum flux capacitor")
        assertTrue(unmatched.ok)
        assertEquals(0, unmatched.output["matchCount"]?.jsonPrimitive?.int)
    }

    @Test
    fun `normalizeTimeoutMs parses seconds minutes hours milliseconds and clamps bounds`() {
        assertEquals(30_000L, SiriAccessibilityAndTimersTools.normalizeTimeoutMs("30s"))
        assertEquals(30_000L, SiriAccessibilityAndTimersTools.normalizeTimeoutMs("30"))
        assertEquals(120_000L, SiriAccessibilityAndTimersTools.normalizeTimeoutMs("2m"))
        assertEquals(90_000L, SiriAccessibilityAndTimersTools.normalizeTimeoutMs("1.5 minutes"))
        assertEquals(15_000L, SiriAccessibilityAndTimersTools.normalizeTimeoutMs("15000ms"))
        assertEquals(600_000L, SiriAccessibilityAndTimersTools.normalizeTimeoutMs("600000"))

        // Clamped to [5s, 30m]
        assertEquals(5_000L, SiriAccessibilityAndTimersTools.normalizeTimeoutMs("1s"))
        assertEquals(1_800_000L, SiriAccessibilityAndTimersTools.normalizeTimeoutMs("2h"))

        // Invalid values
        assertNull(SiriAccessibilityAndTimersTools.normalizeTimeoutMs(null))
        assertNull(SiriAccessibilityAndTimersTools.normalizeTimeoutMs(""))
        assertNull(SiriAccessibilityAndTimersTools.normalizeTimeoutMs("0s"))
        assertNull(SiriAccessibilityAndTimersTools.normalizeTimeoutMs("-10s"))
        assertNull(SiriAccessibilityAndTimersTools.normalizeTimeoutMs("never"))
    }
}
