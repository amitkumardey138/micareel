package com.lagradost.micareel

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

data class AndroidUpdateInfo(
    val versionTag: String,
    val apkName: String,
    val apkUrl: String,
    val releaseUrl: String,
)

object AndroidUpdater {
    private val json = Json { ignoreUnknownKeys = true }

    fun isNewerVersion(remoteTag: String, currentVersion: String = BuildConfig.VERSION_NAME): Boolean {
        val remoteParts = remoteTag.trim().removePrefix("v").removePrefix("V")
            .split('.').mapNotNull { it.toIntOrNull() }
        val currentParts = currentVersion.trim().removePrefix("v").removePrefix("V")
            .split('.').mapNotNull { it.toIntOrNull() }
        if (remoteParts.isEmpty() || currentParts.isEmpty()) return false
        val maxLen = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }

    suspend fun checkForUpdate(): Result<AndroidUpdateInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("https://api.github.com/repos/micareel/micareel/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .build()
            AndroidNetworkConfig.sharedOkHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("GitHub returned HTTP ${resp.code}")
                val obj = json.parseToJsonElement(resp.body.string()).jsonObject
                val tag = obj["tag_name"]?.jsonPrimitive?.content ?: return@use null
                val htmlUrl = obj["html_url"]?.jsonPrimitive?.content
                    ?: "https://github.com/micareel/micareel/releases/latest"
                val assets = obj["assets"]?.jsonArray ?: return@use null
                val apkAsset = assets.firstOrNull { el ->
                    el.jsonObject["name"]?.jsonPrimitive?.content?.endsWith(".apk", ignoreCase = true) == true
                }?.jsonObject ?: return@use null
                val apkName = apkAsset["name"]?.jsonPrimitive?.content ?: "MicaReel-update.apk"
                val apkUrl = apkAsset["browser_download_url"]?.jsonPrimitive?.content ?: return@use null
                AndroidUpdateInfo(
                    versionTag = tag,
                    apkName = apkName,
                    apkUrl = apkUrl,
                    releaseUrl = htmlUrl,
                )
            }
        }
    }

    suspend fun downloadAndInstallApk(
        context: Context,
        update: AndroidUpdateInfo,
        onProgress: (Int) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val apkFile = File(updatesDir, "MicaReel-update.apk")
            val req = Request.Builder().url(update.apkUrl).build()
            AndroidNetworkConfig.sharedOkHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Download failed (HTTP ${resp.code})")
                val total = resp.body.contentLength()
                var downloaded = 0L
                var lastPct = -1
                resp.body.byteStream().use { input ->
                    FileOutputStream(apkFile).use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            out.write(buf, 0, read)
                            downloaded += read
                            if (total > 0) {
                                val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                    }
                }
            }

            withContext(Dispatchers.Main) {
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apkFile,
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(installIntent)
            }
        }
    }
}
