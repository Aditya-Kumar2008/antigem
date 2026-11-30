package ai.antigem.debug

import ai.antigem.data.agent.claude.ClaudeTranscript
import ai.antigem.data.agent.opencode.OpenCodeTranscript
import ai.antigem.data.remote.core.hubws.HubProtoJson
import ai.antigem.domain.chat.TrajectoryEngine
import ai.antigem.domain.model.ChatMessage
import exa.language_server_pb.Step
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Debug builds only. Turns a saved chat into the messages the chat screen shows, through the app's real parsers,
 * without an agent, the bridge or a login:
 *
 * - Claude Code: JSONL, one entry per line. History lines (as `~/.claude/projects/…/<id>.jsonl`) go through
 *   [ClaudeTranscript.applyHistory]; stream-json lines (they carry `session_id`) through [ClaudeTranscript.applyLive].
 * - OpenCode: `{"items": [...]}`, the stored messages as `/session/{id}/message` returns them.
 * - Antigravity: `{"steps": [...]}`, proto3 JSON `Step`s (proto field names and enum names are accepted).
 */
object FixtureLoader {
    enum class Host { CLAUDE, OPENCODE, ANTIGRAVITY }

    class Loaded(val name: String, val host: Host, val messages: List<ChatMessage>, val note: String)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private const val ID = "fixture"

    fun load(name: String, text: String): Loaded {
        val trimmed = text.trim()
        if (trimmed.startsWith("{") && !trimmed.contains("\n{")) {
            val root = json.parseToJsonElement(trimmed).jsonObject
            (root["steps"] as? JsonArray)?.let { return antigravity(name, it) }
            (root["items"] as? JsonArray)?.let { return opencode(name, it) }
        }
        return claude(name, trimmed)
    }

    private fun claude(name: String, text: String): Loaded {
        val lines = text.lines().filter { it.isNotBlank() }.mapNotNull {
            runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull()
        }
        val live = lines.any { "session_id" in it || it["type"]?.jsonPrimitive?.contentOrNull in setOf("stream_event", "result") }
        val t = ClaudeTranscript().apply { reset(ID) }
        if (live) {
            lines.forEach { t.applyLive(it) }
        } else {
            lines.forEach { t.applyHistory(it) }
            t.finishHistory()
        }
        return Loaded(name, Host.CLAUDE, t.toChatMessages(), "${lines.size} line(s) · ${if (live) "live stream" else "history"}")
    }

    private fun opencode(name: String, items: JsonArray): Loaded {
        val objs = items.mapNotNull { it as? JsonObject }
        val t = OpenCodeTranscript(ID)
        t.loadHistory(objs, active = false)
        return Loaded(name, Host.OPENCODE, t.toChatMessages(ID), "${objs.size} stored message(s)")
    }

    private fun antigravity(name: String, stepsJson: JsonArray): Loaded {
        val steps = stepsJson.map { HubProtoJson.decode(Step.ADAPTER, it.toString()) }
        val msgs = TrajectoryEngine().ingestStepsDirect(steps, ID)
        return Loaded(name, Host.ANTIGRAVITY, msgs, "${steps.size} step(s)")
    }
}
