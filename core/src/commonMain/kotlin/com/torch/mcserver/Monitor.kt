package com.torch.mcserver

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * 监控采集：从控制台日志解析 TPS / 在线人数，结合进程 PID 采集 CPU/内存。
 * 输出统一的 [InstanceSnapshot] 流。
 */
class Monitor(
    private val registry: InstanceRegistry,
    private val scope: CoroutineScope,
) {
    private val _snapshots = MutableSharedFlow<List<InstanceSnapshot>>(replay = 1)
    val snapshots: Flow<List<InstanceSnapshot>> = _snapshots.asSharedFlow()

    private val metrics = linkedMapOf<String, LiveMetrics>()

    /** 已经绑过控制台的实例，避免重复绑定导致同一行日志被解析多次。 */
    private val observed = mutableSetOf<String>()
    private var job: Job? = null

    private class LiveMetrics {
        @Volatile var tps: Double? = null
        @Volatile var online: Int = 0
    }

    /** 绑定实例的控制台，解析 TPS / 玩家数。 */
    fun observe(instance: ServerInstance) {
        if (!observed.add(instance.config.id)) return
        val m = metrics.getOrPut(instance.config.id) { LiveMetrics() }
        scope.launch {
            instance.console.collect { line ->
                // Paper/Spigot: "TPS from last 1m, 5m, 15m: 20.0, 19.9, 19.8"
                val tpsMatch = TPS_REGEX.find(line.text)
                if (tpsMatch != null) {
                    m.tps = tpsMatch.groupValues[1].toDoubleOrNull()
                }
                // "There are 3/20 players online:"
                val playersMatch = PLAYERS_REGEX.find(line.text)
                if (playersMatch != null) {
                    m.online = playersMatch.groupValues[1].toIntOrNull() ?: 0
                }
            }
        }
    }

    fun start(intervalMs: Long = 5_000L) {
        if (job?.isActive == true) return
        job = scope.launch {
            while (true) {
                val list = registry.all().map { instance ->
                    val m = metrics[instance.config.id] ?: LiveMetrics()
                    // CPU/内存从进程实时采集（依赖两次采样的时间差）；
                    // TPS/在线人数从控制台日志解析。
                    val (cpu, memoryMb) = instance.sampleProcess()
                    instance.snapshot(
                        cpuPercent = cpu,
                        memoryMb = memoryMb,
                        tps = m.tps,
                        onlinePlayers = m.online,
                    )
                }
                _snapshots.emit(list)
                delay(intervalMs)
            }
        }
    }

    fun stop() { job?.cancel(); job = null }

    companion object {
        private val TPS_REGEX = Regex("TPS from last [^:]+:\\s*([0-9.]+)", RegexOption.IGNORE_CASE)
        private val PLAYERS_REGEX = Regex("There are ([0-9]+)/[0-9]+ players online", RegexOption.IGNORE_CASE)
    }
}
