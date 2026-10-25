package org.petalos.assistant

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InboxSheet(onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("inbox_sources", Context.MODE_PRIVATE) }
    val component = remember { android.content.ComponentName(context, PetalNotificationService::class.java) }
    var access by remember { mutableStateOf(context.getSystemService(android.app.NotificationManager::class.java).isNotificationListenerAccessGranted(component)) }
    var sources by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    var messages by remember { mutableStateOf(emptyList<InboxMessage>()) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<InboxMessage?>(null) }
    var draft by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            access = context.getSystemService(android.app.NotificationManager::class.java).isNotificationListenerAccessGranted(component)
            sources = prefs.all.filterKeys { it.startsWith("label:") }.map { it.key.removePrefix("label:") to it.value.toString() }.sortedBy { it.second }
            messages = withContext(Dispatchers.IO) { PetalNotificationService.instance?.recent() ?: emptyList() }
            delay(1000)
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp)) {
            Text("Messages on this phone", style = MaterialTheme.typography.headlineSmall)
            Text("Optional · only messages in notifications from sources you enable below. Keeps the latest message per notification for 24 hours. Older app history is unavailable. Text stays on this phone and reaches the local chat model only when you ask Syn to read or reply.", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }, Modifier.fillMaxWidth()) { Text("Manage notification access") }
            Text(if (access) "Notification access granted. Choose which apps Petal may save below." else "Notification access is off. Enable Petal to connect sources.", Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.primary)
            if (access && PetalNotificationService.instance == null) Text("Connecting to Android's notification listener…", style = MaterialTheme.typography.bodySmall)
            if (sources.isEmpty()) Text("Messaging apps appear here when a message notification arrives.", Modifier.padding(vertical = 12.dp))
            sources.forEach { (pkg, label) ->
                var enabled by remember(pkg) { mutableStateOf(prefs.getBoolean("allow:$pkg", false)) }
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f)); Switch(enabled, { value ->
                        enabled = value; prefs.edit().putBoolean("allow:$pkg", value).apply()
                        PetalNotificationService.instance?.sourceChanged(pkg, value)
                        if (!value) InboxStore(context).use { it.removeSource(pkg) }
                    })
                }
            }
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 12.dp), label = { Text("Search connected notifications") })
            feedback?.let { Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 12.dp)) }
            messages.filter { query.isBlank() || it.title.contains(query, true) || it.text.contains(query, true) }.forEach { message ->
                Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) { Column(Modifier.padding(16.dp)) {
                    Text(message.title, style = MaterialTheme.typography.titleMedium)
                    Text(sources.find { it.first == message.source }?.second ?: message.source, style = MaterialTheme.typography.labelSmall)
                    Text(message.text, Modifier.padding(vertical = 10.dp))
                    if (message.reply) TextButton(onClick = { selected = message; draft = ""; confirm = false }) { Text("Write a reply") }
                } }
            }
            TextButton(onClick = { PetalNotificationService.instance?.clearInbox(); InboxStore(context).use { it.clear() }; messages = emptyList() }) { Text("Delete saved notifications") }
            Spacer(Modifier.height(36.dp))
        }
    }
    selected?.let { message ->
        AlertDialog(onDismissRequest = { selected = null }, title = { Text(if (confirm) "Send this reply?" else "Reply to ${message.title}") }, text = {
            Column { Text("Via ${sources.find { it.first == message.source }?.second ?: message.source}"); if (confirm) Text(draft, Modifier.padding(top = 12.dp)) else OutlinedTextField(draft, { draft = it.take(1000) }, label = { Text("Your reply") }) }
        }, confirmButton = { TextButton(enabled = draft.isNotBlank(), onClick = {
            if (!confirm) confirm = true else {
                feedback = runCatching { (PetalNotificationService.instance ?: error("Notification access disconnected")).reply(message.key, draft) }.getOrElse { it.message ?: "Reply could not be sent." }
                selected = null
            }
        }) { Text(if (confirm) "Send reply" else "Review") } }, dismissButton = { TextButton(onClick = { selected = null }) { Text("Cancel") } })
    }
}
