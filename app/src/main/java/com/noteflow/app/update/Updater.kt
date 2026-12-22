package com.noteflow.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * APK 下载与安装器。
 *
 * 下载到应用专属目录（`getExternalFilesDir`，无需存储权限），
 * 再通过 FileProvider 交给系统安装器。
 */
class Updater(context: Context) {

    private val appContext: Context = context.applicationContext

    /**
     * 下载 APK。
     *
     * @param onProgress 进度回调 (已下载字节, 总字节)，在 IO 线程回调；
     *                   总字节 <= 0 表示服务端未返回 Content-Length
     * @return 下载完成的 APK 文件
     */
    suspend fun download(
        apkUrl: String,
        apkName: String?,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        cleanOldApkFiles()

        val downloadDir = appContext.getExternalFilesDir(null) ?: appContext.filesDir
        val fileName = apkName?.takeIf { it.isNotBlank() } ?: "noteflow-update.apk"
        val apkFile = File(downloadDir, fileName)

        val connection = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
        }

        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code")
            }

            val total = connection.contentLengthLong
            var downloaded = 0L
            var lastPercent = -1

            connection.inputStream.use { input ->
                FileOutputStream(apkFile).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        // 支持协程取消：取消时清理不完整的文件
                        ensureActive()

                        val read = input.read(buffer)
                        if (read == -1) break

                        output.write(buffer, 0, read)
                        downloaded += read

                        if (total > 0) {
                            val percent = (downloaded * 100 / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(downloaded, total)
                            }
                        }
                    }
                    output.flush()
                }
            }

            onProgress(downloaded, total.coerceAtLeast(downloaded))
            apkFile
        } catch (e: CancellationException) {
            apkFile.delete()
            throw e
        } catch (e: Exception) {
            apkFile.delete()
            Log.e(TAG, "下载 APK 失败", e)
            throw e
        } finally {
            connection.disconnect()
        }
    }

    /**
     * 触发系统安装界面。
     *
     * Android 8.0+ 需要用户已授予「安装未知来源应用」权限，
     * 否则系统安装器会拒绝安装。
     */
    fun install(apkFile: File) {
        val apkUri: Uri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.fileprovider",
            apkFile
        )

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
    }

    /** 清理下载目录中的旧 APK，避免占用空间 */
    fun cleanOldApkFiles() {
        try {
            val dir = appContext.getExternalFilesDir(null) ?: return
            dir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".apk", ignoreCase = true) }
                ?.forEach { it.delete() }
        } catch (e: Exception) {
            Log.w(TAG, "清理旧 APK 失败", e)
        }
    }

    private companion object {
        const val TAG = "Updater"
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        const val USER_AGENT = "NoteFlow-Android"
        const val CONNECT_TIMEOUT_MS = 20_000
        const val READ_TIMEOUT_MS = 60_000
        const val BUFFER_SIZE = 8192
    }
}

