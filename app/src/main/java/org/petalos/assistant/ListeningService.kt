package org.petalos.assistant

import android.app.*
import android.content.Intent
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Keep recording eligible while the system assistant window is visible. */
class ListeningService : Service() {
    companion object {
        private val owners = mutableSetOf<Any>()
        @Synchronized fun acquire(context: Context, owner: Any) {
            if (!owners.add(owner)) return
            try { context.startForegroundService(Intent(context, ListeningService::class.java)) }
            catch (e: Exception) { owners.remove(owner); throw e }
        }
        @Synchronized fun release(context: Context, owner: Any) {
            if (owners.remove(owner) && owners.isEmpty()) context.stopService(Intent(context, ListeningService::class.java))
        }
    }
    override fun onCreate() {
        super.onCreate()
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel("listening", "Voice input", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, "listening")
            .setSmallIcon(R.drawable.ic_mic).setContentTitle("Syn is listening")
            .setContentText("Close the assistant or tap Stop to stop the microphone.")
            .setOngoing(true).setCategory(Notification.CATEGORY_SERVICE).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(701, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(701, notification)
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY
    override fun onBind(intent: Intent): IBinder? = null
}
