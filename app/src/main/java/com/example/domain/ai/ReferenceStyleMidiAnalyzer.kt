package com.example.domain.ai

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.ArrangerEngineType
import com.example.InstrumentDatabase
import com.example.MidiRhythmState
import com.example.StyleSection
import com.example.YamahaVoice
import com.example.data.parser.HeaderParser
import com.example.data.parser.MarkerParser
import com.example.data.parser.MidiTrackParser
import com.example.data.parser.StyReader
import com.example.domain.models.CasmChannel
import com.example.domain.models.MidiEvent
import com.example.domain.models.NTT
import com.example.domain.models.StyleSection as DomainStyleSection
import com.example.domain.soundfont.model.SoundFontVoice
import com.example.domain.soundfont.model.SoundOutputEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

enum class ReferenceFileFormat(val label: String) {
    YAMAHA_STYLE("Style (.sty/.prs)"),
    STANDARD_MIDI("MIDI (.mid)")
}

data class ReferenceChannelSnapshot(
    val appChannel: Int,          // 9..16 (1-based)
    val sourceChannel: Int,       // 1..16 (1-based from file)
    val roleName: String,
    val isDrum: Boolean,
    val bankMsb: Int,
    val bankLsb: Int,
    val program: Int,
    val volume: Int,
    val pan: Int,
    val reverb: Int,
    val chorus: Int,
    val ntr: Int,
    val ntt: Int,
    val highKey: Int,
    val sourceRootSemitone: Int,  // 0=C .. 11=B
    val dynamicsDna: TrackDynamicsDna?
)

/**
 * Perfil completo e 100% real extraído de um arquivo Style (.sty/.prs/.sst) ou Standard MIDI (.mid/.midi).
 * Contém tanto os dados exatos (todas as seções, notas, velocities, durações e micro-timing em 1920 PPQ)
 * para CLONAGEM EXATA na estrutura de 8 pistas do app, quanto o resumo estrutural + DNA de velocity/groove
 * para a DeepSeek criar novos ritmos inspirados na lógica do arquivo.
 */
data class ReferenceStyleMidiProfile(
    val fileName: String,
    val format: ReferenceFileFormat,
    val bpm: Float,
    val timeSigNum: Int,
    val timeSigDen: Int,
    val measuredSwingPercent: Int,
    val detectedKeyName: String,
    val channels: List<ReferenceChannelSnapshot>,
    val exactSections: Map<StyleSection, GeneratedSectionPlan>,
    val totalNotes: Int
) {
    val activeChannels: List<Int>
        get() = channels.filter { ch ->
            exactSections.values.any { sec -> sec.notesByChannel[ch.appChannel]?.isNotEmpty() == true }
        }.map { it.appChannel }

    val overallVelocitySummary: String
        get() {
            val dnas = channels.mapNotNull { it.dynamicsDna }
            if (dnas.isEmpty()) return "—"
            val minV = dnas.minOf { it.minVelocity }
            val maxV = dnas.maxOf { it.maxVelocity }
            return "Vel $minV–$maxV"
        }

    fun formatCompactBadge(): String {
        val swingTag = if (measuredSwingPercent >= 54) " • Swing $measuredSwingPercent%" else ""
        return "${format.label} • ${bpm.roundToInt()} BPM • $timeSigNum/$timeSigDen • ${exactSections.size} seções • $overallVelocitySummary$swingTag"
    }

    /**
     * Formata toda a estrutura real, papéis por canal, DNA de velocity/intensidade e padrões reais
     * para o DeepSeek usar no modo INSPIRED_BY_REF ou para escolher SoundFonts/DSPs no modo CLONE_EXACT.
     */
    fun formatForPrompt(maxNotesPerTrackSection: Int = 42): String = buildString {
        appendLine("=== ARQUIVO DE REFERÊNCIA ANALISADO PELO APP (${format.label} — DADOS 100% REAIS) ===")
        appendLine("- Arquivo: \"$fileName\" | BPM real: ${bpm.roundToInt()} | Compasso: $timeSigNum/$timeSigDen | Tom ref: $detectedKeyName | Swing real: $measuredSwingPercent%")
        appendLine("- Seções reais encontradas (${exactSections.size}): ${exactSections.entries.joinToString(", ") { "${it.key.name}(${it.value.measures}c)" }}")
        appendLine("- Pistas mapeadas na estrutura do app (CH 9..16) com DNA de velocity e intensidade ao vivo:")
        for (ch in channels) {
            val hasNotes = exactSections.values.any { it.notesByChannel[ch.appChannel]?.isNotEmpty() == true }
            if (!hasNotes) continue
            val dnaText = ch.dynamicsDna?.formatCompactPt() ?: "sem notas"
            appendLine("  * CH ${ch.appChannel} (${ch.roleName}, isDrum=${ch.isDrum}, GM/PSR=${ch.bankMsb}-${ch.bankLsb}-${ch.program}, vol=${ch.volume}, pan=${ch.pan}, rev=${ch.reverb}): $dnaText")
        }
        val priorityOrder = listOf(
            StyleSection.MAIN_A, StyleSection.MAIN_B, StyleSection.MAIN_C, StyleSection.MAIN_D,
            StyleSection.FILL_A, StyleSection.INTRO_A, StyleSection.ENDING_A
        )
        val sectionsToShow = priorityOrder.mapNotNull { sec -> exactSections[sec]?.let { sec to it } }.take(4)
            .ifEmpty { exactSections.entries.take(3).map { it.key to it.value } }

        if (sectionsToShow.isNotEmpty()) {
            appendLine("- Padrões reais extraídos da referência (formato [step, midiNote, velocity, durationSteps]):")
            for ((sec, plan) in sectionsToShow) {
                appendLine("  [${sec.name} | measures=${plan.measures}]:")
                for ((ch, notes) in plan.notesByChannel.toSortedMap()) {
                    if (notes.isEmpty()) continue
                    val slice = notes.take(maxNotesPerTrackSection)
                    val encoded = slice.joinToString(",") { ev ->
                        val step = (ev.tick / 480.0 * 100.0).roundToInt() / 100.0
                        val dur = (ev.durationTicks / 480.0 * 100.0).roundToInt() / 100.0
                        val s = if (step % 1.0 == 0.0) step.toInt().toString() else String.format(Locale.US, "%.2f", step)
                        val d = if (dur % 1.0 == 0.0) dur.toInt().toString() else String.format(Locale.US, "%.2f", dur)
                        "[$s,${ev.note},${ev.velocity},$d]"
                    }
                    appendLine("    CH $ch: [$encoded]")
                }
            }
        }
    }

    /**
     * Constrói um GeneratedStylePlan 100% fiel à estrutura do app a partir das notas, velocities,
     * durações, micro-timing e seções EXATAS do arquivo .sty/.mid — preservando 100% o ritmo original
     * e aplicando opcionalmente timbres/DSPs/drumSetup escolhidos pela IA ou mapeados automaticamente do banco do usuário.
     */
    fun toExactClonePlan(
        snapshot: AiAppMusicalSnapshot,
        userPrompt: String,
        overrideStyleName: String? = null,
        overrideSummaryPt: String? = null,
        overrideTracks: List<GeneratedTrackPlan>? = null,
        overrideMasterDsp: AiMasterDspPlan? = null,
        overrideDrumSetup: Map<Int, List<AiDrumKeyTuning>>? = null,
        overrideArrangerEngine: ArrangerEngineType? = null,
        overrideEngineTuning: AiEngineTuningSuggestion? = null,
        overrideBpm: Float? = null,
        overrideLivePerformance: AiLivePerformancePlan? = null
    ): GeneratedStylePlan {
        val cleanBaseName = fileName.substringBeforeLast('.').trim().ifBlank { "Ritmo Importado" }.take(38)
        val styleName = overrideStyleName?.trim()?.takeIf { it.isNotBlank() }?.take(40) ?: cleanBaseName

        val overrideByCh = overrideTracks.orEmpty().associateBy { it.channel }
        val refByCh = channels.associateBy { it.appChannel }

        val finalTracks = (9..16).map { ch ->
            val aiTr = overrideByCh[ch]
            val refCh = refByCh[ch]
            val isDrum = (ch == 9 || ch == 10)
            val safeNtr = if (isDrum) 1 else 0
            val safeNtt = when {
                isDrum -> 0
                ch == 11 -> 3
                refCh != null && refCh.ntt in 1..9 -> refCh.ntt
                aiTr != null && aiTr.ntt in 1..9 -> aiTr.ntt
                ch == 13 || ch == 15 || ch == 16 -> 1
                else -> 2
            }
            val safeHighKey = if (isDrum) 0 else (refCh?.highKey ?: aiTr?.highKey ?: if (ch == 12 || ch == 13) 6 else 7).coerceIn(0, 11)

            if (aiTr != null) {
                aiTr.copy(
                    isDrum = isDrum,
                    ntr = safeNtr,
                    ntt = safeNtt,
                    highKey = safeHighKey
                )
            } else {
                val yamaha = resolveYamahaVoiceForRefChannel(ch, isDrum, refCh, snapshot)
                val sf = if (snapshot.soundOutputEngine != SoundOutputEngine.YAMAHA_HARDWARE) {
                    resolveBestSoundFontForRefChannel(ch, isDrum, refCh, snapshot.soundFontVoices)
                } else null
                GeneratedTrackPlan(
                    channel = ch,
                    roleName = refCh?.roleName ?: defaultRoleName(ch),
                    isDrum = isDrum,
                    soundFontVoice = sf,
                    yamahaVoice = yamaha,
                    volume = (refCh?.volume ?: defaultVolume(ch)).coerceIn(30, 127),
                    pan = (refCh?.pan ?: 64).coerceIn(0, 127),
                    reverb = (refCh?.reverb ?: if (isDrum) 18 else 30).coerceIn(0, 100),
                    chorus = (refCh?.chorus ?: 0).coerceIn(0, 100),
                    dsp = 0,
                    ntr = safeNtr,
                    ntt = safeNtt,
                    highKey = safeHighKey
                )
            }
        }

        val finalSummary = overrideSummaryPt?.trim()?.takeIf { it.isNotBlank() }
            ?: "Cópia exata de \"$fileName\" (${format.label}) convertida para as 8 pistas do app com ${exactSections.size} seções, $totalNotes notas e dinâmica real preservada ($overallVelocitySummary)."

        return GeneratedStylePlan(
            id = UUID.randomUUID().toString(),
            styleName = styleName,
            userPrompt = userPrompt.ifBlank { "Copiar exato: $fileName" }.take(400),
            summaryPt = finalSummary.take(420),
            bpm = (overrideBpm ?: bpm).coerceIn(40f, 240f),
            bpmExplicitlyChanged = true,
            timeSigNumerator = timeSigNum,
            timeSigDenominator = timeSigDen,
            soundOutputEngine = snapshot.soundOutputEngine,
            arrangerEngine = overrideArrangerEngine ?: snapshot.currentArrangerEngine,
            arrangerEngineExplicitlyChanged = true,
            engineTuning = overrideEngineTuning ?: AiEngineTuningSuggestion(),
            masterDsp = overrideMasterDsp ?: AiMasterDspPlan(reverbType = "Hall 2", chorusType = "Chorus 1"),
            drumSetup = overrideDrumSetup.orEmpty(),
            tracks = finalTracks,
            trackPatches = emptyList(),
            sections = exactSections,
            livePerformance = overrideLivePerformance,
            applyMode = AiApplyMode.REPLACE_FULL,
            preservedUserChannels = emptySet(),
            analyzedSoundFontCount = snapshot.analyzedFromDiskCount,
            referenceSongName = fileName
        )
    }

    companion object {
        private fun defaultRoleName(ch: Int): String = when (ch) {
            9 -> "Rhythm 1"
            10 -> "Rhythm 2"
            11 -> "Bass"
            12 -> "Chord 1"
            13 -> "Chord 2"
            14 -> "Pad"
            15 -> "Phrase 1"
            else -> "Phrase 2"
        }

        private fun defaultVolume(ch: Int): Int = when (ch) {
            9 -> 98
            10 -> 110
            11 -> 106
            12 -> 88
            13 -> 84
            14 -> 74
            15 -> 90
            else -> 82
        }

        private fun resolveYamahaVoiceForRefChannel(
            ch: Int,
            isDrum: Boolean,
            refCh: ReferenceChannelSnapshot?,
            snapshot: AiAppMusicalSnapshot
        ): YamahaVoice {
            if (refCh != null) {
                val all = snapshot.yamahaDrumKits + snapshot.yamahaInstruments
                all.firstOrNull { it.msb == refCh.bankMsb && it.lsb == refCh.bankLsb && it.pc == refCh.program }?.let { return it }
                if (!isDrum) {
                    snapshot.yamahaInstruments.firstOrNull { it.pc == refCh.program }?.let { return it }
                    return YamahaVoice(gmProgramName(refCh.program), refCh.bankMsb, refCh.bankLsb, refCh.program)
                } else {
                    snapshot.yamahaDrumKits.firstOrNull { it.pc == refCh.program }?.let { return it }
                }
            }
            return when (ch) {
                9 -> InstrumentDatabase.drumKits.firstOrNull { it.name == "PopLatinKit" } ?: YamahaVoice("StandardKit1", 127, 0, 0)
                10 -> InstrumentDatabase.drumKits.firstOrNull { it.name == "StandardKit1" } ?: YamahaVoice("StandardKit1", 127, 0, 0)
                11 -> YamahaVoice("FingerBass", 0, 112, 33)
                12 -> YamahaVoice("GrandPiano", 0, 113, 0)
                13 -> YamahaVoice("CleanGuitar", 0, 112, 27)
                14 -> YamahaVoice("WarmPad", 0, 112, 89)
                15 -> YamahaVoice("Accordion", 0, 112, 21)
                else -> YamahaVoice("Strings", 0, 112, 48)
            }
        }

        private fun resolveBestSoundFontForRefChannel(
            ch: Int,
            isDrum: Boolean,
            refCh: ReferenceChannelSnapshot?,
            voices: List<SoundFontVoice>
        ): SoundFontVoice? {
            if (voices.isEmpty()) return null
            val keywords = ArrayList<String>()
            if (refCh != null && !isDrum) {
                val gmName = gmProgramName(refCh.program).lowercase()
                when {
                    refCh.program in 0..7 -> keywords.addAll(listOf("piano", "grand", "ep"))
                    refCh.program in 16..23 -> keywords.addAll(listOf("accordion", "sanfona", "organ", "hammond"))
                    refCh.program in 24..31 -> keywords.addAll(listOf("guitar", "violao", "violão", "nylon", "clean", "steel"))
                    refCh.program in 32..39 -> keywords.addAll(listOf("bass", "baixo", "finger", "slap", "pick"))
                    refCh.program in 40..55 -> keywords.addAll(listOf("string", "pad", "choir", "violin"))
                    refCh.program in 56..71 -> keywords.addAll(listOf("brass", "sax", "trumpet", "horn", "metais"))
                    refCh.program in 80..103 -> keywords.addAll(listOf("synth", "pad", "lead", "warm"))
                }
                if (gmName.isNotBlank()) keywords.add(gmName.substringBefore(' '))
            }
            when (ch) {
                9, 10 -> keywords.addAll(listOf("drum", "bateria", "kit", "perc", "zabumba"))
                11 -> keywords.addAll(listOf("bass", "baixo"))
                12 -> keywords.addAll(listOf("piano", "guitar", "violao", "nylon"))
                13 -> keywords.addAll(listOf("guitar", "clean", "ep", "piano"))
                14 -> keywords.addAll(listOf("pad", "string", "organ"))
                15 -> keywords.addAll(listOf("accord", "sanfona", "brass", "sax", "lead"))
                else -> keywords.addAll(listOf("string", "synth", "brass", "guitar"))
            }
            for (kw in keywords) {
                val match = voices.firstOrNull { v ->
                    val vIsDrum = v.category.contains("drum", true) || v.category.contains("bateria", true)
                    if (isDrum) {
                        vIsDrum || v.name.contains(kw, true)
                    } else {
                        !vIsDrum && (v.name.contains(kw, true) || v.category.contains(kw, true))
                    }
                }
                if (match != null) return match
            }
            return if (isDrum) {
                voices.firstOrNull { it.category.contains("drum", true) || it.category.contains("bateria", true) }
            } else {
                voices.firstOrNull { !it.category.contains("drum", true) && !it.category.contains("bateria", true) }
            }
        }

        internal fun gmProgramName(pc: Int): String = when (pc.coerceIn(0, 127)) {
            in 0..3 -> "GrandPiano"
            in 4..7 -> "ElectricPiano"
            in 16..20 -> "Organ"
            in 21..23 -> "Accordion"
            in 24..25 -> "AcousticGuitar"
            in 26..28 -> "CleanGuitar"
            in 29..31 -> "OverdriveGuitar"
            32 -> "AcousticBass"
            33 -> "FingerBass"
            34 -> "PickBass"
            35 -> "FretlessBass"
            in 36..37 -> "SlapBass"
            in 38..39 -> "SynthBass"
            in 48..51 -> "Strings"
            in 52..54 -> "Choir"
            in 56..63 -> "Brass"
            in 64..67 -> "Saxophone"
            in 80..87 -> "SynthLead"
            in 88..95 -> "WarmPad"
            else -> "GM Voice $pc"
        }
    }
}

/**
 * Leitor e analisador 100% real para arquivos Yamaha Style (.sty/.prs/.sst/.bcs/.fps)
 * e Standard MIDI Files (.mid/.midi — Type 0 e Type 1), usando SAF sem permissões invasivas.
 */
object ReferenceStyleMidiAnalyzer {

    private const val MAX_FILE_BYTES = 8 * 1024 * 1024 // 8 MB safety bound
    private const val PPQ = MidiRhythmState.PPQ // 1920
    private val ROOT_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    suspend fun analyzeUri(context: Context, uri: Uri): ReferenceStyleMidiProfile? = withContext(Dispatchers.IO) {
        val fileName = resolveDisplayName(context, uri)
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val data = input.readBytes()
                if (data.size > MAX_FILE_BYTES) null else data
            }
        }.getOrNull() ?: return@withContext null

        analyzeBytes(bytes, fileName)
    }

    fun analyzeBytes(bytes: ByteArray, fileName: String): ReferenceStyleMidiProfile? {
        if (bytes.size < 14) return null
        val lowerName = fileName.lowercase(Locale.US)
        val hasCasmChunk = containsAscii(bytes, "CASM")
        val looksLikeStyleExt = lowerName.endsWith(".sty") || lowerName.endsWith(".prs") ||
            lowerName.endsWith(".sst") || lowerName.endsWith(".bcs") || lowerName.endsWith(".fps")

        return if (hasCasmChunk || looksLikeStyleExt) {
            parseYamahaStyle(bytes, fileName) ?: parseStandardMidi(bytes, fileName)
        } else {
            parseStandardMidi(bytes, fileName) ?: parseYamahaStyle(bytes, fileName)
        }
    }

    private fun parseYamahaStyle(bytes: ByteArray, fileName: String): ReferenceStyleMidiProfile? {
        val sty = runCatching { StyReader().read(bytes, fileName) }.getOrNull() ?: return null
        if (!sty.valid || sty.sections.isEmpty()) return null

        val bpm = sty.defaultBpm.toFloat().takeIf { it in 40f..240f } ?: 120f
        val (tsNum, tsDen) = parseTimeSignature(sty.timeSignature)
        val ticksPerBeat = (PPQ * 4) / tsDen
        val ticksPerMeasure = (tsNum * ticksPerBeat).coerceAtLeast(PPQ)

        // Coleta CC/PC iniciais de SInt e das seções (MSB, LSB, PC, Volume, Pan, Reverb, Chorus)
        val channelMeta = (0..15).associateWith { MutableChannelMeta(it) }
        for (secData in sty.sections.values) {
            for (trk in secData.tracks.values) {
                for (ev in trk.events) {
                    when (ev) {
                        is MidiEvent.ControlChange -> {
                            val m = channelMeta[ev.channel] ?: continue
                            when (ev.controller) {
                                0 -> if (!m.hasMsb) { m.bankMsb = ev.value; m.hasMsb = true }
                                32 -> if (!m.hasLsb) { m.bankLsb = ev.value; m.hasLsb = true }
                                7 -> if (!m.hasVol) { m.volume = ev.value; m.hasVol = true }
                                10 -> if (!m.hasPan) { m.pan = ev.value; m.hasPan = true }
                                91 -> if (!m.hasRev) { m.reverb = ev.value; m.hasRev = true }
                                93 -> if (!m.hasCho) { m.chorus = ev.value; m.hasCho = true }
                            }
                        }
                        is MidiEvent.ProgramChange -> {
                            val m = channelMeta[ev.channel] ?: continue
                            if (!m.hasPc) { m.program = ev.program; m.hasPc = true }
                        }
                        else -> Unit
                    }
                }
            }
        }

        // Indexa regras CASM por seção e por canal fonte (0-based)
        val defaultCasmBySource = LinkedHashMap<Int, CasmChannel>()
        val casmBySectionName = LinkedHashMap<String, Map<Int, CasmChannel>>()
        for (casmSec in sty.casm.sections) {
            val map = LinkedHashMap<Int, CasmChannel>()
            for (c in casmSec.channels) {
                map[c.sourceChannel] = c
                if (!defaultCasmBySource.containsKey(c.sourceChannel)) {
                    defaultCasmBySource[c.sourceChannel] = c
                }
            }
            casmBySectionName[casmSec.name.trim().lowercase(Locale.US)] = map
        }

        val sectionsOut = LinkedHashMap<StyleSection, GeneratedSectionPlan>()
        val allNotesByAppCh = (9..16).associateWith { ArrayList<GeneratedNoteEvent>() }
        val appChToSourceCh = LinkedHashMap<Int, Int>()
        val appChCasm = LinkedHashMap<Int, CasmChannel>()
        val allTicks = ArrayList<Int>()
        var primaryRootSemitone = 0

        for ((domainSec, secData) in sty.sections) {
            val appSec = mapDomainSectionToAppSection(domainSec) ?: continue
            if (sectionsOut.containsKey(appSec)) continue // mantém a primeira ocorrência canônica (ex: FillInAA -> FILL_A)

            val sectionCasm = casmBySectionName[secData.name.trim().lowercase(Locale.US)] ?: defaultCasmBySource
            val allEvents = secData.tracks.values.flatMap { it.events }.sortedBy { it.tick }
            val sectionLengthTicks = (secData.endTick - secData.startTick).coerceAtLeast(ticksPerMeasure.toLong())
            val declaredMeasures = ((sectionLengthTicks.toDouble() / ticksPerMeasure.toDouble()).roundToInt()).coerceIn(1, 8)
            val totalSectionTicks = declaredMeasures * ticksPerMeasure

            val pairedBySourceCh = pairMidiNotesByChannel(allEvents, totalSectionTicks)
            val notesByAppCh = LinkedHashMap<Int, MutableList<GeneratedNoteEvent>>()

            for ((srcCh0, rawNotes) in pairedBySourceCh) {
                if (rawNotes.isEmpty()) continue
                val rule = sectionCasm[srcCh0] ?: defaultCasmBySource[srcCh0]
                val destCh0 = rule?.destChannel ?: srcCh0
                val appCh = (destCh0 + 1).let { if (it in 9..16) it else mapFreeChannelToAppSlot(srcCh0, rawNotes, channelMeta[srcCh0]) }
                if (appCh !in 9..16) continue

                appChToSourceCh.putIfAbsent(appCh, srcCh0)
                if (rule != null) appChCasm.putIfAbsent(appCh, rule)

                val isDrum = (appCh == 9 || appCh == 10)
                val rootSemi = parseRootNameToSemitone(rule?.sourceChordRoot)
                if (!isDrum && rootSemi != 0 && primaryRootSemitone == 0) {
                    primaryRootSemitone = rootSemi
                }

                // Normaliza notas melódicas da raiz CASM para C (0) para transposição 100% perfeita no app!
                val normalizedNotes = if (!isDrum && rootSemi != 0) {
                    val shift = if (rootSemi > 6) (12 - rootSemi) else -rootSemi
                    rawNotes.map { ev -> ev.copy(note = (ev.note + shift).coerceIn(24, 108)) }
                } else {
                    rawNotes
                }

                notesByAppCh.getOrPut(appCh) { ArrayList() }.addAll(normalizedNotes)
            }

            if (notesByAppCh.isEmpty()) continue

            val cleanNotesByCh = LinkedHashMap<Int, List<GeneratedNoteEvent>>()
            var maxNoteTick = 0
            for ((ch, list) in notesByAppCh) {
                list.sortWith(compareBy<GeneratedNoteEvent> { it.tick }.thenBy { it.note })
                val finalized = if (ch == 11) enforceMonophonic(list) else list
                finalized.forEach {
                    if (it.tick > maxNoteTick) maxNoteTick = it.tick
                    allTicks.add(it.tick)
                }
                cleanNotesByCh[ch] = finalized
                allNotesByAppCh[ch]?.addAll(finalized)
            }

            val occupiedMeasures = ((maxNoteTick / ticksPerMeasure) + 1).coerceIn(1, declaredMeasures)
            sectionsOut[appSec] = GeneratedSectionPlan(
                section = appSec,
                measures = occupiedMeasures,
                notesByChannel = cleanNotesByCh
            )
        }

        if (sectionsOut.isEmpty()) return null

        val channelsList = (9..16).map { ch ->
            val srcCh0 = appChToSourceCh[ch] ?: (ch - 1)
            val meta = channelMeta[srcCh0]
            val casm = appChCasm[ch]
            val isDrum = (ch == 9 || ch == 10)
            val nttVal = when {
                isDrum -> 0
                ch == 11 -> 3
                casm?.ntt == NTT.MELODY -> 1
                casm?.ntt == NTT.CHORD -> 2
                casm?.ntt == NTT.BASS -> 3
                ch == 13 || ch == 15 || ch == 16 -> 1
                else -> 2
            }
            val events = allNotesByAppCh[ch].orEmpty()
            ReferenceChannelSnapshot(
                appChannel = ch,
                sourceChannel = srcCh0 + 1,
                roleName = roleNameForChannel(ch, meta?.program, isDrum),
                isDrum = isDrum,
                bankMsb = meta?.bankMsb ?: if (isDrum) 127 else 0,
                bankLsb = meta?.bankLsb ?: if (isDrum) 0 else 112,
                program = meta?.program ?: defaultProgramForChannel(ch),
                volume = (meta?.volume ?: defaultVolumeForChannel(ch)).coerceIn(30, 127),
                pan = (meta?.pan ?: 64).coerceIn(0, 127),
                reverb = ((meta?.reverb ?: if (isDrum) 18 else 30) * 100 / 127).coerceIn(0, 100),
                chorus = ((meta?.chorus ?: 0) * 100 / 127).coerceIn(0, 100),
                ntr = if (isDrum) 1 else 0,
                ntt = nttVal,
                highKey = if (isDrum) 0 else (casm?.highKey ?: if (ch == 12 || ch == 13) 6 else 7).coerceIn(0, 11),
                sourceRootSemitone = primaryRootSemitone,
                dynamicsDna = CurrentStyleInspector.computeTrackDynamicsDna(events)
            )
        }

        val totalNotes = sectionsOut.values.sumOf { sec -> sec.notesByChannel.values.sumOf { it.size } }
        if (totalNotes == 0) return null

        return ReferenceStyleMidiProfile(
            fileName = fileName,
            format = ReferenceFileFormat.YAMAHA_STYLE,
            bpm = bpm,
            timeSigNum = tsNum,
            timeSigDen = tsDen,
            measuredSwingPercent = CurrentStyleInspector.computeMeasuredSwingPercent(allTicks),
            detectedKeyName = "${ROOT_NAMES[primaryRootSemitone.coerceIn(0, 11)]} Maj (normalizado p/ C)",
            channels = channelsList,
            exactSections = sectionsOut,
            totalNotes = totalNotes
        )
    }

    private fun parseStandardMidi(bytes: ByteArray, fileName: String): ReferenceStyleMidiProfile? {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val header = runCatching { HeaderParser().parse(buffer) }.getOrNull() ?: return null
        if (header.tracks <= 0) return null

        val fileDivision = if (header.division > 0) header.division else 480
        val ppqScale = PPQ.toDouble() / fileDivision.toDouble()
        fun scaleTick(t: Long): Long = if (fileDivision == PPQ) t else Math.round(t * ppqScale)

        val trackParser = MidiTrackParser()
        val markerParser = MarkerParser()
        val allRawEvents = ArrayList<MidiEvent>()
        var maxTickRaw = 0L

        for (i in 0 until header.tracks) {
            val evs = runCatching { trackParser.parseTrackEvents(buffer, i, markerParser) }.getOrNull() ?: continue
            allRawEvents.addAll(evs)
            val lastT = evs.lastOrNull()?.tick ?: 0L
            if (lastT > maxTickRaw) maxTickRaw = lastT
        }
        if (allRawEvents.isEmpty()) return null

        val bpm = markerParser.tempoBpm.toFloat().takeIf { it in 40f..240f } ?: 120f
        val (tsNum, tsDen) = parseTimeSignature(markerParser.timeSignature)
        val ticksPerBeat = (PPQ * 4) / tsDen
        val ticksPerMeasure = (tsNum * ticksPerBeat).coerceAtLeast(PPQ)

        val scaledEvents = allRawEvents.map { ev ->
            val t = scaleTick(ev.tick)
            when (ev) {
                is MidiEvent.NoteOn -> ev.copy(tick = t)
                is MidiEvent.NoteOff -> ev.copy(tick = t)
                is MidiEvent.ControlChange -> ev.copy(tick = t)
                is MidiEvent.ProgramChange -> ev.copy(tick = t)
                is MidiEvent.PitchBend -> ev.copy(tick = t)
                is MidiEvent.SysEx -> ev.copy(tick = t)
                is MidiEvent.Meta -> ev.copy(tick = t)
            }
        }.sortedBy { it.tick }

        val channelMeta = (0..15).associateWith { MutableChannelMeta(it) }
        for (ev in scaledEvents) {
            when (ev) {
                is MidiEvent.ControlChange -> {
                    val m = channelMeta[ev.channel] ?: continue
                    when (ev.controller) {
                        0 -> if (!m.hasMsb) { m.bankMsb = ev.value; m.hasMsb = true }
                        32 -> if (!m.hasLsb) { m.bankLsb = ev.value; m.hasLsb = true }
                        7 -> if (!m.hasVol) { m.volume = ev.value; m.hasVol = true }
                        10 -> if (!m.hasPan) { m.pan = ev.value; m.hasPan = true }
                        91 -> if (!m.hasRev) { m.reverb = ev.value; m.hasRev = true }
                        93 -> if (!m.hasCho) { m.chorus = ev.value; m.hasCho = true }
                    }
                }
                is MidiEvent.ProgramChange -> {
                    val m = channelMeta[ev.channel] ?: continue
                    if (!m.hasPc) { m.program = ev.program; m.hasPc = true }
                }
                else -> Unit
            }
        }

        val maxScaledTick = scaleTick(maxTickRaw).coerceAtLeast(ticksPerMeasure.toLong())
        val allPairedBySrcCh = pairMidiNotesByChannel(scaledEvents, (maxScaledTick + ticksPerMeasure).toInt().coerceAtLeast(ticksPerMeasure))
        val nonEmptySrcChannels = allPairedBySrcCh.filterValues { it.isNotEmpty() }
        if (nonEmptySrcChannels.isEmpty()) return null

        // Mapeamento inteligente de canais MIDI (0..15) -> 8 pistas do Style Creator (CH 9..16)
        val srcToAppChannel = assignMidiChannelsToAppSlots(nonEmptySrcChannels, channelMeta)

        // Estima tom predominante a partir do baixo (para normalizar a C e garantir transposição fiel!)
        val bassSrcCh = srcToAppChannel.entries.firstOrNull { it.value == 11 }?.key
        val detectedRootSemi = if (bassSrcCh != null) {
            detectDominantRootSemitone(nonEmptySrcChannels[bassSrcCh].orEmpty())
        } else {
            detectDominantRootSemitone(nonEmptySrcChannels.filterKeys { it != 9 }.values.flatten())
        }
        val pitchShiftToC = if (detectedRootSemi == 0) 0 else if (detectedRootSemi > 6) (12 - detectedRootSemi) else -detectedRootSemi

        // Segmenta seções: usa marcadores se existirem, senão extrai loops musicais limpos por densidade/energia
        val sectionWindows = buildMidiSectionWindows(
            markers = markerParser.markersTimeline.map { scaleTick(it.first) to it.second },
            allNotes = nonEmptySrcChannels.values.flatten(),
            ticksPerMeasure = ticksPerMeasure,
            maxTick = maxScaledTick
        )

        val sectionsOut = LinkedHashMap<StyleSection, GeneratedSectionPlan>()
        val allNotesByAppCh = (9..16).associateWith { ArrayList<GeneratedNoteEvent>() }
        val allTicks = ArrayList<Int>()

        for ((appSec, startTick, measures) in sectionWindows) {
            val endTick = startTick + measures * ticksPerMeasure
            val notesByAppCh = LinkedHashMap<Int, MutableList<GeneratedNoteEvent>>()

            for ((srcCh, notes) in nonEmptySrcChannels) {
                val appCh = srcToAppChannel[srcCh] ?: continue
                val isDrum = (appCh == 9 || appCh == 10)
                val slice = notes.filter { it.tick >= startTick && it.tick < endTick }
                if (slice.isEmpty()) continue

                val adjusted = slice.map { ev ->
                    val relTick = (ev.tick - startTick).coerceIn(0, measures * ticksPerMeasure - 1)
                    val maxDur = (measures * ticksPerMeasure - relTick).coerceAtLeast(60)
                    val normPitch = if (isDrum || pitchShiftToC == 0) {
                        ev.note.coerceIn(0, 127)
                    } else {
                        (ev.note + pitchShiftToC).coerceIn(24, 108)
                    }
                    GeneratedNoteEvent(
                        tick = relTick,
                        note = normPitch,
                        velocity = ev.velocity.coerceIn(1, 127),
                        durationTicks = ev.durationTicks.coerceIn(60, maxDur)
                    )
                }
                notesByAppCh.getOrPut(appCh) { ArrayList() }.addAll(adjusted)
            }

            if (notesByAppCh.isEmpty()) continue
            val cleanMap = LinkedHashMap<Int, List<GeneratedNoteEvent>>()
            for ((ch, list) in notesByAppCh) {
                list.sortWith(compareBy<GeneratedNoteEvent> { it.tick }.thenBy { it.note })
                val finalized = if (ch == 11) enforceMonophonic(list) else list
                finalized.forEach { allTicks.add(it.tick) }
                cleanMap[ch] = finalized
                allNotesByAppCh[ch]?.addAll(finalized)
            }
            sectionsOut[appSec] = GeneratedSectionPlan(
                section = appSec,
                measures = measures,
                notesByChannel = cleanMap
            )
        }

        if (sectionsOut.isEmpty()) return null

        val appToSrc = LinkedHashMap<Int, Int>()
        for ((src, app) in srcToAppChannel) appToSrc.putIfAbsent(app, src)

        val channelsList = (9..16).map { ch ->
            val srcCh0 = appToSrc[ch]
            val meta = srcCh0?.let { channelMeta[it] }
            val isDrum = (ch == 9 || ch == 10)
            val events = allNotesByAppCh[ch].orEmpty()
            ReferenceChannelSnapshot(
                appChannel = ch,
                sourceChannel = (srcCh0 ?: (ch - 1)) + 1,
                roleName = roleNameForChannel(ch, meta?.program, isDrum),
                isDrum = isDrum,
                bankMsb = meta?.bankMsb ?: if (isDrum) 127 else 0,
                bankLsb = meta?.bankLsb ?: if (isDrum) 0 else 112,
                program = meta?.program ?: defaultProgramForChannel(ch),
                volume = (meta?.volume ?: defaultVolumeForChannel(ch)).coerceIn(30, 127),
                pan = (meta?.pan ?: 64).coerceIn(0, 127),
                reverb = ((meta?.reverb ?: if (isDrum) 18 else 30) * 100 / 127).coerceIn(0, 100),
                chorus = ((meta?.chorus ?: 0) * 100 / 127).coerceIn(0, 100),
                ntr = if (isDrum) 1 else 0,
                ntt = when {
                    isDrum -> 0
                    ch == 11 -> 3
                    ch == 13 || ch == 15 || ch == 16 -> 1
                    else -> 2
                },
                highKey = if (isDrum) 0 else if (ch == 12 || ch == 13) 6 else 7,
                sourceRootSemitone = detectedRootSemi,
                dynamicsDna = CurrentStyleInspector.computeTrackDynamicsDna(events)
            )
        }

        val totalNotes = sectionsOut.values.sumOf { sec -> sec.notesByChannel.values.sumOf { it.size } }
        if (totalNotes == 0) return null

        return ReferenceStyleMidiProfile(
            fileName = fileName,
            format = ReferenceFileFormat.STANDARD_MIDI,
            bpm = bpm,
            timeSigNum = tsNum,
            timeSigDen = tsDen,
            measuredSwingPercent = CurrentStyleInspector.computeMeasuredSwingPercent(allTicks),
            detectedKeyName = "${ROOT_NAMES[detectedRootSemi.coerceIn(0, 11)]} (normalizado p/ C)",
            channels = channelsList,
            exactSections = sectionsOut,
            totalNotes = totalNotes
        )
    }

    private fun assignMidiChannelsToAppSlots(
        notesBySrcCh: Map<Int, List<GeneratedNoteEvent>>,
        metaByCh: Map<Int, MutableChannelMeta>
    ): Map<Int, Int> {
        val result = LinkedHashMap<Int, Int>()
        val usedAppSlots = HashSet<Int>()

        // 1. Canal 10 GM (index 9) -> CH 10 (Rhythm 2)
        if (notesBySrcCh.containsKey(9)) {
            result[9] = 10
            usedAppSlots.add(10)
        }
        // 2. Canal 9 (index 8) se existir e for percussão ou programa percussivo (112..119) -> CH 9 (Rhythm 1)
        val percCandidate = notesBySrcCh.keys.firstOrNull { ch ->
            ch != 9 && ((ch == 8 && (metaByCh[ch]?.bankMsb == 127 || metaByCh[ch]?.bankMsb == 126)) ||
                (metaByCh[ch]?.program in 112..119))
        }
        if (percCandidate != null) {
            result[percCandidate] = 9
            usedAppSlots.add(9)
        }

        // 3. Baixo -> CH 11 (GM Bass programs 32..39, ou menor pitch médio < 54)
        val remaining = notesBySrcCh.keys.filterNot { result.containsKey(it) }
        val bassCandidate = remaining.firstOrNull { ch -> metaByCh[ch]?.program in 32..39 }
            ?: remaining.minByOrNull { ch ->
                val notes = notesBySrcCh[ch].orEmpty()
                notes.map { it.note }.average().takeIf { !it.isNaN() } ?: 127.0
            }?.takeIf { ch ->
                val avgPitch = notesBySrcCh[ch].orEmpty().map { it.note }.average()
                avgPitch < 55.0
            }
        if (bassCandidate != null) {
            result[bassCandidate] = 11
            usedAppSlots.add(11)
        }

        // 4. Pad/Strings/Organ -> CH 14
        val remAfterBass = notesBySrcCh.keys.filterNot { result.containsKey(it) }
        val padCandidate = remAfterBass.firstOrNull { ch ->
            val p = metaByCh[ch]?.program ?: -1
            p in 48..55 || p in 88..95 || p in 16..20
        }
        if (padCandidate != null) {
            result[padCandidate] = 14
            usedAppSlots.add(14)
        }

        // 5. Demais canais melódicos ordenados por atividade -> CH 12, 13, 15, 16, 14, 11
        val prioritySlots = listOf(12, 13, 15, 16, 14, 11, 9)
        val sortedRest = notesBySrcCh.keys
            .filterNot { result.containsKey(it) }
            .sortedByDescending { notesBySrcCh[it]?.size ?: 0 }

        for (srcCh in sortedRest) {
            val nextSlot = prioritySlots.firstOrNull { it !in usedAppSlots }
            if (nextSlot != null) {
                result[srcCh] = nextSlot
                usedAppSlots.add(nextSlot)
            } else {
                // Se o MIDI tiver > 8 canais ativos, combina canais extras no CH 16 (Phrase 2)
                result[srcCh] = 16
            }
        }
        return result
    }

    private fun buildMidiSectionWindows(
        markers: List<Pair<Long, String>>,
        allNotes: List<GeneratedNoteEvent>,
        ticksPerMeasure: Int,
        maxTick: Long
    ): List<Triple<StyleSection, Int, Int>> {
        // Caso 1: MIDI já possui marcadores de seção reconhecíveis
        val recognized = ArrayList<Triple<StyleSection, Int, Int>>()
        val usedSecs = HashSet<StyleSection>()
        if (markers.size >= 2) {
            for (i in markers.indices) {
                val (tickL, label) = markers[i]
                val sec = mapLooseMarkerToAppSection(label) ?: continue
                if (sec in usedSecs) continue
                val nextTick = if (i + 1 < markers.size) markers[i + 1].first else maxTick
                val lenMeasures = (((nextTick - tickL).toDouble() / ticksPerMeasure).roundToInt()).coerceIn(1, 4)
                val alignedStart = ((tickL / ticksPerMeasure) * ticksPerMeasure).toInt()
                recognized.add(Triple(sec, alignedStart, lenMeasures))
                usedSecs.add(sec)
            }
        }
        if (recognized.isNotEmpty()) return recognized

        // Caso 2: MIDI musical contínuo sem marcadores -> extrai janelas musicais limpas alinhadas por compasso
        val totalMeasures = ((maxTick.toDouble() / ticksPerMeasure.toDouble()).roundToInt()).coerceAtLeast(1)
        val countPerMeasure = IntArray(totalMeasures)
        for (n in allNotes) {
            val m = (n.tick / ticksPerMeasure).coerceIn(0, totalMeasures - 1)
            countPerMeasure[m]++
        }
        val activeMeasures = (0 until totalMeasures).filter { countPerMeasure[it] > 0 }
        if (activeMeasures.isEmpty()) return listOf(Triple(StyleSection.MAIN_A, 0, minOf(2, totalMeasures)))

        val firstActive = activeMeasures.first()
        val lastActive = activeMeasures.last()
        val span = lastActive - firstActive + 1

        if (span <= 4) {
            val meas = span.coerceIn(1, 4)
            return listOf(Triple(StyleSection.MAIN_A, firstActive * ticksPerMeasure, meas))
        }

        // Calcula energia de blocos de 2 compassos ao longo da música
        val windows = ArrayList<Triple<StyleSection, Int, Int>>()
        val pairStarts = (firstActive..maxOf(firstActive, lastActive - 1) step 2).map { m ->
            val density = countPerMeasure[m] + (countPerMeasure.getOrNull(m + 1) ?: 0)
            m to density
        }.filter { it.second > 0 }

        if (pairStarts.isEmpty()) {
            return listOf(Triple(StyleSection.MAIN_A, firstActive * ticksPerMeasure, 2))
        }

        val sortedByDensity = pairStarts.sortedBy { it.second }
        val mainAStart = sortedByDensity[sortedByDensity.size / 4].first
        val mainBStart = sortedByDensity[sortedByDensity.size / 2].first
        val mainCStart = sortedByDensity[(sortedByDensity.size * 3) / 4].first
        val mainDStart = sortedByDensity.last().first

        windows.add(Triple(StyleSection.MAIN_A, mainAStart * ticksPerMeasure, 2))
        if (mainBStart != mainAStart) windows.add(Triple(StyleSection.MAIN_B, mainBStart * ticksPerMeasure, 2))
        if (mainCStart != mainBStart && mainCStart != mainAStart) windows.add(Triple(StyleSection.MAIN_C, mainCStart * ticksPerMeasure, 2))
        if (mainDStart != mainCStart && mainDStart != mainBStart) windows.add(Triple(StyleSection.MAIN_D, mainDStart * ticksPerMeasure, 2))

        // Intro (primeiros 2 compassos ativos se distintos de Main A)
        if (firstActive != mainAStart) {
            windows.add(Triple(StyleSection.INTRO_A, firstActive * ticksPerMeasure, 2))
        }
        // Fill A (1 compasso de transição antes do pico)
        val fillMeasure = (mainDStart - 1).coerceAtLeast(firstActive)
        if (countPerMeasure.getOrNull(fillMeasure) ?: 0 > 0) {
            windows.add(Triple(StyleSection.FILL_A, fillMeasure * ticksPerMeasure, 1))
        }
        // Ending (últimos 2 compassos ativos)
        val endStart = (lastActive - 1).coerceAtLeast(firstActive)
        if (endStart != mainAStart && endStart != mainDStart) {
            windows.add(Triple(StyleSection.ENDING_A, endStart * ticksPerMeasure, 2))
        }
        return windows
    }

    private fun pairMidiNotesByChannel(
        events: List<MidiEvent>,
        totalSectionTicks: Int
    ): Map<Int, List<GeneratedNoteEvent>> {
        val result = LinkedHashMap<Int, MutableList<GeneratedNoteEvent>>()
        val activeNotes = HashMap<Long, MutableList<Pair<Int, Int>>>() // key=(ch<<8)|note -> queue of (startTick, vel)

        for (ev in events) {
            when (ev) {
                is MidiEvent.NoteOn -> {
                    val ch = ev.channel
                    val startTick = ev.tick.toInt()
                    if (startTick < 0 || startTick >= totalSectionTicks) continue
                    val key = (ch.toLong() shl 8) or (ev.note.toLong() and 0xFF)
                    if (ev.velocity > 0) {
                        activeNotes.getOrPut(key) { ArrayList() }.add(startTick to ev.velocity.coerceIn(1, 127))
                    } else {
                        closeActiveNote(key, startTick, totalSectionTicks, ch, ev.note, activeNotes, result)
                    }
                }
                is MidiEvent.NoteOff -> {
                    val ch = ev.channel
                    val endTick = ev.tick.toInt()
                    val key = (ch.toLong() shl 8) or (ev.note.toLong() and 0xFF)
                    closeActiveNote(key, endTick, totalSectionTicks, ch, ev.note, activeNotes, result)
                }
                else -> Unit
            }
        }

        // Fecha quaisquer notas que ficaram abertas até o fim da seção
        for ((key, pending) in activeNotes) {
            val ch = (key shr 8).toInt()
            val pitch = (key and 0xFF).toInt()
            for ((startTick, vel) in pending) {
                val dur = (totalSectionTicks - startTick).coerceIn(120, PPQ * 2)
                result.getOrPut(ch) { ArrayList() }.add(
                    GeneratedNoteEvent(tick = startTick, note = pitch.coerceIn(0, 127), velocity = vel, durationTicks = dur)
                )
            }
        }

        return result.mapValues { (_, list) ->
            list.sortedWith(compareBy<GeneratedNoteEvent> { it.tick }.thenBy { it.note })
        }
    }

    private fun closeActiveNote(
        key: Long,
        endTick: Int,
        totalSectionTicks: Int,
        ch: Int,
        pitch: Int,
        activeNotes: HashMap<Long, MutableList<Pair<Int, Int>>>,
        result: LinkedHashMap<Int, MutableList<GeneratedNoteEvent>>
    ) {
        val queue = activeNotes[key]
        if (queue.isNullOrEmpty()) return
        val (startTick, vel) = queue.removeAt(0)
        val maxDur = (totalSectionTicks - startTick).coerceAtLeast(60)
        val rawDur = (endTick - startTick).coerceAtLeast(90)
        result.getOrPut(ch) { ArrayList() }.add(
            GeneratedNoteEvent(
                tick = startTick,
                note = pitch.coerceIn(0, 127),
                velocity = vel,
                durationTicks = rawDur.coerceAtMost(maxDur)
            )
        )
    }

    private fun enforceMonophonic(sortedNotes: List<GeneratedNoteEvent>): List<GeneratedNoteEvent> {
        if (sortedNotes.size <= 1) return sortedNotes
        val deduped = ArrayList<GeneratedNoteEvent>(sortedNotes.size)
        for (ev in sortedNotes) {
            val prev = deduped.lastOrNull()
            if (prev != null && abs(ev.tick - prev.tick) < 30) {
                // Mantém a nota mais grave se houver duas simultâneas no baixo
                if (ev.note < prev.note) deduped[deduped.lastIndex] = ev
                continue
            }
            deduped.add(ev)
        }
        return deduped.mapIndexed { i, ev ->
            val next = deduped.getOrNull(i + 1)
            if (next != null) {
                val maxBeforeNext = (next.tick - ev.tick - 30).coerceAtLeast(60)
                if (ev.durationTicks > maxBeforeNext) ev.copy(durationTicks = maxBeforeNext) else ev
            } else ev
        }
    }

    private fun detectDominantRootSemitone(notes: List<GeneratedNoteEvent>): Int {
        if (notes.isEmpty()) return 0
        val scores = DoubleArray(12)
        for (ev in notes) {
            val pc = ((ev.note % 12) + 12) % 12
            val beatWeight = if (ev.tick % PPQ < 160) 2.2 else 1.0
            scores[pc] += (ev.durationTicks.toDouble() / 480.0).coerceIn(0.25, 4.0) * beatWeight
        }
        var bestPc = 0
        var bestScore = -1.0
        for (pc in 0..11) {
            if (scores[pc] > bestScore) {
                bestScore = scores[pc]
                bestPc = pc
            }
        }
        return bestPc
    }

    private fun mapDomainSectionToAppSection(sec: DomainStyleSection): StyleSection? = when (sec) {
        DomainStyleSection.IntroA -> StyleSection.INTRO_A
        DomainStyleSection.IntroB -> StyleSection.INTRO_B
        DomainStyleSection.IntroC, DomainStyleSection.IntroD -> StyleSection.INTRO_C
        DomainStyleSection.MainA -> StyleSection.MAIN_A
        DomainStyleSection.MainB -> StyleSection.MAIN_B
        DomainStyleSection.MainC -> StyleSection.MAIN_C
        DomainStyleSection.MainD -> StyleSection.MAIN_D
        DomainStyleSection.FillInAA -> StyleSection.FILL_A
        DomainStyleSection.FillInBB, DomainStyleSection.FillInAB, DomainStyleSection.FillInBA -> StyleSection.FILL_B
        DomainStyleSection.FillInCC, DomainStyleSection.FillInCD -> StyleSection.FILL_C
        DomainStyleSection.FillInDD -> StyleSection.FILL_D
        DomainStyleSection.Break -> StyleSection.BREAK
        DomainStyleSection.EndingA -> StyleSection.ENDING_A
        DomainStyleSection.EndingB -> StyleSection.ENDING_B
        DomainStyleSection.EndingC, DomainStyleSection.EndingD -> StyleSection.ENDING_C
        else -> null
    }

    private fun mapLooseMarkerToAppSection(label: String): StyleSection? {
        val norm = label.trim().lowercase(Locale.US)
        return when {
            norm.contains("intro a") || norm == "intro" || norm.contains("intro 1") -> StyleSection.INTRO_A
            norm.contains("intro b") || norm.contains("intro 2") -> StyleSection.INTRO_B
            norm.contains("intro c") || norm.contains("intro 3") -> StyleSection.INTRO_C
            norm.contains("main a") || norm.contains("var a") || norm.contains("verse 1") || norm == "verse" -> StyleSection.MAIN_A
            norm.contains("main b") || norm.contains("var b") || norm.contains("verse 2") || norm.contains("pre") -> StyleSection.MAIN_B
            norm.contains("main c") || norm.contains("var c") || norm.contains("chorus") || norm.contains("refrao") -> StyleSection.MAIN_C
            norm.contains("main d") || norm.contains("var d") || norm.contains("solo") || norm.contains("bridge") -> StyleSection.MAIN_D
            norm.contains("fill") && norm.contains("a") -> StyleSection.FILL_A
            norm.contains("fill") && norm.contains("b") -> StyleSection.FILL_B
            norm.contains("fill") && norm.contains("c") -> StyleSection.FILL_C
            norm.contains("fill") && norm.contains("d") -> StyleSection.FILL_D
            norm.contains("fill") -> StyleSection.FILL_A
            norm.contains("break") -> StyleSection.BREAK
            norm.contains("ending a") || norm == "ending" || norm == "outro" -> StyleSection.ENDING_A
            norm.contains("ending b") -> StyleSection.ENDING_B
            norm.contains("ending c") -> StyleSection.ENDING_C
            else -> null
        }
    }

    private fun mapFreeChannelToAppSlot(srcCh0: Int, notes: List<GeneratedNoteEvent>, meta: MutableChannelMeta?): Int {
        if (srcCh0 == 9) return 10
        if (srcCh0 == 8) return 9
        if (meta?.program in 32..39) return 11
        val avgPitch = notes.map { it.note }.average()
        if (avgPitch < 52.0) return 11
        return 12 + (srcCh0 % 5) // 12..16
    }

    private fun parseTimeSignature(raw: String): Pair<Int, Int> {
        val parts = raw.trim().split("/")
        val num = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(2, 12) ?: 4
        val den = when (parts.getOrNull(1)?.toIntOrNull()) {
            2 -> 2
            8 -> 8
            else -> 4
        }
        return num to den
    }

    private fun parseRootNameToSemitone(root: String?): Int {
        if (root.isNullOrBlank()) return 0
        val clean = root.trim().uppercase(Locale.US)
        return when (clean) {
            "C" -> 0
            "C#", "DB" -> 1
            "D" -> 2
            "D#", "EB" -> 3
            "E" -> 4
            "F" -> 5
            "F#", "GB" -> 6
            "G" -> 7
            "G#", "AB" -> 8
            "A" -> 9
            "A#", "BB" -> 10
            "B" -> 11
            else -> 0
        }
    }

    private fun roleNameForChannel(ch: Int, pc: Int?, isDrum: Boolean): String = when {
        ch == 9 -> "Rhythm 1"
        ch == 10 -> "Rhythm 2"
        ch == 11 -> "Bass"
        !isDrum && pc != null -> "${ReferenceStyleMidiProfile.gmProgramName(pc)} (CH$ch)".take(26)
        ch == 12 -> "Chord 1"
        ch == 13 -> "Chord 2"
        ch == 14 -> "Pad"
        ch == 15 -> "Phrase 1"
        else -> "Phrase 2"
    }

    private fun defaultProgramForChannel(ch: Int): Int = when (ch) {
        9, 10 -> 0
        11 -> 33
        12 -> 0
        13 -> 27
        14 -> 89
        15 -> 21
        else -> 48
    }

    private fun defaultVolumeForChannel(ch: Int): Int = when (ch) {
        9 -> 98
        10 -> 110
        11 -> 106
        12 -> 88
        13 -> 84
        14 -> 74
        15 -> 90
        else -> 82
    }

    private fun containsAscii(data: ByteArray, needle: String): Boolean {
        val target = needle.toByteArray(Charsets.US_ASCII)
        if (target.isEmpty() || data.size < target.size) return false
        outer@ for (i in 0..data.size - target.size) {
            for (j in target.indices) {
                if (data[i + j] != target[j]) continue@outer
            }
            return true
        }
        return false
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "Referencia.sty" } ?: "Referencia.sty"
    }

    private class MutableChannelMeta(val channel0: Int) {
        var bankMsb: Int = if (channel0 == 8 || channel0 == 9) 127 else 0
        var bankLsb: Int = if (channel0 == 8 || channel0 == 9) 0 else 112
        var program: Int = 0
        var volume: Int = 100
        var pan: Int = 64
        var reverb: Int = 32
        var chorus: Int = 0
        var hasMsb = false
        var hasLsb = false
        var hasPc = false
        var hasVol = false
        var hasPan = false
        var hasRev = false
        var hasCho = false
    }
}
