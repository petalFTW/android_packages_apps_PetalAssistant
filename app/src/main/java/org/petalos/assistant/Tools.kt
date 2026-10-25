package org.petalos.assistant

import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsManager
import org.json.JSONObject

object PhonePermissions {
    /** SMS, contacts and call permissions Syn asks for on demand. */
    val ALL = listOf(
        android.Manifest.permission.READ_SMS,
        android.Manifest.permission.SEND_SMS,
        android.Manifest.permission.READ_CONTACTS,
        android.Manifest.permission.READ_CALL_LOG,
        android.Manifest.permission.CALL_PHONE
    )
}

sealed interface DeviceTool {
    data object Battery : DeviceTool
    data object NotificationAccess : DeviceTool
    data object Messages : DeviceTool
    data object Notifications : DeviceTool
    data object ReadSms : DeviceTool
    data object ReadCallLog : DeviceTool
    data class DismissNotifications(val app: String) : DeviceTool
    data class SendMessage(val to: String, val text: String) : DeviceTool
    data class SendSms(val to: String, val text: String) : DeviceTool
    data class LookupContact(val name: String) : DeviceTool
    data class WebSearch(val query: String) : DeviceTool
    data class Directions(val to: String) : DeviceTool
    data class Call(val to: String) : DeviceTool
    data class Torch(val enabled: Boolean) : DeviceTool
    data class Volume(val percent: Int) : DeviceTool
    data class OpenApp(val name: String) : DeviceTool
    data class CloseApp(val name: String) : DeviceTool
    data class Timer(val seconds: Int) : DeviceTool
    data class Alarm(val hour: Int, val minute: Int) : DeviceTool
}

object ToolParser {
    private fun keys(json: JSONObject) = json.keys().asSequence().toSet()
    fun parse(text: String): DeviceTool {
        // Accept only a whole fenced JSON object, never extract actions from
        // prose or concatenate multiple objects. All schema checks still apply.
        val trimmed = text.trim()
        val payload = Regex("\\A```(?:json)?\\s*\\n([\\s\\S]*?)\\n```\\z").matchEntire(trimmed)?.groupValues?.get(1) ?: trimmed
        val tokener = org.json.JSONTokener(payload)
        val root = tokener.nextValue() as? JSONObject ?: error("Expected an action object")
        require(tokener.nextClean() == '\u0000') { "Trailing action text" }
        require(keys(root) == setOf("tool", "arguments")) { "Unexpected action fields" }
        val args = root.getJSONObject("arguments")
        fun fields(vararg names: String) { require(keys(args) == names.toSet()) { "Unexpected action arguments" } }
        fun number(name: String, range: IntRange): Int {
            val n = args.get(name)
            require(n is Int && n in range) { "Invalid $name" }; return n
        }
        fun string(name: String, max: Int): String {
            val s = args.get(name)
            require(s is String && s.isNotBlank() && s.length <= max) { "Invalid $name" }; return s
        }
        return when (root.getString("tool")) {
            "notification_access" -> { fields(); DeviceTool.NotificationAccess }
            "battery" -> { fields(); DeviceTool.Battery }
            "messages" -> { fields(); DeviceTool.Messages }
            "notifications" -> { fields(); DeviceTool.Notifications }
            "read_sms" -> { fields(); DeviceTool.ReadSms }
            "read_call_log" -> { fields(); DeviceTool.ReadCallLog }
            "dismiss_notifications" -> { fields("app"); DeviceTool.DismissNotifications(string("app", 80)) }
            "send_message" -> { fields("to", "text"); DeviceTool.SendMessage(string("to", 80), string("text", 320)) }
            "send_sms" -> { fields("to", "text"); DeviceTool.SendSms(string("to", 80), string("text", 320)) }
            "lookup_contact" -> { fields("name"); DeviceTool.LookupContact(string("name", 80)) }
            "web_search" -> { fields("query"); DeviceTool.WebSearch(string("query", 200)) }
            "directions" -> { fields("to"); DeviceTool.Directions(string("to", 160)) }
            "call" -> { fields("to"); DeviceTool.Call(string("to", 80)) }
            "torch" -> { fields("enabled"); val b = args.get("enabled"); require(b is Boolean); DeviceTool.Torch(b) }
            "volume" -> { fields("percent"); DeviceTool.Volume(number("percent", 0..100)) }
            "open_app" -> { fields("name"); DeviceTool.OpenApp(string("name", 80)) }
            "close_app" -> { fields("name"); DeviceTool.CloseApp(string("name", 80)) }
            "timer" -> { fields("seconds"); DeviceTool.Timer(number("seconds", 1..86400)) }
            "alarm" -> { fields("hour", "minute"); DeviceTool.Alarm(number("hour", 0..23), number("minute", 0..59)) }
            else -> error("That action is not available")
        }
    }
    fun needsModelTool(text: String) = Regex("\\b(battery|charge|torch|flashlight|volume|open|launch|timer|alarm|notifications?|messages?|text|sms|unread|reply|call|dial|ring|contact|missed|direction|navigate|route|way to|close|quit|kill|wake me)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)
    fun fast(text: String): DeviceTool? {
        val t = text.lowercase().trim().trimEnd('?', '.', '!')
        if (t in listOf("notification access", "notification permission", "do you have notification access", "have i given you notification permission")) return DeviceTool.NotificationAccess
        if (t in listOf("battery", "battery level", "what's my battery", "what is my battery level", "how much battery do i have")) return DeviceTool.Battery
        // "how much charge", "battery percentage", "is my battery charging" and similar reads answer
        // directly, without the model turning them into a different question such as battery drain.
        if (Regex("\\b(battery|charge)\\b").containsMatchIn(t) &&
            Regex("\\b(what|how|much|level|percent|percentage|left|remaining|status|charging|full)\\b").containsMatchIn(t) &&
            !Regex("\\b(drain|draining|drains|save|saver|saving|usage|using|use|optimis|health|last|low|then|send|text|call|message|email|remind|timer|alarm|torch|volume|open|set|turn|play|pause)\\b").containsMatchIn(t)) return DeviceTool.Battery
        if (t in listOf("torch on", "turn on the torch", "turn the torch on", "flashlight on")) return DeviceTool.Torch(true)
        if (t in listOf("torch off", "turn off the torch", "turn the torch off", "flashlight off")) return DeviceTool.Torch(false)
        Regex("(?:set )?(?:media )?volume (?:to )?(\\d{1,3})%?").matchEntire(t)?.let { return it.groupValues[1].toInt().takeIf { p -> p in 0..100 }?.let(DeviceTool::Volume) }
        Regex("(?:set (?:a )?)?timer (?:for )?(\\d+) (seconds?|minutes?|hours?)").matchEntire(t)?.let {
            val n = it.groupValues[1].toLongOrNull() ?: return null
            val multiplier = when { it.groupValues[2].startsWith("minute") -> 60; it.groupValues[2].startsWith("hour") -> 3600; else -> 1 }
            if (n in 1..(86400 / multiplier).toLong()) return DeviceTool.Timer((n * multiplier).toInt())
        }
        Regex("open ([\\p{L}\\p{N} ._-]{1,80})").matchEntire(t)?.let { return DeviceTool.OpenApp(it.groupValues[1]) }
        return null
    }
}

sealed interface ReviewAction {
    data class Launch(val intent: Intent) : ReviewAction
    data class ReplyMessage(val key: String, val text: String) : ReviewAction
    data class SendSms(val address: String, val text: String) : ReviewAction
    data class Call(val number: String) : ReviewAction
}
data class ProposedAction(val title: String, val action: ReviewAction)
sealed interface ToolOutcome {
    data class Result(val text: String) : ToolOutcome
    data class Review(val action: ProposedAction) : ToolOutcome
}
class DeviceTools(private val context: Context) {
    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    @android.annotation.SuppressLint("MissingPermission")
    private fun lastLocation(): android.location.Location? {
        if (!granted(android.Manifest.permission.ACCESS_COARSE_LOCATION)) return null
        val manager = context.getSystemService(android.location.LocationManager::class.java) ?: return null
        return listOf(
            android.location.LocationManager.GPS_PROVIDER,
            android.location.LocationManager.NETWORK_PROVIDER,
            android.location.LocationManager.PASSIVE_PROVIDER
        ).mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
    }
    /**
     * Optional Google fused location, present only in -PpetalGmsLocation builds. Loaded by
     * reflection so the default build has no Play services dependency.
     */
    private fun gmsLocation(timeoutMs: Long): android.location.Location? = runCatching {
        val method = Class.forName("org.petalos.assistant.GmsLocation")
            .getMethod("current", android.content.Context::class.java, java.lang.Long.TYPE)
        method.invoke(null, context, timeoutMs) as? android.location.Location
    }.getOrNull()

    /** True when the user has switched system location on. */
    private fun locationEnabled(): Boolean = runCatching {
        android.provider.Settings.Secure.getInt(context.contentResolver, android.provider.Settings.Secure.LOCATION_MODE) != android.provider.Settings.Secure.LOCATION_MODE_OFF
    }.getOrDefault(true)

    /** Last known fix if recent, otherwise wait briefly for a fresh one. Runs off the main thread. */
    @android.annotation.SuppressLint("MissingPermission")
    private fun currentLocation(timeoutMs: Long = 12000): android.location.Location? {
        if (!granted(android.Manifest.permission.ACCESS_COARSE_LOCATION) || !locationEnabled()) return null
        // Prefer Google's fused provider when this build includes it.
        gmsLocation(timeoutMs)?.let { return it }
        val last = lastLocation()
        if (last != null && System.currentTimeMillis() - last.time < 5 * 60 * 1000) return last
        val manager = context.getSystemService(android.location.LocationManager::class.java) ?: return last
        val providers = listOf(
            "fused",
            android.location.LocationManager.NETWORK_PROVIDER,
            android.location.LocationManager.GPS_PROVIDER,
            android.location.LocationManager.PASSIVE_PROVIDER
        ).filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        if (providers.isEmpty()) return last
        val latch = java.util.concurrent.CountDownLatch(1)
        val found = java.util.concurrent.atomic.AtomicReference<android.location.Location?>(null)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
            try {
                providers.forEach { p -> runCatching { manager.getCurrentLocation(p, null, executor) { l -> if (l != null && found.compareAndSet(null, l)) latch.countDown() } } }
                latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (e: Exception) { /* fall through to last */ } finally { executor.shutdownNow() }
            return found.get() ?: last
        }
        val listener = object : android.location.LocationListener {
            override fun onLocationChanged(location: android.location.Location) { found.set(location); latch.countDown() }
            @Deprecated("Deprecated in Java") override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        return try {
            providers.forEach { runCatching { manager.requestLocationUpdates(it, 0L, 0f, listener, android.os.Looper.getMainLooper()) } }
            latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            found.get() ?: last
        } catch (e: Exception) { last } finally { runCatching { manager.removeUpdates(listener) } }
    }
    private fun requirePermission(permission: String, label: String) {
        check(granted(permission)) { "I need $label access. Grant it in Settings → Allow SMS, calls & contacts." }
    }
    private fun sourceLabel(pkg: String): String = context.getSharedPreferences("inbox_sources", Context.MODE_PRIVATE).getString("label:$pkg", null)
        ?: runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
    private fun connectedMessages(): List<InboxMessage> = PetalNotificationService.instance?.recent() ?: emptyList()
    private fun phoneLike(value: String) = Regex("^[+]?[0-9][0-9 ()-]{2,}$").matches(value.trim())
    private fun contactNumbers(name: String): List<Pair<String, String>> {
        if (!granted(android.Manifest.permission.READ_CONTACTS)) return emptyList()
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val columns = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER)
        val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
        return runCatching {
            context.contentResolver.query(uri, columns, selection, arrayOf("%$name%"), null)?.use { c ->
                buildList { while (c.moveToNext()) add((c.getString(0) ?: "") to (c.getString(1) ?: "")) }
            } ?: emptyList()
        }.getOrDefault(emptyList()).filter { it.second.isNotBlank() }
    }
    private fun contactName(number: String): String? {
        if (!granted(android.Manifest.permission.READ_CONTACTS)) return null
        val digits = number.filter { it.isDigit() }.takeLast(7)
        if (digits.length < 5) return null
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val columns = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
        val selection = "${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?"
        return runCatching {
            context.contentResolver.query(uri, columns, selection, arrayOf("%$digits"), null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        }.getOrNull()
    }
    /** Resolve a spoken name or raw number to a display name and dialable number. */
    private fun resolve(to: String): Pair<String, String>? {
        val trimmed = to.trim()
        if (phoneLike(trimmed)) return trimmed to trimmed
        requirePermission(android.Manifest.permission.READ_CONTACTS, "contacts")
        val matches = contactNumbers(trimmed).distinctBy { it.second.filter { ch -> ch.isDigit() } }
        return when (matches.size) {
            1 -> matches.single()
            0 -> null
            else -> throw IllegalStateException("More than one contact matches \"$trimmed\". Use the full name or number.")
        }
    }
    fun sendSms(address: String, text: String): String {
        requirePermission(android.Manifest.permission.SEND_SMS, "SMS sending")
        val manager = SmsManager.getDefault()
        val parts = manager.divideMessage(text)
        if (parts.size == 1) manager.sendTextMessage(address, null, text, null, null)
        else manager.sendMultipartTextMessage(address, null, parts, null, null)
        return "SMS to $address handed to Android to send. Delivery isn't confirmed."
    }
    fun placeCall(number: String): String {
        requirePermission(android.Manifest.permission.CALL_PHONE, "phone")
        val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(number))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return "Calling $number."
    }
    private data class AppMatch(val packageName: String, val activityName: String, val label: String)
    /** Fuzzy app lookup: normalisation + aliases + typos, with an ambiguity guard. */
    private fun resolveApp(name: String): AppMatch {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val candidates = context.packageManager.queryIntentActivities(launcher, 0)
            .map { info -> Triple(info, info.loadLabel(context.packageManager).toString(), AppNames.score(name, info.loadLabel(context.packageManager).toString(), info.activityInfo.packageName)) }
            .filter { it.third > 0.0 }
            .distinctBy { it.first.activityInfo.packageName }
            .sortedByDescending { it.third }
        check(candidates.isNotEmpty()) { "I couldn't find an app called \"$name\"." }
        val best = candidates.first()
        val rivals = candidates.drop(1).filter { it.third >= best.third - 0.05 && it.third >= 0.6 && it.second != best.second }
        check(best.third >= 0.9 || rivals.isEmpty()) { "More than one app matches \"$name\": ${(listOf(best) + rivals).take(3).joinToString { it.second }}. Say which one." }
        return AppMatch(best.first.activityInfo.packageName, best.first.activityInfo.name, best.second)
    }
    fun execute(tool: DeviceTool): ToolOutcome {
        check(!context.getSystemService(KeyguardManager::class.java).isDeviceLocked) { "Unlock your phone before using device actions." }
        return when (tool) {
            DeviceTool.NotificationAccess -> {
                val granted = context.getSystemService(android.app.NotificationManager::class.java).isNotificationListenerAccessGranted(ComponentName(context, PetalNotificationService::class.java))
                ToolOutcome.Result(if (granted) "You've granted Petal notification access. Choose source apps in Connected messages; only enabled sources' notifications are saved." else "Notification access is off. You can enable it from Connected messages.")
            }
            DeviceTool.Battery -> {
                val battery = context.getSystemService(BatteryManager::class.java)
                val percent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                check(percent in 0..100) { "Battery level is unavailable." }
                ToolOutcome.Result("Your battery is at $percent%${if (battery.isCharging) " and charging" else ""}.")
            }
            DeviceTool.Messages -> {
                if (PetalNotificationService.instance == null) ToolOutcome.Result(notificationAccessHint())
                else {
                    val messages = connectedMessages()
                    if (messages.isEmpty()) ToolOutcome.Result("No connected messages are saved yet. Enable the messaging apps you want under Connected messages; only their latest message in the last 24 hours is kept.")
                    else {
                        val lines = messages.take(10).joinToString("; ") { "${sourceLabel(it.source)} · ${it.title}: \"${it.text.take(140)}\"${if (it.reply) " (replyable)" else ""}" }
                        ToolOutcome.Result("Connected messages, newest first (${messages.size}): $lines. Only enabled sources and the latest message per conversation are available.")
                    }
                }
            }
            DeviceTool.Notifications -> {
                val service = PetalNotificationService.instance ?: return ToolOutcome.Result(notificationAccessHint())
                val active = service.active()
                if (active.isEmpty()) ToolOutcome.Result("No active notifications right now.")
                else {
                    val grouped = active.groupBy { it.label }
                    val lines = grouped.entries.take(12).joinToString("; ") { (label, items) ->
                        val details = items.take(3).joinToString(" / ") { listOfNotNull(it.title.take(80).ifBlank { null }, it.text.take(120).ifBlank { null }).joinToString(" — ") }
                        "$label (${items.size}): $details"
                    }
                    ToolOutcome.Result("Active notifications (${active.size}) across ${grouped.size} apps: $lines. This is a live view, not stored.")
                }
            }
            DeviceTool.ReadSms -> {
                requirePermission(android.Manifest.permission.READ_SMS, "SMS reading")
                val columns = arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE)
                val rows = context.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, columns, null, null, "${Telephony.Sms.DATE} DESC")?.use { c ->
                    buildList { while (c.moveToNext() && size < 15) add(Triple(c.getString(0) ?: "", c.getString(1) ?: "", c.getLong(2))) }
                }.orEmpty()
                if (rows.isEmpty()) ToolOutcome.Result("Your SMS inbox looks empty.")
                else {
                    val lines = rows.joinToString("; ") { (address, body, _) -> "${contactName(address) ?: address}: \"${body.take(140)}\"" }
                    ToolOutcome.Result("Recent SMS, newest first (${rows.size}): $lines.")
                }
            }
            DeviceTool.ReadCallLog -> {
                requirePermission(android.Manifest.permission.READ_CALL_LOG, "call log")
                val columns = arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION)
                val rows = context.contentResolver.query(CallLog.Calls.CONTENT_URI, columns, null, null, "${CallLog.Calls.DATE} DESC")?.use { c ->
                    buildList { while (c.moveToNext() && size < 10) add(arrayOf(c.getString(0), c.getString(1), c.getInt(2).toString(), c.getLong(3).toString(), c.getString(4))) }
                }.orEmpty()
                if (rows.isEmpty()) ToolOutcome.Result("Your call log looks empty.")
                else {
                    val lines = rows.joinToString("; ") { r ->
                        val who = r[0]?.takeIf { it.isNotBlank() } ?: r[1]
                        val kind = when (r[2].toIntOrNull()) { CallLog.Calls.INCOMING_TYPE -> "incoming"; CallLog.Calls.OUTGOING_TYPE -> "outgoing"; CallLog.Calls.MISSED_TYPE -> "missed"; CallLog.Calls.REJECTED_TYPE -> "rejected"; else -> "call" }
                        "$kind · $who"
                    }
                    ToolOutcome.Result("Recent calls, newest first (${rows.size}): $lines.")
                }
            }
            is DeviceTool.DismissNotifications -> {
                val service = PetalNotificationService.instance ?: return ToolOutcome.Result(notificationAccessHint())
                val dismissed = service.dismissApp(tool.app)
                ToolOutcome.Result(if (dismissed > 0) "Dismissed $dismissed notifications from ${tool.app}." else "No active notifications from ${tool.app}.")
            }
            is DeviceTool.SendMessage -> {
                // Prefer replying inside a live conversation, but fall back to a new SMS so a
                // "text X" request still works when no matching notification is available.
                val matches = if (PetalNotificationService.instance == null) emptyList()
                else connectedMessages().filter { it.reply && (it.title.contains(tool.to, true) || sourceLabel(it.source).contains(tool.to, true)) }.distinctBy { it.source to it.title }
                when {
                    matches.size == 1 -> ToolOutcome.Review(ProposedAction("Send to ${matches.single().title} via ${sourceLabel(matches.single().source)}: \"${tool.text}\"", ReviewAction.ReplyMessage(matches.single().key, tool.text)))
                    matches.size > 1 -> ToolOutcome.Result("More than one conversation matches \"${tool.to}\": ${matches.joinToString { it.title }}. Say which one.")
                    else -> {
                        requirePermission(android.Manifest.permission.SEND_SMS, "SMS sending")
                        val target = resolve(tool.to) ?: return ToolOutcome.Result("I couldn't find a contact or number for \"${tool.to}\". Say the number or add the contact.")
                        val who = if (target.first == target.second) target.first else "${target.first} (${target.second})"
                        ToolOutcome.Review(ProposedAction("Text $who: \"${tool.text}\"", ReviewAction.SendSms(target.second, tool.text)))
                    }
                }
            }
            is DeviceTool.SendSms -> {
                requirePermission(android.Manifest.permission.SEND_SMS, "SMS sending")
                val target = resolve(tool.to) ?: return ToolOutcome.Result("I couldn't find a number for \"${tool.to}\". Say the number or add the contact.")
                val who = if (target.first == target.second) target.first else "${target.first} (${target.second})"
                ToolOutcome.Review(ProposedAction("Text $who: \"${tool.text}\"", ReviewAction.SendSms(target.second, tool.text)))
            }
            is DeviceTool.LookupContact -> {
                requirePermission(android.Manifest.permission.READ_CONTACTS, "contacts")
                val matches = contactNumbers(tool.name).distinctBy { it.second }
                if (matches.isEmpty()) ToolOutcome.Result("No contact matches \"${tool.name}\".")
                else ToolOutcome.Result(matches.take(5).joinToString("; ") { "${it.first}: ${it.second}" })
            }
            is DeviceTool.Directions -> {
                val destination = tool.to.trim()
                val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(destination))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val intent = if (geo.resolveActivity(context.packageManager) != null) geo
                else Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=" + Uri.encode(destination))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ToolOutcome.Review(ProposedAction("Directions to $destination", ReviewAction.Launch(intent)))
            }
            is DeviceTool.WebSearch -> {
                check(context.getSharedPreferences("assistant", Context.MODE_PRIVATE).getBoolean("web_search", true)) { "Web search is off. Turn it on in Settings to look this up online." }
                val wantsNearby = Regex("\\b(nearest|closest|close by|close to me|near ?me|near here|near my|nearby|around me|around here|local|where can i find|where can i get)\\b", RegexOption.IGNORE_CASE).containsMatchIn(tool.query)
                android.util.Log.i("PetalNear", "nearby=$wantsNearby query=${tool.query.take(80)}")
                if (wantsNearby) {
                    val location = currentLocation()
                    android.util.Log.i("PetalNear", "fix=${location != null} acc=${location?.accuracy}")
                    when {
                        location != null -> ToolOutcome.Result(WebSearch.search(tool.query, location.latitude, location.longitude))
                        !granted(android.Manifest.permission.ACCESS_COARSE_LOCATION) -> ToolOutcome.Result("I need your location for that. Allow location in Settings, then ask again.")
                        !locationEnabled() -> ToolOutcome.Result("Location is switched off on the phone. Turn it on, then ask again.")
                        else -> {
                            // No GPS/network fix; fall back to the approximate area from the public IP.
                            val approx = WebSearch.approximateLocation()
                            android.util.Log.i("PetalNear", "approx=${approx != null}")
                            if (approx == null) ToolOutcome.Result("I couldn't get a location fix just now. Try again in a moment.")
                            else ToolOutcome.Result("(Using your approximate area, ${approx.third}.) " + WebSearch.search(tool.query, approx.first, approx.second))
                        }
                    }
                } else ToolOutcome.Result(WebSearch.search(tool.query))
            }
            is DeviceTool.Call -> {
                requirePermission(android.Manifest.permission.CALL_PHONE, "phone")
                val target = resolve(tool.to) ?: return ToolOutcome.Result("I couldn't find a number for \"${tool.to}\". Say the number or add the contact.")
                val who = if (target.first == target.second) target.first else "${target.first} (${target.second})"
                ToolOutcome.Review(ProposedAction("Call $who", ReviewAction.Call(target.second)))
            }
            is DeviceTool.Torch -> {
                val camera = context.getSystemService(CameraManager::class.java)
                val id = camera.cameraIdList.firstOrNull { camera.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true } ?: error("This phone has no available torch.")
                camera.setTorchMode(id, tool.enabled)
                ToolOutcome.Result("Torch ${if (tool.enabled) "on" else "off"}.")
            }
            is DeviceTool.Volume -> {
                val audio = context.getSystemService(AudioManager::class.java)
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, (tool.percent * max / 100.0).toInt(), 0)
                val actual = audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max.coerceAtLeast(1)
                ToolOutcome.Result("Media volume is at $actual%.")
            }
            is DeviceTool.OpenApp -> {
                val match = resolveApp(tool.name)
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(match.packageName, match.activityName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ToolOutcome.Review(ProposedAction("Open ${match.label}", ReviewAction.Launch(intent)))
            }
            is DeviceTool.CloseApp -> {
                val match = resolveApp(tool.name)
                if (match.packageName == context.packageName) return ToolOutcome.Result("That's me — I'll stay open.")
                val manager = context.getSystemService(android.app.ActivityManager::class.java)
                // A privileged build can force-stop; otherwise Android only lets us kill background processes.
                val forced = runCatching { manager.javaClass.getMethod("forceStopPackage", String::class.java).invoke(manager, match.packageName); true }.getOrDefault(false)
                if (!forced) manager.killBackgroundProcesses(match.packageName)
                ToolOutcome.Result("Closed ${match.label}.")
            }
            is DeviceTool.Timer -> ToolOutcome.Review(ProposedAction("Set a ${tool.seconds / 60}m ${tool.seconds % 60}s timer in Clock", ReviewAction.Launch(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, tool.seconds).putExtra(AlarmClock.EXTRA_SKIP_UI, false).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))))
            is DeviceTool.Alarm -> ToolOutcome.Review(ProposedAction("Set an alarm for %02d:%02d in Clock".format(tool.hour, tool.minute), ReviewAction.Launch(Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, tool.hour).putExtra(AlarmClock.EXTRA_MINUTES, tool.minute).putExtra(AlarmClock.EXTRA_SKIP_UI, false).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))))
        }
    }
    private fun notificationAccessHint(): String {
        val granted = context.getSystemService(android.app.NotificationManager::class.java).isNotificationListenerAccessGranted(ComponentName(context, PetalNotificationService::class.java))
        return if (granted) "Notification access is granted but the listener isn't connected yet. Reopen Petal in a moment." else "I can't read notifications: notification access is off. Enable Petal under Connected messages first."
    }
}
