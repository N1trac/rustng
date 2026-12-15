package com.v2ray.ang.ui.main

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.ServersCache
import com.v2ray.ang.enums.EConfigType
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class ServerGroupCacheTest {
    @Test
    fun returnsCachedGroupUntilRefreshOrInvalidation() = runBlocking {
        val cache = mutableMapOf<String, ServerGroupUiState>()
        val mutex = Mutex()
        var loads = 0
        suspend fun read(force: Boolean = false) = cachedGroup(cache, mutex, "id", force) {
            loads++
            ServerGroupUiState()
        }
        val first = read()
        assertSame(first, read())
        assertEquals(1, loads)
        val refreshed = read(true)
        assertSame(refreshed, read())
        assertEquals(2, loads)
        cache.clear()
        read()
        assertEquals(3, loads)
    }

    @Test
    fun largeSearchReusesRowsAndKeepsServerOrder() = runBlocking {
        val servers = List(5000) {
            ServersCache(it.toString(), ProfileItem(configType = EConfigType.VLESS, remarks = "Node $it"))
        }
        val rows = servers.map {
            ServerRowUiModel(it.guid, it.profile, it.profile.remarks, "", "", 0L, "")
        }
        val group = ServerGroupUiState(servers, rows)
        val result = group.filtered("^node (42|4999)$")
        assertEquals(listOf("42", "4999"), result.servers.map { it.guid })
        assertSame(rows[42], result.rows.first())
        assertSame(rows.last(), result.rows.last())
        assertSame(group, group.filtered("  "))
        assertSame(group, group.filtered("["))
    }
}
