package com.v2ray.ang.handler

import com.v2ray.ang.dto.GitHubRelease.Asset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RustngReleaseTest {
    @Test
    fun selectMatchingReleaseWithUniversalFallback() {
        val universal = Asset("RustNG_1.0.0_universal.apk", "universal")
        val arm = Asset("RustNG_1.0.0_arm64-v8a.apk", "arm")
        val other = listOf("RustNG-debug_arm64-v8a.apk", "RustNG-fdroid_arm64-v8a.apk",
            "v2rayNG_arm64-v8a.apk", "RustNG_arm64-v8a.apk.sha256").map { Asset(it, "") }
        assertNull(UpdateCheckerManager.compatibleAsset(other, "arm64-v8a", false))
        val assets = other + universal + arm
        assertEquals(arm, UpdateCheckerManager.compatibleAsset(assets, "arm64-v8a", false))
        assertEquals(universal, UpdateCheckerManager.compatibleAsset(assets, "x86_64", false))
    }

    @Test
    fun compareNumericVersionsWithoutCrashingOnSuffixes() {
        assertTrue(UpdateCheckerManager.compareVersions("1.10.0", "1.9.9") > 0)
        assertTrue(UpdateCheckerManager.compareVersions("1.1.0-rc1", "1.0.0") > 0)
        assertEquals(0, UpdateCheckerManager.compareVersions("1.0", "1.0.0"))
    }
}
