package io.github.shekhmuhsen.opendashcam.vlog

import android.content.Context
import androidx.core.net.toUri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.github.shekhmuhsen.opendashcam.auto.parts
import io.github.shekhmuhsen.opendashcam.data.K
import io.github.shekhmuhsen.opendashcam.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Optional upload with the user's own Google Cloud client ("TVs and limited input devices"). Google sees the sign-in, never this app's authors. */
object YouTube {
    class Code(val user: String, val url: String, val device: String, val interval: Int)

    private fun post(url: String, form: Map<String, String>): Pair<Int, JSONObject> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 20_000; c.readTimeout = 30_000
            c.outputStream.use { o -> o.write(form.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }.toByteArray()) }
            val code = c.responseCode
            val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return code to JSONObject(body.ifEmpty { "{}" })
        } finally { c.disconnect() }
    }

    suspend fun begin(s: Settings): Code = withContext(Dispatchers.IO) {
        val (code, j) = post("https://oauth2.googleapis.com/device/code", mapOf("client_id" to s[K.youtubeId], "scope" to "https://www.googleapis.com/auth/youtube"))
        if (code != 200) throw IOException(j.optString("error_description", j.optString("error", "Error $code")))
        Code(j.getString("user_code"), j.getString("verification_url"), j.getString("device_code"), j.optInt("interval", 5))
    }

    suspend fun waitForSignIn(s: Settings, c: Code) = withContext(Dispatchers.IO) {
        while (true) {
            delay(c.interval * 1000L)
            val (code, j) = post("https://oauth2.googleapis.com/token", mapOf("client_id" to s[K.youtubeId], "client_secret" to s[K.youtubeSecret],
                "device_code" to c.device, "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"))
            if (code == 200) { s.set(K.youtubeToken, j.getString("refresh_token")); return@withContext }
            if (j.optString("error") !in setOf("authorization_pending", "slow_down")) throw IOException(j.optString("error", "Error $code"))
        }
    }

    internal fun access(s: Settings): String {
        val (code, j) = post("https://oauth2.googleapis.com/token", mapOf("client_id" to s[K.youtubeId], "client_secret" to s[K.youtubeSecret],
            "refresh_token" to s[K.youtubeToken], "grant_type" to "refresh_token"))
        if (code != 200) throw IOException("Sign-in expired: ${j.optString("error")}")
        return j.getString("access_token")
    }

    /** Waits for Wi-Fi. The video is uploaded as private. */
    fun upload(context: Context, uri: String, title: String, description: String) {
        WorkManager.getInstance(context).enqueue(OneTimeWorkRequestBuilder<UploadJob>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .setInputData(workDataOf("uri" to uri, "title" to title, "description" to description)).build())
    }
}

class UploadJob(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val s = parts(applicationContext).settings()
        if (s[K.youtubeToken].isEmpty()) return@withContext Result.failure()
        val uri = inputData.getString("uri")!!.toUri()
        try {
            val size = applicationContext.contentResolver.openAssetFileDescriptor(uri, "r")!!.use { it.length }
            val token = YouTube.access(s)
            val meta = JSONObject().put("snippet", JSONObject().put("title", inputData.getString("title")).put("description", inputData.getString("description")))
                .put("status", JSONObject().put("privacyStatus", "private").put("selfDeclaredMadeForKids", false)).toString().toByteArray()
            val open = URL("https://www.googleapis.com/upload/youtube/v3/videos?uploadType=resumable&part=snippet,status").openConnection() as HttpURLConnection
            open.requestMethod = "POST"; open.doOutput = true
            open.setRequestProperty("Authorization", "Bearer $token")
            open.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            open.setRequestProperty("X-Upload-Content-Length", "$size"); open.setRequestProperty("X-Upload-Content-Type", "video/mp4")
            open.outputStream.use { it.write(meta) }
            if (open.responseCode != 200) return@withContext if (open.responseCode >= 500) Result.retry() else Result.failure()
            val put = URL(open.getHeaderField("Location")).openConnection() as HttpURLConnection
            put.requestMethod = "PUT"; put.doOutput = true; put.setFixedLengthStreamingMode(size)
            put.setRequestProperty("Content-Type", "video/mp4")
            applicationContext.contentResolver.openInputStream(uri)!!.use { i -> put.outputStream.use { i.copyTo(it) } }
            if (put.responseCode in 200..201) Result.success() else if (put.responseCode >= 500) Result.retry() else Result.failure()
        } catch (_: IOException) { if (runAttemptCount < 5) Result.retry() else Result.failure() }
    }
}
