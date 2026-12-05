package ai.antigem.data.teams.mcp

import ai.antigem.data.teams.Access
import ai.antigem.data.teams.TeamCore
import ai.antigem.domain.model.AgentKind
import org.json.JSONArray
import org.json.JSONObject

/**
 * Debug builds only (`/team/admin`): drive Teams over adb before its screens exist (Phase 0 and later phone tests).
 * Never in release builds (TeamMcp refuses the path there).
 */
object TeamAdminTools {

    const val INSTRUCTIONS = "Debug tools for testing AntiGem Teams: create members, talk to them, read the hidden-chat gate."

    fun tools(): JSONArray = JSONArray().apply {
        put(tool("team_admin_list", "Members, teams and every member session."))
        put(tool("team_admin_create_member", "Create a member.", listOf("name", "agent"),
            "name" to "string", "agent" to "string", "role" to "string", "about" to "string", "model" to "string",
            "effort" to "string", "soul" to "string", "access" to "string", "folder" to "string"))
        put(tool("team_admin_delete_member", "Delete a member (its chats stay in their agents).", listOf("member"), "member" to "string"))
        put(tool("team_admin_dm", "Send a DM to a member and wait for its answer.", listOf("member", "text"),
            "member" to "string", "text" to "string", "new_topic" to "boolean", "allow_global" to "boolean"))
        put(tool("team_admin_health", "Can a member work now?", listOf("member"), "member" to "string"))
        put(tool("team_admin_create_team", "Create a team (its chat comes with it).", listOf("name"),
            "name" to "string", "purpose" to "string", "lead" to "string", "members" to "string"))
        put(tool("team_admin_create_group", "Create a group chat of the user and members (comma separated).", listOf("members"),
            "title" to "string", "members" to "string", "host" to "string"))
        put(tool("team_admin_chats", "Every Teams chat (groups, team chats, side chats)."))
        put(tool("team_admin_task_create", "The user gives a task (to a member or team; card in chat when given).", listOf("to", "brief"),
            "to" to "string", "title" to "string", "brief" to "string", "done_when" to "string", "reviewer" to "string", "chat" to "string"))
        put(tool("team_admin_tasks", "Every task with its status, note, evidence and result."))
        put(tool("team_admin_task_do", "answer / cancel / retry / reassign a task.", listOf("task", "action"),
            "task" to "string", "action" to "string", "text" to "string"))
        put(tool("team_admin_life", "A member's life log, newest first.", listOf("member"), "member" to "string", "limit" to "number"))
        put(tool("team_admin_chat_post", "The user writes in a chat (by id or title).", listOf("chat", "text"), "chat" to "string", "text" to "string"))
        put(tool("team_admin_chat_read", "A chat's lines, and who speaks now.", listOf("chat"), "chat" to "string", "after" to "number"))
        put(tool("team_admin_gate", "The hidden-chat gate: team chat ids, which are kept out of the chat list, and whether a native id is listed.",
            emptyList(), "native_id" to "string"))
    }

    private fun tool(name: String, description: String, required: List<String> = emptyList(), vararg props: Pair<String, String>) = JSONObject().apply {
        put("name", name)
        put("description", description)
        put("inputSchema", JSONObject().put("type", "object").put("properties", JSONObject().apply {
            props.forEach { (k, t) -> put(k, JSONObject().put("type", t)) }
        }).apply { if (required.isNotEmpty()) put("required", JSONArray(required)) })
    }

    suspend fun call(name: String, a: JSONObject): JSONObject {
        if (!TeamCore.attached) return TeamTools.refuse("Teams is not ready (open the app first).")
        return when (name) {
            "team_admin_list" -> TeamTools.text(JSONObject().apply {
                put("members", JSONArray().apply {
                    TeamCore.members.value.forEach { m ->
                        put(JSONObject().put("id", m.id).put("name", m.name).put("agent", m.agent).put("model", m.talk.model)
                            .put("effort", m.talk.effort).put("access", m.access).put("state", TeamCore.stateLine(m.id))
                            .put("sessions", JSONArray().apply {
                                TeamCore.sessionsOf(m.id).forEach { s ->
                                    put(JSONObject().put("id", s.id).put("native", s.nativeChatId).put("place", s.place).put("listed", s.listed))
                                }
                            }))
                    }
                })
                put("teams", JSONArray().apply { TeamCore.teams.value.forEach { put(JSONObject().put("id", it.id).put("name", it.name)) } })
            }.toString(2))
            "team_admin_create_member" -> {
                val agent = runCatching { AgentKind.valueOf(a.optString("agent").uppercase()) }.getOrNull()
                    ?: return TeamTools.refuse("agent must be one of CLAUDE, CODEX, OPENCODE, AGY, DSH")
                TeamCore.createMember(TeamCore.NewMember(
                    name = a.optString("name"), agent = agent, role = a.optString("role"), about = a.optString("about"),
                    model = a.optString("model"), effort = a.optString("effort"), soul = a.optString("soul"),
                    access = a.optString("access").takeIf { it in Access.ORDER } ?: Access.EDIT,
                    folder = a.optString("folder").takeIf { it.isNotBlank() }
                )).fold({ TeamTools.text("Created ${it.name} (${it.id}).") }, { TeamTools.refuse(it.message ?: "failed") })
            }
            "team_admin_delete_member" -> {
                val m = find(a.optString("member")) ?: return TeamTools.refuse("No member ${a.optString("member")}")
                TeamCore.deleteMember(m.id)
                TeamTools.text("Deleted ${m.name}.")
            }
            "team_admin_dm" -> {
                val m = find(a.optString("member")) ?: return TeamTools.refuse("No member ${a.optString("member")}")
                val r = runCatching { TeamCore.dm(m.id, a.optString("text"), a.optBoolean("new_topic"), a.optBoolean("allow_global")) }
                    .getOrElse { return TeamTools.refuse("Failed: ${it.message}") }
                TeamTools.text(JSONObject().put("status", r.status).put("text", r.text).put("error", r.error ?: JSONObject.NULL)
                    .put("session", r.sessionId ?: JSONObject.NULL).put("native", r.nativeId ?: JSONObject.NULL).put("ms", r.ms)
                    .put("listed_in_drawer", r.nativeId?.let { TeamCore.listedInDrawer(it) } ?: false).toString(2))
            }
            "team_admin_health" -> {
                val m = find(a.optString("member")) ?: return TeamTools.refuse("No member ${a.optString("member")}")
                val h = TeamCore.health(m.id)!!
                TeamTools.text(JSONObject().put("ok", h.ok).put("reason", h.reason).put("fix", h.fix.name).put("model", h.model)
                    .put("on_backup", h.onBackup).put("effort", h.effort).toString(2))
            }
            "team_admin_create_team" -> {
                val ids = a.optString("members").split(',').mapNotNull { find(it.trim())?.id }
                TeamCore.createTeam(a.optString("name"), a.optString("purpose"), find(a.optString("lead"))?.id, ids)
                    .fold({ TeamTools.text("Created team ${it.name} (${it.id}).") }, { TeamTools.refuse(it.message ?: "failed") })
            }
            "team_admin_create_group" -> {
                val ids = a.optString("members").split(',').mapNotNull { find(it.trim())?.id }
                TeamCore.createGroup(a.optString("title"), ids, find(a.optString("host"))?.id)
                    .fold({ TeamTools.text("Created group ${it.title} (${it.id}).") }, { TeamTools.refuse(it.message ?: "failed") })
            }
            "team_admin_task_create" -> {
                val chat = a.optString("chat").takeIf { it.isNotBlank() }?.let { chatOf(it)?.id }
                ai.antigem.data.teams.tasks.TaskEngine.create(ai.antigem.data.teams.tasks.TaskEngine.NewTask(requester = "user", requesterSession = null,
                    to = a.optString("to"), title = a.optString("title"), brief = a.optString("brief"),
                    doneWhen = a.optString("done_when").takeIf { it.isNotBlank() }, reviewer = a.optString("reviewer").takeIf { it.isNotBlank() },
                    cardChat = chat, userWords = a.optString("brief")))
                    .fold({ TeamTools.text("Task #${it.num} (${it.id}) given to ${ai.antigem.data.teams.tasks.TaskEngine.nameOf(it.owner)}.") },
                        { TeamTools.refuse(it.message ?: "failed") })
            }
            "team_admin_tasks" -> TeamTools.text(JSONArray().apply {
                TeamCore.db.tasks().sortedBy { it.num }.forEach { t ->
                    put(JSONObject().put("num", t.num).put("title", t.title).put("owner", ai.antigem.data.teams.tasks.TaskEngine.nameOf(t.owner))
                        .put("requester", ai.antigem.data.teams.tasks.TaskEngine.nameOf(t.requester)).put("parent", t.parent?.let { p -> TeamCore.db.task(p)?.num } ?: JSONObject.NULL)
                        .put("needs", JSONArray(t.needs.mapNotNull { TeamCore.db.task(it)?.num })).put("reviewer", t.reviewer?.let { ai.antigem.data.teams.tasks.TaskEngine.nameOf(it) } ?: JSONObject.NULL)
                        .put("status", t.status).put("note", t.note).put("attempts", t.attempts).put("rework", t.rework)
                        .put("evidence", t.evidence).put("result", t.result.take(300)))
                }
            }.toString(2))
            "team_admin_task_do" -> {
                val t = a.optString("task").removePrefix("#").toIntOrNull()?.let { TeamCore.db.taskByNum(it) } ?: return TeamTools.refuse("No task")
                val e = ai.antigem.data.teams.tasks.TaskEngine
                when (a.optString("action")) {
                    "answer" -> e.answer(t, a.optString("text"), "user")
                    "cancel" -> e.cancel(t.id)
                    "retry" -> e.retry(t.id)
                    "reassign" -> e.reassign(t.id, a.optString("text")).onFailure { return TeamTools.refuse(it.message ?: "failed") }
                    else -> return TeamTools.refuse("action: answer, cancel, retry, reassign")
                }
                TeamTools.text("OK")
            }
            "team_admin_life" -> {
                val m = find(a.optString("member")) ?: return TeamTools.refuse("No member ${a.optString("member")}")
                TeamTools.text(TeamCore.lifeOf(m.id, a.optInt("limit", 20)).joinToString("\n") { "${it.seq} ${it.place} · ${it.text}" })
            }
            "team_admin_chats" -> TeamTools.text(JSONArray().apply {
                TeamCore.chats().forEach { ch ->
                    put(JSONObject().put("id", ch.id).put("kind", ch.kind).put("title", ch.title)
                        .put("members", JSONArray(ch.memberIds.mapNotNull { id -> TeamCore.member(id)?.name })).put("host", TeamCore.member(ch.hostId)?.name ?: JSONObject.NULL)
                        .put("unread", TeamCore.unread(ch)))
                }
            }.toString(2))
            "team_admin_chat_post" -> {
                val ch = chatOf(a.optString("chat")) ?: return TeamTools.refuse("No chat ${a.optString("chat")}")
                ai.antigem.data.teams.chats.ChatEngine.postUser(ch.id, a.optString("text"))
                TeamTools.text("Posted in ${ch.title}.")
            }
            "team_admin_chat_read" -> {
                val ch = chatOf(a.optString("chat")) ?: return TeamTools.refuse("No chat ${a.optString("chat")}")
                val after = a.optLong("after", 0)
                TeamTools.text(JSONObject().put("speaking", TeamCore.member(ai.antigem.data.teams.chats.ChatEngine.speaking.value[ch.id])?.name ?: JSONObject.NULL)
                    .put("queued", JSONArray(ai.antigem.data.teams.chats.ChatEngine.queued.value[ch.id].orEmpty()))
                    .put("lines", JSONArray().apply {
                        TeamCore.lines(ch.id).filter { it.seq > after }.forEach { l ->
                            put(JSONObject().put("seq", l.seq).put("who", when (l.speaker) { "user", "core" -> l.speaker; else -> TeamCore.member(l.speaker)?.name ?: l.speaker })
                                .put("level", l.level).put("text", l.text).put("digest", l.digest ?: JSONObject.NULL))
                        }
                    }).toString(2))
            }
            "team_admin_gate" -> {
                val (team, hidden) = TeamCore.hiddenSnapshot()
                TeamTools.text(JSONObject().put("team", JSONArray(team.toList())).put("hidden_from_list", JSONArray(hidden.toList())).apply {
                    a.optString("native_id").takeIf { it.isNotBlank() }?.let { put("listed_in_drawer", TeamCore.listedInDrawer(it)) }
                }.toString(2))
            }
            else -> TeamTools.refuse("Unknown tool $name")
        }
    }

    private fun find(key: String) = TeamCore.members.value.firstOrNull { it.id == key || it.name.equals(key, true) }

    private fun chatOf(key: String) = TeamCore.chats().firstOrNull { it.id == key || it.title.equals(key, true) }
}
