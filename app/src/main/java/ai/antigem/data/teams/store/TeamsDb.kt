package ai.antigem.data.teams.store

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import ai.antigem.data.teams.TeamSession
import ai.antigem.domain.model.AgentKind
import java.io.File

/**
 * `teams.db`: everything of Teams that changes often or must survive a killed app in one piece (chats, letters,
 * sessions, tasks, life log, signals, growth, needs, routines, activity, usage). Schema: docs/teams/10-storage-and-tools.md.
 * Android's own SQLite, no extra library. The file lives in `~/.antigem/teams/` next to the Markdown files.
 */
class TeamsDb(context: Context, file: File) : SQLiteOpenHelper(context, file.absolutePath, null, VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        SCHEMA_V1.forEach { db.execSQL(it) }
        onUpgrade(db, 1, VERSION)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v2: life lines know the session they were written in ("since you were last here" leaves its own out)
        if (oldVersion < 2) db.execSQL("ALTER TABLE life ADD COLUMN sessionId TEXT")
        // v3: chats remember what the user read and who is held; lines know the user message (round) they answer
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE chats ADD COLUMN lastReadSeq INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE chats ADD COLUMN holds TEXT")
            db.execSQL("ALTER TABLE lines ADD COLUMN round INTEGER")
        }
        // v4: tasks know their card, where the report goes, a progress note and the user's words that started the tree
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN requesterSession TEXT")
            db.execSQL("ALTER TABLE tasks ADD COLUMN cardChat TEXT")
            db.execSQL("ALTER TABLE tasks ADD COLUMN cardSeq INTEGER")
            db.execSQL("ALTER TABLE tasks ADD COLUMN note TEXT")
            db.execSQL("ALTER TABLE tasks ADD COLUMN userWords TEXT")
        }
    }

    // ------------------------------------------------------------------ sessions

    fun putSession(s: TeamSession) {
        writableDatabase.insertWithOnConflict("sessions", null, ContentValues().apply {
            put("id", s.id); put("memberId", s.memberId); put("agent", s.agent.name); put("nativeChatId", s.nativeChatId)
            put("place", s.place); put("chatId", s.chatId); put("taskId", s.taskId); put("title", s.title)
            put("listed", if (s.listed) 1 else 0); put("setupHash", s.setupHash); put("contextTokens", s.contextTokens)
            put("lastLifeSeq", s.lastLifeSeq); put("freshFrom", s.freshFrom); put("freshCount", s.freshCount); put("lastLineSeq", s.lastLineSeq)
            put("archived", if (s.archived) 1 else 0); put("createdAt", s.createdAt); put("lastTurnAt", s.lastTurnAt)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun sessions(memberId: String? = null, includeArchived: Boolean = false): List<TeamSession> {
        val where = listOfNotNull(memberId?.let { "memberId = ?" }, if (includeArchived) null else "archived = 0").joinToString(" AND ")
        return readableDatabase.query("sessions", null, where.ifEmpty { null }, memberId?.let { arrayOf(it) }, null, null, "createdAt DESC")
            .use { c -> generateSequence { if (c.moveToNext()) sessionOf(c) else null }.toList() }
    }

    fun session(id: String): TeamSession? =
        readableDatabase.query("sessions", null, "id = ?", arrayOf(id), null, null, null).use { c -> if (c.moveToNext()) sessionOf(c) else null }

    fun sessionByNative(nativeChatId: String): TeamSession? =
        readableDatabase.query("sessions", null, "nativeChatId = ?", arrayOf(nativeChatId), null, null, null)
            .use { c -> if (c.moveToNext()) sessionOf(c) else null }

    /** Every native chat id Teams owns (archived ones too: they stay out of the chat list). */
    fun allNativeIds(): Pair<Set<String>, Set<String>> {
        val all = HashSet<String>()
        val listed = HashSet<String>()
        readableDatabase.rawQuery("SELECT nativeChatId, listed, archived FROM sessions", null).use { c ->
            while (c.moveToNext()) {
                all += c.getString(0)
                if (c.getInt(1) == 1 && c.getInt(2) == 0) listed += c.getString(0)
            }
        }
        return all to listed
    }

    fun deleteSessionsOf(memberId: String) {
        writableDatabase.delete("sessions", "memberId = ?", arrayOf(memberId))
    }

    private fun sessionOf(c: Cursor) = TeamSession(
        id = c.str("id"), memberId = c.str("memberId"),
        agent = runCatching { AgentKind.valueOf(c.str("agent")) }.getOrDefault(AgentKind.CLAUDE),
        nativeChatId = c.str("nativeChatId"), place = c.str("place"), chatId = c.strOrNull("chatId"), taskId = c.strOrNull("taskId"),
        title = c.str("title"), listed = c.int("listed") == 1, setupHash = c.str("setupHash"), contextTokens = c.long("contextTokens"),
        lastLifeSeq = c.long("lastLifeSeq"), freshFrom = c.strOrNull("freshFrom"), freshCount = c.int("freshCount"), lastLineSeq = c.long("lastLineSeq"),
        archived = c.int("archived") == 1, createdAt = c.long("createdAt"), lastTurnAt = c.long("lastTurnAt")
    )

    // ------------------------------------------------------------------ chats and lines (docs/teams/03-conversations.md)

    fun putChat(c: ai.antigem.data.teams.TeamChat) {
        writableDatabase.insertWithOnConflict("chats", null, ContentValues().apply {
            put("id", c.id); put("kind", c.kind); put("title", c.title); put("memberIds", c.memberIds.joinToString(","))
            put("hostId", c.hostId); put("teamId", c.teamId); put("mutedUntil", c.mutedUntil); put("notifyMode", c.notifyMode)
            put("lastReadSeq", c.lastReadSeq); put("holds", c.holds.joinToString(","))
            put("createdAt", c.createdAt); put("updatedAt", c.updatedAt)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun chats(): List<ai.antigem.data.teams.TeamChat> =
        readableDatabase.query("chats", null, null, null, null, null, "updatedAt DESC").use { c -> generateSequence { if (c.moveToNext()) chatOf(c) else null }.toList() }

    fun chat(id: String): ai.antigem.data.teams.TeamChat? =
        readableDatabase.query("chats", null, "id = ?", arrayOf(id), null, null, null).use { c -> if (c.moveToNext()) chatOf(c) else null }

    fun deleteChat(id: String) {
        writableDatabase.delete("lines", "chatId = ?", arrayOf(id))
        writableDatabase.delete("chats", "id = ?", arrayOf(id))
    }

    private fun chatOf(c: Cursor) = ai.antigem.data.teams.TeamChat(
        id = c.str("id"), kind = c.str("kind"), title = c.str("title"),
        memberIds = c.str("memberIds").split(',').filter { it.isNotBlank() }, hostId = c.strOrNull("hostId"), teamId = c.strOrNull("teamId"),
        mutedUntil = c.long("mutedUntil"), notifyMode = c.strOrNull("notifyMode") ?: "default", lastReadSeq = c.long("lastReadSeq"),
        holds = (c.strOrNull("holds") ?: "").split(',').filter { it.isNotBlank() }.toSet(),
        createdAt = c.long("createdAt"), updatedAt = c.long("updatedAt")
    )

    /** Appends a line; returns its seq. */
    fun addLine(l: ai.antigem.data.teams.ChatLine): Long = writableDatabase.insert("lines", null, ContentValues().apply {
        put("chatId", l.chatId); put("speaker", l.speaker); put("text", l.text); l.replyTo?.let { put("replyTo", it) }
        put("mentions", l.mentions.joinToString(",")); put("digest", l.digest); put("taskRef", l.taskRef); put("reactions", l.reactions)
        put("level", l.level); l.round?.let { put("round", it) }; put("createdAt", l.createdAt)
    })

    /** Lines of [chatId] after [afterSeq], oldest first (at most [limit] of the newest). */
    fun lines(chatId: String, afterSeq: Long = 0, limit: Int = 500): List<ai.antigem.data.teams.ChatLine> =
        readableDatabase.rawQuery("SELECT * FROM lines WHERE chatId = ? AND seq > ? ORDER BY seq DESC LIMIT ?",
            arrayOf(chatId, afterSeq.toString(), limit.toString())).use { c -> generateSequence { if (c.moveToNext()) lineOf(c) else null }.toList() }.reversed()

    fun lastLineSeq(chatId: String): Long =
        readableDatabase.rawQuery("SELECT MAX(seq) FROM lines WHERE chatId = ?", arrayOf(chatId)).use { c -> if (c.moveToNext()) c.getLong(0) else 0L }

    /** Lines for the user (level ≥ 1) after [afterSeq]: the unread count of a chat. */
    fun unreadFor(chatId: String, afterSeq: Long): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM lines WHERE chatId = ? AND seq > ? AND level >= 1 AND speaker != 'user'",
            arrayOf(chatId, afterSeq.toString())).use { c -> if (c.moveToNext()) c.getInt(0) else 0 }

    private fun lineOf(c: Cursor) = ai.antigem.data.teams.ChatLine(
        seq = c.long("seq"), chatId = c.str("chatId"), speaker = c.str("speaker"), text = c.str("text"),
        replyTo = c.getColumnIndexOrThrow("replyTo").let { i -> if (c.isNull(i)) null else c.getLong(i) },
        mentions = (c.strOrNull("mentions") ?: "").split(',').filter { it.isNotBlank() }, digest = c.strOrNull("digest"),
        taskRef = c.strOrNull("taskRef"), reactions = c.strOrNull("reactions"), level = c.int("level"),
        round = c.getColumnIndexOrThrow("round").let { i -> if (c.isNull(i)) null else c.getLong(i) }, createdAt = c.long("createdAt")
    )

    fun updateLineText(seq: Long, text: String, level: Int? = null) {
        writableDatabase.update("lines", ContentValues().apply { put("text", text); level?.let { put("level", it) } }, "seq = ?", arrayOf(seq.toString()))
    }

    // ------------------------------------------------------------------ tasks (docs/teams/04-tasks.md)

    fun putTask(t: ai.antigem.data.teams.TeamTask) {
        writableDatabase.insertWithOnConflict("tasks", null, ContentValues().apply {
            put("id", t.id); put("num", t.num); put("title", t.title); put("brief", t.brief); put("doneWhen", t.doneWhen)
            put("owner", t.owner); put("team", t.team); put("requester", t.requester); put("requesterSession", t.requesterSession)
            put("cardChat", t.cardChat); t.cardSeq?.let { put("cardSeq", it) }; put("parent", t.parent); put("rootId", t.rootId)
            put("depth", t.depth); put("needs", t.needs.joinToString(",")); put("reviewer", t.reviewer); put("status", t.status)
            put("note", t.note); put("result", t.result); put("evidence", t.evidence); put("question", t.question)
            put("sessionId", t.sessionId); put("attempts", t.attempts); put("rework", t.rework); put("userWords", t.userWords)
            put("createdAt", t.createdAt); t.startedAt?.let { put("startedAt", it) }; t.doneAt?.let { put("doneAt", it) }
            put("updatedAt", t.updatedAt)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun task(id: String): ai.antigem.data.teams.TeamTask? =
        readableDatabase.query("tasks", null, "id = ?", arrayOf(id), null, null, null).use { c -> if (c.moveToNext()) taskOf(c) else null }

    fun taskByNum(num: Int): ai.antigem.data.teams.TeamTask? =
        readableDatabase.query("tasks", null, "num = ?", arrayOf(num.toString()), null, null, null).use { c -> if (c.moveToNext()) taskOf(c) else null }

    fun tasks(where: String? = null, args: Array<String>? = null, limit: Int = 500): List<ai.antigem.data.teams.TeamTask> =
        readableDatabase.query("tasks", null, where, args, null, null, "updatedAt DESC", limit.toString()).use { c ->
            generateSequence { if (c.moveToNext()) taskOf(c) else null }.toList()
        }

    fun nextTaskNum(): Int = readableDatabase.rawQuery("SELECT MAX(num) FROM tasks", null).use { c -> if (c.moveToNext()) c.getInt(0) + 1 else 1 }

    private fun taskOf(c: Cursor) = ai.antigem.data.teams.TeamTask(
        id = c.str("id"), num = c.int("num"), title = c.str("title"), brief = c.str("brief"), doneWhen = c.strOrNull("doneWhen"),
        owner = c.str("owner"), team = c.strOrNull("team"), requester = c.str("requester"), requesterSession = c.strOrNull("requesterSession"),
        cardChat = c.strOrNull("cardChat"), cardSeq = c.getColumnIndexOrThrow("cardSeq").let { i -> if (c.isNull(i)) null else c.getLong(i) },
        parent = c.strOrNull("parent"), rootId = c.str("rootId"), depth = c.int("depth"),
        needs = (c.strOrNull("needs") ?: "").split(',').filter { it.isNotBlank() }, reviewer = c.strOrNull("reviewer"), status = c.str("status"),
        note = c.strOrNull("note") ?: "", result = c.strOrNull("result") ?: "", evidence = c.strOrNull("evidence") ?: "",
        question = c.strOrNull("question"), sessionId = c.strOrNull("sessionId"), attempts = c.int("attempts"), rework = c.int("rework"),
        userWords = c.strOrNull("userWords"), createdAt = c.long("createdAt"),
        startedAt = c.getColumnIndexOrThrow("startedAt").let { i -> if (c.isNull(i)) null else c.getLong(i) },
        doneAt = c.getColumnIndexOrThrow("doneAt").let { i -> if (c.isNull(i)) null else c.getLong(i) }, updatedAt = c.long("updatedAt")
    )

    // ------------------------------------------------------------------ needs you, allow rules, usage (Phase 4)

    fun putNeed(id: String, kind: String, memberId: String?, taskId: String?, chatId: String?, payload: String, level: Int) {
        writableDatabase.insertWithOnConflict("needs", null, ContentValues().apply {
            put("id", id); put("kind", kind); put("memberId", memberId); put("taskId", taskId); put("chatId", chatId)
            put("payload", payload); put("level", level); put("createdAt", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** Open needs: (id, kind, memberId, taskId, chatId, payload, level, createdAt). */
    fun openNeeds(): List<Array<Any?>> =
        readableDatabase.rawQuery("SELECT id, kind, memberId, taskId, chatId, payload, level, createdAt FROM needs WHERE resolvedAt IS NULL ORDER BY createdAt", null).use { c ->
            generateSequence { if (c.moveToNext()) arrayOf<Any?>(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getInt(6), c.getLong(7)) else null }.toList()
        }

    fun resolveNeed(id: String) {
        writableDatabase.update("needs", ContentValues().apply { put("resolvedAt", System.currentTimeMillis()) }, "id = ?", arrayOf(id))
    }

    fun addAllow(memberId: String, key: String) {
        writableDatabase.insertWithOnConflict("allow", null, ContentValues().apply {
            put("memberId", memberId); put("key", key); put("createdAt", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun allowKeys(memberId: String): Set<String> =
        readableDatabase.rawQuery("SELECT key FROM allow WHERE memberId = ?", arrayOf(memberId)).use { c ->
            generateSequence { if (c.moveToNext()) c.getString(0) else null }.toSet()
        }

    fun allowRules(): List<Pair<String, String>> =
        readableDatabase.rawQuery("SELECT memberId, key FROM allow ORDER BY createdAt", null).use { c ->
            generateSequence { if (c.moveToNext()) c.getString(0) to c.getString(1) else null }.toList()
        }

    fun removeAllow(memberId: String, key: String) {
        writableDatabase.delete("allow", "memberId = ? AND key = ?", arrayOf(memberId, key))
    }

    /** Member turns since [since] (all, and those not the user's own work: place != dm). */
    fun turnsSince(since: Long): Pair<Int, Int> =
        readableDatabase.rawQuery("SELECT COUNT(*), SUM(CASE WHEN place = 'free' THEN 1 ELSE 0 END) FROM usage WHERE at >= ?", arrayOf(since.toString())).use { c ->
            if (c.moveToNext()) c.getInt(0) to c.getInt(1) else 0 to 0
        }

    // ------------------------------------------------------------------ letters (docs/teams/02-runtime.md § Letters)

    fun addLetter(l: ai.antigem.data.teams.Letter) {
        writableDatabase.insertWithOnConflict("letters", null, ContentValues().apply {
            put("id", l.id); put("toMember", l.to); put("kind", l.kind); put("chatId", l.chatId); put("taskId", l.taskId)
            put("fromWho", l.from); put("text", l.text); put("refs", l.replyToSession); put("priority", l.priority); put("rootId", l.rootId)
            put("createdAt", l.createdAt)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Letters not delivered yet, oldest first. */
    fun pendingLetters(): List<ai.antigem.data.teams.Letter> =
        readableDatabase.query("letters", null, "deliveredAt IS NULL", null, null, null, "createdAt ASC").use { c ->
            generateSequence {
                if (!c.moveToNext()) null else ai.antigem.data.teams.Letter(
                    id = c.str("id"), to = c.str("toMember"), kind = c.str("kind"), chatId = c.strOrNull("chatId"), taskId = c.strOrNull("taskId"),
                    from = c.str("fromWho"), text = c.str("text"), replyToSession = c.strOrNull("refs"), priority = c.int("priority"),
                    rootId = c.strOrNull("rootId"), createdAt = c.long("createdAt")
                )
            }.toList()
        }

    fun markDelivered(ids: Collection<String>) {
        val now = System.currentTimeMillis()
        ids.forEach { writableDatabase.update("letters", ContentValues().apply { put("deliveredAt", now) }, "id = ?", arrayOf(it)) }
    }

    fun dropLettersOf(memberId: String) {
        writableDatabase.delete("letters", "toMember = ? AND deliveredAt IS NULL", arrayOf(memberId))
    }

    fun activity(limit: Int = 200): List<Pair<Long, String>> =
        readableDatabase.rawQuery("SELECT at, text FROM activity ORDER BY seq DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            generateSequence { if (c.moveToNext()) c.getLong(0) to c.getString(1) else null }.toList()
        }

    // ------------------------------------------------------------------ life log, activity

    /** One life-log line ([place] = where, in words); returns its seq. */
    fun addLife(memberId: String, place: String, text: String, sessionId: String? = null, at: Long = System.currentTimeMillis()): Long =
        writableDatabase.insert("life", null, ContentValues().apply {
            put("memberId", memberId); put("at", at); put("place", place); put("text", text); put("sessionId", sessionId)
        })

    data class LifeLine(val seq: Long, val at: Long, val place: String, val text: String, val sessionId: String?)

    /** The member's life lines after [afterSeq] (oldest first), at most [limit] of the newest, leaving out [exceptSession]'s. */
    fun lifeSince(memberId: String, afterSeq: Long, limit: Int = 50, exceptSession: String? = null): List<LifeLine> =
        readableDatabase.rawQuery(
            "SELECT seq, at, place, text, sessionId FROM life WHERE memberId = ? AND seq > ? AND (sessionId IS NULL OR sessionId != ?) " +
                "ORDER BY seq DESC LIMIT ?",
            arrayOf(memberId, afterSeq.toString(), exceptSession ?: "", limit.toString())
        ).use { c ->
            generateSequence { if (c.moveToNext()) LifeLine(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getString(4)) else null }.toList()
        }.reversed()

    fun lastLifeSeq(memberId: String): Long =
        readableDatabase.rawQuery("SELECT MAX(seq) FROM life WHERE memberId = ?", arrayOf(memberId)).use { c -> if (c.moveToNext()) c.getLong(0) else 0L }

    fun addActivity(kind: String, text: String, memberId: String? = null, teamId: String? = null, chatId: String? = null, taskId: String? = null) {
        writableDatabase.insert("activity", null, ContentValues().apply {
            put("at", System.currentTimeMillis()); put("kind", kind); put("text", text)
            put("memberId", memberId); put("teamId", teamId); put("chatId", chatId); put("taskId", taskId)
        })
    }

    fun addUsage(turnId: String, memberId: String, place: String, tokensIn: Long, tokensOut: Long, tokensCached: Long, cost: Double?) {
        writableDatabase.insert("usage", null, ContentValues().apply {
            put("turnId", turnId); put("memberId", memberId); put("place", place); put("tokensIn", tokensIn)
            put("tokensOut", tokensOut); put("tokensCached", tokensCached); cost?.let { put("cost", it) }; put("at", System.currentTimeMillis())
        })
    }

    private fun Cursor.str(col: String): String = getString(getColumnIndexOrThrow(col)) ?: ""
    private fun Cursor.strOrNull(col: String): String? = getString(getColumnIndexOrThrow(col))
    private fun Cursor.int(col: String): Int = getInt(getColumnIndexOrThrow(col))
    private fun Cursor.long(col: String): Long = getLong(getColumnIndexOrThrow(col))

    companion object {
        const val VERSION = 4

        val SCHEMA_V1 = listOf(
            """CREATE TABLE chats (id TEXT PRIMARY KEY, kind TEXT NOT NULL, title TEXT, memberIds TEXT NOT NULL, hostId TEXT,
                teamId TEXT, mutedUntil INTEGER, notifyMode TEXT, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)""",
            """CREATE TABLE lines (seq INTEGER PRIMARY KEY AUTOINCREMENT, chatId TEXT NOT NULL, speaker TEXT NOT NULL, text TEXT NOT NULL,
                replyTo INTEGER, mentions TEXT, digest TEXT, taskRef TEXT, reactions TEXT, level INTEGER NOT NULL DEFAULT 0,
                createdAt INTEGER NOT NULL)""",
            "CREATE INDEX lines_chat ON lines(chatId, seq)",
            """CREATE TABLE letters (id TEXT PRIMARY KEY, toMember TEXT NOT NULL, kind TEXT NOT NULL, chatId TEXT, taskId TEXT,
                fromWho TEXT NOT NULL, text TEXT NOT NULL, refs TEXT, priority INTEGER NOT NULL, rootId TEXT,
                createdAt INTEGER NOT NULL, deliveredAt INTEGER, settledAt INTEGER)""",
            "CREATE INDEX letters_to ON letters(toMember, deliveredAt)",
            """CREATE TABLE sessions (id TEXT PRIMARY KEY, memberId TEXT NOT NULL, agent TEXT NOT NULL, nativeChatId TEXT NOT NULL,
                place TEXT NOT NULL, chatId TEXT, taskId TEXT, title TEXT, listed INTEGER NOT NULL DEFAULT 0,
                lastLineSeq INTEGER NOT NULL DEFAULT 0, lastLifeSeq INTEGER NOT NULL DEFAULT 0, setupHash TEXT,
                contextTokens INTEGER NOT NULL DEFAULT 0, freshFrom TEXT, freshCount INTEGER NOT NULL DEFAULT 0,
                archived INTEGER NOT NULL DEFAULT 0, createdAt INTEGER NOT NULL, lastTurnAt INTEGER NOT NULL DEFAULT 0)""",
            "CREATE INDEX sessions_member ON sessions(memberId)",
            "CREATE UNIQUE INDEX sessions_native ON sessions(nativeChatId)",
            """CREATE TABLE turns (id TEXT PRIMARY KEY, sessionId TEXT NOT NULL, memberId TEXT NOT NULL, startedAt INTEGER NOT NULL,
                endedAt INTEGER, outcome TEXT, finalText TEXT, evidence TEXT, usage TEXT)""",
            """CREATE TABLE tasks (id TEXT PRIMARY KEY, num INTEGER NOT NULL, title TEXT NOT NULL, brief TEXT NOT NULL, doneWhen TEXT,
                owner TEXT, team TEXT, requester TEXT NOT NULL, origin TEXT, parent TEXT, rootId TEXT, depth INTEGER NOT NULL DEFAULT 0,
                needs TEXT, reviewer TEXT, status TEXT NOT NULL, result TEXT, evidence TEXT, artifacts TEXT, question TEXT,
                due INTEGER, sessionId TEXT, attempts INTEGER NOT NULL DEFAULT 0, rework INTEGER NOT NULL DEFAULT 0,
                createdAt INTEGER NOT NULL, startedAt INTEGER, doneAt INTEGER, updatedAt INTEGER NOT NULL)""",
            """CREATE TABLE life (seq INTEGER PRIMARY KEY AUTOINCREMENT, memberId TEXT NOT NULL, at INTEGER NOT NULL, place TEXT NOT NULL,
                text TEXT NOT NULL)""",
            "CREATE INDEX life_member ON life(memberId, seq)",
            """CREATE TABLE signals (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, memberId TEXT NOT NULL, otherId TEXT,
                taskId TEXT, lineSeq INTEGER, data TEXT, at INTEGER NOT NULL)""",
            """CREATE TABLE growth (id INTEGER PRIMARY KEY AUTOINCREMENT, memberId TEXT NOT NULL, file TEXT NOT NULL, op TEXT NOT NULL,
                before TEXT, after TEXT, because TEXT, at INTEGER NOT NULL, undoneAt INTEGER)""",
            """CREATE TABLE needs (id TEXT PRIMARY KEY, kind TEXT NOT NULL, memberId TEXT, taskId TEXT, chatId TEXT, payload TEXT,
                level INTEGER NOT NULL, createdAt INTEGER NOT NULL, resolvedAt INTEGER)""",
            """CREATE TABLE routines (id TEXT PRIMARY KEY, memberId TEXT NOT NULL, schedule TEXT NOT NULL, instructions TEXT NOT NULL,
                postTo TEXT, notify INTEGER NOT NULL DEFAULT 0, alsoAtNight INTEGER NOT NULL DEFAULT 0, paused INTEGER NOT NULL DEFAULT 0,
                lastRunAt INTEGER, nextRunAt INTEGER, stats TEXT)""",
            """CREATE TABLE activity (seq INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, kind TEXT NOT NULL, memberId TEXT,
                teamId TEXT, chatId TEXT, taskId TEXT, text TEXT NOT NULL)""",
            """CREATE TABLE usage (turnId TEXT, memberId TEXT NOT NULL, place TEXT, tokensIn INTEGER, tokensOut INTEGER,
                tokensCached INTEGER, cost REAL, at INTEGER NOT NULL)""",
            "CREATE TABLE allow (memberId TEXT NOT NULL, key TEXT NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY (memberId, key))"
        )
    }
}
