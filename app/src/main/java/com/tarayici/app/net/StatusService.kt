package com.tarayici.app.net

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.tarayici.app.MainActivity
import com.tarayici.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** /status yoklar; ekran kapalıyken de "model hazır" bildirimi verebilmek için ön plan servisi. */
class StatusService : Service() {
    data class Ui(val text: String, val percent: Int)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val manager by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        manager.createNotificationChannel(
            NotificationChannel(LIVE, "Bağlantı", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(
            NotificationChannel(DONE, "Sonuç", NotificationManager.IMPORTANCE_HIGH))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, notification(LIVE, "PC izleniyor"))
        job?.cancel()
        job = scope.launch { poll() }
        return START_NOT_STICKY
    }

    private suspend fun poll() {
        val client = PcClient(PcAddress.load(this))
        var seenJob = -1
        var wasRunning = false
        var failures = 0
        while (scope.isActive) {
            try {
                val s = client.status()
                if (failures > 0 && UploadQueue(this).pending() > 0) UploadQueue(this).kick(true)
                failures = 0
                val label = when (s.state) {
                    "running" -> "İşleniyor %${s.percent}"
                    "done" -> "Model hazır"
                    "error" -> "İşlem hatası"
                    else -> "Bağlı"
                }
                state.value = Ui(
                    "$label · PC'de ${s.count} fotoğraf\n${s.log.takeLast(2).joinToString("\n")}",
                    s.percent)
                val finished = s.state == "done" || s.state == "error"
                // Yalnızca izlerken biten iş için bildir (eski sonucu tekrarlama)
                if (finished && (wasRunning || (seenJob >= 0 && s.job != seenJob))) {
                    manager.notify(2, notification(DONE, "$label: ${s.log.lastOrNull().orEmpty()}"))
                }
                wasRunning = s.state == "running"
                seenJob = s.job
            } catch (e: Exception) {
                failures++
                state.value = Ui("PC'ye ulaşılamıyor, tekrar deneniyor...", 0)
                if (failures > 100) stopSelf() // ~5 dakika sonra vazgeç
            }
            delay(2000)
        }
    }

    private fun notification(channel: String, text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_app)
            .setContentTitle("3D Tarayıcı")
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(channel == DONE)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }


    companion object {
        private const val LIVE = "live"
        private const val DONE = "done"
        private val state = MutableStateFlow(Ui("PC'ye bağlı değil", 0))
        val status = state.asStateFlow()
        fun intent(context: Context) = Intent(context, StatusService::class.java)
    }
}
