package com.v2ray.ang.service

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.PowerManager
import android.os.SystemClock
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.core.CoreConfigManager
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.dto.RealPingEvent
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.RustBackend
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SpeedtestManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object RealPingExecutionLimiter {
    private val customConfigMutex = Mutex()

    suspend fun <T> run(configType: EConfigType, block: () -> T): T {
        // Custom profiles bypass speed-test trimming and start complete Xray configs.
        // Parallel teardown can abort the native probe process, so serialize their
        // JNI measurements globally across batches.
        return if (configType == EConfigType.CUSTOM) {
            customConfigMutex.withLock { block() }
        } else {
            block()
        }
    }
}

/**
 * Worker that runs a batch of real-ping tests independently.
 * Each batch owns its own CoroutineScope and can be cancelled separately.
 */
class RealPingWorkerService(
    private val context: Context,
    private val guids: List<String>,
    private val onlyTcp: Boolean = false,
    private val smart: Boolean = true,
    private val fresh: Boolean = false,
    private val onEvent: (RealPingEvent) -> Unit = {}
) {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO + CoroutineName("RealPingBatchWorker"))

    fun start() {
        scope.launch {
            val constrained = context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true ||
                context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
            // Keep the old 32-socket TCP default. Respect an explicitly configured maximum.
            val requested = if (onlyTcp) {
                MmkvManager.decodeSettingsString(AppConfig.PREF_REAL_PING_CONCURRENCY)?.toIntOrNull() ?: 32
            } else SettingsManager.getRealPingConcurrency()
            val limit = pingParallelism(requested,
                Runtime.getRuntime().availableProcessors(), constrained, onlyTcp)
            val round = if (onlyTcp || smart) TcpPingRound(PingNetwork.cacheFor(context), fresh) else null
            val start = SystemClock.elapsedRealtime()
            val progress = PingProgress(guids.size, start)
            val delivery = Mutex()
            runPingQueue(guids, limit) { guid ->
                val result = try {
                    probe(guid, round)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    LogUtil.e(AppConfig.TAG, "Ping worker: probe failed for $guid", error)
                    RealPingEvent.Result(guid, -1L)
                }
                delivery.withLock {
                    currentCoroutineContext().ensureActive()
                    onEvent(result)
                    progress.next(SystemClock.elapsedRealtime())?.let { onEvent(RealPingEvent.Progress(it)) }
                }
            }
            ensureActive()
            onEvent(RealPingEvent.Finish("0"))
        }
    }

    fun cancel() {
        job.cancel()
    }

    private suspend fun probe(guid: String, round: TcpPingRound?): RealPingEvent.Result {
        val config = MmkvManager.decodeServerConfig(guid) ?: return RealPingEvent.Result(guid, -1L)
        val target = config.tcpTarget()
        // 0 is the existing unmeasured value. Never flag a non-TCP profile as unreachable.
        if (onlyTcp && target == null) return RealPingEvent.Result(guid, 0L)
        if (round != null && target != null) {
            val reading = round.measure(guid, config.hashCode(), target) {
                RustBackend.tcpBatch(listOf(target))?.singleOrNull() ?: run {
                    currentCoroutineContext().ensureActive()
                    SpeedtestManager.socketConnectTime(target.first, target.second, 1000)
                }
            }
            if (onlyTcp || reading.millis < 0) {
                val value = if (reading.millis < 0) -1L else reading.millis.coerceAtLeast(1L)
                return RealPingEvent.Result(guid, value, reading.cached, reading.millis == -2L)
            }
        }
        currentCoroutineContext().ensureActive()
        val full = startRealPing(guid, config)
        return RealPingEvent.Result(guid, if (full == 0L) 1L else full)
    }

    private suspend fun startRealPing(guid: String, config: ProfileItem): Long {
        val configResult = CoreConfigManager.getV2rayConfig4Speedtest(context, guid)
        if (!configResult.status) {
            return -1L
        }
        val testUrl = SettingsManager.getDelayTestUrl()
        if (RustBackend.available && (config.configType == EConfigType.VLESS || config.configType == EConfigType.TROJAN)) {
            RustBackend.outboundDelay(configResult.content, testUrl)?.let { return it }
            currentCoroutineContext().ensureActive()
        }
        return RealPingExecutionLimiter.run(config.configType) {
            CoreNativeManager.measureOutboundDelay(configResult.content, testUrl)
        }
    }
}

// One process-local observer owns the cache across successive test services. Include
// underlying networks because the VPN itself may stay up during a Wi-Fi handover.
private object PingNetwork {
    private val cache = TcpPingCache(SystemClock::elapsedRealtime)
    private var observing = false
    private var selected: String? = null
    private var active: Network? = null
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = cache.networkChanged()
        override fun onLost(network: Network) = cache.networkChanged()
        override fun onLinkPropertiesChanged(network: Network, properties: android.net.LinkProperties) =
            cache.networkChanged()
    }

    @Synchronized fun cacheFor(context: Context): TcpPingCache {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
            ?: return TcpPingCache(SystemClock::elapsedRealtime)
        if (!observing) {
            try {
                cm.registerNetworkCallback(NetworkRequest.Builder()
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback)
                observing = true
            } catch (error: RuntimeException) {
                LogUtil.e(AppConfig.TAG, "Ping worker: cannot monitor network", error)
                return TcpPingCache(SystemClock::elapsedRealtime)
            }
        }
        val server = MmkvManager.getSelectServer()
        val network = cm.activeNetwork
        if (selected != server || network == null || active != network) cache.networkChanged()
        active = network
        selected = server
        return cache
    }
}
