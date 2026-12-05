package ai.antigem.ui.teams

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.safety.TeamNeeds
import ai.antigem.i18n.L

/** The Needs-you strip: only when something waits on the user (docs/teams/08-ui.md, no status cards otherwise). */
@Composable
fun NeedsStrip(onOpen: () -> Unit) {
    val items by TeamNeeds.items.collectAsState()
    val first = items.firstOrNull() ?: return
    val name = first.memberId?.let { TeamCore.member(it)?.name } ?: L.teams.needsUi.teams
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(10.dp)).clickable(onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            if (items.size == 1) L.teams.needsUi.needsYouNameValue(name, first.text.take(60)) else L.teams.needsUi.needsYouItemscountThingsAreWaiting(items.size),
            color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
        )
        Text(L.teams.needsUi.open, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.labelLarge)
    }
}

/** Every waiting item: who, what, why, and the user's answer. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NeedsDialog(onDismiss: () -> Unit) {
    val items by TeamNeeds.items.collectAsState()
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(L.teams.needsUi.close) } },
        title = { Text(L.teams.needsUi.needsYou) },
        text = {
            if (items.isEmpty()) Text(L.teams.needsUi.nothingIsWaitingOnYou)
            else LazyColumn(Modifier.heightIn(max = 520.dp)) {
                items(items, key = { it.id }) { item -> NeedRow(item); HorizontalDivider() }
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NeedRow(item: TeamNeeds.Item) {
    val m = item.memberId?.let { TeamCore.member(it) }
    var text by remember(item.id) { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (m != null) { MemberFace(m, 30.dp); Spacer(Modifier.width(8.dp)) }
            Column(Modifier.weight(1f)) {
                Text(
                    when (item.kind) {
                        "approval" -> L.teams.needsUi.valueWantsToRun(m?.name ?: "A member")
                        "question" -> "${m?.name ?: "A member"} asks"
                        "budget" -> L.teams.needsUi.dailyBudgetUsed
                        else -> L.teams.needsUi.setup
                    },
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold
                )
                if (item.why.isNotBlank()) Text(item.why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(item.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 6.dp))
        when (item.kind) {
            "approval" -> FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { TeamNeeds.answer(item, "approve") }) { Text(L.teams.needsUi.allowOnce) }
                OutlinedButton(onClick = { TeamNeeds.answer(item, "always") }) { Text(L.teams.needsUi.alwaysForValue(m?.name ?: "this member")) }
                OutlinedButton(onClick = { TeamNeeds.answer(item, "deny", text.ifBlank { null }) }) { Text(L.teams.needsUi.deny) }
            }
            "question" -> {
                if (item.options.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item.options.forEach { o -> OutlinedButton(onClick = { TeamNeeds.answer(item, o, o) }) { Text(o) } }
                }
                OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(), placeholder = { Text(L.teams.needsUi.yourAnswer) })
                TextButton(enabled = text.isNotBlank(), onClick = { TeamNeeds.answer(item, "answer", text.trim()) }) { Text(L.teams.needsUi.send) }
            }
            "setup" -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { TeamNeeds.answer(item, "allow") }) { Text(L.teams.needsUi.addThem) }
                OutlinedButton(onClick = { TeamNeeds.answer(item, "decline") }) { Text(L.teams.needsUi.notNow) }
            }
            "budget" -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { TeamNeeds.answer(item, "raise") }) { Text(L.teams.needsUi.noLimitToday) }
                OutlinedButton(onClick = { TeamNeeds.answer(item, "wait") }) { Text(L.teams.needsUi.waitUntilTomorrow) }
            }
        }
    }
}
