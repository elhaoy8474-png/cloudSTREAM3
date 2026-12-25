package com.kodastream.app.engine

import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ProviderHealthState {
    HEALTHY,
    DEGRADED,
    UNAVAILABLE,
}

data class ProviderHealthSnapshot(
    val providerName: String,
    val state: ProviderHealthState,
    val successes: Long,
    val failures: Long,
    val consecutiveFailures: Int,
    val averageLatencyMs: Long,
    val lastLatencyMs: Long,
    val lastSuccessAtMs: Long,
    val lastFailureAtMs: Long,
    val lastError: String?,
)

 /**
  * Process-local provider health. It deliberately stores no URLs, user queries,
  * headers, or account data and performs no network or telemetry calls.
  */
object ProviderHealthMonitor {
    private const val WINDOW_SIZE = 20
    private const val UNAVAILABLE_AFTER_FAILURES = 3
    private const val DEGRADED_FAILURE_RATIO = 0.5

    private class MutableHealth {
        var successes = 0L
        var failures = 0L
        var consecutiveFailures = 0
        var latencyTotalMs = 0L
        var latencySamples = 0L
        var lastLatencyMs = 0L
        var lastSuccessAtMs = 0L
        var lastFailureAtMs = 0L
        var lastError: String? = null
        val recentOutcomes = ArrayDeque<Boolean>()
    }

    private val providers = ConcurrentHashMap<String, MutableHealth>()
    private val snapshotGate = Any()
    private val _snapshots = MutableStateFlow<Map<String, ProviderHealthSnapshot>>(emptyMap())
    val snapshots: StateFlow<Map<String, ProviderHealthSnapshot>> = _snapshots.asStateFlow()

    fun recordSuccess(providerName: String, latencyMs: Long, nowMs: Long = System.currentTimeMillis()) {
        if (providerName.isBlank()) return
        val state = providers.getOrPut(providerName) { MutableHealth() }
        synchronized(state) {
            state.successes++
            state.consecutiveFailures = 0
            state.lastLatencyMs = latencyMs.coerceAtLeast(0L)
            state.latencyTotalMs += state.lastLatencyMs
            state.latencySamples++
            state.lastSuccessAtMs = nowMs
            state.lastError = null
            addOutcome(state, success = true)
        }
        publish(providerName)
    }

    fun recordFailure(providerName: String, message: String, nowMs: Long = System.currentTimeMillis()) {
        if (providerName.isBlank()) return
        val state = providers.getOrPut(providerName) { MutableHealth() }
        synchronized(state) {
            state.failures++
            state.consecutiveFailures++
            state.lastFailureAtMs = nowMs
            state.lastError = message.take(160)
            addOutcome(state, success = false)
        }
        publish(providerName)
    }

    fun health(providerName: String): ProviderHealthSnapshot? =
        providers[providerName]?.let { state ->
            synchronized(state) {
                val failuresInWindow = state.recentOutcomes.count { !it }
                val stateValue = when {
                    state.consecutiveFailures >= UNAVAILABLE_AFTER_FAILURES -> ProviderHealthState.UNAVAILABLE
                    state.recentOutcomes.size >= 5 &&
                        failuresInWindow.toDouble() / state.recentOutcomes.size >= DEGRADED_FAILURE_RATIO ->
                        ProviderHealthState.DEGRADED
                    else -> ProviderHealthState.HEALTHY
                }
                ProviderHealthSnapshot(
                    providerName = providerName,
                    state = stateValue,
                    successes = state.successes,
                    failures = state.failures,
                    consecutiveFailures = state.consecutiveFailures,
                    averageLatencyMs = if (state.latencySamples == 0L) 0L
                        else state.latencyTotalMs / state.latencySamples,
                    lastLatencyMs = state.lastLatencyMs,
                    lastSuccessAtMs = state.lastSuccessAtMs,
                    lastFailureAtMs = state.lastFailureAtMs,
                    lastError = state.lastError,
                )
            }
        }

    fun all(): List<ProviderHealthSnapshot> =
        providers.keys.toList().mapNotNull(::health).sortedBy { it.providerName.lowercase() }

    fun reset() {
        providers.clear()
        synchronized(snapshotGate) { _snapshots.value = emptyMap() }
    }

    private fun publish(providerName: String) {
        val snapshot = health(providerName) ?: return
        synchronized(snapshotGate) {
            _snapshots.value = _snapshots.value.toMutableMap().apply { put(providerName, snapshot) }
        }
    }

    private fun addOutcome(state: MutableHealth, success: Boolean) {
        state.recentOutcomes.addLast(success)
        while (state.recentOutcomes.size > WINDOW_SIZE) state.recentOutcomes.removeFirst()
    }
}
