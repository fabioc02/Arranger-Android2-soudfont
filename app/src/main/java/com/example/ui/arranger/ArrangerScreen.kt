package com.example.ui.arranger

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.domain.arranger.ArrangerViewModel
import com.example.domain.models.StyleSection
import com.example.domain.audio.AssetHelper
import com.example.data.parser.StyReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import java.io.InputStream


@Composable
fun ArrangerScreen(
    viewModel: ArrangerViewModel = viewModel(),
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    
    val isPlaying by viewModel.isPlaying.collectAsState()
    val currentSection by viewModel.currentSection.collectAsState()
    val currentChord by viewModel.currentChord.collectAsState()
    val bpm by viewModel.bpm.collectAsState()
    val isMetronomeOn by viewModel.metronomeEnabled.collectAsState()
    val isAutoFillOn by viewModel.autoFillEnabled.collectAsState()
    
    var showMetronomeDialog by remember { mutableStateOf(false) }
    if (showMetronomeDialog) {
        MetronomeDialog(onDismiss = { showMetronomeDialog = false })
    }

    var showMidiMappingDialog by remember { mutableStateOf(false) }
    if (showMidiMappingDialog) {
        MidiLearnQuickDialog(
            viewModel = viewModel,
            onDismiss = {
                viewModel.midiMappingManager.cancelLearning()
                showMidiMappingDialog = false
            }
        )
    }
    
    var loadedStyleName by remember {
        mutableStateOf(
            viewModel.state.loadedStyle.get()?.let {
                com.example.domain.preset.UserPresetBankManager.activeStyleProfileName ?: "Estilo Carregado"
            } ?: "Nenhum estilo carregado"
        )
    }

    var isMemorySaveMode by remember { mutableStateOf(false) }
    var channelForSfPicker by remember { mutableStateOf<Int?>(null) }
    var showSfImporterHelp by remember { mutableStateOf(false) }
    var padIndexForAudioImport by remember { mutableStateOf<Int?>(null) }
    var mixerRefreshTick by remember { mutableIntStateOf(0) }
    var activeHelpPopup by remember { mutableStateOf<Pair<String, String>?>(null) }

    activeHelpPopup?.let { (title, message) ->
        AlertDialog(
            onDismissRequest = { activeHelpPopup = null },
            title = { Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = { Text(message, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = { activeHelpPopup = null }) {
                    Text("Fechar", fontWeight = FontWeight.Bold)
                }
            }
        )
    }

    LaunchedEffect(Unit) {
        com.example.domain.preset.UserPresetBankManager.init(context)
        com.example.domain.multipad.MultiPadManager.init(context)
        com.example.domain.songbook.OmbSongbookManager.ensureInitialized(context)
        com.example.MidiState.ensureSoundFontAudioActive(context)
    }

    val scope = rememberCoroutineScope()

    val padAudioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        val targetPad = padIndexForAudioImport
        padIndexForAudioImport = null
        if (uri != null && targetPad != null) {
            scope.launch(Dispatchers.IO) {
                val ok = com.example.domain.multipad.MultiPadManager.importAudioToPad(context, targetPad, uri)
                launch(Dispatchers.Main) {
                    val msg = if (ok) "Áudio carregado no Pad ${targetPad + 1}!" else "Erro ao importar áudio para o Pad"
                    android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let {
            var resolvedName = it.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "unknown.sty"
            try {
                context.contentResolver.query(it, null, null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && cursor.moveToFirst()) {
                        val display = cursor.getString(idx)
                        if (!display.isNullOrBlank()) resolvedName = display
                    }
                }
            } catch (_: Throwable) {
            }
            val fileName = resolvedName
            loadedStyleName = "Carregando..."
            scope.launch(Dispatchers.IO) {
                try {
                    val inputStream: InputStream? = context.contentResolver.openInputStream(it)
                    inputStream?.use { stream ->
                        val bytes = stream.readBytes()
                        com.example.domain.songbook.OmbSongbookManager.saveImportedStyToBrowser(context, fileName, bytes)
                        val reader = StyReader()
                        val styFile = reader.read(bytes, fileName)
                        launch(Dispatchers.Main) {
                            loadedStyleName = fileName
                            // Restore saved or embedded SoundFont kits, instruments, drum tunings & Synth SF2 parameters
                            val restoredBefore = com.example.domain.preset.UserPresetBankManager.restoreForLoadedSty(
                                context = context,
                                styFile = styFile,
                                styleName = fileName,
                                onUpdateBpm = { savedBpm ->
                                    if (!com.example.MidiState.blockTempoLocked) {
                                        viewModel.setBpm(savedBpm)
                                    }
                                }
                            )
                            viewModel.loadStyle(styFile)
                            val restored = com.example.domain.preset.UserPresetBankManager.restoreForLoadedSty(
                                context = context,
                                styFile = styFile,
                                styleName = fileName,
                                onUpdateBpm = { savedBpm ->
                                    if (!com.example.MidiState.blockTempoLocked) {
                                        viewModel.setBpm(savedBpm)
                                    }
                                }
                            ) || restoredBefore
                            mixerRefreshTick++
                            if (restored) {
                                android.widget.Toast.makeText(
                                    context,
                                    "✓ Kits de Bateria e Instrumentos carregados para $fileName",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                } catch (e: Exception) {
                    launch(Dispatchers.Main) {
                        loadedStyleName = "Erro ao carregar: ${e.message}"
                    }
                }
            }
        }
    }

    var mvLayerSlotForSfPicker by remember { mutableStateOf<Int?>(null) }
    var mvLayerSlotForYamahaPicker by remember { mutableStateOf<Int?>(null) }
    var channelForYamahaPicker by remember { mutableStateOf<Int?>(null) }
    var showSaveCustomMvDialog by remember { mutableStateOf(false) }
    var customMvNameInput by remember { mutableStateOf("Meu Combo PSR") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // HEADER - Style info, Audio Source Indicator, Tutorial Help Mode, and Top Panels
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Arranjador Real-Time (OMB 10 & 11 C++ jmseq / SFF1 & SFF2 Ctb2)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            com.example.MidiState.tutorialHelpModeEnabled = !com.example.MidiState.tutorialHelpModeEnabled
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (com.example.MidiState.tutorialHelpModeEnabled) Color(0xFFFF8F00) else Color(0xFF263238)
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Text(
                            if (com.example.MidiState.tutorialHelpModeEnabled) "❓ Tutoriais: ON" else "❓ Ajuda (?)",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White
                        )
                    }
                }

                if (com.example.MidiState.tutorialHelpModeEnabled) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        color = Color(0xFF1A2634),
                        shape = RoundedCornerShape(8.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFFB300)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "💡 MODO GUIA INTERATIVO ATIVO (Toque em qualquer botão ⓘ / ? ao lado das funções):",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color(0xFFFFD54F)
                            )
                            Text(
                                "• Cada botão 'ⓘ' abre um balão explicando: (1) O Nome da Função do OMB 10/11, (2) O que ela faz na prática no som/ritmo, e (3) Como testar agora mesmo para ouvir a diferença!\n" +
                                    "• Abaixo você também pode alternar entre 'Auto-Mapeamento GM (.SF2)' e 'Somente .SF2 Endereçado Manualmente'.",
                                fontSize = 11.sp,
                                color = Color(0xFFECEFF1)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Indicador Claro da Fonte de Áudio (.SF2 Endereçado Manualmente vs Auto-Mapeamento GM)
                val autoMapOn = com.example.MidiState.autoMapMultiVoiceSf2Enabled
                val manualCount = (1..4).count { com.example.domain.preset.MultiVoicePresetBank.getLayerManualSoundFont(it) != null }
                val totalSfVoices = com.example.MidiState.soundFontRepository.availableVoices.size
                Surface(
                    color = Color(0xFF101822),
                    shape = RoundedCornerShape(8.dp),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        if (manualCount > 0) Color(0xFF00E676) else if (autoMapOn) Color(0xFF29B6F6) else Color(0xFFFF9100)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = if (autoMapOn) "🔊 Fonte Atual: Auto-Mapeamento GM (.SF2) + Manual ($manualCount/4 camadas)"
                                    else "🎯 Fonte Atual: SOMENTE .SF2 Endereçado Manualmente ($manualCount/4 camadas)",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (manualCount > 0) Color(0xFF69F0AE) else Color(0xFF80DEEA)
                                )
                                Surface(
                                    color = Color(0xFF263238),
                                    shape = RoundedCornerShape(50),
                                    modifier = Modifier.size(20.dp),
                                    onClick = {
                                        activeHelpPopup = "Por que os Presets soam sem endereçar .SF2 manualmente?" to
                                            "1. O QUE É O BANCO OMB 10 (48) & OMB 11 (42):\n" +
                                            "Os arquivos JSON dos 90 MultiVoices contêm a programação oficial de fábrica do One Man Band (quais programas GM 0..127 usar nas camadas V1..V4, oitavas, volumes, reverb, chorus, pan e modos de harmonia).\n\n" +
                                            "2. POR QUE JÁ SAÍA SOM AUTOMATICAMENTE:\n" +
                                            "Quando o app encontra qualquer arquivo .SF2 na memória do aparelho ($totalSfVoices timbres detectados), o 'Auto-Mapeamento GM' busca automaticamente dentro do seu .SF2 o instrumento equivalente ao Program GM do preset (ex: Piano, Strings, Sax).\n\n" +
                                            "3. COMO ENDEREÇAR SEUS PRÓPRIOS .SF2 MANUALMENTE:\n" +
                                            "• Se você desligar a chave 'Auto-GM' ao lado, o app NÃO usará nenhum timbre automático: só tocarão as camadas V1..V4 em que você clicar em '📂 Endereçar .SF2' no painel MultiVoices abaixo!\n" +
                                            "• Mesmo com 'Auto-GM' ligado, qualquer .SF2 que você endereçar manualmente na Camada V1..V4 tem prioridade total e aplica todas as oitavas, efeitos e harmonias do OMB no seu SoundFont escolhido!"
                                    }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text("ⓘ", fontSize = 11.sp, color = Color(0xFFFFD54F), fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            Text(
                                text = if (autoMapOn) "Timbres do banco OMB 10/11 buscam automaticamente no seu .SF2 ($totalSfVoices vozes) se a camada não tiver .SF2 manual."
                                else "Modo Estrito: Os presets aplicam oitava/efeitos/harmonia exclusivamente nos .SF2 que você endereçar em V1..V4.",
                                fontSize = 9.sp,
                                color = Color(0xFFB0BEC5)
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Auto-GM", fontSize = 10.sp, color = Color.White, fontWeight = FontWeight.Bold)
                            Switch(
                                checked = autoMapOn,
                                onCheckedChange = { enabled ->
                                    com.example.MidiState.autoMapMultiVoiceSf2Enabled = enabled
                                    com.example.domain.preset.MultiVoicePresetBank.selectedPresetId?.let { id ->
                                        com.example.domain.preset.MultiVoicePresetBank.allPresets.firstOrNull { it.id == id }?.let {
                                            com.example.domain.preset.MultiVoicePresetBank.applyPreset(it)
                                        }
                                    }
                                    mixerRefreshTick++
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Column(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(text = "Estilo Ativo: $loadedStyleName", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(onClick = { filePickerLauncher.launch("*/*") }, modifier = Modifier.weight(1f)) {
                            Text("📂 Carregar .STY")
                        }
                        Button(
                            onClick = { showMidiMappingDialog = true },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00796B)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("🎛️ Mapear Botões", fontSize = 12.sp)
                        }
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Default.Settings, contentDescription = "Configurações MIDI")
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Alternador Rápido OMB 11.0: Abre IMEDIATAMENTE abaixo do cabeçalho o Style Browser ou o Lyrics & Chords!
                    val topPanel = com.example.MidiState.activeTopPanelMode
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val isStyleBrowserOpen = topPanel == "style_browser"
                        val isSongbookOpen = topPanel == "songbook"

                        Button(
                            onClick = {
                                com.example.MidiState.activeTopPanelMode = if (isStyleBrowserOpen) "none" else "style_browser"
                                com.example.MidiState.arrangerViewSubMode = "arranger"
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isStyleBrowserOpen) Color(0xFF0288D1) else Color(0xFF1565C0)
                            ),
                            modifier = Modifier.weight(1f).height(38.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                if (isStyleBrowserOpen) "▼ 🎹 Style Browser (Aberto)" else "🎹 Style Browser (Estilos)",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1
                            )
                        }
                        Button(
                            onClick = {
                                com.example.MidiState.activeTopPanelMode = if (isSongbookOpen) "none" else "songbook"
                                com.example.MidiState.arrangerViewSubMode = if (isSongbookOpen) "arranger" else "songbook"
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isSongbookOpen) Color(0xFF8E24AA) else Color(0xFF4A148C)
                            ),
                            modifier = Modifier.weight(1f).height(38.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                if (isSongbookOpen) "▼ 📖 Lyrics & Chords (Aberto)" else "📖 Lyrics & Chords (Palco)",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1
                            )
                        }
                        Surface(
                            color = Color(0xFF263238),
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.size(24.dp),
                            onClick = {
                                activeHelpPopup = "Style Browser & Lyrics/Chords (One Man Band 11)" to
                                    "• 🎹 Style Browser: Abre imediatamente abaixo uma biblioteca de estilos Yamaha SFF1 (Ctab) e SFF2 (Ctb2 Guitar Edition), com busca, favoritos, estilos integrados prontos para tocar e seus arquivos .STY salvos. Troca o estilo em tempo real no fim do compasso sem interromper a música!\n\n" +
                                    "• 📖 Lyrics & Chords (Songbook): Abre imediatamente abaixo o painel de Palco com Grade Sincronizada de 4 Compassos por Linha (| CMaj7 | Am7 | Dm7 | G7 |), Auto-Pilot que envia os acordes e variações (Main A..D) automaticamente para o arranjador enquanto o ritmo toca, e leitor de letras .MID/.KAR/.TXT!"
                            }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("ⓘ", fontSize = 12.sp, color = Color(0xFF80DEEA), fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

        // PAINEL IMEDIATO NO TOPO: STYLE BROWSER OU LYRICS & CHORDS
        if (com.example.MidiState.activeTopPanelMode == "style_browser") {
            Omb11StyleBrowserTopPanel(
                viewModel = viewModel,
                loadedStyleName = loadedStyleName,
                onStyleLoaded = { newName ->
                    loadedStyleName = newName
                    mixerRefreshTick++
                },
                onImportStyClick = { filePickerLauncher.launch("*/*") },
                onShowHelp = { t, m -> activeHelpPopup = t to m }
            )
        } else if (com.example.MidiState.activeTopPanelMode == "songbook") {
            Omb11SongbookStageCard(
                viewModel = viewModel,
                loadedStyleName = loadedStyleName,
                currentSection = currentSection,
                currentBpm = bpm.toInt(),
                isPlaying = isPlaying,
                onStyleLoaded = { newName ->
                    loadedStyleName = newName
                    mixerRefreshTick++
                }
            )
        }

        // TOP RHYTHM TRACKS VERTICAL MIXER CONSOLE (All 8 Rhythm Tracks: CH 9..16)
        val topMixerRefresh = mixerRefreshTick
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF151E29))
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "🎚️ Mixer das Tracks (CH 9–16)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF4FC3F7)
                        )
                        Surface(
                            color = Color(0xFF263238),
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.size(20.dp),
                            onClick = {
                                activeHelpPopup = "Mixer das Tracks (CH 9 a 16)" to
                                    "Controle individual de Volume vertical, Mute, troca de instrumento SoundFont (.SF2) e atalho para parâmetros Synth de cada canal do ritmo."
                            }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("ⓘ", fontSize = 11.sp, color = Color(0xFF80DEEA), fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    TextButton(
                        onClick = {
                            for (ch in 8..15) {
                                viewModel.voiceManager.setVolume(ch, 100)
                                com.example.domain.models.VoiceEngine.channels.getOrNull(ch)?.let {
                                    it.volume = 100
                                    it.isEnabled = true
                                }
                                com.example.MidiRhythmState.tracks.filter { it.channel - 1 == ch }.forEach {
                                    it.volume = 100
                                    it.isMuted = false
                                }
                                com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 7, 100)
                            }
                            mixerRefreshTick++
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Text("Reset 100", fontSize = 10.sp, color = Color(0xFF81C784), fontWeight = FontWeight.Bold)
                    }
                }

                val topTrackDefs = listOf(
                    Triple(8, "Rhy 1", Color(0xFFFF7043)),
                    Triple(9, "Rhy 2", Color(0xFFFFA726)),
                    Triple(10, "Bass", Color(0xFF29B6F6)),
                    Triple(11, "Chd 1", Color(0xFF66BB6A)),
                    Triple(12, "Chd 2", Color(0xFF26A69A)),
                    Triple(13, "Pad", Color(0xFFAB47BC)),
                    Triple(14, "Phr 1", Color(0xFFEC407A)),
                    Triple(15, "Phr 2", Color(0xFF7E57C2))
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    topTrackDefs.forEach { (ch, shortName, accentColor) ->
                        val curVol = if (topMixerRefresh >= 0) {
                            viewModel.voiceManager.channelVolumes[ch]
                                ?: com.example.domain.models.VoiceEngine.channels.getOrNull(ch)?.volume
                                ?: 100
                        } else 100
                        val isEnabled = com.example.domain.models.VoiceEngine.channels.getOrNull(ch)?.isEnabled != false
                        val activeSf = com.example.MidiState.soundFontSynth.getChannelVoice(ch)
                            ?: viewModel.voiceManager.channelSoundFontRemap[ch]
                            ?: com.example.MidiRhythmState.tracks.firstOrNull { it.channel - 1 == ch }?.soundFontVoice
                        val hasCustomSynth = com.example.domain.soundfont.synth.SoundFontSynthParamsManager.channelConfigs[ch]?.customEnabled == true

                        Surface(
                            modifier = Modifier.width(66.dp),
                            color = if (isEnabled) Color(0xFF1E2938) else Color(0xFF2A1B22),
                            shape = RoundedCornerShape(10.dp),
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                if (isEnabled) accentColor.copy(alpha = 0.6f) else Color(0xFFE53935).copy(alpha = 0.6f)
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "CH${ch + 1}",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF90A4AE),
                                    maxLines = 1
                                )
                                Text(
                                    text = shortName,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = if (isEnabled) accentColor else Color(0xFFEF9A9A),
                                    maxLines = 1
                                )
                                val activeYamaha = viewModel.voiceManager.channelRemap[ch]?.toDbVoice()
                                    ?: com.example.MidiRhythmState.tracks.firstOrNull { it.channel - 1 == ch }?.let { trk ->
                                        (com.example.InstrumentDatabase.drumKits + com.example.InstrumentDatabase.instruments).firstOrNull {
                                            it.msb == trk.bankMsb && it.lsb == trk.bankLsb && it.pc == trk.program
                                        }
                                    }
                                Text(
                                    text = activeSf?.name ?: activeYamaha?.name ?: "Style",
                                    fontSize = 8.sp,
                                    color = if (activeSf != null) Color(0xFFCE93D8) else if (activeYamaha != null) Color(0xFF80DEEA) else Color(0xFF78909C),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth()
                                )

                                // Botão PSR (Escolher voz Yamaha PSR-S750 do Data List para o canal do ritmo)
                                Button(
                                    onClick = { channelForYamahaPicker = ch },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (activeSf == null && activeYamaha != null) Color(0xFF00838F) else Color(0xFF263238)
                                    ),
                                    shape = RoundedCornerShape(6.dp),
                                    contentPadding = PaddingValues(0.dp),
                                    modifier = Modifier.fillMaxWidth().height(20.dp)
                                ) {
                                    Text("🎹 PSR", fontSize = 8.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                                }

                                // Botão SF2 (Escolher timbre SoundFont do canal)
                                Button(
                                    onClick = { channelForSfPicker = ch },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (activeSf != null) Color(0xFF6A1B9A) else Color(0xFF006064)
                                    ),
                                    shape = RoundedCornerShape(6.dp),
                                    contentPadding = PaddingValues(0.dp),
                                    modifier = Modifier.fillMaxWidth().height(20.dp)
                                ) {
                                    Text("🎵 SF2", fontSize = 8.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                                }

                                // Botão Synth (Abrir menu de síntese para este canal do ritmo)
                                Button(
                                    onClick = { com.example.MidiState.openSynthForChannel(ch) },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (hasCustomSynth) Color(0xFF2E7D32) else Color(0xFF37474F)
                                    ),
                                    shape = RoundedCornerShape(6.dp),
                                    contentPadding = PaddingValues(0.dp),
                                    modifier = Modifier.fillMaxWidth().height(22.dp)
                                ) {
                                    Text(
                                        text = if (hasCustomSynth) "🎛️Synth⚡" else "🎛️Synth",
                                        fontSize = 8.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        maxLines = 1
                                    )
                                }

                                // Slider Vertical de Volume (0..127)
                                VerticalTrackFader(
                                    value = curVol.toFloat(),
                                    valueRange = 0f..127f,
                                    accentColor = if (isEnabled) accentColor else Color(0xFFEF5350),
                                    onValueChange = { newVal ->
                                        val v = newVal.toInt().coerceIn(0, 127)
                                        viewModel.voiceManager.setVolume(ch, v)
                                        com.example.domain.models.VoiceEngine.channels.getOrNull(ch)?.volume = v
                                        com.example.MidiRhythmState.tracks.filter { it.channel - 1 == ch }.forEach {
                                            it.volume = v
                                        }
                                        com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 7, v)
                                        mixerRefreshTick++
                                    },
                                    modifier = Modifier
                                        .height(115.dp)
                                        .width(34.dp)
                                )

                                Text(
                                    text = if (isEnabled) "$curVol" else "MUTE",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = if (isEnabled) Color.White else Color(0xFFFF5252),
                                    maxLines = 1
                                )

                                // Botão Mute (M)
                                Button(
                                    onClick = {
                                        val nextEnabled = !isEnabled
                                        com.example.domain.models.VoiceEngine.channels.getOrNull(ch)?.isEnabled = nextEnabled
                                        com.example.MidiRhythmState.tracks.filter { it.channel - 1 == ch }.forEach {
                                            it.isMuted = !nextEnabled
                                        }
                                        if (!nextEnabled) {
                                            com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 123, 0)
                                        }
                                        mixerRefreshTick++
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (!isEnabled) Color(0xFFD32F2F) else Color(0xFF37474F)
                                    ),
                                    shape = RoundedCornerShape(6.dp),
                                    contentPadding = PaddingValues(0.dp),
                                    modifier = Modifier.fillMaxWidth().height(24.dp)
                                ) {
                                    Text(
                                        text = if (!isEnabled) "MUTED" else "M",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // SOUND ENGINE SELECTOR CARD (PSR-S750 vs SoundFonts)
        val currentEngine = com.example.MidiState.soundOutputEngine
        val isHardwareConnected = com.example.MidiState.midiInputPorts.isNotEmpty()
        val connectedDevice = com.example.MidiState.connectedMidiDeviceName

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = if (currentEngine == com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE)
                    Color(0xFF1A2634) else Color(0xFF281834)
            )
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Motor Gerador de Som",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF90A4AE)
                        )
                        Text(
                            text = when (currentEngine) {
                                com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE -> "🎹 Yamaha PSR-S750 (Hardware)"
                                com.example.domain.soundfont.model.SoundOutputEngine.SOUNDFONT_INTERNAL -> "🎵 SoundFonts Interno (SF2 C++ / Oboe)"
                                com.example.domain.soundfont.model.SoundOutputEngine.HYBRID_BOTH -> "🔀 Modo Híbrido (Ambos)"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }

                    Button(
                        onClick = {
                            val next = when (currentEngine) {
                                com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE -> com.example.domain.soundfont.model.SoundOutputEngine.SOUNDFONT_INTERNAL
                                com.example.domain.soundfont.model.SoundOutputEngine.SOUNDFONT_INTERNAL -> com.example.domain.soundfont.model.SoundOutputEngine.HYBRID_BOTH
                                com.example.domain.soundfont.model.SoundOutputEngine.HYBRID_BOTH -> com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE
                            }
                            com.example.MidiState.setSoundOutput(next, context)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = when (currentEngine) {
                                com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE -> Color(0xFF00ACC1)
                                com.example.domain.soundfont.model.SoundOutputEngine.SOUNDFONT_INTERNAL -> Color(0xFFAB47BC)
                                com.example.domain.soundfont.model.SoundOutputEngine.HYBRID_BOTH -> Color(0xFF26A69A)
                            }
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("Alternar Modo", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Botão direto de Local OFF / Local ON (CC#122) na interface principal (ideal para teclado com tela quebrada)
                val isLocalOff = com.example.MidiRhythmState.isLocalControlOff
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            com.example.MidiState.setLocalControlOff(!isLocalOff)
                            mixerRefreshTick++
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isLocalOff) Color(0xFFD84315) else Color(0xFF2E7D32)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = if (isLocalOff) "🎹 Local OFF (PSR-S750): ATIVO (Sem Som Duplo)"
                            else "🎹 Local ON (PSR-S750): Teclado Físico Direto",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                    Button(
                        onClick = {
                            com.example.MidiState.setLocalControlOff(isLocalOff)
                            mixerRefreshTick++
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF37474F)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("🔄 Reenviar MIDI", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Surface(
                    color = Color.Black.copy(alpha = 0.35f),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val statusText = if (currentEngine == com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE) {
                            if (isHardwareConnected) "✓ Conectado: ${connectedDevice ?: "Yamaha PSR-S750"} • Som sai nos alto-falantes do teclado"
                            else "⚠️ Conecte o cabo USB ao teclado Yamaha PSR-S750 para ouvir os sons internos"
                        } else if (currentEngine == com.example.domain.soundfont.model.SoundOutputEngine.SOUNDFONT_INTERNAL) {
                            "🔊 SoundFonts C++ Oboe no celular + Envio USB MIDI automático para canais com timbres do PSR-S750"
                        } else {
                            "🔀 Som simultâneo: Hardware PSR-S750 (USB MIDI) + SoundFonts C++ no celular"
                        }

                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (currentEngine == com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE && !isHardwareConnected)
                                Color(0xFFFFB74D) else Color(0xFF81C784)
                        )
                    }
                }
            }
        }

        // PLAYER CONTROLS
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        ) {
            Column(modifier = Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { if (isPlaying) viewModel.stop() else viewModel.play() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isPlaying) Color.Red else Color(0xFF4CAF50)
                        ),
                        modifier = Modifier.size(100.dp, 60.dp)
                    ) {
                        Text(if (isPlaying) "STOP" else "START", fontWeight = FontWeight.Bold)
                    }
                    
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("BPM: ${bpm.toInt()}", fontWeight = FontWeight.Bold)
                        Row {
                            Button(onClick = { viewModel.setBpm(bpm - 1f) }) { Text("-") }
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(onClick = { viewModel.setBpm(bpm + 1f) }) { Text("+") }
                        }
                    }

                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Button(
                            onClick = { viewModel.toggleMetronome() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isMetronomeOn) Color(0xFFE91E63) else MaterialTheme.colorScheme.surface
                            ),
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                if (isMetronomeOn) "⏱ Click ON" else "⏱ Click OFF",
                                color = if (isMetronomeOn) Color.White else MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                        TextButton(
                            onClick = { showMetronomeDialog = true },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                        ) {
                            Text("⚙ Timbre/Peça", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                
                Spacer(modifier = Modifier.height(14.dp))
                
                // ARRANGEMENT BUTTONS: INTRO (Pre Intro + Intro A..D)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ArrangementButton("Pre Intro", StyleSection.PreIntro, currentSection, viewModel)
                    ArrangementButton("Intro A", StyleSection.IntroA, currentSection, viewModel)
                    ArrangementButton("Intro B", StyleSection.IntroB, currentSection, viewModel)
                    ArrangementButton("Intro C", StyleSection.IntroC, currentSection, viewModel)
                    ArrangementButton("Intro D", StyleSection.IntroD, currentSection, viewModel)
                }
                Spacer(modifier = Modifier.height(8.dp))

                // ARRANGEMENT BUTTONS: MAIN A..D
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ArrangementButton("Main A", StyleSection.MainA, currentSection, viewModel)
                    ArrangementButton("Main B", StyleSection.MainB, currentSection, viewModel)
                    ArrangementButton("Main C", StyleSection.MainC, currentSection, viewModel)
                    ArrangementButton("Main D", StyleSection.MainD, currentSection, viewModel)
                }
                Spacer(modifier = Modifier.height(8.dp))

                // ARRANGEMENT BUTTONS: FILL A..D (Direct Fill-in buttons)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ArrangementButton("Fill A", StyleSection.FillInAA, currentSection, viewModel)
                    ArrangementButton("Fill B", StyleSection.FillInBB, currentSection, viewModel)
                    ArrangementButton("Fill C", StyleSection.FillInCC, currentSection, viewModel)
                    ArrangementButton("Fill D", StyleSection.FillInDD, currentSection, viewModel)
                    ArrangementButton("Break", StyleSection.Break, currentSection, viewModel)
                }
                Spacer(modifier = Modifier.height(8.dp))

                // ARRANGEMENT BUTTONS: AUTO FILL TOGGLE + ENDING A..D + POST ENDING
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { viewModel.toggleAutoFill() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isAutoFillOn) Color(0xFFFF6D00) else MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = if (isAutoFillOn) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    ) {
                        Text(
                            if (isAutoFillOn) "Auto Fill: ON" else "Auto Fill: OFF",
                            fontWeight = if (isAutoFillOn) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                    ArrangementButton("Ending A", StyleSection.EndingA, currentSection, viewModel)
                    ArrangementButton("Ending B", StyleSection.EndingB, currentSection, viewModel)
                    ArrangementButton("Ending C", StyleSection.EndingC, currentSection, viewModel)
                    ArrangementButton("Ending D", StyleSection.EndingD, currentSection, viewModel)
                    ArrangementButton("Post End", StyleSection.PostEnding, currentSection, viewModel)
                }

                Spacer(modifier = Modifier.height(8.dp))

                // OMB 11.0 LIVE PERFORMANCE ROW: FADE IN/OUT (6S), SYNC START, SYNC STOP, BARLOOP, BLOCK TEMPO, TOUCH VARIATIONS, HOLD FILL
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val syncStartOn = com.example.MidiState.syncStartArmed
                    val syncStopOn = com.example.MidiState.syncStopEnabled
                    val barloopOn = com.example.MidiState.barloopActive
                    val blockTempoOn = com.example.MidiState.blockTempoLocked
                    val touchVarOn = com.example.MidiState.touchSensitiveVariations
                    val holdFillOn = com.example.MidiState.fillHoldToRepeatActive
                    val fadeDir = com.example.MidiState.fadeDirection
                    val fadePct = (com.example.MidiState.fadeGain * 100f).toInt()

                    Surface(
                        color = Color(0xFF1E293B),
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.size(26.dp),
                        onClick = {
                            activeHelpPopup = "Funções Ao Vivo (Fade In/Out 6s, Sync Start/Stop, Barloop, Touch Var & Hold Fill)" to
                                "1. 🌅 Fade In / 🌇 Fade Out (6s): Se o ritmo estiver parado, inicia com rampa linear de volume (CC#11 Expression 0% -> 100% em 6 segundos). Se o ritmo estiver tocando, faz Fade Out (100% -> 0% em 6 segundos) e para automaticamente ao zerar!\n" +
                                "2. ⚡ Sync Start: Arma o início sincronizado. O ritmo dispara no exato milissegundo em que você toca um acorde na mão esquerda.\n" +
                                "3. 🛑 Sync Stop: Enquanto ativo, o ritmo toca apenas enquanto você segura o acorde na mão esquerda. Ao soltar os dedos, o ritmo para e re-arma o Sync Start!\n" +
                                "4. 🔁 Barloop (Drum+Bass): Muta temporariamente os canais harmônicos (Ch 12..16) e mantém apenas Bateria + Baixo rodando em loop livre.\n" +
                                "5. 🔒 Tempo Lock: Trava o BPM atual para que trocar de música ou carregar outro arquivo .STY não altere o andamento.\n" +
                                "6. 🖐 Touch Var A..D: Muda automaticamente a variação Main A..D conforme a força (velocity) com que você ataca o acorde na mão esquerda (<53=A, 53..82=B, 83..107=C, ≥108=D).\n" +
                                "7. 🔂 Hold Fill: Repete a virada (Fill-In) continuamente enquanto estiver ativo."
                        }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("ⓘ", fontSize = 12.sp, color = Color(0xFFFFD54F), fontWeight = FontWeight.Bold)
                        }
                    }

                    Button(
                        onClick = { viewModel.engine.triggerFadeInOrOut() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = when (fadeDir) {
                                1 -> Color(0xFF00897B)
                                -1 -> Color(0xFFC62828)
                                else -> Color(0xFF37474F)
                            }
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        val fadeLabel = when (fadeDir) {
                            1 -> "🌅 Fade In: $fadePct%"
                            -1 -> "🌇 Fade Out: $fadePct%"
                            else -> if (isPlaying) "🌇 Fade Out (6s)" else "🌅 Fade In (6s)"
                        }
                        Text(
                            fadeLabel,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }

                    Button(
                        onClick = { com.example.MidiState.syncStartArmed = !syncStartOn },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (syncStartOn) Color(0xFFE65100) else Color(0xFF263238)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(
                            if (syncStartOn) "⚡ Sync Start: ARMADO" else "⚡ Sync Start",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }

                    Button(
                        onClick = {
                            com.example.MidiState.syncStopEnabled = !syncStopOn
                            if (com.example.MidiState.syncStopEnabled && !isPlaying) {
                                com.example.MidiState.syncStartArmed = true
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (syncStopOn) Color(0xFFD84315) else Color(0xFF263238)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(
                            if (syncStopOn) "🛑 Sync Stop: ON" else "🛑 Sync Stop",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }

                    Button(
                        onClick = { com.example.MidiState.barloopActive = !barloopOn },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (barloopOn) Color(0xFFAD1457) else Color(0xFF263238)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(
                            if (barloopOn) "🔁 Barloop (Drum+Bass): ON" else "🔁 Barloop",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }

                    Button(
                        onClick = { com.example.MidiState.blockTempoLocked = !blockTempoOn },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (blockTempoOn) Color(0xFF00838F) else Color(0xFF263238)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(
                            if (blockTempoOn) "🔒 Tempo Lock: ON" else "🔓 Tempo Lock",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }

                    Button(
                        onClick = { com.example.MidiState.touchSensitiveVariations = !touchVarOn },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (touchVarOn) Color(0xFF6A1B9A) else Color(0xFF263238)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(
                            if (touchVarOn) "🖐 Touch Var A..D: ON" else "🖐 Touch Var A..D",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }

                    Button(
                        onClick = { com.example.MidiState.fillHoldToRepeatActive = !holdFillOn },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (holdFillOn) Color(0xFFF57F17) else Color(0xFF263238)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(
                            if (holdFillOn) "🔂 Hold Fill: ON" else "🔂 Hold Fill",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                }
            }
        }

        // CHORD DETECTOR & PARALLEL MULTI-ENGINE SWITCHER (YAMAHA SFF1/SFF2 • KORG Pa CV1..CV6 • KETRON SD • ROLAND G8)
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
        ) {
            val activeEngine = com.example.MidiState.activeArrangerEngine
            val currentChordId = currentChord?.type?.yamahaId ?: 0
            val activeCvIndex = remember(activeEngine, currentChordId, com.example.MidiState.korgFullCv6Enabled) {
                com.example.domain.audio.NativeAudioBridge.classifyChordVariation(
                    playedChordId = currentChordId,
                    enableFullCv6 = (activeEngine == com.example.ArrangerEngineType.KORG_PA && com.example.MidiState.korgFullCv6Enabled)
                )
            }
            val cvBadgeLabel = remember(activeEngine, activeCvIndex, com.example.MidiState.korgFullCv6Enabled) {
                when (activeEngine) {
                    com.example.ArrangerEngineType.YAMAHA -> "CASM Ctab/Ctb2 (34 Acordes)"
                    com.example.ArrangerEngineType.KORG_PA -> when (activeCvIndex) {
                        0 -> "CV1 [MAJ]"
                        1 -> "CV2 [MIN]"
                        2 -> "CV3 [7TH]"
                        3 -> "CV4 [DIM / m7b5]"
                        4 -> "CV5 [MAJ7 / 6]"
                        5 -> "CV6 [SUS / AUG]"
                        else -> "CV1 [MAJ]"
                    }
                    com.example.ArrangerEngineType.KETRON_SD -> when (activeCvIndex) {
                        0 -> "KPAT [MAJ • Tab 14/28]"
                        1 -> "KPAT [MIN • Tab 9/29]"
                        else -> "KPAT [7TH • Tab 33]"
                    }
                    com.example.ArrangerEngineType.ROLAND_G8 -> when (activeCvIndex) {
                        0 -> "STL [MAJ Mode]"
                        1 -> "STL [MIN Mode]"
                        else -> "STL [7TH Mode]"
                    }
                }
            }

            Column(modifier = Modifier.padding(16.dp)) {
                // CHAVEADOR DE MOTOR DE ARRANJOS EM PARALELO (YAMAHA | KORG Pa | KETRON | ROLAND)
                Surface(
                    color = Color(0xFF0F172A),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "⚙️ CHAVEADOR DE MOTOR DE ARRANJOS (C++ / OBOE)",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color(0xFFFFD54F),
                                modifier = Modifier.weight(1f)
                            )
                            Surface(
                                color = Color(activeEngine.badgeColorHex),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = cvBadgeLabel,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            com.example.ArrangerEngineType.entries.forEach { engineOption ->
                                val isSelected = activeEngine == engineOption
                                Button(
                                    onClick = {
                                        com.example.MidiState.activeArrangerEngine = engineOption
                                        // Re-avalia o acorde ativo imediatamente com as regras do novo motor
                                        currentChord?.let { ch ->
                                            viewModel.engine.onChordChangedMidMeasure(ch, ch.bassKey)
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isSelected) Color(engineOption.badgeColorHex) else Color(0xFF1E293B)
                                    ),
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(42.dp)
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            text = engineOption.shortLabel,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = Color.White,
                                            maxLines = 1
                                        )
                                        Text(
                                            text = engineOption.brandTag,
                                            fontSize = 8.sp,
                                            color = if (isSelected) Color(0xFFFFF8E1) else Color(0xFF94A3B8),
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }

                        Text(
                            text = activeEngine.descriptionPt,
                            fontSize = 10.sp,
                            color = Color(0xFFCBD5E1)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = activeEngine.fullTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        color = Color(0xFF1E293B),
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.size(24.dp),
                        onClick = {
                            activeHelpPopup = "Motores de Arranjos Paralelos (Yamaha • Korg Pa • Ketron SD • Roland G8)" to
                                "1. MOTOR YAMAHA SFF1/SFF2 (Original Intocado):\n" +
                                "• Usa as regras CASM originais (Ctab/Ctb2), NTR/NTT nativos, MegaVoice Filter e o Humanizador de 5 Eixos exclusivo Yamaha.\n\n" +
                                "2. MOTOR KORG Pa-SERIES (Pa5X / Pa4X / .STI CV1..CV6):\n" +
                                "• Parallel Bass NTT (0x06000cdd): Preserva o desenho do riff de baixo e adapta cirurgicamente 3ª menor/maior, 5ª diminuta/aumentada e 7ª maior/menor.\n" +
                                "• BassToLowest (0x0400067f): Em acordes invertidos (ex: C/E, G/B), move apenas a fundamental da linha de baixo para a nota do pedal sem destruir o riff!\n" +
                                "• Wrap-Around Point (C..B): Define o limite de oitava onde o baixo e acompanhamento dobram automaticamente.\n" +
                                "• Close Voicing & Guitar Mode 6 Cordas: Condução de vozes próxima em Acc 1..5 e shapes reais de violão.\n\n" +
                                "3. MOTORES KETRON SD/AUDYA (.KPAT) & ROLAND G8/EV (.STL):\n" +
                                "• Tabelas cromáticas NTT12 Ketron (Riff, Chord, Guitar) e adaptação harmônica MAJ/MIN/7TH Roland.\n" +
                                "• Todos os 4 motores compartilham o banco interno Yamaha PSR-S750, SoundFonts (.SF2/.SFZ) em C++/Oboe e as 126 MultiVoices!"
                        }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("ⓘ", fontSize = 12.sp, color = Color(0xFF80CBC4), fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))

                Surface(
                    color = Color(0xFF141E2B),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Acorde Atual (Debounce 45ms):",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            val holdOn = com.example.MidiRhythmState.isLeftHoldEnabled || com.example.MidiState.isLeftVoiceHoldEnabled
                            Text(
                                text = if (holdOn) "🔒 Hold Mão Esq.: ON (Sustenta até novo acorde)"
                                else "🔓 Hold Mão Esq.: OFF (Corta ao soltar teclas)",
                                fontSize = 10.sp,
                                color = if (holdOn) Color(0xFF80DEEA) else Color(0xFFFFCC80)
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            val chordStr = currentChord?.let { "${it.displayName} (${com.example.ui.validation.translateChordName(it.displayName)})" } ?: "Nenhum"
                            Text(
                                text = chordStr,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color(0xFF4DD0E1),
                                maxLines = 1
                            )
                            Text(
                                text = "${activeEngine.shortLabel} • $cvBadgeLabel",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(activeEngine.badgeColorHex),
                                maxLines = 1
                            )
                        }
                    }
                }

                if (com.example.MidiState.confirmRestartProtected) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        color = Color(0xFF4A148C),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { com.example.MidiState.confirmRestartProtected = false }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "🛡️ Confirm Restart Ativo (Pós-Ending): Toque um acorde na zona esquerda ou toque aqui para liberar",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFFFD54F)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // 8 Modos de Reconhecimento de Acordes (OMB10 & OMB11 Freeform) + Pedais de Acorde + Chord Hold
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Modo de Reconhecimento & Pedais (OMB 11.0):",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        color = Color(0xFF1E293B),
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.size(20.dp),
                        onClick = {
                            activeHelpPopup = "Modos de Dedilhado (Fingering) & Chord Hold" to
                                "• Fingered (Padrão): Reconhece acordes completos de 3 ou 4 notas.\n" +
                                "• Single Finger / One Finger: 1 tecla = Maior; +1 tecla preta abaixo = 7ª; +1 tecla branca abaixo = Menor.\n" +
                                "• On Bass (1+2): Detecta inversões de baixo (ex: C/E, D/F#, G/B) usando a nota mais grave.\n" +
                                "• Jazz / Organ / Rootless: Permite acordes sem fundamental.\n" +
                                "• Freeform (OMB 11): Detecta acordes em qualquer região do teclado.\n" +
                                "• 🔒 Chord Hold ON/OFF: Com Hold ON, o acorde permanece ativo ao tirar a mão esquerda. Com Hold OFF, ao tirar a mão esquerda o som de Split/Lower corta imediatamente sem re-disparar notas!"
                        }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("ⓘ", fontSize = 11.sp, color = Color(0xFF80DEEA), fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val leftHoldOn = com.example.MidiRhythmState.isLeftHoldEnabled
                    Button(
                        onClick = {
                            val nextHold = !leftHoldOn
                            viewModel.engine.sendCommand(com.example.domain.arranger.ArrangerCommand.ToggleLeftHold(nextHold))
                            if (!nextHold) {
                                com.example.MidiState.isLeftVoiceHoldEnabled = false
                                com.example.domain.midi.GlobalMidiRouter.releaseHeldLeftVoiceNotes()
                                com.example.domain.midi.GlobalMidiRouter.resetLeftHandLatch()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (leftHoldOn) Color(0xFF0277BD) else Color(0xFF455A64)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(
                            if (leftHoldOn) "🔒 Chord Hold: ON" else "🔓 Chord Hold: OFF",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }

                    com.example.domain.models.ChordFingeringMode.values().forEach { mode ->
                        val isSelected = com.example.MidiState.chordFingeringMode == mode
                        Button(
                            onClick = { com.example.MidiState.chordFingeringMode = mode },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isSelected) Color(0xFF00897B) else Color(0xFF263238)
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(32.dp)
                        ) {
                            Text(mode.shortLabel, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }
                    val pedalLocked = com.example.MidiState.chordFixationPedalActive
                    Button(
                        onClick = { com.example.MidiState.chordFixationPedalActive = !pedalLocked },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (pedalLocked) Color(0xFFD32F2F) else Color(0xFF455A64)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(if (pedalLocked) "🔒 Fix Pedal: ON" else "🔓 Fix Pedal", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                    val minorPedal = com.example.MidiState.minorChordPedalActive
                    Button(
                        onClick = {
                            com.example.MidiState.minorChordPedalActive = !minorPedal
                            viewModel.engine.chordDetector.evaluateChordNow()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (minorPedal) Color(0xFF1565C0) else Color(0xFF455A64)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(if (minorPedal) "🎹 Minor Pedal: ON" else "🎹 Minor Pedal", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // MultiVoice Right-Hand Auto-Harmony (Close Harmony / Wide Harmony / Vocal 3V) & Style Loudness Correction
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Auto-Harmony, Normalizador de Estilos & Proteção GM/XG:",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        color = Color(0xFF1E293B),
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.size(20.dp),
                        onClick = {
                            activeHelpPopup = "Auto-Harmony, Style Loudness & Anti-Apito Tyros/XG" to
                                "1. 🎶 Close Duet / Wide Harmony / Trio Vocal 3V:\n" +
                                "• Gera vozes harmônicas automáticas abaixo da melodia que você toca na mão direita, baseadas nas notas do acorde ativo na mão esquerda!\n" +
                                "• COMO TESTAR: Segure um acorde de Dó Maior (C) na mão esquerda, ative 'Close Duet' e toque uma nota única na mão direita — você ouvirá um dueto afinado no acorde!\n\n" +
                                "2. 🎚️ Style Loudness (Off / Average / Fixed) & Curva A..D:\n" +
                                "• Nivela automaticamente o volume de estilos .STY que foram gravados muito altos ou muito baixos, e aplica a progressão dinâmica entre Main A (suave) até Main D (clímax).\n\n" +
                                "3. 🛡️ Anti-Apito Tyros/XG:\n" +
                                "• Converte MegaVoices do Tyros/Genos (Bank MSB 8) para instrumentos GM equivalentes e filtra notas de ruído de traste (>G#5) que soam como apitos agudos em SoundFonts GM.\n\n" +
                                "4. 🎹 3 Teclas Adjacentes (C+C#+D = Fill / F+F#+G = Ending):\n" +
                                "• Permite disparar Viradas (Fill) ou Finalizações (Ending) apertando 3 semitons juntos na ponta esquerda do teclado!"
                        }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("ⓘ", fontSize = 11.sp, color = Color(0xFF80DEEA), fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val closeOn = com.example.MidiState.enableCloseHarmony
                    val wideOn = com.example.MidiState.enableWideHarmony
                    val vocal3On = com.example.MidiState.enableVocalHarmony3
                    val loudnessOn = com.example.MidiState.styleLoudnessNormalization
                    val loudnessMode = com.example.MidiState.styleLoudnessMode
                    val antiWhistleOn = com.example.MidiState.antiWhistleFilterEnabled
                    val threeAdjMode = com.example.MidiState.threeAdjacentTriggerMode

                    Button(
                        onClick = {
                            com.example.MidiState.enableCloseHarmony = !closeOn
                            if (!com.example.MidiState.enableCloseHarmony && !com.example.MidiState.enableWideHarmony && !com.example.MidiState.enableVocalHarmony3) {
                                com.example.domain.midi.GlobalMidiRouter.releaseAllHarmonyNotes()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (closeOn) Color(0xFF7B1FA2) else Color(0xFF263238)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(if (closeOn) "🎶 Close Duet: ON" else "🎶 Close Duet", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }

                    Button(
                        onClick = {
                            com.example.MidiState.enableWideHarmony = !wideOn
                            if (!com.example.MidiState.enableCloseHarmony && !com.example.MidiState.enableWideHarmony && !com.example.MidiState.enableVocalHarmony3) {
                                com.example.domain.midi.GlobalMidiRouter.releaseAllHarmonyNotes()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (wideOn) Color(0xFF512DA8) else Color(0xFF263238)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(if (wideOn) "🎶 Wide Harmony: ON" else "🎶 Wide Harmony", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }

                    Button(
                        onClick = {
                            com.example.MidiState.enableVocalHarmony3 = !vocal3On
                            if (!com.example.MidiState.enableCloseHarmony && !com.example.MidiState.enableWideHarmony && !com.example.MidiState.enableVocalHarmony3) {
                                com.example.domain.midi.GlobalMidiRouter.releaseAllHarmonyNotes()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (vocal3On) Color(0xFFC2185B) else Color(0xFF263238)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(if (vocal3On) "🎤 Trio Vocal 3V: ON" else "🎤 Trio Vocal 3V", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }

                    Button(
                        onClick = {
                            val nextMode = when (loudnessMode) {
                                com.example.StyleLoudnessMode.OFF -> com.example.StyleLoudnessMode.AVERAGE
                                com.example.StyleLoudnessMode.AVERAGE -> com.example.StyleLoudnessMode.FIXED
                                com.example.StyleLoudnessMode.FIXED -> com.example.StyleLoudnessMode.OFF
                            }
                            com.example.MidiState.styleLoudnessMode = nextMode
                            viewModel.engine.recalculateStyleLoudnessNow()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = when (loudnessMode) {
                                com.example.StyleLoudnessMode.OFF -> Color(0xFF263238)
                                com.example.StyleLoudnessMode.AVERAGE -> Color(0xFF00796B)
                                com.example.StyleLoudnessMode.FIXED -> Color(0xFF0277BD)
                            }
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(
                            "🎚️ Style Loudness: ${loudnessMode.shortLabel}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }

                    Button(
                        onClick = { com.example.MidiState.styleLoudnessNormalization = !loudnessOn },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (loudnessOn) Color(0xFF00695C) else Color(0xFF263238)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(
                            if (loudnessOn) "📊 Curva A..D: ON" else "📊 Curva A..D: OFF",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }

                    Button(
                        onClick = { com.example.MidiState.antiWhistleFilterEnabled = !antiWhistleOn },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (antiWhistleOn) Color(0xFF2E7D32) else Color(0xFF263238)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(
                            if (antiWhistleOn) "🛡️ Anti-Apito Tyros/XG: ON" else "🛡️ Anti-Apito: OFF",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }

                    Button(
                        onClick = {
                            val entries = com.example.ThreeAdjacentNotesMode.entries
                            val nextIdx = (entries.indexOf(threeAdjMode) + 1) % entries.size
                            com.example.MidiState.threeAdjacentTriggerMode = entries[nextIdx]
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (threeAdjMode != com.example.ThreeAdjacentNotesMode.OFF) Color(0xFFE65100) else Color(0xFF263238)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(
                            "🎹 ${threeAdjMode.shortLabel}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                }

                // Harmony Velocity Percentage (OMB 11.0 0x1000AC10..0x1000AF20)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Harmony Vel: ${com.example.MidiState.harmonyVolumePercent}%",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.width(105.dp)
                    )
                    Slider(
                        value = com.example.MidiState.harmonyVolumePercent.toFloat(),
                        onValueChange = { com.example.MidiState.harmonyVolumePercent = it.toInt().coerceIn(10, 120) },
                        valueRange = 10f..120f,
                        modifier = Modifier.weight(1f).height(24.dp)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                // 7 Modos de Harmonia e Efeitos da Mão Direita (OMB 10 + 11: Dueto, Trio, Block 4-Vozes, Oitava, Strum RH, Echo BPM, Trill) + Curva de Teclado
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Efeitos de Harmonia Mão Direita (OMB 10/11) & Curva Touch:",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        color = Color(0xFF1E293B),
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.size(20.dp),
                        onClick = {
                            activeHelpPopup = "7 Efeitos de Harmonia da Mão Direita & Curva de Toque (OMB 10 + 11)" to
                                "1. 🎶 Dueto (1 Voz) / Trio (2 Vozes) / Block 4-Way (3 Vozes):\n" +
                                "• Harmoniza cada nota da mão direita com 1, 2 ou 3 notas do acorde da mão esquerda dentro da mesma oitava (voicing fechado de Big Band / Jazz).\n\n" +
                                "2. 🎹 Oitava (-12st):\n" +
                                "• Dobra a melodia da mão direita exatamente 1 oitava abaixo.\n\n" +
                                "3. 🎸 Strum RH (Dedilhado de Violão na Mão Direita):\n" +
                                "• Dispara as vozes de harmonia com atraso progressivo de palhetada (12..35ms entre cada corda).\n\n" +
                                "4. 🔁 Echo BPM (Delay Sincronizado) & 〰️ Trill (Trinado):\n" +
                                "• Echo repete a nota no tempo exato do BPM (1/4, 1/8, 1/12 tercina, 1/16) com decaimento 70% -> 50% -> 30%.\n" +
                                "• Trill alterna rapidamente entre a nota tocada e a nota do acorde/semitom superior enquanto a tecla estiver pressionada!\n\n" +
                                "5. 🖐 Curva Touch (Normal / Soft / Hard / Fixa):\n" +
                                "• Ajusta a resposta de força (velocity) das teclas ao vivo."
                        }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("ⓘ", fontSize = 11.sp, color = Color(0xFF80DEEA), fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val activeRhMode = com.example.MidiState.rightHandEffectMode
                    com.example.RightHandHarmonyEffectMode.entries.forEach { mode ->
                        val isSelected = activeRhMode == mode
                        Button(
                            onClick = {
                                com.example.MidiState.rightHandEffectMode = mode
                                if (mode == com.example.RightHandHarmonyEffectMode.OFF &&
                                    !com.example.MidiState.enableCloseHarmony &&
                                    !com.example.MidiState.enableWideHarmony &&
                                    !com.example.MidiState.enableVocalHarmony3
                                ) {
                                    com.example.domain.midi.GlobalMidiRouter.releaseAllHarmonyNotes()
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isSelected) Color(0xFF00838F) else Color(0xFF263238)
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(30.dp)
                        ) {
                            Text(
                                mode.shortLabel,
                                fontSize = 10.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                color = Color.White
                            )
                        }
                    }
                }

                if (com.example.MidiState.rightHandEffectMode == com.example.RightHandHarmonyEffectMode.ECHO_REPEAT ||
                    com.example.MidiState.rightHandEffectMode == com.example.RightHandHarmonyEffectMode.TRILL
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Subdivisão BPM:", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        listOf(0 to "1/4", 1 to "1/8", 2 to "1/12 (Triplet)", 3 to "1/16").forEach { (idx, label) ->
                            val sel = com.example.MidiState.rightHandEchoSubdivision == idx
                            Button(
                                onClick = { com.example.MidiState.rightHandEchoSubdivision = idx },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (sel) Color(0xFF0277BD) else Color(0xFF37474F)
                                ),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(26.dp)
                            ) {
                                Text(label, fontSize = 10.sp, color = Color.White)
                            }
                        }
                    }
                } else if (com.example.MidiState.rightHandEffectMode == com.example.RightHandHarmonyEffectMode.STRUM_RH) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Strum Delay: ${com.example.MidiState.rightHandStrumDelayMs}ms",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(105.dp)
                        )
                        Slider(
                            value = com.example.MidiState.rightHandStrumDelayMs.toFloat(),
                            onValueChange = { com.example.MidiState.rightHandStrumDelayMs = it.toInt().coerceIn(8, 45) },
                            valueRange = 8f..45f,
                            modifier = Modifier.weight(1f).height(22.dp)
                        )
                    }
                }

                // Seletor de Curva de Sensibilidade do Teclado (Touch Response: Normal, Soft, Hard, Fixa)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Curva Touch:", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    val activeCurve = com.example.MidiState.velocityCurve
                    com.example.VelocityCurve.entries.forEach { curve ->
                        val isSelected = activeCurve == curve
                        Button(
                            onClick = { com.example.MidiState.velocityCurve = curve },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isSelected) Color(0xFF558B2F) else Color(0xFF263238)
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(26.dp)
                        ) {
                            Text(
                                curve.name,
                                fontSize = 10.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                color = Color.White
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Controles Globais para Todos os 4 Motores (YAMAHA, KORG Pa, KETRON SD, ROLAND G8):
                // 1) Botão ON/OFF para Dedilhado de Baixo / Arpejo na Mão Esquerda (Legato Bass Walk + Mid-Measure Retrigger)
                // 2) Painel do Humanizador de 5 Eixos disponível para os 4 motores com chave ON/OFF dedicada
                var showHumanizerPanel by remember { mutableStateOf(false) }
                Surface(
                    color = Color(0xFF1A2430),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        // Controle ON/OFF: Dedilhado de Baixo / Arpejo na Mão Esquerda (Legato Bass Walk + Mid-Measure Retrigger)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val lhWalkOn = com.example.MidiState.leftHandBassWalkRetriggerEnabled
                            Button(
                                onClick = { com.example.MidiState.leftHandBassWalkRetriggerEnabled = !lhWalkOn },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (lhWalkOn) Color(0xFF2E7D32) else Color(0xFF37474F)
                                ),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.weight(1f).height(30.dp)
                            ) {
                                Text(
                                    text = if (lhWalkOn) "🎹 Dedilhado Baixo / Arpejo Mão Esq. (Walk + Retrigger): ON" else "🎹 Dedilhado Baixo / Arpejo Mão Esq. (Troca Limpa): OFF",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                color = Color(0xFF263238),
                                shape = RoundedCornerShape(50),
                                modifier = Modifier.size(22.dp),
                                onClick = {
                                    activeHelpPopup = "Dedilhado de Baixo / Arpejo na Mão Esquerda (ON / OFF)" to
                                        "Controla a resposta ao movimentar os dedos da mão esquerda enquanto segura um acorde:\n\n" +
                                        "• ON (Ativado): Permite caminhar com o contrabaixo (Legato Bass Walk) e re-disparar notas de acompanhamento no meio do compasso (Mid-Measure Retrigger) ao mexer os dedos da mão esquerda.\n" +
                                        "• OFF (Troca Limpa): Desativa o disparo imediato ao mexer os dedos da mão esquerda, trocando os acordes de forma 100% limpa sem arpejar ou caminhar o baixo nos movimentos intermediários."
                                }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text("ⓘ", fontSize = 11.sp, color = Color(0xFFFFD54F), fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        // Cabeçalho do Humanizador de 5 Eixos (Disponível nos 4 Motores com botão ON/OFF)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                val humOn = com.example.MidiState.humanizer5AxisEnabled
                                Button(
                                    onClick = { com.example.MidiState.humanizer5AxisEnabled = !humOn },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (humOn) Color(0xFF00838F) else Color(0xFF37474F)
                                    ),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                    modifier = Modifier.height(26.dp)
                                ) {
                                    Text(
                                        text = if (humOn) "🎲 Humanizador 5 Eixos: ON" else "🎲 Humanizador 5 Eixos: OFF",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                }
                                Surface(
                                    color = Color(0xFF263238),
                                    shape = RoundedCornerShape(50),
                                    modifier = Modifier.size(20.dp),
                                    onClick = {
                                        activeHelpPopup = "Humanizador de 5 Eixos (Disponível nos 4 Motores)" to
                                            "Aplica micro-variações humanas no loop do acompanhamento (pode ser ligado ou desligado em qualquer um dos 4 motores):\n" +
                                            "1. Bass Variety (0..10): Sorteia variações de dinâmica e notas de passagem no contrabaixo a cada compasso.\n" +
                                            "2. Pitch Variety (0..10): Transpõe pequenas notas melódicas do acompanhamento exatamente +1 ou -1 oitava (±12 semitons).\n" +
                                            "3. Velocity Variety (0..10): Adiciona variação humana na força das notas do ritmo.\n" +
                                            "4. NoteStart Timing (0..10): Micro-deslocamento de ticks no ataque das notas (swing humano).\n" +
                                            "5. NoteLength (0..10): Varia a articulação (staccato vs legato) escalando a duração entre 1/8 e 7/8."
                                    }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text("ⓘ", fontSize = 11.sp, color = Color(0xFFFFD54F), fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            TextButton(
                                onClick = { showHumanizerPanel = !showHumanizerPanel },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                modifier = Modifier.height(26.dp)
                            ) {
                                Text(
                                    if (showHumanizerPanel) "▲ Ocultar Eixos" else "▼ Configurar Eixos",
                                    fontSize = 11.sp,
                                    color = Color(0xFFFFD54F),
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        if (showHumanizerPanel) {
                            @Composable
                            fun HumanizeAxisRow(label: String, value: Int, onChange: (Int) -> Unit) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        "$label: $value",
                                        fontSize = 11.sp,
                                        color = if (com.example.MidiState.humanizer5AxisEnabled) Color.White else Color.Gray,
                                        modifier = Modifier.width(135.dp)
                                    )
                                    Slider(
                                        value = value.toFloat(),
                                        onValueChange = { onChange(it.toInt().coerceIn(0, 10)) },
                                        valueRange = 0f..10f,
                                        steps = 9,
                                        enabled = com.example.MidiState.humanizer5AxisEnabled,
                                        modifier = Modifier.weight(1f).height(22.dp)
                                    )
                                }
                            }

                            HumanizeAxisRow("1. Bass Variety (5ª/8ª/Passagem)", com.example.MidiState.humanizeBassVariety) {
                                com.example.MidiState.humanizeBassVariety = it
                            }
                            HumanizeAxisRow("2. Pitch Variety (±1 Oct)", com.example.MidiState.humanizePitchVariety) {
                                com.example.MidiState.humanizePitchVariety = it
                            }
                            HumanizeAxisRow("3. Velocity Variety", com.example.MidiState.humanizeVelocityVariety) {
                                com.example.MidiState.humanizeVelocityVariety = it
                            }
                            HumanizeAxisRow("4. NoteStart Timing", com.example.MidiState.humanizeNoteStartVariety) {
                                com.example.MidiState.humanizeNoteStartVariety = it
                            }
                            HumanizeAxisRow("5. NoteLength (1/8..7/8)", com.example.MidiState.humanizeNoteLengthVariety) {
                                com.example.MidiState.humanizeNoteLengthVariety = it
                            }
                        }
                    }
                }

                if (activeEngine != com.example.ArrangerEngineType.YAMAHA) {
                    Spacer(modifier = Modifier.height(6.dp))
                    var showEngineRulesPanel by remember { mutableStateOf(true) }
                    val noteNames12 = remember { listOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B") }
                    Surface(
                        color = Color(0xFF1A1829),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    val panelHeader = when (activeEngine) {
                                        com.example.ArrangerEngineType.KORG_PA ->
                                            "🎛️ Regras Exclusivas KORG Pa (NTT • BassToLowest • Wrap-Around • CV1-CV6)"
                                        com.example.ArrangerEngineType.KETRON_SD ->
                                            "🎛️ Regras Exclusivas KETRON SD (NTT12 Riff/Chord • BassToLowest)"
                                        com.example.ArrangerEngineType.ROLAND_G8 ->
                                            "🎛️ Regras Exclusivas ROLAND G8 (Adaptive Close Voicing • Bass Inversion)"
                                        else -> "🎛️ Regras ${activeEngine.shortLabel}"
                                    }
                                    Text(
                                        text = panelHeader,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFFFB74D)
                                    )
                                }
                                TextButton(
                                    onClick = { showEngineRulesPanel = !showEngineRulesPanel },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    modifier = Modifier.height(26.dp)
                                ) {
                                    Text(
                                        if (showEngineRulesPanel) "▲ Ocultar" else "▼ Configurar",
                                        fontSize = 11.sp,
                                        color = Color(0xFFFFD54F),
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            if (showEngineRulesPanel && activeEngine == com.example.ArrangerEngineType.KORG_PA) {
                                Text(
                                    text = "Modo NTT / Transposição Harmônica Korg Pa (${com.example.MidiState.korgNttMode.shortLabel}):",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFE2E8F0)
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    com.example.KorgNttMode.entries.forEach { nttOpt ->
                                        val isSel = com.example.MidiState.korgNttMode == nttOpt
                                        Button(
                                            onClick = {
                                                com.example.MidiState.korgNttMode = nttOpt
                                                currentChord?.let { ch ->
                                                    viewModel.engine.onChordChangedMidMeasure(ch, ch.bassKey)
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = if (isSel) Color(activeEngine.badgeColorHex) else Color(0xFF263238)
                                            ),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                            modifier = Modifier.height(28.dp)
                                        ) {
                                            Text(
                                                text = nttOpt.shortLabel,
                                                fontSize = 10.sp,
                                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                                color = Color.White
                                            )
                                        }
                                    }
                                }

                                // Chaves de Regras Exclusivas Korg Pa (Todas ativáveis/desativáveis mantendo 100% da documentação Korg Pa)
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    val nttTablesOn = com.example.MidiState.korgNttTablesEnabled
                                    Button(
                                        onClick = {
                                            com.example.MidiState.korgNttTablesEnabled = !nttTablesOn
                                            currentChord?.let { ch ->
                                                viewModel.engine.onChordChangedMidMeasure(ch, ch.bassKey)
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (nttTablesOn) Color(0xFF1565C0) else Color(0xFF263238)
                                        ),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text(
                                            if (nttTablesOn) "📊 Tabelas NTT Korg (0x081d7b): ON" else "📊 Tabelas NTT Korg: OFF (Puro 3ª/5ª/7ª)",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }

                                    val closeVoiceOn = com.example.MidiState.korgCloseVoicingEnabled
                                    Button(
                                        onClick = {
                                            com.example.MidiState.korgCloseVoicingEnabled = !closeVoiceOn
                                            currentChord?.let { ch ->
                                                viewModel.engine.onChordChangedMidMeasure(ch, ch.bassKey)
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (closeVoiceOn) Color(0xFF00838F) else Color(0xFF263238)
                                        ),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text(
                                            if (closeVoiceOn) "🎹 Close Voicing (Acc 1..5): ON" else "🎹 Close Voicing (Acc 1..5): OFF",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }

                                    val bassLowestOn = com.example.MidiState.korgBassToLowest
                                    Button(
                                        onClick = {
                                            com.example.MidiState.korgBassToLowest = !bassLowestOn
                                            currentChord?.let { ch ->
                                                viewModel.engine.onChordChangedMidMeasure(ch, ch.bassKey)
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (bassLowestOn) Color(0xFFE65100) else Color(0xFF263238)
                                        ),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text(
                                            if (bassLowestOn) "🎸 Bass Inversion (BassToLowest): ON" else "🎸 Bass Inversion: OFF",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }

                                    val wrapAroundOn = com.example.MidiState.korgWrapAroundEnabled
                                    Button(
                                        onClick = {
                                            com.example.MidiState.korgWrapAroundEnabled = !wrapAroundOn
                                            currentChord?.let { ch ->
                                                viewModel.engine.onChordChangedMidMeasure(ch, ch.bassKey)
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (wrapAroundOn) Color(0xFFEF6C00) else Color(0xFF263238)
                                        ),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text(
                                            if (wrapAroundOn) "🔄 Wrap-Around Korg: ON" else "🔄 Wrap-Around Korg: OFF (CASM HighKey)",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }

                                    val fullCv6On = com.example.MidiState.korgFullCv6Enabled
                                    Button(
                                        onClick = { com.example.MidiState.korgFullCv6Enabled = !fullCv6On },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (fullCv6On) Color(0xFF6A1B9A) else Color(0xFF263238)
                                        ),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text(
                                            if (fullCv6On) "🔀 Korg CV1..CV6: ON" else "🔀 CV1..CV3 (Maj/Min/7th)",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }

                                    val setChordRetrigOn = com.example.MidiState.korgMidMeasureRetriggerEnabled
                                    Button(
                                        onClick = { com.example.MidiState.korgMidMeasureRetriggerEnabled = !setChordRetrigOn },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (setChordRetrigOn) Color(0xFF2E7D32) else Color(0xFF263238)
                                        ),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text(
                                            if (setChordRetrigOn) "⚡ SetChord Retrigger: ON" else "⚡ SetChord Retrigger: OFF",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }

                                    val subOctaveBassOn = com.example.MidiState.korgOctaveBassEnabled
                                    Button(
                                        onClick = {
                                            com.example.MidiState.korgOctaveBassEnabled = !subOctaveBassOn
                                            currentChord?.let { ch ->
                                                viewModel.engine.onChordChangedMidMeasure(ch, ch.bassKey)
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (subOctaveBassOn) Color(0xFFC62828) else Color(0xFF263238)
                                        ),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text(
                                            if (subOctaveBassOn) "🔊 Sub-Octave Bass (-12st): ON" else "🔊 Sub-Octave Bass: OFF",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }
                                }

                                // Seletor Wrap-Around Point Korg (Ponto de Quebra do Contrabaixo C..B, padrão G)
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val wrapKey = com.example.MidiState.korgWrapAroundKey.coerceIn(0, 11)
                                    val wrapEnabled = com.example.MidiState.korgWrapAroundEnabled
                                    Text(
                                        text = if (wrapEnabled) "Wrap-Around (${noteNames12[wrapKey]}):" else "Wrap-Around (OFF):",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (wrapEnabled) Color(0xFFFFCC80) else Color(0xFF90A4AE)
                                    )
                                    noteNames12.forEachIndexed { keyIdx, keyName ->
                                        val isKeySel = wrapEnabled && wrapKey == keyIdx
                                        Button(
                                            onClick = {
                                                com.example.MidiState.korgWrapAroundEnabled = true
                                                com.example.MidiState.korgWrapAroundKey = keyIdx
                                                currentChord?.let { ch ->
                                                    viewModel.engine.onChordChangedMidMeasure(ch, ch.bassKey)
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = if (isKeySel) Color(0xFFFF6D00) else Color(0xFF263238)
                                            ),
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                            modifier = Modifier.height(24.dp)
                                        ) {
                                            Text(
                                                text = keyName,
                                                fontSize = 9.sp,
                                                fontWeight = if (isKeySel) FontWeight.ExtraBold else FontWeight.Normal,
                                                color = Color.White
                                            )
                                        }
                                    }
                                }
                            } else if (showEngineRulesPanel && activeEngine == com.example.ArrangerEngineType.KETRON_SD) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    val ketronRiffOn = com.example.MidiState.ketronRiffModeEnabled
                                    Button(
                                        onClick = {
                                            com.example.MidiState.ketronRiffModeEnabled = !ketronRiffOn
                                            currentChord?.let { ch ->
                                                viewModel.engine.onChordChangedMidMeasure(ch, ch.bassKey)
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (ketronRiffOn) Color(0xFF2E7D32) else Color(0xFF1565C0)
                                        ),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text(
                                            if (ketronRiffOn) "📊 Ketron NTT12: RIFF / PARALLEL (NTT 2)" else "📊 Ketron NTT12: CHORD (NTT 1)",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }

                                    val ketronBassOn = com.example.MidiState.ketronBassToLowest
                                    Button(
                                        onClick = {
                                            com.example.MidiState.ketronBassToLowest = !ketronBassOn
                                            currentChord?.let { ch ->
                                                viewModel.engine.onChordChangedMidMeasure(ch, ch.bassKey)
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (ketronBassOn) Color(0xFFE65100) else Color(0xFF263238)
                                        ),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text(
                                            if (ketronBassOn) "🎸 Ketron BassToLowest: ON" else "🎸 Ketron BassToLowest: OFF",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }
                                }
                            } else if (showEngineRulesPanel && activeEngine == com.example.ArrangerEngineType.ROLAND_G8) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    val rolandCloseOn = com.example.MidiState.rolandCloseVoicingEnabled
                                    Button(
                                        onClick = {
                                            com.example.MidiState.rolandCloseVoicingEnabled = !rolandCloseOn
                                            currentChord?.let { ch ->
                                                viewModel.engine.onChordChangedMidMeasure(ch, ch.bassKey)
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (rolandCloseOn) Color(0xFF6A1B9A) else Color(0xFF263238)
                                        ),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text(
                                            if (rolandCloseOn) "🎹 Roland Adaptive Close Voicing: ON" else "🎹 Roland Adaptive Close Voicing: OFF",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }

                                    val rolandBassOn = com.example.MidiState.rolandBassInversionEnabled
                                    Button(
                                        onClick = {
                                            com.example.MidiState.rolandBassInversionEnabled = !rolandBassOn
                                            currentChord?.let { ch ->
                                                viewModel.engine.onChordChangedMidMeasure(ch, ch.bassKey)
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (rolandBassOn) Color(0xFFE65100) else Color(0xFF263238)
                                        ),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text(
                                            if (rolandBassOn) "🎸 Roland Bass Inversion: ON" else "🎸 Roland Bass Inversion: OFF",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // =========================================================================
                // BANCO UNIFICADO DE 90 MULTIVOICES: OMB 11.0 (42) + OMB 10.0 (48) + ENDEREÇADOR .SF2 POR CAMADA (V1..V4)
                // =========================================================================
                var selectedMvBank by remember { mutableStateOf(1) }
                var showLayerAddresser by remember { mutableStateOf(true) }
                val activeEdition = com.example.domain.preset.MultiVoicePresetBank.activeEdition
                val activeStyleFilter = com.example.domain.preset.MultiVoicePresetBank.selectedStyleFilter
                val activeMvId = com.example.domain.preset.MultiVoicePresetBank.selectedPresetId
                val activeMv = com.example.domain.preset.MultiVoicePresetBank.allPresets.firstOrNull { it.id == activeMvId }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "🎹 126 MultiVoices (PSR-S750 + DSP • OMB 11 • OMB 10):",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Surface(
                            color = Color(0xFF1E293B),
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.size(20.dp),
                            onClick = {
                                activeHelpPopup = "126 MultiVoices (PSR-S750 + DSP • OMB 11 • OMB 10)" to
                                    "1. TRÊS BANCOS COMPLETOS (126 PRESETS):\n" +
                                    "• Aba 'PSR-S750 + DSP (36)': 36 MultiVoices montados diretamente com o Banco de Vozes (S.Art!, Sweet!, Cool!, Live!, Synth) e Efeitos DSP XG (Reverb, Chorus, DSP1 e DSP2) do Yamaha PSR-S750 para Forró, Piseiro, Arrocha, Sertanejo, Gospel/Worship, Samba/Pagode, Pop/Rock, Balada e Jazz/Bossa.\n" +
                                    "• Aba 'OMB 11 (42)': Os 42 MultiVoices oficiais extraídos do One Man Band 11.0 (IDs 1..42).\n" +
                                    "• Aba 'OMB 10 (48)': Os 48 MultiVoices clássicos do One Man Band 10 (IDs 101..148).\n\n" +
                                    "2. ENDEREÇADOR DE VOZES PSR-S750, .SF2 E HARMONIA POR CAMADA (V1 a V4):\n" +
                                    "• Cada MultiVoice combina até 4 camadas simultâneas nos canais MIDI 1..4 com envio automático de SysEx XG (Reverb, Chorus, DSP1/DSP2) e CC#94.\n" +
                                    "• Você pode personalizar qualquer camada V1..V4 com outra voz do Data List PSR-S750 ou SoundFont (.sf2) e salvar sua própria combinação em '💾 Salvar Combinação'."
                            }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("ⓘ", fontSize = 11.sp, color = Color(0xFFFFD54F), fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    TextButton(
                        onClick = { showLayerAddresser = !showLayerAddresser },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(26.dp)
                    ) {
                        Text(
                            if (showLayerAddresser) "▲ Ocultar Camadas V1-V4" else "▼ Editar V1-V4 / DSP",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF69F0AE)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                // Abas de Seleção de Edição: PSR-S750 + DSP (36) | OMB 11 (42) | OMB 10 (48) | Todos (126)
                val maxBanksForEdition = when (activeEdition) {
                    com.example.domain.preset.MultiVoiceBankEdition.PSR_S750 -> 3
                    else -> 4
                }
                val safeSelectedBank = selectedMvBank.coerceIn(1, maxBanksForEdition)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    com.example.domain.preset.MultiVoiceBankEdition.entries.forEach { edition ->
                        val isEdSel = activeEdition == edition
                        Button(
                            onClick = {
                                com.example.domain.preset.MultiVoicePresetBank.activeEdition = edition
                                selectedMvBank = 1
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = when {
                                    isEdSel && edition == com.example.domain.preset.MultiVoiceBankEdition.PSR_S750 -> Color(0xFF6A1B9A)
                                    isEdSel -> Color(0xFF00897B)
                                    else -> Color(0xFF263238)
                                }
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            modifier = Modifier.height(28.dp)
                        ) {
                            Text(edition.label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    val isFilteringByStyle = activeEdition == com.example.domain.preset.MultiVoiceBankEdition.PSR_S750 &&
                        activeStyleFilter != "Todos"
                    if (!isFilteringByStyle) {
                        (1..maxBanksForEdition).forEach { bankIdx ->
                            val isBankSelected = safeSelectedBank == bankIdx
                            val bankLabel = if (activeEdition == com.example.domain.preset.MultiVoiceBankEdition.PSR_S750) {
                                when (bankIdx) {
                                    1 -> "B1 Forró/Piseiro"
                                    2 -> "B2 Arrocha/Sert."
                                    else -> "B3 Gospel/Pop/Jazz"
                                }
                            } else {
                                "B$bankIdx (${(bankIdx - 1) * 12 + 1}-${bankIdx * 12})"
                            }
                            Button(
                                onClick = { selectedMvBank = bankIdx },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isBankSelected) Color(0xFF1565C0) else Color(0xFF263238)
                                ),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(28.dp)
                            ) {
                                Text(bankLabel, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            }
                        }
                    }
                }

                // Filtro rápido por Estilo Musical para os 36 MultiVoices PSR-S750 + DSP
                if (activeEdition == com.example.domain.preset.MultiVoiceBankEdition.PSR_S750) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Estilo:", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color(0xFFCE93D8))
                        com.example.domain.preset.PsrS750MultiVoiceCatalog.styleCategories.forEach { cat ->
                            val isCatSel = activeStyleFilter == cat
                            Surface(
                                onClick = {
                                    com.example.domain.preset.MultiVoicePresetBank.selectedStyleFilter = cat
                                },
                                color = if (isCatSel) Color(0xFFAB47BC) else Color(0xFF1E293B),
                                shape = RoundedCornerShape(14.dp),
                                border = androidx.compose.foundation.BorderStroke(
                                    1.dp,
                                    if (isCatSel) Color(0xFFE1BEE7) else Color(0xFF37474F)
                                )
                            ) {
                                Text(
                                    text = cat,
                                    fontSize = 10.sp,
                                    fontWeight = if (isCatSel) FontWeight.ExtraBold else FontWeight.Medium,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }

                if (activeMv != null) {
                    val edBadge = when {
                        activeMv.id >= 500 -> "[USER #${activeMv.displayIndex}]"
                        activeMv.id in 201..299 -> "[PSR-S750 #${activeMv.displayIndex}${if (activeMv.styleTag.isNotBlank()) " • ${activeMv.styleTag}" else ""}]"
                        activeMv.id >= 101 -> "[OMB 10 #${activeMv.id - 100}]"
                        else -> "[OMB 11 #${activeMv.id}]"
                    }
                    val layersSummary = activeMv.voices.joinToString(" | ") { v ->
                        val modeEnum = com.example.domain.preset.MultiVoicePresetBank.getLayerMode(v.slot)
                        val octStr = if (v.octave > 0) "+${v.octave}oct" else if (v.octave < 0) "${v.octave}oct" else "0oct"
                        "V${v.slot}[${modeEnum.shortLabel}]:${v.patchName}($octStr,vol=${v.volume})"
                    }
                    Text(
                        text = "Ativo $edBadge ${activeMv.name}: $layersSummary",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF80CBC4)
                    )
                    activeMv.dspConfig?.let { dspCfg ->
                        Text(
                            text = "🎛️ DSP XG PSR-S750: ${dspCfg.summaryLabel}",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFE1BEE7)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                val visibleMvPresets = remember(activeEdition, activeStyleFilter, safeSelectedBank) {
                    val list = com.example.domain.preset.MultiVoicePresetBank.presets
                    if (activeEdition == com.example.domain.preset.MultiVoiceBankEdition.PSR_S750 && activeStyleFilter != "Todos") {
                        list.filter { it.styleTag.equals(activeStyleFilter, ignoreCase = true) }
                    } else {
                        list.filter { it.bankNumber == safeSelectedBank }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    visibleMvPresets.forEach { preset ->
                        val isSelected = activeMvId == preset.id
                        val displayNum = when {
                            preset.id in 201..299 -> "PSR-${preset.displayIndex}"
                            preset.id >= 101 -> "OMB10-${preset.id - 100}"
                            else -> "OMB11-${preset.id}"
                        }
                        val stylePrefix = if (preset.styleTag.isNotBlank()) "[${preset.styleTag}] " else ""
                        Button(
                            onClick = {
                                com.example.domain.preset.MultiVoicePresetBank.applyPreset(preset)
                                mixerRefreshTick++
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = when {
                                    isSelected -> Color(0xFFD84315)
                                    preset.id in 201..299 -> Color(0xFF4A148C)
                                    else -> Color(0xFF37474F)
                                }
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Text(
                                "$displayNum. $stylePrefix${preset.name}",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                    }
                }

                if (com.example.domain.preset.MultiVoicePresetBank.customUserPresets.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("⭐ Combos Usuário:", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFFD54F))
                        com.example.domain.preset.MultiVoicePresetBank.customUserPresets.forEach { customPreset ->
                            val isSelected = activeMvId == customPreset.id
                            Button(
                                onClick = {
                                    com.example.domain.preset.MultiVoicePresetBank.applyPreset(customPreset)
                                    mixerRefreshTick++
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isSelected) Color(0xFFFF8F00) else Color(0xFF283593)
                                ),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = Modifier.height(28.dp)
                            ) {
                                Text("★ ${customPreset.name}", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            }
                        }
                    }
                }

                // =========================================================================
                // ENDEREÇADOR DE VOZES YAMAHA PSR-S750 (DATA LIST), SOUNDFONT (.SF2) E MODO DE HARMONIA POR CAMADA (V1 A V4)
                // =========================================================================
                if (showLayerAddresser) {
                    val layerRefresh = mixerRefreshTick
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        color = Color(0xFF101923),
                        shape = RoundedCornerShape(10.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF00897B)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "🎛️ Endereçador de Camadas V1 a V4 (Yamaha PSR-S750 Data List + .SF2 + Harmonia OMB)",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color(0xFF69F0AE),
                                    modifier = Modifier.weight(1f)
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Button(
                                        onClick = {
                                            customMvNameInput = activeMv?.let { "${it.name} PSR" } ?: "Meu Combo PSR"
                                            showSaveCustomMvDialog = true
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF8F00)),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.height(24.dp)
                                    ) {
                                        Text("💾 Salvar Combinação", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                    }
                                    TextButton(
                                        onClick = {
                                            for (slot in 1..4) {
                                                com.example.domain.preset.MultiVoicePresetBank.bindSoundFontToLayer(slot, null)
                                                com.example.domain.preset.MultiVoicePresetBank.bindYamahaVoiceToLayer(slot, null)
                                            }
                                            mixerRefreshTick++
                                        },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        modifier = Modifier.height(24.dp)
                                    ) {
                                        Text("Resetar", fontSize = 9.sp, color = Color(0xFFFF8A80))
                                    }
                                }
                            }

                            for (slot in 1..4) {
                                val chIdx = slot - 1
                                val ve = com.example.domain.models.VoiceEngine.channels[chIdx]
                                val subVoiceDef = activeMv?.voices?.firstOrNull { it.slot == slot }
                                val manualSf = com.example.domain.preset.MultiVoicePresetBank.getLayerManualSoundFont(slot)
                                val manualYamaha = com.example.domain.preset.MultiVoicePresetBank.getLayerManualYamahaVoice(slot)
                                val autoYamaha = com.example.domain.preset.MultiVoicePresetBank.getLayerAutoYamahaVoice(slot)
                                val activeYamaha = manualYamaha ?: autoYamaha ?: com.example.InstrumentDatabase.instruments.firstOrNull {
                                    it.msb == ve.msb && it.lsb == ve.lsb && it.pc == ve.pc
                                }
                                val activeSynthSf = com.example.MidiState.soundFontSynth.getChannelVoice(chIdx)
                                val currentMode = com.example.domain.preset.MultiVoicePresetBank.getLayerMode(slot)

                                Surface(
                                    color = if (currentMode != com.example.domain.preset.MultiVoiceLayerMode.OFF) Color(0xFF1A2634) else Color(0xFF141A22),
                                    shape = RoundedCornerShape(8.dp),
                                    border = androidx.compose.foundation.BorderStroke(
                                        1.dp,
                                        if (manualSf != null || manualYamaha != null) Color(0xFF00E676)
                                        else if (currentMode != com.example.domain.preset.MultiVoiceLayerMode.OFF) Color(0xFF29B6F6).copy(alpha = 0.6f)
                                        else Color(0xFF37474F)
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                val presetPatchInfo = subVoiceDef?.let {
                                                    val oct = if (it.octave >= 0) "+${it.octave}" else "${it.octave}"
                                                    val dspStr = if (it.dsp > 0) " • DSP:${it.dsp}" else ""
                                                    "${it.patchName} • Oct:$oct • Vol:${it.volume} • Rev:${if (it.reverb >= 0) it.reverb else 40}$dspStr"
                                                } ?: "Canal $slot (${ve.voiceName}) • Vol:${ve.volume} • DSP:${ve.dsp}"
                                                Text(
                                                    text = "Camada V$slot (CH $slot) • $presetPatchInfo",
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color.White
                                                )
                                                val yamahaStatusText = when {
                                                    manualYamaha != null -> "🎹 Yamaha Manual: ${manualYamaha.name} [${manualYamaha.msb}-${manualYamaha.lsb}-${manualYamaha.pc}] (${manualYamaha.bankBadge})"
                                                    activeYamaha != null -> "🎹 Yamaha DataList: ${activeYamaha.name} [${activeYamaha.msb}-${activeYamaha.lsb}-${activeYamaha.pc}] (${activeYamaha.bankBadge})"
                                                    else -> "🎹 Yamaha: ${ve.voiceName} [${ve.msb}-${ve.lsb}-${ve.pc}]"
                                                }
                                                Text(
                                                    text = yamahaStatusText,
                                                    fontSize = 9.sp,
                                                    color = if (manualYamaha != null) Color(0xFF40C4FF) else Color(0xFFB2EBF2),
                                                    maxLines = 1
                                                )
                                                val sfStatusText = when {
                                                    manualSf != null -> "🎯 .SF2 Manual: ${manualSf.name} [Bank ${manualSf.bank}:Prog ${manualSf.program}]"
                                                    activeSynthSf != null && com.example.MidiState.autoMapMultiVoiceSf2Enabled ->
                                                        "🔄 Auto-GM .SF2: ${activeSynthSf.name} [Bank ${activeSynthSf.bank}:Prog ${activeSynthSf.program}]"
                                                    else -> "🔇 Sem .SF2 nesta camada (Modo Hardware ou toque em '📂 .SF2')"
                                                }
                                                Text(
                                                    text = sfStatusText,
                                                    fontSize = 9.sp,
                                                    color = when {
                                                        manualSf != null -> Color(0xFF69F0AE)
                                                        activeSynthSf != null -> Color(0xFF80DEEA)
                                                        else -> Color(0xFF90A4AE)
                                                    },
                                                    maxLines = 1
                                                )
                                            }

                                            Column(
                                                horizontalAlignment = Alignment.End,
                                                verticalArrangement = Arrangement.spacedBy(3.dp)
                                            ) {
                                                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                                                    Button(
                                                        onClick = { mvLayerSlotForYamahaPicker = slot },
                                                        colors = ButtonDefaults.buttonColors(
                                                            containerColor = if (manualYamaha != null) Color(0xFF00838F) else Color(0xFF283593)
                                                        ),
                                                        contentPadding = PaddingValues(horizontal = 7.dp, vertical = 2.dp),
                                                        modifier = Modifier.height(24.dp)
                                                    ) {
                                                        Text(
                                                            if (manualYamaha != null) "🎹 Trocar PSR" else "🎹 Voz PSR-S750",
                                                            fontSize = 9.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = Color.White
                                                        )
                                                    }
                                                    if (manualYamaha != null) {
                                                        Surface(
                                                            onClick = {
                                                                com.example.domain.preset.MultiVoicePresetBank.bindYamahaVoiceToLayer(slot, null)
                                                                mixerRefreshTick++
                                                            },
                                                            color = Color(0xFF4E342E),
                                                            shape = RoundedCornerShape(6.dp),
                                                            modifier = Modifier.size(width = 22.dp, height = 24.dp)
                                                        ) {
                                                            Box(contentAlignment = Alignment.Center) {
                                                                Text("✕", fontSize = 9.sp, color = Color(0xFFEF9A9A), fontWeight = FontWeight.Bold)
                                                            }
                                                        }
                                                    }
                                                }

                                                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                                                    Button(
                                                        onClick = { mvLayerSlotForSfPicker = slot },
                                                        colors = ButtonDefaults.buttonColors(
                                                            containerColor = if (manualSf != null) Color(0xFF00897B) else Color(0xFF1565C0)
                                                        ),
                                                        contentPadding = PaddingValues(horizontal = 7.dp, vertical = 2.dp),
                                                        modifier = Modifier.height(24.dp)
                                                    ) {
                                                        Text(
                                                            if (manualSf != null) "📂 Trocar .SF2" else "📂 Endereçar .SF2",
                                                            fontSize = 9.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = Color.White
                                                        )
                                                    }
                                                    if (manualSf != null) {
                                                        Surface(
                                                            onClick = {
                                                                com.example.domain.preset.MultiVoicePresetBank.bindSoundFontToLayer(slot, null)
                                                                mixerRefreshTick++
                                                            },
                                                            color = Color(0xFF4E342E),
                                                            shape = RoundedCornerShape(6.dp),
                                                            modifier = Modifier.size(width = 22.dp, height = 24.dp)
                                                        ) {
                                                            Box(contentAlignment = Alignment.Center) {
                                                                Text("✕", fontSize = 9.sp, color = Color(0xFFEF9A9A), fontWeight = FontWeight.Bold)
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        // Seletor dos 5 Modos Oficiais da Camada (Mode 0 a Mode 4)
                                        Row(
                                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("Modo V$slot:", fontSize = 9.sp, color = Color(0xFFB0BEC5), fontWeight = FontWeight.Bold)
                                            com.example.domain.preset.MultiVoiceLayerMode.entries.forEach { modeOpt ->
                                                val isModeActive = currentMode == modeOpt
                                                Button(
                                                    onClick = {
                                                        com.example.domain.preset.MultiVoicePresetBank.setLayerMode(slot, modeOpt)
                                                        mixerRefreshTick++
                                                    },
                                                    colors = ButtonDefaults.buttonColors(
                                                        containerColor = when {
                                                            !isModeActive -> Color(0xFF263238)
                                                            modeOpt == com.example.domain.preset.MultiVoiceLayerMode.OFF -> Color(0xFF546E7A)
                                                            modeOpt == com.example.domain.preset.MultiVoiceLayerMode.HARMONY_DUET -> Color(0xFF8E24AA)
                                                            modeOpt == com.example.domain.preset.MultiVoiceLayerMode.LEFT_LOWER -> Color(0xFF00838F)
                                                            modeOpt == com.example.domain.preset.MultiVoiceLayerMode.BASS_SPLIT -> Color(0xFFE65100)
                                                            else -> Color(0xFF1565C0)
                                                        }
                                                    ),
                                                    contentPadding = PaddingValues(horizontal = 7.dp, vertical = 1.dp),
                                                    modifier = Modifier.height(24.dp)
                                                ) {
                                                    Text(
                                                        modeOpt.shortLabel,
                                                        fontSize = 9.sp,
                                                        fontWeight = if (isModeActive) FontWeight.ExtraBold else FontWeight.Normal,
                                                        color = Color.White
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Virtual Chord Keyboard (for testing)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VirtualChordButton("C", listOf(48, 52, 55), viewModel)
                    VirtualChordButton("Cm", listOf(48, 51, 55), viewModel)
                    VirtualChordButton("C7", listOf(48, 52, 55, 58), viewModel)
                    VirtualChordButton("CMaj7", listOf(48, 52, 55, 59), viewModel)
                    VirtualChordButton("F", listOf(53, 57, 60), viewModel)
                    VirtualChordButton("G", listOf(55, 59, 62), viewModel)
                    VirtualChordButton("G/B", listOf(47, 55, 59, 62), viewModel)
                    VirtualChordButton("Am", listOf(57, 60, 64), viewModel)
                }

                Spacer(modifier = Modifier.height(12.dp))
                ArrangerTickMeter(viewModel = viewModel)
            }
        }
        
        // USER PRESET BANKS (REGISTRATION MEMORY A..D x 8) & AUTO-STYLE PROFILE
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1C29))
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            "💾 Registration Memory & Presets",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFFFD54F)
                        )
                        Surface(
                            color = Color(0xFF282B3A),
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.size(20.dp),
                            onClick = {
                                activeHelpPopup = "Registration Memory & Presets" to
                                    "Salva os timbres de Mão Direita 1/2, Mão Esquerda, Canais do Ritmo (CH 9-16) e parâmetros Synth SF2 sem alterar o arquivo .STY original."
                            }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("ⓘ", fontSize = 11.sp, color = Color(0xFFFFD54F), fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Button(
                        onClick = { isMemorySaveMode = !isMemorySaveMode },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isMemorySaveMode) Color(0xFFD32F2F) else Color(0xFF37474F)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(
                            if (isMemorySaveMode) "🔴 SALVAR: Toque 1-8" else "MEMORY (Salvar)",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                }

                // Style-linked non-destructive save row
                val hasProfileForCurrentStyle = com.example.domain.preset.UserPresetBankManager.hasStyleProfile(loadedStyleName)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            val saved = com.example.domain.preset.UserPresetBankManager.saveStyleProfile(
                                context = context,
                                styleName = loadedStyleName,
                                bpm = bpm
                            )
                            if (saved != null) {
                                android.widget.Toast.makeText(
                                    context,
                                    "✓ Programação vinculada a '$loadedStyleName'! Abrirá pronta automaticamente.",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                android.widget.Toast.makeText(
                                    context,
                                    "Carregue um arquivo .STY primeiro ou salve nos Slots 1-8 abaixo.",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (hasProfileForCurrentStyle) Color(0xFF2E7D32) else Color(0xFF00695C)
                        ),
                        modifier = Modifier.weight(1f).height(34.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            if (hasProfileForCurrentStyle) "✓ Atualizar Memória deste .STY"
                            else "📌 Vincular Programação a este .STY",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }

                    if (hasProfileForCurrentStyle) {
                        OutlinedButton(
                            onClick = {
                                com.example.domain.preset.UserPresetBankManager.loadStyleProfileIfExists(
                                    context = context,
                                    styleName = loadedStyleName,
                                    onUpdateBpm = { viewModel.setBpm(it) }
                                )
                                mixerRefreshTick++
                                android.widget.Toast.makeText(context, "Programação do Style recarregada!", android.widget.Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.height(34.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("🔄 Recarregar", fontSize = 11.sp, color = Color(0xFF81C784))
                        }
                    }
                }

                // Bank Selector (Banco A, B, C, D)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    com.example.domain.preset.UserPresetBankManager.bankNames.forEachIndexed { bIdx, bName ->
                        val isBankSel = com.example.domain.preset.UserPresetBankManager.selectedBankIndex == bIdx
                        Button(
                            onClick = { com.example.domain.preset.UserPresetBankManager.selectedBankIndex = bIdx },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isBankSel) Color(0xFF5E35B1) else Color(0xFF282B3A)
                            ),
                            modifier = Modifier.height(30.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                        ) {
                            Text(bName, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }
                }

                // 8 Registration Slots (1..8)
                val curBank = com.example.domain.preset.UserPresetBankManager.selectedBankIndex
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for (slotIdx in 0 until 8) {
                        val slotSnap = com.example.domain.preset.UserPresetBankManager.getSlotPreset(curBank, slotIdx)
                        val isSlotActive = com.example.domain.preset.UserPresetBankManager.activeSlotIndex == slotIdx
                        val containerColor = when {
                            isMemorySaveMode -> Color(0xFFB71C1C)
                            isSlotActive && slotSnap != null -> Color(0xFF00897B)
                            slotSnap != null -> Color(0xFF283593)
                            else -> Color(0xFF262936)
                        }
                        Button(
                            onClick = {
                                if (isMemorySaveMode) {
                                    val saved = com.example.domain.preset.UserPresetBankManager.saveToBankSlot(
                                        context = context,
                                        bankIndex = curBank,
                                        slotIndex = slotIdx,
                                        linkedStyleName = loadedStyleName,
                                        bpm = bpm
                                    )
                                    isMemorySaveMode = false
                                    mixerRefreshTick++
                                    android.widget.Toast.makeText(
                                        context,
                                        "✓ Salvo no ${com.example.domain.preset.UserPresetBankManager.bankNames[curBank]} - Slot ${slotIdx + 1} (${saved.name})",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    val ok = com.example.domain.preset.UserPresetBankManager.recallBankSlot(
                                        context = context,
                                        bankIndex = curBank,
                                        slotIndex = slotIdx,
                                        onUpdateBpm = { viewModel.setBpm(it) }
                                    )
                                    mixerRefreshTick++
                                    if (ok) {
                                        android.widget.Toast.makeText(
                                            context,
                                            "▶ Carregado Slot ${slotIdx + 1}: ${slotSnap?.name ?: ""}",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    } else {
                                        android.widget.Toast.makeText(
                                            context,
                                            "Slot ${slotIdx + 1} vazio. Ative 'MEMORY (Salvar)' e toque no Slot ${slotIdx + 1} para gravar!",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = containerColor),
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.height(48.dp)
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = "${('A' + curBank)}${slotIdx + 1}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color.White
                                )
                                Text(
                                    text = if (slotSnap != null) slotSnap.name.take(9) else "Vazio",
                                    fontSize = 9.sp,
                                    color = if (slotSnap != null) Color(0xFF80CBC4) else Color(0xFF90A4AE),
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }

        // 6 AUDIO MULTI PADS (WAV, MP3, OGG, M4A, FLAC)
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF18222C))
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            "🎛️ 6 Multi Pads de Áudio",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF4DD0E1)
                        )
                        Surface(
                            color = Color(0xFF263238),
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.size(20.dp),
                            onClick = {
                                activeHelpPopup = "Multi Pads de Áudio" to
                                    "Disparo instantâneo para uso ao vivo (Samples, Vinhetas e Loops). Suporta arquivos WAV (44.1/48kHz), MP3, OGG, M4A e FLAC."
                            }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("ⓘ", fontSize = 11.sp, color = Color(0xFF4DD0E1), fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Button(
                        onClick = { com.example.domain.multipad.MultiPadManager.stopAllPads() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text("⏹ Stop Pads", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }

                for (rowIdx in 0 until 2) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (colIdx in 0 until 3) {
                            val padIdx = rowIdx * 3 + colIdx
                            val padSlot = com.example.domain.multipad.MultiPadManager.pads[padIdx]
                            val padBg = when {
                                padSlot.isPlaying -> Color(0xFF00897B)
                                padSlot.hasAudio -> Color(0xFF263238)
                                else -> Color(0xFF1C252C)
                            }
                            Surface(
                                modifier = Modifier.weight(1f),
                                color = padBg,
                                shape = RoundedCornerShape(10.dp),
                                border = androidx.compose.foundation.BorderStroke(
                                    width = if (padSlot.isPlaying) 2.dp else 1.dp,
                                    color = if (padSlot.isPlaying) Color(0xFF64FFDA)
                                    else if (padSlot.hasAudio) Color(0xFF00ACC1)
                                    else Color(0xFF37474F)
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    // Main Pad Trigger Button
                                    Button(
                                        onClick = {
                                            if (padSlot.hasAudio) {
                                                com.example.domain.multipad.MultiPadManager.triggerPad(context, padIdx)
                                            } else {
                                                padIndexForAudioImport = padIdx
                                                padAudioPickerLauncher.launch("audio/*")
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (padSlot.isPlaying) Color(0xFF00BFA5)
                                            else if (padSlot.hasAudio) Color(0xFF006064)
                                            else Color(0xFF37474F)
                                        ),
                                        shape = RoundedCornerShape(8.dp),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                                        modifier = Modifier.fillMaxWidth().height(46.dp)
                                    ) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(
                                                text = if (padSlot.isPlaying) "🔊 PAD ${padIdx + 1}" else "PAD ${padIdx + 1}",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = Color.White,
                                                maxLines = 1
                                            )
                                            Text(
                                                text = if (padSlot.hasAudio) padSlot.name else "+ Carregar WAV",
                                                fontSize = 9.sp,
                                                color = Color(0xFFE0F7FA),
                                                maxLines = 1
                                            )
                                        }
                                    }

                                    // Botão de Loop Destacado + Ações do Pad (Importar / Parar / Limpar)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Button(
                                            onClick = { com.example.domain.multipad.MultiPadManager.toggleLoop(context, padIdx) },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = if (padSlot.isLoop) Color(0xFFFF8F00) else Color(0xFF37474F)
                                            ),
                                            shape = RoundedCornerShape(6.dp),
                                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                            modifier = Modifier.weight(1f).height(24.dp)
                                        ) {
                                            Text(
                                                text = if (padSlot.isLoop) "🔁 LOOP ON" else "1x SHOT",
                                                fontSize = 8.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = Color.White,
                                                maxLines = 1
                                            )
                                        }

                                        Surface(
                                            onClick = {
                                                padIndexForAudioImport = padIdx
                                                padAudioPickerLauncher.launch("audio/*")
                                            },
                                            color = Color(0xFF455A64),
                                            shape = RoundedCornerShape(6.dp),
                                            modifier = Modifier.size(width = 24.dp, height = 24.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text("📂", fontSize = 10.sp)
                                            }
                                        }

                                        if (padSlot.isPlaying) {
                                            Surface(
                                                onClick = { com.example.domain.multipad.MultiPadManager.stopPad(padIdx) },
                                                color = Color(0xFFC62828),
                                                shape = RoundedCornerShape(6.dp),
                                                modifier = Modifier.size(width = 24.dp, height = 24.dp)
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Text("⏹", fontSize = 10.sp, color = Color.White)
                                                }
                                            }
                                        } else if (padSlot.hasAudio) {
                                            Surface(
                                                onClick = { com.example.domain.multipad.MultiPadManager.clearPad(context, padIdx) },
                                                color = Color(0xFF4E342E),
                                                shape = RoundedCornerShape(6.dp),
                                                modifier = Modifier.size(width = 24.dp, height = 24.dp)
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Text("✕", fontSize = 10.sp, color = Color(0xFFEF9A9A))
                                                }
                                            }
                                        }
                                    }

                                    // Controle de Volume Individual do Pad (0% a 100%)
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(0.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "Vol",
                                                fontSize = 8.sp,
                                                color = Color(0xFFB0BEC5)
                                            )
                                            Text(
                                                text = "${(padSlot.volume * 100).toInt()}%",
                                                fontSize = 8.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color(0xFF80DEEA)
                                            )
                                        }
                                        Slider(
                                            value = padSlot.volume,
                                            onValueChange = { newVol ->
                                                com.example.domain.multipad.MultiPadManager.setPadVolume(context, padIdx, newVol)
                                            },
                                            valueRange = 0f..1f,
                                            colors = SliderDefaults.colors(
                                                thumbColor = Color(0xFF4DD0E1),
                                                activeTrackColor = Color(0xFF00ACC1),
                                                inactiveTrackColor = Color(0xFF37474F)
                                            ),
                                            modifier = Modifier.fillMaxWidth().height(20.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // LIVE VOICES MIXER (Only Right 1, Right 2, Left — Rhythm channels are controlled in the top vertical mixer)
        val dummyRefresh = mixerRefreshTick
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "🎹 Timbres Ao Vivo (Right 1, Right 2 & Left)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.size(20.dp),
                        onClick = {
                            activeHelpPopup = "Timbres Ao Vivo (Right 1/2 & Left)" to
                                "Toque com Teclado Completo (Right 1 / Right 2 em todas as teclas) ou ative o Split da Mão Esquerda (Left) abaixo do ponto de divisão."
                        }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("ⓘ", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // PSR-S750 Full Keyboard vs Left Split Selector Bar
                val leftChIdx = com.example.domain.models.VoiceEngine.CH_LEFT
                val leftVeState = com.example.domain.models.VoiceEngine.channels[leftChIdx]
                val isSplitOn = com.example.MidiState.isLeftSplitEnabled && leftVeState.isEnabled
                val isLeftHoldOn = com.example.MidiState.isLeftVoiceHoldEnabled
                Surface(
                    color = Color(0xFF1A222D),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = {
                                    com.example.MidiState.isLeftSplitEnabled = false
                                    com.example.MidiState.isLeftVoiceHoldEnabled = false
                                    leftVeState.isEnabled = false
                                    com.example.domain.midi.GlobalMidiRouter.releaseHeldLeftVoiceNotes()
                                    com.example.domain.audio.NativeAudioBridge.allNotesOff(leftChIdx)
                                    com.example.domain.midi_core.MidiDispatcher.sendControlChange(leftChIdx, 123, 0)
                                    mixerRefreshTick++
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (!isSplitOn) Color(0xFF00897B) else Color(0xFF2C3542)
                                ),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.weight(1f).height(34.dp)
                            ) {
                                Text(
                                    text = if (!isSplitOn) "🎹 Teclado Completo" else "🎹 Sem Split",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Button(
                                onClick = {
                                    val nextSplit = !isSplitOn
                                    com.example.MidiState.isLeftSplitEnabled = nextSplit
                                    leftVeState.isEnabled = nextSplit
                                    if (nextSplit) {
                                        if (com.example.MidiState.voice3Assignment != 1 && com.example.MidiState.voice3Assignment != 2) {
                                            com.example.MidiState.voice3Assignment = 1
                                        }
                                        leftVeState.sendVoiceConfigToDevice()
                                        com.example.domain.audio.NativeAudioBridge.allNotesOff(com.example.domain.models.VoiceEngine.CH_RIGHT1)
                                        com.example.domain.audio.NativeAudioBridge.allNotesOff(com.example.domain.models.VoiceEngine.CH_RIGHT2)
                                    } else {
                                        com.example.MidiState.isLeftVoiceHoldEnabled = false
                                        com.example.domain.midi.GlobalMidiRouter.releaseHeldLeftVoiceNotes()
                                        com.example.domain.audio.NativeAudioBridge.allNotesOff(leftChIdx)
                                        com.example.domain.midi_core.MidiDispatcher.sendControlChange(leftChIdx, 123, 0)
                                    }
                                    mixerRefreshTick++
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isSplitOn) Color(0xFF00838F) else Color(0xFF2C3542)
                                ),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.weight(1.1f).height(34.dp)
                            ) {
                                Text(
                                    text = if (isSplitOn) "✂️ Split ON (${com.example.MidiState.midiNoteName(com.example.MidiState.splitPoint)})"
                                    else "✂️ Split Mão Esq.",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Button(
                                onClick = {
                                    val nextHold = !com.example.MidiState.isLeftVoiceHoldEnabled
                                    com.example.MidiState.isLeftVoiceHoldEnabled = nextHold
                                    if (nextHold) {
                                        com.example.MidiState.isLeftSplitEnabled = true
                                        leftVeState.isEnabled = true
                                        if (com.example.MidiState.voice3Assignment != 1 && com.example.MidiState.voice3Assignment != 2) {
                                            com.example.MidiState.voice3Assignment = 1
                                        }
                                        leftVeState.sendVoiceConfigToDevice()
                                    } else {
                                        com.example.domain.midi.GlobalMidiRouter.releaseHeldLeftVoiceNotes()
                                        com.example.domain.audio.NativeAudioBridge.allNotesOff(leftChIdx)
                                        com.example.domain.midi_core.MidiDispatcher.sendControlChange(leftChIdx, 123, 0)
                                    }
                                    mixerRefreshTick++
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isLeftHoldOn) Color(0xFFD84315) else Color(0xFF2C3542)
                                ),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.weight(0.95f).height(34.dp)
                            ) {
                                Text(
                                    text = if (isLeftHoldOn) "🔒 Left Hold: ON" else "🔓 Left Hold",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        if (isSplitOn) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Ponto Split (≤ ${com.example.MidiState.midiNoteName(com.example.MidiState.splitPoint)} / Nota ${com.example.MidiState.splitPoint}):",
                                    fontSize = 10.sp,
                                    color = Color(0xFF80DEEA),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Button(
                                        onClick = {
                                            com.example.MidiState.splitPoint = (com.example.MidiState.splitPoint - 1).coerceIn(36, 84)
                                            mixerRefreshTick++
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF37474F)),
                                        contentPadding = PaddingValues(0.dp),
                                        modifier = Modifier.size(width = 28.dp, height = 24.dp)
                                    ) {
                                        Text("-1", fontSize = 9.sp, color = Color.White)
                                    }
                                    Button(
                                        onClick = {
                                            com.example.MidiState.splitPoint = 54 // Standard Yamaha F#2 (Tecla 19 PSR-S750)
                                            mixerRefreshTick++
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF263238)),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        modifier = Modifier.height(24.dp)
                                    ) {
                                        Text("F#2 (T.19)", fontSize = 9.sp, color = Color(0xFF80CBC4))
                                    }
                                    Button(
                                        onClick = {
                                            com.example.MidiState.splitPoint = (com.example.MidiState.splitPoint + 1).coerceIn(36, 84)
                                            mixerRefreshTick++
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF37474F)),
                                        contentPadding = PaddingValues(0.dp),
                                        modifier = Modifier.size(width = 28.dp, height = 24.dp)
                                    ) {
                                        Text("+1", fontSize = 9.sp, color = Color.White)
                                    }
                                    val isPolyLeft = com.example.MidiState.voice3Assignment != 2
                                    Button(
                                        onClick = {
                                            com.example.domain.midi.GlobalMidiRouter.releaseHeldLeftVoiceNotes()
                                            com.example.MidiState.voice3Assignment = if (isPolyLeft) 2 else 1
                                            mixerRefreshTick++
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (isPolyLeft) Color(0xFF00695C) else Color(0xFF4E342E)
                                        ),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        modifier = Modifier.height(24.dp)
                                    ) {
                                        Text(
                                            text = if (isPolyLeft) "🎹 Polifônico" else "🎸 Mono Bass",
                                            fontSize = 9.sp,
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                val keyboardParts = listOf(
                    Triple(com.example.domain.models.VoiceEngine.CH_RIGHT1, "Right 1 (Mão Direita 1)", Color(0xFF6A1B9A)),
                    Triple(com.example.domain.models.VoiceEngine.CH_RIGHT2, "Right 2 (Mão Direita 2 / Layer)", Color(0xFF4527A0)),
                    Triple(com.example.domain.models.VoiceEngine.CH_LEFT, "Left (Mão Esquerda / Split)", Color(0xFF00838F))
                )

                keyboardParts.forEach { (ch, partTitle, badgeColor) ->
                    val ve = com.example.domain.models.VoiceEngine.channels[ch]
                    val isPartOn = if (ch == com.example.domain.models.VoiceEngine.CH_LEFT) {
                        ve.isEnabled && com.example.MidiState.isLeftSplitEnabled
                    } else {
                        ve.isEnabled
                    }
                    val activeSf = com.example.MidiState.soundFontSynth.getChannelVoice(ch)
                        ?: viewModel.voiceManager.channelSoundFontRemap[ch]
                        ?: ve.soundFontVoice
                    val hasCustomSynth = com.example.domain.soundfont.synth.SoundFontSynthParamsManager.channelConfigs[ch]?.customEnabled == true

                    Surface(
                        color = if (isPartOn) Color(0xFF161F2C) else Color(0xFF10141C),
                        shape = RoundedCornerShape(8.dp),
                        border = androidx.compose.foundation.BorderStroke(
                            width = 1.dp,
                            color = if (isPartOn) badgeColor.copy(alpha = 0.85f) else Color(0xFF263238)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            // Linha 1: Botão ON/OFF + Título da Parte e Timbre Ativo (Largura Total sem espremer texto!)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = {
                                        val nextOn = !isPartOn
                                        ve.isEnabled = nextOn
                                        if (ch == com.example.domain.models.VoiceEngine.CH_LEFT) {
                                            com.example.MidiState.isLeftSplitEnabled = nextOn
                                            if (nextOn && com.example.MidiState.voice3Assignment != 1 && com.example.MidiState.voice3Assignment != 2) {
                                                com.example.MidiState.voice3Assignment = 1
                                            }
                                            if (!nextOn) {
                                                com.example.domain.midi.GlobalMidiRouter.releaseHeldLeftVoiceNotes()
                                            }
                                        }
                                        if (!nextOn) {
                                            com.example.domain.midi.GlobalMidiRouter.releaseChannelShiftedNotes(ch)
                                        } else if (activeSf != null) {
                                            com.example.MidiState.soundFontSynth.setChannelVoice(ch, activeSf)
                                        }
                                        mixerRefreshTick++
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isPartOn) Color(0xFF00C853) else Color(0xFF455A64)
                                    ),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier.height(28.dp)
                                ) {
                                    Text(
                                        text = if (isPartOn) "ON" else "OFF",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color.White
                                    )
                                }

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = partTitle,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = if (isPartOn) Color.White else Color(0xFF90A4AE),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val regionHint = when {
                                        !isPartOn -> "Desativado (OFF)"
                                        ch == com.example.domain.models.VoiceEngine.CH_LEFT ->
                                            "Mão Esq. (≤ ${com.example.MidiState.midiNoteName(com.example.MidiState.splitPoint)})"
                                        com.example.MidiState.isLeftSplitEnabled && com.example.domain.models.VoiceEngine.channels[com.example.domain.models.VoiceEngine.CH_LEFT].isEnabled ->
                                            "Mão Dir. (> ${com.example.MidiState.midiNoteName(com.example.MidiState.splitPoint)})"
                                        else -> "Teclado Completo"
                                    }
                                    Text(
                                        text = if (activeSf != null) "🎵 SF2: ${activeSf.name} • $regionHint"
                                        else "🎹 PSR-S750: ${ve.voiceName} • $regionHint",
                                        fontSize = 10.sp,
                                        color = if (!isPartOn) Color(0xFF78909C)
                                        else if (activeSf != null) Color(0xFFE1BEE7)
                                        else Color(0xFF80DEEA),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                if (ch == com.example.domain.models.VoiceEngine.CH_LEFT) {
                                    Button(
                                        onClick = {
                                            val nextHold = !com.example.MidiState.isLeftVoiceHoldEnabled
                                            com.example.MidiState.isLeftVoiceHoldEnabled = nextHold
                                            if (nextHold) {
                                                com.example.MidiState.isLeftSplitEnabled = true
                                                ve.isEnabled = true
                                                if (com.example.MidiState.voice3Assignment != 1 && com.example.MidiState.voice3Assignment != 2) {
                                                    com.example.MidiState.voice3Assignment = 1
                                                }
                                            } else {
                                                com.example.domain.midi.GlobalMidiRouter.releaseHeldLeftVoiceNotes()
                                            }
                                            mixerRefreshTick++
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (com.example.MidiState.isLeftVoiceHoldEnabled) Color(0xFFD84315) else Color(0xFF263238)
                                        ),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        shape = RoundedCornerShape(6.dp),
                                        modifier = Modifier.height(28.dp)
                                    ) {
                                        Text(
                                            text = if (com.example.MidiState.isLeftVoiceHoldEnabled) "🔒 Hold ON" else "🔓 Hold",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }
                                }
                            }

                            // Linha 2: Botões de Seleção de Timbre (PSR-S750 / SoundFont SF2 / Synth DSP) organizados horizontalmente
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = { channelForYamahaPicker = ch },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00838F)),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier.weight(1f).height(28.dp)
                                ) {
                                    Text("🎹 PSR-S750", fontSize = 10.sp, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1)
                                }
                                Button(
                                    onClick = { channelForSfPicker = ch },
                                    colors = ButtonDefaults.buttonColors(containerColor = badgeColor),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier.weight(1f).height(28.dp)
                                ) {
                                    Text("🎵 Timbre SF2", fontSize = 10.sp, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1)
                                }
                                if (activeSf != null) {
                                    Surface(
                                        onClick = {
                                            viewModel.voiceManager.clearMapping(ch)
                                            mixerRefreshTick++
                                        },
                                        color = Color(0xFF4E342E),
                                        shape = RoundedCornerShape(6.dp),
                                        modifier = Modifier.size(width = 28.dp, height = 28.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text("✕", fontSize = 11.sp, color = Color(0xFFEF9A9A), fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                                Button(
                                    onClick = { com.example.MidiState.openSynthForChannel(ch) },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (hasCustomSynth) Color(0xFF2E7D32) else Color(0xFF37474F)
                                    ),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier.height(28.dp)
                                ) {
                                    Text(if (hasCustomSynth) "🎛️ Synth ⚡" else "🎛️ Synth", fontSize = 10.sp, color = Color.White, maxLines = 1)
                                }
                            }

                            // Linha 3: Controle Individual de Oitava (-3..+3) e Transpose (-12..+12 st) por Parte (Mão Esq. e Dir. Independentes!)
                            Surface(
                                color = Color(0xFF0D131A),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    // Oitava Individual da Parte
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Text(
                                            text = "Oitava:",
                                            fontSize = 10.sp,
                                            color = Color(0xFFB0BEC5),
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Button(
                                            onClick = {
                                                com.example.domain.midi.GlobalMidiRouter.releaseChannelShiftedNotes(ch)
                                                ve.octaveShift = (ve.octaveShift - 1).coerceIn(-3, 3)
                                                mixerRefreshTick++
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF263238)),
                                            contentPadding = PaddingValues(0.dp),
                                            shape = RoundedCornerShape(4.dp),
                                            modifier = Modifier.size(width = 26.dp, height = 22.dp)
                                        ) {
                                            Text("-1", fontSize = 9.sp, color = Color.White, fontWeight = FontWeight.Bold)
                                        }
                                        val octText = if (ve.octaveShift > 0) "+${ve.octaveShift}" else "${ve.octaveShift}"
                                        Surface(
                                            onClick = {
                                                if (ve.octaveShift != 0) {
                                                    com.example.domain.midi.GlobalMidiRouter.releaseChannelShiftedNotes(ch)
                                                    ve.octaveShift = 0
                                                    mixerRefreshTick++
                                                }
                                            },
                                            color = if (ve.octaveShift != 0) Color(0xFF00838F) else Color(0xFF1C2632),
                                            shape = RoundedCornerShape(4.dp),
                                            modifier = Modifier.height(22.dp).widthIn(min = 28.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                                                Text(
                                                    text = octText,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    color = if (ve.octaveShift != 0) Color.White else Color(0xFF90A4AE)
                                                )
                                            }
                                        }
                                        Button(
                                            onClick = {
                                                com.example.domain.midi.GlobalMidiRouter.releaseChannelShiftedNotes(ch)
                                                ve.octaveShift = (ve.octaveShift + 1).coerceIn(-3, 3)
                                                mixerRefreshTick++
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF263238)),
                                            contentPadding = PaddingValues(0.dp),
                                            shape = RoundedCornerShape(4.dp),
                                            modifier = Modifier.size(width = 26.dp, height = 22.dp)
                                        ) {
                                            Text("+1", fontSize = 9.sp, color = Color.White, fontWeight = FontWeight.Bold)
                                        }
                                    }

                                    // Transposição Individual em Semitons da Parte
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Text(
                                            text = "Transp:",
                                            fontSize = 10.sp,
                                            color = Color(0xFFB0BEC5),
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Button(
                                            onClick = {
                                                com.example.domain.midi.GlobalMidiRouter.releaseChannelShiftedNotes(ch)
                                                ve.semitoneShift = (ve.semitoneShift - 1).coerceIn(-12, 12)
                                                mixerRefreshTick++
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF263238)),
                                            contentPadding = PaddingValues(0.dp),
                                            shape = RoundedCornerShape(4.dp),
                                            modifier = Modifier.size(width = 26.dp, height = 22.dp)
                                        ) {
                                            Text("-1", fontSize = 9.sp, color = Color.White, fontWeight = FontWeight.Bold)
                                        }
                                        val semiText = if (ve.semitoneShift > 0) "+${ve.semitoneShift}" else "${ve.semitoneShift}"
                                        Surface(
                                            onClick = {
                                                if (ve.semitoneShift != 0) {
                                                    com.example.domain.midi.GlobalMidiRouter.releaseChannelShiftedNotes(ch)
                                                    ve.semitoneShift = 0
                                                    mixerRefreshTick++
                                                }
                                            },
                                            color = if (ve.semitoneShift != 0) Color(0xFF6A1B9A) else Color(0xFF1C2632),
                                            shape = RoundedCornerShape(4.dp),
                                            modifier = Modifier.height(22.dp).widthIn(min = 28.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                                                Text(
                                                    text = "${semiText}st",
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    color = if (ve.semitoneShift != 0) Color.White else Color(0xFF90A4AE)
                                                )
                                            }
                                        }
                                        Button(
                                            onClick = {
                                                com.example.domain.midi.GlobalMidiRouter.releaseChannelShiftedNotes(ch)
                                                ve.semitoneShift = (ve.semitoneShift + 1).coerceIn(-12, 12)
                                                mixerRefreshTick++
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF263238)),
                                            contentPadding = PaddingValues(0.dp),
                                            shape = RoundedCornerShape(4.dp),
                                            modifier = Modifier.size(width = 26.dp, height = 22.dp)
                                        ) {
                                            Text("+1", fontSize = 9.sp, color = Color.White, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }

                            // Linha 4: Volume da Parte
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Vol: ${ve.volume}",
                                    fontSize = 10.sp,
                                    color = Color(0xFFCFD8DC),
                                    modifier = Modifier.width(48.dp)
                                )
                                Slider(
                                    value = ve.volume.toFloat(),
                                    onValueChange = {
                                        val v = it.toInt()
                                        ve.volume = v
                                        viewModel.voiceManager.setVolume(ch, v)
                                        com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 7, v)
                                        mixerRefreshTick++
                                    },
                                    valueRange = 0f..127f,
                                    modifier = Modifier.weight(1f).height(22.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSaveCustomMvDialog) {
        AlertDialog(
            onDismissRequest = { showSaveCustomMvDialog = false },
            title = { Text("Salvar Combinação MultiVoice (Yamaha + SF2 + Harmonia)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Salva as 4 camadas atuais (V1 a V4) com seus timbres Yamaha PSR-S750 (MSB/LSB/PC), SoundFonts, Modo de Harmonia/Split e Volumes como um novo botão MultiVoice.",
                        fontSize = 12.sp
                    )
                    OutlinedTextField(
                        value = customMvNameInput,
                        onValueChange = { customMvNameInput = it },
                        label = { Text("Nome da Combinação") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val saved = com.example.domain.preset.MultiVoicePresetBank.saveCurrentLayersAsCustomCombination(customMvNameInput)
                    showSaveCustomMvDialog = false
                    mixerRefreshTick++
                    android.widget.Toast.makeText(
                        context,
                        "✓ Combinação '${saved.name}' criada! Clique nela na barra '⭐ Combos Usuário'.",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }) {
                    Text("Salvar Combinação")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveCustomMvDialog = false }) {
                    Text("Cancelar")
                }
            }
        )
    }

    channelForYamahaPicker?.let { targetCh ->
        val ve = com.example.domain.models.VoiceEngine.channels.getOrNull(targetCh)
        val curYamaha = viewModel.voiceManager.channelRemap[targetCh]?.toDbVoice()
            ?: ve?.let {
                (com.example.InstrumentDatabase.instruments + com.example.InstrumentDatabase.drumKits).firstOrNull { yv ->
                    yv.msb == it.msb && yv.lsb == it.lsb && yv.pc == it.pc
                }
            }
        val initialCat = when (targetCh) {
            8, 9 -> "Bateria (Drum Kits)"
            10 -> "Baixo (Bass)"
            11, 12 -> "Violão & Guitarra"
            else -> "Todos"
        }
        YamahaVoicePickerModal(
            title = "Selecionar Voz Yamaha PSR-S750 (Canal ${targetCh + 1})",
            currentVoice = curYamaha,
            previewChannel = targetCh,
            includeDrumKits = targetCh in 8..9,
            initialCategory = initialCat,
            onVoiceSelected = { yv ->
                viewModel.voiceManager.setMapping(targetCh, yv.toDomainVoice())
                com.example.domain.models.VoiceEngine.channels.getOrNull(targetCh)?.let { chState ->
                    chState.isSoundFontMode = false
                    chState.soundFontVoice = null
                    chState.msb = yv.msb
                    chState.lsb = yv.lsb
                    chState.pc = yv.pc
                    chState.voiceName = yv.name
                    chState.isEnabled = true
                    if (targetCh == com.example.domain.models.VoiceEngine.CH_LEFT) {
                        com.example.MidiState.isLeftSplitEnabled = true
                    }
                    chState.sendVoiceConfigToDevice()
                }
                // Se for canal de ritmo (CH 9..16), sincroniza em todas as seções do Stylemaker também!
                if (targetCh in 8..15) {
                    val isDrumVoice = yv.msb == 127 || yv.msb == 126
                    com.example.MidiRhythmState.sectionTracks.values.forEach { secList ->
                        secList.filter { it.channel - 1 == targetCh }.forEach { trk ->
                            trk.soundFontVoice = null
                            trk.bankMsb = yv.msb
                            trk.bankLsb = yv.lsb
                            trk.program = yv.pc
                            trk.isDrumTrack = isDrumVoice
                        }
                    }
                    com.example.MidiRhythmState.tracks.firstOrNull { it.channel - 1 == targetCh }?.let { trk ->
                        com.example.MidiRhythmState.applyTrackVoice(trk, force = true)
                    }
                }
                mixerRefreshTick++
                channelForYamahaPicker = null
            },
            onDismiss = { channelForYamahaPicker = null }
        )
    }

    mvLayerSlotForYamahaPicker?.let { slotNum ->
        val chIdx = (slotNum - 1).coerceIn(0, 3)
        val curYamaha = com.example.domain.preset.MultiVoicePresetBank.getLayerManualYamahaVoice(slotNum)
            ?: com.example.domain.preset.MultiVoicePresetBank.getLayerAutoYamahaVoice(slotNum)
        YamahaVoicePickerModal(
            title = "Endereçar Voz Yamaha PSR-S750 na Camada V$slotNum (Canal $slotNum)",
            currentVoice = curYamaha,
            previewChannel = chIdx,
            includeDrumKits = false,
            onVoiceSelected = { yv ->
                com.example.domain.preset.MultiVoicePresetBank.bindYamahaVoiceToLayer(slotNum, yv)
                mixerRefreshTick++
                mvLayerSlotForYamahaPicker = null
                android.widget.Toast.makeText(
                    context,
                    "✓ Camada V$slotNum endereçada para Yamaha PSR-S750: ${yv.name} (${yv.msb}-${yv.lsb}-${yv.pc})",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            },
            onDismiss = { mvLayerSlotForYamahaPicker = null }
        )
    }

    channelForSfPicker?.let { targetCh ->
        val curVoice = com.example.MidiState.soundFontSynth.getChannelVoice(targetCh)
            ?: viewModel.voiceManager.channelSoundFontRemap[targetCh]
            ?: com.example.domain.models.VoiceEngine.channels.getOrNull(targetCh)?.soundFontVoice
        SoundFontPickerModal(
            title = "Selecionar SoundFont (Canal ${targetCh + 1})",
            currentVoice = curVoice,
            previewChannel = targetCh,
            onVoiceSelected = { sf ->
                com.example.MidiState.ensureSoundFontAudioActive(context)
                // setSoundFontMapping automatically calls setChannelVoice(targetCh, sf), enables the part,
                // and activates Left Split if targetCh == CH_LEFT
                viewModel.voiceManager.setSoundFontMapping(targetCh, sf)
                com.example.MidiRhythmState.sectionTracks.values.forEach { secTrks ->
                    secTrks.filter { it.channel - 1 == targetCh }.forEach { trk ->
                        trk.soundFontVoice = sf
                    }
                }
                if (com.example.MidiState.soundOutputEngine == com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE) {
                    com.example.MidiState.setSoundOutput(com.example.domain.soundfont.model.SoundOutputEngine.HYBRID_BOTH, context)
                }
                mixerRefreshTick++
                channelForSfPicker = null
            },
            onDismiss = { channelForSfPicker = null },
            onOpenImporter = {
                channelForSfPicker = null
                showSfImporterHelp = true
            }
        )
    }

    mvLayerSlotForSfPicker?.let { slotNum ->
        val chIdx = (slotNum - 1).coerceIn(0, 3)
        val curVoice = com.example.domain.preset.MultiVoicePresetBank.getLayerManualSoundFont(slotNum)
            ?: com.example.MidiState.soundFontSynth.getChannelVoice(chIdx)
        SoundFontPickerModal(
            title = "Endereçar SoundFont (.SF2) na Camada V$slotNum (Canal $slotNum)",
            currentVoice = curVoice,
            previewChannel = chIdx,
            onVoiceSelected = { sf ->
                com.example.MidiState.ensureSoundFontAudioActive(context)
                com.example.domain.preset.MultiVoicePresetBank.bindSoundFontToLayer(slotNum, sf)
                if (com.example.MidiState.soundOutputEngine == com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE) {
                    com.example.MidiState.setSoundOutput(com.example.domain.soundfont.model.SoundOutputEngine.HYBRID_BOTH, context)
                }
                mixerRefreshTick++
                mvLayerSlotForSfPicker = null
                android.widget.Toast.makeText(
                    context,
                    "✓ Camada V$slotNum endereçada para: ${sf.name} [Bank ${sf.bank}:Prog ${sf.program}] (${sf.filePath.substringAfterLast('/')})",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            },
            onDismiss = { mvLayerSlotForSfPicker = null },
            onOpenImporter = {
                mvLayerSlotForSfPicker = null
                showSfImporterHelp = true
            }
        )
    }

    if (showSfImporterHelp) {
        SoundFontHelpDialog(onDismiss = { showSfImporterHelp = false })
    }
}

@Composable
fun ArrangementButton(
    label: String, 
    section: StyleSection, 
    currentSection: StyleSection,
    viewModel: ArrangerViewModel
) {
    val style = viewModel.state.loadedStyle.get()
    val existsInStyle = style?.sections?.containsKey(section) == true ||
        (section == StyleSection.Break && style?.sections?.containsKey(StyleSection.FillInBA) == true)
    val isSelected = currentSection == section ||
        (section == StyleSection.Break && currentSection == StyleSection.FillInBA)
    val isFillOrBreak = section.name.startsWith("FillIn") || section == StyleSection.Break

    Button(
        onClick = { if (existsInStyle) viewModel.setSection(section) },
        enabled = existsInStyle,
        modifier = if (isFillOrBreak && existsInStyle) {
            Modifier.pointerInput(section) {
                detectTapGestures(
                    onPress = {
                        viewModel.setSection(section)
                        com.example.MidiState.fillHoldToRepeatActive = true
                        tryAwaitRelease()
                        com.example.MidiState.fillHoldToRepeatActive = false
                    }
                )
            }
        } else {
            Modifier
        },
        colors = ButtonDefaults.buttonColors(
            containerColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
            contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    ) {
        Text(label)
    }
}

@Composable
fun VirtualChordButton(
    label: String,
    notes: List<Int>,
    viewModel: ArrangerViewModel
) {
    var isPressed by remember { mutableStateOf(false) }

    Button(
        onClick = { },
        modifier = Modifier.pointerInput(Unit) {
            detectTapGestures(
                onPress = {
                    isPressed = true
                    viewModel.engine.chordDetector.clearLeftHold() // Clear previous notes to avoid stacking
                    notes.forEach { viewModel.pressLeftNote(it) }
                    tryAwaitRelease()
                    isPressed = false
                    notes.forEach { viewModel.releaseLeftNote(it) }
                }
            )
        },
        colors = ButtonDefaults.buttonColors(
            containerColor = if (isPressed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
            contentColor = if (isPressed) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    ) {
        Text(label)
    }
}

@Composable
fun MidiLearnQuickDialog(
    viewModel: ArrangerViewModel,
    onDismiss: () -> Unit
) {
    var triggerRecompose by remember { mutableStateOf(0) }

    DisposableEffect(Unit) {
        viewModel.midiMappingManager.onMappingChanged = {
            triggerRecompose++
        }
        onDispose {
            viewModel.midiMappingManager.onMappingChanged = null
            viewModel.midiMappingManager.cancelLearning()
        }
    }

    val dummy = triggerRecompose
    val currentLearning = viewModel.midiMappingManager.learningAction
    val actions = remember { com.example.domain.midi_core.MidiAction.values().toList() }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.88f),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "🎛️ Mapear Botões Físicos (MIDI Learn)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            "Toque em 'Mapear' e aperte o botão ou tecla no seu teclado físico para endereçar Start, Main A..D, Fill A..D e Break.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(
                        onClick = {
                            viewModel.midiMappingManager.clearAllMappings()
                            triggerRecompose++
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.padding(start = 8.dp)
                    ) {
                        Text("🗑️ Limpar Todos", fontSize = 11.sp)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (currentLearning != null) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "🔴 Aguardando sinal físico para: ${currentLearning.displayName}...",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = {
                                    viewModel.midiMappingManager.cancelLearning()
                                    triggerRecompose++
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                            ) {
                                Text("Cancelar", fontSize = 11.sp)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                androidx.compose.foundation.lazy.LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(actions.size) { idx ->
                        val action = actions[idx]
                        val trigger = viewModel.midiMappingManager.getTriggerForAction(action)
                        val formattedTrigger = viewModel.midiMappingManager.getFormattedTriggerForAction(action) ?: ""

                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = if (trigger != null)
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                else
                                    MaterialTheme.colorScheme.surfaceVariant
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        action.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        if (trigger != null) "✓ Endereçado: $formattedTrigger" else "Não mapeado",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (trigger != null)
                                            MaterialTheme.colorScheme.primary
                                        else
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                    )
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (trigger != null) {
                                        OutlinedButton(
                                            onClick = {
                                                viewModel.midiMappingManager.clearMapping(action)
                                                triggerRecompose++
                                            },
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                            modifier = Modifier.height(34.dp)
                                        ) {
                                            Text("🗑️ Excluir", fontSize = 11.sp)
                                        }
                                    }

                                    Button(
                                        onClick = {
                                            viewModel.midiMappingManager.startLearning(action)
                                            triggerRecompose++
                                        },
                                        enabled = currentLearning == null,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.height(34.dp)
                                    ) {
                                        Text(if (trigger != null) "Remapear" else "Mapear", fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Button(onClick = onDismiss) {
                        Text("Concluído")
                    }
                }
            }
        }
    }
}

@Composable
fun VerticalTrackFader(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float> = 0f..127f,
    accentColor: Color,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)

    Canvas(
        modifier = modifier
            .pointerInput(valueRange) {
                detectTapGestures { offset ->
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    val norm = (1f - (offset.y / h)).coerceIn(0f, 1f)
                    currentOnValueChange(valueRange.start + norm * span)
                }
            }
            .pointerInput(valueRange) {
                detectVerticalDragGestures { change, _ ->
                    change.consume()
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    val norm = (1f - (change.position.y / h)).coerceIn(0f, 1f)
                    currentOnValueChange(valueRange.start + norm * span)
                }
            }
    ) {
        val trackWidth = 8.dp.toPx()
        val thumbHeight = 14.dp.toPx()
        val thumbWidth = size.width * 0.82f
        val usableHeight = (size.height - thumbHeight).coerceAtLeast(1f)
        val centerX = size.width / 2f

        // Background slot
        drawRoundRect(
            color = Color(0xFF263238),
            topLeft = Offset(centerX - trackWidth / 2f, thumbHeight / 2f),
            size = Size(trackWidth, usableHeight),
            cornerRadius = CornerRadius(trackWidth / 2f, trackWidth / 2f)
        )

        // Active fill from bottom up to thumb
        val thumbCenterY = (thumbHeight / 2f) + (1f - fraction) * usableHeight
        val fillTop = thumbCenterY
        val fillHeight = ((size.height - thumbHeight / 2f) - fillTop).coerceAtLeast(0f)
        if (fillHeight > 0f) {
            drawRoundRect(
                color = accentColor,
                topLeft = Offset(centerX - trackWidth / 2f, fillTop),
                size = Size(trackWidth, fillHeight),
                cornerRadius = CornerRadius(trackWidth / 2f, trackWidth / 2f)
            )
        }

        // Fader cap (thumb)
        drawRoundRect(
            color = accentColor,
            topLeft = Offset(centerX - thumbWidth / 2f, thumbCenterY - thumbHeight / 2f),
            size = Size(thumbWidth, thumbHeight),
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
        )
        // Center line on fader cap
        drawLine(
            color = Color.White,
            start = Offset(centerX - thumbWidth * 0.3f, thumbCenterY),
            end = Offset(centerX + thumbWidth * 0.3f, thumbCenterY),
            strokeWidth = 1.5.dp.toPx()
        )
    }
}

@Composable
fun Omb11StyleBrowserTopPanel(
    viewModel: ArrangerViewModel,
    loadedStyleName: String,
    onStyleLoaded: (String) -> Unit,
    onImportStyClick: () -> Unit,
    onShowHelp: (String, String) -> Unit
) {
    val context = LocalContext.current
    val songbook = com.example.domain.songbook.OmbSongbookManager
    LaunchedEffect(Unit) {
        songbook.refreshUserStyles(context)
    }

    val categories = remember(songbook.styleBrowserItems.size) {
        listOf("Todos", "⭐ Favoritos", "Meus Estilos (.STY)") +
            songbook.styleBrowserItems.map { it.category }.distinct().filter { it != "Meus Estilos (.STY)" }
    }

    val filteredStyles = songbook.styleBrowserItems.filter { item ->
        val matchesCategory = when (songbook.selectedStyleCategory) {
            "Todos" -> true
            "⭐ Favoritos" -> songbook.favoriteStyleIds.contains(item.id)
            else -> item.category.equals(songbook.selectedStyleCategory, ignoreCase = true)
        }
        val q = songbook.styleSearchQuery.trim()
        val matchesQuery = q.isEmpty() ||
            item.name.contains(q, ignoreCase = true) ||
            item.category.contains(q, ignoreCase = true) ||
            item.description.contains(q, ignoreCase = true) ||
            item.formatBadge.contains(q, ignoreCase = true)
        matchesCategory && matchesQuery
    }

    Surface(
        color = Color(0xFF0E1824),
        shape = RoundedCornerShape(12.dp),
        border = androidx.compose.foundation.BorderStroke(1.5.dp, Color(0xFF0288D1)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "🎹 STYLE BROWSER OMB 11.0 (YAMAHA SFF1 Ctab & SFF2 Ctb2 GE)",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color(0xFF4FC3F7)
                        )
                        Surface(
                            color = Color(0xFF263238),
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.size(20.dp),
                            onClick = {
                                onShowHelp(
                                    "Navegador de Estilos (Style Browser SFF1 & SFF2 Ctb2)",
                                    "1. O QUE FAZ:\n" +
                                        "Permite navegar e carregar instantaneamente estilos Yamaha SFF1 (Ctab) e SFF2 (Ctb2 Guitar Edition), tanto os estilos integrados prontos para tocar quanto qualquer arquivo .STY que você importar.\n\n" +
                                        "2. TROCA QUANTIZADA NO FIM DO COMPASSO (SEM GM RESET):\n" +
                                        "Se o ritmo já estiver tocando (START), ao clicar em outro estilo aqui, o motor agenda a troca para o fim exato do compasso atual sem cortar as notas nem enviar GM Reset!\n\n" +
                                        "3. COMO TESTAR:\n" +
                                        "Clique em 'START', segure um acorde C ou Am, e toque em 'BossaNova.sty', 'BigBandSwing.sty' ou 'FunkGroove120.sty' para ouvir a transição suave!"
                                )
                            }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("ⓘ", fontSize = 11.sp, color = Color(0xFFFFD54F), fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Text(
                        "Troca de estilo quantizada no fim do compasso • Identificação automática de formato SFF1 (Ctab) e SFF2 (Ctb2)",
                        fontSize = 10.sp,
                        color = Color(0xFF90A4AE)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = onImportStyClick,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00897B)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text("+ Importar .STY", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                    TextButton(
                        onClick = { com.example.MidiState.activeTopPanelMode = "none" },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text("✕ Fechar", fontSize = 11.sp, color = Color(0xFFFF8A80), fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Barra de Busca Rápida
            OutlinedTextField(
                value = songbook.styleSearchQuery,
                onValueChange = { songbook.styleSearchQuery = it },
                placeholder = { Text("🔍 Buscar estilo por nome, categoria ou formato (SFF1 / SFF2 Ctb2)...", fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // Abas de Categorias do Style Browser
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                categories.forEach { cat ->
                    val isSel = songbook.selectedStyleCategory == cat
                    Button(
                        onClick = { songbook.selectedStyleCategory = cat },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isSel) Color(0xFF0288D1) else Color(0xFF1E293B)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Text(cat, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }

            // Lista de Estilos do Catálogo + .STY do Usuário
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (filteredStyles.isEmpty()) {
                    Text(
                        "Nenhum estilo encontrado nesta categoria. Clique em '+ Importar .STY' para adicionar arquivos do seu aparelho.",
                        fontSize = 11.sp,
                        color = Color(0xFFB0BEC5),
                        modifier = Modifier.padding(8.dp)
                    )
                }
                filteredStyles.forEach { item ->
                    val isLoaded = loadedStyleName.equals(item.name, ignoreCase = true)
                    val isFav = songbook.favoriteStyleIds.contains(item.id)
                    val isSff2 = item.formatBadge.startsWith("SFF2")

                    Surface(
                        color = if (isLoaded) Color(0xFF12324A) else Color(0xFF162230),
                        shape = RoundedCornerShape(8.dp),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (isLoaded) Color(0xFF00E676) else if (isSff2) Color(0xFF7C4DFF).copy(alpha = 0.6f) else Color(0xFF37474F)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = item.name,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = if (isLoaded) Color(0xFF69F0AE) else Color.White
                                    )
                                    Surface(
                                        color = if (isSff2) Color(0xFF512DA8) else Color(0xFF00695C),
                                        shape = RoundedCornerShape(4.dp)
                                    ) {
                                        Text(
                                            text = item.formatBadge,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                    Text(
                                        text = "${item.defaultBpm} BPM • ${item.category}",
                                        fontSize = 10.sp,
                                        color = Color(0xFF80DEEA)
                                    )
                                }
                                Text(
                                    text = item.description,
                                    fontSize = 10.sp,
                                    color = Color(0xFFB0BEC5),
                                    maxLines = 2
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                TextButton(
                                    onClick = { songbook.toggleFavoriteStyle(item.id) },
                                    contentPadding = PaddingValues(0.dp),
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Text(if (isFav) "⭐" else "☆", fontSize = 14.sp, color = Color(0xFFFFD54F))
                                }

                                Button(
                                    onClick = {
                                        try {
                                            val styFile = songbook.loadOrBuildStyFile(context, item)
                                            com.example.domain.preset.UserPresetBankManager.restoreForLoadedSty(
                                                context = context,
                                                styFile = styFile,
                                                styleName = item.name,
                                                onUpdateBpm = { savedBpm ->
                                                    if (!com.example.MidiState.blockTempoLocked) {
                                                        viewModel.setBpm(savedBpm)
                                                    }
                                                }
                                            )
                                            if (!com.example.MidiState.blockTempoLocked) {
                                                viewModel.setBpm(item.defaultBpm.toFloat())
                                            }
                                            viewModel.loadStyle(styFile)
                                            onStyleLoaded(item.name)
                                            android.widget.Toast.makeText(
                                                context,
                                                "▶ Estilo '${item.name}' (${item.formatBadge}) carregado!",
                                                android.widget.Toast.LENGTH_SHORT
                                            ).show()
                                        } catch (e: Exception) {
                                            android.widget.Toast.makeText(
                                                context,
                                                "Erro ao carregar estilo: ${e.message}",
                                                android.widget.Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isLoaded) Color(0xFF00C853) else Color(0xFF0288D1)
                                    ),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Text(
                                        if (isLoaded) "✓ Ativo" else "▶ Carregar",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArrangerTickMeter(viewModel: ArrangerViewModel) {
    val currentTick by viewModel.currentTick.collectAsState()
    Text("Tick Musical Atual: $currentTick", style = MaterialTheme.typography.bodyMedium)
    LinearProgressIndicator(
        progress = { (currentTick % 1920) / 1920f },
        modifier = Modifier.fillMaxWidth().height(8.dp),
        color = MaterialTheme.colorScheme.primary
    )
}

@Composable
fun Omb11SongbookStageCard(
    viewModel: ArrangerViewModel,
    loadedStyleName: String,
    currentSection: StyleSection,
    currentBpm: Int,
    isPlaying: Boolean = false,
    onStyleLoaded: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val songbook = com.example.domain.songbook.OmbSongbookManager
    val selectedSong = songbook.getSelectedSong()
    val leadSheetScrollState = rememberScrollState()
    var showEditDialog by remember { mutableStateOf(false) }

    val chordGridBars = remember(selectedSong?.leadSheetText) {
        songbook.extractChordGridBars(selectedSong?.leadSheetText ?: "")
    }
    var manualSelectedBarIndex by remember(selectedSong?.id) { mutableIntStateOf(0) }
    val currentBeat by viewModel.currentBeat.collectAsState()
    val activeBarIndex = if (isPlaying && chordGridBars.isNotEmpty()) {
        currentBeat.coerceAtLeast(0) % chordGridBars.size
    } else {
        manualSelectedBarIndex.coerceIn(0, (chordGridBars.size - 1).coerceAtLeast(0))
    }

    // Auto-Pilot de Palco: Envia automaticamente o acorde e a seção (Main A..D) de cada compasso da Grade 4x4 quando ativo!
    LaunchedEffect(activeBarIndex, isPlaying, songbook.autoPlayChordsEnabled, selectedSong?.id) {
        if (isPlaying && songbook.autoPlayChordsEnabled && chordGridBars.isNotEmpty()) {
            val bar = chordGridBars[activeBarIndex.coerceIn(0, chordGridBars.lastIndex)]
            bar.sectionHint?.let { sec ->
                viewModel.setSection(sec)
            }
            viewModel.engine.chordDetector.clearLeftHold()
            bar.midiNotes.forEach { note ->
                viewModel.pressLeftNote(note)
            }
        }
    }

    // Auto-scroll contínuo no palco quando ativado
    LaunchedEffect(songbook.autoScrollEnabled, songbook.autoScrollSpeed, selectedSong?.id) {
        while (songbook.autoScrollEnabled) {
            kotlinx.coroutines.delay(90L)
            val step = songbook.autoScrollSpeed.coerceIn(1, 10)
            if (leadSheetScrollState.value < leadSheetScrollState.maxValue) {
                leadSheetScrollState.scrollTo((leadSheetScrollState.value + step).coerceAtMost(leadSheetScrollState.maxValue))
            }
        }
    }

    val songFileImporterLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            var resolvedName = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "song.mid"
            try {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && cursor.moveToFirst()) {
                        val display = cursor.getString(idx)
                        if (!display.isNullOrBlank()) resolvedName = display
                    }
                }
            } catch (_: Throwable) {}

            scope.launch(Dispatchers.IO) {
                try {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    if (bytes != null) {
                        val (title, extractedLeadSheet) = songbook.importLeadSheetFromBytes(resolvedName, bytes)
                        launch(Dispatchers.Main) {
                            val newEntry = com.example.domain.songbook.OmbSongEntry(
                                id = "song_${System.currentTimeMillis()}",
                                title = title,
                                artist = "Importado (.MID/.KAR/.TXT)",
                                styleName = loadedStyleName,
                                initialSectionName = currentSection.name,
                                bpm = currentBpm,
                                multiVoiceId = com.example.domain.preset.MultiVoicePresetBank.selectedPresetId ?: 36,
                                leadSheetText = extractedLeadSheet.ifBlank { "[Intro]\nC        G        Am       F\n(Sem letras embutidas no arquivo)" }
                            )
                            songbook.saveOrUpdateSong(context, newEntry)
                            android.widget.Toast.makeText(
                                context,
                                "✓ Música '$title' importada para o Songbook!",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                } catch (e: Exception) {
                    launch(Dispatchers.Main) {
                        android.widget.Toast.makeText(context, "Erro ao importar: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    if (showEditDialog) {
        val initial = selectedSong
        var titleInput by remember { mutableStateOf(initial?.title ?: "Nova Música") }
        var artistInput by remember { mutableStateOf(initial?.artist ?: "") }
        var bpmInput by remember { mutableStateOf((initial?.bpm ?: currentBpm).toString()) }
        var mvInput by remember { mutableStateOf((initial?.multiVoiceId ?: (com.example.domain.preset.MultiVoicePresetBank.selectedPresetId ?: 36)).toString()) }
        var textInput by remember {
            mutableStateOf(
                initial?.leadSheetText ?: "[Intro]\nC           G           Am          F\nDigite a cifra acima da letra..."
            )
        }

        AlertDialog(
            onDismissRequest = { showEditDialog = false },
            title = { Text("📖 Editar / Vincular Música (Songbook OMB 11)", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = titleInput,
                        onValueChange = { titleInput = it },
                        label = { Text("Título da Música") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = artistInput,
                        onValueChange = { artistInput = it },
                        label = { Text("Artista / Banda") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = bpmInput,
                            onValueChange = { bpmInput = it.filter { ch -> ch.isDigit() } },
                            label = { Text("BPM") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = mvInput,
                            onValueChange = { mvInput = it.filter { ch -> ch.isDigit() } },
                            label = { Text("MultiVoice (1-148)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = textInput,
                        onValueChange = { textInput = it },
                        label = { Text("Cifra + Letra (Linhas alternadas de Acordes e Letras)") },
                        minLines = 7,
                        maxLines = 12,
                        textStyle = androidx.compose.ui.text.TextStyle(
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            fontSize = 13.sp
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = {
                            val newEntry = com.example.domain.songbook.OmbSongEntry(
                                id = "song_${System.currentTimeMillis()}",
                                title = titleInput.ifBlank { "Nova Música" },
                                artist = artistInput,
                                styleName = loadedStyleName,
                                initialSectionName = currentSection.name,
                                bpm = bpmInput.toIntOrNull()?.coerceIn(40, 260) ?: currentBpm,
                                multiVoiceId = mvInput.toIntOrNull()?.coerceIn(1, 999) ?: 201,
                                leadSheetText = textInput
                            )
                            songbook.saveOrUpdateSong(context, newEntry)
                            showEditDialog = false
                        }
                    ) {
                        Text("+ Salvar Como Nova", color = Color(0xFF80DEEA), fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = {
                            val updated = com.example.domain.songbook.OmbSongEntry(
                                id = initial?.id ?: "song_${System.currentTimeMillis()}",
                                title = titleInput.ifBlank { "Música" },
                                artist = artistInput,
                                styleName = loadedStyleName,
                                initialSectionName = currentSection.name,
                                bpm = bpmInput.toIntOrNull()?.coerceIn(40, 260) ?: currentBpm,
                                multiVoiceId = mvInput.toIntOrNull()?.coerceIn(1, 999) ?: 201,
                                leadSheetText = textInput
                            )
                            songbook.saveOrUpdateSong(context, updated)
                            showEditDialog = false
                        }
                    ) {
                        Text("Salvar")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditDialog = false }) {
                    Text("Cancelar")
                }
            }
        )
    }

    Surface(
        color = Color(0xFF0D1520),
        shape = RoundedCornerShape(12.dp),
        border = androidx.compose.foundation.BorderStroke(1.5.dp, Color(0xFF8E24AA)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "📖 LYRICS & CHORDS • GRADE 4 COMPASSOS/LINHA & KARAOKE (OMB 11.0)",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color(0xFFCE93D8)
                    )
                    if (selectedSong != null) {
                        val mvName = com.example.domain.preset.MultiVoicePresetBank.allPresets
                            .firstOrNull { it.id == selectedSong.multiVoiceId }?.name ?: "MV #${selectedSong.multiVoiceId}"
                        Text(
                            text = "🎵 ${selectedSong.title} • ${selectedSong.artist} | Estilo: ${selectedSong.styleName} (${selectedSong.initialSectionName}) | ${selectedSong.bpm} BPM | 🎹 $mvName",
                            fontSize = 11.sp,
                            color = Color(0xFF80DEEA)
                        )
                    }
                }
                TextButton(
                    onClick = { com.example.MidiState.activeTopPanelMode = "none" },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    modifier = Modifier.height(28.dp)
                ) {
                    Text("✕ Fechar", fontSize = 11.sp, color = Color(0xFFFF8A80), fontWeight = FontWeight.Bold)
                }
            }

            // Seletor de Músicas do Repertório (1 toque aplica Estilo + Variação + BPM + MultiVoice!)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                songbook.songs.forEach { song ->
                    val isSelected = song.id == selectedSong?.id
                    Button(
                        onClick = {
                            songbook.selectAndApplySong(context, song, viewModel)
                            if (song.styleName.isNotBlank()) {
                                onStyleLoaded(song.styleName)
                            }
                            scope.launch { leadSheetScrollState.scrollTo(0) }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isSelected) Color(0xFF8E24AA) else Color(0xFF1E293B)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(
                            "${song.title} (${song.bpm} BPM)",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                }
            }

            // =========================================================================
            // GRADE SINCRONIZADA DE 4 COMPASSOS POR LINHA (| CMaj7 | Am7 | Dm7 | G7 |)
            // =========================================================================
            Surface(
                color = Color(0xFF131D2B),
                shape = RoundedCornerShape(8.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF4FC3F7).copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "🎼 Grade de Acordes Sincronizada (4 Compassos por Linha • Compasso Atual: #${activeBarIndex + 1}/${chordGridBars.size})",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color(0xFFFFD54F)
                            )
                            Text(
                                "Toque em qualquer célula | Acorde | para enviá-lo na hora ao Arranjador, ou ative o Auto-Pilot para trocar acordes sozinho!",
                                fontSize = 9.sp,
                                color = Color(0xFFB0BEC5)
                            )
                        }
                        Button(
                            onClick = { songbook.autoPlayChordsEnabled = !songbook.autoPlayChordsEnabled },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (songbook.autoPlayChordsEnabled) Color(0xFF00C853) else Color(0xFF37474F)
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(26.dp)
                        ) {
                            Text(
                                if (songbook.autoPlayChordsEnabled) "🤖 Auto-Pilot: ON" else "🤖 Auto-Pilot: OFF",
                                fontSize = 9.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )
                        }
                    }

                    val rowsOfFour = remember(chordGridBars) { chordGridBars.chunked(4) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 128.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        rowsOfFour.forEach { barRow ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                barRow.forEach { barCell ->
                                    val isCurrentBar = barCell.barIndex == activeBarIndex
                                    Surface(
                                        color = if (isCurrentBar) Color(0xFFD84315) else Color(0xFF1E293B),
                                        shape = RoundedCornerShape(6.dp),
                                        border = androidx.compose.foundation.BorderStroke(
                                            1.dp,
                                            if (isCurrentBar) Color(0xFFFFD54F) else Color(0xFF37474F)
                                        ),
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            manualSelectedBarIndex = barCell.barIndex
                                            barCell.sectionHint?.let { viewModel.setSection(it) }
                                            viewModel.engine.chordDetector.clearLeftHold()
                                            barCell.midiNotes.forEach { n -> viewModel.pressLeftNote(n) }
                                        }
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            val secBadge = barCell.sectionHint?.name?.let { "[$it] " } ?: ""
                                            Text(
                                                text = "Bar ${barCell.barIndex + 1} $secBadge",
                                                fontSize = 8.sp,
                                                color = if (isCurrentBar) Color(0xFFFFE082) else Color(0xFF90A4AE),
                                                maxLines = 1
                                            )
                                            Text(
                                                text = "| ${barCell.chordSymbol} |",
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = Color.White,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                                repeat((4 - barRow.size).coerceAtLeast(0)) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            // Barra de Controles de Palco: Scroll Up, Scroll Down, Auto-Scroll, Fonte -/+, Importar .MID/.KAR/.TXT, Editar
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        scope.launch {
                            leadSheetScrollState.animateScrollTo((leadSheetScrollState.value - 220).coerceAtLeast(0))
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF263238)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(30.dp)
                ) {
                    Text("⬆ Scroll Up", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }

                Button(
                    onClick = {
                        scope.launch {
                            leadSheetScrollState.animateScrollTo((leadSheetScrollState.value + 220).coerceAtMost(leadSheetScrollState.maxValue))
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF263238)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(30.dp)
                ) {
                    Text("⬇ Scroll Down", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }

                Button(
                    onClick = { songbook.autoScrollEnabled = !songbook.autoScrollEnabled },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (songbook.autoScrollEnabled) Color(0xFF2E7D32) else Color(0xFF263238)
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(30.dp)
                ) {
                    Text(
                        if (songbook.autoScrollEnabled) "▶ Auto-Scroll: ON" else "⏸ Auto-Scroll",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }

                Button(
                    onClick = { songbook.fontSizeSp = (songbook.fontSizeSp - 2).coerceIn(12, 28) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF37474F)),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(30.dp)
                ) {
                    Text("A-", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }

                Button(
                    onClick = { songbook.fontSizeSp = (songbook.fontSizeSp + 2).coerceIn(12, 28) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF37474F)),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(30.dp)
                ) {
                    Text("A+", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }

                Button(
                    onClick = { songFileImporterLauncher.launch("*/*") },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00695C)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(30.dp)
                ) {
                    Text("📂 Importar .MID/.KAR/.TXT", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }

                Button(
                    onClick = { showEditDialog = true },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1565C0)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(30.dp)
                ) {
                    Text("✏️ Editar / + Música", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
            }

            // Teleprompter de Cifra + Letra em Fonte Monoespaçada de Palco
            Surface(
                color = Color(0xFF070B12),
                shape = RoundedCornerShape(8.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF263238)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(230.dp)
            ) {
                val parsedLines = remember(selectedSong?.leadSheetText) {
                    songbook.parseLeadSheetLines(selectedSong?.leadSheetText ?: "")
                }
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                        .verticalScroll(leadSheetScrollState),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    parsedLines.forEach { line ->
                        when (line.type) {
                            com.example.domain.songbook.LeadSheetLineType.SECTION_HEADER -> {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = line.text,
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                    fontSize = (songbook.fontSizeSp + 1).sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color(0xFF4FC3F7)
                                )
                            }
                            com.example.domain.songbook.LeadSheetLineType.CHORD_LINE -> {
                                Text(
                                    text = line.text,
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                    fontSize = songbook.fontSizeSp.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color(0xFFFFD54F)
                                )
                            }
                            com.example.domain.songbook.LeadSheetLineType.LYRIC_LINE -> {
                                Text(
                                    text = line.text,
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                    fontSize = songbook.fontSizeSp.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFFECEFF1)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}



