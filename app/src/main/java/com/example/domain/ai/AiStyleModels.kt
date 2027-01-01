package com.example.domain.ai

import com.example.ArrangerEngineType
import com.example.RightHandHarmonyEffectMode
import com.example.StyleSection
import com.example.YamahaVoice
import com.example.domain.preset.MultiVoiceLayerMode
import com.example.domain.soundfont.model.SoundFontVoice
import com.example.domain.soundfont.model.SoundOutputEngine

enum class AiStyleScope(val labelPt: String, val sections: List<StyleSection>) {
    FULL(
        labelPt = "Estilo Completo",
        sections = listOf(
            StyleSection.INTRO_A,
            StyleSection.MAIN_A,
            StyleSection.MAIN_B,
            StyleSection.MAIN_C,
            StyleSection.MAIN_D,
            StyleSection.FILL_A,
            StyleSection.FILL_B,
            StyleSection.FILL_C,
            StyleSection.FILL_D,
            StyleSection.BREAK,
            StyleSection.ENDING_A
        )
    ),
    ESSENTIAL(
        labelPt = "Variações + Viradas",
        sections = listOf(
            StyleSection.MAIN_A,
            StyleSection.MAIN_B,
            StyleSection.MAIN_C,
            StyleSection.MAIN_D,
            StyleSection.FILL_A,
            StyleSection.FILL_B,
            StyleSection.FILL_C,
            StyleSection.FILL_D,
            StyleSection.BREAK
        )
    ),
    COMPLETE_CURRENT(
        labelPt = "Completar Ritmo",
        sections = listOf(
            StyleSection.MAIN_A,
            StyleSection.MAIN_B,
            StyleSection.MAIN_C,
            StyleSection.MAIN_D,
            StyleSection.FILL_A,
            StyleSection.FILL_B,
            StyleSection.FILL_C,
            StyleSection.FILL_D,
            StyleSection.BREAK
        )
    ),
    REFINE_CURRENT(
        labelPt = "Ajustar Atual",
        sections = emptyList()
    ),
    VOICES_ONLY(
        labelPt = "Vozes / MultiVoice",
        sections = emptyList()
    )
}

/**
 * Define exatamente como o plano da IA será aplicado ao MidiRhythmState:
 * - REPLACE_FULL: cria um estilo novo do zero (substitui todas as seções/tracks de ritmo)
 * - COMPLETE_PRESERVE_USER_TRACKS: mantém intactas as tracks que o músico gravou manualmente e preenche apenas as vazias/seções faltantes
 * - SURGICAL_PATCH: aplica apenas os campos/tracks/seções/DSPs/bateria explicitamente alterados pelo pedido do músico
 * - VOICES_ONLY: altera apenas vozes ao vivo/MultiVoices/harmonia sem mexer no ritmo
 */
enum class AiApplyMode {
    REPLACE_FULL,
    COMPLETE_PRESERVE_USER_TRACKS,
    SURGICAL_PATCH,
    VOICES_ONLY
}

/**
 * Como o agente trata um arquivo de referência Style (.sty/.prs/.sst) ou MIDI (.mid/.midi) carregado:
 * - CLONE_EXACT: copia fielmente notas, velocidades, micro-timing e seções para a estrutura de 8 pistas do app
 *   (com mapeamento inteligente de SoundFonts/DSPs e ajustes opcionais via IA).
 * - INSPIRED_BY_REF: envia o groove, lógica harmônica e DNA de velocity da referência para o DeepSeek criar um ritmo novo inspirado nela.
 */
enum class ReferenceStyleMode(val labelPt: String) {
    CLONE_EXACT("Copiar Exato p/ App"),
    INSPIRED_BY_REF("Criar Baseado na Ref.")
}

data class AiEngineTuningSuggestion(
    val korgCloseVoicing: Boolean? = null,
    val korgBassToLowest: Boolean? = null,
    val korgOctaveBass: Boolean? = null,
    val korgWrapAroundKey: Int? = null,
    val ketronRiffMode: Boolean? = null,
    val ketronBassToLowest: Boolean? = null,
    val rolandBassInversion: Boolean? = null,
    val rolandCloseVoicing: Boolean? = null
)

data class AiMasterDspPlan(
    val reverbType: String? = null,
    val chorusType: String? = null,
    val dsp1Type: String? = null
) {
    val hasAnySetting: Boolean
        get() = !reverbType.isNullOrBlank() || !chorusType.isNullOrBlank() || !dsp1Type.isNullOrBlank()
}

data class AiDrumKeyTuning(
    val note: Int,
    val pitchCoarse: Int = 64,
    val pitchFine: Int = 64,
    val level: Int = 127,
    val pan: Int = 64,
    val reverb: Int = 16,
    val chorus: Int = 0
)

/**
 * Configuração de uma camada ao vivo do teclado:
 * slot 1 = Right 1, slot 2 = Right 2, slot 3 = Left, slot 4 = Right 3 (V4).
 */
data class AiLiveVoiceSlotPlan(
    val slot: Int, // 1..4
    val enabled: Boolean,
    val layerMode: MultiVoiceLayerMode,
    val soundFontVoice: SoundFontVoice?,
    val yamahaVoice: YamahaVoice,
    val volume: Int = 105,
    val pan: Int = 64,
    val reverb: Int = 36,
    val chorus: Int = 0,
    val dsp: Int = 0,
    val octaveShift: Int = 0
) {
    val slotLabelPt: String
        get() = when (slot) {
            1 -> "Right 1"
            2 -> "Right 2"
            3 -> "Left"
            else -> "Right 3 (V4)"
        }
}

data class AiHarmonyPlan(
    val effectMode: RightHandHarmonyEffectMode = RightHandHarmonyEffectMode.OFF,
    val closeHarmony: Boolean = false,
    val wideHarmony: Boolean = false,
    val vocalHarmony3: Boolean = false,
    val harmonyVolumePercent: Int = 75,
    val strumDelayMs: Int = 18,
    val echoSubdivision: Int = 8
)

data class AiBankSaveRequest(
    val saveCustomMultiVoiceName: String? = null,
    val registrationBankIndex: Int? = null, // 0..3 (A..D)
    val registrationSlotIndex: Int? = null, // 0..7 (1..8)
    val registrationName: String? = null
)

data class AiLivePerformancePlan(
    val presetMultiVoiceId: Int? = null,
    val presetMultiVoiceName: String? = null,
    val splitPoint: Int? = null,
    val voices: List<AiLiveVoiceSlotPlan> = emptyList(),
    val harmony: AiHarmonyPlan? = null,
    val bankSave: AiBankSaveRequest? = null
) {
    val hasAnySetting: Boolean
        get() = voices.isNotEmpty() || harmony != null || presetMultiVoiceId != null || bankSave != null || splitPoint != null
}

data class GeneratedNoteEvent(
    val tick: Int,
    val note: Int,
    val velocity: Int,
    val durationTicks: Int
)

data class GeneratedTrackPlan(
    val channel: Int, // 9..16 (1-based MIDI channel matching RhythmTrack.channel)
    val roleName: String,
    val isDrum: Boolean,
    val soundFontVoice: SoundFontVoice?,
    val yamahaVoice: YamahaVoice,
    val volume: Int,
    val pan: Int,
    val reverb: Int,
    val chorus: Int,
    val dsp: Int = 0,
    val ntr: Int,
    val ntt: Int,
    val highKey: Int
)

/**
 * Patch cirúrgico para uma única pista no modo REFINE_CURRENT ("mude a guitarra", "mais reverb na caixa", etc.).
 * Apenas campos não-nulos são aplicados sobre a pista atual.
 */
data class AiTrackPatch(
    val channel: Int,
    val soundFontVoice: SoundFontVoice? = null,
    val yamahaVoice: YamahaVoice? = null,
    val changeVoice: Boolean = false,
    val volume: Int? = null,
    val pan: Int? = null,
    val reverb: Int? = null,
    val chorus: Int? = null,
    val dsp: Int? = null
)

data class AiQuantizeAction(
    val channels: List<Int>, // 9..16 (todos os 8 canais quando "ALL")
    val grid: String = "1/16", // "1/4", "1/8", "1/16", "1/32", "1/8T", "1/16T"
    val swingPercent: Int = 50, // 50..68
    val strengthPercent: Int = 100, // 1..100
    val sections: List<StyleSection>? = null // null = todas as seções
)

data class AiChannelAction(
    val channel: Int, // 9..16
    val mute: Boolean? = null,
    val clearNotes: Boolean = false,
    val transposeSemitones: Int = 0, // -24..+24 (somente canais melódicos 11..16)
    val velocityScalePercent: Int? = null, // 40..160
    val humanize: Boolean = false,
    val sections: List<StyleSection>? = null // null = todas as seções
)

data class GeneratedSectionPlan(
    val section: StyleSection,
    val measures: Int,
    val notesByChannel: Map<Int, List<GeneratedNoteEvent>>
)

data class GeneratedStylePlan(
    val id: String,
    val styleName: String,
    val userPrompt: String,
    val summaryPt: String,
    val bpm: Float,
    val bpmExplicitlyChanged: Boolean = true,
    val timeSigNumerator: Int,
    val timeSigDenominator: Int,
    val timeSigExplicitlyChanged: Boolean = false,
    val sectionMeasuresOverrides: Map<StyleSection, Int> = emptyMap(),
    val soundOutputEngine: SoundOutputEngine,
    val arrangerEngine: ArrangerEngineType,
    val arrangerEngineExplicitlyChanged: Boolean = true,
    val engineTuning: AiEngineTuningSuggestion,
    val masterDsp: AiMasterDspPlan = AiMasterDspPlan(),
    val drumSetup: Map<Int, List<AiDrumKeyTuning>> = emptyMap(), // key = 1-based drum channel (9 or 10)
    val tracks: List<GeneratedTrackPlan> = emptyList(),
    val trackPatches: List<AiTrackPatch> = emptyList(),
    val quantizeActions: List<AiQuantizeAction> = emptyList(),
    val channelActions: List<AiChannelAction> = emptyList(),
    val targetActiveSection: StyleSection? = null,
    val sections: Map<StyleSection, GeneratedSectionPlan> = emptyMap(),
    val livePerformance: AiLivePerformancePlan? = null,
    val applyMode: AiApplyMode = AiApplyMode.REPLACE_FULL,
    val preservedUserChannels: Set<Int> = emptySet(),
    val analyzedSoundFontCount: Int = 0,
    val referenceSongName: String? = null,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    val hasRhythmSections: Boolean
        get() = sections.isNotEmpty()

    val hasAnyPatchOrRhythmChange: Boolean
        get() = sections.isNotEmpty() || trackPatches.isNotEmpty() || drumSetup.isNotEmpty() ||
            masterDsp.hasAnySetting || bpmExplicitlyChanged || arrangerEngineExplicitlyChanged ||
            timeSigExplicitlyChanged || sectionMeasuresOverrides.isNotEmpty() ||
            quantizeActions.isNotEmpty() || channelActions.isNotEmpty() || targetActiveSection != null

    val totalNoteCount: Int
        get() = sections.values.sumOf { sec -> sec.notesByChannel.values.sumOf { it.size } }

    val totalDrumKeyTunings: Int
        get() = drumSetup.values.sumOf { it.size }
}

sealed class AiStyleGenerationState {
    data object Idle : AiStyleGenerationState()
    data class Loading(val statusMessage: String) : AiStyleGenerationState()
    data class Success(val plan: GeneratedStylePlan, val applied: Boolean = false) : AiStyleGenerationState()
    data class Error(val message: String, val isMissingApiKey: Boolean = false) : AiStyleGenerationState()
}
