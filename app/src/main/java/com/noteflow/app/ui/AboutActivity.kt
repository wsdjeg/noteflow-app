package com.noteflow.app.ui

import android.app.ProgressDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.noteflow.app.R
import com.noteflow.app.databinding.ActivityAboutBinding
import com.noteflow.app.update.UpdateCheckResult
import com.noteflow.app.update.UpdateChecker
import com.noteflow.app.update.UpdateFormat
import com.noteflow.app.update.UpdateInfo
import com.noteflow.app.update.Updater
import io.noties.markwon.Markwon
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 关于页面：版本信息 + 项目链接 + 自更新入口。
 *
 * 自更新流程：
 *  1. [UpdateChecker] 请求 GitHub Releases 判断是否有新版本；
 *  2. 弹出更新对话框展示更新说明（Markdown 渲染）；
 *  3. [Updater] 下载 APK 到应用专属目录并触发系统安装器。
 */
class AboutActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAboutBinding
    private lateinit var markwon: Markwon
    private lateinit var updateChecker: UpdateChecker
    private lateinit var updater: Updater

    private var downloadJob: Job? = null
    private var downloadDialog: AlertDialog? = null
    private var downloadProgressBar: ProgressBar? = null
    private var downloadProgressText: TextView? = null

    private var buildInfoText: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAboutBinding.inflate(layoutInflater)
        setContentView(binding.root)

        markwon = Markwon.create(this)
        updateChecker = UpdateChecker(this)
        updater = Updater(this)

        setupToolbar()
        setVersionText()
        setupLinks()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.title = getString(R.string.title_about)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
    }

    // ── 版本信息 ──────────────────────────────────────────────────

    private fun setVersionText() {
        val rawVersion = updateChecker.currentVersionName()
        val commit = UpdateChecker.extractDevCommitHash(rawVersion)

        // 开发版版本号形如 1.1-dev-300ee6d：
        // 版本行只展示 1.1-dev，commit hash 归入构建行
        val displayVersion = if (commit != null) {
            val index = rawVersion.indexOf("-dev-")
            if (index >= 0) rawVersion.substring(0, index + 4) else rawVersion
        } else {
            rawVersion
        }

        val buildDate = resolveBuildDate()
        val buildLabel = if (commit != null) {
            getString(R.string.about_build_format, commit, buildDate)
        } else {
            getString(R.string.about_build_date_only, buildDate)
        }

        binding.tvVersion.text = getString(R.string.about_version_format, displayVersion)
        binding.tvBuild.text = buildLabel
        buildInfoText = getString(R.string.about_copy_info, displayVersion, buildLabel)

        // 点击构建信息卡片可复制版本信息，便于反馈问题
        binding.versionInfo.setOnClickListener { copyBuildInfo() }
    }

    /**
     * 用 APK 文件修改时间近似构建时间。
     */
    private fun resolveBuildDate(): String = try {
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val buildTime = File(packageInfo.applicationInfo.sourceDir).lastModified()
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(buildTime))
    } catch (e: PackageManager.NameNotFoundException) {
        Log.w(TAG, "读取包信息失败", e)
        getString(R.string.about_build_date_unknown)
    }

    private fun copyBuildInfo() {
        val text = buildInfoText ?: return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))
        Toast.makeText(this, R.string.about_build_info_copied, Toast.LENGTH_SHORT).show()
    }

    // ── 链接列表 ──────────────────────────────────────────────────

    private fun setupLinks() {
        addLinkRow(
            R.string.about_link_github_title,
            R.string.about_link_github_subtitle,
            R.drawable.ic_about_github
        ) { openUrl("https://github.com/${UpdateChecker.REPO}") }

        addLinkRow(
            R.string.about_link_changelog_title,
            R.string.about_link_changelog_subtitle,
            R.drawable.ic_about_history
        ) { openUrl("https://github.com/${UpdateChecker.REPO}/blob/master/CHANGELOG.md") }

        addLinkRow(
            R.string.about_link_issues_title,
            R.string.about_link_issues_subtitle,
            R.drawable.ic_about_bug
        ) { openUrl("https://github.com/${UpdateChecker.REPO}/issues") }

        addLinkRow(
            R.string.check_update,
            R.string.about_link_check_update_subtitle,
            R.drawable.ic_about_refresh
        ) { checkForUpdates() }
    }

    /**
     * 往链接卡片中追加一行。首行不显示分隔线。
     */
    private fun addLinkRow(
        titleRes: Int,
        subtitleRes: Int,
        iconRes: Int,
        action: () -> Unit
    ) {
        val container = binding.layoutLinks
        val row = LayoutInflater.from(this).inflate(R.layout.item_about_link, container, false)

        row.findViewById<TextView>(R.id.tv_link_title).setText(titleRes)
        row.findViewById<TextView>(R.id.tv_link_subtitle).setText(subtitleRes)
        row.findViewById<ImageView>(R.id.iv_link_icon).setImageResource(iconRes)
        row.findViewById<View>(R.id.link_divider).visibility =
            if (container.childCount == 0) View.GONE else View.VISIBLE
        row.findViewById<View>(R.id.link_content).setOnClickListener { action() }

        container.addView(row)
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Log.w(TAG, "打开链接失败", e)
            toast(getString(R.string.open_link_failed, url))
        }
    }

    // ── 检查更新 ──────────────────────────────────────────────────

    private fun checkForUpdates() {
        val loading = ProgressDialog(this).apply {
            setMessage(getString(R.string.checking_update))
            setCancelable(false)
            show()
        }

        lifecycleScope.launch {
            val result = try {
                updateChecker.checkForUpdate()
            } catch (e: CancellationException) {
                loading.dismiss()
                throw e
            } catch (e: Exception) {
                UpdateCheckResult.Failure(e.message)
            }

            loading.dismiss()
            if (isFinishing || isDestroyed) return@launch
            handleCheckResult(result)
        }
    }

    private fun handleCheckResult(result: UpdateCheckResult) {
        when (result) {
            is UpdateCheckResult.Available -> showUpdateDialog(result.info)

            is UpdateCheckResult.UpToDate -> toast(
                if (result.isDev) {
                    getString(R.string.latest_dev_version, result.currentVersion)
                } else {
                    getString(R.string.latest_version, result.currentVersion)
                }
            )

            is UpdateCheckResult.RateLimited -> showRateLimitError(result.resetEpochSeconds)

            is UpdateCheckResult.NoRelease -> toast(getString(R.string.no_versions_available))

            is UpdateCheckResult.Failure -> {
                val message = result.message
                toast(
                    if (message.isNullOrBlank()) getString(R.string.parse_update_failed)
                    else getString(R.string.check_update_failed, message)
                )
            }
        }
    }

    private fun showRateLimitError(resetEpochSeconds: String?) {
        var message = getString(R.string.github_rate_limit)
        message += if (resetEpochSeconds != null) {
            try {
                val resetTime = resetEpochSeconds.toLong() * 1000
                val formatter = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                getString(R.string.rate_limit_reset, formatter.format(Date(resetTime)))
            } catch (e: NumberFormatException) {
                getString(R.string.try_again_later)
            }
        } else {
            getString(R.string.try_again_later)
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.check_update_failed_title)
            .setMessage(message)
            .setPositiveButton(R.string.open_in_browser) { _, _ ->
                openUrl(UpdateChecker.RELEASES_URL)
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    // ── 更新对话框 ────────────────────────────────────────────────

    private fun showUpdateDialog(info: UpdateInfo) {
        val currentVersion = updateChecker.currentVersionName()

        // 顶部纯文本信息
        val infoText = buildString {
            append(getString(R.string.current_version_label, currentVersion))
            append(
                getString(
                    R.string.latest_version_label,
                    info.releaseName.ifBlank { info.versionName }
                )
            )
            if (info.isPrerelease) append(getString(R.string.type_prerelease))
            append(
                getString(R.string.release_time, UpdateFormat.formatPublishedAt(info.publishedAt))
            )
            if (info.apkSize > 0) {
                append(getString(R.string.apk_size, UpdateFormat.formatFileSize(info.apkSize)))
            }
        }

        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_update_info, null)
        dialogView.findViewById<TextView>(R.id.tv_update_info).text = infoText
        markwon.setMarkdown(
            dialogView.findViewById<TextView>(R.id.tv_update_body),
            info.releaseBody.ifBlank { getString(R.string.no_release_notes) }
        )

        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.new_version_found)
            .setView(dialogView)
            .setNeutralButton(R.string.open_in_browser) { _, _ ->
                openUrl(UpdateChecker.RELEASES_URL)
            }

        val apkUrl = info.apkUrl
        if (apkUrl != null) {
            builder.setPositiveButton(R.string.download_install) { _, _ ->
                downloadAndInstall(apkUrl, info.apkName)
            }
            builder.setNegativeButton(R.string.later, null)
        } else {
            builder.setPositiveButton(R.string.ok, null)
        }

        builder.show()
    }

    // ── 下载与安装 ────────────────────────────────────────────────

    private fun downloadAndInstall(apkUrl: String, apkName: String?) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_download_progress, null)
        val progressBar = dialogView.findViewById<ProgressBar>(R.id.progress_bar)
        val progressText = dialogView.findViewById<TextView>(R.id.progress_text)

        progressBar.max = 100
        progressBar.progress = 0
        progressText.text = getString(R.string.preparing_download)

        downloadProgressBar = progressBar
        downloadProgressText = progressText

        downloadDialog = AlertDialog.Builder(this)
            .setTitle(R.string.downloading_update)
            .setView(dialogView)
            .setCancelable(false)
            .setNegativeButton(R.string.action_cancel) { _, _ -> downloadJob?.cancel() }
            .show()

        downloadJob = lifecycleScope.launch {
            try {
                val apkFile = updater.download(apkUrl, apkName) { downloaded, total ->
                    // onProgress 在 IO 线程回调，切回主线程更新 UI
                    runOnUiThread { updateDownloadProgress(downloaded, total) }
                }
                dismissDownloadDialog()
                toast(getString(R.string.download_complete_installing))
                installApk(apkFile)
            } catch (e: CancellationException) {
                dismissDownloadDialog()
                throw e
            } catch (e: Exception) {
                dismissDownloadDialog()
                Log.e(TAG, "下载 APK 失败", e)
                toast(getString(R.string.download_failed, e.message.orEmpty()))
            }
        }
    }

    private fun updateDownloadProgress(downloaded: Long, total: Long) {
        val bar = downloadProgressBar ?: return
        val text = downloadProgressText ?: return
        if (total <= 0) {
            text.text = UpdateFormat.formatFileSize(downloaded)
            return
        }
        val percent = (downloaded * 100 / total).toInt()
        bar.progress = percent
        text.text = getString(
            R.string.download_progress_format,
            percent,
            UpdateFormat.formatFileSize(downloaded),
            UpdateFormat.formatFileSize(total)
        )
    }

    private fun dismissDownloadDialog() {
        downloadDialog?.takeIf { it.isShowing }?.dismiss()
        downloadDialog = null
        downloadProgressBar = null
        downloadProgressText = null
    }

    /**
     * 启动系统安装器。
     * Android 8.0+ 需要用户授予「安装未知来源应用」权限；
     * 未授权时跳转到对应的系统设置页。
     */
    private fun installApk(apkFile: File) {
        if (!canInstallPackages()) {
            toast(getString(R.string.install_permission_required))
            openInstallPermissionSettings()
            return
        }

        try {
            updater.install(apkFile)
        } catch (e: Exception) {
            Log.e(TAG, "启动安装失败", e)
            toast(getString(R.string.install_failed, e.message.orEmpty()))
        }
    }

    private fun canInstallPackages(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    private fun openInstallPermissionSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (e: Exception) {
                Log.w(TAG, "打开安装权限设置失败", e)
            }
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        downloadJob?.cancel()
        super.onDestroy()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private companion object {
        const val TAG = "AboutActivity"
    }
}

