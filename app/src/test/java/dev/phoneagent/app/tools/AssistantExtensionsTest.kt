package dev.phoneagent.app.tools

import dev.phoneagent.app.data.AssistantMemorySnapshot
import dev.phoneagent.app.data.AssistantMemoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantExtensionsTest {
    @Test
    fun `memory store manages notes reminders and routines without context`() {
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
}
