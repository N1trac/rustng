package com.v2ray.ang.core

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ProfileChangeTest {
    private val first = ProfileItem.create(EConfigType.VLESS)
    private val next = ProfileItem.create(EConfigType.TROJAN)
    private val custom = ProfileItem.create(EConfigType.CUSTOM)

    @Test
    fun onlyCurrentSelectionCanChangeLiveInterface() {
        assertEquals(ProfileChange.SWITCH, profileChange("n", "n", true, first, next))
        assertEquals(ProfileChange.IGNORE, profileChange("n", "other", true, first, next))
        assertEquals(ProfileChange.IGNORE, profileChange("n", "n", false, first, next))
        assertEquals(ProfileChange.IGNORE, profileChange("n", null, true, first, next))
    }

    @Test
    fun specialProfilesUseFullRestart() {
        assertEquals(ProfileChange.RESTART, profileChange("n", "n", true, custom, next))
        assertEquals(ProfileChange.RESTART, profileChange("n", "n", true, first, custom))
        assertEquals(ProfileChange.RESTART, profileChange("n", "n", true, first, null))
        assertEquals(ProfileChange.RESTART, profileChange("n", "n", true, null, next))
        assertEquals(ProfileChange.RESTART, profileChange("n", "n", true, first.copy(browserDialerMode = "WebView"), next))
        assertEquals(ProfileChange.RESTART, profileChange("n", "n", true, first, next.copy(browserDialerMode = "OkHttp")))
    }
}
