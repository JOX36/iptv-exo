package com.jox3.iptvexo.watch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Mantiene al vigilante trabajando con la pantalla apagada (servicio con aviso fijo).
 * Sostiene el wifi y la CPU despiertos solo mientras está prendido.
 */
class WatchService : Service() {
    companion object {
        private const val CHANNEL = "vigilante"
        private const val NOTIF = 4100

        fun start(ctx: Context) {
            WatchConfig.setEnabled(ctx, true)
            val i = Intent(ctx, WatchService::class.java)
            runCatching { if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i) }
        }

        fun stop(ctx: Context) {
            WatchConfig.setEnabled(ctx, false)
            ctx.stopService(Intent(ctx, WatchService::class.java))
        }
    }

    private var scope: CoroutineScope? = null
    private var job: Job? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        startForeground(NOTIF, notification("Arrancando…"))
        if (job?.isActive != true) {
            hold()
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            scope = sc
            job = sc.launch { WatchEngine.run(applicationContext) }
            sc.launch {
                while (true) {
                    delay(30_000)
                    val (ok, slow, dead) = WatchEngine.totals()
                    val probing = WatchEngine.lists.values.firstOrNull { it.probing.isNotBlank() }?.probing
                    val text = "✅ $ok  🟡 $slow  🔴 $dead · hoy ${WatchEngine.checkedToday}" + (probing?.let { " · $it" } ?: "")
                    runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF, notification(text)) }
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope?.cancel()
        scope = null; job = null
        // Lo pendiente se sube antes de apagar
        CoroutineScope(Dispatchers.IO).launch { runCatching { WatchEngine.flush() } }
        runCatching { wake?.release() }
        runCatching { wifi?.release() }
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun hold() {
        runCatching {
            wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jox3:vigilante").apply { setReferenceCounted(false); acquire() }
        }
        runCatching {
            val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(mode, "jox3:vigilante").apply { setReferenceCounted(false); acquire() }
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null)
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Vigilante", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun notification(text: String): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        return b.setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle("🛰 Vigilante activo").setContentText(text)
            .setOngoing(true).setOnlyAlertOnce(true).apply { open?.let { setContentIntent(it) } }.build()
    }
}

/** Al prender el celular: si el vigilante estaba encendido, vuelve a arrancar solo. */
class WatchBoot : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED && WatchConfig.enabled(context)) WatchService.start(context)
    }
}
