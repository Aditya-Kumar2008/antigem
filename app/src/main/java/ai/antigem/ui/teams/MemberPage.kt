package ai.antigem.ui.teams

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ai.antigem.data.teams.Member
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.TeamSession
import ai.antigem.data.teams.health.MemberHealth
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import ai.antigem.i18n.L

/** A member's page: face and state, Message, and the tabs Chats · Activity · Notes. */
@Composable
fun MemberPage(
    vm: ChatViewModel, memberId: String, onBack: () -> Unit, onEdit: () -> Unit,
    onOpenChat: (TeamSession) -> Unit, onNewChat: (Member) -> Unit, onDeleted: () -> Unit
) {
    val members by TeamCore.members.collectAsState()
    val version by TeamCore.version.collectAsState()
    val m = members.firstOrNull { it.id == memberId }
    if (m == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val h = remember(m, version) { MemberHealth.check(vm, m) }
    val working = remember(m.id, version) { TeamCore.isWorking(m.id) }
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(0) }
    val pager = rememberPagerState(initialPage = tab) { 3 }
    LaunchedEffect(pager.currentPage) { tab = pager.currentPage }
    var confirmDelete by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().statusBarsPadding()) {
        Column(Modifier.fillMaxSize()) {
            TeamsTopBar(title = m.name, onBack = onBack) {
                var menu by remember { mutableStateOf(false) }
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = L.teams.member.more) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(L.teams.member.edit) }, onClick = { menu = false; onEdit() })
                    DropdownMenuItem(text = { Text(if (m.paused) L.teams.member.resume else L.teams.member.pause) }, onClick = {
                        menu = false
                        TeamCore.updateMember(m.copy(paused = !m.paused))
                    })
                    DropdownMenuItem(text = { Text(L.teams.member.delete) }, onClick = { menu = false; confirmDelete = true })
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                MemberFace(m, 64.dp, faceStateOf(m.id, m.paused, working, h.ok))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(listOf(m.role, MemberHealth.agentName(m.agentKind)).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium)
                    val model = listOf(h.model.ifBlank { L.teams.member.defaultModel }, h.effort).filter { it.isNotBlank() }.joinToString(" · ")
                    Text(model + if (h.onBackup) L.teams.member.backupModel else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        when {
                            m.paused -> L.common.paused
                            working -> TeamCore.stateLine(m.id).replaceFirstChar { it.uppercase() }
                            !h.ok -> L.teams.member.cantWorkReason(h.reason)
                            else -> L.teams.member.ready
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (!h.ok && !m.paused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (!h.ok && !m.paused && h.fix == MemberHealth.Fix.PICK_MODEL) {
                OutlinedButton(onClick = onEdit, modifier = Modifier.padding(horizontal = 16.dp)) { Text(L.teams.member.pickAnotherModel) }
            }
            if (m.about.isNotBlank()) Text(m.about, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            TabRow(selectedTabIndex = pager.currentPage) {
                listOf(L.teams.member.chats, L.teams.member.activity, L.teams.member.notes).forEachIndexed { i, label ->
                    Tab(selected = pager.currentPage == i, onClick = { scope.launch { pager.animateScrollToPage(i) } }, text = { Text(label) })
                }
            }
            HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth()) { page ->
                when (page) {
                    0 -> MemberChats(m, version, onOpenChat)
                    1 -> MemberActivity(m, version)
                    else -> MemberNotes(m, version)
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { onNewChat(m) },
            icon = { Icon(Icons.AutoMirrored.Outlined.Chat, contentDescription = null) },
            text = { Text(L.teams.member.message) },
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp)
        )
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete ${m.name}?") },
        text = { Text(L.teams.member.itsPersonalityMemoryAndNotesAre(MemberHealth.agentName(m.agentKind))) },
        confirmButton = {
            Button(onClick = {
                confirmDelete = false
                scope.launch { TeamCore.deleteMember(m.id); onDeleted() }
            }) { Text(L.teams.member.delete) }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(L.teams.member.cancel) } }
    )
}

@Composable
private fun MemberChats(m: Member, version: Long, onOpenChat: (TeamSession) -> Unit) {
    val topics = remember(m.id, version) { TeamCore.dmTopics(m.id) }
    if (topics.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(L.teams.member.noChatsWithNameYetTap(m.name), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        items(topics, key = { it.id }) { s -> TopicRow(m, s, showName = false) { onOpenChat(s) } }
    }
}

@Composable
private fun MemberActivity(m: Member, version: Long) {
    val lines = remember(m.id, version) { TeamCore.lifeOf(m.id) }
    if (lines.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(L.teams.member.nothingYetWhatNameDoesShows(m.name), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val fmt = remember { SimpleDateFormat("EEE HH:mm", Locale.getDefault()) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(lines, key = { it.seq }) { l ->
            Column {
                Text("${fmt.format(Date(l.at))} · ${l.place}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(l.text, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** What the member keeps in its files: its own memory and notes about people (editing comes with Growth, Phase 5). */
@Composable
private fun MemberNotes(m: Member, version: Long) {
    val memory = remember(m.id, version) { TeamCore.readFile(m.id, "MEMORY.md") }
    val people = remember(m.id, version) { TeamCore.readFile(m.id, "PEOPLE.md") }
    val self = remember(m.id, version) { TeamCore.readFile(m.id, "SELF.md") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 8.dp, 16.dp, 96.dp)) {
        NotesBlock(L.teams.member.memory, memory, L.teams.member.factsNameSavedForItself(m.name))
        NotesBlock(L.teams.member.aboutPeople, people, L.teams.member.whatNameNotedAboutColleaguesAnd(m.name))
        NotesBlock(L.teams.member.howNameGrew(m.name), self, L.teams.member.habitsAndLessonsNamePicksUp(m.name))
    }
}

@Composable
private fun NotesBlock(title: String, text: String, empty: String) {
    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
    Spacer(Modifier.height(4.dp))
    if (text.isBlank()) Text(empty, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    else SelectionContainer { Text(text.trim(), style = MaterialTheme.typography.bodyMedium) }
    Spacer(Modifier.height(8.dp))
}
