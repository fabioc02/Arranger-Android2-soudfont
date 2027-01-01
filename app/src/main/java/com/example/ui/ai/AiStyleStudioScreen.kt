package com.example.ui.ai

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.InstrumentDatabase
import com.example.MidiState
import com.example.R
import com.example.domain.ai.AiApplyMode
import com.example.domain.ai.AiStyleGenerationState
import com.example.domain.ai.AiStyleScope
import com.example.domain.ai.CurrentStyleInspector
import com.example.domain.ai.GeneratedStylePlan
import com.example.domain.ai.ReferenceStyleMode
import com.example.domain.soundfont.model.SoundOutputEngine

private data class QuickPromptSuggestion(
    val label: String,
    val prompt: String,
    val scope: AiStyleScope? = null,
    val enableGrooveDna: Boolean? = null
)

private val QUICK_PROMPTS = listOf(
    QuickPromptSuggestion(
        label = "Criar c/ Pegada do Meu Baixo",
        prompt = "Crie um ritmo completo ao vivo usando o padrão, velocity, intensidade e pegada do baixo/pistas que gravei no Criador, gravando o baixo e demais instrumentos com a mesma dinâmica expressiva (sem som de MIDI flat).",
        scope = AiStyleScope.FULL,
        enableGrooveDna = true
    ),
    QuickPromptSuggestion(
        label = "Completar Meu Ritmo",
        prompt = "Complete o ritmo que gravei mantendo exatamente minhas pistas gravadas, minha velocity e o meu swing, preenchendo as pistas faltantes, variações, viradas e aplicando reverb/DSP equilibrado.",
        scope = AiStyleScope.COMPLETE_CURRENT
    ),
    QuickPromptSuggestion(
        label = "Quantizar Baixo 1/16",
        prompt = "Quantize o canal do Baixo (CH 11) em 1/16 com swing leve de 54% em todas as seções sem mexer nos timbres.",
        scope = AiStyleScope.REFINE_CURRENT
    ),
    QuickPromptSuggestion(
        label = "Quantizar Todos Canais",
        prompt = "Quantize todos os canais do ritmo atual em 1/16 com precisão firme de 100% mantendo a dinâmica humana.",
        scope = AiStyleScope.REFINE_CURRENT
    ),
    QuickPromptSuggestion(
        label = "Ritmo 3/4 + Mão Esq/Dir",
        prompt = "Crie uma valsa romântica em 92 BPM no compasso 3/4 com bateria limpa e escolha um piano quente na mão direita e baixo macio na mão esquerda.",
        scope = AiStyleScope.FULL
    ),
    QuickPromptSuggestion(
        label = "+Reverb e Mudar Guitarra",
        prompt = "Coloque mais reverb Hall 2 no ritmo atual e mude a guitarra da track Chord 2 para um timbre mais limpo e brilhante.",
        scope = AiStyleScope.REFINE_CURRENT
    ),
    QuickPromptSuggestion(
        label = "Editar Bateria",
        prompt = "Edite a bateria (Rhythm 2) do ritmo atual deixando o bumbo mais encorpado e a caixa com ghost notes vivas sem alterar as outras pistas.",
        scope = AiStyleScope.REFINE_CURRENT
    ),
    QuickPromptSuggestion(
        label = "Forró Calcinha Preta",
        prompt = "Crie um ritmo de forró romântico eletrônico com base nas músicas da banda Calcinha Preta, aplicando reverb e DSPs profissionais, com todas as variações e viradas.",
        scope = AiStyleScope.FULL
    ),
    QuickPromptSuggestion(
        label = "Forró Lady in Red",
        prompt = "Pesquise sobre a música Lady in Red e crie um ritmo de forró romântico baseado nela, com pad envolvente, guitarra limpa, baixo quente e todas as variações e viradas.",
        scope = AiStyleScope.FULL
    ),
    QuickPromptSuggestion(
        label = "Piseiro Korg Pa 138",
        prompt = "Crie um style de piseiro animado em 138 BPM utilizando o motor de arranjos da Korg, com grave marcante, teclado piseiro, bateria limpa e todas as variações e viradas.",
        scope = AiStyleScope.FULL
    ),
    QuickPromptSuggestion(
        label = "Vozes Ao Vivo + Dueto",
        prompt = "Configure Right 1 com sanfona brilhante, Right 2 com strings quentes em volume suave, Left com baixo quente, ative efeito de harmonia Dueto e salve no banco de combinações como Forró Ao Vivo.",
        scope = AiStyleScope.VOICES_ONLY
    )
)

@Composable
fun AiStyleStudioScreen(
    onOpenCreator: () -> Unit,
    onOpenArranger: () -> Unit,
    viewModel: AiStyleStudioViewModel = viewModel()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    val soundOutputEngine = MidiState.soundOutputEngine
    val activeArrangerEngine = MidiState.activeArrangerEngine
    val sfCount = MidiState.soundFontRepository.availableVoices.size
    val yamahaCount = InstrumentDatabase.instruments.size + InstrumentDatabase.drumKits.size

    // Zero-permission SAF Audio Picker (MP3, WAV, M4A, OGG) — Google Play Policy compliant
    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.loadReferenceAudio(context, uri)
        }
    }

    // Zero-permission SAF Style (.sty/.prs/.sst) & MIDI (.mid/.midi) Picker — Google Play Policy compliant
    val styleMidiPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.loadReferenceStyleOrMidi(context, uri)
        }
    }

    // On-device SpeechRecognizer fallback (used only if system voice dialog activity is unavailable)
    val speechRecognizerHolder = remember { arrayOfNulls<SpeechRecognizer>(1) }
    DisposableEffect(Unit) {
        onDispose {
            runCatching { speechRecognizerHolder[0]?.destroy() }
            speechRecognizerHolder[0] = null
        }
    }

    fun startDirectSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            viewModel.setListeningVoice(
                false,
                context.getString(R.string.ai_studio_error_mic_unavailable)
            )
            return
        }
        runCatching { speechRecognizerHolder[0]?.destroy() }
        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        speechRecognizerHolder[0] = recognizer
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                viewModel.setListeningVoice(true, context.getString(R.string.ai_studio_mic_listening))
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                viewModel.setListeningVoice(false, null)
            }
            override fun onError(error: Int) {
                viewModel.setListeningVoice(
                    false,
                    "Não foi possível captar sua voz agora (código $error). Tente novamente ou digite."
                )
            }
            override fun onResults(results: Bundle?) {
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val spoken = matches?.firstOrNull().orEmpty()
                viewModel.onVoiceResult(spoken)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!partial.isNullOrBlank()) {
                    viewModel.updatePrompt(partial)
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        viewModel.setListeningVoice(true, context.getString(R.string.ai_studio_mic_listening))
        recognizer.startListening(intent)
    }

    val recordAudioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startDirectSpeechRecognizer()
        } else {
            viewModel.setListeningVoice(false, context.getString(R.string.ai_studio_error_mic_denied))
        }
    }

    val voiceIntentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                .orEmpty()
            viewModel.onVoiceResult(spoken)
        } else {
            viewModel.setListeningVoice(false, null)
        }
    }

    fun triggerVoiceCapture() {
        if (uiState.isListeningVoice) {
            runCatching { speechRecognizerHolder[0]?.stopListening() }
            viewModel.setListeningVoice(false, null)
            return
        }
        val voiceIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
            putExtra(RecognizerIntent.EXTRA_PROMPT, context.getString(R.string.ai_studio_voice_prompt_hint))
        }
        try {
            voiceIntentLauncher.launch(voiceIntent)
        } catch (_: ActivityNotFoundException) {
            val hasPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (hasPerm) {
                startDirectSpeechRecognizer()
            } else {
                recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    val isGenerating = uiState.generationState is AiStyleGenerationState.Loading
    val colorScheme = MaterialTheme.colorScheme
    val showCurrentStyleStrip = uiState.selectedScope == AiStyleScope.COMPLETE_CURRENT ||
        uiState.selectedScope == AiStyleScope.REFINE_CURRENT

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        colorScheme.surface,
                        colorScheme.surfaceContainerLowest
                    )
                )
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 840.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 1. Header Card + Live Engine / Bank / Sandbox Status
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerHigh),
                    border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.55f))
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = colorScheme.primaryContainer,
                                modifier = Modifier.size(42.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_ai_sparkle),
                                        contentDescription = stringResource(R.string.tab_ai_studio),
                                        tint = colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.ai_studio_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.ai_studio_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        // Live bank, engine & sandbox badges
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val bankBadgeText = when (soundOutputEngine) {
                                SoundOutputEngine.SOUNDFONT_INTERNAL -> "SoundFonts ($sfCount timbres)"
                                SoundOutputEngine.YAMAHA_HARDWARE -> "PSR-S750 Interno ($yamahaCount vozes)"
                                SoundOutputEngine.HYBRID_BOTH -> "Híbrido ($sfCount SF2 + PSR-S750)"
                            }
                            StatusPill(
                                text = "Banco: $bankBadgeText",
                                containerColor = colorScheme.secondaryContainer,
                                contentColor = colorScheme.onSecondaryContainer
                            )
                            StatusPill(
                                text = "Motor: ${activeArrangerEngine.shortLabel}",
                                containerColor = Color(activeArrangerEngine.badgeColorHex).copy(alpha = 0.22f),
                                contentColor = colorScheme.onSurface
                            )
                            StatusPill(
                                text = stringResource(R.string.ai_studio_sandbox_badge),
                                containerColor = colorScheme.tertiaryContainer,
                                contentColor = colorScheme.onTertiaryContainer,
                                icon = {
                                    Icon(
                                        imageVector = Icons.Default.Lock,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = colorScheme.onTertiaryContainer
                                    )
                                },
                                modifier = Modifier.testTag("ai_sandbox_badge")
                            )
                        }
                    }
                }

                // Missing API key informational banner (no API key input UI per secret management policy)
                if (!uiState.apiKeyConfigured) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colorScheme.errorContainer.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, colorScheme.error.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = null,
                                tint = colorScheme.onErrorContainer,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = stringResource(R.string.ai_studio_error_missing_key),
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onErrorContainer
                            )
                        }
                    }
                }

                // 2. Prompt Input + Voice Microphone + Reference Song MP3/WAV + Scope Selector
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainer),
                    border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.45f))
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // 5 Mode Scope Selector Chips
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = uiState.selectedScope == AiStyleScope.FULL,
                                onClick = { viewModel.setScope(AiStyleScope.FULL) },
                                enabled = !isGenerating,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("ai_scope_full"),
                                label = { Text(stringResource(R.string.ai_studio_scope_full), fontSize = 12.sp) }
                            )
                            FilterChip(
                                selected = uiState.selectedScope == AiStyleScope.COMPLETE_CURRENT,
                                onClick = { viewModel.setScope(AiStyleScope.COMPLETE_CURRENT) },
                                enabled = !isGenerating,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("ai_scope_complete_current"),
                                label = { Text("Completar Ritmo", fontSize = 12.sp) }
                            )
                            FilterChip(
                                selected = uiState.selectedScope == AiStyleScope.REFINE_CURRENT,
                                onClick = { viewModel.setScope(AiStyleScope.REFINE_CURRENT) },
                                enabled = !isGenerating,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("ai_scope_refine_current"),
                                label = { Text("Ajustar Atual", fontSize = 12.sp) }
                            )
                            FilterChip(
                                selected = uiState.selectedScope == AiStyleScope.VOICES_ONLY,
                                onClick = { viewModel.setScope(AiStyleScope.VOICES_ONLY) },
                                enabled = !isGenerating,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("ai_scope_voices_only"),
                                label = { Text("Vozes / MultiVoice", fontSize = 12.sp) }
                            )
                            FilterChip(
                                selected = uiState.selectedScope == AiStyleScope.ESSENTIAL,
                                onClick = { viewModel.setScope(AiStyleScope.ESSENTIAL) },
                                enabled = !isGenerating,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("ai_scope_essential"),
                                label = { Text(stringResource(R.string.ai_studio_scope_essential), fontSize = 12.sp) }
                            )
                        }

                        val currentInspection = remember(uiState.selectedScope, uiState.generationState, uiState.useRecordedGrooveDna) {
                            CurrentStyleInspector.inspectCurrentStyle()
                        }

                        // Current recorded style summary banner when in COMPLETE_CURRENT or REFINE_CURRENT
                        AnimatedVisibility(visible = showCurrentStyleStrip) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colorScheme.secondaryContainer.copy(alpha = 0.65f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("ai_current_style_banner")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Build,
                                        contentDescription = null,
                                        tint = colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (uiState.selectedScope == AiStyleScope.COMPLETE_CURRENT) {
                                                "Suas pistas gravadas + velocity ao vivo serão preservadas 100%:"
                                            } else {
                                                "Ajuste cirúrgico (só altera o que você pedir):"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colorScheme.onSecondaryContainer
                                        )
                                        Text(
                                            text = currentInspection.summaryBadgePt(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colorScheme.onSecondaryContainer
                                        )
                                    }
                                }
                            }
                        }

                        // Live Velocity & Groove DNA Toggle (disponível em FULL/ESSENTIAL quando o músico gravou alguma pista como Baixo!)
                        val showGrooveDnaToggle = currentInspection.hasAnyRecordedNotes &&
                            (uiState.selectedScope == AiStyleScope.FULL || uiState.selectedScope == AiStyleScope.ESSENTIAL)
                        AnimatedVisibility(visible = showGrooveDnaToggle) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (uiState.useRecordedGrooveDna) {
                                    colorScheme.tertiaryContainer.copy(alpha = 0.78f)
                                } else {
                                    colorScheme.surfaceContainerHigh
                                },
                                border = BorderStroke(
                                    1.dp,
                                    if (uiState.useRecordedGrooveDna) colorScheme.tertiary.copy(alpha = 0.55f)
                                    else colorScheme.outlineVariant.copy(alpha = 0.45f)
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("ai_groove_dna_card")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stringResource(R.string.ai_studio_groove_dna_title),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = if (uiState.useRecordedGrooveDna) colorScheme.onTertiaryContainer else colorScheme.onSurface
                                        )
                                        Text(
                                            text = currentInspection.summaryBadgePt(),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (uiState.useRecordedGrooveDna) {
                                                colorScheme.onTertiaryContainer.copy(alpha = 0.9f)
                                            } else {
                                                colorScheme.onSurfaceVariant
                                            }
                                        )
                                        Text(
                                            text = stringResource(R.string.ai_studio_groove_dna_subtitle),
                                            style = MaterialTheme.typography.bodySmall,
                                            fontSize = 11.sp,
                                            color = if (uiState.useRecordedGrooveDna) {
                                                colorScheme.onTertiaryContainer.copy(alpha = 0.85f)
                                            } else {
                                                colorScheme.onSurfaceVariant
                                            }
                                        )
                                    }
                                    Switch(
                                        checked = uiState.useRecordedGrooveDna,
                                        onCheckedChange = viewModel::setUseRecordedGrooveDna,
                                        enabled = !isGenerating,
                                        modifier = Modifier.testTag("ai_use_groove_dna_switch")
                                    )
                                }
                            }
                        }

                        // Reference Style (.sty/.prs/.sst) or Standard MIDI (.mid/.midi) Importer & Mode Card
                        val refStyleMidi = uiState.referenceStyleMidi
                        if (refStyleMidi == null) {
                            OutlinedButton(
                                onClick = { styleMidiPickerLauncher.launch(arrayOf("*/*")) },
                                enabled = !isGenerating && !uiState.isAnalyzingStyleMidi,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("ai_load_style_midi_button")
                            ) {
                                if (uiState.isAnalyzingStyleMidi) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = uiState.styleMidiStatusMessage ?: "Lendo Style/MIDI…",
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.ai_studio_load_style_midi),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        } else {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colorScheme.secondaryContainer.copy(alpha = 0.78f),
                                border = BorderStroke(1.dp, colorScheme.secondary.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("ai_loaded_style_midi_card")
                            ) {
                                Column(
                                    modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 10.dp, end = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "Style/MIDI: ${refStyleMidi.fileName}",
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.Bold,
                                                color = colorScheme.onSecondaryContainer,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = refStyleMidi.formatCompactBadge(),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colorScheme.onSecondaryContainer.copy(alpha = 0.88f)
                                            )
                                        }
                                        IconButton(
                                            onClick = { viewModel.clearReferenceStyleOrMidi() },
                                            enabled = !isGenerating,
                                            modifier = Modifier.testTag("ai_clear_style_midi_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Clear,
                                                contentDescription = stringResource(R.string.ai_studio_clear_style_midi_cd),
                                                tint = colorScheme.onSecondaryContainer
                                            )
                                        }
                                    }

                                    // Mode Chips: Exact Clone vs Create Inspired by Reference
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        FilterChip(
                                            selected = uiState.referenceStyleMode == ReferenceStyleMode.CLONE_EXACT,
                                            onClick = { viewModel.setReferenceStyleMode(ReferenceStyleMode.CLONE_EXACT) },
                                            enabled = !isGenerating,
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("ai_ref_mode_clone_exact"),
                                            label = { Text(ReferenceStyleMode.CLONE_EXACT.labelPt, fontSize = 12.sp) }
                                        )
                                        FilterChip(
                                            selected = uiState.referenceStyleMode == ReferenceStyleMode.INSPIRED_BY_REF,
                                            onClick = { viewModel.setReferenceStyleMode(ReferenceStyleMode.INSPIRED_BY_REF) },
                                            enabled = !isGenerating,
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("ai_ref_mode_inspired"),
                                            label = { Text(ReferenceStyleMode.INSPIRED_BY_REF.labelPt, fontSize = 12.sp) }
                                        )
                                    }

                                    if (uiState.referenceStyleMode == ReferenceStyleMode.CLONE_EXACT) {
                                        OutlinedButton(
                                            onClick = { viewModel.cloneReferenceStyleDirectly() },
                                            enabled = !isGenerating,
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(end = 6.dp)
                                                .heightIn(min = 48.dp)
                                                .testTag("ai_clone_exact_now_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = "${stringResource(R.string.ai_studio_clone_exact_now)} (100% notas e velocity originais)",
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (!uiState.styleMidiStatusMessage.isNullOrBlank() && !uiState.isAnalyzingStyleMidi) {
                            Text(
                                text = uiState.styleMidiStatusMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.error
                            )
                        }

                        // Reference Song (MP3/WAV/M4A) Zero-RAM Analyzer Row
                        val refAudio = uiState.referenceAudio
                        if (refAudio == null) {
                            OutlinedButton(
                                onClick = { audioPickerLauncher.launch(arrayOf("audio/*")) },
                                enabled = !isGenerating && !uiState.isAnalyzingAudio,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("ai_load_audio_button")
                            ) {
                                if (uiState.isAnalyzingAudio) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = uiState.audioStatusMessage ?: "Analisando música…",
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "Carregar Música Referência (MP3 / WAV)",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        } else {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = colorScheme.primaryContainer.copy(alpha = 0.72f),
                                border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("ai_loaded_audio_card")
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Referência: ${refAudio.fileName}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Bold,
                                            color = colorScheme.onPrimaryContainer,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = refAudio.formatCompactBadge(),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                        )
                                    }
                                    IconButton(
                                        onClick = { viewModel.clearReferenceAudio() },
                                        enabled = !isGenerating,
                                        modifier = Modifier.testTag("ai_clear_audio_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Clear,
                                            contentDescription = "Remover música de referência",
                                            tint = colorScheme.onPrimaryContainer
                                        )
                                    }
                                }
                            }
                        }

                        if (!uiState.audioStatusMessage.isNullOrBlank() && !uiState.isAnalyzingAudio) {
                            Text(
                                text = uiState.audioStatusMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.error
                            )
                        }

                        // Prompt TextField + Mic Button
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val dynamicPlaceholder = when {
                                uiState.referenceStyleMidi != null && uiState.referenceStyleMode == ReferenceStyleMode.CLONE_EXACT ->
                                    "Ex: Copie este style escolhendo SoundFonts de show ao vivo e reverb Hall 2 (ou deixe livre para otimizar)…"
                                uiState.referenceStyleMidi != null && uiState.referenceStyleMode == ReferenceStyleMode.INSPIRED_BY_REF ->
                                    "Ex: Crie um ritmo novo seguindo a lógica e pegada deste arquivo de referência…"
                                uiState.selectedScope == AiStyleScope.COMPLETE_CURRENT ->
                                    "Ex: Complete meu ritmo preservando bateria e baixo gravados, com a mesma intensidade e reverb Hall 2…"
                                uiState.selectedScope == AiStyleScope.REFINE_CURRENT ->
                                    "Ex: Quantize o baixo ou todos os canais, mude BPM/compasso (3/4), edite a bateria, mais reverb ou escolha instrumento pra mão esq/dir…"
                                uiState.selectedScope == AiStyleScope.VOICES_ONLY ->
                                    "Ex: Sanfona no Right 1, Pad no Right 2, Baixo no Left e harmonia Dueto…"
                                else ->
                                    stringResource(R.string.ai_studio_prompt_placeholder)
                            }
                            OutlinedTextField(
                                value = uiState.promptText,
                                onValueChange = viewModel::updatePrompt,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("ai_prompt_input"),
                                enabled = !isGenerating,
                                label = { Text(stringResource(R.string.ai_studio_prompt_label)) },
                                placeholder = {
                                    Text(
                                        text = dynamicPlaceholder,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                },
                                minLines = 3,
                                maxLines = 5,
                                shape = RoundedCornerShape(14.dp),
                                trailingIcon = {
                                    if (uiState.promptText.isNotEmpty() && !isGenerating) {
                                        IconButton(
                                            onClick = { viewModel.updatePrompt("") },
                                            modifier = Modifier.testTag("ai_clear_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Clear,
                                                contentDescription = stringResource(R.string.ai_studio_clear_cd)
                                            )
                                        }
                                    }
                                }
                            )

                            // Prominent >= 56dp Microphone Voice Button
                            Surface(
                                onClick = { if (!isGenerating) triggerVoiceCapture() },
                                shape = CircleShape,
                                color = if (uiState.isListeningVoice) colorScheme.error else colorScheme.primary,
                                contentColor = if (uiState.isListeningVoice) colorScheme.onError else colorScheme.onPrimary,
                                shadowElevation = 4.dp,
                                modifier = Modifier
                                    .size(56.dp)
                                    .testTag("ai_mic_button")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        painter = painterResource(id = R.drawable.ic_mic),
                                        contentDescription = stringResource(R.string.ai_studio_mic_cd),
                                        modifier = Modifier.size(26.dp)
                                    )
                                }
                            }
                        }

                        AnimatedVisibility(
                            visible = !uiState.voiceStatusMessage.isNullOrBlank(),
                            enter = fadeIn(),
                            exit = fadeOut()
                        ) {
                            Text(
                                text = uiState.voiceStatusMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (uiState.isListeningVoice) colorScheme.error else colorScheme.primary,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        // Auto-send voice switch
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Gerar automaticamente ao terminar de falar",
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = uiState.autoSendVoice,
                                onCheckedChange = viewModel::setAutoSendVoice,
                                modifier = Modifier.testTag("ai_auto_send_voice_switch")
                            )
                        }

                        // Quick rhythm prompt suggestions
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Sugestões rápidas (toque para preencher):",
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                QUICK_PROMPTS.forEachIndexed { idx, item ->
                                    OutlinedButton(
                                        onClick = { viewModel.applyQuickPrompt(item.prompt, item.scope, item.enableGrooveDna) },
                                        enabled = !isGenerating,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("ai_quick_prompt_$idx")
                                    ) {
                                        Text(item.label, fontSize = 12.sp)
                                    }
                                }
                            }
                        }

                        // Primary Generate / Cancel buttons
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val isCloneModeActive = uiState.referenceStyleMidi != null &&
                                uiState.referenceStyleMode == ReferenceStyleMode.CLONE_EXACT &&
                                (uiState.selectedScope == AiStyleScope.FULL || uiState.selectedScope == AiStyleScope.ESSENTIAL)
                            val generateBtnLabel = when {
                                isCloneModeActive -> stringResource(R.string.ai_studio_clone_with_ai)
                                uiState.selectedScope == AiStyleScope.COMPLETE_CURRENT -> "Completar Ritmo com IA"
                                uiState.selectedScope == AiStyleScope.REFINE_CURRENT -> "Aplicar Ajuste com IA"
                                uiState.selectedScope == AiStyleScope.VOICES_ONLY -> "Configurar Vozes com IA"
                                else -> stringResource(R.string.ai_studio_generate_button)
                            }
                            Button(
                                onClick = { viewModel.generateStyle() },
                                enabled = !isGenerating && (uiState.promptText.isNotBlank() || isCloneModeActive),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 50.dp)
                                    .testTag("ai_generate_button")
                            ) {
                                if (isGenerating) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = colorScheme.onPrimary
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(stringResource(R.string.ai_studio_generating_button))
                                } else {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Send,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = generateBtnLabel,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                            if (isGenerating) {
                                OutlinedButton(
                                    onClick = { viewModel.cancelGeneration() },
                                    modifier = Modifier
                                        .heightIn(min = 50.dp)
                                        .testTag("ai_cancel_button")
                                ) {
                                    Text("Cancelar")
                                }
                            }
                        }
                    }
                }

                // 3. Applied Confirmation Banner
                AnimatedVisibility(visible = !uiState.appliedBannerMessage.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = uiState.appliedBannerMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }

                // 4. Generation State Output (Loading / Error / Success Result Preview)
                when (val genState = uiState.generationState) {
                    is AiStyleGenerationState.Idle -> Unit

                    is AiStyleGenerationState.Loading -> {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerHigh)
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 2.5.dp)
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = genState.statusMessage,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "Vozes ao vivo (Right 1/2/Left) permanecem isoladas a menos que você peça para alterá-las.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    is AiStyleGenerationState.Error -> {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = colorScheme.errorContainer)
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = colorScheme.onErrorContainer
                                )
                                Text(
                                    text = genState.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colorScheme.onErrorContainer
                                )
                            }
                        }
                    }

                    is AiStyleGenerationState.Success -> {
                        GeneratedStylePreviewCard(
                            plan = genState.plan,
                            applied = genState.applied,
                            onApplyAndPlay = {
                                MidiState.ensureSoundFontAudioActive(context)
                                val shouldPlay = genState.plan.hasRhythmSections ||
                                    genState.plan.applyMode == AiApplyMode.SURGICAL_PATCH
                                viewModel.applyPlan(genState.plan, startPlayback = shouldPlay, context = context)
                            },
                            onOpenInCreator = {
                                MidiState.ensureSoundFontAudioActive(context)
                                viewModel.applyPlan(genState.plan, startPlayback = false, context = context)
                                onOpenCreator()
                            },
                            onTestInArranger = {
                                MidiState.ensureSoundFontAudioActive(context)
                                MidiState.isArrangerMode = true
                                val shouldPlay = genState.plan.hasRhythmSections ||
                                    genState.plan.applyMode == AiApplyMode.SURGICAL_PATCH
                                viewModel.applyPlan(genState.plan, startPlayback = shouldPlay, context = context)
                                onOpenArranger()
                            },
                            onRefineThisRhythm = {
                                if (!genState.applied) {
                                    MidiState.ensureSoundFontAudioActive(context)
                                    viewModel.applyPlan(genState.plan, startPlayback = false, context = context)
                                }
                                viewModel.startRefiningCurrentStyle()
                            }
                        )
                    }
                }

                // 5. Recent Session History
                if (uiState.history.size > 1) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerLow)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Ritmos e ajustes nesta sessão (${uiState.history.size})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            uiState.history.forEach { item ->
                                Surface(
                                    onClick = { viewModel.selectHistoryPlan(item) },
                                    shape = RoundedCornerShape(12.dp),
                                    color = colorScheme.surfaceContainer,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = item.styleName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val subtitle = when (item.applyMode) {
                                                AiApplyMode.SURGICAL_PATCH -> "Ajuste cirúrgico • ${item.trackPatches.size} pistas • ${item.sections.size} seções"
                                                AiApplyMode.VOICES_ONLY -> "Vozes Ao Vivo / MultiVoice"
                                                else -> "${item.bpm.toInt()} BPM • ${item.arrangerEngine.shortLabel} • ${item.sections.size} seções"
                                            }
                                            Text(
                                                text = subtitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colorScheme.onSurfaceVariant
                                            )
                                        }
                                        TextButton(onClick = { viewModel.selectHistoryPlan(item) }) {
                                            Text("Abrir")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun GeneratedStylePreviewCard(
    plan: GeneratedStylePlan,
    applied: Boolean,
    onApplyAndPlay: () -> Unit,
    onOpenInCreator: () -> Unit,
    onTestInArranger: () -> Unit,
    onRefineThisRhythm: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val isRhythmEditable = plan.hasRhythmSections || plan.applyMode == AiApplyMode.SURGICAL_PATCH

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ai_generated_result_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerHigh),
        border = BorderStroke(1.5.dp, colorScheme.primary.copy(alpha = 0.65f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = plan.styleName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    val metaLine = when (plan.applyMode) {
                        AiApplyMode.SURGICAL_PATCH -> buildString {
                            append("Ajuste Cirúrgico")
                            if (plan.bpmExplicitlyChanged) append(" • ${plan.bpm.toInt()} BPM")
                            if (plan.timeSigExplicitlyChanged) append(" • ${plan.timeSigNumerator}/${plan.timeSigDenominator}")
                            if (plan.quantizeActions.isNotEmpty()) append(" • ${plan.quantizeActions.size} quantize")
                            if (plan.channelActions.isNotEmpty()) append(" • ${plan.channelActions.size} canal(is)")
                            if (plan.trackPatches.isNotEmpty()) append(" • ${plan.trackPatches.size} pista(s)")
                            if (plan.sections.isNotEmpty()) append(" • ${plan.sections.size} seção(ões)")
                            if (plan.totalDrumKeyTunings > 0) append(" • ${plan.totalDrumKeyTunings} peças bat.")
                        }
                        AiApplyMode.VOICES_ONLY -> "Configuração de Vozes Ao Vivo & Harmonia"
                        else -> "${plan.bpm.toInt()} BPM • ${plan.timeSigNumerator}/${plan.timeSigDenominator} • ${plan.sections.size} seções • ${plan.totalNoteCount} notas"
                    }
                    Text(
                        text = metaLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant
                    )
                }
                StatusPill(
                    text = plan.arrangerEngine.shortLabel,
                    containerColor = Color(plan.arrangerEngine.badgeColorHex).copy(alpha = 0.28f),
                    contentColor = colorScheme.onSurface
                )
            }

            Text(
                text = plan.summaryPt,
                style = MaterialTheme.typography.bodyMedium,
                color = colorScheme.onSurface
            )

            // Sections badges
            if (plan.sections.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    plan.sections.values.forEach { sec ->
                        val count = sec.notesByChannel.values.sumOf { it.size }
                        StatusPill(
                            text = "${sec.section.displayName} (${sec.measures}c • $count)",
                            containerColor = colorScheme.secondaryContainer,
                            contentColor = colorScheme.onSecondaryContainer
                        )
                    }
                }
            }

            // Master DSP, Drum Setup Editor, Reference Audio, Preserved Tracks & Zero-RAM Waveform Analysis summary pills
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                plan.referenceSongName?.takeIf { it.isNotBlank() }?.let { song ->
                    StatusPill(
                        text = "Ref: ${song.take(22)}",
                        containerColor = colorScheme.primaryContainer,
                        contentColor = colorScheme.onPrimaryContainer
                    )
                }
                if (plan.preservedUserChannels.isNotEmpty()) {
                    val keptStr = plan.preservedUserChannels.sorted().joinToString(",") { "CH$it" }
                    StatusPill(
                        text = "Preservadas: $keptStr",
                        containerColor = colorScheme.primaryContainer,
                        contentColor = colorScheme.onPrimaryContainer
                    )
                }
                plan.masterDsp.reverbType?.takeIf { it.isNotBlank() }?.let { rev ->
                    StatusPill(
                        text = "Reverb: $rev",
                        containerColor = colorScheme.tertiaryContainer,
                        contentColor = colorScheme.onTertiaryContainer
                    )
                }
                plan.masterDsp.chorusType?.takeIf { it.isNotBlank() }?.let { cho ->
                    StatusPill(
                        text = "Chorus: $cho",
                        containerColor = colorScheme.tertiaryContainer,
                        contentColor = colorScheme.onTertiaryContainer
                    )
                }
                plan.masterDsp.dsp1Type?.takeIf { it.isNotBlank() && !it.equals("No Effect", ignoreCase = true) }?.let { d1 ->
                    StatusPill(
                        text = "DSP: $d1",
                        containerColor = colorScheme.tertiaryContainer,
                        contentColor = colorScheme.onTertiaryContainer
                    )
                }
                plan.quantizeActions.forEach { qa ->
                    val chLabel = if (qa.channels.size >= 8) "Todos CH" else qa.channels.joinToString("/") { "CH$it" }
                    val swingTxt = if (qa.swingPercent > 50) " • Sw ${qa.swingPercent}%" else ""
                    StatusPill(
                        text = "Quantize: $chLabel (${qa.grid}$swingTxt)",
                        containerColor = colorScheme.primaryContainer,
                        contentColor = colorScheme.onPrimaryContainer
                    )
                }
                plan.channelActions.forEach { ca ->
                    val act = buildList {
                        ca.mute?.let { add(if (it) "Mute" else "Unmute") }
                        if (ca.clearNotes) add("Limpar")
                        if (ca.transposeSemitones != 0) add("${if (ca.transposeSemitones > 0) "+" else ""}${ca.transposeSemitones}st")
                        ca.velocityScalePercent?.let { add("Vel $it%") }
                        if (ca.humanize) add("Humanize")
                    }.joinToString("/")
                    if (act.isNotBlank()) {
                        StatusPill(
                            text = "CH${ca.channel}: $act",
                            containerColor = colorScheme.secondaryContainer,
                            contentColor = colorScheme.onSecondaryContainer
                        )
                    }
                }
                if (plan.totalDrumKeyTunings > 0) {
                    StatusPill(
                        text = "Editor Bateria: ${plan.totalDrumKeyTunings} peças afinadas",
                        containerColor = colorScheme.primaryContainer,
                        contentColor = colorScheme.onPrimaryContainer
                    )
                }
                if (plan.analyzedSoundFontCount > 0) {
                    StatusPill(
                        text = "${plan.analyzedSoundFontCount} ondas SF2 analisadas",
                        containerColor = colorScheme.surfaceContainerHighest,
                        contentColor = colorScheme.onSurface
                    )
                }
            }

            // Surgical Track Patches preview (REFINE_CURRENT)
            if (plan.trackPatches.isNotEmpty()) {
                HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.5f))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Pistas ajustadas cirurgicamente:",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.primary
                    )
                    plan.trackPatches.forEach { patch ->
                        val details = buildList {
                            if (patch.changeVoice) {
                                val vName = patch.soundFontVoice?.let { "SF2: ${it.name}" }
                                    ?: patch.yamahaVoice?.let { "PSR: ${it.name}" }
                                if (vName != null) add(vName)
                            }
                            patch.volume?.let { add("Vol $it") }
                            patch.reverb?.let { add("Rev $it") }
                            patch.chorus?.let { add("Cho $it") }
                            patch.dsp?.let { add("DSP $it") }
                            patch.pan?.let { add("Pan $it") }
                        }.joinToString(" • ")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "CH${patch.channel}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colorScheme.onSurface
                            )
                            Text(
                                text = details,
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Live Voices (Right 1/2/3, Left), Harmony Effects & Voice Combination Bank preview (ONLY if explicitly requested)
            plan.livePerformance?.takeIf { it.hasAnySetting }?.let { live ->
                HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.5f))
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        text = "Vozes Ao Vivo, MultiVoice & Harmonia:",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.primary
                    )
                    live.voices.forEach { vp ->
                        val vName = if (vp.soundFontVoice != null && plan.soundOutputEngine != SoundOutputEngine.YAMAHA_HARDWARE) {
                            "SF2: ${vp.soundFontVoice.name}"
                        } else {
                            "PSR-S750: ${vp.yamahaVoice.name}"
                        }
                        val statusTag = if (vp.enabled) {
                            "${vp.layerMode.shortLabel} • Vol ${vp.volume}" + if (vp.octaveShift != 0) " • Oct ${if (vp.octaveShift > 0) "+${vp.octaveShift}" else vp.octaveShift}" else ""
                        } else {
                            "Desligada"
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = vp.slotLabelPt,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = colorScheme.onSurface
                            )
                            Text(
                                text = if (vp.enabled) "$vName ($statusTag)" else statusTag,
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        live.harmony?.let { h ->
                            StatusPill(
                                text = "Harmonia: ${h.effectMode.shortLabel}",
                                containerColor = colorScheme.secondaryContainer,
                                contentColor = colorScheme.onSecondaryContainer
                            )
                        }
                        live.presetMultiVoiceName?.let { mvName ->
                            StatusPill(
                                text = "MultiVoice: $mvName",
                                containerColor = colorScheme.secondaryContainer,
                                contentColor = colorScheme.onSecondaryContainer
                            )
                        }
                        live.bankSave?.saveCustomMultiVoiceName?.let { comboName ->
                            StatusPill(
                                text = "Salvar Combo: $comboName",
                                containerColor = colorScheme.primaryContainer,
                                contentColor = colorScheme.onPrimaryContainer
                            )
                        }
                        live.bankSave?.registrationBankIndex?.let { bIdx ->
                            val bChar = ('A' + bIdx.coerceIn(0, 3))
                            val sNum = (live.bankSave.registrationSlotIndex ?: 0) + 1
                            StatusPill(
                                text = "Banco $bChar • Slot $sNum",
                                containerColor = colorScheme.primaryContainer,
                                contentColor = colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }
            }

            if (plan.tracks.isNotEmpty()) {
                HorizontalDivider(color = colorScheme.outlineVariant.copy(alpha = 0.5f))

                // Voices assigned per track
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Instrumentação do ritmo (CH 9..16):",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onSurfaceVariant
                    )
                    plan.tracks.forEach { tr ->
                        val isKept = tr.channel in plan.preservedUserChannels
                        val voiceLabel = if (isKept) {
                            "Sua gravação preservada"
                        } else if (tr.soundFontVoice != null && plan.soundOutputEngine != SoundOutputEngine.YAMAHA_HARDWARE) {
                            "SF2: ${tr.soundFontVoice.name}"
                        } else {
                            "PSR-S750: ${tr.yamahaVoice.name} (${tr.yamahaVoice.msb}-${tr.yamahaVoice.lsb}-${tr.yamahaVoice.pc})"
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "CH${tr.channel} ${tr.roleName}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = if (isKept) colorScheme.primary else colorScheme.onSurface
                            )
                            Text(
                                text = if (isKept) voiceLabel else "$voiceLabel • Vol ${tr.volume}",
                                style = MaterialTheme.typography.bodySmall,
                                color = colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Primary actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onApplyAndPlay,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("ai_apply_play_button")
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = when {
                            plan.applyMode == AiApplyMode.VOICES_ONLY && applied -> "Aplicado!"
                            plan.applyMode == AiApplyMode.VOICES_ONLY -> "Aplicar Vozes"
                            plan.applyMode == AiApplyMode.SURGICAL_PATCH && applied -> "Tocar Novamente"
                            plan.applyMode == AiApplyMode.SURGICAL_PATCH -> "Aplicar Ajuste"
                            applied -> "Tocar Novamente"
                            else -> stringResource(R.string.ai_studio_apply_play)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isRhythmEditable) {
                    OutlinedButton(
                        onClick = onOpenInCreator,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("ai_open_creator_button")
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.ai_studio_open_creator),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Iterative refinement button: lets user tweak Reverb, Guitar, Drums, Rhythm 2 right after applying!
            if (isRhythmEditable) {
                OutlinedButton(
                    onClick = onRefineThisRhythm,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("ai_refine_result_button")
                ) {
                    Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Ajustar este ritmo (Reverb, Guitarra, Bateria…)",
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Button(
                onClick = onTestInArranger,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colorScheme.tertiary,
                    contentColor = colorScheme.onTertiary
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("ai_test_arranger_button")
            ) {
                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (isRhythmEditable) stringResource(R.string.ai_studio_test_arranger) else "Aplicar e Tocar no Arranjador",
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun StatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    icon: (@Composable () -> Unit)? = null
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = containerColor,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (icon != null) icon()
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = contentColor,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
