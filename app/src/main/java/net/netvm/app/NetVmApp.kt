package net.netvm.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import net.netvm.app.core.ServiceLocator

/**
 * Application entry point. Owns the process-wide [ServiceLocator] so that VM state survives
 * configuration changes and can be reached from the foreground service.
 */
class NetVmApp : Application() {

    override fun onCreate() {
        super.onCreate()
        ServiceLocator.init(this)
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_VM_RUNTIME,
                getString(R.string.channel_vm_runtime),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.channel_vm_runtime_desc)
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ROM_MARKET,
                getString(R.string.channel_rom_market),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = getString(R.string.channel_rom_market_desc)
            },
        )
    }

    companion object {
        const val CHANNEL_VM_RUNTIME = "vm_runtime"
        const val CHANNEL_ROM_MARKET = "rom_market"
    }
}
