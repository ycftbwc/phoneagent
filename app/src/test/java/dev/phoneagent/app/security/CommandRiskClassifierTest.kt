package dev.phoneagent.app.security

import dev.phoneagent.app.data.SecurityMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommandRiskClassifierTest {

    // --- SecretRedactor tests ---

    @Test
    fun `SecretRedactor masks Gemini API keys`() {
        val input = "Using key AIzaSyD-1234567890abcdefghij123456 for request"
        val redacted = SecretRedactor.redact(input)
        assertFalse(redacted.contains("AIzaSy"))
        assertEquals("Using key ${SecretRedactor.REDACTED} for request", redacted)
    }

    @Test
    fun `SecretRedactor masks Bearer tokens and Authorization headers`() {
        val input = "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig\nBearer mySecretToken123"
        val redacted = SecretRedactor.redact(input)
        assertFalse(redacted.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(redacted.contains("mySecretToken123"))
        assertTrue(redacted.contains(SecretRedactor.REDACTED))
    }

    @Test
    fun `SecretRedactor masks query params and key-value secrets`() {
        val url = "https://generativelanguage.googleapis.com/v1beta/models?key=AIzaSyAbcdef123456789012345&alt=json"
        val redactedUrl = SecretRedactor.redact(url)
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models?key=${SecretRedactor.REDACTED}&alt=json",
            redactedUrl,
        )

        val kv = """password=hunter2, "secret": "s3cr3tVal", token: 'tok_abc123'"""
        val redactedKv = SecretRedactor.redact(kv)
        assertFalse(redactedKv.contains("hunter2"))
        assertFalse(redactedKv.contains("s3cr3tVal"))
        assertFalse(redactedKv.contains("tok_abc123"))
        assertEquals(
            """password=${SecretRedactor.REDACTED}, "secret": "${SecretRedactor.REDACTED}", token: '${SecretRedactor.REDACTED}'""",
            redactedKv,
        )
    }

    @Test
    fun `SecretRedactor leaves benign text untouched`() {
        val benign = "Battery level is 85%, device model Pixel 8"
        assertEquals(benign, SecretRedactor.redact(benign))
    }

    // --- CommandRiskClassifier: Whitelisted read-only commands ---

    @Test
    fun `whitelisted read-only shell commands are SAFE`() {
        val safeCommands = listOf(
            "getprop ro.product.model",
            "uname -a",
            "uptime",
            "id",
            "whoami",
            "date -u",
            "df -h",
            "free -m",
            "ps -A",
            "ls -la /sdcard",
            "stat /proc/uptime",
            "which sh",
            "pwd",
            "echo hello",
            "top -n 1",
            "ip addr show",
            "ip route",
            "ss -an",
            "netstat -an",
            "ping -c 1 8.8.8.8",
            "wm size",
            "wm density",
            "pm list packages -3",
            "pm path com.android.settings",
            "pm dump com.android.settings",
            "cmd package list",
            "cmd notification list",
            "cmd battery",
            "settings get system screen_brightness",
            "settings list global",
            "dumpsys battery",
            "dumpsys meminfo",
            "dumpsys wifi",
            "logcat -d",
            "cat /proc/cpuinfo",
            "cat /proc/meminfo",
            "cat /sys/class/power_supply/battery/capacity",
            "cat /sys/class/thermal/thermal_zone0/temp",
        )

        for (cmd in safeCommands) {
            val result = CommandRiskClassifier.classifyShellCommand(cmd)
            assertEquals("Expected SAFE for: $cmd (${result.reason})", RiskLevel.SAFE, result.level)
            assertTrue("Expected whitelisted for: $cmd", result.isWhitelisted)
        }
    }

    @Test
    fun `whitelisted chained and piped read-only commands are SAFE`() {
        val safePipelines = listOf(
            "dumpsys battery | head -n 20",
            "getprop ro.product.model && uptime",
            "pm list packages | grep google | sort | uniq | wc -l",
            "dumpsys meminfo | sed -n '1,10p'",
            "dumpsys cpuinfo | tail -n 15 | cut -d' ' -f1",
        )

        for (cmd in safePipelines) {
            val result = CommandRiskClassifier.classifyShellCommand(cmd)
            assertEquals("Expected SAFE for pipeline: $cmd (${result.reason})", RiskLevel.SAFE, result.level)
            assertTrue("Expected whitelisted for pipeline: $cmd", result.isWhitelisted)
        }
    }

    // --- CommandRiskClassifier: Injection, substitution, redirects, mutating variants ---

    @Test
    fun `chained injection is rejected and escalated`() {
        val result = CommandRiskClassifier.classifyShellCommand("dumpsys battery && rm -rf /sdcard")
        assertFalse(result.isWhitelisted)
        assertTrue(result.level >= RiskLevel.HIGH)

        val semiResult = CommandRiskClassifier.classifyShellCommand("getprop ro.build.version.release; pm uninstall com.example.app")
        assertFalse(semiResult.isWhitelisted)
        assertEquals(RiskLevel.HIGH, semiResult.level)

        val newlineResult = CommandRiskClassifier.classifyShellCommand("uptime\nrm -rf /")
        assertFalse(newlineResult.isWhitelisted)
        assertEquals(RiskLevel.CRITICAL, newlineResult.level)
    }

    @Test
    fun `command substitution is never whitelisted and detects critical inner commands`() {
        val criticalSub = CommandRiskClassifier.classifyShellCommand("echo $(rm -rf /)")
        assertFalse(criticalSub.isWhitelisted)
        assertEquals(RiskLevel.CRITICAL, criticalSub.level)

        val backtickSub = CommandRiskClassifier.classifyShellCommand("echo `id`")
        assertFalse(backtickSub.isWhitelisted)
        assertEquals(RiskLevel.MODERATE, backtickSub.level)

        val getpropSub = CommandRiskClassifier.classifyShellCommand("getprop $(whoami)")
        assertFalse(getpropSub.isWhitelisted)
    }

    @Test
    fun `output redirection is never whitelisted`() {
        val redirectSdcard = CommandRiskClassifier.classifyShellCommand("dumpsys battery > /sdcard/battery.txt")
        assertFalse(redirectSdcard.isWhitelisted)
        assertEquals(RiskLevel.MODERATE, redirectSdcard.level)

        val appendTmp = CommandRiskClassifier.classifyShellCommand("echo test >> /data/local/tmp/out.txt")
        assertFalse(appendTmp.isWhitelisted)
        assertEquals(RiskLevel.MODERATE, appendTmp.level)

        val redirectDev = CommandRiskClassifier.classifyShellCommand("echo 0 > /system/build.prop")
        assertFalse(redirectDev.isWhitelisted)
        assertEquals(RiskLevel.HIGH, redirectDev.level)
    }

    @Test
    fun `pipeline utility abuses are rejected`() {
        val sedInPlace = CommandRiskClassifier.classifyShellCommand("dumpsys battery | sed -i 's/a/b/' /sdcard/f")
        assertFalse(sedInPlace.isWhitelisted)
        assertEquals(RiskLevel.HIGH, sedInPlace.level)

        val awkSystem = CommandRiskClassifier.classifyShellCommand("dumpsys battery | awk 'BEGIN{system(\"id\")}'")
        assertFalse(awkSystem.isWhitelisted)
        assertEquals(RiskLevel.HIGH, awkSystem.level)

        val standaloneGrep = CommandRiskClassifier.classifyShellCommand("grep secret /data/local/tmp/file")
        assertFalse(standaloneGrep.isWhitelisted)
        assertEquals(RiskLevel.MODERATE, standaloneGrep.level)

        val tailFollow = CommandRiskClassifier.classifyShellCommand("logcat -d | tail -f")
        assertFalse(tailFollow.isWhitelisted)
    }

    @Test
    fun `mutating variants of whitelisted commands are rejected`() {
        assertEquals(RiskLevel.HIGH, CommandRiskClassifier.classifyShellCommand("settings put system screen_brightness 255").level)
        assertEquals(RiskLevel.HIGH, CommandRiskClassifier.classifyShellCommand("settings delete global http_proxy").level)
        assertEquals(RiskLevel.HIGH, CommandRiskClassifier.classifyShellCommand("pm uninstall com.example.app").level)
        assertEquals(RiskLevel.HIGH, CommandRiskClassifier.classifyShellCommand("pm install /sdcard/app.apk").level)
        assertEquals(RiskLevel.HIGH, CommandRiskClassifier.classifyShellCommand("dumpsys battery set level 50").level)
        assertEquals(RiskLevel.HIGH, CommandRiskClassifier.classifyShellCommand("cmd package uninstall com.example.app").level)

        val hangingLogcat = CommandRiskClassifier.classifyShellCommand("logcat")
        assertFalse(hangingLogcat.isWhitelisted)
        assertEquals(RiskLevel.MODERATE, hangingLogcat.level)

        val mutatingWm = CommandRiskClassifier.classifyShellCommand("wm size 1080x1920")
        assertFalse(mutatingWm.isWhitelisted)
        assertEquals(RiskLevel.MODERATE, mutatingWm.level)

        val envCmd = CommandRiskClassifier.classifyShellCommand("printenv")
        assertFalse(envCmd.isWhitelisted)

        val sensitiveCat = CommandRiskClassifier.classifyShellCommand("cat /data/system/users/0/settings_secure.xml")
        assertFalse(sensitiveCat.isWhitelisted)
    }

    @Test
    fun `critical commands are classified as CRITICAL`() {
        val criticalCommands = listOf(
            "rm -rf /",
            "rm -rf /system",
            "dd if=/dev/zero of=/dev/block/sda",
            "mkfs.ext4 /dev/block/sda1",
            "fastboot flash boot boot.img",
            "reboot bootloader",
            "reboot recovery",
            "chmod -R 777 /",
            "chown root:root /system/bin/sh",
            "iptables -F",
        )

        for (cmd in criticalCommands) {
            val result = CommandRiskClassifier.classifyShellCommand(cmd)
            assertEquals("Expected CRITICAL for: $cmd", RiskLevel.CRITICAL, result.level)
            assertFalse(result.isWhitelisted)
        }
    }

    // --- CommandRiskClassifier: Tool actions ---

    @Test
    fun `classifyToolAction separates safe and risky tools`() {
        val safeTool = CommandRiskClassifier.classifyToolAction("get_battery", "")
        assertEquals(RiskLevel.SAFE, safeTool.level)
        assertTrue(safeTool.isWhitelisted)

        val seeScreenTool = CommandRiskClassifier.classifyToolAction("see_screen", "question=read error")
        assertEquals(RiskLevel.SAFE, seeScreenTool.level)
        assertTrue(seeScreenTool.isWhitelisted)

        val volumeCtrlTool = CommandRiskClassifier.classifyToolAction("volume_control", "action=mute")
        assertEquals(RiskLevel.SAFE, volumeCtrlTool.level)
        assertTrue(volumeCtrlTool.isWhitelisted)

        val safeNewTools = listOf(
            "web_search",
            "read_webpage",
            "get_weather",
            "get_location",
            "manage_notes",
            "manage_reminders",
            "manage_routines",
            "navigate_to",
            "play_media",
            "open_camera",
            "manage_clock",
            "set_ringer_mode",
            "set_battery_saver",
            "clipboard_control",
            "take_screenshot",
            "deep_research",
            "search_places",
            "youtube_info",
            "news_briefing",
            "dictionary_lookup",
            "calculate_and_convert",
            "random_utility",
            "dismiss_notification",
            "get_now_playing",
            "search_device_photos",
            "open_settings",
            "find_my_phone",
            "launch_song_search",
            "get_device_diagnostics",
            "manage_saved_info",
            "manage_gems",
            "manage_scheduled_actions",
            "create_canvas",
            "search_past_chats",
            "speak_aloud",
            "list_app_activities",
            // v0.6.0 SAFE tools
            "close_assistant",
            "world_clock",
            "stopwatch",
            "sleep_timer",
            "flashlight_brightness",
            "spell_nato",
        )
        safeNewTools.forEach { name ->
            val assessed = CommandRiskClassifier.classifyToolAction(name, "sample")
            assertEquals("Expected SAFE for $name", RiskLevel.SAFE, assessed.level)
            assertTrue("Expected whitelisted for $name", assessed.isWhitelisted)
        }

        val modTools = listOf(
            "send_app_message",
            "manage_calendar",
            "phone_call_action",
            "smart_home_control",
            "custom_mcp_call",
            "launch_app_activity",
            // v0.6.0 MODERATE tools
            "focus_profile",
            "call_audio_route",
            "screen_record",
        )
        modTools.forEach { name ->
            val assessed = CommandRiskClassifier.classifyToolAction(name, "sample")
            assertEquals("Expected MODERATE for $name", RiskLevel.MODERATE, assessed.level)
            assertFalse(assessed.isWhitelisted)
        }

        assertEquals(RiskLevel.SAFE, CommandRiskClassifier.classifyToolAction("toggle_system_setting", "setting=nfc").level)
        assertEquals(RiskLevel.MODERATE, CommandRiskClassifier.classifyToolAction("toggle_system_setting", "setting=location").level)
        assertEquals(RiskLevel.HIGH, CommandRiskClassifier.classifyToolAction("reply_to_notification", "target=WhatsApp").level)

        val lockTool = CommandRiskClassifier.classifyToolAction("device_power", "action=lock_screen")
        assertEquals(RiskLevel.MODERATE, lockTool.level)
        assertFalse(lockTool.isWhitelisted)

        val rebootTool = CommandRiskClassifier.classifyToolAction("device_power", "action=reboot")
        assertEquals(RiskLevel.CRITICAL, rebootTool.level)
        assertFalse(rebootTool.isWhitelisted)

        val flaggedSafeTool = CommandRiskClassifier.classifyToolAction(
            toolName = "launch_app",
            argsSummary = "com.bank.app",
            agentMarkedRisky = true,
            agentReason = "Banking app launch",
        )
        assertFalse(flaggedSafeTool.isWhitelisted)
        assertEquals(RiskLevel.MODERATE, flaggedSafeTool.level)

        val smsTool = CommandRiskClassifier.classifyToolAction("send_sms", "to=+1234567890")
        assertEquals(RiskLevel.HIGH, smsTool.level)
        assertFalse(smsTool.isWhitelisted)

        val callTool = CommandRiskClassifier.classifyToolAction("place_call", "number=911")
        assertEquals(RiskLevel.HIGH, callTool.level)
        assertFalse(callTool.isWhitelisted)

        val emergencyTool = CommandRiskClassifier.classifyToolAction("emergency_check_in", "recipient=+1234567890")
        assertEquals(RiskLevel.HIGH, emergencyTool.level)
        assertFalse(emergencyTool.isWhitelisted)

        val sensitiveUi = CommandRiskClassifier.classifyToolAction("ui_interact", "type password into field")
        assertEquals(RiskLevel.HIGH, sensitiveUi.level)
        assertFalse(sensitiveUi.isWhitelisted)
    }

    // --- ConfirmationGate tests ---

    @Test
    fun `ConfirmationGate DISABLED mode allows critical commands immediately`() = runTest {
        val gate = ConfirmationGate()
        val assessment = CommandRiskClassifier.classifyShellCommand("rm -rf /")

        val decision = gate.checkAndAwait(
            actionName = "shell",
            detail = "rm -rf /",
            assessment = assessment,
            securityMode = SecurityMode.DISABLED,
            backendLabel = "Root",
        )

        assertEquals(ConfirmationDecision.ALLOW_ONCE, decision)
        assertTrue(gate.pendingRequests.value.isEmpty())
    }

    @Test
    fun `ConfirmationGate ASK_RISKY allows safe immediately and prompts for risky`() = runTest {
        val gate = ConfirmationGate()
        val safeAssessment = CommandRiskClassifier.classifyShellCommand("dumpsys battery")

        val safeDecision = gate.checkAndAwait(
            actionName = "shell",
            detail = "dumpsys battery",
            assessment = safeAssessment,
            securityMode = SecurityMode.ASK_RISKY,
            backendLabel = "Shizuku",
        )
        assertEquals(ConfirmationDecision.ALLOW_ONCE, safeDecision)
        assertTrue(gate.pendingRequests.value.isEmpty())

        val riskyAssessment = CommandRiskClassifier.classifyShellCommand("pm uninstall com.example.app")
        val deferred = async {
            gate.checkAndAwait(
                actionName = "shell",
                detail = "pm uninstall com.example.app",
                assessment = riskyAssessment,
                securityMode = SecurityMode.ASK_RISKY,
                backendLabel = "Shizuku",
            )
        }
        advanceUntilIdle()

        assertEquals(1, gate.pendingRequests.value.size)
        val req = gate.pendingRequests.value.first()
        assertEquals(RiskLevel.HIGH, req.riskLevel)

        gate.resolve(req.id, ConfirmationDecision.ALLOW_SESSION)
        assertEquals(ConfirmationDecision.ALLOW_SESSION, deferred.await())
        assertTrue(gate.pendingRequests.value.isEmpty())

        // Second identical request should be auto-approved for the session
        val secondDecision = gate.checkAndAwait(
            actionName = "shell",
            detail = "pm uninstall com.example.app",
            assessment = riskyAssessment,
            securityMode = SecurityMode.ASK_RISKY,
            backendLabel = "Shizuku",
        )
        assertEquals(ConfirmationDecision.ALLOW_ONCE, secondDecision)

        // Clearing session approvals should require confirmation again
        gate.clearSessionApprovals()
        val thirdDeferred = async {
            gate.checkAndAwait(
                actionName = "shell",
                detail = "pm uninstall com.example.app",
                assessment = riskyAssessment,
                securityMode = SecurityMode.ASK_RISKY,
                backendLabel = "Shizuku",
            )
        }
        advanceUntilIdle()
        assertEquals(1, gate.pendingRequests.value.size)
        gate.denyAllPending()
        assertEquals(ConfirmationDecision.DENY, thirdDeferred.await())
        assertTrue(gate.pendingRequests.value.isEmpty())
    }

    @Test
    fun `ConfirmationGate AUTO_AGENT auto-allows moderate-high unless agentMarkedRisky or CRITICAL`() = runTest {
        val gate = ConfirmationGate()

        // HIGH command without agentMarkedRisky -> allowed automatically
        val highAssessment = CommandRiskClassifier.classifyShellCommand("settings put system screen_brightness 100")
        val highDecision = gate.checkAndAwait(
            actionName = "shell",
            detail = "settings put system screen_brightness 100",
            assessment = highAssessment,
            securityMode = SecurityMode.AUTO_AGENT,
            backendLabel = "Shizuku",
            agentMarkedRisky = false,
        )
        assertEquals(ConfirmationDecision.ALLOW_ONCE, highDecision)
        assertTrue(gate.pendingRequests.value.isEmpty())

        // MODERATE command WITH agentMarkedRisky -> prompts user
        val modAssessment = CommandRiskClassifier.classifyShellCommand("input tap 500 500")
        val agentFlaggedDeferred = async {
            gate.checkAndAwait(
                actionName = "shell",
                detail = "input tap 500 500",
                assessment = modAssessment,
                securityMode = SecurityMode.AUTO_AGENT,
                backendLabel = "Shizuku",
                agentMarkedRisky = true,
                agentRiskReason = "Tapping confirm purchase button",
            )
        }
        advanceUntilIdle()
        assertEquals(1, gate.pendingRequests.value.size)
        assertEquals("Tapping confirm purchase button", gate.pendingRequests.value.first().reason)
        gate.resolve(gate.pendingRequests.value.first().id, ConfirmationDecision.DENY)
        assertEquals(ConfirmationDecision.DENY, agentFlaggedDeferred.await())

        // CRITICAL command even with agentMarkedRisky == false -> hard-guarded, prompts user
        val critAssessment = CommandRiskClassifier.classifyShellCommand("rm -rf /")
        val critDeferred = async {
            gate.checkAndAwait(
                actionName = "shell",
                detail = "rm -rf /",
                assessment = critAssessment,
                securityMode = SecurityMode.AUTO_AGENT,
                backendLabel = "Root",
                agentMarkedRisky = false,
            )
        }
        advanceUntilIdle()
        assertEquals(1, gate.pendingRequests.value.size)
        assertEquals(RiskLevel.CRITICAL, gate.pendingRequests.value.first().riskLevel)
        gate.resolve(gate.pendingRequests.value.first().id, ConfirmationDecision.ALLOW_ONCE)
        assertEquals(ConfirmationDecision.ALLOW_ONCE, critDeferred.await())
    }
}
