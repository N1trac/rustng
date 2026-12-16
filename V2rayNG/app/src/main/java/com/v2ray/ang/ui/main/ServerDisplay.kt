package com.v2ray.ang.ui.main

import com.v2ray.ang.R

enum class ServerOrder(val label: Int) {
    Manual(R.string.rust_manual),
    Favorites(R.string.rust_favorites),
    Name(R.string.rust_name),
    Latency(R.string.title_sort_by_test_results)
}

data class ServerDisplay(
    val order: ServerOrder = ServerOrder.Manual,
    val compact: Boolean = false,
    val favorites: Set<String> = emptySet(),
) {
    fun toggle(guid: String) = copy(
        favorites = if (guid in favorites) favorites - guid else favorites + guid
    )

    fun encode(): MutableSet<String> = favorites.mapTo(mutableSetOf()) { "id:$it" }.apply {
        if (compact) add("compact")
        add("order:${order.name}")
    }

    companion object {
        fun decode(values: Set<String>) = ServerDisplay(
            order = ServerOrder.entries.firstOrNull { "order:${it.name}" in values } ?: ServerOrder.Manual,
            compact = "compact" in values,
            favorites = values.filter { it.startsWith("id:") && it.length > 3 }
                .mapTo(mutableSetOf()) { it.substring(3) },
        )
    }
}

internal data class VisibleServers(val rows: List<ServerRowUiModel>, val display: ServerDisplay)

// Only the presentation changes. Bulk actions always use the source group and its search filter.
internal fun ServerDisplay.arrange(rows: List<ServerRowUiModel>): List<ServerRowUiModel> = when (order) {
    ServerOrder.Manual -> rows
    ServerOrder.Favorites -> if (favorites.isEmpty()) rows else {
        val (pinned, others) = rows.partition { it.guid in favorites }
        pinned + others
    }
    ServerOrder.Name -> rows.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.remarks })
    ServerOrder.Latency -> rows.sortedBy { if (it.testDelayMillis > 0) it.testDelayMillis else Long.MAX_VALUE }
}
