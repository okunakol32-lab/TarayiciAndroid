package com.tarayici.app.net

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Kalıcı kuyruk: dosyalar PC kabul edene kadar uygulama klasöründe durur.
 * Ağ koşulu bilerek yok: internetsiz Wi-Fi'da WorkManager işi hiç başlatmayabilir.
 */
class UploadQueue(private val context: Context) {
    private val dir = folder(context)

    fun add(file: File) {
        val target = File(dir, file.name)
        if (!file.renameTo(target)) {
            file.copyTo(target, overwrite = true)
            file.delete()
        }
        kick(replace = false)
    }

    fun pending(): Int = dir.listFiles()?.size ?: 0

    fun kick(replace: Boolean) {
        val work = OneTimeWorkRequestBuilder<UploadWorker>()
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
            .build()
        val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
        WorkManager.getInstance(context).enqueueUniqueWork("upload", policy, work)
    }

    companion object {
        fun folder(context: Context) = File(context.filesDir, "queue").apply { mkdirs() }
    }
}

class UploadWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val url = PcAddress.load(applicationContext)
        if (url.isEmpty()) return Result.success() // bağlanınca yeniden tetiklenir
        val client = PcClient(url)
        val files = UploadQueue.folder(applicationContext).listFiles()?.sortedBy { it.name }
        for (file in files.orEmpty()) {
            if (isStopped) return Result.retry()
            val ok = runCatching { client.upload(file) }.getOrDefault(false)
            if (!ok) return Result.retry()
            file.delete()
        }
        return Result.success()
    }
}
