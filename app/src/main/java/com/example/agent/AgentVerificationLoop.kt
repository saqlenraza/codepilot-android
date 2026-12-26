package com.example.agent

import org.json.JSONObject

/**
 * Extracted verification-loop guardrails, loop detection, and glob matching utilities
 * used by [CodingAgentEngine] to prevent runaway repair cycles and repetitive probes.
 */
object AgentVerificationLoop {

    const val MAX_VERIFICATION_REPAIR_ATTEMPTS = 3
    const val MAX_AGENT_STEPS = 30
    const val MAX_VISUAL_INSPECTIONS_PER_TURN = 2
    const val MAX_STAGNANT_VERIFICATION_FAILS = 2
    const val MAX_TOTAL_FAILED_VERIFICATIONS = 4
    const val MAX_EDITS_PER_FILE_BEFORE_WARN = 5

    fun isRepetitiveNetworkProbe(argumentsJson: String): Boolean {
        val cmd = runCatching { JSONObject(argumentsJson).optString("command", "") }
            .getOrDefault(argumentsJson)
            .lowercase()
        return cmd.contains("curl ") || cmd.contains("wget ") ||
            cmd.contains("access-control-allow") || cmd.contains("picsum")
    }

    fun shouldHaltVerificationLoop(
        consecutiveStagnantFailures: Int,
        totalFailedVerifications: Int
    ): Boolean =
        consecutiveStagnantFailures >= MAX_STAGNANT_VERIFICATION_FAILS ||
            totalFailedVerifications >= MAX_TOTAL_FAILED_VERIFICATIONS

    fun globToRegex(glob: String): Regex {
        val clean = glob.trim().replace('\\', '/').trimStart('/')
        val sb = StringBuilder("^")
        var i = 0
        while (i < clean.length) {
            val c = clean[i]
            when {
                c == '*' && i + 1 < clean.length && clean[i + 1] == '*' -> {
                    if (i + 2 < clean.length && clean[i + 2] == '/') {
                        sb.append("(?:.*/)?")
                        i += 3
                    } else {
                        sb.append(".*")
                        i += 2
                    }
                }
                c == '*' -> {
                    sb.append("[^/]*")
                    i++
                }
                c == '?' -> {
                    sb.append("[^/]")
                    i++
                }
                c in ".+()|^$[]{}\\" -> {
                    sb.append('\\').append(c)
                    i++
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        sb.append('$')
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }
}
