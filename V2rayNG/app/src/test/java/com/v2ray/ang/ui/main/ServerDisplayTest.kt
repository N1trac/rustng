package com.v2ray.ang.ui.main

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class ServerDisplayTest {
    private fun row(id: String, name: String, ping: Long) =
        ServerRowUiModel(id, ProfileItem(configType = EConfigType.VLESS), name, "", "", ping, "")

    private val rows = listOf(row("1", "C", -1), row("2", "b", 65), row("3", "A", 0), row("4", "B", 15))

    @Test
    fun orderingPreservesInputAndPlacesUnmeasuredLast() {
        assertSame(rows, ServerDisplay().arrange(rows))
        assertEquals(listOf("4", "2", "1", "3"), ServerDisplay(ServerOrder.Latency).arrange(rows).map { it.guid })
        assertEquals(listOf("3", "2", "4", "1"), ServerDisplay(ServerOrder.Name).arrange(rows).map { it.guid })
        assertEquals(listOf("1", "2", "3", "4"), rows.map { it.guid })
    }

    @Test
    fun favoriteIdsSurviveRestartAndDoNotDuplicateLargeGroups() {
        val group = List(5000) { row(it.toString(), "same", 0) }
        val settings = ServerDisplay(ServerOrder.Favorites, true).toggle("4900").toggle("2").toggle("missing")
        val restored = ServerDisplay.decode(settings.encode())
        assertEquals(settings, restored)
        val sorted = restored.arrange(group)
        assertSame(group[2], sorted.first())
        assertSame(group[4900], sorted[1])
        assertEquals(group.size, sorted.distinctBy { it.guid }.size)
        assertSame(group[4900], restored.toggle("2").arrange(group).first())
    }

    @Test
    fun unknownOptionsFallBackToManual() {
        assertEquals(ServerDisplay(), ServerDisplay.decode(setOf("order:unknown", "id:")))
    }
}
