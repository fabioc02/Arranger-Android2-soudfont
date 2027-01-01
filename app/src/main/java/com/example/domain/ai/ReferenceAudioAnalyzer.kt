package com.example.domain.ai

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Perfil rítmico e acústico compacto extraído diretamente de uma música de referência (MP3/WAV/M4A/OGG)
 * usando decodificação em streaming de baixo consumo de RAM.
 */
data class ReferenceAudioProfile(
    val fileName: String,
    val durationSec: Float,
    val detectedBpm: Float,
    val estimatedTimeSigNum: Int,
    val swingPercent: Int, // 50 = reto, 55..66 = balançado/swung
    val kickSteps16: List<Int>,
    val snareSteps16: List<Int>,
    val hihatSteps16: List<Int>,
    val bassEnergyPct: Int,
    val brightnessPct: Int,
    val energyLabel: String,
    val suggestedReverb: String
) {
    fun formatForPrompt(): String = buildString {
        appendLine("=== MÚSICA DE REFERÊNCIA ANALISADA PELO APP (ÁUDIO REAL) ===")
        appendLine("- Arquivo: \"$fileName\" (${durationSec.roundToInt()}s)")
        appendLine("- BPM real detectado: ${detectedBpm.roundToInt()} BPM | Compasso estimado: ${estimatedTimeSigNum}/4")
        appendLine("- Swing real medido: $swingPercent% (${if (swingPercent >= 54) "balançado/swung — reproduza este swing!" else "reto/preciso"})")
        appendLine("- Padrão de Bumbo/Grave (steps 0..15 em 1 compasso): ${kickSteps16.joinToString(",")}")
        appendLine("- Padrão de Caixa/Ataques Médios (steps 0..15): ${snareSteps16.joinToString(",")}")
        appendLine("- Padrão de Chimbal/Pratos/Agudos (steps 0..15): ${hihatSteps16.joinToString(",")}")
        appendLine("- Balanço espectral: Grave=$bassEnergyPct%, Brilho=$brightnessPct%, Energia=$energyLabel, Reverb sugerido=$suggestedReverb")
        appendLine("INSTRUÇÃO OBRIGATÓRIA: Use este BPM (${detectedBpm.roundToInt()}), este swing ($swingPercent%) e estes pontos de bumbo/caixa/chimbal como base fiel do ritmo gerado!")
    }

    fun formatCompactBadge(): String {
        val swingTag = if (swingPercent >= 54) "Swing $swingPercent%" else "Reto"
        return "${detectedBpm.roundToInt()} BPM • ${estimatedTimeSigNum}/4 • $swingTag • $energyLabel"
    }
}

/**
 * Analisador em streaming Zero-RAM para arquivos de áudio (MP3, WAV, M4A, OGG, FLAC).
 * Usa MediaExtractor + MediaCodec do Android (sem permissões extras, leitura via ContentResolver/SAF),
 * analisa até 28 segundos do trecho central da música mantendo uso mínimo de memória.
 */
object ReferenceAudioAnalyzer {

    private const val ANALYSIS_SAMPLE_RATE = 11025
    private const val MAX_ANALYSIS_SECONDS = 28.0
    private const val ENVELOPE_FPS = 100 // 10ms por frame de envelope -> 2800 frames (~11 KB!)

    suspend fun analyzeUri(context: Context, uri: Uri): ReferenceAudioProfile? = withContext(Dispatchers.IO) {
        val displayName = resolveDisplayName(context, uri)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val trackFormat = extractor.getTrackFormat(i)
                val mime = trackFormat.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    format = trackFormat
                    break
                }
            }
            if (audioTrackIndex < 0 || format == null) return@withContext null

            val mime = format.getString(MediaFormat.KEY_MIME) ?: return@withContext null
            val sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8000, 96000)
            } else 44100
            val channelCount = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
            } else 2
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION)
            } else 0L
            val durationSec = (durationUs / 1_000_000.0).toFloat().coerceAtLeast(1f)

            extractor.selectTrack(audioTrackIndex)
            // Pula intro silenciosa se a música tiver > 40s para capturar o groove principal
            val startUs = if (durationSec > 40f) 12_000_000L else 0L
            if (startUs > 0L) {
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val targetDownsampledCount = (ANALYSIS_SAMPLE_RATE * MAX_ANALYSIS_SECONDS).toInt()
            val monoSamples = FloatArray(targetDownsampledCount)
            var monoWritten = 0
            val decimationStep = max(1, (sampleRate.toDouble() / ANALYSIS_SAMPLE_RATE.toDouble()).roundToInt())
            val effectiveSampleRate = sampleRate / decimationStep
            var sampleFrameCounter = 0

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var safetyLoops = 0

            while (!outputDone && monoWritten < targetDownsampledCount && safetyLoops < 12000) {
                safetyLoops++
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val readSize = extractor.readSampleData(inBuf, 0)
                            if (readSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, readSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && bufferInfo.size > 0) {
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val totalShorts = shortBuf.remaining()
                        val frames = totalShorts / channelCount
                        for (f in 0 until frames) {
                            var sum = 0f
                            for (c in 0 until channelCount) {
                                sum += shortBuf.get() / 32768f
                            }
                            if (sampleFrameCounter % decimationStep == 0 && monoWritten < targetDownsampledCount) {
                                monoSamples[monoWritten++] = sum / channelCount.toFloat()
                            }
                            sampleFrameCounter++
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone) {
                    break
                }
            }

            if (monoWritten < effectiveSampleRate * 2) return@withContext null
            val trimmed = if (monoWritten == monoSamples.size) monoSamples else monoSamples.copyOf(monoWritten)
            analyzeMonoPcm(
                samples = trimmed,
                sampleRate = effectiveSampleRate,
                fileName = displayName,
                durationSec = durationSec
            )
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * Núcleo DSP puro (100% testável em JVM):
     * Extrai envelopes em 3 bandas (Bumbo/Grave <160Hz, Caixa/Médio 160..3200Hz, Chimbal/Agudo >3200Hz),
     * detecta BPM via autocorrelação de onsets, estima compasso (4/4 vs 3/4), mede swing % e mapeia a grade de 16 steps.
     */
    fun analyzeMonoPcm(
        samples: FloatArray,
        sampleRate: Int,
        fileName: String,
        durationSec: Float
    ): ReferenceAudioProfile {
        val sr = sampleRate.coerceIn(4000, 48000)
        val hop = (sr / ENVELOPE_FPS).coerceAtLeast(16)
        val numFrames = (samples.size / hop).coerceAtLeast(1)

        val lowEnv = FloatArray(numFrames)
        val midEnv = FloatArray(numFrames)
        val highEnv = FloatArray(numFrames)

        val alphaLow = (1.0 - exp(-2.0 * PI * 150.0 / sr)).toFloat()
        val alphaHigh = (1.0 - exp(-2.0 * PI * 3200.0 / sr)).toFloat()

        var lpLow = 0f
        var lpHigh = 0f
        var totalLowSq = 0.0
        var totalHighSq = 0.0
        var totalSq = 0.0

        for (f in 0 until numFrames) {
            val base = f * hop
            var sLow = 0.0
            var sMid = 0.0
            var sHigh = 0.0
            for (i in 0 until hop) {
                val x = samples[base + i]
                lpLow += alphaLow * (x - lpLow)
                lpHigh += alphaHigh * (x - lpHigh)
                val hp = x - lpHigh
                val mid = lpHigh - lpLow
                sLow += (lpLow * lpLow).toDouble()
                sMid += (mid * mid).toDouble()
                sHigh += (hp * hp).toDouble()
                totalSq += (x * x).toDouble()
            }
            lowEnv[f] = sqrt(sLow / hop).toFloat()
            midEnv[f] = sqrt(sMid / hop).toFloat()
            highEnv[f] = sqrt(sHigh / hop).toFloat()
            totalLowSq += sLow
            totalHighSq += sHigh
        }

        // Onset strength (diferença positiva ponderada para bumbo + caixa + chimbal)
        val onset = FloatArray(numFrames)
        val lowOnset = FloatArray(numFrames)
        val midOnset = FloatArray(numFrames)
        val highOnset = FloatArray(numFrames)
        for (f in 1 until numFrames) {
            val dL = max(0f, lowEnv[f] - lowEnv[f - 1])
            val dM = max(0f, midEnv[f] - midEnv[f - 1])
            val dH = max(0f, highEnv[f] - highEnv[f - 1])
            lowOnset[f] = dL
            midOnset[f] = dM
            highOnset[f] = dH
            onset[f] = dL * 1.4f + dM * 1.0f + dH * 0.6f
        }

        val detectedBpm = detectBpmFromOnsets(onset)
        val framesPerBeat = (60.0 * ENVELOPE_FPS) / detectedBpm.toDouble()
        val timeSigNum = estimateMeter(onset, framesPerBeat)

        // Alinha fase do compasso no ataque grave mais forte
        val phaseFrame = findDownbeatPhase(lowOnset, onset, framesPerBeat, timeSigNum)
        val kickSteps = extractActiveSteps16(lowOnset, phaseFrame, framesPerBeat, maxSteps = 6)
        val snareSteps = extractActiveSteps16(midOnset, phaseFrame, framesPerBeat, maxSteps = 6)
        val hihatSteps = extractActiveSteps16(highOnset, phaseFrame, framesPerBeat, maxSteps = 10)
        val swingPct = measureSwingPercent(onset, phaseFrame, framesPerBeat)

        val safeTotal = totalSq.coerceAtLeast(1e-9)
        val bassPct = ((totalLowSq / safeTotal) * 100.0).roundToInt().coerceIn(5, 95)
        val brightPct = ((totalHighSq / safeTotal) * 100.0).roundToInt().coerceIn(2, 90)
        val avgRms = sqrt(safeTotal / samples.size.coerceAtLeast(1))
        val energyLabel = when {
            detectedBpm >= 128f || avgRms >= 0.22 -> "Alta / Dançante"
            detectedBpm <= 88f -> "Suave / Romântica"
            else -> "Média / Envolvente"
        }
        val suggestedReverb = when {
            detectedBpm <= 96f -> "Hall 2"
            detectedBpm >= 132f -> "Room 2"
            else -> "Stage 1"
        }

        return ReferenceAudioProfile(
            fileName = fileName,
            durationSec = durationSec,
            detectedBpm = detectedBpm,
            estimatedTimeSigNum = timeSigNum,
            swingPercent = swingPct,
            kickSteps16 = kickSteps.ifEmpty { listOf(0, 6, 8) },
            snareSteps16 = snareSteps.ifEmpty { listOf(4, 12) },
            hihatSteps16 = hihatSteps.ifEmpty { listOf(0, 2, 4, 6, 8, 10, 12, 14) },
            bassEnergyPct = bassPct,
            brightnessPct = brightPct,
            energyLabel = energyLabel,
            suggestedReverb = suggestedReverb
        )
    }

    private fun detectBpmFromOnsets(onset: FloatArray): Float {
        if (onset.size < 200) return 110f
        // Busca lags entre 66 BPM e 176 BPM (faixa musical principal)
        val minLag = ((60.0 * ENVELOPE_FPS) / 176.0).roundToInt().coerceAtLeast(25)
        val maxLag = ((60.0 * ENVELOPE_FPS) / 66.0).roundToInt().coerceAtMost(onset.size / 3)
        if (maxLag <= minLag) return 110f

        var bestLag = (minLag + maxLag) / 2
        var bestScore = -1.0
        for (lag in minLag..maxLag) {
            var corr = 0.0
            val limit = onset.size - lag
            for (i in 0 until limit) {
                corr += (onset[i] * onset[i + lag]).toDouble()
            }
            // Leve prior musical para 84..144 BPM (evita erros de oitava rítmica)
            val bpmCand = (60.0 * ENVELOPE_FPS) / lag.toDouble()
            val prior = if (bpmCand in 84.0..146.0) 1.12 else 1.0
            val score = (corr / limit.coerceAtLeast(1)) * prior
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }
        val rawBpm = ((60.0 * ENVELOPE_FPS) / bestLag.toDouble()).toFloat()
        return rawBpm.roundToInt().toFloat().coerceIn(60f, 185f)
    }

    private fun estimateMeter(onset: FloatArray, framesPerBeat: Double): Int {
        val lag3 = (framesPerBeat * 3.0).roundToInt()
        val lag4 = (framesPerBeat * 4.0).roundToInt()
        if (lag4 >= onset.size / 2 || lag3 < 20) return 4
        var c3 = 0.0
        var c4 = 0.0
        val lim = onset.size - lag4
        for (i in 0 until lim) {
            c3 += (onset[i] * onset[i + lag3]).toDouble()
            c4 += (onset[i] * onset[i + lag4]).toDouble()
        }
        return if (c3 > c4 * 1.18) 3 else 4
    }

    private fun findDownbeatPhase(
        lowOnset: FloatArray,
        onset: FloatArray,
        framesPerBeat: Double,
        beatsPerBar: Int
    ): Int {
        val barFrames = (framesPerBeat * beatsPerBar).roundToInt().coerceAtLeast(32)
        if (onset.size <= barFrames) return 0
        var bestPhase = 0
        var bestScore = -1.0
        for (p in 0 until barFrames) {
            var score = 0.0
            var idx = p
            var bars = 0
            while (idx < onset.size) {
                score += lowOnset[idx] * 1.5 + onset[idx]
                idx += barFrames
                bars++
            }
            if (bars > 0 && score / bars > bestScore) {
                bestScore = score / bars
                bestPhase = p
            }
        }
        return bestPhase
    }

    private fun extractActiveSteps16(
        bandOnset: FloatArray,
        phaseFrame: Int,
        framesPerBeat: Double,
        maxSteps: Int
    ): List<Int> {
        val stepFrames = framesPerBeat / 4.0
        val barFrames = framesPerBeat * 4.0
        val stepEnergy = DoubleArray(16)
        val stepCount = IntArray(16)

        var barIdx = 0
        while (true) {
            val barStart = phaseFrame + barIdx * barFrames
            if (barStart + barFrames >= bandOnset.size) break
            for (s in 0..15) {
                val center = (barStart + s * stepFrames).roundToInt()
                val lo = (center - 2).coerceAtLeast(0)
                val hi = (center + 2).coerceAtMost(bandOnset.lastIndex)
                var peak = 0f
                for (k in lo..hi) {
                    if (bandOnset[k] > peak) peak = bandOnset[k]
                }
                stepEnergy[s] += peak.toDouble()
                stepCount[s]++
            }
            barIdx++
        }

        val avg = DoubleArray(16) { s -> if (stepCount[s] > 0) stepEnergy[s] / stepCount[s] else 0.0 }
        val maxVal = avg.maxOrNull() ?: 0.0
        if (maxVal <= 1e-6) return emptyList()

        val threshold = maxVal * 0.42
        return (0..15)
            .filter { avg[it] >= threshold }
            .sortedByDescending { avg[it] }
            .take(maxSteps)
            .sorted()
    }

    private fun measureSwingPercent(
        onset: FloatArray,
        phaseFrame: Int,
        framesPerBeat: Double
    ): Int {
        // Compara energia nos colcheias retas (50% do tempo) vs atrasadas (58..66% do tempo)
        var straightSum = 0.0
        var swungSum = 0.0
        var beats = 0
        var beatIdx = 0
        while (true) {
            val start = phaseFrame + beatIdx * framesPerBeat
            val straightPos = (start + framesPerBeat * 0.50).roundToInt()
            val swungPos = (start + framesPerBeat * 0.62).roundToInt()
            if (swungPos + 2 >= onset.size) break
            straightSum += peakAround(onset, straightPos, 1)
            swungSum += peakAround(onset, swungPos, 2)
            beats++
            beatIdx++
        }
        if (beats < 4 || (straightSum + swungSum) <= 1e-6) return 50
        val ratio = swungSum / (straightSum + swungSum)
        return when {
            ratio > 0.58 -> 62
            ratio > 0.53 -> 57
            ratio > 0.49 -> 53
            else -> 50
        }
    }

    private fun peakAround(arr: FloatArray, center: Int, radius: Int): Double {
        val lo = (center - radius).coerceAtLeast(0)
        val hi = (center + radius).coerceAtMost(arr.lastIndex)
        var p = 0f
        for (i in lo..hi) if (arr[i] > p) p = arr[i]
        return p.toDouble()
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0)
                    if (!name.isNullOrBlank()) return name.take(60)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.take(60) ?: "musica_referencia.mp3"
    }
}
