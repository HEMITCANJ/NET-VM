package net.netvm.app.core.vm

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import net.netvm.app.MainActivity
import net.netvm.app.NetVmApp
import net.netvm.app.R
import net.netvm.app.core.ServiceLocator

/**
 * Keeps the process alive and visible while a guest is running.
 *
 * AVM that is killed in the background takes the guest with it, so the runtime must be foreground
 * for as long as any machine is [VmState.RUNNING]. The notification doubles as the switchboard
 * back into the app.
 */
class VmForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        startForeground(NOTIFICATION_ID, buildNotification(emptyList()))
        observeRuntime()
        return START_STICKY
    }

    private fun observeRuntime() {
        val manager = ServiceLocator.vmManager
        scope.launch {
            manager.vms.collect { machines ->
                val running = machines.filter { it.state.isActive }
                if (running.isEmpty()) {
                    stopSelf()
                    return@collect
                }
                val notifications = getSystemService(NotificationManager::class.java) ?: return@collect
                notifications.notify(NOTIFICATION_ID, buildNotification(running))
            }
        }
    }

    private fun buildNotification(running: List<VirtualMachine>): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = getString(
            if (running.isEmpty()) R.string.notif_vm_idle else R.string.notif_vm_running,
            running.size,
        )
        val text = when {
            running.isEmpty() -> getString(R.string.notif_vm_idle_text)
            else -> running.joinToString { it.name }
        }

        return NotificationCompat.Builder(this, NetVmApp.CHANNEL_VM_RUNTIME)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "net.netvm.action.STOP_RUNTIME"
        private const val NOTIFICATION_ID = 4210

        fun start(context: Context) {
            context.startForegroundService(Intent(context, VmForegroundService::class.java))
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, VmForegroundService::class.java).setAction(ACTION_STOP),
            )
        }
    }
}
