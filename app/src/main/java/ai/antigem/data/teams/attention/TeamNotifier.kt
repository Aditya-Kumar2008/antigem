package ai.antigem.data.teams.attention

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import ai.antigem.R
import ai.antigem.data.attention.AttentionActionReceiver
import ai.antigem.data.attention.AttentionHub
import ai.antigem.data.homescreen.HomeLinks
import ai.antigem.data.teams.ChatKind
import ai.antigem.data.teams.Member
import ai.antigem.data.teams.TeamChat
import ai.antigem.data.teams.TeamCore
import java.util.concurrent.ConcurrentHashMap
import ai.antigem.i18n.L

/**
 * Teams' own notifications (docs/teams/06-notifications.md): only level-2 lines (a member answering the user, the host or
 * lead answering), never side chats or chain lines; one notification per chat updated in place (MessagingStyle with the
 * members' names), grouped per team, quiet when it updates within 2 min, at most 8 an hour (more fold into one summary),
 * nothing while the chat is on screen. Reply from the notification writes in the chat.
 */
object TeamNotifier {
    const val CH_MESSAGES = "teams_messages"
    private const val ID = 7803
    private const val TAG_CHAT = "team:"
    private const val TAG_SUMMARY = "team:summary"
    private const val GROUP = "ai.antigem.teams"
    private const val WINDOW_MS = 2 * 60_000L
    private const val PER_HOUR = 8

    private data class Msg(val name: String, val text: String, val at: Long)

    private val unseen = ConcurrentHashMap<String, MutableList<Msg>>()
    private val lastPosted = ConcurrentHashMap<String, Long>()
    private val posts = ArrayDeque<Long>()
    @Volatile private var folded = 0

    fun onLine(chat: TeamChat, m: Member, text: String, level: Int, seq: Long) {
        if (level < 2 || chat.kind == ChatKind.SIDE) return
        if (chat.notifyMode == "off" || chat.mutedUntil > System.currentTimeMillis()) return
        // the app is open: the chat's dot (and later the pet) shows it, never a system notification (06 § Being-there rule)
        if (AttentionHub.appVisible.value) return
        val app = runCatching { TeamCore.app }.getOrNull() ?: return
        val nm = NotificationManagerCompat.from(app)
        if (!nm.areNotificationsEnabled()) return
        ensureChannel(app)
        val now = System.currentTimeMillis()
        val list = unseen.getOrPut(chat.id) { mutableListOf() }
        synchronized(list) { list += Msg(m.name, text, now); while (list.size > 6) list.removeAt(0) }
        // rate: at most PER_HOUR new alerts; beyond, one quiet summary line
        val fresh = now - (lastPosted[chat.id] ?: 0) > WINDOW_MS
        if (fresh) {
            synchronized(posts) {
                while (posts.isNotEmpty() && now - posts.first() > 3_600_000) posts.removeFirst()
                if (posts.size >= PER_HOUR) { folded++; postSummary(app); return }
                posts.addLast(now)
            }
        }
        lastPosted[chat.id] = now
        val me = Person.Builder().setName("You").build()
        val style = NotificationCompat.MessagingStyle(me).setConversationTitle(chat.title).setGroupConversation(chat.memberIds.size > 1)
        synchronized(list) { list.forEach { style.addMessage(it.text.take(500), it.at, Person.Builder().setName(it.name).build()) } }
        val open = PendingIntent.getActivity(app, ("team|${chat.id}").hashCode(), HomeLinks.intent(app, HomeLinks.Target.TeamChat(chat.id)),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(app, CH_MESSAGES)
            .setSmallIcon(R.drawable.ic_home_check)
            .setStyle(style)
            .setContentTitle(chat.title)
            .setContentText("${m.name}: ${text.take(120)}")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(!fresh)
            .setSilent(!fresh)
            .setGroup(GROUP + (chat.teamId?.let { ".$it" } ?: ""))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(replyAction(app, chat))
            .addAction(0, L.teams.teamNotifier.open, open)
            .build()
        runCatching { nm.notify(TAG_CHAT + chat.id, ID, n) }
    }

    /** A level-2 line from the core (a task report or question for the user). */
    fun onCore(chat: TeamChat, title: String, text: String, seq: Long) =
        onLine(chat, Member(id = "core", name = title, agent = "CLAUDE"), text, 2, seq)

    /** The chat was opened: its notification goes, its lines are seen. */
    fun clear(chatId: String) {
        unseen.remove(chatId)
        val app = runCatching { TeamCore.app }.getOrNull() ?: return
        runCatching { NotificationManagerCompat.from(app).cancel(TAG_CHAT + chatId, ID) }
    }

    private fun postSummary(app: android.content.Context) {
        val open = PendingIntent.getActivity(app, "team|summary".hashCode(), HomeLinks.intent(app, HomeLinks.Target.OpenPage(HomeLinks.Page.CHAT)),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(app, CH_MESSAGES)
            .setSmallIcon(R.drawable.ic_home_check)
            .setContentTitle(L.teams.teamNotifier.teams)
            .setContentText(L.teams.teamNotifier.foldedMoreUpdates(folded))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setSilent(true)
            .setGroup(GROUP)
            .build()
        runCatching { NotificationManagerCompat.from(app).notify(TAG_SUMMARY, ID, n) }
    }

    private fun replyAction(app: android.content.Context, chat: TeamChat): NotificationCompat.Action {
        val input = RemoteInput.Builder(AttentionActionReceiver.KEY_REPLY).setLabel(L.teams.teamNotifier.writeToTitle(chat.title)).build()
        val i = Intent(app, AttentionActionReceiver::class.java).setAction(AttentionActionReceiver.ACTION_TEAM_REPLY)
            .putExtra(AttentionActionReceiver.EXTRA_CHAT, chat.id)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val pi = PendingIntent.getBroadcast(app, "teamreply|${chat.id}".hashCode(), i, flags)
        return NotificationCompat.Action.Builder(0, "Reply", pi).addRemoteInput(input).setAllowGeneratedReplies(false)
            .setAuthenticationRequired(true).build()
    }

    private fun ensureChannel(app: android.content.Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val sys = app.getSystemService(NotificationManager::class.java) ?: return
        if (sys.getNotificationChannel(CH_MESSAGES) == null) {
            sys.createNotificationChannel(NotificationChannel(CH_MESSAGES, "Teams · messages", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = L.teams.teamNotifier.repliesFromTeamMembersToYou
            })
        }
    }
}
