package com.example.domain.arranger

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport

/**
 * ARRANGER CLOCK
 * Temporizador musical de alta precisão (NanoTime).
 * Não utiliza LaunchedEffect ou recomposição do Compose.
 */
class ArrangerClock(
    private val state: ArrangerCoreState,
    private val ppq: Int, // Pulses Per Quarter note (ex: 96 ou 1920 dependendo do Style)
    private val onTick: (Int, Long) -> Unit // (CurrentTick, TargetTimeNs)
) {
    private var thread: Thread? = null
    private val isRunning = AtomicBoolean(false)

    fun start() {
        if (isRunning.getAndSet(true)) return

        thread = Thread {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (_: Throwable) {
                // Safe fallback on host JVM tests
            }
            var lastWallNs = System.nanoTime()
            var fractionalTicks = 0.0
            var firstTickSent = false

            while (isRunning.get()) {
                val now = System.nanoTime()

                if (!firstTickSent) {
                    firstTickSent = true
                    lastWallNs = now
                    val tick = state.currentTick.getAndIncrement()
                    onTick(tick, now)
                    LockSupport.parkNanos(400_000L)
                    continue
                }

                var elapsedNs = now - lastWallNs
                lastWallNs = now

                if (elapsedNs < 0L) {
                    elapsedNs = 0L
                } else if (elapsedNs > 1_500_000_000L) {
                    // App foi suspenso em segundo plano (>1.5s): evita rajada ensurdecedora sem perder sincronia em operação normal
                    elapsedNs = 0L
                    fractionalTicks = 0.0
                }

                val currentBpm = state.bpm.coerceIn(20f, 300f).toDouble()
                val ticksPerNs = (currentBpm * ppq.toDouble()) / 60_000_000_000.0
                fractionalTicks += elapsedNs.toDouble() * ticksPerNs

                val maxBurstTicks = (ppq / 2).coerceAtLeast(16)
                val rawTicks = fractionalTicks.toInt()
                val ticksToAdvance = rawTicks.coerceAtMost(maxBurstTicks)
                if (ticksToAdvance > 0) {
                    fractionalTicks -= ticksToAdvance.toDouble()
                    val nanosPerTick = 60_000_000_000.0 / (currentBpm * ppq.toDouble())
                    val batchStartNs = now - ((ticksToAdvance - 1) * nanosPerTick).toLong()
                    for (step in 0 until ticksToAdvance) {
                        if (!isRunning.get()) break
                        val tick = state.currentTick.getAndIncrement()
                        val tickTimeNs = batchStartNs + (step * nanosPerTick).toLong()
                        onTick(tick, tickTimeNs)
                    }
                }

                if (!isRunning.get()) break

                // Dorme ~0.4ms (2.5 kHz) — menos de 1% de CPU, < 0.5ms de jitter musical,
                // zero estrangulamento da thread USB MIDI e do motor Oboe C++!
                val remainingTicksForNext = (1.0 - fractionalTicks).coerceAtLeast(0.1)
                val nanosToNextTick = ((remainingTicksForNext * 60_000_000_000.0) / (currentBpm * ppq.toDouble())).toLong()
                val parkNs = nanosToNextTick.coerceIn(300_000L, 1_000_000L)
                LockSupport.parkNanos(parkNs)
            }
        }.apply {
            priority = Thread.NORM_PRIORITY + 2
            name = "ArrangerClockThread"
            start()
        }
    }

    fun stop() {
        isRunning.set(false)
        thread?.interrupt()
        thread = null
    }
}
