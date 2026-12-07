package dev.phoneagent.app.tools

import dev.phoneagent.app.service.NotificationSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationIntelAndProactiveToolsTest {

    private fun snap(
        key: String = "k1",
        pkg: String = "com.example.app",
        app: String = "App",
        title: String = "Title",
        text: String = "Body",
        time: Long = 1_000_000L,
        canReply: Boolean = false,
    ) = NotificationSnapshot(
        key = key,
        packageName = pkg,
        appLabel = app,
        title = title,
        text = text,
        postTimeMs = time,
        canReply = canReply,
    )

    @Test
    fun `priority ranking orders urgent call otp delivery flight direct normal and promo`() {
        val promo = snap(key = "p", app = "Shop", title = "Flash Sale", text = "50% off coupon today! Unsubscribe anytime", time = 9000)
        val normal = snap(key = "n", app = "News", title = "Daily Digest", text = "Top headlines for Tuesday", time = 8000)
        val direct = snap(key = "d", app = "Slack", title = "Alex", text = "Can you review this PR?", time = 7000, canReply = true)
        val flight = snap(key = "f", app = "Airlines", title = "Flight TK1920", text = "Boarding starts at Gate B4", time = 6000)
        val delivery = snap(key = "dl", app = "Courier", title = "UPS Update", text = "Package out for delivery today", time = 5000)
        val otp = snap(key = "o", app = "Bank", title = "Security", text = "Your verification code is 482910", time = 4000)
        val call = snap(key = "c", pkg = "com.android.dialer", app = "Phone", title = "Missed call", text = "Missed call from Sam", time = 3000)
        val urgent = snap(key = "u", app = "BankAlert", title = "Security Alert", text = "Urgent: unauthorized login attempt", time = 2000)

        val ranked = NotificationIntelAndProactiveTools.rankNotifications(
            listOf(promo, normal, direct, flight, delivery, otp, call, urgent)
        )

        assertEquals(
            listOf(
                NotificationPriorityCategory.URGENT,
                NotificationPriorityCategory.CALL,
                NotificationPriorityCategory.OTP,
                NotificationPriorityCategory.DELIVERY,
                NotificationPriorityCategory.FLIGHT_CALENDAR,
                NotificationPriorityCategory.DIRECT,
                NotificationPriorityCategory.NORMAL,
                NotificationPriorityCategory.PROMO,
            ),
            ranked.map { it.category },
        )
    }

    @Test
    fun `vip relationship boosts priority and score`() {
        val vipMsg = snap(
            key = "v1",
            app = "WhatsApp",
            title = "Mom",
            text = "Call me when you get home",
            time = 5000,
            canReply = true,
        )
        val regularMsg = snap(
            key = "r1",
            app = "WhatsApp",
            title = "Colleague",
            text = "Lunch at noon?",
            time = 6000,
            canReply = true,
        )

        val ranked = NotificationIntelAndProactiveTools.rankNotifications(
            listOf(regularMsg, vipMsg),
            vipNames = setOf("Mom"),
        )

        assertEquals("v1", ranked.first().snapshot.key)
        assertEquals(NotificationPriorityCategory.VIP_RELATIONSHIP, ranked.first().category)
        assertTrue(ranked.first().score > ranked.last().score)
    }

    @Test
    fun `otp extraction extracts 4 to 8 digit codes with app and age`() {
        val now = 2_000_000L
        val n1 = snap(key = "1", app = "Messages", title = "Auth", text = "Your OTP is 739104. Do not share.", time = now - 30_000L)
        val n2 = snap(key = "2", app = "GitHub", title = "2FA", text = "Verification code: 12345678", time = now - 10_000L)
        val n3 = snap(key = "3", app = "Shop", title = "Receipt", text = "Total paid 1250 dollars", time = now - 5_000L)

        val otps = NotificationIntelAndProactiveTools.extractOtps(listOf(n1, n2, n3), nowMs = now)

        assertEquals(2, otps.size)
        assertEquals("12345678", otps[0].code)
        assertEquals("GitHub", otps[0].appLabel)
        assertEquals(10L, otps[0].ageSeconds)
        assertEquals("739104", otps[1].code)
        assertEquals("Messages", otps[1].appLabel)
        assertEquals(30L, otps[1].ageSeconds)
    }

    @Test
    fun `multi-carrier order tracking extraction detects carriers tracking numbers and order ids`() {
        val ups = snap(key = "1", app = "Email", title = "UPS", text = "Tracking 1Z999AA10123456784 is out for delivery", time = 5000)
        val amazon = snap(key = "2", app = "Amazon", title = "Shipped", text = "Order #112-4455667-8899001 tracking TBA123456789012 shipped", time = 4000)
        val trendyol = snap(key = "3", app = "Trendyol", title = "Kargo", text = "Siparis no: TR99887766 teslim edildi", time = 3000)
        val yurtici = snap(key = "4", app = "SMS", title = "Yurtici Kargo", text = "123456789012 numarali kargonuz dagitimda", time = 2000)
        val royalMail = snap(key = "5", app = "Royal Mail", title = "Parcel", text = "Item AB123456789GB arrived at depot", time = 1000)

        val orders = NotificationIntelAndProactiveTools.extractOrders(
            listOf(ups, amazon, trendyol, yurtici, royalMail)
        )

        assertEquals(5, orders.size)
        assertEquals("UPS", orders[0].carrier)
        assertEquals("1Z999AA10123456784", orders[0].trackingNumber)
        assertEquals("Out for delivery", orders[0].status)

        assertEquals("Amazon", orders[1].carrier)
        assertEquals("TBA123456789012", orders[1].trackingNumber)
        assertEquals("112-4455667-8899001", orders[1].orderId)

        assertEquals("Trendyol", orders[2].carrier)
        assertEquals("TR99887766", orders[2].orderId)
        assertEquals("Delivered", orders[2].status)

        assertEquals("Yurtici", orders[3].carrier)
        assertEquals("123456789012", orders[3].trackingNumber)

        assertEquals("Royal Mail", orders[4].carrier)
        assertEquals("AB123456789GB", orders[4].trackingNumber)
    }

    @Test
    fun `thread clustering groups notifications by app and sender thread`() {
        val m1 = snap(key = "1", pkg = "com.whatsapp", app = "WhatsApp", title = "Alice", text = "Hey!", time = 1000, canReply = true)
        val m2 = snap(key = "2", pkg = "com.whatsapp", app = "WhatsApp", title = "Alice", text = "Are you free?", time = 2000, canReply = true)
        val m3 = snap(key = "3", pkg = "com.whatsapp", app = "WhatsApp", title = "Bob", text = "See you at 5", time = 1500, canReply = false)

        val clusters = NotificationIntelAndProactiveTools.clusterNotificationThreads(listOf(m1, m2, m3))

        assertEquals(2, clusters.size)
        assertEquals("Alice", clusters[0].threadTitle)
        assertEquals(2, clusters[0].count)
        assertEquals("Are you free?", clusters[0].latestText)
        assertTrue(clusters[0].canReply)
        assertEquals("Bob", clusters[1].threadTitle)
        assertEquals(1, clusters[1].count)
    }

    @Test
    fun `reduce interruptions breakthrough allows urgent otp vip delivery and blocks promo normal`() {
        val vip = snap(title = "Dad", text = "Call me")
        val otp = snap(title = "Bank", text = "OTP code 991122")
        val promo = snap(title = "Store", text = "30% off flash sale coupon")
        val normal = snap(title = "Game", text = "Daily reward ready")

        assertTrue(NotificationIntelAndProactiveTools.shouldBreakThroughReduceInterruptions(vip, setOf("Dad")))
        assertTrue(NotificationIntelAndProactiveTools.shouldBreakThroughReduceInterruptions(otp))
        assertFalse(NotificationIntelAndProactiveTools.shouldBreakThroughReduceInterruptions(promo))
        assertFalse(NotificationIntelAndProactiveTools.shouldBreakThroughReduceInterruptions(normal))
    }

    @Test
    fun `haversine distance and bearing compass direction are accurate`() {
        // ~111.19 km per degree of latitude
        val dist = NotificationIntelAndProactiveTools.haversineMeters(41.0, 29.0, 41.001, 29.0)
        assertTrue(dist in 105.0..115.0)

        val bearingNorth = NotificationIntelAndProactiveTools.bearingDegrees(41.0, 29.0, 41.01, 29.0)
        assertEquals("N", NotificationIntelAndProactiveTools.compassDirection(bearingNorth))

        val bearingEast = NotificationIntelAndProactiveTools.bearingDegrees(41.0, 29.0, 41.0, 29.01)
        assertEquals("E", NotificationIntelAndProactiveTools.compassDirection(bearingEast))
    }

    @Test
    fun `maps url builder encodes destination mode avoid flags stops and eta message`() {
        val url = NotificationIntelAndProactiveTools.buildMapsNavigationUrl(
            destination = "Istanbul Airport",
            mode = "driving",
            avoidFlags = NotificationIntelAndProactiveTools.parseAvoidFlags("tolls, highways"),
            stops = listOf("EV Charging Station", "Coffee Shop"),
        )

        assertTrue(url.startsWith("https://www.google.com/maps/dir/?api=1"))
        assertTrue(url.contains("destination=Istanbul+Airport"))
        assertTrue(url.contains("travelmode=driving"))
        assertTrue(url.contains("waypoints=EV+Charging+Station%7CCoffee+Shop"))
        assertTrue(url.contains("avoid=tolls%2Chighways"))

        val etaMsg = NotificationIntelAndProactiveTools.formatEtaShareMessage(
            destination = "Istanbul Airport",
            etaMinutes = 35,
            mode = "driving",
            mapsUrl = url,
        )
        assertTrue(etaMsg.contains("Istanbul Airport"))
        assertTrue(etaMsg.contains("35 min"))
        assertTrue(etaMsg.contains(url))
    }

    @Test
    fun `reader clutter cleanup strips nav boilerplate and extracts prose plus bullets`() {
        val raw = """
            Skip to main content
            Menu
            Home > Tech > News
            Cookie
            Accept All
            Android 15 introduces smarter notification controls for users.
            Battery life improvements are noticeable on Pixel devices.
            Developers can now test adaptive refresh rates easily.
            New privacy dashboard widgets highlight background sensor access.
            Subscribe
            Privacy Policy
        """.trimIndent()

        val cleaned = NotificationIntelAndProactiveTools.stripReaderClutter(raw)
        assertFalse(cleaned.contains("Skip to main content"))
        assertFalse(cleaned.contains("Accept All"))
        assertFalse(cleaned.contains("Privacy Policy"))
        assertTrue(cleaned.contains("Android 15 introduces smarter notification controls"))

        val (prose, bullets) = NotificationIntelAndProactiveTools.formatReadableProseAndBullets(cleaned)
        assertNotNull(prose)
        assertTrue(prose.contains("Android 15"))
        assertEquals(1, bullets.size)
        assertTrue(bullets.first().contains("privacy dashboard"))
    }
}
