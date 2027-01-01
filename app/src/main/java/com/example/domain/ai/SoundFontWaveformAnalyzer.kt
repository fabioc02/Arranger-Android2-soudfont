package com.example.domain.ai

import com.example.domain.soundfont.model.InstrumentZone
import com.example.domain.soundfont.model.SoundFontMetadata
import com.example.domain.soundfont.model.SoundFontPreset
import com.example.domain.soundfont.model.SoundFontType
import com.example.domain.soundfont.model.SoundFontVoice
import com.example.domain.soundfont.parser.Sf2Parser
import com.example.domain.soundfont.parser.SfzParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Perfil acústico leve (~100 bytes em memória) extraído diretamente das ondas PCM
 * de um SoundFont em disco via leitura em streaming de janelas curtas (~8 KB),
 * sem jamais carregar o banco inteiro de SoundFonts na memória RAM.
 */
data class SoundFontAcousticProfile(
    val voiceId: String,
    val lowPct: Int,
    val midPct: Int,
    val highPct: Int,
    val attackMs: Int,
    val crestFactor: Float,
    val toneCharacter: String,
    val keyRange: String,
    val isStereo: Boolean,
    val isDrumKit: Boolean,
    val mappedDrumKeys: List<Int> = emptyList(),
    val analyzedFromDisk: Boolean = true
) {
    /**
     * Formatação ultracompacta para o prompt do DeepSeek (~10 tokens por timbre).
     */
    fun formatCompactTag(): String = buildString {
        append("onda[")
        append("grave=").append(lowPct).append("% ")
        append("brilho=").append(highPct).append("% ")
        append("atk=").append(attackMs).append("ms ")
        append(toneCharacter)
        if (isStereo) append(" Estéreo")
        if (keyRange.isNotBlank()) append(" ").append(keyRange)
        if (isDrumKit && mappedDrumKeys.isNotEmpty()) {
            append(" peçasMIDI=").append(mappedDrumKeys.take(20).joinToString(","))
        }
        append("]")
    }
}

/**
 * Analisador acústico Zero-RAM para SoundFonts registrados no repositório do app.
 *
 * Regras de segurança e memória:
 * 1. Somente lê arquivos já registrados em [availableVoices] (sandbox estrito — nunca aceita caminhos da IA).
 * 2. Nunca chama loadSamplesForPreset() nem altera loadedPresetCache do OnDemandSoundFontRepository.
 * 3. Reutiliza um único buffer de 8 KB por análise para ler janelas de até 4096 amostras PCM 16-bit via RandomAccessFile.
 */
object SoundFontWaveformAnalyzer {

    private const val MAX_WINDOW_SAMPLES = 4096 // 4096 samples * 2 bytes = 8 KB buffer
    private const val MAX_ZONES_PER_VOICE = 3
    private const val MAX_VOICES_TO_ANALYZE = 48

    private val profileCache = ConcurrentHashMap<String, SoundFontAcousticProfile>()

    private val NOTE_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    fun clearCache() {
        profileCache.clear()
    }

    /**
     * Seleciona e analisa de forma leve (Zero-RAM) até [maxVoices] SoundFonts mais relevantes
     * para o pedido do músico e para as 8 pistas do arranjador.
     */
    suspend fun analyzeRelevantVoices(
        voices: List<SoundFontVoice>,
        userPrompt: String,
        metadataProvider: (String) -> SoundFontMetadata? = { path -> defaultMetadataProvider(path) },
        maxVoices: Int = MAX_VOICES_TO_ANALYZE
    ): Map<String, SoundFontAcousticProfile> = withContext(Dispatchers.IO) {
        if (voices.isEmpty()) return@withContext emptyMap()

        val selected = selectPriorityVoices(voices, userPrompt, maxVoices)
        val result = LinkedHashMap<String, SoundFontAcousticProfile>(selected.size)
        val reusableByteBuffer = ByteArray(MAX_WINDOW_SAMPLES * 2)

        for (voice in selected) {
            val profile = analyzeVoiceInternal(
                voice = voice,
                metadataProvider = metadataProvider,
                reusableBuffer = reusableByteBuffer
            )
            if (profile != null) {
                result[voice.id] = profile
            }
        }
        result
    }

    /**
     * Analisa um único SoundFont diretamente do disco (útil para testes unitários e pré-visualização).
     */
    fun analyzeVoice(
        voice: SoundFontVoice,
        metadataProvider: (String) -> SoundFontMetadata? = { path -> defaultMetadataProvider(path) }
    ): SoundFontAcousticProfile? {
        val buffer = ByteArray(MAX_WINDOW_SAMPLES * 2)
        return analyzeVoiceInternal(voice, metadataProvider, buffer)
    }

    private fun analyzeVoiceInternal(
        voice: SoundFontVoice,
        metadataProvider: (String) -> SoundFontMetadata?,
        reusableBuffer: ByteArray
    ): SoundFontAcousticProfile? {
        val file = File(voice.filePath)
        if (!file.exists() || !file.isFile || !file.canRead()) return null

        val cacheKey = "${voice.id}|${file.lastModified()}|${file.length()}"
        profileCache[cacheKey]?.let { return it }

        val meta = runCatching { metadataProvider(voice.filePath) }.getOrNull() ?: return null
        val preset = meta.getPreset(voice.bank, voice.program)
            ?: meta.presets.firstOrNull { it.name.equals(voice.name, ignoreCase = true) }
            ?: meta.presets.firstOrNull()
            ?: return null

        val isDrumKit = voice.bank == 128 ||
            preset.bank == 128 ||
            voice.category.contains("drum", ignoreCase = true) ||
            voice.category.contains("bateria", ignoreCase = true) ||
            voice.category.contains("perc", ignoreCase = true)

        val keyRange = computeKeyRangeLabel(preset.zones)
        val mappedDrumKeys = if (isDrumKit) extractMappedDrumKeys(preset) else emptyList()
        val isStereo = preset.isStereo || preset.zones.any { it.sampleHeader?.isStereo == true || abs(it.pan) > 0.1f }

        val representativeZones = pickRepresentativeZones(preset.zones, isDrumKit)
        var accLow = 0.0
        var accMid = 0.0
        var accHigh = 0.0
        var accAttackMs = 0.0
        var accCrest = 0.0
        var measuredCount = 0

        when (meta.type) {
            SoundFontType.SF2 -> {
                if (meta.smplChunkOffset > 0L) {
                    runCatching {
                        RandomAccessFile(file, "r").use { raf ->
                            val fileLen = raf.length()
                            for (zone in representativeZones) {
                                val sh = zone.sampleHeader ?: continue
                                val sampleCount = (sh.endOffset - sh.startOffset).coerceAtMost(MAX_WINDOW_SAMPLES.toLong()).toInt()
                                if (sampleCount < 64) continue
                                val byteOffset = meta.smplChunkOffset + sh.startOffset * 2L
                                val bytesToRead = sampleCount * 2
                                if (byteOffset < 0L || byteOffset + bytesToRead > fileLen) continue

                                raf.seek(byteOffset)
                                val actuallyRead = raf.read(reusableBuffer, 0, bytesToRead)
                                val validSamples = actuallyRead / 2
                                if (validSamples < 64) continue

                                val stats = analyzePcm16Window(
                                    bytes = reusableBuffer,
                                    sampleCount = validSamples,
                                    sampleRate = sh.sampleRate.coerceIn(8000, 96000),
                                    zoneAttackSec = zone.attackSec
                                ) ?: continue
                                accLow += stats.lowRatio
                                accMid += stats.midRatio
                                accHigh += stats.highRatio
                                accAttackMs += stats.attackMs
                                accCrest += stats.crestFactor
                                measuredCount++
                            }
                        }
                    }
                }
            }
            SoundFontType.SFZ -> {
                val baseDir = file.parentFile
                if (baseDir != null) {
                    for (zone in representativeZones) {
                        val relPath = zone.samplePath ?: continue
                        val wavFile = File(baseDir, relPath)
                        if (!wavFile.exists() || !wavFile.isFile) continue
                        val stats = analyzeWavFileWindow(wavFile, reusableBuffer, zone.attackSec) ?: continue
                        accLow += stats.lowRatio
                        accMid += stats.midRatio
                        accHigh += stats.highRatio
                        accAttackMs += stats.attackMs
                        accCrest += stats.crestFactor
                        measuredCount++
                    }
                }
            }
            SoundFontType.NORD -> {
                // Nord metadata only unless companion SF2 exists; fall back to zone envelope metadata
            }
        }

        val profile = if (measuredCount > 0) {
            val lowPct = ((accLow / measuredCount) * 100.0).roundToInt().coerceIn(0, 100)
            val highPct = ((accHigh / measuredCount) * 100.0).roundToInt().coerceIn(0, 100)
            val midPct = (100 - lowPct - highPct).coerceIn(0, 100)
            val avgAttack = (accAttackMs / measuredCount).roundToInt().coerceIn(1, 500)
            val avgCrest = (accCrest / measuredCount).toFloat()
            SoundFontAcousticProfile(
                voiceId = voice.id,
                lowPct = lowPct,
                midPct = midPct,
                highPct = highPct,
                attackMs = avgAttack,
                crestFactor = avgCrest,
                toneCharacter = classifyToneCharacter(lowPct, highPct, avgAttack, avgCrest, isDrumKit),
                keyRange = keyRange,
                isStereo = isStereo,
                isDrumKit = isDrumKit,
                mappedDrumKeys = mappedDrumKeys,
                analyzedFromDisk = true
            )
        } else {
            // Fallback leve usando somente envelopes/filtros do cabeçalho pdta (0 KB de PCM lido)
            val avgAttackMs = (preset.zones.map { it.attackSec }.average().takeIf { it.isFinite() } ?: 0.01)
                .times(1000.0).roundToInt().coerceIn(1, 500)
            val avgCutoff = preset.zones.map { it.filterCutoffHz.toDouble() }.average().takeIf { it.isFinite() } ?: 12000.0
            val estHigh = ((avgCutoff / 20000.0) * 60.0).roundToInt().coerceIn(10, 75)
            val estLow = (70 - estHigh).coerceIn(15, 70)
            SoundFontAcousticProfile(
                voiceId = voice.id,
                lowPct = estLow,
                midPct = (100 - estLow - estHigh).coerceIn(0, 100),
                highPct = estHigh,
                attackMs = avgAttackMs,
                crestFactor = 3.0f,
                toneCharacter = classifyToneCharacter(estLow, estHigh, avgAttackMs, 3.0f, isDrumKit),
                keyRange = keyRange,
                isStereo = isStereo,
                isDrumKit = isDrumKit,
                mappedDrumKeys = mappedDrumKeys,
                analyzedFromDisk = false
            )
        }

        profileCache[cacheKey] = profile
        return profile
    }

    private data class WindowStats(
        val lowRatio: Double,
        val midRatio: Double,
        val highRatio: Double,
        val attackMs: Double,
        val crestFactor: Double
    )

    /**
     * Calcula energia em 3 bandas (Grave < 220 Hz, Médio, Agudo/Brilho > 2500 Hz),
     * tempo de ataque (0..85% do pico) e fator de crista (punch) com zero alocações extras.
     */
    private fun analyzePcm16Window(
        bytes: ByteArray,
        sampleCount: Int,
        sampleRate: Int,
        zoneAttackSec: Float
    ): WindowStats? {
        if (sampleCount < 64) return null
        val alphaLow = 1.0 - exp(-2.0 * PI * 220.0 / sampleRate.toDouble())
        val alphaHigh = 1.0 - exp(-2.0 * PI * 2500.0 / sampleRate.toDouble())

        var lpLow = 0.0
        var lpHigh = 0.0
        var sumSqTotal = 0.0
        var sumSqLow = 0.0
        var sumSqHigh = 0.0
        var peakAbs = 0.0
        var peakIndex = 0

        for (i in 0 until sampleCount) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt()
            val sampleInt = (hi shl 8) or lo
            val x = sampleInt / 32768.0
            val ax = abs(x)
            if (ax > peakAbs) {
                peakAbs = ax
                peakIndex = i
            }

            lpLow += alphaLow * (x - lpLow)
            lpHigh += alphaHigh * (x - lpHigh)
            val hpHigh = x - lpHigh

            sumSqTotal += x * x
            sumSqLow += lpLow * lpLow
            sumSqHigh += hpHigh * hpHigh
        }

        if (sumSqTotal <= 1e-9 || peakAbs <= 1e-4) return null

        // Tempo até atingir 85% do pico absoluto (ataque real da onda)
        val threshold85 = peakAbs * 0.85
        var riseIndex = peakIndex
        for (i in 0..peakIndex) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt()
            val x = abs(((hi shl 8) or lo) / 32768.0)
            if (x >= threshold85) {
                riseIndex = i
                break
            }
        }

        val lowRatio = (sumSqLow / sumSqTotal).coerceIn(0.0, 1.0)
        val highRatio = (sumSqHigh / sumSqTotal).coerceIn(0.0, 1.0 - lowRatio)
        val midRatio = (1.0 - lowRatio - highRatio).coerceIn(0.0, 1.0)
        val waveAttackMs = (riseIndex * 1000.0) / sampleRate.toDouble()
        val effectiveAttackMs = (waveAttackMs + zoneAttackSec.coerceIn(0f, 0.4f) * 1000.0).coerceIn(1.0, 500.0)
        val rms = sqrt(sumSqTotal / sampleCount.toDouble())
        val crest = if (rms > 1e-6) (peakAbs / rms).coerceIn(1.0, 20.0) else 3.0

        return WindowStats(
            lowRatio = lowRatio,
            midRatio = midRatio,
            highRatio = highRatio,
            attackMs = effectiveAttackMs,
            crestFactor = crest
        )
    }

    private fun analyzeWavFileWindow(
        wavFile: File,
        reusableBuffer: ByteArray,
        zoneAttackSec: Float
    ): WindowStats? = runCatching {
        RandomAccessFile(wavFile, "r").use { raf ->
            if (raf.length() < 64) return null
            val header = ByteArray(44)
            raf.readFully(header)
            if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF") return null
            val bitsPerSample = (header[34].toInt() and 0xFF) or ((header[35].toInt() and 0xFF) shl 8)
            if (bitsPerSample != 16) return null
            val sampleRate = (header[24].toInt() and 0xFF) or
                ((header[25].toInt() and 0xFF) shl 8) or
                ((header[26].toInt() and 0xFF) shl 16) or
                ((header[27].toInt() and 0xFF) shl 24)
            val bytesToRead = minOf(reusableBuffer.size.toLong(), raf.length() - 44L).toInt()
            if (bytesToRead < 128) return null
            val read = raf.read(reusableBuffer, 0, bytesToRead)
            analyzePcm16Window(reusableBuffer, read / 2, sampleRate.coerceIn(8000, 96000), zoneAttackSec)
        }
    }.getOrNull()

    private fun classifyToneCharacter(
        lowPct: Int,
        highPct: Int,
        attackMs: Int,
        crestFactor: Float,
        isDrumKit: Boolean
    ): String = when {
        isDrumKit && lowPct >= 45 -> "Bumbo/Grave Pesado"
        isDrumKit && highPct >= 30 -> "Bateria Brilhante/Estalada"
        isDrumKit -> "Bateria Equilibrada"
        attackMs >= 90 -> "Pad/Ataque Suave"
        lowPct >= 58 -> "Sub-grave Encorpado"
        lowPct >= 38 && highPct < 18 -> "Quente/Redondo"
        highPct >= 32 -> "Brilhante/Estalado"
        crestFactor >= 5.5f && attackMs <= 15 -> "Percussivo Seco"
        else -> "Equilibrado"
    }

    private fun pickRepresentativeZones(zones: List<InstrumentZone>, isDrumKit: Boolean): List<InstrumentZone> {
        if (zones.isEmpty()) return emptyList()
        val withSample = zones.filter { it.sampleHeader != null || it.samplePath != null }
        val pool = if (withSample.isNotEmpty()) withSample else zones
        if (pool.size <= MAX_ZONES_PER_VOICE) return pool

        if (isDrumKit) {
            val priorityNotes = listOf(36, 38, 42, 46, 54, 80)
            val picked = LinkedHashSet<InstrumentZone>()
            for (n in priorityNotes) {
                pool.firstOrNull { n in it.lowKey..it.highKey }?.let { picked.add(it) }
                if (picked.size >= MAX_ZONES_PER_VOICE) break
            }
            if (picked.size < MAX_ZONES_PER_VOICE) {
                pool.take(MAX_ZONES_PER_VOICE - picked.size).forEach { picked.add(it) }
            }
            return picked.toList()
        }

        // Para instrumentos melódicos: escolhe zona grave/central/aguda representativa (ex: C3, C4, C5)
        val targets = listOf(48, 60, 72)
        val picked = LinkedHashSet<InstrumentZone>()
        for (n in targets) {
            pool.firstOrNull { n in it.lowKey..it.highKey }?.let { picked.add(it) }
        }
        if (picked.isEmpty()) {
            picked.add(pool[pool.size / 2])
        }
        return picked.take(MAX_ZONES_PER_VOICE)
    }

    private fun extractMappedDrumKeys(preset: SoundFontPreset): List<Int> {
        val keys = sortedSetOf<Int>()
        for (z in preset.zones) {
            val lo = z.lowKey.coerceIn(24, 96)
            val hi = z.highKey.coerceIn(24, 96)
            if (hi - lo <= 2) {
                for (k in lo..hi) keys.add(k)
            } else if (z.effectiveRootKey in 24..96) {
                keys.add(z.effectiveRootKey)
            }
        }
        if (keys.isEmpty()) return emptyList()
        // Prioriza peças GM essenciais primeiro, seguidas por peças extras (zabumba, triângulo, percussões)
        val gmPriority = listOf(36, 35, 38, 37, 39, 40, 42, 44, 46, 41, 43, 45, 47, 48, 50, 49, 51, 54, 56, 60, 61, 62, 63, 64, 70, 80, 81)
        val ordered = LinkedHashSet<Int>()
        gmPriority.filter { it in keys }.forEach { ordered.add(it) }
        keys.forEach { if (ordered.size < 24) ordered.add(it) }
        return ordered.toList()
    }

    private fun computeKeyRangeLabel(zones: List<InstrumentZone>): String {
        if (zones.isEmpty()) return ""
        val minKey = zones.minOf { it.lowKey }.coerceIn(0, 127)
        val maxKey = zones.maxOf { it.highKey }.coerceIn(0, 127)
        return "${midiNoteName(minKey)}..${midiNoteName(maxKey)}"
    }

    private fun midiNoteName(midiNote: Int): String {
        val n = midiNote.coerceIn(0, 127)
        val octave = (n / 12) - 1
        return "${NOTE_NAMES[n % 12]}$octave"
    }

    private fun selectPriorityVoices(
        voices: List<SoundFontVoice>,
        userPrompt: String,
        maxVoices: Int
    ): List<SoundFontVoice> {
        val promptTokens = userPrompt.lowercase()
            .split(Regex("[^a-z0-9áéíóúâêôãõç]+"))
            .filter { it.length >= 3 }
            .toSet()

        val selected = LinkedHashMap<String, SoundFontVoice>()

        // 1. Primeiro: SoundFonts cujos nomes ou categorias combinam com palavras do pedido do músico
        if (promptTokens.isNotEmpty()) {
            for (v in voices) {
                if (selected.size >= maxVoices / 2) break
                val hay = "${v.name} ${v.category}".lowercase()
                if (promptTokens.any { token -> hay.contains(token) }) {
                    selected[v.id] = v
                }
            }
        }

        // 2. Depois: cobertura balanceada por função das 8 pistas do arranjador
        val roleBuckets = listOf(
            listOf("drum", "bateria", "kit", "perc", "zabumba", "forro") to 8,
            listOf("bass", "baixo", "contrabaixo", "sub") to 8,
            listOf("accord", "sanfona", "acordeon", "bandoneon") to 5,
            listOf("guitar", "violao", "violão", "nylon", "steel", "clean") to 6,
            listOf("piano", "grand", "ep", "rhodes", "teclado", "piseiro") to 6,
            listOf("pad", "string", "organ", "warm", "choir") to 5,
            listOf("brass", "sax", "trumpet", "metais", "synth", "lead") to 5
        )
        for ((keywords, quota) in roleBuckets) {
            var added = 0
            for (v in voices) {
                if (selected.size >= maxVoices || added >= quota) break
                if (selected.containsKey(v.id)) continue
                val hay = "${v.name} ${v.category}".lowercase()
                if (keywords.any { kw -> hay.contains(kw) }) {
                    selected[v.id] = v
                    added++
                }
            }
        }

        // 3. Completa o limite restante com outros timbres diversos disponíveis
        for (v in voices) {
            if (selected.size >= maxVoices) break
            selected.putIfAbsent(v.id, v)
        }

        return selected.values.toList()
    }

    private fun defaultMetadataProvider(filePath: String): SoundFontMetadata? {
        val file = File(filePath)
        if (!file.exists()) return null
        return when {
            file.name.endsWith(".sf2", ignoreCase = true) -> Sf2Parser.parseMetadata(file)
            file.name.endsWith(".sfz", ignoreCase = true) -> SfzParser.parseMetadata(file)
            else -> null
        }
    }
}
