package com.example.ui.ai

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.ai.AiApplyMode
import com.example.domain.ai.AiStyleContextBuilder
import com.example.domain.ai.AiStyleGenerationState
import com.example.domain.ai.AiStyleSanitizerAndApplier
import com.example.domain.ai.AiStyleScope
import com.example.domain.ai.DeepSeekStyleClient
import com.example.domain.ai.GeneratedStylePlan
import com.example.domain.ai.MissingDeepSeekApiKeyException
import com.example.domain.ai.ReferenceAudioAnalyzer
import com.example.domain.ai.ReferenceAudioProfile
import com.example.domain.ai.ReferenceStyleMidiAnalyzer
import com.example.domain.ai.ReferenceStyleMidiProfile
import com.example.domain.ai.ReferenceStyleMode
import com.example.domain.soundfont.model.SoundOutputEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

data class AiStyleStudioUiState(
    val promptText: String = "",
    val selectedScope: AiStyleScope = AiStyleScope.FULL,
    val autoSendVoice: Boolean = true,
    val isListeningVoice: Boolean = false,
    val voiceStatusMessage: String? = null,
    val referenceAudio: ReferenceAudioProfile? = null,
    val isAnalyzingAudio: Boolean = false,
    val audioStatusMessage: String? = null,
    val referenceStyleMidi: ReferenceStyleMidiProfile? = null,
    val referenceStyleMode: ReferenceStyleMode = ReferenceStyleMode.CLONE_EXACT,
    val isAnalyzingStyleMidi: Boolean = false,
    val styleMidiStatusMessage: String? = null,
    val useRecordedGrooveDna: Boolean = false,
    val apiKeyConfigured: Boolean = false,
    val generationState: AiStyleGenerationState = AiStyleGenerationState.Idle,
    val history: List<GeneratedStylePlan> = emptyList(),
    val appliedBannerMessage: String? = null
)

class AiStyleStudioViewModel(
    private val client: DeepSeekStyleClient = DeepSeekStyleClient()
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        AiStyleStudioUiState(apiKeyConfigured = client.isApiKeyConfigured())
    )
    val uiState: StateFlow<AiStyleStudioUiState> = _uiState.asStateFlow()

    private var activeGenerationJob: Job? = null
    private var audioAnalysisJob: Job? = null
    private var styleMidiAnalysisJob: Job? = null

    fun updatePrompt(text: String) {
        _uiState.update {
            it.copy(
                promptText = text.take(500),
                voiceStatusMessage = null
            )
        }
    }

    fun applyQuickPrompt(prompt: String, targetScope: AiStyleScope? = null, enableGrooveDna: Boolean? = null) {
        _uiState.update {
            it.copy(
                promptText = prompt,
                selectedScope = targetScope ?: it.selectedScope,
                useRecordedGrooveDna = enableGrooveDna ?: it.useRecordedGrooveDna,
                voiceStatusMessage = null,
                appliedBannerMessage = null
            )
        }
    }

    fun setScope(scope: AiStyleScope) {
        _uiState.update { it.copy(selectedScope = scope) }
    }

    fun setAutoSendVoice(enabled: Boolean) {
        _uiState.update { it.copy(autoSendVoice = enabled) }
    }

    fun setUseRecordedGrooveDna(enabled: Boolean) {
        _uiState.update { it.copy(useRecordedGrooveDna = enabled) }
    }

    fun setReferenceStyleMode(mode: ReferenceStyleMode) {
        _uiState.update { state ->
            val ref = state.referenceStyleMidi
            val updatedPrompt = if (ref != null && (state.promptText.isBlank() || state.promptText.contains(ref.fileName))) {
                buildDefaultPromptForReference(ref, mode)
            } else {
                state.promptText
            }
            state.copy(
                referenceStyleMode = mode,
                promptText = updatedPrompt
            )
        }
    }

    fun setListeningVoice(listening: Boolean, statusMessage: String? = null) {
        _uiState.update {
            it.copy(
                isListeningVoice = listening,
                voiceStatusMessage = statusMessage
            )
        }
    }

    fun loadReferenceStyleOrMidi(context: Context, uri: Uri) {
        styleMidiAnalysisJob?.cancel()
        styleMidiAnalysisJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isAnalyzingStyleMidi = true,
                    styleMidiStatusMessage = "Lendo arquivo Style/MIDI (seções, notas, velocity e micro-timing)…"
                )
            }
            val profile = ReferenceStyleMidiAnalyzer.analyzeUri(context.applicationContext, uri)
            if (profile != null) {
                _uiState.update { state ->
                    val mode = state.referenceStyleMode
                    val autoPrompt = if (state.promptText.isBlank()) {
                        buildDefaultPromptForReference(profile, mode)
                    } else {
                        state.promptText
                    }
                    val targetScope = if (state.selectedScope == AiStyleScope.VOICES_ONLY ||
                        state.selectedScope == AiStyleScope.REFINE_CURRENT
                    ) {
                        AiStyleScope.FULL
                    } else {
                        state.selectedScope
                    }
                    state.copy(
                        referenceStyleMidi = profile,
                        selectedScope = targetScope,
                        isAnalyzingStyleMidi = false,
                        styleMidiStatusMessage = null,
                        promptText = autoPrompt
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isAnalyzingStyleMidi = false,
                        styleMidiStatusMessage = "Não foi possível ler este arquivo. Selecione um arquivo Style (.sty, .prs, .sst) ou MIDI (.mid, .midi) válido."
                    )
                }
            }
        }
    }

    fun clearReferenceStyleOrMidi() {
        styleMidiAnalysisJob?.cancel()
        _uiState.update {
            it.copy(
                referenceStyleMidi = null,
                isAnalyzingStyleMidi = false,
                styleMidiStatusMessage = null
            )
        }
    }

    /**
     * Converte e clona instantaneamente o arquivo .sty/.mid carregado para a estrutura de 8 pistas do app
     * mantendo 100% das notas, velocities humanas, micro-timing e seções originais (sem precisar aguardar IA).
     */
    fun cloneReferenceStyleDirectly() {
        val current = _uiState.value
        val ref = current.referenceStyleMidi ?: return
        activeGenerationJob?.cancel()
        val snapshot = AiStyleContextBuilder.captureLiveSnapshot(
            referenceAudio = current.referenceAudio,
            referenceStyleMidi = ref,
            referenceStyleMode = ReferenceStyleMode.CLONE_EXACT
        )
        val plan = ref.toExactClonePlan(
            snapshot = snapshot,
            userPrompt = current.promptText.trim().ifBlank { "Cópia exata de ${ref.fileName}" }
        )
        _uiState.update { state ->
            val updatedHistory = (listOf(plan) + state.history.filterNot { it.id == plan.id }).take(6)
            state.copy(
                generationState = AiStyleGenerationState.Success(plan = plan, applied = false),
                history = updatedHistory,
                appliedBannerMessage = null
            )
        }
    }

    fun loadReferenceAudio(context: Context, uri: Uri) {
        audioAnalysisJob?.cancel()
        audioAnalysisJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isAnalyzingAudio = true,
                    audioStatusMessage = "Analisando BPM, swing e levada da música (baixo uso de RAM)…"
                )
            }
            val profile = ReferenceAudioAnalyzer.analyzeUri(context.applicationContext, uri)
            if (profile != null) {
                _uiState.update { state ->
                    val autoPrompt = if (state.promptText.isBlank()) {
                        "Crie um ritmo completo baseado na música \"${profile.fileName}\" (${profile.detectedBpm.roundToInt()} BPM), mantendo o mesmo groove e swing."
                    } else {
                        state.promptText
                    }
                    state.copy(
                        referenceAudio = profile,
                        isAnalyzingAudio = false,
                        audioStatusMessage = null,
                        promptText = autoPrompt
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isAnalyzingAudio = false,
                        audioStatusMessage = "Não foi possível ler este arquivo de áudio. Selecione um arquivo MP3, WAV ou M4A válido."
                    )
                }
            }
        }
    }

    fun clearReferenceAudio() {
        audioAnalysisJob?.cancel()
        _uiState.update {
            it.copy(
                referenceAudio = null,
                isAnalyzingAudio = false,
                audioStatusMessage = null
            )
        }
    }

    fun startRefiningCurrentStyle() {
        _uiState.update {
            it.copy(
                selectedScope = AiStyleScope.REFINE_CURRENT,
                promptText = "",
                voiceStatusMessage = null,
                appliedBannerMessage = "Modo Ajustar Atual ativo: peça qualquer comando (ex: quantizar baixo ou todos os canais, mudar BPM/compasso, editar bateria, mais reverb ou escolher instrumento mão esq/dir)."
            )
        }
    }

    fun onVoiceResult(spokenText: String) {
        val cleaned = spokenText.trim()
        if (cleaned.isEmpty()) {
            _uiState.update { it.copy(isListeningVoice = false, voiceStatusMessage = null) }
            return
        }
        val shouldAutoSend = _uiState.value.autoSendVoice
        _uiState.update {
            it.copy(
                promptText = cleaned.take(500),
                isListeningVoice = false,
                voiceStatusMessage = "Voz capturada: \"$cleaned\""
            )
        }
        if (shouldAutoSend) {
            generateStyle()
        }
    }

    fun generateStyle() {
        val current = _uiState.value
        val refStyle = current.referenceStyleMidi
        val isCloneMode = refStyle != null &&
            current.referenceStyleMode == ReferenceStyleMode.CLONE_EXACT &&
            (current.selectedScope == AiStyleScope.FULL || current.selectedScope == AiStyleScope.ESSENTIAL)

        val prompt = current.promptText.trim().ifEmpty {
            if (isCloneMode && refStyle != null) {
                buildDefaultPromptForReference(refStyle, ReferenceStyleMode.CLONE_EXACT)
            } else ""
        }
        if (prompt.isEmpty()) {
            _uiState.update {
                it.copy(
                    generationState = AiStyleGenerationState.Error(
                        "Digite ou fale pelo microfone o que você deseja criar ou ajustar."
                    )
                )
            }
            return
        }

        activeGenerationJob?.cancel()
        activeGenerationJob = viewModelScope.launch {
            val includeCurrentStyle = current.selectedScope == AiStyleScope.COMPLETE_CURRENT ||
                current.selectedScope == AiStyleScope.REFINE_CURRENT ||
                current.useRecordedGrooveDna
            val initialMsg = when {
                isCloneMode -> "Preparando cópia exata de \"${refStyle?.fileName}\" e analisando ondas SoundFont…"
                current.selectedScope == AiStyleScope.COMPLETE_CURRENT ->
                    "Lendo suas pistas gravadas, velocity ao vivo, swing real e ondas SoundFont (Zero-RAM)…"
                current.selectedScope == AiStyleScope.REFINE_CURRENT ->
                    "Inspecionando o ritmo atual e banco de timbres/DSPs para ajuste cirúrgico…"
                current.selectedScope == AiStyleScope.VOICES_ONLY ->
                    "Lendo banco de SoundFonts, MultiVoices e DSPs…"
                current.useRecordedGrooveDna ->
                    "Extraindo DNA de velocity/intensidade da sua gravação e ondas SoundFont…"
                else -> "Lendo ondas dos SoundFonts em disco (Zero-RAM) e banco de DSPs…"
            }
            _uiState.update {
                it.copy(
                    appliedBannerMessage = null,
                    generationState = AiStyleGenerationState.Loading(initialMsg)
                )
            }
            try {
                val snapshot = AiStyleContextBuilder.captureLiveSnapshotWithWaveforms(
                    userPrompt = prompt,
                    referenceAudio = current.referenceAudio,
                    referenceStyleMidi = refStyle,
                    referenceStyleMode = current.referenceStyleMode,
                    useRecordedGrooveDna = current.useRecordedGrooveDna,
                    includeCurrentStyle = includeCurrentStyle
                )
                val waveInfo = if (snapshot.analyzedFromDiskCount > 0) {
                    "${snapshot.analyzedFromDiskCount} ondas SF2 analisadas"
                } else {
                    when (snapshot.soundOutputEngine) {
                        SoundOutputEngine.SOUNDFONT_INTERNAL ->
                            "${snapshot.soundFontVoices.size} SoundFonts indexados"
                        SoundOutputEngine.YAMAHA_HARDWARE ->
                            "banco PSR-S750 (${snapshot.yamahaInstruments.size + snapshot.yamahaDrumKits.size} vozes)"
                        SoundOutputEngine.HYBRID_BOTH ->
                            "SoundFonts + PSR-S750"
                    }
                }
                _uiState.update {
                    it.copy(
                        generationState = AiStyleGenerationState.Loading(
                            "DeepSeek trabalhando em ${current.selectedScope.labelPt.lowercase()} ($waveInfo)…"
                        )
                    )
                }
                val plan = client.generateStyle(
                    userPrompt = prompt,
                    scope = current.selectedScope,
                    snapshot = snapshot,
                    onProgress = { stageMsg ->
                        _uiState.update { s ->
                            if (s.generationState is AiStyleGenerationState.Loading) {
                                s.copy(generationState = AiStyleGenerationState.Loading(stageMsg))
                            } else {
                                s
                            }
                        }
                    }
                )
                _uiState.update { state ->
                    val updatedHistory = (listOf(plan) + state.history.filterNot { it.id == plan.id }).take(6)
                    state.copy(
                        generationState = AiStyleGenerationState.Success(plan = plan, applied = false),
                        history = updatedHistory
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: MissingDeepSeekApiKeyException) {
                _uiState.update {
                    it.copy(
                        apiKeyConfigured = false,
                        generationState = AiStyleGenerationState.Error(
                            message = "Chave DEEPSEEK_API_KEY não configurada. Adicione sua chave da DeepSeek no painel Secrets do AI Studio e recompile.",
                            isMissingApiKey = true
                        )
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        generationState = AiStyleGenerationState.Error(
                            message = e.message?.take(260) ?: "Não foi possível gerar o ritmo. Verifique sua conexão e tente novamente."
                        )
                    )
                }
            }
        }
    }

    fun cancelGeneration() {
        activeGenerationJob?.cancel()
        activeGenerationJob = null
        _uiState.update { it.copy(generationState = AiStyleGenerationState.Idle) }
    }

    fun applyPlan(
        plan: GeneratedStylePlan,
        startPlayback: Boolean,
        context: Context? = null
    ) {
        AiStyleSanitizerAndApplier.applyToApp(
            plan = plan,
            startPlayback = startPlayback,
            context = context
        )
        val comboSaved = plan.livePerformance?.bankSave?.saveCustomMultiVoiceName
        val banner = buildString {
            when (plan.applyMode) {
                AiApplyMode.SURGICAL_PATCH -> {
                    append("Ajuste \"${plan.styleName}\" aplicado ao ritmo atual preservando o restante intacto!")
                }
                AiApplyMode.COMPLETE_PRESERVE_USER_TRACKS -> {
                    val kept = plan.preservedUserChannels.sorted().joinToString(", ") { "CH$it" }
                    append("Ritmo \"${plan.styleName}\" completado! Pistas preservadas: $kept.")
                }
                AiApplyMode.VOICES_ONLY -> {
                    append("Vozes e harmonia \"${plan.styleName}\" aplicadas ao teclado!")
                }
                AiApplyMode.REPLACE_FULL -> {
                    append("Estilo \"${plan.styleName}\" (${plan.bpm.toInt()} BPM • ${plan.timeSigNumerator}/${plan.timeSigDenominator} • ${plan.arrangerEngine.shortLabel}) aplicado!")
                }
            }
            if (plan.quantizeActions.isNotEmpty()) {
                val qSummary = plan.quantizeActions.joinToString(", ") { qa ->
                    val chTag = if (qa.channels.size >= 8) "todos os canais" else qa.channels.joinToString("/") { "CH$it" }
                    "$chTag (${qa.grid})"
                }
                append(" Quantizado: $qSummary.")
            }
            if (plan.channelActions.isNotEmpty()) {
                append(" ${plan.channelActions.size} ação(ões) de canal aplicada(s).")
            }
            if (!comboSaved.isNullOrBlank()) {
                append(" Combinação \"$comboSaved\" salva em Combos Usuário.")
            }
        }
        _uiState.update { state ->
            val currentSuccess = state.generationState as? AiStyleGenerationState.Success
            state.copy(
                generationState = if (currentSuccess?.plan?.id == plan.id) {
                    currentSuccess.copy(applied = true)
                } else {
                    AiStyleGenerationState.Success(plan = plan, applied = true)
                },
                appliedBannerMessage = banner
            )
        }
    }

    fun selectHistoryPlan(plan: GeneratedStylePlan) {
        _uiState.update {
            it.copy(
                promptText = plan.userPrompt,
                generationState = AiStyleGenerationState.Success(plan = plan, applied = false),
                appliedBannerMessage = null
            )
        }
    }

    private fun buildDefaultPromptForReference(
        profile: ReferenceStyleMidiProfile,
        mode: ReferenceStyleMode
    ): String = when (mode) {
        ReferenceStyleMode.CLONE_EXACT ->
            "Copie exatamente a estrutura de \"${profile.fileName}\" (${profile.bpm.roundToInt()} BPM) para o app escolhendo os melhores SoundFonts/timbres, mixagem e DSPs profissionais."
        ReferenceStyleMode.INSPIRED_BY_REF ->
            "Crie um ritmo original completo baseado na lógica, groove e dinâmica de velocity do arquivo \"${profile.fileName}\" (${profile.bpm.roundToInt()} BPM), com todas as variações e viradas."
    }
}
