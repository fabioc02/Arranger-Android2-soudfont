package com.example.domain.ai

import com.example.ArrangerEngineType
import com.example.DrumKeyParams
import com.example.MidiRhythmState
import com.example.MidiState
import com.example.StyleSection
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * DNA real de dinâmica, intensidade (velocity), articulação (gate) e micro-timing ao vivo
 * medido diretamente de uma pista gravada pelo músico ou de um arquivo Style/MIDI de referência.
 */
data class TrackDynamicsDna(
    val noteCount: Int,
    val minVelocity: Int,
    val maxVelocity: Int,
    val avgVelocity: Int,
    val velocityRange: Int,
    val strongBeatAvgVelocity: Int,
    val offBeatAvgVelocity: Int,
    val avgGateSteps: Double,
    val microTimingSpreadTicks: Int,
    val lowestPitch: Int,
    val highestPitch: Int
) {
    val isExpressiveLiveFeel: Boolean
        get() = noteCount >= 4 && (velocityRange >= 12 || microTimingSpreadTicks >= 18)

    fun formatCompactPt(): String {
        val feel = when {
            velocityRange >= 25 -> "alta expressão ao vivo"
            velocityRange >= 12 -> "dinâmica humana"
            else -> "dinâmica uniforme"
        }
        val gateStr = String.format(Locale.US, "%.2f", avgGateSteps)
        return "Vel $minVelocity–$maxVelocity (méd $avgVelocity, acento $strongBeatAvgVelocity / ghost $offBeatAvgVelocity, $feel) | gate~${gateStr}st | microTiming±${microTimingSpreadTicks}t | notas $lowestPitch..$highestPitch"
    }
}

/**
 * Retrato somente-leitura do ritmo atualmente gravado/carregado no Criador (MidiRhythmState).
 * Permite ao agente IA:
 * 1. Completar um ritmo iniciado manualmente pelo músico (preservando tracks já gravadas e replicando o swing/velocity real!).
 * 2. Usar uma track gravada (ex: Baixo gravado ao vivo) como DNA de velocity, pegada e intensidade para criar um ritmo novo com cara de show ao vivo.
 * 3. Fazer ajustes cirúrgicos sob demanda ("coloque mais reverb", "mude a guitarra", "altere a track Rhythm 2").
 */
data class InspectedTrackState(
    val channel: Int,
    val name: String,
    val isDrum: Boolean,
    val voiceLabel: String,
    val volume: Int,
    val pan: Int,
    val reverb: Int,
    val chorus: Int,
    val dsp: Int,
    val drumParams: Map<Int, DrumKeyParams>,
    val notesBySection: Map<StyleSection, List<List<Double>>>,
    val dynamicsDna: TrackDynamicsDna? = null
) {
    val hasAnyNotes: Boolean
        get() = notesBySection.values.any { it.isNotEmpty() }
}

data class CurrentStyleInspection(
    val bpm: Float,
    val timeSigNum: Int,
    val timeSigDen: Int,
    val currentSection: StyleSection,
    val arrangerEngine: ArrangerEngineType,
    val measuresBySection: Map<StyleSection, Int>,
    val tracks: List<InspectedTrackState>,
    val measuredSwingPercent: Int
) {
    val recordedChannels: Set<Int>
        get() = tracks.filter { it.hasAnyNotes }.map { it.channel }.toSet()

    val emptyChannels: Set<Int>
        get() = (9..16).toSet() - recordedChannels

    val hasAnyRecordedNotes: Boolean
        get() = recordedChannels.isNotEmpty()

    /**
     * DNA consolidado das pistas gravadas pelo músico (usado tanto no prompt quanto no ajuste de dinâmica).
     */
    val overallDynamicsDna: TrackDynamicsDna?
        get() {
            val dnas = tracks.mapNotNull { it.dynamicsDna }
            if (dnas.isEmpty()) return null
            val totalNotes = dnas.sumOf { it.noteCount }.coerceAtLeast(1)
            val minV = dnas.minOf { it.minVelocity }
            val maxV = dnas.maxOf { it.maxVelocity }
            val avgV = (dnas.sumOf { it.avgVelocity * it.noteCount }.toDouble() / totalNotes).roundToInt()
            val strongV = (dnas.sumOf { it.strongBeatAvgVelocity * it.noteCount }.toDouble() / totalNotes).roundToInt()
            val offV = (dnas.sumOf { it.offBeatAvgVelocity * it.noteCount }.toDouble() / totalNotes).roundToInt()
            val gate = dnas.sumOf { it.avgGateSteps * it.noteCount } / totalNotes
            val micro = (dnas.sumOf { it.microTimingSpreadTicks * it.noteCount }.toDouble() / totalNotes).roundToInt()
            return TrackDynamicsDna(
                noteCount = totalNotes,
                minVelocity = minV,
                maxVelocity = maxV,
                avgVelocity = avgV,
                velocityRange = (maxV - minV).coerceAtLeast(0),
                strongBeatAvgVelocity = strongV,
                offBeatAvgVelocity = offV,
                avgGateSteps = gate,
                microTimingSpreadTicks = micro,
                lowestPitch = dnas.minOf { it.lowestPitch },
                highestPitch = dnas.maxOf { it.highestPitch }
            )
        }

    fun summaryBadgePt(): String {
        if (!hasAnyRecordedNotes) return "Nenhuma pista gravada no Criador ainda"
        val names = tracks.filter { it.hasAnyNotes }.joinToString(", ") { "CH${it.channel} ${it.name}" }
        val swingStr = if (measuredSwingPercent >= 54) " • Swing $measuredSwingPercent%" else ""
        val velStr = overallDynamicsDna?.let { " • Vel ${it.minVelocity}–${it.maxVelocity}" }.orEmpty()
        return "Gravado: $names (${bpm.roundToInt()} BPM$swingStr$velStr)"
    }

    fun formatLiveDynamicsDnaForPrompt(): String = buildString {
        val dynamicTracks = tracks.filter { it.dynamicsDna != null }
        if (dynamicTracks.isEmpty()) return@buildString
        appendLine("=== DNA DE VELOCITY, INTENSIDADE E PEGADA AO VIVO DO MÚSICO ===")
        appendLine("- Swing real medido: $measuredSwingPercent% | BPM: ${bpm.roundToInt()} | Compasso: $timeSigNum/$timeSigDen")
        for (tr in dynamicTracks) {
            val dna = tr.dynamicsDna ?: continue
            appendLine("  * CH ${tr.channel} (${tr.name}): ${dna.formatCompactPt()}")
        }
        appendLine("REGRA DE EXPRESSÃO AO VIVO (PROIBIDO MIDI FLAT!):")
        appendLine("- Replique EXATAMENTE esta intensidade, faixa de velocity (acento nos tempos fortes vs notas ghost/passagem mais suaves), comprimento de notas (gate) e swing nas pistas que você criar!")
        appendLine("- Se o músico gravou o Baixo (CH 11) ou Bateria (CH 10) com dinâmica viva (ex: acentos 110..124 e passagens 68..86), TODAS as pistas geradas devem respirar com a mesma energia de show ao vivo — NUNCA escreva velocities constantes/iguais (ex: 100,100,100)!")
    }

    fun formatForPrompt(maxNotesPerTrackSection: Int = 48): String = buildString {
        appendLine("=== ESTADO ATUAL DO RITMO NO CRIADOR (SOMENTE LEITURA) ===")
        appendLine("- BPM atual: ${bpm.roundToInt()} | Compasso: $timeSigNum/$timeSigDen | Seção ativa: ${currentSection.name} | Motor: ${arrangerEngine.name}")
        appendLine("- Swing real medido na gravação do músico: $measuredSwingPercent% (${if (measuredSwingPercent >= 54) "balançado — mantenha exatamente este swing!" else "reto/preciso"})")
        appendLine("- Pistas JÁ gravadas pelo músico: ${if (recordedChannels.isEmpty()) "nenhuma" else recordedChannels.sorted().joinToString(", ") { "CH $it" }}")
        appendLine("- Pistas vazias disponíveis para completar: ${emptyChannels.sorted().joinToString(", ") { "CH $it" }}")
        appendLine("- Configuração atual das 8 pistas:")
        for (tr in tracks) {
            val status = if (tr.hasAnyNotes) "GRAVADA" else "vazia"
            val dnaTag = tr.dynamicsDna?.let { " | DNA: ${it.formatCompactPt()}" }.orEmpty()
            appendLine("  * CH ${tr.channel} (${tr.name}, $status): timbre=\"${tr.voiceLabel}\", vol=${tr.volume}, pan=${tr.pan}, rev=${tr.reverb}, cho=${tr.chorus}, dsp=${tr.dsp}$dnaTag")
        }
        val activeSections = measuresBySection.entries.filter { (sec, _) ->
            tracks.any { it.notesBySection[sec]?.isNotEmpty() == true }
        }
        if (activeSections.isNotEmpty()) {
            appendLine("- Notas atualmente gravadas (formato [step, midiNote, vel, dur]):")
            for ((sec, meas) in activeSections) {
                appendLine("  [${sec.name} | measures=$meas]:")
                for (tr in tracks) {
                    val notes = tr.notesBySection[sec].orEmpty()
                    if (notes.isEmpty()) continue
                    val slice = notes.take(maxNotesPerTrackSection)
                    val formatted = slice.joinToString(",") { n ->
                        val s = if (n[0] % 1.0 == 0.0) n[0].toInt().toString() else String.format(Locale.US, "%.2f", n[0])
                        val d = if (n[3] % 1.0 == 0.0) n[3].toInt().toString() else String.format(Locale.US, "%.2f", n[3])
                        "[$s,${n[1].toInt()},${n[2].toInt()},$d]"
                    }
                    appendLine("    CH ${tr.channel}: [$formatted]")
                }
            }
        }
        val dnaBlock = formatLiveDynamicsDnaForPrompt()
        if (dnaBlock.isNotBlank()) {
            appendLine()
            append(dnaBlock)
        }
    }
}

object CurrentStyleInspector {

    private const val TICKS_PER_SIXTEENTH = MidiRhythmState.PPQ / 4.0 // 480.0

    fun inspectCurrentStyle(): CurrentStyleInspection {
        val currentSec = MidiRhythmState.currentSection
        val timeSigNum = MidiRhythmState.sectionTimeSigNumerator[currentSec] ?: 4
        val timeSigDen = MidiRhythmState.sectionTimeSigDenominator[currentSec] ?: 4
        val measuresMap = LinkedHashMap<StyleSection, Int>()

        val notesByChannelAndSection = (9..16).associateWith { LinkedHashMap<StyleSection, List<List<Double>>>() }
        val rawEventsByChannel = (9..16).associateWith { ArrayList<GeneratedNoteEvent>() }
        val allTicks = ArrayList<Int>()

        for (sec in StyleSection.values()) {
            val secTracks = MidiRhythmState.sectionTracks[sec].orEmpty()
            val meas = MidiRhythmState.sectionMeasures[sec] ?: MidiRhythmState.defaultMeasuresForSection(sec)
            measuresMap[sec] = meas
            for (trk in secTracks) {
                if (trk.channel !in 9..16) continue
                val notes = trk.notes
                if (notes.isEmpty()) continue
                val chEvents = rawEventsByChannel[trk.channel]
                val encoded = notes.sortedBy { it.tick }.map { n ->
                    allTicks.add(n.tick)
                    chEvents?.add(GeneratedNoteEvent(n.tick, n.note, n.velocity, n.durationTicks))
                    val step = (n.tick / TICKS_PER_SIXTEENTH * 100.0).roundToInt() / 100.0
                    val dur = (n.durationTicks / TICKS_PER_SIXTEENTH * 100.0).roundToInt() / 100.0
                    listOf(step, n.note.toDouble(), n.velocity.toDouble(), dur.coerceAtLeast(0.25))
                }
                notesByChannelAndSection[trk.channel]?.put(sec, encoded)
            }
        }

        val activeTracks = MidiRhythmState.sectionTracks[currentSec].orEmpty().associateBy { it.channel }
        val inspectedTracks = (9..16).map { ch ->
            val t = activeTracks[ch]
            val voiceLabel = t?.soundFontVoice?.let { "SF2:${it.name}" }
                ?: t?.let { "PSR(${it.bankMsb}-${it.bankLsb}-${it.program})" }
                ?: "Padrão"
            val chEvents = rawEventsByChannel[ch].orEmpty()
            InspectedTrackState(
                channel = ch,
                name = t?.name ?: "Track $ch",
                isDrum = t?.isDrumTrack ?: (ch == 9 || ch == 10),
                voiceLabel = voiceLabel,
                volume = t?.volume ?: 100,
                pan = t?.pan ?: 64,
                reverb = t?.reverb ?: 20,
                chorus = t?.chorus ?: 0,
                dsp = t?.dsp ?: 0,
                drumParams = t?.drumParams?.toMap().orEmpty(),
                notesBySection = notesByChannelAndSection[ch].orEmpty(),
                dynamicsDna = computeTrackDynamicsDna(chEvents)
            )
        }

        val measuredSwing = computeMeasuredSwingPercent(allTicks)
        return CurrentStyleInspection(
            bpm = MidiRhythmState.bpm,
            timeSigNum = timeSigNum,
            timeSigDen = timeSigDen,
            currentSection = currentSec,
            arrangerEngine = MidiState.activeArrangerEngine,
            measuresBySection = measuresMap,
            tracks = inspectedTracks,
            measuredSwingPercent = measuredSwing
        )
    }

    /**
     * Mede o DNA de dinâmica (velocity, contraste acento vs ghost, gate médio e micro-timing)
     * de uma lista real de notas em 1920 PPQ.
     */
    fun computeTrackDynamicsDna(events: List<GeneratedNoteEvent>): TrackDynamicsDna? {
        if (events.isEmpty()) return null
        val beatTicks = MidiRhythmState.PPQ // 1920
        val sixteenthTicks = beatTicks / 4   // 480

        var minVel = 127
        var maxVel = 1
        var velSum = 0L
        var strongSum = 0L
        var strongCount = 0
        var offSum = 0L
        var offCount = 0
        var durSumSteps = 0.0
        var microDevSum = 0L
        var minPitch = 127
        var maxPitch = 0

        for (ev in events) {
            val v = ev.velocity.coerceIn(1, 127)
            if (v < minVel) minVel = v
            if (v > maxVel) maxVel = v
            velSum += v

            val p = ev.note.coerceIn(0, 127)
            if (p < minPitch) minPitch = p
            if (p > maxPitch) maxPitch = p

            durSumSteps += (ev.durationTicks.toDouble() / sixteenthTicks.toDouble()).coerceIn(0.15, 16.0)

            // Distância ao grid de semicolcheia mais próximo (mede micro-timing humano)
            val nearestGrid = ((ev.tick.toDouble() / sixteenthTicks.toDouble()).roundToInt()) * sixteenthTicks
            microDevSum += abs(ev.tick - nearestGrid)

            // Tempo forte (cabeça de tempo: dentro de ±140 ticks de um múltiplo de 1920) vs contratempo/ghost
            val modBeat = ev.tick % beatTicks
            val distToBeat = minOf(modBeat, beatTicks - modBeat)
            if (distToBeat <= 140) {
                strongSum += v
                strongCount++
            } else {
                offSum += v
                offCount++
            }
        }

        val count = events.size
        val avgVel = (velSum.toDouble() / count).roundToInt().coerceIn(1, 127)
        val strongAvg = if (strongCount > 0) (strongSum.toDouble() / strongCount).roundToInt() else avgVel
        val offAvg = if (offCount > 0) (offSum.toDouble() / offCount).roundToInt() else avgVel
        val avgGate = ((durSumSteps / count) * 100.0).roundToInt() / 100.0
        val microAvg = (microDevSum.toDouble() / count).roundToInt().coerceIn(0, 240)

        return TrackDynamicsDna(
            noteCount = count,
            minVelocity = minVel,
            maxVelocity = maxVel,
            avgVelocity = avgVel,
            velocityRange = (maxVel - minVel).coerceAtLeast(0),
            strongBeatAvgVelocity = strongAvg,
            offBeatAvgVelocity = offAvg,
            avgGateSteps = avgGate,
            microTimingSpreadTicks = microAvg,
            lowestPitch = minPitch,
            highestPitch = maxPitch
        )
    }

    /**
     * Mede o swing real das notas gravadas analisando o deslocamento médio das colcheias/semicolcheias pares.
     */
    internal fun computeMeasuredSwingPercent(ticks: List<Int>): Int {
        if (ticks.size < 4) return 50
        val beatTicks = MidiRhythmState.PPQ // 1920 ticks = 1 semínima
        var offsetSum = 0.0
        var count = 0
        for (tick in ticks) {
            val posInBeat = (tick % beatTicks).toDouble() / beatTicks.toDouble()
            // Notas próximas do contratempo (entre 0.44 e 0.70 de um tempo)
            if (posInBeat in 0.44..0.70) {
                offsetSum += posInBeat
                count++
            }
        }
        if (count < 2) return 50
        return ((offsetSum / count) * 100.0).roundToInt().coerceIn(50, 68)
    }
}
