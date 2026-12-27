package com.tarayici.app.net

import android.content.Context
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** PC adresinin saklanması ve doğrulanması. */
object PcAddress {
    fun load(context: Context): String =
        context.getSharedPreferences("pc", Context.MODE_PRIVATE).getString("url", "") ?: ""

    fun save(context: Context, url: String) =
        context.getSharedPreferences("pc", Context.MODE_PRIVATE).edit().putString("url", url).apply()

    /** "192.168.1.5" gibi girişi "http://192.168.1.5:5000" yapar; yalnızca yerel ağ adresi kabul edilir. */
    fun normalize(text: String): String? {
        var t = text.trim().trimEnd('/')
        if (t.isEmpty()) return null
        if (!t.startsWith("http://")) t = "http://$t"
        if (!t.substringAfter("http://").contains(':')) t = "$t:5000"
        val host = t.toHttpUrlOrNull()?.host ?: return null
        val local = Regex("""^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)\d+(\.\d+){1,2}$""")
        return if (local.matches(host)) t else null
    }
}

data class PcStatus(
    val count: Int, val state: String, val percent: Int, val job: Int, val log: List<String>,
)

class PcClient(private val baseUrl: String) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** Başarılıysa true; bağlantı hatasında istisna fırlatır. */
    fun upload(file: File): Boolean {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", file.name, file.asRequestBody("image/jpeg".toMediaType()))
            .build()
        val request = Request.Builder().url("$baseUrl/upload").post(body).build()
        return http.newCall(request).execute().use { it.isSuccessful }
    }

    fun status(): PcStatus {
        val request = Request.Builder().url("$baseUrl/status").build()
        http.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            val json = JSONObject(response.body!!.string())
            val log = json.optJSONArray("log")
            return PcStatus(
                count = json.optInt("count"),
                state = json.optString("state", "idle"),
                percent = json.optInt("progress"),
                job = json.optInt("job"),
                log = List(log?.length() ?: 0) { log!!.getString(it) },
            )
        }
    }
}
