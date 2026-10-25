package org.petalos.assistant

import android.app.Notification
import android.app.RemoteInput
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.ContentValues
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteDatabase
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.ConcurrentHashMap

/** Opt-in notification messages only. No third-party database/history scraping. */
data class InboxMessage(val key: String, val source: String, val title: String, val text: String, val time: Long, val reply: Boolean)
/** A live notification read on demand; not persisted. */
data class ActiveNotification(val key: String, val source: String, val label: String, val title: String, val text: String)
class InboxStore(context: Context) : SQLiteOpenHelper(context, "inbox.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) { db.execSQL("CREATE TABLE inbox(key TEXT PRIMARY KEY, source TEXT, title TEXT, text TEXT, time INTEGER)") }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit
    @Synchronized fun save(message: InboxMessage) {
        writableDatabase.insertWithOnConflict("inbox", null, ContentValues().apply { put("key", message.key); put("source", message.source); put("title", message.title); put("text", message.text); put("time", message.time) }, SQLiteDatabase.CONFLICT_REPLACE)
        writableDatabase.execSQL("DELETE FROM inbox WHERE time < ?", arrayOf(System.currentTimeMillis() - 86400000))
        writableDatabase.execSQL("DELETE FROM inbox WHERE key NOT IN (SELECT key FROM inbox ORDER BY time DESC LIMIT 100)")
    }
    @Synchronized fun recent(): List<InboxMessage> = readableDatabase.rawQuery("SELECT key,source,title,text,time FROM inbox WHERE time >= ? ORDER BY time DESC LIMIT 100", arrayOf((System.currentTimeMillis() - 86400000).toString())).use { c ->
        buildList { while (c.moveToNext()) add(InboxMessage(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getLong(4), false)) }
    }
    @Synchronized fun removeSource(source: String) { writableDatabase.delete("inbox", "source=?", arrayOf(source)) }
    @Synchronized fun clear() { writableDatabase.delete("inbox", null, null) }
}
class PetalNotificationService : NotificationListenerService() {
    private val live = ConcurrentHashMap<String, StatusBarNotification>()
    private lateinit var store: InboxStore
    private val prefs get() = getSharedPreferences("inbox_sources", Context.MODE_PRIVATE)
    companion object { @Volatile var instance: PetalNotificationService? = null; private set }
    override fun onCreate() { super.onCreate(); store = InboxStore(this) }
    override fun onListenerConnected() { instance = this; refresh(); android.util.Log.i("PetalNotifications", "listener_connected active=${runCatching { active().size }.getOrDefault(-1)}") }
    override fun onListenerDisconnected() { instance = null; live.clear() }
    private fun allowed(source: String) = prefs.getBoolean("allow:$source", false)
    fun refresh() { runCatching { activeNotifications?.forEach(::onNotificationPosted) } }
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val notification = sbn.notification
        val style = androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification) ?: return
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() }.getOrDefault(sbn.packageName)
        prefs.edit().putString("label:${sbn.packageName}", label).apply()
        if (!allowed(sbn.packageName)) return
        val message = style.messages.lastOrNull() ?: return
        val text = message.text?.toString()?.take(2000) ?: return
        val title = style.conversationTitle?.toString() ?: message.person?.name?.toString() ?: "Message"
        live[sbn.key] = sbn
        store.save(InboxMessage(sbn.key, sbn.packageName, title.take(200), text, message.timestamp, replyAction(notification) != null))
    }
    override fun onNotificationRemoved(sbn: StatusBarNotification) { live.remove(sbn.key) }
    private fun replyAction(notification: Notification) = notification.actions?.firstOrNull { action ->
        action.actionIntent != null && action.remoteInputs?.any { it.allowFreeFormInput } == true && action.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY
    }
    fun recent(): List<InboxMessage> {
        if (getSystemService(KeyguardManager::class.java).isDeviceLocked) return emptyList()
        return store.recent().filter { allowed(it.source) }.map { m -> m.copy(reply = live[m.key]?.notification?.let(::replyAction) != null) }
    }
    fun reply(key: String, text: String): String {
        check(!getSystemService(KeyguardManager::class.java).isDeviceLocked) { "Unlock your phone to reply." }
        require(text.isNotBlank() && text.length <= 1000)
        val sbn = live[key] ?: error("That notification is no longer available.")
        check(allowed(sbn.packageName)) { "This source is disabled." }
        val action = replyAction(sbn.notification) ?: error("This app does not offer a reply action.")
        val inputs = action.remoteInputs!!.filter { it.allowFreeFormInput }.toTypedArray()
        val results = android.os.Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } }
        val intent = Intent()
        RemoteInput.addResultsToIntent(inputs, intent, results)
        RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
        action.actionIntent.send(this, 0, intent)
        return "Reply handed to the messaging app. Delivery hasn't been verified."
    }
    /** Live summary of every app's current notifications; held only as long as the call. */
    fun active(): List<ActiveNotification> {
        if (getSystemService(KeyguardManager::class.java).isDeviceLocked) return emptyList()
        val notifications = runCatching { activeNotifications }.getOrNull() ?: return emptyList()
        return notifications.mapNotNull { sbn ->
            val extras = sbn.notification.extras
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
                ?: extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString().orEmpty()
            if (title.isBlank() && text.isBlank()) null
            else ActiveNotification(sbn.key, sbn.packageName, labelFor(sbn.packageName), title, text)
        }
    }
    private fun labelFor(pkg: String) = prefs.getString("label:$pkg", null)
        ?: runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
    fun dismissApp(app: String): Int {
        check(!getSystemService(KeyguardManager::class.java).isDeviceLocked) { "Unlock your phone to dismiss notifications." }
        val notifications = runCatching { activeNotifications }.getOrNull() ?: return 0
        val matches = notifications.filter { labelFor(it.packageName).equals(app, true) }
        matches.forEach { runCatching { cancelNotification(it.key) } }
        return matches.size
    }
    fun sourceChanged(source: String, enabled: Boolean) { if (!enabled) { store.removeSource(source); live.entries.removeAll { it.value.packageName == source } }; refresh() }
    fun clearInbox() { store.clear(); live.clear() }
    override fun onDestroy() { instance = null; store.close(); super.onDestroy() }
}
