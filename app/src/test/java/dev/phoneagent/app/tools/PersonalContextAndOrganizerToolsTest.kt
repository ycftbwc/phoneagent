package dev.phoneagent.app.tools

import dev.phoneagent.app.data.AssistantMemoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalContextAndOrganizerToolsTest {

    @Test
    fun `classifyGroceryAisle handles English and Turkish items`() {
        assertEquals("Produce", PersonalContextAndOrganizerTools.classifyGroceryAisle("Organic Tomatoes"))
        assertEquals("Produce", PersonalContextAndOrganizerTools.classifyGroceryAisle("domates"))
        assertEquals("Dairy & Eggs", PersonalContextAndOrganizerTools.classifyGroceryAisle("Süt"))
        assertEquals("Bakery", PersonalContextAndOrganizerTools.classifyGroceryAisle("ekmek"))
        assertEquals("Beverages", PersonalContextAndOrganizerTools.classifyGroceryAisle("Coffee"))
    }

    @Test
    fun `categorizeReminderText assigns expected categories`() {
        assertEquals("shopping", PersonalContextAndOrganizerTools.categorizeReminderText("Buy milk and bread"))
        assertEquals("finance", PersonalContextAndOrganizerTools.categorizeReminderText("Pay electricity bill"))
        assertEquals("health", PersonalContextAndOrganizerTools.categorizeReminderText("Dentist appointment"))
        assertEquals("work", PersonalContextAndOrganizerTools.categorizeReminderText("Submit quarterly report"))
        assertEquals("people", PersonalContextAndOrganizerTools.categorizeReminderText("Call mom"))
    }

    @Test
    fun `extractActionItemsFromText extracts action lines`() {
        val text = """
            - TODO: Send project update
            Just a random note
            Don't forget to pay water bill
            Buy coffee beans
        """.trimIndent()
        val items = PersonalContextAndOrganizerTools.extractActionItemsFromText(text)
        assertEquals(3, items.size)
        assertTrue(items.any { it.contains("Send project update") })
        assertTrue(items.any { it.contains("pay water bill") })
        assertTrue(items.any { it.contains("Buy coffee beans") })
    }

    @Test
    fun `parseNaturalDateTimeRange parses tomorrow and recurrence`() {
        val now = 1_700_000_000_000L
        val parsed = PersonalContextAndOrganizerTools.parseNaturalDateTimeRange(
            text = "Team standup tomorrow at 10:30 am every week",
            nowMs = now,
        )
        assertTrue(parsed.startMs > now)
        assertEquals(parsed.startMs + 3_600_000L, parsed.endMs)
        assertEquals("FREQ=WEEKLY", parsed.recurrenceRule)
    }

    @Test
    fun `extractCallContextMatches finds booking codes and flights`() {
        val snippets = listOf(
            "SMS: Your booking code: AB12CD is confirmed",
            "Notification: Flight TK1920 departs at 14:00",
            "Note: Mom's birthday next week",
        )
        val matches = PersonalContextAndOrganizerTools.extractCallContextMatches(snippets)
        assertTrue(matches.any { it.contains("AB12CD") })
        assertTrue(matches.any { it.contains("TK1920") })
        assertTrue(matches.any { it.contains("Birthday") })
    }

    @Test
    fun `normalizeCleanFileName formats YYYY-MM-DD_topic_ext`() {
        val normalized = PersonalContextAndOrganizerTools.normalizeCleanFileName(
            rawName = "My Tax Receipt (2025)!.PDF",
            datePrefix = "2026-03-04",
        )
        assertEquals("2026-03-04_my_tax_receipt_2025.pdf", normalized)
    }

    @Test
    fun `AssistantMemoryStore profile and relationship helpers work without Context`() {
        val store = AssistantMemoryStore(context = null)
        store.updateUserProfile { it.copy(displayName = "Ali", homeAddress = "Istanbul") }
        store.setRelationship("wife", "Ayse")

        val profile = store.getUserProfile()
        assertEquals("Ali", profile.displayName)
        assertEquals("Istanbul", profile.homeAddress)
        assertEquals("Ayse", store.resolveRelationship("wife"))
        assertNotNull(store.addReminderWithCategory("Buy milk", 1_700_000_100_000L, "shopping"))
    }
}
