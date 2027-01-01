package com.example.domain.ai

import android.content.Context
import com.example.ArrangerEngineType
import com.example.DrumKeyParams
import com.example.InstrumentDatabase
import com.example.MidiRhythmState
import com.example.MidiState
import com.example.RecordedNote
import com.example.RhythmTrack
import com.example.RightHandHarmonyEffectMode
import com.example.StyleSection
import com.example.YamahaVoice
import com.example.domain.midi_core.MidiDispatcher
import com.example.domain.models.Chord
import com.example.domain.models.ChordType
import com.example.domain.models.VoiceEngine
import com.example.domain.preset.MultiVoiceLayerMode
import com.example.domain.preset.MultiVoicePresetBank
import com.example.domain.preset.UserPresetBankManager
import com.example.domain.soundfont.model.SoundFontVoice
import com.example.domain.soundfont.model.SoundOutputEngine
import com.example.ui.validation.ChorusTypes
import com.example.ui.validation.Dsp1Types
import com.example.ui.validation.DspType
import com.example.ui.validation.ReverbTypes
import com.squareup.moshi.JsonReader
import com.squareup.moshi.Moshi
import okio.Buffer
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Validador, reparador tolerante de JSON, sanitizador e aplicador em sandbox estrito
 * para ritmos, DSPs, Editor de Bateria, Vozes Ao Vivo (Right 1/2/3, Left), MultiVoices,
 * Efeitos de Harmonia e Banco de Combinações gerados pela IA.
 */
object AiStyleSanitizerAndApplier {

    private const val MAX_JSON_BYTES = 768 * 1024
    private const val MAX_NOTES_PER_TRACK_SECTION = 512
    private const val TICKS_PER_SIXTEENTH = MidiRhythmState.PPQ / 4 // 480 ticks at 1920 PPQ

    private val moshi: Moshi = Moshi.Builder().build()
    private val anyAdapter = moshi.adapter(Any::class.java)

    fun parseAndSanitize(
        rawJsonText: String,
        userPrompt: String,
        snapshot: AiAppMusicalSnapshot,
        requireRhythmSections: Boolean = true,
        applyMode: AiApplyMode = if (requireRhythmSections) AiApplyMode.REPLACE_FULL else AiApplyMode.VOICES_ONLY,
        allowLivePerformance: Boolean = (applyMode == AiApplyMode.VOICES_ONLY) ||
            AiStyleContextBuilder.promptExplicitlyRequestsLiveVoices(userPrompt),
        preservedUserChannels: Set<Int> = emptySet()
    ): GeneratedStylePlan {
        val root = parseTolerantJsonObject(rawJsonText)

        val defaultName = when (applyMode) {
            AiApplyMode.VOICES_ONLY -> "Combo Vozes IA"
            AiApplyMode.SURGICAL_PATCH -> "Ajuste de Ritmo IA"
            AiApplyMode.COMPLETE_PRESERVE_USER_TRACKS -> "Ritmo Completado IA"
            AiApplyMode.REPLACE_FULL -> "Ritmo IA"
        }
        val styleName = (asString(root["styleName"]) ?: asString(root["name"]) ?: defaultName)
            .trim()
            .ifBlank { defaultName }
            .take(40)
            .replace(Regex("[\\r\\n\\t]"), " ")

        val summaryPt = (asString(root["summaryPt"]) ?: asString(root["summary"])
            ?: "Configuração musical criada sob medida pela IA.")
            .trim()
            .ifBlank { "Configuração musical criada sob medida pela IA." }
            .take(420)

        val explicitPromptBpm = extractExplicitBpmFromPrompt(userPrompt)
        val rawBpm = asDouble(root["bpm"])
        val bpmExplicitlyChanged = (applyMode != AiApplyMode.SURGICAL_PATCH) || (rawBpm != null) || (explicitPromptBpm != null)
        val bpm = when {
            explicitPromptBpm != null -> explicitPromptBpm
            rawBpm != null -> rawBpm.toFloat()
            else -> snapshot.currentBpm
        }.coerceIn(40f, 240f)
        val explicitPromptTimeSig = extractExplicitTimeSigFromPrompt(userPrompt)
        val rawTimeSigNum = asInt(root["timeSigNumerator"])
        val rawTimeSigDen = asInt(root["timeSigDenominator"])
        val timeSigExplicitlyChanged = (applyMode != AiApplyMode.SURGICAL_PATCH) ||
            (rawTimeSigNum != null) || (rawTimeSigDen != null) || (explicitPromptTimeSig != null)
        val timeSigNum = (explicitPromptTimeSig?.first ?: rawTimeSigNum ?: snapshot.currentStyle?.timeSigNum ?: 4).coerceIn(2, 12)
        val timeSigDen = when (explicitPromptTimeSig?.second ?: rawTimeSigDen ?: snapshot.currentStyle?.timeSigDen) {
            2 -> 2
            8 -> 8
            else -> 4
        }
        val sectionMeasuresOverrides = parseSectionMeasuresOverrides(root["sectionMeasures"])
        val quantizeActions = parseQuantizeActions(root["quantizeActions"] ?: root["quantize"])
        val channelActions = parseChannelActions(root["channelActions"] ?: root["trackActions"])
        val targetActiveSection = (asString(root["targetSection"]) ?: asString(root["activeSection"]))
            ?.let { parseStyleSectionKey(it) }

        val rawArranger = asString(root["arrangerEngine"])?.trim()?.takeIf {
            it.isNotBlank() && !it.equals("null", ignoreCase = true)
        }
        val arrangerEngineExplicitlyChanged = (applyMode != AiApplyMode.SURGICAL_PATCH) || (rawArranger != null)
        val arrangerEngine = if (applyMode == AiApplyMode.SURGICAL_PATCH && rawArranger == null) {
            snapshot.currentArrangerEngine
        } else {
            parseArrangerEngine(rawArranger, userPrompt, snapshot.currentArrangerEngine)
        }

        val engMap = asMap(root["engineSettings"])
        val tuning = AiEngineTuningSuggestion(
            korgCloseVoicing = asBoolean(engMap?.get("korgCloseVoicing")),
            korgBassToLowest = asBoolean(engMap?.get("korgBassToLowest")),
            korgOctaveBass = asBoolean(engMap?.get("korgOctaveBass")),
            korgWrapAroundKey = asInt(engMap?.get("korgWrapAroundKey"))?.coerceIn(0, 11),
            ketronRiffMode = asBoolean(engMap?.get("ketronRiffMode")),
            ketronBassToLowest = asBoolean(engMap?.get("ketronBassToLowest")),
            rolandBassInversion = asBoolean(engMap?.get("rolandBassInversion")),
            rolandCloseVoicing = asBoolean(engMap?.get("rolandCloseVoicing"))
        )

        val masterDsp = parseMasterDsp(
            map = asMap(root["masterDsp"]) ?: asMap(root["dsp"]),
            fillDefaults = (applyMode == AiApplyMode.REPLACE_FULL)
        )
        val drumSetup = parseDrumSetup(root["drumSetup"] ?: root["drumEditor"])

        // ISOLAMENTO ESTRITO: jamais altera Right 1/2/3, Left, MultiVoices ou Harmonia a menos que permitido!
        val livePerformance = if (allowLivePerformance) {
            parseLivePerformance(
                raw = root["livePerformance"] ?: root["liveVoices"] ?: root["performance"],
                snapshot = snapshot
            )
        } else {
            null
        }

        val referenceDynamicsByCh = collectReferenceDynamicsByChannel(snapshot)
        val sectionsMap = buildSanitizedSections(
            rawSectionsObj = root["sections"],
            timeSigNum = timeSigNum,
            timeSigDen = timeSigDen,
            referenceDynamicsByCh = referenceDynamicsByCh
        )

        val hasNotes = sectionsMap.isNotEmpty() && sectionsMap.values.any { sec ->
            sec.notesByChannel.values.any { it.isNotEmpty() }
        }

        val trackPatches = if (applyMode == AiApplyMode.SURGICAL_PATCH) {
            parseTrackPatches(root["trackPatches"] ?: root["tracks"], snapshot)
        } else {
            emptyList()
        }

        val tracks = when (applyMode) {
            AiApplyMode.REPLACE_FULL, AiApplyMode.COMPLETE_PRESERVE_USER_TRACKS -> {
                if (hasNotes || requireRhythmSections || root["tracks"] != null) {
                    val tracksByChannel = buildSanitizedTracks(root["tracks"], snapshot)
                    (9..16).map { ch -> tracksByChannel.getValue(ch) }
                } else {
                    emptyList()
                }
            }
            AiApplyMode.SURGICAL_PATCH, AiApplyMode.VOICES_ONLY -> emptyList()
        }

        when (applyMode) {
            AiApplyMode.REPLACE_FULL, AiApplyMode.COMPLETE_PRESERVE_USER_TRACKS -> {
                require(hasNotes) {
                    "A IA não gerou notas musicais válidas para as seções do estilo."
                }
            }
            AiApplyMode.SURGICAL_PATCH -> {
                val hasAnyDelta = hasNotes || trackPatches.isNotEmpty() || drumSetup.isNotEmpty() ||
                    masterDsp.hasAnySetting || bpmExplicitlyChanged || arrangerEngineExplicitlyChanged ||
                    timeSigExplicitlyChanged || sectionMeasuresOverrides.isNotEmpty() ||
                    quantizeActions.isNotEmpty() || channelActions.isNotEmpty() ||
                    targetActiveSection != null || livePerformance?.hasAnySetting == true
                require(hasAnyDelta) {
                    "A IA não retornou alterações válidas para aplicar ao ritmo atual."
                }
            }
            AiApplyMode.VOICES_ONLY -> {
                require(hasNotes || livePerformance?.hasAnySetting == true || masterDsp.hasAnySetting) {
                    "A IA não retornou configurações válidas de vozes, harmonia ou MultiVoice."
                }
            }
        }

        return GeneratedStylePlan(
            id = UUID.randomUUID().toString(),
            styleName = styleName,
            userPrompt = userPrompt.trim().take(400),
            summaryPt = summaryPt,
            bpm = bpm,
            bpmExplicitlyChanged = bpmExplicitlyChanged,
            timeSigNumerator = timeSigNum,
            timeSigDenominator = timeSigDen,
            timeSigExplicitlyChanged = timeSigExplicitlyChanged,
            sectionMeasuresOverrides = sectionMeasuresOverrides,
            soundOutputEngine = snapshot.soundOutputEngine,
            arrangerEngine = arrangerEngine,
            arrangerEngineExplicitlyChanged = arrangerEngineExplicitlyChanged,
            engineTuning = tuning,
            masterDsp = masterDsp,
            drumSetup = drumSetup,
            tracks = tracks,
            trackPatches = trackPatches,
            quantizeActions = quantizeActions,
            channelActions = channelActions,
            targetActiveSection = targetActiveSection,
            sections = sectionsMap,
            livePerformance = livePerformance,
            applyMode = applyMode,
            preservedUserChannels = preservedUserChannels,
            analyzedSoundFontCount = snapshot.analyzedFromDiskCount,
            referenceSongName = snapshot.referenceStyleMidi?.fileName ?: snapshot.referenceAudio?.fileName
        )
    }

    /**
     * Mescla a seleção de SoundFonts/timbres, mixagem, DSP Master e Editor de Bateria retornados
     * pela DeepSeek sobre a cópia 100% exata das notas/velocities/micro-timing de um arquivo .sty/.mid.
     * Se o músico tiver pedido alteração em alguma pista específica e a IA retornou 'sections',
     * apenas aquela pista/seção específica é substituída mantendo todo o restante 100% fiel ao arquivo!
     */
    fun parseCloneVoiceMappingAndMerge(
        rawJsonText: String,
        userPrompt: String,
        refProfile: ReferenceStyleMidiProfile,
        snapshot: AiAppMusicalSnapshot,
        allowLivePerformance: Boolean = AiStyleContextBuilder.promptExplicitlyRequestsLiveVoices(userPrompt)
    ): GeneratedStylePlan {
        val root = runCatching { parseTolerantJsonObject(rawJsonText) }.getOrNull()
            ?: return refProfile.toExactClonePlan(snapshot = snapshot, userPrompt = userPrompt)

        val aiStyleName = asString(root["styleName"]) ?: asString(root["name"])
        val aiSummary = asString(root["summaryPt"]) ?: asString(root["summary"])
        val explicitPromptBpm = extractExplicitBpmFromPrompt(userPrompt)
        val rawBpm = asDouble(root["bpm"])?.toFloat()
        val finalBpm = (explicitPromptBpm ?: rawBpm ?: refProfile.bpm).coerceIn(40f, 240f)

        val rawArranger = asString(root["arrangerEngine"])?.trim()?.takeIf {
            it.isNotBlank() && !it.equals("null", ignoreCase = true)
        }
        val finalEngine = parseArrangerEngine(rawArranger, userPrompt, snapshot.currentArrangerEngine)

        val engMap = asMap(root["engineSettings"])
        val tuning = AiEngineTuningSuggestion(
            korgCloseVoicing = asBoolean(engMap?.get("korgCloseVoicing")),
            korgBassToLowest = asBoolean(engMap?.get("korgBassToLowest")),
            korgOctaveBass = asBoolean(engMap?.get("korgOctaveBass")),
            korgWrapAroundKey = asInt(engMap?.get("korgWrapAroundKey"))?.coerceIn(0, 11),
            ketronRiffMode = asBoolean(engMap?.get("ketronRiffMode")),
            ketronBassToLowest = asBoolean(engMap?.get("ketronBassToLowest")),
            rolandBassInversion = asBoolean(engMap?.get("rolandBassInversion")),
            rolandCloseVoicing = asBoolean(engMap?.get("rolandCloseVoicing"))
        )

        val masterDsp = parseMasterDsp(asMap(root["masterDsp"]) ?: asMap(root["dsp"]), fillDefaults = true)
        val drumSetup = parseDrumSetup(root["drumSetup"] ?: root["drumEditor"])
        val livePerformance = if (allowLivePerformance) {
            parseLivePerformance(root["livePerformance"] ?: root["liveVoices"], snapshot)
        } else null

        val aiTracks = if (root["tracks"] != null) {
            val map = buildSanitizedTracks(root["tracks"], snapshot)
            (9..16).map { ch -> map.getValue(ch) }
        } else null

        val baseClone = refProfile.toExactClonePlan(
            snapshot = snapshot,
            userPrompt = userPrompt,
            overrideStyleName = aiStyleName,
            overrideSummaryPt = aiSummary,
            overrideTracks = aiTracks,
            overrideMasterDsp = masterDsp,
            overrideDrumSetup = drumSetup,
            overrideArrangerEngine = finalEngine,
            overrideEngineTuning = tuning,
            overrideBpm = finalBpm,
            overrideLivePerformance = livePerformance
        )

        // Se o músico pediu alguma edição pontual de pista sobre a cópia exata e a IA retornou 'sections',
        // mescla apenas as pistas retornadas preservando o restante da cópia exata intacto!
        val patchedSections = if (root["sections"] != null) {
            buildSanitizedSections(
                rawSectionsObj = root["sections"],
                timeSigNum = refProfile.timeSigNum,
                timeSigDen = refProfile.timeSigDen,
                referenceDynamicsByCh = collectReferenceDynamicsByChannel(snapshot)
            )
        } else emptyMap()

        val cloneQuantize = parseQuantizeActions(root["quantizeActions"] ?: root["quantize"])
        val cloneChannelActions = parseChannelActions(root["channelActions"] ?: root["trackActions"])
        val cloneMeasureOverrides = parseSectionMeasuresOverrides(root["sectionMeasures"])
        val cloneTargetSection = (asString(root["targetSection"]) ?: asString(root["activeSection"]))
            ?.let { parseStyleSectionKey(it) }

        val enrichedBase = baseClone.copy(
            quantizeActions = cloneQuantize,
            channelActions = cloneChannelActions,
            sectionMeasuresOverrides = cloneMeasureOverrides,
            targetActiveSection = cloneTargetSection
        )

        if (patchedSections.isEmpty()) return enrichedBase

        val mergedSections = LinkedHashMap<StyleSection, GeneratedSectionPlan>(enrichedBase.sections)
        for ((sec, patchSec) in patchedSections) {
            val existing = mergedSections[sec]
            if (existing == null) {
                mergedSections[sec] = patchSec
            } else {
                val mergedCh = LinkedHashMap<Int, List<GeneratedNoteEvent>>(existing.notesByChannel)
                mergedCh.putAll(patchSec.notesByChannel)
                mergedSections[sec] = existing.copy(
                    measures = maxOf(existing.measures, patchSec.measures),
                    notesByChannel = mergedCh
                )
            }
        }
        return enrichedBase.copy(sections = mergedSections)
    }

    /**
     * Interpreta a resposta da Fase 2 (Viradas, Break, Intro, Ending) e retorna as seções sanitizadas.
     */
    fun parseAdditionalSections(
        rawJsonText: String,
        timeSigNumerator: Int,
        timeSigDenominator: Int,
        snapshot: AiAppMusicalSnapshot? = null
    ): Map<StyleSection, GeneratedSectionPlan> {
        val root = parseTolerantJsonObject(rawJsonText)
        val rawSections = root["sections"] ?: root
        return buildSanitizedSections(
            rawSectionsObj = rawSections,
            timeSigNum = timeSigNumerator,
            timeSigDen = timeSigDenominator,
            referenceDynamicsByCh = snapshot?.let { collectReferenceDynamicsByChannel(it) }.orEmpty()
        )
    }

    /**
     * Aplica o plano sanitizado diretamente ao app:
     * - Se houver seções de ritmo: aplica Motor de Arranjos, BPM, 8 pistas, Editor de Bateria e seções.
     * - Aplica DSPs Master (Reverb, Chorus, DSP1 Variation).
     * - Se houver livePerformance: aplica Right 1, Right 2, Left, Right 3 (V4), MultiVoices,
     *   Efeitos de Harmonia e salva no Banco de Combinações / Combos Usuário quando solicitado!
     */
    fun applyToApp(
        plan: GeneratedStylePlan,
        startPlayback: Boolean = false,
        context: Context? = null
    ) {
        // 1. Aplica DSPs Master (somente os campos não-nulos presentes no plano)
        if (plan.masterDsp.hasAnySetting) {
            applyMasterDsp(plan.masterDsp, plan.soundOutputEngine)
        }

        // 2. Aplica ritmo conforme o modo seguro (Substituição Completa, Completar Preservando Pistas, ou Patch Cirúrgico)
        when (plan.applyMode) {
            AiApplyMode.REPLACE_FULL -> {
                if (plan.hasRhythmSections) {
                    applyFullReplacementStyle(plan)
                }
            }
            AiApplyMode.COMPLETE_PRESERVE_USER_TRACKS -> {
                if (plan.hasRhythmSections) {
                    applyCompletePreservingUserTracks(plan)
                }
            }
            AiApplyMode.SURGICAL_PATCH -> {
                applySurgicalPatch(plan)
            }
            AiApplyMode.VOICES_ONLY -> Unit
        }

        // 2b. Aplica overrides de compassos por seção, ações de canal (mute/limpar/transpor/velocity/humanize),
        // quantização de canais específicos ou de todos os canais, e seleção de seção ativa!
        if (plan.sectionMeasuresOverrides.isNotEmpty()) {
            plan.sectionMeasuresOverrides.forEach { (sec, m) ->
                MidiRhythmState.sectionMeasures[sec] = m.coerceIn(1, 8)
            }
        }
        if (plan.channelActions.isNotEmpty()) {
            applyChannelActions(plan.channelActions)
        }
        if (plan.quantizeActions.isNotEmpty()) {
            applyQuantizeActions(plan.quantizeActions)
        }
        plan.targetActiveSection?.let { sec ->
            MidiRhythmState.currentSection = sec
            MidiRhythmState.currentTick = 0
            MidiRhythmState.uiTick = 0
            reapplyActiveSectionVoicesAndDrums()
        }

        // 3. Aplica Vozes Ao Vivo (Right 1/2/3, Left), MultiVoices e Harmonia SOMENTE se explicitamente presentes no plano!
        plan.livePerformance?.let { live ->
            if (live.hasAnySetting) {
                applyLivePerformance(live, plan, context)
            }
        }

        if (startPlayback && (plan.hasRhythmSections || plan.applyMode == AiApplyMode.SURGICAL_PATCH)) {
            MidiRhythmState.isPaused = false
            MidiRhythmState.isPlaying = true
            MidiRhythmState.syncPlaybackEngine()
        }
    }

    private fun applyEngineTuning(tuning: AiEngineTuningSuggestion) {
        tuning.korgCloseVoicing?.let { MidiState.korgCloseVoicingEnabled = it }
        tuning.korgBassToLowest?.let { MidiState.korgBassToLowest = it }
        tuning.korgOctaveBass?.let { MidiState.korgOctaveBassEnabled = it }
        tuning.korgWrapAroundKey?.let { MidiState.korgWrapAroundKey = it.coerceIn(0, 11) }
        tuning.ketronRiffMode?.let { MidiState.ketronRiffModeEnabled = it }
        tuning.ketronBassToLowest?.let { MidiState.ketronBassToLowest = it }
        tuning.rolandBassInversion?.let { MidiState.rolandBassInversionEnabled = it }
        tuning.rolandCloseVoicing?.let { MidiState.rolandCloseVoicingEnabled = it }
    }

    private fun applyFullReplacementStyle(plan: GeneratedStylePlan) {
        MidiRhythmState.isRecording = false
        if (MidiRhythmState.isPlaying) {
            MidiRhythmState.isPlaying = false
            MidiRhythmState.syncPlaybackEngine()
        }
        MidiState.stopMainArrangerEngine?.invoke()
        // Limpa qualquer estilo .sty externo antigo para que regras CASM/Ctb2 antigas nunca bloqueiem a transposição do estilo criado pela IA
        MidiRhythmState.currentStyle = null

        MidiState.activeArrangerEngine = plan.arrangerEngine
        applyEngineTuning(plan.engineTuning)

        MidiRhythmState.bpm = plan.bpm
        MidiRhythmState.resetLastVoiceAppliedKey()

        val trackPlansByCh = plan.tracks.associateBy { it.channel }
        val baseSourceChord = Chord(0, ChordType.Major7)

        for (sec in StyleSection.values()) {
            val secPlan = plan.sections[sec]
            val measures = secPlan?.measures ?: MidiRhythmState.defaultMeasuresForSection(sec)
            MidiRhythmState.sectionMeasures[sec] = measures
            MidiRhythmState.sectionTimeSigNumerator[sec] = plan.timeSigNumerator
            MidiRhythmState.sectionTimeSigDenominator[sec] = plan.timeSigDenominator

            val newTracks = (9..16).map { ch ->
                val tp = trackPlansByCh[ch] ?: defaultTrackPlan(ch)
                buildTrackFromPlan(
                    tp = tp,
                    plan = plan,
                    baseSourceChord = baseSourceChord,
                    secNotes = secPlan?.notesByChannel?.get(ch).orEmpty()
                )
            }
            MidiRhythmState.sectionTracks[sec] = newTracks
        }

        val initialSection = if (plan.sections.containsKey(StyleSection.MAIN_A)) {
            StyleSection.MAIN_A
        } else {
            plan.sections.keys.firstOrNull() ?: StyleSection.MAIN_A
        }
        MidiRhythmState.currentSection = initialSection
        MidiRhythmState.currentTick = 0
        MidiRhythmState.uiTick = 0
        MidiRhythmState.detectedChord = Chord(0, ChordType.Major, 0)
        reapplyActiveSectionVoicesAndDrums()
    }

    private fun applyCompletePreservingUserTracks(plan: GeneratedStylePlan) {
        MidiRhythmState.isRecording = false
        if (MidiRhythmState.isPlaying) {
            MidiRhythmState.isPlaying = false
            MidiRhythmState.syncPlaybackEngine()
        }
        MidiState.stopMainArrangerEngine?.invoke()
        // Limpa qualquer estilo .sty externo antigo para que regras CASM/Ctb2 antigas nunca impeçam as tracks completadas pela IA de transpor!
        MidiRhythmState.currentStyle = null

        if (plan.arrangerEngineExplicitlyChanged) {
            MidiState.activeArrangerEngine = plan.arrangerEngine
        }
        applyEngineTuning(plan.engineTuning)
        if (plan.bpmExplicitlyChanged) {
            MidiRhythmState.bpm = plan.bpm
        }
        MidiRhythmState.resetLastVoiceAppliedKey()

        val trackPlansByCh = plan.tracks.associateBy { it.channel }
        val baseSourceChord = Chord(0, ChordType.Major7)
        val preservedChannels = plan.preservedUserChannels

        // Encontra um template de voz gravada pelo usuário para cada canal preservado
        val userVoiceTemplates = HashMap<Int, RhythmTrack>()
        for (ch in preservedChannels) {
            val found = MidiRhythmState.sectionTracks.values.flatten()
                .firstOrNull { it.channel == ch && it.notes.isNotEmpty() }
            if (found != null) userVoiceTemplates[ch] = found
        }

        for (sec in StyleSection.values()) {
            val existingByCh = MidiRhythmState.sectionTracks[sec].orEmpty().associateBy { it.channel }
            val secPlan = plan.sections[sec]
            val existingMeasures = MidiRhythmState.sectionMeasures[sec] ?: MidiRhythmState.defaultMeasuresForSection(sec)
            val sectionHasUserNotes = preservedChannels.any { ch -> existingByCh[ch]?.notes?.isNotEmpty() == true }

            val finalMeasures = when {
                sectionHasUserNotes -> maxOf(existingMeasures, secPlan?.measures ?: existingMeasures)
                secPlan != null -> secPlan.measures
                else -> existingMeasures
            }
            MidiRhythmState.sectionMeasures[sec] = finalMeasures
            if (!sectionHasUserNotes) {
                MidiRhythmState.sectionTimeSigNumerator[sec] = plan.timeSigNumerator
                MidiRhythmState.sectionTimeSigDenominator[sec] = plan.timeSigDenominator
            }

            val mergedTracks = (9..16).map { ch ->
                val existingTrack = existingByCh[ch]
                if (ch in preservedChannels && existingTrack != null && existingTrack.notes.isNotEmpty()) {
                    // PRESERVA 100% intacta a gravação manual do músico!
                    existingTrack
                } else if (ch in preservedChannels && userVoiceTemplates[ch] != null) {
                    // Em variações/viradas ainda vazias de um canal que o músico gravou em outra seção,
                    // reaproveita o timbre/mixagem do músico e insere as notas complementares da IA
                    val tmpl = userVoiceTemplates.getValue(ch)
                    val secNotes = secPlan?.notesByChannel?.get(ch).orEmpty()
                    val isDrumCh = tmpl.isDrumTrack || ch == 9 || ch == 10
                    val safeNtr = if (isDrumCh) 1 else 0
                    val safeNtt = when {
                        isDrumCh -> 0
                        ch == 11 -> 3
                        tmpl.ntt in 1..9 -> tmpl.ntt
                        ch == 13 || ch == 15 || ch == 16 -> 1
                        else -> 2
                    }
                    RhythmTrack(
                        name = tmpl.name,
                        channel = ch,
                        defaultBankMsb = tmpl.bankMsb,
                        defaultBankLsb = tmpl.bankLsb,
                        defaultProgram = tmpl.program,
                        defaultIsDrumTrack = isDrumCh
                    ).apply {
                        volume = tmpl.volume
                        pan = tmpl.pan
                        reverb = tmpl.reverb
                        chorus = tmpl.chorus
                        dsp = tmpl.dsp
                        isMuted = tmpl.isMuted
                        ntr = safeNtr
                        ntt = safeNtt
                        highKey = if (isDrumCh) 0 else tmpl.highKey.coerceIn(0, 11)
                        sourceRoot = tmpl.sourceRoot ?: baseSourceChord
                        soundFontVoice = tmpl.soundFontVoice
                        roundRobinEnabled = tmpl.roundRobinEnabled
                        drumParams.putAll(tmpl.drumParams)
                        notes = toRecordedNotes(secNotes)
                    }
                } else {
                    val tp = trackPlansByCh[ch] ?: defaultTrackPlan(ch)
                    buildTrackFromPlan(
                        tp = tp,
                        plan = plan,
                        baseSourceChord = baseSourceChord,
                        secNotes = secPlan?.notesByChannel?.get(ch).orEmpty()
                    )
                }
            }
            MidiRhythmState.sectionTracks[sec] = mergedTracks
        }

        MidiRhythmState.currentTick = 0
        MidiRhythmState.uiTick = 0
        reapplyActiveSectionVoicesAndDrums()
    }

    private fun applySurgicalPatch(plan: GeneratedStylePlan) {
        if (plan.bpmExplicitlyChanged) {
            MidiRhythmState.bpm = plan.bpm
        }
        if (plan.timeSigExplicitlyChanged) {
            for (sec in StyleSection.values()) {
                MidiRhythmState.sectionTimeSigNumerator[sec] = plan.timeSigNumerator
                MidiRhythmState.sectionTimeSigDenominator[sec] = plan.timeSigDenominator
            }
        }
        if (plan.arrangerEngineExplicitlyChanged) {
            MidiState.activeArrangerEngine = plan.arrangerEngine
        }
        applyEngineTuning(plan.engineTuning)

        // 1. Aplica trackPatches (troca de timbre, volume, pan, reverb, chorus, dsp) apenas nos canais citados
        if (plan.trackPatches.isNotEmpty()) {
            val patchesByCh = plan.trackPatches.associateBy { it.channel }
            for (secTracks in MidiRhythmState.sectionTracks.values) {
                for (track in secTracks) {
                    val patch = patchesByCh[track.channel] ?: continue
                    patch.volume?.let { track.volume = it.coerceIn(0, 127) }
                    patch.pan?.let { track.pan = it.coerceIn(0, 127) }
                    patch.reverb?.let { track.reverb = it.coerceIn(0, 100) }
                    patch.chorus?.let { track.chorus = it.coerceIn(0, 100) }
                    patch.dsp?.let { track.dsp = it.coerceIn(0, 100) }
                    if (patch.changeVoice) {
                        if (plan.soundOutputEngine != SoundOutputEngine.YAMAHA_HARDWARE && patch.soundFontVoice != null) {
                            track.soundFontVoice = patch.soundFontVoice
                        } else if (patch.yamahaVoice != null) {
                            track.soundFontVoice = null
                            track.bankMsb = patch.yamahaVoice.msb.coerceIn(0, 127)
                            track.bankLsb = patch.yamahaVoice.lsb.coerceIn(0, 127)
                            track.program = patch.yamahaVoice.pc.coerceIn(0, 127)
                        }
                    }
                }
            }
        }

        // 2. Aplica drumSetup (merge cirúrgico apenas nas peças de bateria ajustadas)
        if (plan.drumSetup.isNotEmpty()) {
            for (secTracks in MidiRhythmState.sectionTracks.values) {
                for (track in secTracks) {
                    val keyTunings = plan.drumSetup[track.channel].orEmpty()
                    if (keyTunings.isEmpty()) continue
                    keyTunings.forEach { dk ->
                        track.drumParams[dk.note] = DrumKeyParams(
                            pitchCoarse = dk.pitchCoarse,
                            pitchFine = dk.pitchFine,
                            level = dk.level,
                            pan = dk.pan,
                            reverb = dk.reverb,
                            chorus = dk.chorus
                        )
                    }
                }
            }
        }

        // 3. Aplica padrões de notas SOMENTE nas seções e canais explicitamente retornados no patch!
        for ((sec, secPlan) in plan.sections) {
            val secTracks = MidiRhythmState.sectionTracks[sec] ?: continue
            val currentMeasures = MidiRhythmState.sectionMeasures[sec] ?: MidiRhythmState.defaultMeasuresForSection(sec)
            if (secPlan.measures > currentMeasures) {
                MidiRhythmState.sectionMeasures[sec] = secPlan.measures
            }
            for ((ch, noteEvents) in secPlan.notesByChannel) {
                val track = secTracks.firstOrNull { it.channel == ch } ?: continue
                if (!track.isDrumTrack && ch in 11..16) {
                    if (track.ntr == 1) track.ntr = 0
                    if (track.ntt == 0) {
                        track.ntt = when (ch) {
                            11 -> 3
                            13, 15, 16 -> 1
                            else -> 2
                        }
                    }
                    if (track.sourceRoot == null) {
                        track.sourceRoot = Chord(0, ChordType.Major7)
                    }
                }
                track.notes = toRecordedNotes(noteEvents)
            }
        }

        MidiRhythmState.resetLastVoiceAppliedKey()
        reapplyActiveSectionVoicesAndDrums()
    }

    private fun buildTrackFromPlan(
        tp: GeneratedTrackPlan,
        plan: GeneratedStylePlan,
        baseSourceChord: Chord,
        secNotes: List<GeneratedNoteEvent>
    ): RhythmTrack {
        val safeIsDrum = tp.isDrum || tp.channel == 9 || tp.channel == 10
        val safeNtr = if (safeIsDrum) 1 else 0
        val safeNtt = when {
            safeIsDrum -> 0
            tp.channel == 11 -> 3
            tp.ntt in 1..9 -> tp.ntt
            tp.channel == 13 || tp.channel == 15 || tp.channel == 16 -> 1
            else -> 2
        }
        val track = RhythmTrack(
            name = tp.roleName,
            channel = tp.channel,
            defaultBankMsb = tp.yamahaVoice.msb,
            defaultBankLsb = tp.yamahaVoice.lsb,
            defaultProgram = tp.yamahaVoice.pc,
            defaultIsDrumTrack = safeIsDrum
        ).apply {
            volume = tp.volume
            pan = tp.pan
            reverb = tp.reverb
            chorus = tp.chorus
            dsp = tp.dsp
            isMuted = false
            ntr = safeNtr
            ntt = safeNtt
            highKey = if (safeIsDrum) 0 else tp.highKey.coerceIn(0, 11)
            sourceRoot = baseSourceChord
            soundFontVoice = if (plan.soundOutputEngine == SoundOutputEngine.YAMAHA_HARDWARE) {
                null
            } else {
                tp.soundFontVoice
            }
            roundRobinEnabled = safeIsDrum
        }

        if (tp.isDrum) {
            val keyTunings = plan.drumSetup[tp.channel].orEmpty()
            if (keyTunings.isNotEmpty()) {
                track.drumParams.clear()
                keyTunings.forEach { dk ->
                    track.drumParams[dk.note] = DrumKeyParams(
                        pitchCoarse = dk.pitchCoarse,
                        pitchFine = dk.pitchFine,
                        level = dk.level,
                        pan = dk.pan,
                        reverb = dk.reverb,
                        chorus = dk.chorus
                    )
                }
            }
        }

        if (secNotes.isNotEmpty()) {
            track.notes = toRecordedNotes(secNotes)
        }
        return track
    }

    private fun toRecordedNotes(events: List<GeneratedNoteEvent>): List<RecordedNote> =
        events.mapIndexed { idx, ev ->
            RecordedNote(
                tick = ev.tick,
                note = ev.note,
                velocity = ev.velocity,
                durationTicks = ev.durationTicks,
                originalTick = ev.tick,
                rawOnTick = ev.tick,
                rawDurationTicks = ev.durationTicks,
                recordSequenceId = (idx + 1).toLong(),
                takeId = 1,
                isQuantized = true
            )
        }

    private fun reapplyActiveSectionVoicesAndDrums() {
        MidiRhythmState.tracks.forEach { track ->
            MidiRhythmState.applyTrackVoice(track, force = true)
            if (track.isDrumTrack && track.drumParams.isNotEmpty()) {
                MidiRhythmState.applyDrumTuningToChannel(track.channel - 1, track.drumParams)
            }
        }
    }

    private fun applyLivePerformance(
        live: AiLivePerformancePlan,
        plan: GeneratedStylePlan,
        context: Context?
    ) {
        // 1. Se a IA escolheu um MultiVoice oficial como base, aplica primeiro
        if (live.presetMultiVoiceId != null) {
            val builtIn = MultiVoicePresetBank.allBuiltInPresets.firstOrNull { it.id == live.presetMultiVoiceId }
            if (builtIn != null) {
                MultiVoicePresetBank.applyPreset(builtIn)
            }
        }

        // 2. Ponto de Split (se solicitado)
        live.splitPoint?.let { sp ->
            MidiState.splitPoint = sp.coerceIn(36, 84)
        }

        // 3. Configura cada slot ao vivo (1=Right 1, 2=Right 2, 3=Left, 4=Right 3/V4)
        for (vp in live.voices) {
            val chIdx = slotToLiveChannelIndex(vp.slot)
            val chState = VoiceEngine.channels.getOrNull(chIdx) ?: continue

            val effectiveMode = if (!vp.enabled) MultiVoiceLayerMode.OFF else vp.layerMode
            MultiVoicePresetBank.setLayerMode(vp.slot, effectiveMode)

            chState.isEnabled = vp.enabled && effectiveMode != MultiVoiceLayerMode.OFF
            chState.volume = vp.volume.coerceIn(0, 127)
            chState.pan = vp.pan.coerceIn(0, 127)
            chState.reverb = vp.reverb.coerceIn(0, 127)
            chState.chorus = vp.chorus.coerceIn(0, 127)
            chState.dsp = vp.dsp.coerceIn(0, 127)
            chState.octaveShift = vp.octaveShift.coerceIn(-2, 2)

            val useSf = vp.soundFontVoice != null &&
                plan.soundOutputEngine != SoundOutputEngine.YAMAHA_HARDWARE

            if (chState.isEnabled) {
                if (useSf) {
                    MultiVoicePresetBank.bindSoundFontToLayer(vp.slot, vp.soundFontVoice)
                } else {
                    MultiVoicePresetBank.bindSoundFontToLayer(vp.slot, null)
                    chState.isSoundFontMode = false
                    chState.soundFontVoice = null
                    chState.msb = vp.yamahaVoice.msb.coerceIn(0, 127)
                    chState.lsb = vp.yamahaVoice.lsb.coerceIn(0, 127)
                    chState.pc = vp.yamahaVoice.pc.coerceIn(0, 127)
                    chState.voiceName = vp.yamahaVoice.name
                    chState.sendVoiceConfigToDevice()
                }
            }
        }

        // 4. Aplica Efeitos de Harmonia da Mão Direita
        live.harmony?.let { h ->
            MidiState.rightHandEffectMode = h.effectMode
            MidiState.enableCloseHarmony = h.closeHarmony
            MidiState.enableWideHarmony = h.wideHarmony
            MidiState.enableVocalHarmony3 = h.vocalHarmony3
            MidiState.harmonyVolumePercent = h.harmonyVolumePercent.coerceIn(20, 100)
            MidiState.rightHandStrumDelayMs = h.strumDelayMs.coerceIn(12, 25)
            MidiState.rightHandEchoSubdivision = when (h.echoSubdivision) {
                4, 8, 12, 16 -> h.echoSubdivision
                else -> 8
            }
        }

        // 5. Salva no Banco de Combinações de Vozes / Combos Usuário (MultiVoices) e/ou Registration Bank
        live.bankSave?.let { saveReq ->
            val comboName = saveReq.saveCustomMultiVoiceName?.trim()
            if (!comboName.isNullOrBlank()) {
                MultiVoicePresetBank.saveCurrentLayersAsCustomCombination(comboName.take(36))
            }
            if (saveReq.registrationBankIndex != null && context != null) {
                val bankIdx = saveReq.registrationBankIndex.coerceIn(0, 3)
                val slotIdx = (saveReq.registrationSlotIndex ?: 0).coerceIn(0, 7)
                val regLabel = (saveReq.registrationName ?: comboName ?: plan.styleName).take(32)
                runCatching {
                    UserPresetBankManager.saveToBankSlot(
                        context = context,
                        bankIndex = bankIdx,
                        slotIndex = slotIdx,
                        customName = regLabel,
                        linkedStyleName = if (plan.hasRhythmSections) plan.styleName else null,
                        bpm = if (plan.hasRhythmSections) plan.bpm else MidiRhythmState.bpm
                    )
                }
            }
        }
    }

    private fun slotToLiveChannelIndex(slot: Int): Int = when (slot) {
        1 -> VoiceEngine.CH_RIGHT1
        2 -> VoiceEngine.CH_RIGHT2
        3 -> VoiceEngine.CH_LEFT
        else -> VoiceEngine.CH_RIGHT3
    }

    private fun applyMasterDsp(
        masterDsp: AiMasterDspPlan,
        outputEngine: SoundOutputEngine
    ) {
        val reverb = masterDsp.reverbType?.takeIf { it.isNotBlank() }?.let {
            matchDspType(it, ReverbTypes, ReverbTypes[1])
        }
        val chorus = masterDsp.chorusType?.takeIf { it.isNotBlank() }?.let {
            matchDspType(it, ChorusTypes, ChorusTypes[1])
        }
        val dsp1 = masterDsp.dsp1Type?.takeIf { it.isNotBlank() }?.let {
            matchDspType(it, Dsp1Types, Dsp1Types[0])
        }

        runCatching {
            if (reverb != null) {
                MidiState.soundFontSynth.setReverbType(reverb.name, reverb.msb.toInt(), reverb.lsb.toInt())
            }
            if (chorus != null) {
                MidiState.soundFontSynth.setChorusType(chorus.name, chorus.msb.toInt(), chorus.lsb.toInt())
            }
        }

        if (outputEngine != SoundOutputEngine.SOUNDFONT_INTERNAL) {
            runCatching {
                if (reverb != null) {
                    MidiDispatcher.sendSysEx(
                        byteArrayOf(0xF0.toByte(), 0x43, 0x10, 0x4C, 0x02, 0x01, 0x00, reverb.msb, reverb.lsb, 0xF7.toByte())
                    )
                }
                if (chorus != null) {
                    MidiDispatcher.sendSysEx(
                        byteArrayOf(0xF0.toByte(), 0x43, 0x10, 0x4C, 0x02, 0x01, 0x20, chorus.msb, chorus.lsb, 0xF7.toByte())
                    )
                }
                if (dsp1 != null) {
                    MidiDispatcher.sendSysEx(
                        byteArrayOf(0xF0.toByte(), 0x43, 0x10, 0x4C, 0x02, 0x01, 0x40, dsp1.msb, dsp1.lsb, 0xF7.toByte())
                    )
                }
            }
        }
    }

    // --- Parser JSON Tolerante & Reparador de JSON Truncado ---

    internal fun parseTolerantJsonObject(rawJsonText: String): Map<String, Any?> {
        val extracted = extractJsonObject(rawJsonText)
        require(extracted.isNotBlank()) { "A resposta da IA veio vazia." }
        require(extracted.toByteArray(Charsets.UTF_8).size <= MAX_JSON_BYTES) {
            "Resposta da IA excedeu o limite seguro de tamanho."
        }

        val candidates = listOf(extracted, repairTruncatedJson(extracted))
        var lastError: Throwable? = null
        for (candidate in candidates) {
            if (candidate.isBlank()) continue
            val parsed = runCatching {
                val buffer = Buffer().writeUtf8(candidate)
                val reader = JsonReader.of(buffer).apply { isLenient = true }
                anyAdapter.fromJson(reader)
            }.onFailure { lastError = it }.getOrNull()
            val asObj = asMap(parsed)
            if (asObj != null && asObj.isNotEmpty()) {
                return asObj
            }
        }
        throw IllegalArgumentException(
            "Não foi possível ler o JSON retornado pela IA (${lastError?.message ?: "formato inesperado"}).",
            lastError
        )
    }

    internal fun extractJsonObject(raw: String): String {
        val trimmed = raw.trim()
        val unfenced = if (trimmed.contains("```")) {
            val fenceRegex = Regex("```(?:json|JSON)?\\s*([\\s\\S]*?)```")
            fenceRegex.find(trimmed)?.groupValues?.getOrNull(1)?.trim()
                ?: trimmed.removePrefix("```json")
                    .removePrefix("```JSON")
                    .removePrefix("```")
                    .removeSuffix("```")
                    .trim()
        } else {
            trimmed
        }
        val firstBrace = unfenced.indexOf('{')
        if (firstBrace < 0) return unfenced

        var depth = 0
        var inString = false
        var escaped = false
        for (i in firstBrace until unfenced.length) {
            val c = unfenced[i]
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        return unfenced.substring(firstBrace, i + 1)
                    }
                }
            }
        }
        return unfenced.substring(firstBrace)
    }

    internal fun repairTruncatedJson(input: String): String {
        val firstBrace = input.indexOf('{')
        if (firstBrace < 0) return ""
        var s = input.substring(firstBrace)
            .replace(Regex(",\\s*([}\\]])"), "$1")
            .trim()

        val stack = ArrayList<Char>()
        var inString = false
        var escaped = false
        var lastCleanCut = -1

        for (i in s.indices) {
            val c = s[i]
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> stack.add('}')
                '[' -> stack.add(']')
                '}', ']' -> {
                    if (stack.isNotEmpty() && stack.last() == c) {
                        stack.removeAt(stack.lastIndex)
                        lastCleanCut = i
                    }
                }
                ',' -> lastCleanCut = i - 1
            }
        }

        if (!inString && stack.isEmpty()) {
            return s.replace(Regex(",\\s*([}\\]])"), "$1")
        }

        if (inString || s.endsWith(":") || s.endsWith(",") || s.endsWith("-") || s.endsWith(".")) {
            val cutAt = if (lastCleanCut > 0) lastCleanCut + 1 else s.length
            s = s.substring(0, cutAt).trimEnd()
        }

        var prevLen = -1
        while (s.isNotEmpty() && s.length != prevLen) {
            prevLen = s.length
            s = s.trimEnd()
            if (s.endsWith(",")) {
                s = s.dropLast(1).trimEnd()
            }
            val danglingProp = Regex(",?\\s*\"[^\"]*\"\\s*:\\s*$")
            s = s.replace(danglingProp, "").trimEnd()
            val trailingPartialArr = Regex(",?\\s*\\[\\s*[0-9.,\\s-]*$")
            if (trailingPartialArr.containsMatchIn(s)) {
                s = s.replace(trailingPartialArr, "").trimEnd()
            }
        }

        val finalStack = ArrayList<Char>()
        inString = false
        escaped = false
        for (c in s) {
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> finalStack.add('}')
                '[' -> finalStack.add(']')
                '}', ']' -> if (finalStack.isNotEmpty() && finalStack.last() == c) {
                    finalStack.removeAt(finalStack.lastIndex)
                }
            }
        }
        if (inString) {
            s += "\""
        }
        val sb = StringBuilder(s)
        for (i in finalStack.lastIndex downTo 0) {
            sb.append(finalStack[i])
        }
        return sb.toString().replace(Regex(",\\s*([}\\]])"), "$1")
    }

    // --- Parsers de Live Performance (Right 1/2/3, Left, Harmonia, MultiVoice, Banco de Combinações) ---

    private fun parseLivePerformance(
        raw: Any?,
        snapshot: AiAppMusicalSnapshot
    ): AiLivePerformancePlan? {
        val map = asMap(raw) ?: return null
        val sfById = snapshot.soundFontVoices.associateBy { it.id }

        val reqPresetId = asInt(map["presetMultiVoiceId"])
        val reqPresetName = asString(map["presetMultiVoiceName"])?.trim()
        val matchedBuiltIn = when {
            reqPresetId != null -> MultiVoicePresetBank.allBuiltInPresets.firstOrNull { it.id == reqPresetId }
            !reqPresetName.isNullOrBlank() -> MultiVoicePresetBank.allBuiltInPresets.firstOrNull {
                it.name.equals(reqPresetName, ignoreCase = true) || it.name.contains(reqPresetName, ignoreCase = true)
            }
            else -> null
        }

        val splitPoint = asInt(map["splitPoint"])?.coerceIn(36, 84)
        val parsedVoices = parseLiveVoiceSlots(map["voices"], sfById, snapshot)
        val harmony = parseHarmonyPlan(asMap(map["harmony"]) ?: asMap(map["harmonyEffect"]))
        val bankSave = parseBankSaveRequest(asMap(map["bankSave"]) ?: asMap(map["combinationBank"]))

        val plan = AiLivePerformancePlan(
            presetMultiVoiceId = matchedBuiltIn?.id,
            presetMultiVoiceName = matchedBuiltIn?.name,
            splitPoint = splitPoint,
            voices = parsedVoices,
            harmony = harmony,
            bankSave = bankSave
        )
        return plan.takeIf { it.hasAnySetting }
    }

    private fun parseLiveVoiceSlots(
        rawVoices: Any?,
        sfById: Map<String, SoundFontVoice>,
        snapshot: AiAppMusicalSnapshot
    ): List<AiLiveVoiceSlotPlan> {
        val items = ArrayList<Pair<Int, Map<String, Any?>>>()
        val list = asList(rawVoices)
        if (list != null) {
            for (el in list) {
                val m = asMap(el) ?: continue
                val slot = parseLiveSlotNumber(m["slot"] ?: m["part"] ?: m["name"]) ?: continue
                items.add(slot to m)
            }
        } else {
            val map = asMap(rawVoices)
            if (map != null) {
                for ((k, v) in map) {
                    val m = asMap(v) ?: continue
                    val slot = parseLiveSlotNumber(m["slot"] ?: k) ?: continue
                    items.add(slot to m)
                }
            }
        }
        if (items.isEmpty()) return emptyList()

        val bySlot = LinkedHashMap<Int, AiLiveVoiceSlotPlan>()
        for ((slot, m) in items) {
            val enabled = asBoolean(m["enabled"]) ?: (asInt(m["layerMode"]) != 0)
            val defaultMode = when (slot) {
                3 -> MultiVoiceLayerMode.LEFT_LOWER
                else -> MultiVoiceLayerMode.NORMAL_UPPER
            }
            val layerMode = parseMultiVoiceLayerMode(m["layerMode"] ?: m["mode"], enabled, defaultMode)
            val soundSource = asString(m["soundSource"])
            val wantsSf = when (snapshot.soundOutputEngine) {
                SoundOutputEngine.SOUNDFONT_INTERNAL -> true
                SoundOutputEngine.YAMAHA_HARDWARE -> false
                SoundOutputEngine.HYBRID_BOTH -> !soundSource.equals("YAMAHA", ignoreCase = true)
            }
            val sfVoice = if (enabled && wantsSf) {
                resolveMelodicSoundFontForLiveSlot(slot, m, sfById, snapshot.soundFontVoices)
            } else {
                null
            }
            val yamahaVoice = resolveYamahaVoiceForLiveSlot(slot, m, snapshot)
            bySlot[slot] = AiLiveVoiceSlotPlan(
                slot = slot,
                enabled = enabled && layerMode != MultiVoiceLayerMode.OFF,
                layerMode = if (enabled) layerMode else MultiVoiceLayerMode.OFF,
                soundFontVoice = sfVoice,
                yamahaVoice = yamahaVoice,
                volume = (asInt(m["volume"]) ?: if (slot == 1) 110 else 92).coerceIn(0, 127),
                pan = (asInt(m["pan"]) ?: 64).coerceIn(0, 127),
                reverb = (asInt(m["reverb"]) ?: 36).coerceIn(0, 127),
                chorus = (asInt(m["chorus"]) ?: 0).coerceIn(0, 127),
                dsp = (asInt(m["dsp"]) ?: 0).coerceIn(0, 127),
                octaveShift = (asInt(m["octaveShift"]) ?: asInt(m["octave"]) ?: 0).coerceIn(-2, 2)
            )
        }
        return bySlot.values.sortedBy { it.slot }
    }

    private fun parseLiveSlotNumber(raw: Any?): Int? {
        asInt(raw)?.let { if (it in 1..4) return it }
        val s = asString(raw)?.trim()?.lowercase().orEmpty()
        return when {
            s.contains("right1") || s.contains("right 1") || s == "r1" || s == "v1" -> 1
            s.contains("right2") || s.contains("right 2") || s == "r2" || s == "v2" -> 2
            s.contains("left") || s == "l1" || s == "v3" -> 3
            s.contains("right3") || s.contains("right 3") || s == "r3" || s == "v4" -> 4
            else -> null
        }
    }

    private fun parseMultiVoiceLayerMode(
        raw: Any?,
        enabled: Boolean,
        fallback: MultiVoiceLayerMode
    ): MultiVoiceLayerMode {
        if (!enabled) return MultiVoiceLayerMode.OFF
        asInt(raw)?.let { id ->
            return when (id) {
                0 -> MultiVoiceLayerMode.OFF
                1 -> MultiVoiceLayerMode.NORMAL_UPPER
                2 -> MultiVoiceLayerMode.HARMONY_DUET
                3 -> MultiVoiceLayerMode.LEFT_LOWER
                4 -> MultiVoiceLayerMode.BASS_SPLIT
                else -> fallback
            }
        }
        val s = asString(raw)?.trim()?.uppercase().orEmpty()
        return when {
            s.contains("OFF") -> MultiVoiceLayerMode.OFF
            s.contains("HARM") || s.contains("DUET") -> MultiVoiceLayerMode.HARMONY_DUET
            s.contains("BASS") || s.contains("SPLIT") -> MultiVoiceLayerMode.BASS_SPLIT
            s.contains("LEFT") || s.contains("LOWER") -> MultiVoiceLayerMode.LEFT_LOWER
            s.contains("UPPER") || s.contains("RIGHT") || s.contains("NORMAL") -> MultiVoiceLayerMode.NORMAL_UPPER
            else -> fallback
        }
    }

    private fun parseHarmonyPlan(map: Map<String, Any?>?): AiHarmonyPlan? {
        if (map == null || map.isEmpty()) return null
        val modeStr = (asString(map["effectMode"]) ?: asString(map["mode"]) ?: "OFF").trim().uppercase()
        val effectMode = when {
            modeStr.contains("DUET") -> RightHandHarmonyEffectMode.DUET
            modeStr.contains("TRIO") -> RightHandHarmonyEffectMode.TRIO
            modeStr.contains("BLOCK") || modeStr.contains("4WAY") -> RightHandHarmonyEffectMode.BLOCK_4WAY
            modeStr.contains("OCTAVE") || modeStr.contains("OITAVA") -> RightHandHarmonyEffectMode.OCTAVE
            modeStr.contains("STRUM") -> RightHandHarmonyEffectMode.STRUM_RH
            modeStr.contains("ECHO") || modeStr.contains("REPEAT") -> RightHandHarmonyEffectMode.ECHO_REPEAT
            modeStr.contains("TRILL") -> RightHandHarmonyEffectMode.TRILL
            else -> RightHandHarmonyEffectMode.values().firstOrNull { it.name.equals(modeStr, ignoreCase = true) }
                ?: RightHandHarmonyEffectMode.OFF
        }
        val closeH = asBoolean(map["closeHarmony"]) ?: (effectMode == RightHandHarmonyEffectMode.DUET || effectMode == RightHandHarmonyEffectMode.TRIO)
        val wideH = asBoolean(map["wideHarmony"]) ?: false
        val vocalH3 = asBoolean(map["vocalHarmony3"]) ?: false
        val volPct = (asInt(map["harmonyVolumePercent"]) ?: asInt(map["volumePercent"]) ?: 75).coerceIn(20, 100)
        val strumMs = (asInt(map["strumDelayMs"]) ?: 18).coerceIn(12, 25)
        val echoSub = when (asInt(map["echoSubdivision"])) {
            4 -> 4
            12 -> 12
            16 -> 16
            else -> 8
        }
        return AiHarmonyPlan(
            effectMode = effectMode,
            closeHarmony = closeH,
            wideHarmony = wideH,
            vocalHarmony3 = vocalH3,
            harmonyVolumePercent = volPct,
            strumDelayMs = strumMs,
            echoSubdivision = echoSub
        )
    }

    private fun parseBankSaveRequest(map: Map<String, Any?>?): AiBankSaveRequest? {
        if (map == null || map.isEmpty()) return null
        val customCombo = (asString(map["saveCustomMultiVoiceName"])
            ?: asString(map["customCombinationName"])
            ?: asString(map["combinationName"]))?.trim()?.take(36)?.takeIf { it.isNotBlank() }

        val rawBank = map["registrationBank"] ?: map["bank"]
        val bankIdx = when {
            asInt(rawBank) != null -> (asInt(rawBank)!!).let { if (it in 1..4) it - 1 else it.coerceIn(0, 3) }
            else -> {
                val s = asString(rawBank)?.trim()?.uppercase().orEmpty()
                when {
                    s.startsWith("A") -> 0
                    s.startsWith("B") -> 1
                    s.startsWith("C") -> 2
                    s.startsWith("D") -> 3
                    else -> null
                }
            }
        }
        val rawSlot = asInt(map["registrationSlot"] ?: map["slot"])
        val slotIdx = rawSlot?.let { (it - 1).coerceIn(0, 7) }
        val regName = asString(map["registrationName"])?.trim()?.take(32)?.takeIf { it.isNotBlank() }

        if (customCombo == null && bankIdx == null) return null
        return AiBankSaveRequest(
            saveCustomMultiVoiceName = customCombo,
            registrationBankIndex = bankIdx,
            registrationSlotIndex = slotIdx,
            registrationName = regName
        )
    }

    private fun resolveMelodicSoundFontForLiveSlot(
        slot: Int,
        raw: Map<String, Any?>,
        sfById: Map<String, SoundFontVoice>,
        allVoices: List<SoundFontVoice>
    ): SoundFontVoice? {
        if (allVoices.isEmpty()) return null
        val requestedId = asString(raw["soundFontId"])?.trim()
        if (!requestedId.isNullOrBlank()) {
            sfById[requestedId]?.let { return it }
        }
        val requestedName = asString(raw["soundFontName"])?.trim()
        if (!requestedName.isNullOrBlank()) {
            allVoices.firstOrNull { it.name.equals(requestedName, ignoreCase = true) }?.let { return it }
            allVoices.firstOrNull { it.name.contains(requestedName, ignoreCase = true) }?.let { return it }
        }
        val melodic = allVoices.filterNot {
            it.category.contains("drum", true) || it.category.contains("bateria", true) || it.bank == 128
        }
        val keywords = when (slot) {
            1 -> listOf("piano", "accord", "sanfona", "guitar", "sax", "brass", "lead")
            2 -> listOf("string", "pad", "warm", "choir", "ep", "piano")
            3 -> listOf("bass", "baixo", "string", "pad", "organ")
            else -> listOf("string", "brass", "synth", "bell", "pad")
        }
        for (kw in keywords) {
            melodic.firstOrNull { it.name.contains(kw, true) || it.category.contains(kw, true) }?.let { return it }
        }
        return melodic.firstOrNull()
    }

    private fun resolveYamahaVoiceForLiveSlot(
        slot: Int,
        raw: Map<String, Any?>,
        snapshot: AiAppMusicalSnapshot
    ): YamahaVoice {
        val msb = asInt(raw["yamahaMsb"])
        val lsb = asInt(raw["yamahaLsb"])
        val pc = asInt(raw["yamahaPc"])
        val reqName = asString(raw["yamahaVoiceName"])?.trim()
        if (msb != null && lsb != null && pc != null) {
            val exact = snapshot.yamahaInstruments.firstOrNull {
                it.msb == msb.coerceIn(0, 127) && it.lsb == lsb.coerceIn(0, 127) && it.pc == pc.coerceIn(0, 127)
            }
            if (exact != null) return exact
            return YamahaVoice((reqName ?: "Voice").take(32), msb.coerceIn(0, 127), lsb.coerceIn(0, 127), pc.coerceIn(0, 127))
        }
        if (!reqName.isNullOrBlank()) {
            snapshot.yamahaInstruments.firstOrNull { it.name.equals(reqName, ignoreCase = true) }?.let { return it }
            snapshot.yamahaInstruments.firstOrNull { it.name.contains(reqName, ignoreCase = true) }?.let { return it }
        }
        return when (slot) {
            1 -> YamahaVoice("GrandPiano", 0, 113, 0)
            2 -> YamahaVoice("Strings", 0, 112, 48)
            3 -> YamahaVoice("FingerBass", 0, 112, 33)
            else -> YamahaVoice("WarmPad", 0, 112, 89)
        }
    }

    // --- Parsers de Master DSP, Drum Setup, Tracks e Seções ---

    private fun parseMasterDsp(map: Map<String, Any?>?, fillDefaults: Boolean): AiMasterDspPlan {
        if (map == null) {
            return if (fillDefaults) {
                AiMasterDspPlan(
                    reverbType = ReverbTypes[1].name,
                    chorusType = ChorusTypes[1].name,
                    dsp1Type = Dsp1Types[0].name
                )
            } else {
                AiMasterDspPlan()
            }
        }
        val rawRev = (asString(map["reverbType"]) ?: asString(map["reverb"]))?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
        val rawCho = (asString(map["chorusType"]) ?: asString(map["chorus"]))?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
        val rawD1 = (asString(map["dsp1Type"]) ?: asString(map["dsp1"]) ?: asString(map["variation"]))?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }

        val revName = when {
            rawRev != null -> matchDspType(rawRev, ReverbTypes, ReverbTypes[1]).name
            fillDefaults -> ReverbTypes[1].name
            else -> null
        }
        val choName = when {
            rawCho != null -> matchDspType(rawCho, ChorusTypes, ChorusTypes[1]).name
            fillDefaults -> ChorusTypes[1].name
            else -> null
        }
        val d1Name = when {
            rawD1 != null -> matchDspType(rawD1, Dsp1Types, Dsp1Types[0]).name
            fillDefaults -> Dsp1Types[0].name
            else -> null
        }
        return AiMasterDspPlan(
            reverbType = revName,
            chorusType = choName,
            dsp1Type = d1Name
        )
    }

    private fun parseTrackPatches(
        rawPatchesObj: Any?,
        snapshot: AiAppMusicalSnapshot
    ): List<AiTrackPatch> {
        if (rawPatchesObj == null) return emptyList()
        val items = ArrayList<Pair<Int, Map<String, Any?>>>()
        val list = asList(rawPatchesObj)
        if (list != null) {
            for (el in list) {
                val m = asMap(el) ?: continue
                val ch = asInt(m["channel"]) ?: continue
                if (ch in 9..16) items.add(ch to m)
            }
        } else {
            val map = asMap(rawPatchesObj)
            if (map != null) {
                for ((k, v) in map) {
                    val m = asMap(v) ?: continue
                    val ch = asInt(m["channel"]) ?: extractChannelNumber(k) ?: continue
                    if (ch in 9..16) items.add(ch to m)
                }
            }
        }
        if (items.isEmpty()) return emptyList()

        val sfById = snapshot.soundFontVoices.associateBy { it.id }
        val byCh = LinkedHashMap<Int, AiTrackPatch>()
        for ((ch, m) in items) {
            val isDrum = (ch == 9 || ch == 10)
            val sfId = asString(m["soundFontId"])?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            val sfName = asString(m["soundFontName"])?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            val yamName = asString(m["yamahaVoiceName"])?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", true) }
            val yamPc = asInt(m["yamahaPc"])
            val changeVoice = sfId != null || sfName != null || yamName != null || yamPc != null

            val soundSource = asString(m["soundSource"])
            val wantsSf = when (snapshot.soundOutputEngine) {
                SoundOutputEngine.SOUNDFONT_INTERNAL -> true
                SoundOutputEngine.YAMAHA_HARDWARE -> false
                SoundOutputEngine.HYBRID_BOTH -> !soundSource.equals("YAMAHA", ignoreCase = true)
            }
            val sfVoice = if (changeVoice && wantsSf) {
                resolveSoundFontVoiceSafely(ch, isDrum, m, sfById, snapshot.soundFontVoices)
            } else {
                null
            }
            val yamahaVoice = if (changeVoice) {
                resolveYamahaVoice(ch, isDrum, m, snapshot)
            } else {
                null
            }

            val vol = asInt(m["volume"])?.coerceIn(0, 127)
            val pan = asInt(m["pan"])?.coerceIn(0, 127)
            val rev = asInt(m["reverb"])?.coerceIn(0, 100)
            val cho = asInt(m["chorus"])?.coerceIn(0, 100)
            val dsp = asInt(m["dsp"])?.coerceIn(0, 100)

            if (changeVoice || vol != null || pan != null || rev != null || cho != null || dsp != null) {
                byCh[ch] = AiTrackPatch(
                    channel = ch,
                    soundFontVoice = sfVoice,
                    yamahaVoice = yamahaVoice,
                    changeVoice = changeVoice,
                    volume = vol,
                    pan = pan,
                    reverb = rev,
                    chorus = cho,
                    dsp = dsp
                )
            }
        }
        return byCh.values.sortedBy { it.channel }
    }

    private fun matchDspType(requested: String?, bank: List<DspType>, fallback: DspType): DspType {
        val q = requested?.trim().orEmpty()
        if (q.isEmpty()) return fallback
        return bank.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: bank.firstOrNull { it.name.contains(q, ignoreCase = true) || q.contains(it.name, ignoreCase = true) }
            ?: fallback
    }

    private fun parseDrumSetup(raw: Any?): Map<Int, List<AiDrumKeyTuning>> {
        if (raw == null) return emptyMap()
        val result = LinkedHashMap<Int, MutableList<AiDrumKeyTuning>>()

        fun addEntry(ch: Int, entryMap: Map<String, Any?>) {
            if (ch != 9 && ch != 10) return
            val note = (asInt(entryMap["note"]) ?: asInt(entryMap["key"]) ?: asInt(entryMap["midiNote"]))
                ?.takeIf { it in 21..108 } ?: return
            val tuning = AiDrumKeyTuning(
                note = note,
                pitchCoarse = (asInt(entryMap["pitchCoarse"]) ?: asInt(entryMap["pitch"]) ?: 64).coerceIn(0, 127),
                pitchFine = (asInt(entryMap["pitchFine"]) ?: 64).coerceIn(0, 127),
                level = (asInt(entryMap["level"]) ?: asInt(entryMap["volume"]) ?: 120).coerceIn(1, 127),
                pan = (asInt(entryMap["pan"]) ?: 64).coerceIn(0, 127),
                reverb = (asInt(entryMap["reverb"]) ?: 18).coerceIn(0, 127),
                chorus = (asInt(entryMap["chorus"]) ?: 0).coerceIn(0, 127)
            )
            val list = result.getOrPut(ch) { ArrayList() }
            if (list.none { it.note == note } && list.size < 24) {
                list.add(tuning)
            }
        }

        val asObj = asMap(raw)
        if (asObj != null) {
            for ((k, v) in asObj) {
                val ch = extractChannelNumber(k) ?: 10
                val entriesList = asList(v)
                if (entriesList != null) {
                    entriesList.forEach { item -> asMap(item)?.let { addEntry(ch, it) } }
                } else {
                    val noteMap = asMap(v)
                    if (noteMap != null) {
                        for ((nk, nv) in noteMap) {
                            val m = asMap(nv)?.toMutableMap() ?: continue
                            if (!m.containsKey("note")) m["note"] = nk
                            addEntry(ch, m)
                        }
                    }
                }
            }
        } else {
            val list = asList(raw).orEmpty()
            for (item in list) {
                val m = asMap(item) ?: continue
                val ch = (asInt(m["channel"]) ?: 10).let { if (it == 9 || it == 10) it else 10 }
                addEntry(ch, m)
            }
        }
        return result
    }

    private fun parseArrangerEngine(
        rawEngine: String?,
        userPrompt: String,
        fallback: ArrangerEngineType
    ): ArrangerEngineType {
        val norm = rawEngine?.trim()?.uppercase().orEmpty()
        return when {
            norm.contains("KORG") -> ArrangerEngineType.KORG_PA
            norm.contains("KETRON") -> ArrangerEngineType.KETRON_SD
            norm.contains("ROLAND") -> ArrangerEngineType.ROLAND_G8
            norm.contains("YAMAHA") -> ArrangerEngineType.YAMAHA
            userPrompt.contains("korg", ignoreCase = true) -> ArrangerEngineType.KORG_PA
            userPrompt.contains("ketron", ignoreCase = true) -> ArrangerEngineType.KETRON_SD
            userPrompt.contains("roland", ignoreCase = true) -> ArrangerEngineType.ROLAND_G8
            userPrompt.contains("yamaha", ignoreCase = true) -> ArrangerEngineType.YAMAHA
            else -> fallback
        }
    }

    private fun buildSanitizedTracks(
        rawTracksObj: Any?,
        snapshot: AiAppMusicalSnapshot
    ): Map<Int, GeneratedTrackPlan> {
        val byCh = LinkedHashMap<Int, Map<String, Any?>>()

        val tracksList = asList(rawTracksObj)
        if (tracksList != null) {
            for (item in tracksList) {
                val m = asMap(item) ?: continue
                val ch = asInt(m["channel"]) ?: continue
                if (ch in 9..16) byCh[ch] = m
            }
        } else {
            val tracksMap = asMap(rawTracksObj)
            if (tracksMap != null) {
                for ((k, v) in tracksMap) {
                    val m = asMap(v) ?: continue
                    val ch = asInt(m["channel"]) ?: extractChannelNumber(k) ?: continue
                    if (ch in 9..16) byCh[ch] = m
                }
            }
        }

        val sfById = snapshot.soundFontVoices.associateBy { it.id }

        return (9..16).associateWith { ch ->
            val raw = byCh[ch]
            val defaultRole = defaultRoleNameForChannel(ch)
            val isDrum = (ch == 9 || ch == 10) || (asBoolean(raw?.get("isDrum")) == true && ch in 9..10)
            val roleName = (asString(raw?.get("role"))?.trim().takeUnless { it.isNullOrBlank() } ?: defaultRole).take(28)

            val yamahaVoice = resolveYamahaVoice(ch, isDrum, raw, snapshot)
            val soundSource = asString(raw?.get("soundSource"))
            val wantsSf = when (snapshot.soundOutputEngine) {
                SoundOutputEngine.SOUNDFONT_INTERNAL -> true
                SoundOutputEngine.YAMAHA_HARDWARE -> false
                SoundOutputEngine.HYBRID_BOTH -> !soundSource.equals("YAMAHA", ignoreCase = true)
            }
            val sfVoice = if (wantsSf) {
                resolveSoundFontVoiceSafely(ch, isDrum, raw, sfById, snapshot.soundFontVoices)
            } else {
                null
            }

            val defaultNtr = if (isDrum) 1 else 0
            val defaultNtt = when {
                isDrum -> 0
                ch == 11 -> 3
                ch == 13 || ch == 15 || ch == 16 -> 1
                else -> 2
            }
            val defaultHighKey = when {
                isDrum -> 0
                ch == 12 || ch == 13 -> 6
                else -> 7
            }

            GeneratedTrackPlan(
                channel = ch,
                roleName = roleName,
                isDrum = isDrum,
                soundFontVoice = sfVoice,
                yamahaVoice = yamahaVoice,
                volume = (asInt(raw?.get("volume")) ?: defaultVolumeForChannel(ch)).coerceIn(30, 127),
                pan = (asInt(raw?.get("pan")) ?: 64).coerceIn(0, 127),
                reverb = (asInt(raw?.get("reverb")) ?: if (isDrum) 18 else 32).coerceIn(0, 100),
                chorus = (asInt(raw?.get("chorus")) ?: 0).coerceIn(0, 100),
                dsp = (asInt(raw?.get("dsp")) ?: 0).coerceIn(0, 100),
                // NUNCA permite ntr=1 (ROOT_FIXED) nem ntt=0 (BYPASS) em canais melódicos (CH 11..16),
                // pois o agente pode copiar o exemplo de bateria (ntr:1, ntt:0) e congelar a transposição no Modo Arranjador!
                ntr = if (isDrum) 1 else 0,
                ntt = when {
                    isDrum -> 0
                    ch == 11 -> 3
                    else -> (asInt(raw?.get("ntt"))?.takeIf { it in 1..9 } ?: defaultNtt)
                },
                highKey = if (isDrum) 0 else (asInt(raw?.get("highKey")) ?: defaultHighKey).coerceIn(0, 11)
            )
        }
    }

    private fun defaultTrackPlan(ch: Int): GeneratedTrackPlan {
        val isDrum = (ch == 9 || ch == 10)
        return GeneratedTrackPlan(
            channel = ch,
            roleName = defaultRoleNameForChannel(ch),
            isDrum = isDrum,
            soundFontVoice = null,
            yamahaVoice = defaultYamahaVoiceForChannel(ch),
            volume = defaultVolumeForChannel(ch),
            pan = 64,
            reverb = if (isDrum) 18 else 32,
            chorus = 0,
            dsp = 0,
            ntr = if (isDrum) 1 else 0,
            ntt = if (isDrum) 0 else if (ch == 11) 3 else 2,
            highKey = if (isDrum) 0 else 7
        )
    }

    private fun resolveSoundFontVoiceSafely(
        ch: Int,
        isDrum: Boolean,
        raw: Map<String, Any?>?,
        sfById: Map<String, SoundFontVoice>,
        allVoices: List<SoundFontVoice>
    ): SoundFontVoice? {
        if (allVoices.isEmpty()) return null
        val requestedId = asString(raw?.get("soundFontId"))?.trim()
        if (!requestedId.isNullOrBlank()) {
            sfById[requestedId]?.let { return it }
        }
        val requestedName = asString(raw?.get("soundFontName"))?.trim()
        if (!requestedName.isNullOrBlank()) {
            allVoices.firstOrNull { it.name.equals(requestedName, ignoreCase = true) }?.let { return it }
            allVoices.firstOrNull { it.name.contains(requestedName, ignoreCase = true) }?.let { return it }
        }
        val keywords = when (ch) {
            9, 10 -> listOf("drum", "bateria", "kit", "perc", "zabumba", "forro")
            11 -> listOf("bass", "baixo", "contrabaixo")
            12 -> listOf("piano", "guitar", "violao", "violão", "nylon", "acoustic")
            13 -> listOf("guitar", "violao", "clean", "ep", "piano")
            14 -> listOf("pad", "string", "organ", "warm")
            15 -> listOf("accord", "sanfona", "brass", "sax", "lead", "piano")
            else -> listOf("string", "brass", "synth", "accord", "guitar")
        }
        for (kw in keywords) {
            val match = allVoices.firstOrNull { v ->
                if (isDrum) {
                    v.category.contains("drum", true) || v.category.contains("bateria", true) || v.name.contains(kw, true)
                } else {
                    !v.category.contains("drum", true) && !v.category.contains("bateria", true) &&
                        (v.name.contains(kw, true) || v.category.contains(kw, true))
                }
            }
            if (match != null) return match
        }
        return if (isDrum) {
            allVoices.firstOrNull { it.category.contains("drum", true) || it.category.contains("bateria", true) }
        } else {
            allVoices.firstOrNull { !it.category.contains("drum", true) && !it.category.contains("bateria", true) }
        }
    }

    private fun resolveYamahaVoice(
        ch: Int,
        isDrum: Boolean,
        raw: Map<String, Any?>?,
        snapshot: AiAppMusicalSnapshot
    ): YamahaVoice {
        val pool = if (isDrum) snapshot.yamahaDrumKits else snapshot.yamahaInstruments
        val msb = asInt(raw?.get("yamahaMsb"))
        val lsb = asInt(raw?.get("yamahaLsb"))
        val pc = asInt(raw?.get("yamahaPc"))
        val reqName = asString(raw?.get("yamahaVoiceName"))?.trim()

        if (msb != null && lsb != null && pc != null) {
            val safeMsb = msb.coerceIn(0, 127)
            val safeLsb = lsb.coerceIn(0, 127)
            val safePc = pc.coerceIn(0, 127)
            val exact = (snapshot.yamahaDrumKits + snapshot.yamahaInstruments).firstOrNull {
                it.msb == safeMsb && it.lsb == safeLsb && it.pc == safePc
            }
            if (exact != null) return exact
            if (!isDrum || safeMsb == 127 || safeMsb == 126) {
                val safeName = reqName.takeUnless { it.isNullOrBlank() } ?: defaultRoleNameForChannel(ch)
                return YamahaVoice(safeName.take(32), safeMsb, safeLsb, safePc)
            }
        }
        if (!reqName.isNullOrBlank()) {
            pool.firstOrNull { it.name.equals(reqName, ignoreCase = true) }?.let { return it }
            pool.firstOrNull { it.name.contains(reqName, ignoreCase = true) }?.let { return it }
        }
        return defaultYamahaVoiceForChannel(ch)
    }

    private fun collectReferenceDynamicsByChannel(snapshot: AiAppMusicalSnapshot): Map<Int, TrackDynamicsDna> {
        val out = LinkedHashMap<Int, TrackDynamicsDna>()
        // Prioridade 1: DNA das pistas gravadas pelo próprio músico (ex: Baixo gravado ao vivo!)
        snapshot.currentStyle?.tracks?.forEach { tr ->
            tr.dynamicsDna?.let { dna -> out[tr.channel] = dna }
        }
        val overallUserDna = snapshot.currentStyle?.overallDynamicsDna
        // Prioridade 2: DNA do arquivo Style/MIDI de referência carregado
        snapshot.referenceStyleMidi?.channels?.forEach { ch ->
            if (!out.containsKey(ch.appChannel)) {
                ch.dynamicsDna?.let { dna -> out[ch.appChannel] = dna }
            }
        }
        // Se o músico ativou espelhamento de DNA gravado, canais que ele ainda não gravou herdam o perfil geral dele
        if (snapshot.useRecordedGrooveDna && overallUserDna != null) {
            for (ch in 9..16) {
                if (!out.containsKey(ch)) {
                    out[ch] = overallUserDna
                }
            }
        }
        return out
    }

    private fun buildSanitizedSections(
        rawSectionsObj: Any?,
        timeSigNum: Int,
        timeSigDen: Int,
        referenceDynamicsByCh: Map<Int, TrackDynamicsDna> = emptyMap()
    ): Map<StyleSection, GeneratedSectionPlan> {
        val ticksPerBeat = (MidiRhythmState.PPQ * 4) / timeSigDen
        val ticksPerMeasure = (timeSigNum * ticksPerBeat).coerceAtLeast(MidiRhythmState.PPQ)
        val result = LinkedHashMap<StyleSection, GeneratedSectionPlan>()

        val sectionEntries = ArrayList<Pair<String, Map<String, Any?>>>()
        val secMap = asMap(rawSectionsObj)
        if (secMap != null) {
            for ((k, v) in secMap) {
                asMap(v)?.let { sectionEntries.add(k to it) }
            }
        } else {
            val secList = asList(rawSectionsObj).orEmpty()
            for (item in secList) {
                val m = asMap(item) ?: continue
                val key = asString(m["section"]) ?: asString(m["name"]) ?: continue
                sectionEntries.add(key to m)
            }
        }

        for ((rawKey, secObj) in sectionEntries) {
            val section = parseStyleSectionKey(rawKey) ?: continue
            val defaultMeasures = MidiRhythmState.defaultMeasuresForSection(section)
            val declaredMeasures = (asInt(secObj["measures"]) ?: defaultMeasures).coerceIn(1, 8)
            val maxAllowedTicks = declaredMeasures * ticksPerMeasure

            val notesByCh = LinkedHashMap<Int, List<GeneratedNoteEvent>>()
            val patternsMap = asMap(secObj["patterns"]) ?: asMap(secObj["tracks"]) ?: emptyMap()
            var maxNoteStartTick = -1

            for ((chKey, rawNotesObj) in patternsMap) {
                val ch = extractChannelNumber(chKey) ?: continue
                if (ch !in 9..16) continue

                val rawNotes = asList(rawNotesObj) ?: continue
                val parsed = ArrayList<GeneratedNoteEvent>(rawNotes.size.coerceAtMost(MAX_NOTES_PER_TRACK_SECTION))

                for (entry in rawNotes) {
                    if (parsed.size >= MAX_NOTES_PER_TRACK_SECTION) break
                    val noteEv = parseSingleNoteEvent(entry, maxAllowedTicks) ?: continue
                    if (noteEv.tick > maxNoteStartTick) maxNoteStartTick = noteEv.tick
                    parsed.add(noteEv)
                }

                if (parsed.isNotEmpty()) {
                    parsed.sortWith(compareBy<GeneratedNoteEvent> { it.tick }.thenBy { it.note })
                    val monoSafe = if (ch == 11) enforceMonophonicBassNotes(parsed) else parsed
                    notesByCh[ch] = humanizeOnlyIfFlatVelocities(
                        channel = ch,
                        notes = monoSafe,
                        ticksPerBeat = ticksPerBeat,
                        ticksPerMeasure = ticksPerMeasure,
                        refDna = referenceDynamicsByCh[ch]
                    )
                }
            }

            if (notesByCh.isNotEmpty() && maxNoteStartTick >= 0) {
                // Auto-ajuste de compassos (evita compassos silenciosos no fim quando a IA declara measures=2 mas escreve só 1 compasso!)
                var occupiedMeasures = ((maxNoteStartTick / ticksPerMeasure) + 1).coerceIn(1, declaredMeasures)
                // Salvaguarda anti-buraco em Viradas/Break: se uma virada declarou 2+ compassos mas o 2º compasso
                // tem menos de 3 notas esparsas enquanto o 1º compasso já está preenchido, mantém 1 compasso firme!
                val isFillOrBreak = section == StyleSection.FILL_A || section == StyleSection.FILL_B ||
                    section == StyleSection.FILL_C || section == StyleSection.FILL_D || section == StyleSection.BREAK
                if (isFillOrBreak && occupiedMeasures > 1) {
                    val bar1Count = notesByCh.values.sumOf { list -> list.count { it.tick < ticksPerMeasure } }
                    val tailCount = notesByCh.values.sumOf { list -> list.count { it.tick >= ticksPerMeasure } }
                    if (bar1Count >= 4 && tailCount < 3) {
                        occupiedMeasures = 1
                    }
                }
                val finalTotalTicks = occupiedMeasures * ticksPerMeasure
                val maxEndTick = (finalTotalTicks - 2).coerceAtLeast(60)
                // Loop Boundary Clamp rigoroso: nenhuma nota ultrapassa finalTotalTicks - 2 para loop 100% sem engasgo!
                val trimmedNotesByCh = notesByCh.mapValues { (_, list) ->
                    list.filter { it.tick in 0 until maxEndTick }.map { ev ->
                        val maxDur = (maxEndTick - ev.tick).coerceAtLeast(60)
                        if (ev.durationTicks > maxDur) ev.copy(durationTicks = maxDur) else ev
                    }
                }.filterValues { it.isNotEmpty() }

                if (trimmedNotesByCh.isNotEmpty()) {
                    result[section] = GeneratedSectionPlan(
                        section = section,
                        measures = occupiedMeasures,
                        notesByChannel = trimmedNotesByCh
                    )
                }
            }
        }
        return result
    }

    /**
     * Salvaguarda não-destrutiva contra som de "MIDI flat":
     * - Se a IA já gerou dinâmica real (diferença >= 6 entre nota mais forte e mais suave), NÃO toca em nada!
     * - SOMENTE se a pista veio completamente chapada/robótica (ex: 100,100,100,100 em >= 4 notas),
     *   aplica acentuação musical de tempos fortes vs contratempos/ghosts calibrada ao DNA gravado do músico
     *   (ou a uma curva orgânica de banda ao vivo).
     */
    internal fun humanizeOnlyIfFlatVelocities(
        channel: Int,
        notes: List<GeneratedNoteEvent>,
        ticksPerBeat: Int,
        ticksPerMeasure: Int,
        refDna: TrackDynamicsDna?
    ): List<GeneratedNoteEvent> {
        if (notes.size < 4) return notes
        val minV = notes.minOf { it.velocity }
        val maxV = notes.maxOf { it.velocity }
        if (maxV - minV >= 6) return notes

        val baseAvg = notes.map { it.velocity }.average().roundToInt().coerceIn(50, 118)
        val strongTarget = refDna?.strongBeatAvgVelocity?.coerceIn(78, 124)
            ?: when (channel) {
                10 -> (baseAvg + 14).coerceIn(96, 123)
                11 -> (baseAvg + 12).coerceIn(94, 120)
                else -> (baseAvg + 10).coerceIn(82, 114)
            }
        val offTarget = refDna?.offBeatAvgVelocity?.coerceIn(48, strongTarget - 10)
            ?: when (channel) {
                10 -> (baseAvg - 18).coerceIn(54, 96)
                11 -> (baseAvg - 14).coerceIn(62, 98)
                else -> (baseAvg - 14).coerceIn(56, 92)
            }
        val midTarget = ((strongTarget + offTarget) / 2).coerceIn(50, 120)

        return notes.mapIndexed { idx, ev ->
            val posInMeasure = ev.tick % ticksPerMeasure
            val posInBeat = ev.tick % ticksPerBeat
            val isDownbeat = posInMeasure < 140
            val isOnBeat = posInBeat < 140 || (ticksPerBeat - posInBeat) < 140
            val isEighthOff = abs(posInBeat - ticksPerBeat / 2) < 140

            // Pequena variação determinística de fraseado (evita valores idênticos entre compassos)
            val phraseNudge = ((idx * 7) % 7) - 3 // -3..+3
            val shaped = when {
                isDownbeat -> strongTarget + 4 + phraseNudge
                isOnBeat -> strongTarget - 2 + phraseNudge
                isEighthOff -> midTarget + phraseNudge
                else -> offTarget + phraseNudge
            }
            ev.copy(velocity = shaped.coerceIn(38, 126))
        }
    }

    private fun parseSingleNoteEvent(entry: Any?, totalTicks: Int): GeneratedNoteEvent? {
        var stepVal: Double? = null
        var pitchVal: Int? = null
        var velVal: Int? = null
        var durSteps: Double? = null

        val tuple = asList(entry)
        if (tuple != null && tuple.size >= 3) {
            stepVal = asDouble(tuple[0])
            pitchVal = asInt(tuple[1])
            velVal = asInt(tuple[2])
            durSteps = if (tuple.size >= 4) asDouble(tuple[3]) else 1.0
        } else {
            val obj = asMap(entry)
            if (obj != null) {
                stepVal = asDouble(obj["step"]) ?: asDouble(obj["s"])
                pitchVal = asInt(obj["note"]) ?: asInt(obj["midiNote"]) ?: asInt(obj["n"]) ?: asInt(obj["pitch"])
                velVal = asInt(obj["vel"]) ?: asInt(obj["velocity"]) ?: asInt(obj["v"]) ?: 100
                durSteps = asDouble(obj["dur"]) ?: asDouble(obj["duration"]) ?: asDouble(obj["durationSteps"]) ?: asDouble(obj["d"]) ?: 1.0
            }
        }

        if (stepVal == null || pitchVal == null || velVal == null) return null
        val safeDurSteps = (durSteps ?: 1.0).takeIf { it.isFinite() } ?: 1.0
        if (!stepVal.isFinite()) return null

        val tick = (stepVal * TICKS_PER_SIXTEENTH).roundToInt()
        if (tick < 0 || tick >= totalTicks) return null

        val safePitch = pitchVal.coerceIn(0, 127)
        val safeVel = velVal.coerceIn(1, 127)
        val maxDur = (totalTicks - tick).coerceAtLeast(1)
        val safeDur = (safeDurSteps * TICKS_PER_SIXTEENTH).roundToInt().coerceIn(60, maxDur)

        return GeneratedNoteEvent(
            tick = tick,
            note = safePitch,
            velocity = safeVel,
            durationTicks = safeDur
        )
    }

    private fun enforceMonophonicBassNotes(sortedNotes: List<GeneratedNoteEvent>): List<GeneratedNoteEvent> {
        if (sortedNotes.size <= 1) return sortedNotes
        val deduped = ArrayList<GeneratedNoteEvent>(sortedNotes.size)
        for (ev in sortedNotes) {
            val prev = deduped.lastOrNull()
            if (prev != null && abs(ev.tick - prev.tick) < 30) {
                continue
            }
            deduped.add(ev)
        }
        return deduped.mapIndexed { i, ev ->
            val next = deduped.getOrNull(i + 1)
            if (next != null) {
                val maxBeforeNext = (next.tick - ev.tick - 30).coerceAtLeast(60)
                if (ev.durationTicks > maxBeforeNext) {
                    ev.copy(durationTicks = maxBeforeNext)
                } else {
                    ev
                }
            } else {
                ev
            }
        }
    }

    // --- Coercers Seguros ---

    @Suppress("UNCHECKED_CAST")
    private fun asMap(v: Any?): Map<String, Any?>? {
        if (v !is Map<*, *>) return null
        val out = LinkedHashMap<String, Any?>(v.size)
        for ((k, value) in v) {
            if (k != null) out[k.toString()] = value
        }
        return out
    }

    private fun asList(v: Any?): List<Any?>? = v as? List<*>

    private fun asString(v: Any?): String? = when (v) {
        is String -> v
        is Number -> v.toString()
        is Boolean -> v.toString()
        else -> null
    }

    private fun asDouble(v: Any?): Double? = when (v) {
        is Number -> v.toDouble().takeIf { it.isFinite() }
        is String -> v.trim().replace(",", ".").toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }

    private fun asInt(v: Any?): Int? = asDouble(v)?.roundToInt()

    private fun asBoolean(v: Any?): Boolean? = when (v) {
        is Boolean -> v
        is String -> when (v.trim().lowercase()) {
            "true", "1", "yes", "sim" -> true
            "false", "0", "no", "nao", "não" -> false
            else -> null
        }
        is Number -> v.toInt() != 0
        else -> null
    }

    private fun extractChannelNumber(rawKey: String): Int? {
        val direct = rawKey.trim().toIntOrNull()
        if (direct != null) return direct
        return Regex("(\\d{1,2})").find(rawKey)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    private fun parseStyleSectionKey(raw: String): StyleSection? {
        val norm = raw.trim().uppercase()
            .replace(" ", "_")
            .replace("-", "_")
        return when (norm) {
            "INTRO_A", "INTROA", "INTRO_1", "INTRO1", "INTRO" -> StyleSection.INTRO_A
            "INTRO_B", "INTROB", "INTRO_2", "INTRO2" -> StyleSection.INTRO_B
            "INTRO_C", "INTROC", "INTRO_3", "INTRO3" -> StyleSection.INTRO_C
            "MAIN_A", "MAINA", "VAR_A", "VARA", "VARIATION_A", "MAIN_1" -> StyleSection.MAIN_A
            "MAIN_B", "MAINB", "VAR_B", "VARB", "VARIATION_B", "MAIN_2" -> StyleSection.MAIN_B
            "MAIN_C", "MAINC", "VAR_C", "VARC", "VARIATION_C", "MAIN_3" -> StyleSection.MAIN_C
            "MAIN_D", "MAIND", "VAR_D", "VARD", "VARIATION_D", "MAIN_4" -> StyleSection.MAIN_D
            "FILL_A", "FILLA", "FILL_IN_A", "FILL_1" -> StyleSection.FILL_A
            "FILL_B", "FILLB", "FILL_IN_B", "FILL_2" -> StyleSection.FILL_B
            "FILL_C", "FILLC", "FILL_IN_C", "FILL_3" -> StyleSection.FILL_C
            "FILL_D", "FILLD", "FILL_IN_D", "FILL_4" -> StyleSection.FILL_D
            "BREAK", "BREAK_A" -> StyleSection.BREAK
            "ENDING_A", "ENDINGA", "ENDING_1", "END_A", "ENDING" -> StyleSection.ENDING_A
            "ENDING_B", "ENDINGB", "ENDING_2", "END_B" -> StyleSection.ENDING_B
            "ENDING_C", "ENDINGC", "ENDING_3", "END_C" -> StyleSection.ENDING_C
            else -> StyleSection.values().firstOrNull { it.name.equals(norm, ignoreCase = true) }
        }
    }

    private fun defaultRoleNameForChannel(ch: Int): String = when (ch) {
        9 -> "Rhythm 1"
        10 -> "Rhythm 2"
        11 -> "Bass"
        12 -> "Chord 1"
        13 -> "Chord 2"
        14 -> "Pad"
        15 -> "Phrase 1"
        else -> "Phrase 2"
    }

    private fun defaultVolumeForChannel(ch: Int): Int = when (ch) {
        9 -> 96
        10 -> 108
        11 -> 104
        12 -> 86
        13 -> 82
        14 -> 72
        15 -> 88
        else -> 80
    }

    private fun defaultYamahaVoiceForChannel(ch: Int): YamahaVoice = when (ch) {
        9 -> InstrumentDatabase.drumKits.firstOrNull { it.name == "PopLatinKit" } ?: YamahaVoice("StandardKit1", 127, 0, 0)
        10 -> InstrumentDatabase.drumKits.firstOrNull { it.name == "StandardKit1" } ?: YamahaVoice("StandardKit1", 127, 0, 0)
        11 -> YamahaVoice("FingerBass", 0, 112, 33)
        12 -> YamahaVoice("GrandPiano", 0, 113, 0)
        13 -> YamahaVoice("CleanGuitar", 0, 112, 27)
        14 -> YamahaVoice("WarmPad", 0, 112, 89)
        15 -> YamahaVoice("Accordion", 0, 112, 21)
        else -> YamahaVoice("Strings", 0, 112, 48)
    }

    // --- Execução Real de Controle Total do App pela IA (Quantize, Ações de Canal, Compasso) ---

    internal fun applyQuantizeActions(actions: List<AiQuantizeAction>) {
        if (actions.isEmpty()) return
        for (action in actions) {
            val gridTicks = resolveQuantizeGridTicks(action.grid)
            if (gridTicks <= 0) continue
            val targetSections = action.sections?.takeIf { it.isNotEmpty() } ?: StyleSection.values().toList()
            val targetChannels = action.channels.filter { it in 9..16 }.toSet()
            if (targetChannels.isEmpty()) continue
            val swingRatio = ((action.swingPercent.coerceIn(50, 68) - 50) / 50.0)
            val strength = action.strengthPercent.coerceIn(1, 100) / 100.0

            for (sec in targetSections) {
                val tracks = MidiRhythmState.sectionTracks[sec] ?: continue
                val secNum = (MidiRhythmState.sectionTimeSigNumerator[sec] ?: 4).coerceIn(1, 16)
                val secDen = (MidiRhythmState.sectionTimeSigDenominator[sec] ?: 4).coerceIn(1, 16)
                val measures = (MidiRhythmState.sectionMeasures[sec] ?: MidiRhythmState.defaultMeasuresForSection(sec)).coerceAtLeast(1)
                val measureTicks = secNum * ((MidiRhythmState.PPQ * 4) / secDen)
                val sectionTicks = (measures * measureTicks).coerceAtLeast(MidiRhythmState.PPQ)
                val maxEndTick = (sectionTicks - 2).coerceAtLeast(60)

                for (track in tracks) {
                    if (track.channel !in targetChannels || track.notes.isEmpty()) continue
                    val quantized = track.notes.map { n ->
                        val gridIdx = (n.tick.toDouble() / gridTicks.toDouble()).roundToInt().coerceAtLeast(0)
                        var snapped = gridIdx * gridTicks
                        if (swingRatio > 0.0 && (gridIdx % 2 == 1)) {
                            snapped += (swingRatio * gridTicks).roundToInt()
                        }
                        // Evita empurrar nota para fora do último tempo do loop
                        if (snapped >= sectionTicks) {
                            snapped = (sectionTicks - gridTicks).coerceAtLeast(0)
                        }
                        val blended = n.tick + ((snapped - n.tick) * strength).roundToInt()
                        val finalTick = blended.coerceIn(0, (maxEndTick - 60).coerceAtLeast(0))
                        val clampedDur = n.durationTicks.coerceIn(60, (maxEndTick - finalTick).coerceAtLeast(60))
                        n.copy(
                            tick = finalTick,
                            durationTicks = clampedDur,
                            isQuantized = true
                        )
                    }.sortedWith(compareBy<RecordedNote> { it.tick }.thenBy { it.note })

                    track.notes = if (track.channel == 11) {
                        enforceMonophonicRecordedNotes(quantized)
                    } else {
                        quantized
                    }
                }
            }
        }
    }

    private fun enforceMonophonicRecordedNotes(sortedNotes: List<RecordedNote>): List<RecordedNote> {
        if (sortedNotes.size <= 1) return sortedNotes
        val deduped = ArrayList<RecordedNote>(sortedNotes.size)
        for (n in sortedNotes) {
            val prev = deduped.lastOrNull()
            if (prev != null && abs(n.tick - prev.tick) < 30) {
                continue
            }
            deduped.add(n)
        }
        return deduped.mapIndexed { idx, n ->
            val next = deduped.getOrNull(idx + 1)
            if (next != null) {
                val maxDur = (next.tick - n.tick - 30).coerceAtLeast(60)
                if (n.durationTicks > maxDur) n.copy(durationTicks = maxDur) else n
            } else {
                n
            }
        }
    }

    internal fun applyChannelActions(actions: List<AiChannelAction>) {
        if (actions.isEmpty()) return
        for (action in actions) {
            if (action.channel !in 9..16) continue
            val targetSections = action.sections?.takeIf { it.isNotEmpty() } ?: StyleSection.values().toList()
            for (sec in targetSections) {
                val track = MidiRhythmState.sectionTracks[sec]?.firstOrNull { it.channel == action.channel } ?: continue
                action.mute?.let { track.isMuted = it }
                if (action.clearNotes) {
                    track.notes = emptyList()
                    continue
                }
                var updatedNotes = track.notes
                if (action.transposeSemitones != 0 && !track.isDrumTrack && track.channel in 11..16 && updatedNotes.isNotEmpty()) {
                    val shift = action.transposeSemitones.coerceIn(-24, 24)
                    val lowLim = if (track.channel == 11) 28 else 36
                    val highLim = if (track.channel == 11) 64 else 96
                    updatedNotes = updatedNotes.map { n ->
                        n.copy(note = (n.note + shift).coerceIn(lowLim, highLim))
                    }
                }
                action.velocityScalePercent?.let { pct ->
                    val factor = pct.coerceIn(40, 160) / 100.0
                    if (updatedNotes.isNotEmpty()) {
                        updatedNotes = updatedNotes.map { n ->
                            n.copy(velocity = (n.velocity * factor).roundToInt().coerceIn(1, 127))
                        }
                    }
                }
                if (action.humanize && updatedNotes.isNotEmpty()) {
                    val secNum = (MidiRhythmState.sectionTimeSigNumerator[sec] ?: 4).coerceIn(1, 16)
                    val secDen = (MidiRhythmState.sectionTimeSigDenominator[sec] ?: 4).coerceIn(1, 16)
                    val ticksPerBeat = (MidiRhythmState.PPQ * 4) / secDen
                    val ticksPerMeasure = (secNum * ticksPerBeat).coerceAtLeast(MidiRhythmState.PPQ)
                    updatedNotes = updatedNotes.mapIndexed { idx, n ->
                        val posInMeasure = n.tick % ticksPerMeasure
                        val posInBeat = n.tick % ticksPerBeat
                        val isDownbeat = posInMeasure < 140
                        val isOnBeat = posInBeat < 140 || (ticksPerBeat - posInBeat) < 140
                        val phraseNudge = ((idx * 11) % 9) - 4 // -4..+4
                        val delta = when {
                            isDownbeat -> 8 + phraseNudge
                            isOnBeat -> 3 + phraseNudge
                            else -> -7 + phraseNudge
                        }
                        n.copy(velocity = (n.velocity + delta).coerceIn(32, 126))
                    }
                }
                track.notes = updatedNotes
            }
        }
    }

    internal fun resolveQuantizeGridTicks(rawGrid: String): Int {
        val norm = rawGrid.trim().uppercase().replace(" ", "")
        return when {
            norm == "1/4" || norm == "4" || norm.contains("SEMINIMA") || norm.contains("QUARTER") -> MidiRhythmState.PPQ
            norm == "1/8T" || norm == "8T" || norm.contains("TERCINACOLCHEIA") -> MidiRhythmState.PPQ / 3
            norm == "1/8" || norm == "8" || norm.contains("COLCHEIA") || norm.contains("EIGHTH") -> MidiRhythmState.PPQ / 2
            norm == "1/16T" || norm == "16T" || norm.contains("TERCINA") -> MidiRhythmState.PPQ / 6
            norm == "1/32" || norm == "32" || norm.contains("FUSA") -> MidiRhythmState.PPQ / 8
            else -> MidiRhythmState.PPQ / 4 // 1/16 (480 ticks em 1920 PPQ)
        }
    }

    private fun parseQuantizeActions(raw: Any?): List<AiQuantizeAction> {
        if (raw == null) return emptyList()
        val items = when (raw) {
            is List<*> -> raw.mapNotNull { asMap(it) }
            is Map<*, *> -> listOfNotNull(asMap(raw))
            else -> emptyList()
        }
        val out = ArrayList<AiQuantizeAction>(items.size)
        for (m in items) {
            val channels = parseTargetChannelsField(m["channels"] ?: m["channel"] ?: m["tracks"] ?: m["track"], allFlag = asBoolean(m["all"]) == true)
            if (channels.isEmpty()) continue
            val grid = (asString(m["grid"]) ?: asString(m["resolution"]) ?: asString(m["value"]) ?: "1/16").trim()
            val swing = (asInt(m["swingPercent"]) ?: asInt(m["swing"]) ?: 50).coerceIn(50, 68)
            val strength = (asInt(m["strengthPercent"]) ?: asInt(m["strength"]) ?: 100).coerceIn(1, 100)
            val sections = parseOptionalSectionsList(m["sections"] ?: m["section"])
            out.add(
                AiQuantizeAction(
                    channels = channels,
                    grid = normalizeQuantizeGridLabel(grid),
                    swingPercent = swing,
                    strengthPercent = strength,
                    sections = sections
                )
            )
        }
        return out
    }

    private fun parseChannelActions(raw: Any?): List<AiChannelAction> {
        if (raw == null) return emptyList()
        val items = when (raw) {
            is List<*> -> raw.mapNotNull { asMap(it) }
            is Map<*, *> -> listOfNotNull(asMap(raw))
            else -> emptyList()
        }
        val out = ArrayList<AiChannelAction>(items.size)
        for (m in items) {
            val channels = parseTargetChannelsField(m["channels"] ?: m["channel"] ?: m["track"], allFlag = asBoolean(m["all"]) == true)
            if (channels.isEmpty()) continue
            val mute = asBoolean(m["mute"]) ?: asBoolean(m["muted"])
            val clearNotes = asBoolean(m["clearNotes"]) ?: asBoolean(m["clear"]) ?: false
            val octaveShift = asInt(m["octaveShift"]) ?: 0
            val transpose = ((asInt(m["transposeSemitones"]) ?: asInt(m["transpose"]) ?: 0) + (octaveShift * 12)).coerceIn(-24, 24)
            val velScale = (asInt(m["velocityScalePercent"]) ?: asInt(m["velocityScale"]))?.coerceIn(40, 160)
            val humanize = asBoolean(m["humanize"]) ?: false
            val sections = parseOptionalSectionsList(m["sections"] ?: m["section"])
            if (mute == null && !clearNotes && transpose == 0 && velScale == null && !humanize) continue
            for (ch in channels) {
                out.add(
                    AiChannelAction(
                        channel = ch,
                        mute = mute,
                        clearNotes = clearNotes,
                        transposeSemitones = transpose,
                        velocityScalePercent = velScale,
                        humanize = humanize,
                        sections = sections
                    )
                )
            }
        }
        return out
    }

    private fun parseSectionMeasuresOverrides(raw: Any?): Map<StyleSection, Int> {
        val m = asMap(raw) ?: return emptyMap()
        val out = LinkedHashMap<StyleSection, Int>()
        for ((k, v) in m) {
            val sec = parseStyleSectionKey(k) ?: continue
            val meas = asInt(v)?.coerceIn(1, 8) ?: continue
            out[sec] = meas
        }
        return out
    }

    private fun parseOptionalSectionsList(raw: Any?): List<StyleSection>? {
        if (raw == null) return null
        val asStr = asString(raw)?.trim()
        if (asStr != null) {
            if (asStr.equals("ALL", true) || asStr.equals("TODAS", true) || asStr.equals("TODOS", true)) {
                return null
            }
            return parseStyleSectionKey(asStr)?.let { listOf(it) }
        }
        val list = asList(raw) ?: return null
        val parsed = list.mapNotNull { asString(it)?.let { s -> parseStyleSectionKey(s) } }.distinct()
        return parsed.takeIf { it.isNotEmpty() }
    }

    private fun parseTargetChannelsField(raw: Any?, allFlag: Boolean = false): List<Int> {
        if (allFlag) return (9..16).toList()
        if (raw == null) return emptyList()
        val asStr = asString(raw)?.trim()
        if (asStr != null) {
            val norm = asStr.lowercase()
            if (norm == "all" || norm == "todos" || norm == "todas" || norm == "*") {
                return (9..16).toList()
            }
            return parseSingleChannelToken(norm)?.let { listOf(it) } ?: emptyList()
        }
        val list = asList(raw) ?: return emptyList()
        val out = LinkedHashSet<Int>()
        for (el in list) {
            val s = asString(el)?.trim()?.lowercase() ?: continue
            if (s == "all" || s == "todos" || s == "todas" || s == "*") {
                return (9..16).toList()
            }
            parseSingleChannelToken(s)?.let { out.add(it) }
        }
        return out.toList().sorted()
    }

    private fun parseSingleChannelToken(token: String): Int? {
        val direct = token.toIntOrNull()
        if (direct != null && direct in 9..16) return direct
        val extracted = Regex("(\\d{1,2})").find(token)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (extracted != null && extracted in 9..16) return extracted
        return when {
            token.contains("rhythm 1") || token.contains("rhythm1") || token.contains("perc") -> 9
            token.contains("rhythm 2") || token.contains("rhythm2") || token.contains("bateria") || token.contains("drum") -> 10
            token.contains("bass") || token.contains("baixo") -> 11
            token.contains("chord 1") || token.contains("chord1") -> 12
            token.contains("chord 2") || token.contains("chord2") || token.contains("guit") || token.contains("viol") -> 13
            token.contains("pad") -> 14
            token.contains("phrase 1") || token.contains("phrase1") -> 15
            token.contains("phrase 2") || token.contains("phrase2") -> 16
            else -> null
        }
    }

    private fun normalizeQuantizeGridLabel(raw: String): String {
        val norm = raw.trim().uppercase().replace(" ", "")
        return when {
            norm == "1/4" || norm == "4" || norm.contains("SEMINIMA") -> "1/4"
            norm == "1/8T" || norm == "8T" -> "1/8T"
            norm == "1/8" || norm == "8" || norm.contains("COLCHEIA") -> "1/8"
            norm == "1/16T" || norm == "16T" || norm.contains("TERCINA") -> "1/16T"
            norm == "1/32" || norm == "32" || norm.contains("FUSA") -> "1/32"
            else -> "1/16"
        }
    }

    internal fun extractExplicitTimeSigFromPrompt(userPrompt: String): Pair<Int, Int>? {
        val text = userPrompt.trim()
        if (text.isEmpty()) return null
        val match = Regex("""(?i)(?:compasso|f[óo]rmula|em)\s*([2-9]|1[0-2])\s*/\s*(2|4|8)\b""")
            .find(text)
            ?: Regex("""(?<!\d)([2-9]|1[0-2])\s*/\s*(2|4|8)(?!\d)""").find(text)
        if (match != null) {
            val num = match.groupValues[1].toIntOrNull()?.coerceIn(2, 12) ?: return null
            val den = match.groupValues[2].toIntOrNull() ?: return null
            if (den == 2 || den == 4 || den == 8) {
                return num to den
            }
        }
        return null
    }

    private fun extractExplicitBpmFromPrompt(userPrompt: String): Float? {
        val text = userPrompt.trim()
        if (text.isEmpty()) return null
        val patterns = listOf(
            Regex("""(?i)\bbpm\s*[:=]?\s*(\d{2,3})\b"""),
            Regex("""(?i)\b(\d{2,3})\s*bpm\b"""),
            Regex("""(?i)\bandamento\s*(?:de\s*)?(\d{2,3})\b"""),
            Regex("""(?i)\btempo\s*(?:de\s*)?(\d{2,3})\b""")
        )
        for (regex in patterns) {
            val match = regex.find(text)?.groupValues?.getOrNull(1)?.toFloatOrNull()
            if (match != null && match in 40f..240f) {
                return match
            }
        }
        return null
    }
}
