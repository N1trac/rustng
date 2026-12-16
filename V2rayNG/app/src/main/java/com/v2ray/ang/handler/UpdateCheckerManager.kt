package com.v2ray.ang.handler

import android.os.Build
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.dto.CheckUpdateResult
import com.v2ray.ang.dto.GitHubRelease
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object UpdateCheckerManager {
    suspend fun checkForUpdate(includePreRelease: Boolean = false): CheckUpdateResult = withContext(Dispatchers.IO) {
        val url = AppConfig.APP_API_URL
        val proxyUsername = SettingsManager.getSocksUsername()
        val proxyPassword = SettingsManager.getSocksPassword()

        var response = HttpUtil.getUrlContent(
            UrlContentRequest(
                url = url,
                timeout = 5000
            )
        )
        if (response.isNullOrEmpty()) {
            val httpPort = SettingsManager.getHttpPort()
            response = HttpUtil.getUrlContent(
                UrlContentRequest(
                    url = url,
                    timeout = 5000,
                    httpPort = httpPort,
                    proxyUsername = proxyUsername,
                    proxyPassword = proxyPassword
                )
            )
                ?: throw IllegalStateException("Failed to get response")
        }

        val releases = JsonUtil.fromJsonSafe(response, Array<GitHubRelease>::class.java)
            ?: throw IllegalStateException("Invalid release list")
        val latestRelease = releases.firstOrNull {
            (includePreRelease || !it.prerelease) && it.tagName.matches(Regex("v?[0-9]+([.][0-9]+){1,3}(-[a-zA-Z0-9.-]+)?"))
        }
        if (latestRelease == null) {
            return@withContext CheckUpdateResult(hasUpdate = false)
        }

        val latestVersion = latestRelease.tagName.removePrefix("v")
        LogUtil.i(
            AppConfig.TAG,
            "Found new version: $latestVersion (current: ${BuildConfig.VERSION_NAME})"
        )

        return@withContext if (compareVersions(latestVersion, BuildConfig.VERSION_NAME) > 0) {
            val downloadUrl = getDownloadUrl(latestRelease, Build.SUPPORTED_ABIS[0])
            CheckUpdateResult(
                hasUpdate = true,
                latestVersion = latestVersion,
                releaseNotes = latestRelease.body,
                downloadUrl = downloadUrl,
                isPreRelease = latestRelease.prerelease
            )
        } else {
            CheckUpdateResult(hasUpdate = false)
        }
    }

    internal fun compareVersions(version1: String, version2: String): Int {
        val v1 = version1.substringBefore("-").split(".")
        val v2 = version2.substringBefore("-").split(".")

        for (i in 0 until maxOf(v1.size, v2.size)) {
            val num1 = if (i < v1.size) v1[i].toIntOrNull() ?: return 0 else 0
            val num2 = if (i < v2.size) v2[i].toIntOrNull() ?: return 0 else 0
            if (num1 != num2) return num1 - num2
        }
        return 0
    }

    internal fun compatibleAsset(
        assets: List<GitHubRelease.Asset>,
        abi: String,
        fdroid: Boolean,
    ): GitHubRelease.Asset? {
        val candidates = assets.filter {
            it.name.startsWith("RustNG", true) && it.name.endsWith(".apk", true) &&
                it.name.contains("fdroid", true) == fdroid && !it.name.contains("debug", true)
        }
        return candidates.firstOrNull { it.name.endsWith("$abi.apk", true) }
            ?: candidates.firstOrNull { it.name.endsWith("universal.apk", true) }
    }

    private fun getDownloadUrl(release: GitHubRelease, abi: String): String {
        return compatibleAsset(release.assets, abi, BuildConfig.APPLICATION_ID.endsWith(".fdroid"))?.browserDownloadUrl
            ?: throw IllegalStateException("No compatible APK found")
    }
}
