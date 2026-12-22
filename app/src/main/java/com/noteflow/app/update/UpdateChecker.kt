package com.noteflow.app.update

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 更新检查结果。
 */
sealed class UpdateCheckResult {
    /** 已是最新版本 */
    data class UpToDate(val currentVersion: String, val isDev: Boolean) : UpdateCheckResult()

    /** 有新版本可用 */
    data class Available(val info: UpdateInfo) : UpdateCheckResult()

    /** 触碰到 GitHub API 速率限制 */
    data class RateLimited(val resetEpochSeconds: String?) : UpdateCheckResult()

    /** 仓库里还没有任何可用的 release */
    object NoRelease : UpdateCheckResult()

    /** 网络错误或解析失败 */
    data class Failure(val message: String?) : UpdateCheckResult()
}

/**
 * 远端 Release 信息（已解析出 APK 下载地址）。
 */
data class UpdateInfo(
    val versionName: String,
    val releaseName: String,
    val releaseBody: String,
    val publishedAt: String,
    val isPrerelease: Boolean,
    val apkUrl: String?,
    val apkName: String?,
    val apkSize: Long
)

/**
 * 基于 GitHub Releases 的自更新检查器。
 *
 * 版本号约定（与 CI 保持一致）：
 *  - 开发版：`1.1-dev-abc1234`，CI 在构建时注入短 commit hash；
 *  - 稳定版：`1.1`。
 *
 * 检查逻辑：
 *  - 开发版：优先升级到同号正式版；否则比较 prerelease 的 commit hash；
 *  - 稳定版：比较最新稳定版 / 预发布版的版本号。
 *
 * 为减少 API 调用次数（未认证时 60 次/小时），响应会按 ETag 缓存到
 * SharedPreferences，命中 304 时直接使用缓存（304 不消耗速率限制配额）。
 */
class UpdateChecker(context: Context) {

    private val appContext: Context = context.applicationContext

    private val prefs: SharedPreferences
        get() = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 当前应用版本号，如 `1.1-dev-abc1234` */
    fun currentVersionName(): String {
        return try {
            val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            info.versionName ?: UNKNOWN_VERSION
        } catch (e: PackageManager.NameNotFoundException) {
            UNKNOWN_VERSION
        }
    }

    /**
     * 检查是否有新版本。必须在协程中调用（内部切换到 IO 线程）。
     */
    suspend fun checkForUpdate(): UpdateCheckResult = withContext(Dispatchers.IO) {
        val currentVersion = currentVersionName()

        val response: HttpResponse = try {
            httpGet(API_RELEASES, prefs.getString(KEY_ETAG_RELEASES, null))
        } catch (e: IOException) {
            Log.w(TAG, "检查更新失败", e)
            return@withContext UpdateCheckResult.Failure(e.message)
        }

        when {
            // 304: 使用缓存的响应体，不消耗速率限制配额
            response.code == HTTP_NOT_MODIFIED -> processCachedReleases(currentVersion)

            response.code == HTTP_FORBIDDEN ->
                UpdateCheckResult.RateLimited(response.rateLimitReset)

            response.code !in 200..299 -> UpdateCheckResult.Failure("HTTP ${response.code}")

            else -> {
                val body = response.body.orEmpty()
                response.etag?.let { etag ->
                    prefs.edit()
                        .putString(KEY_ETAG_RELEASES, etag)
                        .putString(KEY_CACHED_RELEASES, body)
                        .apply()
                }
                try {
                    processReleases(JSONArray(body), currentVersion)
                } catch (e: Exception) {
                    Log.e(TAG, "解析 release JSON 失败", e)
                    UpdateCheckResult.Failure(e.message)
                }
            }
        }
    }

    // ── Release 处理 ──────────────────────────────────────────────

    private suspend fun processCachedReleases(currentVersion: String): UpdateCheckResult {
        val cached = prefs.getString(KEY_CACHED_RELEASES, null)
            ?: return UpdateCheckResult.Failure(null)
        return try {
            processReleases(JSONArray(cached), currentVersion)
        } catch (e: Exception) {
            Log.e(TAG, "解析缓存 releases 失败", e)
            UpdateCheckResult.Failure(e.message)
        }
    }

    /**
     * 处理 releases 列表，判断是否比当前版本更新。
     */
    private suspend fun processReleases(
        releases: JSONArray,
        currentVersion: String
    ): UpdateCheckResult {
        if (releases.length() == 0) return UpdateCheckResult.NoRelease

        val isDev = currentVersion.contains(DEV_TAG)

        if (isDev) {
            // 开发版：先看看同号正式版是否已发布（如 1.1-dev → 1.1）
            val latestStable = firstRelease(releases) { !it.optBoolean("prerelease", false) }
            if (latestStable != null) {
                val stableVersion = extractVersion(latestStable)
                if (compareVersions(stableVersion, currentVersion) > 0) {
                    return UpdateCheckResult.Available(buildUpdateInfo(latestStable, false))
                }
            }

            // 开发版：比较 prerelease 的 commit hash
            val prerelease = firstRelease(releases) { it.optBoolean("prerelease", false) }
                ?: return fetchPrereleaseByTag(currentVersion)

            return comparePrerelease(prerelease, currentVersion)
        }

        // 稳定版：分别找到最新稳定版与最新预发布版，取版本号更大者
        val latestStable = firstRelease(releases) { !it.optBoolean("prerelease", false) }
        val latestPrerelease = firstRelease(releases) { it.optBoolean("prerelease", false) }

        val latest: JSONObject? = if (latestStable != null && latestPrerelease != null) {
            val stableVersion = extractVersion(latestStable)
            val preVersion = extractVersion(latestPrerelease)
            if (compareVersions(preVersion, stableVersion) > 0) latestPrerelease else latestStable
        } else {
            latestStable ?: latestPrerelease
        }

        if (latest == null) return UpdateCheckResult.NoRelease

        val latestVersion = extractVersion(latest)
        if (compareVersions(latestVersion, currentVersion) <= 0) {
            return UpdateCheckResult.UpToDate(currentVersion, false)
        }

        return UpdateCheckResult.Available(
            buildUpdateInfo(latest, latest.optBoolean("prerelease", false))
        )
    }

    /**
     * Fallback：当 /releases 列表未返回 prerelease 时，通过 tag 直接获取。
     * CI 使用 delete + recreate 方式更新 prerelease，列表接口偶尔会漏掉它。
     */
    private suspend fun fetchPrereleaseByTag(currentVersion: String): UpdateCheckResult {
        val response: HttpResponse = try {
            httpGet(API_PRERELEASE_TAG, prefs.getString(KEY_ETAG_PRERELEASE, null))
        } catch (e: IOException) {
            Log.w(TAG, "获取 prerelease 失败", e)
            return UpdateCheckResult.NoRelease
        }

        if (response.code == HTTP_NOT_MODIFIED) {
            val cached = prefs.getString(KEY_CACHED_PRERELEASE, null)
                ?: return UpdateCheckResult.NoRelease
            return try {
                comparePrerelease(JSONObject(cached), currentVersion)
            } catch (e: Exception) {
                UpdateCheckResult.NoRelease
            }
        }

        if (response.code == HTTP_FORBIDDEN) {
            return UpdateCheckResult.RateLimited(response.rateLimitReset)
        }
        if (response.code !in 200..299) return UpdateCheckResult.NoRelease

        val body = response.body ?: return UpdateCheckResult.NoRelease
        response.etag?.let { etag ->
            prefs.edit()
                .putString(KEY_ETAG_PRERELEASE, etag)
                .putString(KEY_CACHED_PRERELEASE, body)
                .apply()
        }
        return try {
            comparePrerelease(JSONObject(body), currentVersion)
        } catch (e: Exception) {
            UpdateCheckResult.NoRelease
        }
    }

    /** 比较 prerelease 的 commit hash 决定是否需要提示更新 */
    private fun comparePrerelease(
        prerelease: JSONObject,
        currentVersion: String
    ): UpdateCheckResult {
        val remoteHash = extractDevCommitHash(extractVersion(prerelease))
        val localHash = extractDevCommitHash(currentVersion)

        // commit hash 相同 -> 已是最新开发版
        if (remoteHash != null && remoteHash == localHash) {
            return UpdateCheckResult.UpToDate(currentVersion, true)
        }
        return UpdateCheckResult.Available(buildUpdateInfo(prerelease, true))
    }

    private fun buildUpdateInfo(release: JSONObject, isPrerelease: Boolean): UpdateInfo {
        var apkUrl: String? = null
        var apkName: String? = null
        var apkSize = 0L

        release.optJSONArray("assets")?.let { assets ->
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name", "")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkUrl = asset.optString("browser_download_url", "")
                    apkName = name
                    apkSize = asset.optLong("size", 0)
                    break
                }
            }
        }

        return UpdateInfo(
            versionName = extractVersion(release),
            releaseName = release.optString("name", ""),
            releaseBody = release.optString("body", ""),
            publishedAt = release.optString("published_at", ""),
            isPrerelease = isPrerelease,
            apkUrl = apkUrl,
            apkName = apkName,
            apkSize = apkSize
        )
    }

    // ── HTTP ──────────────────────────────────────────────────────

    private class HttpResponse(
        val code: Int,
        val body: String?,
        val etag: String?,
        val rateLimitReset: String?
    )

    private fun httpGet(url: String, etag: String?): HttpResponse {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github.v3+json")
            setRequestProperty("User-Agent", USER_AGENT)
            if (etag != null) setRequestProperty("If-None-Match", etag)
        }
        try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            return HttpResponse(
                code = code,
                body = body,
                etag = connection.getHeaderField("ETag"),
                rateLimitReset = connection.getHeaderField("X-RateLimit-Reset")
            )
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val TAG = "UpdateChecker"

        /** GitHub 仓库，owner/repo */
        const val REPO = "wsdjeg/noteflow-app"

        /** releases 页面，供「在浏览器中打开」使用 */
        const val RELEASES_URL = "https://github.com/wsdjeg/noteflow-app/releases"

        // GitHub API：获取 releases（含 prerelease）
        private const val API_RELEASES =
            "https://api.github.com/repos/wsdjeg/noteflow-app/releases?per_page=10"

        // GitHub API：通过 tag 直接获取 prerelease（fallback）
        private const val API_PRERELEASE_TAG =
            "https://api.github.com/repos/wsdjeg/noteflow-app/releases/tags/prerelease"

        const val PREFS_NAME = "noteflow_update_cache"
        private const val KEY_ETAG_RELEASES = "etag_releases"
        private const val KEY_CACHED_RELEASES = "cached_releases"
        private const val KEY_ETAG_PRERELEASE = "etag_prerelease"
        private const val KEY_CACHED_PRERELEASE = "cached_prerelease"

        private const val USER_AGENT = "NoteFlow-Android"
        private const val TIMEOUT_MS = 20_000
        private const val HTTP_NOT_MODIFIED = 304
        private const val HTTP_FORBIDDEN = 403
        private const val DEV_TAG = "-dev"
        private const val UNKNOWN_VERSION = "unknown"

        /** 预发布 tag 无法解析出正式版本号时使用 name 中的版本号 */
        private val VERSION_PATTERN = Regex("v(\\d[\\d.]*[-\\w]*)")

        /**
         * 从 release JSON 中提取版本号。
         * 稳定版 tag_name `v1.1` -> `1.1`；
         * 预发布 tag_name 为 `prerelease`，改从 name `PreRelease v1.1-dev-abc1234` 提取。
         */
        fun extractVersion(release: JSONObject): String {
            val tagName = release.optString("tag_name", "")
            if (tagName.startsWith("v") && tagName != "prerelease") {
                return tagName.substring(1)
            }
            val name = release.optString("name", "")
            VERSION_PATTERN.find(name)?.let { return it.groupValues[1] }
            return ""
        }

        /**
         * 比较版本号，支持 `1.1`、`1.1-dev`、`1.1-dev-abc1234`。
         * `-dev` 视为同号预发布，低于同号正式版。
         *
         * @return >0 表示 v1 > v2，0 相等，<0 表示 v1 < v2
         */
        fun compareVersions(v1: String?, v2: String?): Int {
            if (v1.isNullOrEmpty()) return -1
            if (v2.isNullOrEmpty()) return 1

            val isDev1 = v1.contains(DEV_TAG)
            val isDev2 = v2.contains(DEV_TAG)

            val base1 = v1.replace(Regex("-dev.*$"), "").trimEnd('.')
            val base2 = v2.replace(Regex("-dev.*$"), "").trimEnd('.')

            val parts1 = base1.split(".")
            val parts2 = base2.split(".")

            for (i in 0 until maxOf(parts1.size, parts2.size)) {
                val p1 = parts1.getOrNull(i)?.toIntOrNull() ?: 0
                val p2 = parts2.getOrNull(i)?.toIntOrNull() ?: 0
                if (p1 != p2) return p1 - p2
            }

            // 基础版本号相同：dev 版本低于正式版
            if (isDev1 && !isDev2) return -1
            if (!isDev1 && isDev2) return 1
            return 0
        }

        /**
         * 从版本号中提取 dev 之后的 commit hash。
         * `1.1-dev-abc1234` -> `abc1234`；没有 hash 时返回 null。
         */
        fun extractDevCommitHash(version: String?): String? {
            if (version == null) return null
            val index = version.indexOf("$DEV_TAG-")
            if (index >= 0) return version.substring(index + DEV_TAG.length + 1)
            return null
        }

        private inline fun firstRelease(
            releases: JSONArray,
            predicate: (JSONObject) -> Boolean
        ): JSONObject? {
            for (i in 0 until releases.length()) {
                val release = releases.optJSONObject(i) ?: continue
                if (predicate(release)) return release
            }
            return null
        }
    }
}

/**
 * 更新相关文本格式化工具。
 */
object UpdateFormat {

    /** `2025-05-04T12:00:00Z` -> `2025-05-04 20:00`（本地时区） */
    fun formatPublishedAt(publishedAt: String): String {
        return try {
            val input = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.getDefault()).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val date: Date = input.parse(publishedAt) ?: return publishedAt
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(date)
        } catch (e: Exception) {
            publishedAt
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        if (bytes < 1024 * 1024) {
            return String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
        }
        if (bytes < 1024L * 1024 * 1024) {
            return String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024))
        }
        return String.format(Locale.getDefault(), "%.2f GB", bytes / (1024.0 * 1024 * 1024))
    }
}

