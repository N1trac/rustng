package com.v2ray.ang.ui.main

import com.v2ray.ang.dto.entities.ServersCache
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.regex.PatternSyntaxException

// The caller serializes loads per group. Other groups can load while this one is decoded.
internal suspend fun cachedGroup(
    cache: MutableMap<String, ServerGroupUiState>,
    mutex: Mutex,
    id: String,
    forceRefresh: Boolean,
    load: suspend () -> ServerGroupUiState,
): ServerGroupUiState {
    if (!forceRefresh) mutex.withLock { cache[id] }?.let { return it }
    val group = load()
    mutex.withLock {
        currentCoroutineContext().ensureActive()
        cache[id] = group
    }
    return group
}

internal suspend fun ServerGroupUiState.filtered(query: String): ServerGroupUiState {
    val keyword = query.trim()
    if (keyword.isEmpty()) return this
    val regex = try {
        Regex(keyword, RegexOption.IGNORE_CASE)
    } catch (_: PatternSyntaxException) {
        return this
    }
    val matches = ArrayList<ServersCache>()
    val matchingRows = ArrayList<ServerRowUiModel>()
    val context = currentCoroutineContext()
    servers.forEachIndexed { index, server ->
        context.ensureActive()
        val profile = server.profile
        if (regex.containsMatchIn(profile.remarks) ||
            regex.containsMatchIn(profile.description.orEmpty()) ||
            regex.containsMatchIn(profile.server.orEmpty()) ||
            regex.containsMatchIn(profile.configType.name)
        ) {
            matches.add(server)
            matchingRows.add(rows[index])
        }
    }
    return ServerGroupUiState(matches, matchingRows)
}
