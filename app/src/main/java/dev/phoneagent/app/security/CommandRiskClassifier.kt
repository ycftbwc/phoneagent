package dev.phoneagent.app.security

enum class RiskLevel {
    SAFE,
    MODERATE,
    HIGH,
    CRITICAL,
}

data class RiskAssessment(
    val level: RiskLevel,
    val isWhitelisted: Boolean,
    val reason: String,
    val normalizedCommand: String,
)

object CommandRiskClassifier {

    private val SAFE_TOOL_NAMES = setOf(
        "volume_control",
        "set_volume",
        "get_volume",
        "media_control",
        "set_flashlight",
        "set_alarm",
        "set_timer",
        "get_device_status",
        "list_apps",
        "launch_app",
        "open_url",
        "get_battery",
        "search_contacts",
        "query_calendar",
        "read_notifications",
        "get_screen_ui",
        "see_screen",
        "set_dnd",
        "set_brightness",
        "toggle_connectivity",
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
        "close_assistant",
        "world_clock",
        "stopwatch",
        "sleep_timer",
        "flashlight_brightness",
        "spell_nato",
        "writing_tools",
        "safari_ai_tools",
        "manage_my_card",
        "search_personal_context",
        "get_call_context",
        "organize_reminders_calendar",
        "notification_intelligence",
        "manage_parked_car",
        "navigate_with_options",
        "accessibility_reader",
        "manage_multi_timers",
        "set_repeating_alarm",
        "manage_vocal_shortcuts",
        "device_help",
    )

    private val HIGH_RISK_TOOL_NAMES = setOf(
        "place_call",
        "send_sms",
        "reply_to_notification",
        "emergency_check_in",
    )

    private val MODERATE_TOOL_NAMES = setOf(
        "add_calendar_event",
        "send_app_message",
        "manage_calendar",
        "phone_call_action",
        "smart_home_control",
        "custom_mcp_call",
        "launch_app_activity",
        "focus_profile",
        "call_audio_route",
        "screen_record",
        "manage_excluded_apps",
        "extended_system_control",
    )

    private val SIMPLE_READONLY_COMMANDS = setOf(
        "getprop",
        "uname",
        "uptime",
        "id",
        "whoami",
        "df",
        "free",
        "ps",
        "ls",
        "stat",
        "which",
        "pwd",
        "echo",
    )

    private val SAFE_DUMPSYS_SERVICES = setOf(
        "battery",
        "audio",
        "wifi",
        "connectivity",
        "power",
        "display",
        "notification",
        "package",
        "activity",
        "window",
        "alarm",
        "meminfo",
        "cpuinfo",
        "diskstats",
        "thermalservice",
        "bluetooth_manager",
        "telephony.registry",
        "input",
        "usb",
        "sensorservice",
        "location",
    )

    private val DUMPSYS_MUTATING_ARGS = setOf(
        "set",
        "reset",
        "unplug",
        "force-idle",
        "step",
        "enable",
        "disable",
        "kill",
        "clear",
        "flush",
        "whitelist",
        "override",
    )

    private val CMD_MUTATING_ARGS = setOf(
        "set",
        "put",
        "grant",
        "revoke",
        "uninstall",
        "install",
        "clear",
        "disable",
        "disable-user",
        "enable",
        "force-stop",
        "kill",
        "delete",
        "reset",
        "add",
        "remove",
        "create",
        "start",
        "stop",
        "collapse",
        "expand",
        "expand-notifications",
        "expand-settings",
        "click-qs",
        "send",
        "unplug",
        "override-status",
    )

    private val SAFE_CMD_SERVICES = setOf(
        "package",
        "notification",
        "audio",
        "battery",
        "thermalservice",
        "statusbar",
    )

    private val SAFE_CAT_EXACT_PATHS = setOf(
        "/proc/cpuinfo",
        "/proc/meminfo",
        "/proc/uptime",
        "/proc/loadavg",
        "/proc/version",
    )

    private val SAFE_CAT_PREFIXES = listOf(
        "/sys/class/power_supply/",
        "/sys/class/thermal/",
    )

    private val SAFE_PIPELINE_UTILITIES = setOf(
        "head",
        "tail",
        "grep",
        "egrep",
        "fgrep",
        "wc",
        "sort",
        "uniq",
        "cut",
        "tr",
        "sed",
        "awk",
    )

    private val CRITICAL_PATHS = setOf(
        "/",
        "/*",
        "/system",
        "/system/*",
        "/data",
        "/data/*",
        "/vendor",
        "/vendor/*",
        "/boot",
        "/etc",
        "/sbin",
        "/bin",
        "/usr",
        "/dev",
        "/root",
    )

    private val SYSTEM_WRITE_PREFIXES = listOf(
        "/system",
        "/data",
        "/vendor",
        "/sbin",
        "/etc",
        "/boot",
        "/root",
    )

    private val SENSITIVE_UI_KEYWORDS = listOf(
        "password",
        "passcode",
        "pin",
        "otp",
        "secret",
        "token",
        "cvv",
        "card",
        "bank",
        "transfer",
        "payment",
        "pay ",
        "delete",
        "wipe",
        "erase",
        "confirm",
    )

    private data class ParsedSegment(
        val raw: String,
        val tokens: List<String>,
        val precededByPipe: Boolean,
    )

    private data class ParseResult(
        val segments: List<ParsedSegment>,
        val hasUnclosedQuote: Boolean,
        val hasCommandSubstitution: Boolean,
        val hasOutputRedirect: Boolean,
        val hasBackgroundOperator: Boolean,
        val hasMalformedChain: Boolean,
    )

    fun classifyShellCommand(command: String): RiskAssessment {
        val trimmed = command.trim()
        val normalized = trimmed.replace(Regex("\\s+"), " ")
        if (trimmed.isEmpty()) {
            return RiskAssessment(
                level = RiskLevel.MODERATE,
                isWhitelisted = false,
                reason = "Empty shell command",
                normalizedCommand = "",
            )
        }

        val parsed = parseCommand(trimmed)
        if (parsed.hasUnclosedQuote) {
            return RiskAssessment(
                level = RiskLevel.MODERATE,
                isWhitelisted = false,
                reason = "Unclosed quote in shell command",
                normalizedCommand = normalized,
            )
        }

        // Check full command for critical / high patterns even when substitution or redirects exist
        val fullCommandCritical = detectCriticalPattern(trimmed)
        if (fullCommandCritical != null) {
            return RiskAssessment(
                level = RiskLevel.CRITICAL,
                isWhitelisted = false,
                reason = fullCommandCritical,
                normalizedCommand = normalized,
            )
        }

        if (parsed.hasMalformedChain) {
            return RiskAssessment(
                level = RiskLevel.MODERATE,
                isWhitelisted = false,
                reason = "Malformed command chaining or empty segment",
                normalizedCommand = normalized,
            )
        }

        val segmentAssessments = mutableListOf<RiskAssessment>()
        var previousWasWhitelistedProducer = false

        for ((index, segment) in parsed.segments.withIndex()) {
            val allowPipelineUtility = segment.precededByPipe && index > 0 && previousWasWhitelistedProducer
            val assessment = classifySingleSegment(segment, allowPipelineUtility)
            segmentAssessments.add(assessment)

            // A segment can act as a whitelisted producer for subsequent pipes if it is whitelisted
            previousWasWhitelistedProducer = assessment.isWhitelisted
        }

        val highest = segmentAssessments.maxByOrNull { it.level.ordinal }
            ?: RiskAssessment(RiskLevel.MODERATE, false, "No executable segments", normalized)

        if (highest.level == RiskLevel.CRITICAL) {
            return highest.copy(isWhitelisted = false, normalizedCommand = normalized)
        }

        if (parsed.hasCommandSubstitution) {
            val level = maxRisk(highest.level, RiskLevel.MODERATE)
            val reason = if (highest.level >= RiskLevel.HIGH) {
                highest.reason
            } else {
                "Command substitution (\$(...) or backticks) is not whitelisted"
            }
            return RiskAssessment(
                level = level,
                isWhitelisted = false,
                reason = reason,
                normalizedCommand = normalized,
            )
        }

        if (parsed.hasOutputRedirect) {
            val redirectRisk = assessRedirectTarget(trimmed)
            val level = maxRisk(highest.level, redirectRisk.first)
            val reason = when {
                highest.level >= RiskLevel.HIGH -> highest.reason
                redirectRisk.first >= RiskLevel.HIGH -> redirectRisk.second
                else -> "Output redirection (> / >>) is not whitelisted"
            }
            return RiskAssessment(
                level = level,
                isWhitelisted = false,
                reason = reason,
                normalizedCommand = normalized,
            )
        }

        if (parsed.hasBackgroundOperator) {
            val level = maxRisk(highest.level, RiskLevel.MODERATE)
            val reason = if (highest.level >= RiskLevel.HIGH) highest.reason else "Background execution (&) is not whitelisted"
            return RiskAssessment(
                level = level,
                isWhitelisted = false,
                reason = reason,
                normalizedCommand = normalized,
            )
        }

        val allWhitelisted = segmentAssessments.isNotEmpty() && segmentAssessments.all { it.isWhitelisted }
        if (allWhitelisted) {
            val reason = if (segmentAssessments.size > 1) {
                "Whitelisted read-only command pipeline/chain"
            } else {
                segmentAssessments.first().reason
            }
            return RiskAssessment(
                level = RiskLevel.SAFE,
                isWhitelisted = true,
                reason = reason,
                normalizedCommand = normalized,
            )
        }

        return RiskAssessment(
            level = maxRisk(highest.level, RiskLevel.MODERATE),
            isWhitelisted = false,
            reason = highest.reason,
            normalizedCommand = normalized,
        )
    }

    fun classifyToolAction(
        toolName: String,
        argsSummary: String,
        agentMarkedRisky: Boolean = false,
        agentReason: String? = null,
    ): RiskAssessment {
        val normalizedTool = toolName.trim().lowercase()
        val normalizedSummary = "$normalizedTool ${argsSummary.trim()}".trim()

        if (normalizedTool in SAFE_TOOL_NAMES) {
            if (agentMarkedRisky) {
                return RiskAssessment(
                    level = RiskLevel.MODERATE,
                    isWhitelisted = false,
                    reason = agentReason?.takeIf { it.isNotBlank() }
                        ?: "Agent flagged $normalizedTool as risky",
                    normalizedCommand = normalizedSummary,
                )
            }
            return RiskAssessment(
                level = RiskLevel.SAFE,
                isWhitelisted = true,
                reason = "Whitelisted assistant tool: $normalizedTool",
                normalizedCommand = normalizedSummary,
            )
        }

        if (normalizedTool == "toggle_system_setting") {
            val lowerArgs = argsSummary.lowercase()
            val riskyToggle = lowerArgs.contains("location") || lowerArgs.contains("hotspot")
            return RiskAssessment(
                level = if (riskyToggle) RiskLevel.MODERATE else RiskLevel.SAFE,
                isWhitelisted = !riskyToggle,
                reason = if (riskyToggle) "Toggling location/hotspot requires confirmation" else "Safe system toggle",
                normalizedCommand = normalizedSummary,
            )
        }

        if (normalizedTool == "device_power") {
            val lowerArgs = argsSummary.lowercase()
            val isRebootOrShutdown = lowerArgs.contains("reboot") || lowerArgs.contains("shutdown") || lowerArgs.contains("power_off")
            return RiskAssessment(
                level = if (isRebootOrShutdown) RiskLevel.CRITICAL else RiskLevel.MODERATE,
                isWhitelisted = false,
                reason = if (isRebootOrShutdown) "Device reboot/shutdown requires explicit confirmation" else "Device screen lock action",
                normalizedCommand = normalizedSummary,
            )
        }

        if (normalizedTool in HIGH_RISK_TOOL_NAMES) {
            return RiskAssessment(
                level = RiskLevel.HIGH,
                isWhitelisted = false,
                reason = agentReason?.takeIf { agentMarkedRisky && it.isNotBlank() }
                    ?: "External communication tool requires confirmation: $normalizedTool",
                normalizedCommand = normalizedSummary,
            )
        }

        if (normalizedTool == "ui_interact") {
            val lowerArgs = argsSummary.lowercase()
            val hasSensitiveKeyword = SENSITIVE_UI_KEYWORDS.any { lowerArgs.contains(it) }
            val level = if (hasSensitiveKeyword) RiskLevel.HIGH else RiskLevel.MODERATE
            val reason = when {
                agentMarkedRisky && !agentReason.isNullOrBlank() -> agentReason
                hasSensitiveKeyword -> "UI interaction involves potentially sensitive input or destructive action"
                else -> "UI interaction mutates screen state"
            }
            return RiskAssessment(
                level = level,
                isWhitelisted = false,
                reason = reason,
                normalizedCommand = normalizedSummary,
            )
        }

        if (normalizedTool in MODERATE_TOOL_NAMES) {
            return RiskAssessment(
                level = RiskLevel.MODERATE,
                isWhitelisted = false,
                reason = agentReason?.takeIf { agentMarkedRisky && it.isNotBlank() }
                    ?: "State-modifying assistant tool: $normalizedTool",
                normalizedCommand = normalizedSummary,
            )
        }

        return RiskAssessment(
            level = if (agentMarkedRisky) RiskLevel.HIGH else RiskLevel.MODERATE,
            isWhitelisted = false,
            reason = agentReason?.takeIf { agentMarkedRisky && it.isNotBlank() }
                ?: "Unrecognized tool action: $normalizedTool",
            normalizedCommand = normalizedSummary,
        )
    }

    private fun classifySingleSegment(
        segment: ParsedSegment,
        allowPipelineUtility: Boolean,
    ): RiskAssessment {
        val tokens = segment.tokens
        if (tokens.isEmpty()) {
            return RiskAssessment(RiskLevel.MODERATE, false, "Empty command segment", segment.raw)
        }

        val rawLower = segment.raw.lowercase()
        val criticalReason = detectCriticalPattern(segment.raw)
        if (criticalReason != null) {
            return RiskAssessment(RiskLevel.CRITICAL, false, criticalReason, segment.raw)
        }

        var cmd = tokens[0].substringAfterLast('/').lowercase()
        var args = tokens.drop(1)

        // Unwrap busybox / toybox / env-style prefix if present (never whitelisted)
        if (cmd == "busybox" || cmd == "toybox") {
            if (args.isEmpty()) {
                return RiskAssessment(RiskLevel.MODERATE, false, "$cmd without subcommand", segment.raw)
            }
            cmd = args[0].substringAfterLast('/').lowercase()
            args = args.drop(1)
            val subAssessment = classifyCommandTokens(cmd, args, segment.raw, allowPipelineUtility = false)
            return subAssessment.copy(
                isWhitelisted = false,
                level = maxRisk(subAssessment.level, RiskLevel.MODERATE),
            )
        }

        return classifyCommandTokens(cmd, args, segment.raw, allowPipelineUtility)
    }

    private fun classifyCommandTokens(
        cmd: String,
        args: List<String>,
        rawSegment: String,
        allowPipelineUtility: Boolean,
    ): RiskAssessment {
        val lowerArgs = args.map { it.lowercase() }

        // Check CRITICAL commands first
        when (cmd) {
            "rm" -> {
                val hasRecursive = lowerArgs.any { it == "-r" || it == "-rf" || it == "-fr" || it == "--recursive" || (it.startsWith("-") && !it.startsWith("--") && 'r' in it) }
                val targetsCritical = lowerArgs.any { arg ->
                    !arg.startsWith("-") && CRITICAL_PATHS.any { crit ->
                        arg == crit || arg == "${crit.trimEnd('/')}/"
                    }
                }
                if (hasRecursive && targetsCritical) {
                    return RiskAssessment(RiskLevel.CRITICAL, false, "Recursive deletion of critical system/root path", rawSegment)
                }
                return RiskAssessment(RiskLevel.HIGH, false, "File deletion command (rm)", rawSegment)
            }

            "dd" -> {
                if (lowerArgs.any { it.startsWith("of=/dev/") }) {
                    return RiskAssessment(RiskLevel.CRITICAL, false, "Raw block/device write with dd", rawSegment)
                }
                return RiskAssessment(RiskLevel.HIGH, false, "Low-level disk/data copy command (dd)", rawSegment)
            }

            "mkfs", "mke2fs", "newfs_msdos", "format", "fastboot", "flash_image", "flash" -> {
                return RiskAssessment(RiskLevel.CRITICAL, false, "Filesystem formatting or flashing command ($cmd)", rawSegment)
            }
        }

        if (cmd.startsWith("mkfs.")) {
            return RiskAssessment(RiskLevel.CRITICAL, false, "Filesystem formatting command ($cmd)", rawSegment)
        }

        if (cmd == "chmod") {
            val hasRecursive = lowerArgs.any { it == "-r" || it == "--recursive" }
            val has777 = lowerArgs.any { it == "777" || it == "0777" }
            val targetsCritical = lowerArgs.any { arg ->
                !arg.startsWith("-") && CRITICAL_PATHS.any { arg == it }
            }
            if ((hasRecursive && has777 && targetsCritical) || (has777 && lowerArgs.contains("/"))) {
                return RiskAssessment(RiskLevel.CRITICAL, false, "Dangerous recursive chmod 777 on root/system path", rawSegment)
            }
            return RiskAssessment(RiskLevel.HIGH, false, "Permission modification command (chmod)", rawSegment)
        }

        if (cmd == "chown") {
            val targetsSystem = lowerArgs.any { arg ->
                !arg.startsWith("-") && SYSTEM_WRITE_PREFIXES.any { arg == it || arg.startsWith("$it/") } || arg == "/"
            }
            if (targetsSystem) {
                return RiskAssessment(RiskLevel.CRITICAL, false, "Ownership modification on system partition", rawSegment)
            }
            return RiskAssessment(RiskLevel.HIGH, false, "Ownership modification command (chown)", rawSegment)
        }

        if (cmd == "iptables" || cmd == "ip6tables") {
            if (lowerArgs.any { it == "-f" || it == "--flush" }) {
                return RiskAssessment(RiskLevel.CRITICAL, false, "Firewall flush ($cmd -F) can cause network lockout", rawSegment)
            }
            return RiskAssessment(RiskLevel.HIGH, false, "Firewall modification command ($cmd)", rawSegment)
        }

        if (cmd == "reboot") {
            if (lowerArgs.any { it in setOf("bootloader", "recovery", "edl", "download", "fastboot") }) {
                return RiskAssessment(RiskLevel.CRITICAL, false, "Reboot into bootloader/recovery mode", rawSegment)
            }
            return RiskAssessment(RiskLevel.HIGH, false, "Device reboot command", rawSegment)
        }

        // Check HIGH risk commands
        when (cmd) {
            "shutdown", "poweroff", "halt" ->
                return RiskAssessment(RiskLevel.HIGH, false, "Device power state command ($cmd)", rawSegment)

            "mount", "umount", "sqlite3", "chcon", "restorecon", "su", "sudo",
            "kill", "pkill", "killall", "svc", "insmod", "rmmod", "modprobe",
            "setenforce", "setprop" ->
                return RiskAssessment(RiskLevel.HIGH, false, "Privileged/system-mutating command ($cmd)", rawSegment)

            "mv", "cp" -> {
                val targetsSystem = lowerArgs.any { arg ->
                    !arg.startsWith("-") && SYSTEM_WRITE_PREFIXES.any { arg == it || arg.startsWith("$it/") }
                }
                return if (targetsSystem) {
                    RiskAssessment(RiskLevel.HIGH, false, "File modification into system/data partition ($cmd)", rawSegment)
                } else {
                    RiskAssessment(RiskLevel.MODERATE, false, "File copy/move command ($cmd)", rawSegment)
                }
            }

            "pm" -> return classifyPm(lowerArgs, rawSegment)
            "settings" -> return classifySettings(lowerArgs, rawSegment)
            "am" -> return classifyAm(lowerArgs, rawSegment)
            "cmd" -> return classifyCmd(lowerArgs, rawSegment)
            "dumpsys" -> return classifyDumpsys(lowerArgs, rawSegment)
            "wm" -> return classifyWm(lowerArgs, rawSegment)
            "ip" -> return classifyIp(lowerArgs, rawSegment)
            "logcat" -> return classifyLogcat(lowerArgs, rawSegment)
            "top" -> return classifyTop(lowerArgs, rawSegment)
            "ping", "ping6" -> return classifyPing(lowerArgs, rawSegment)
            "ss" -> return classifySs(lowerArgs, rawSegment)
            "netstat" -> return RiskAssessment(RiskLevel.SAFE, true, "Whitelisted read-only network stats (netstat)", rawSegment)
            "date" -> return classifyDate(lowerArgs, rawSegment)
            "cat" -> return classifyCat(args, rawSegment)
        }

        if (cmd in SIMPLE_READONLY_COMMANDS) {
            return RiskAssessment(RiskLevel.SAFE, true, "Whitelisted read-only command ($cmd)", rawSegment)
        }

        if (cmd in SAFE_PIPELINE_UTILITIES) {
            if (!allowPipelineUtility) {
                return RiskAssessment(
                    level = RiskLevel.MODERATE,
                    isWhitelisted = false,
                    reason = "Pipeline utility '$cmd' is only whitelisted after a whitelisted read-only producer",
                    normalizedCommand = rawSegment,
                )
            }
            return classifyPipelineUtility(cmd, args, rawSegment)
        }

        // Known MODERATE commands
        when (cmd) {
            "input", "uiautomator", "screencap", "screenrecord" ->
                return RiskAssessment(RiskLevel.MODERATE, false, "UI/screen command ($cmd)", rawSegment)

            "content" -> {
                val sub = lowerArgs.firstOrNull()
                return if (sub == "delete") {
                    RiskAssessment(RiskLevel.HIGH, false, "Content provider delete", rawSegment)
                } else {
                    RiskAssessment(RiskLevel.MODERATE, false, "Content provider access (content ${sub ?: ""})".trim(), rawSegment)
                }
            }

            "touch", "mkdir", "rmdir" ->
                return RiskAssessment(RiskLevel.MODERATE, false, "Filesystem mutation ($cmd)", rawSegment)
        }

        return RiskAssessment(
            level = RiskLevel.MODERATE,
            isWhitelisted = false,
            reason = "Command '$cmd' is not in the read-only whitelist",
            normalizedCommand = rawSegment,
        )
    }

    private fun classifyPm(lowerArgs: List<String>, rawSegment: String): RiskAssessment {
        val sub = lowerArgs.firstOrNull()
        return when (sub) {
            "list", "path", "dump" ->
                RiskAssessment(RiskLevel.SAFE, true, "Whitelisted read-only package query (pm $sub)", rawSegment)

            "install", "uninstall", "clear", "disable", "disable-user", "enable",
            "grant", "revoke", "hide", "unhide", "suspend", "unsuspend" ->
                RiskAssessment(RiskLevel.HIGH, false, "Package manager mutation (pm $sub)", rawSegment)

            else ->
                RiskAssessment(RiskLevel.MODERATE, false, "Non-whitelisted pm subcommand (${sub ?: "none"})", rawSegment)
        }
    }

    private fun classifySettings(lowerArgs: List<String>, rawSegment: String): RiskAssessment {
        val sub = lowerArgs.firstOrNull()
        return when (sub) {
            "get", "list" ->
                RiskAssessment(RiskLevel.SAFE, true, "Whitelisted read-only settings query (settings $sub)", rawSegment)

            "put", "delete", "reset" ->
                RiskAssessment(RiskLevel.HIGH, false, "Settings mutation (settings $sub)", rawSegment)

            else ->
                RiskAssessment(RiskLevel.MODERATE, false, "Non-whitelisted settings subcommand", rawSegment)
        }
    }

    private fun classifyAm(lowerArgs: List<String>, rawSegment: String): RiskAssessment {
        val sub = lowerArgs.firstOrNull()
        return when (sub) {
            "force-stop", "kill", "kill-all", "crash" ->
                RiskAssessment(RiskLevel.HIGH, false, "Activity manager process termination (am $sub)", rawSegment)

            "start", "startservice", "start-service", "broadcast", "instrument" ->
                RiskAssessment(RiskLevel.MODERATE, false, "Activity manager launch/broadcast (am $sub)", rawSegment)

            else ->
                RiskAssessment(RiskLevel.MODERATE, false, "Non-whitelisted am command", rawSegment)
        }
    }

    private fun classifyCmd(lowerArgs: List<String>, rawSegment: String): RiskAssessment {
        if (lowerArgs.isEmpty()) {
            return RiskAssessment(RiskLevel.MODERATE, false, "cmd without service name", rawSegment)
        }
        val service = lowerArgs[0]
        val subArgs = lowerArgs.drop(1)

        // Reject any mutating verbs anywhere in cmd args
        val mutatingArg = subArgs.firstOrNull { it in CMD_MUTATING_ARGS }
        if (mutatingArg != null) {
            return RiskAssessment(RiskLevel.HIGH, false, "Mutating cmd call ($service $mutatingArg)", rawSegment)
        }

        if (service !in SAFE_CMD_SERVICES) {
            return RiskAssessment(RiskLevel.MODERATE, false, "Service '$service' is not in cmd whitelist", rawSegment)
        }

        val sub = subArgs.firstOrNull()
        val isAllowed = when (service) {
            "package" -> sub in setOf("list", "resolve-activity", "dump", "path")
            "notification" -> sub in setOf("list", "dump")
            "audio" -> sub == null || sub.startsWith("get") || sub == "dump" || sub == "status"
            "battery" -> sub == null || sub == "get" || sub == "status" || sub == "dump"
            "thermalservice" -> sub == null || sub == "get" || sub == "status" || sub == "dump"
            "statusbar" -> sub != null && (sub.startsWith("get") || sub == "dump" || sub == "status")
            else -> false
        }

        return if (isAllowed) {
            RiskAssessment(RiskLevel.SAFE, true, "Whitelisted read-only cmd ($service)", rawSegment)
        } else {
            RiskAssessment(RiskLevel.MODERATE, false, "Non-whitelisted cmd $service subcommand", rawSegment)
        }
    }

    private fun classifyDumpsys(lowerArgs: List<String>, rawSegment: String): RiskAssessment {
        if (lowerArgs.isEmpty()) {
            return RiskAssessment(RiskLevel.MODERATE, false, "dumpsys without service name is not whitelisted", rawSegment)
        }

        val mutatingArg = lowerArgs.firstOrNull { it in DUMPSYS_MUTATING_ARGS }
        if (mutatingArg != null) {
            return RiskAssessment(RiskLevel.HIGH, false, "Mutating dumpsys argument ($mutatingArg)", rawSegment)
        }

        // Find first non-flag token as service name
        val service = lowerArgs.firstOrNull { !it.startsWith("-") }
        if (service == null || service !in SAFE_DUMPSYS_SERVICES) {
            return RiskAssessment(
                level = RiskLevel.MODERATE,
                isWhitelisted = false,
                reason = "dumpsys service '${service ?: "none"}' is not in read-only whitelist",
                normalizedCommand = rawSegment,
            )
        }

        return RiskAssessment(RiskLevel.SAFE, true, "Whitelisted read-only dumpsys ($service)", rawSegment)
    }

    private fun classifyWm(lowerArgs: List<String>, rawSegment: String): RiskAssessment {
        if (lowerArgs.size == 1 && (lowerArgs[0] == "size" || lowerArgs[0] == "density")) {
            return RiskAssessment(RiskLevel.SAFE, true, "Whitelisted read-only wm ${lowerArgs[0]}", rawSegment)
        }
        return RiskAssessment(RiskLevel.MODERATE, false, "wm with mutating or unknown arguments", rawSegment)
    }

    private fun classifyIp(lowerArgs: List<String>, rawSegment: String): RiskAssessment {
        val mutating = lowerArgs.any { it in setOf("set", "add", "del", "delete", "flush", "change", "replace", "up", "down") }
        if (mutating) {
            if (lowerArgs.contains("down") && lowerArgs.contains("link")) {
                return RiskAssessment(RiskLevel.CRITICAL, false, "Disabling network interface via ip link set down", rawSegment)
            }
            return RiskAssessment(RiskLevel.HIGH, false, "Network configuration mutation (ip)", rawSegment)
        }

        val nonFlags = lowerArgs.filter { !it.startsWith("-") }
        val obj = nonFlags.firstOrNull()
        val action = nonFlags.getOrNull(1)
        val validObj = obj in setOf("addr", "address", "a", "route", "r", "link", "l")
        val validAction = action == null || action == "show" || action == "list" || action == "dev"
        return if (validObj && validAction) {
            RiskAssessment(RiskLevel.SAFE, true, "Whitelisted read-only ip query", rawSegment)
        } else {
            RiskAssessment(RiskLevel.MODERATE, false, "Non-whitelisted ip subcommand", rawSegment)
        }
    }

    private fun classifyLogcat(lowerArgs: List<String>, rawSegment: String): RiskAssessment {
        if (lowerArgs.any { it == "-c" || it == "--clear" }) {
            return RiskAssessment(RiskLevel.MODERATE, false, "logcat -c clears system logs", rawSegment)
        }
        val hasDumpFlag = lowerArgs.any { it == "-d" || (it.startsWith("-") && !it.startsWith("--") && 'd' in it) }
        return if (hasDumpFlag) {
            RiskAssessment(RiskLevel.SAFE, true, "Whitelisted non-blocking logcat -d", rawSegment)
        } else {
            RiskAssessment(RiskLevel.MODERATE, false, "logcat without -d blocks indefinitely", rawSegment)
        }
    }

    private fun classifyTop(lowerArgs: List<String>, rawSegment: String): RiskAssessment {
        val hasBatchOrCount = lowerArgs.any { it == "-b" || it == "-n1" } ||
            lowerArgs.windowed(2).any { (a, b) -> a == "-n" && (b.toIntOrNull() ?: 99) <= 5 }
        return if (hasBatchOrCount) {
            RiskAssessment(RiskLevel.SAFE, true, "Whitelisted bounded top", rawSegment)
        } else {
            RiskAssessment(RiskLevel.MODERATE, false, "top without -n 1 or -b blocks indefinitely", rawSegment)
        }
    }

    private fun classifyPing(lowerArgs: List<String>, rawSegment: String): RiskAssessment {
        val hasCount = lowerArgs.any { it.startsWith("-c") && it.length > 2 } ||
            lowerArgs.windowed(2).any { (a, b) -> a == "-c" && b.toIntOrNull() != null }
        return if (hasCount) {
            RiskAssessment(RiskLevel.SAFE, true, "Whitelisted bounded ping -c", rawSegment)
        } else {
            RiskAssessment(RiskLevel.MODERATE, false, "ping without -c runs indefinitely", rawSegment)
        }
    }

    private fun classifySs(lowerArgs: List<String>, rawSegment: String): RiskAssessment {
        if (lowerArgs.any { it == "-k" || it == "--kill" }) {
            return RiskAssessment(RiskLevel.HIGH, false, "ss -K terminates sockets", rawSegment)
        }
        return RiskAssessment(RiskLevel.SAFE, true, "Whitelisted read-only socket stats (ss)", rawSegment)
    }

    private fun classifyDate(lowerArgs: List<String>, rawSegment: String): RiskAssessment {
        if (lowerArgs.any { it == "-s" || it.startsWith("--set") }) {
            return RiskAssessment(RiskLevel.HIGH, false, "Setting system date/time", rawSegment)
        }
        return RiskAssessment(RiskLevel.SAFE, true, "Whitelisted read-only date", rawSegment)
    }

    private fun classifyCat(args: List<String>, rawSegment: String): RiskAssessment {
        val paths = args.filter { !it.startsWith("-") }
        if (paths.isEmpty()) {
            return RiskAssessment(RiskLevel.MODERATE, false, "cat without file path", rawSegment)
        }
        val allSafe = paths.all { path ->
            !path.contains("..") && (
                path in SAFE_CAT_EXACT_PATHS ||
                    SAFE_CAT_PREFIXES.any { prefix -> path.startsWith(prefix) && path.length > prefix.length }
                )
        }
        return if (allSafe) {
            RiskAssessment(RiskLevel.SAFE, true, "Whitelisted read-only /proc or /sys inspection", rawSegment)
        } else {
            RiskAssessment(RiskLevel.MODERATE, false, "cat on non-whitelisted path", rawSegment)
        }
    }

    private fun classifyPipelineUtility(
        cmd: String,
        args: List<String>,
        rawSegment: String,
    ): RiskAssessment {
        val lowerArgs = args.map { it.lowercase() }
        val joined = lowerArgs.joinToString(" ")

        when (cmd) {
            "tail" -> {
                if (lowerArgs.any { it == "-f" || it == "--follow" || it == "-F".lowercase() }) {
                    return RiskAssessment(RiskLevel.MODERATE, false, "tail -f blocks indefinitely", rawSegment)
                }
            }

            "sort" -> {
                if (lowerArgs.any { it == "-o" || it.startsWith("--output") }) {
                    return RiskAssessment(RiskLevel.MODERATE, false, "sort -o writes output to a file", rawSegment)
                }
            }

            "sed" -> {
                if (lowerArgs.any { it == "-i" || it.startsWith("-i") || it.startsWith("--in-place") }) {
                    return RiskAssessment(RiskLevel.HIGH, false, "sed -i modifies files in place", rawSegment)
                }
                if (!lowerArgs.any { it == "-n" || it == "--quiet" || it == "--silent" }) {
                    return RiskAssessment(RiskLevel.MODERATE, false, "Only sed -n is whitelisted in pipelines", rawSegment)
                }
                if (Regex("""(?i)\b[ew]\b|/[ew]\b""").containsMatchIn(joined)) {
                    return RiskAssessment(RiskLevel.HIGH, false, "sed execute/write command is not allowed", rawSegment)
                }
            }

            "awk" -> {
                if (joined.contains("system(") || joined.contains("getline") || joined.contains(">") || joined.contains("|")) {
                    return RiskAssessment(RiskLevel.HIGH, false, "awk with system()/getline/redirection is not allowed", rawSegment)
                }
            }
        }

        return RiskAssessment(RiskLevel.SAFE, true, "Whitelisted pipeline utility ($cmd)", rawSegment)
    }

    private fun detectCriticalPattern(raw: String): String? {
        val lower = raw.lowercase()
        if (Regex("""\brm\s+(?:[^\n;|&)`"']*\s)?(?:-[a-z]*r[a-z]*|--recursive)\b(?:\s+[^\s;|&)`"']+)*\s+(/\*?|/system/?|/data/?|/vendor/?|/boot/?|/etc/?)(?=\s|$|\)|`|;|"|')""").containsMatchIn(lower)) {
            return "Recursive deletion of critical system/root path"
        }
        if (Regex("""\bdd\b.*\bof=/dev/""").containsMatchIn(lower)) {
            return "Raw block device write with dd"
        }
        if (Regex("""\b(mkfs(\.\w+)?|mke2fs|fastboot|flash_image)\b""").containsMatchIn(lower)) {
            return "Filesystem formatting or flashing command"
        }
        if (Regex("""\breboot\s+(bootloader|recovery|edl|download|fastboot)\b""").containsMatchIn(lower)) {
            return "Reboot into bootloader/recovery mode"
        }
        if (Regex("""\bchmod\s+(-r\s+)?0?777\s+/(\s|$)""").containsMatchIn(lower)) {
            return "Dangerous chmod 777 on root directory"
        }
        if (Regex("""\bip6?tables\s+(-f|--flush)\b""").containsMatchIn(lower)) {
            return "Firewall flush can cause network lockout"
        }
        return null
    }

    private fun assessRedirectTarget(raw: String): Pair<RiskLevel, String> {
        val lower = raw.lowercase()
        val targetsCritical = listOf("/dev/", "/system", "/vendor", "/boot").any { lower.contains("> $it") || lower.contains(">$it") }
        if (targetsCritical) {
            return RiskLevel.HIGH to "Output redirection to protected system/device path"
        }
        return RiskLevel.MODERATE to "Output redirection (> / >>) is not whitelisted"
    }

    private fun maxRisk(a: RiskLevel, b: RiskLevel): RiskLevel =
        if (a.ordinal >= b.ordinal) a else b

    private fun parseCommand(command: String): ParseResult {
        val segments = mutableListOf<ParsedSegment>()
        val current = StringBuilder()

        var inSingleQuote = false
        var inDoubleQuote = false
        var hasCommandSubstitution = false
        var hasOutputRedirect = false
        var hasBackgroundOperator = false
        var hasMalformedChain = false
        var nextPrecededByPipe = false
        var expectSegment = false

        fun flushSegment() {
            val rawSeg = current.toString().trim()
            current.clear()
            if (rawSeg.isEmpty()) {
                hasMalformedChain = true
            } else {
                segments.add(
                    ParsedSegment(
                        raw = rawSeg,
                        tokens = tokenizeSegment(rawSeg),
                        precededByPipe = nextPrecededByPipe,
                    )
                )
            }
        }

        var i = 0
        val len = command.length
        while (i < len) {
            val c = command[i]
            when {
                inSingleQuote -> {
                    if (c == '\'') {
                        inSingleQuote = false
                    }
                    current.append(c)
                    i++
                }

                inDoubleQuote -> {
                    if (c == '\\' && i + 1 < len) {
                        current.append(c).append(command[i + 1])
                        i += 2
                    } else {
                        if (c == '"') {
                            inDoubleQuote = false
                        } else if (c == '`') {
                            hasCommandSubstitution = true
                        } else if (c == '$' && i + 1 < len && command[i + 1] == '(') {
                            hasCommandSubstitution = true
                        }
                        current.append(c)
                        i++
                    }
                }

                else -> {
                    when {
                        c == '\\' && i + 1 < len -> {
                            current.append(c).append(command[i + 1])
                            i += 2
                        }

                        c == '\'' -> {
                            inSingleQuote = true
                            current.append(c)
                            i++
                        }

                        c == '"' -> {
                            inDoubleQuote = true
                            current.append(c)
                            i++
                        }

                        c == '`' -> {
                            hasCommandSubstitution = true
                            current.append(c)
                            i++
                        }

                        c == '$' && i + 1 < len && command[i + 1] == '(' -> {
                            hasCommandSubstitution = true
                            current.append(c)
                            i++
                        }

                        (c == '<' || c == '>') && i + 1 < len && command[i + 1] == '(' -> {
                            hasCommandSubstitution = true
                            current.append(c)
                            i++
                        }

                        c == '>' -> {
                            hasOutputRedirect = true
                            current.append(c)
                            i++
                        }

                        c == '&' && i + 1 < len && command[i + 1] == '&' -> {
                            flushSegment()
                            nextPrecededByPipe = false
                            expectSegment = true
                            i += 2
                        }

                        c == '|' && i + 1 < len && command[i + 1] == '|' -> {
                            flushSegment()
                            nextPrecededByPipe = false
                            expectSegment = true
                            i += 2
                        }

                        c == '|' -> {
                            flushSegment()
                            nextPrecededByPipe = true
                            expectSegment = true
                            i++
                        }

                        c == ';' || c == '\n' || c == '\r' -> {
                            if (current.isNotBlank() || expectSegment) {
                                flushSegment()
                            }
                            nextPrecededByPipe = false
                            expectSegment = (c == ';')
                            if (c == '\r' && i + 1 < len && command[i + 1] == '\n') {
                                i += 2
                            } else {
                                i++
                            }
                        }

                        c == '&' -> {
                            val prevIsRedirect = current.isNotEmpty() && current[current.length - 1] == '>'
                            if (prevIsRedirect) {
                                current.append(c)
                                i++
                            } else {
                                hasBackgroundOperator = true
                                flushSegment()
                                nextPrecededByPipe = false
                                expectSegment = false
                                i++
                            }
                        }

                        else -> {
                            current.append(c)
                            i++
                        }
                    }
                }
            }
        }

        if (inSingleQuote || inDoubleQuote) {
            return ParseResult(
                segments = emptyList(),
                hasUnclosedQuote = true,
                hasCommandSubstitution = hasCommandSubstitution,
                hasOutputRedirect = hasOutputRedirect,
                hasBackgroundOperator = hasBackgroundOperator,
                hasMalformedChain = false,
            )
        }

        if (current.isNotBlank() || expectSegment) {
            flushSegment()
        }

        return ParseResult(
            segments = segments,
            hasUnclosedQuote = false,
            hasCommandSubstitution = hasCommandSubstitution,
            hasOutputRedirect = hasOutputRedirect,
            hasBackgroundOperator = hasBackgroundOperator,
            hasMalformedChain = hasMalformedChain,
        )
    }

    private fun tokenizeSegment(segment: String): List<String> {
        val tokens = mutableListOf<String>()
        val token = StringBuilder()
        var inSingle = false
        var inDouble = false
        var hasTokenContent = false

        var i = 0
        val len = segment.length
        while (i < len) {
            val c = segment[i]
            when {
                inSingle -> {
                    if (c == '\'') {
                        inSingle = false
                    } else {
                        token.append(c)
                    }
                    i++
                }

                inDouble -> {
                    if (c == '\\' && i + 1 < len) {
                        token.append(segment[i + 1])
                        i += 2
                    } else if (c == '"') {
                        inDouble = false
                        i++
                    } else {
                        token.append(c)
                        i++
                    }
                }

                else -> {
                    when {
                        c.isWhitespace() -> {
                            if (hasTokenContent) {
                                tokens.add(token.toString())
                                token.clear()
                                hasTokenContent = false
                            }
                            i++
                        }

                        c == '\\' && i + 1 < len -> {
                            token.append(segment[i + 1])
                            hasTokenContent = true
                            i += 2
                        }

                        c == '\'' -> {
                            inSingle = true
                            hasTokenContent = true
                            i++
                        }

                        c == '"' -> {
                            inDouble = true
                            hasTokenContent = true
                            i++
                        }

                        else -> {
                            token.append(c)
                            hasTokenContent = true
                            i++
                        }
                    }
                }
            }
        }

        if (hasTokenContent) {
            tokens.add(token.toString())
        }
        return tokens
    }
}
