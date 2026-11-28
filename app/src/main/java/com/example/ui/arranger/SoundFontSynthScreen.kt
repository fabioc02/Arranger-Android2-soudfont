package com.example.ui.arranger

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.MidiRhythmState
import com.example.MidiState
import com.example.domain.audio.NativeAudioBridge
import com.example.domain.models.VoiceEngine
import com.example.domain.soundfont.model.SoundFontVoice
import com.example.domain.soundfont.model.SoundOutputEngine
import com.example.domain.soundfont.synth.ChannelSynthConfig
import com.example.domain.soundfont.synth.SoundFontSynthParamsManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

private data class SynthChannelSlot(
    val channel: Int,
    val shortTitle: String,
    val fullTitle: String,
    val badgeColor: Color
)

private val SYNTH_CHANNELS = listOf(
    SynthChannelSlot(0, "CH1 • Right 1", "Right 1 (Mão Direita 1)", Color(0xFF7B1FA2)),
    SynthChannelSlot(1, "CH2 • Right 2", "Right 2 (Mão Direita 2)", Color(0xFF512DA8)),
    SynthChannelSlot(2, "CH3 • Left", "Left (Mão Esquerda)", Color(0xFF00838F)),
    SynthChannelSlot(10, "CH11 • Bass", "Bass (Contrabaixo)", Color(0xFF2E7D32)),
    SynthChannelSlot(11, "CH12 • Chord 1", "Chord 1 (Violão/Base 1)", Color(0xFF1565C0)),
    SynthChannelSlot(12, "CH13 • Chord 2", "Chord 2 (Piano/Guitar 2)", Color(0xFF0277BD)),
    SynthChannelSlot(13, "CH14 • Pad", "Pad / Cordas (Strings)", Color(0xFF6A1B9A)),
    SynthChannelSlot(14, "CH15 • Phrase 1", "Phrase 1 (Metais/Solo 1)", Color(0xFFEF6C00)),
    SynthChannelSlot(15, "CH16 • Phrase 2", "Phrase 2 (Lead/Solo 2)", Color(0xFFD84315)),
    SynthChannelSlot(8, "CH9 • Sub Drum", "Rhythm 1 (Percussão)", Color(0xFFC62828)),
    SynthChannelSlot(9, "CH10 • Drums", "Rhythm 2 (Bateria Principal)", Color(0xFFB71C1C))
)

@Composable
fun SoundFontSynthScreen() {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var selectedChannel by remember { mutableIntStateOf(SoundFontSynthParamsManager.activeSelectedChannel) }
    LaunchedEffect(SoundFontSynthParamsManager.activeSelectedChannel) {
        selectedChannel = SoundFontSynthParamsManager.activeSelectedChannel
    }
    var activeSectionTab by remember { mutableIntStateOf(0) } // 0=Envelope, 1=Filtro, 2=Mod/Drive, 3=FX/Tuning
    var showSoundFontPicker by remember { mutableStateOf(false) }
    var showSoundFontManager by remember { mutableStateOf(false) }

    // Mini keyboard & hold state
    var testOctave by remember { mutableIntStateOf(4) }
    var testVelocity by remember { mutableIntStateOf(108) }
    var holdMode by remember { mutableStateOf(false) }
    val heldNotes = remember { mutableStateListOf<Int>() }

    // Ensure native engine & saved configs are initialized
    LaunchedEffect(Unit) {
        SoundFontSynthParamsManager.init(context)
        MidiState.ensureSoundFontAudioActive(context)
    }

    // Release held notes when switching channel or leaving screen
    DisposableEffect(selectedChannel) {
        SoundFontSynthParamsManager.activeSelectedChannel = selectedChannel
        onDispose {
            heldNotes.toList().forEach { n ->
                NativeAudioBridge.noteOff(selectedChannel, n)
                MidiState.soundFontSynth.noteOff(selectedChannel, n)
            }
            heldNotes.clear()
        }
    }

    val currentSlot = SYNTH_CHANNELS.find { it.channel == selectedChannel } ?: SYNTH_CHANNELS.first()
    val matchingCreatorTrack = MidiRhythmState.tracks.firstOrNull { it.channel - 1 == selectedChannel }
    val activeVoice: SoundFontVoice? = MidiState.soundFontSynth.getChannelVoice(selectedChannel)
        ?: matchingCreatorTrack?.soundFontVoice
        ?: VoiceEngine.channels.getOrNull(selectedChannel)?.soundFontVoice
        ?: MidiState.voiceManager?.channelSoundFontRemap?.get(selectedChannel)

    val config = SoundFontSynthParamsManager.channelConfigs[selectedChannel]
        ?: activeVoice?.let { SoundFontSynthParamsManager.getVoiceConfig(it.id) }
        ?: ChannelSynthConfig()

    fun applyConfig(newCfg: ChannelSynthConfig) {
        SoundFontSynthParamsManager.updateChannelConfig(
            channel = selectedChannel,
            config = newCfg,
            activeVoice = activeVoice,
            saveToVoiceProfile = SoundFontSynthParamsManager.autoBindToVoiceFile
        )
    }

    fun triggerNoteOn(note: Int) {
        MidiState.ensureSoundFontAudioActive(context)
        if (MidiState.soundOutputEngine == SoundOutputEngine.YAMAHA_HARDWARE) {
            MidiState.setSoundOutput(SoundOutputEngine.SOUNDFONT_INTERNAL, context)
        }
        if (holdMode) {
            if (heldNotes.contains(note)) {
                heldNotes.remove(note)
                NativeAudioBridge.noteOff(selectedChannel, note)
                MidiState.soundFontSynth.noteOff(selectedChannel, note)
            } else {
                heldNotes.add(note)
                NativeAudioBridge.noteOn(selectedChannel, note, testVelocity)
                if (!MidiState.oboeAudioBackend.isNativeActive) {
                    MidiState.soundFontSynth.noteOn(selectedChannel, note, testVelocity)
                }
            }
        } else {
            if (!heldNotes.contains(note)) heldNotes.add(note)
            NativeAudioBridge.noteOn(selectedChannel, note, testVelocity)
            if (!MidiState.oboeAudioBackend.isNativeActive) {
                MidiState.soundFontSynth.noteOn(selectedChannel, note, testVelocity)
            }
        }
    }

    fun triggerNoteOff(note: Int) {
        if (!holdMode) {
            heldNotes.remove(note)
            NativeAudioBridge.noteOff(selectedChannel, note)
            MidiState.soundFontSynth.noteOff(selectedChannel, note)
        }
    }

    fun stopAllHeldNotes() {
        heldNotes.toList().forEach { n ->
            NativeAudioBridge.noteOff(selectedChannel, n)
            MidiState.soundFontSynth.noteOff(selectedChannel, n)
        }
        heldNotes.clear()
        NativeAudioBridge.allNotesOff(selectedChannel)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0E0E12))
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        // 1. TOP HEADER + PART SELECTOR
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            var showSynthHelpDialog by remember { mutableStateOf(false) }
            if (showSynthHelpDialog) {
                AlertDialog(
                    onDismissRequest = { showSynthHelpDialog = false },
                    title = { Text("Sintetizador & Efeitos SF2", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
                    text = {
                        Text(
                            "Por padrão, cada SoundFont (.SF2) toca 100% com seu timbre original (BYPASS).\n\n" +
                            "Ative '⚡ SYNTH ON' somente quando desejar personalizar Cutoff, Resonance, Envelope AHDSR, Vibrato, Drive ou Reverb para o canal selecionado.",
                            fontSize = 13.sp
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = { showSynthHelpDialog = false }) {
                            Text("Entendi", fontWeight = FontWeight.Bold)
                        }
                    }
                )
            }
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    "🎛️ Sintetizador & Efeitos SF2",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Surface(
                    color = Color(0xFF282B3A),
                    shape = RoundedCornerShape(50),
                    modifier = Modifier
                        .size(20.dp)
                        .clickable { showSynthHelpDialog = true }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("ⓘ", fontSize = 11.sp, color = Color(0xFFB39DDB), fontWeight = FontWeight.Bold)
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = if (config.customEnabled) Color(0xFF2E7D32) else Color(0xFF424242),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .testTag("toggle_custom_synth_btn")
                        .clickable {
                            applyConfig(config.copy(customEnabled = !config.customEnabled))
                        }
                ) {
                    Text(
                        text = if (config.customEnabled) "⚡ SYNTH ON" else "BYPASS (SF2)",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp)
                    )
                }

                OutlinedButton(
                    onClick = {
                        SoundFontSynthParamsManager.applyDryNoSustainToChannel(selectedChannel, activeVoice)
                    },
                    modifier = Modifier.height(28.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFFB74D))
                ) {
                    Text("✂️ Sem Sustain", fontSize = 9.sp, color = Color(0xFFFFB74D), maxLines = 1, softWrap = false)
                }

                OutlinedButton(
                    onClick = {
                        SoundFontSynthParamsManager.resetChannel(selectedChannel, activeVoice)
                    },
                    modifier = Modifier.height(28.dp),
                    contentPadding = PaddingValues(horizontal = 7.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFEF5350))
                ) {
                    Text("Reset", fontSize = 10.sp, color = Color(0xFFEF5350), maxLines = 1, softWrap = false)
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // 1B. LIVE RHYTHM CREATOR TRANSPORT BAR (Play / Record Style while editing SF2 parameters!)
        Surface(
            color = Color(0xFF181824),
            shape = RoundedCornerShape(8.dp),
            border = androidx.compose.foundation.BorderStroke(
                1.dp,
                if (MidiRhythmState.isRecording) Color(0xFFE53935)
                else if (MidiRhythmState.isPlaying) Color(0xFF43A047)
                else Color(0xFF2E2E42)
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 5.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "🥁 Criador (${MidiRhythmState.currentSection.name}):",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFB39DDB),
                    maxLines = 1,
                    softWrap = false
                )

                Button(
                    onClick = {
                        MidiState.ensureSoundFontAudioActive(context)
                        MidiRhythmState.isPlaying = !MidiRhythmState.isPlaying
                        MidiRhythmState.isPaused = false
                        if (!MidiRhythmState.isPlaying) {
                            MidiRhythmState.isRecording = false
                        }
                        MidiRhythmState.syncPlaybackEngine()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (MidiRhythmState.isPlaying) Color(0xFFD32F2F) else Color(0xFF2E7D32)
                    ),
                    modifier = Modifier.height(26.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text(
                        if (MidiRhythmState.isPlaying) "⏹ Parar Ritmo" else "▶ Tocar Pistas",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false
                    )
                }

                Button(
                    onClick = {
                        MidiState.ensureSoundFontAudioActive(context)
                        MidiRhythmState.isRecording = !MidiRhythmState.isRecording
                        if (MidiRhythmState.isRecording && !MidiRhythmState.isPlaying) {
                            MidiRhythmState.isPlaying = true
                            MidiRhythmState.isPaused = false
                        }
                        MidiRhythmState.syncPlaybackEngine()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (MidiRhythmState.isRecording) Color(0xFFB71C1C) else Color(0xFF424250)
                    ),
                    modifier = Modifier.height(26.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text(
                        if (MidiRhythmState.isRecording) "🔴 GRAVANDO CCs" else "⏺ Gravar no Style",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false
                    )
                }

                if (matchingCreatorTrack != null) {
                    Button(
                        onClick = { matchingCreatorTrack.isMuted = !matchingCreatorTrack.isMuted },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (matchingCreatorTrack.isMuted) Color(0xFFC62828) else Color(0xFF37474F)
                        ),
                        modifier = Modifier.height(26.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) {
                        Text(
                            if (matchingCreatorTrack.isMuted) "🔇 Pista Mutada" else "🔊 Pista Ativa",
                            fontSize = 10.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                OutlinedButton(
                    onClick = { MidiState.requestTabSwitch?.invoke("creator") },
                    modifier = Modifier.height(26.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF7E57C2))
                ) {
                    Text("← Voltar ao Criador", fontSize = 10.sp, color = Color(0xFFD1C4E9), maxLines = 1, softWrap = false)
                }

                // Curvas de Timbre Nord Stage / WX Stage-IV (p_timbre) via C++ Oboe
                val nordTimbres = listOf(
                    0f to "Nord Normal",
                    1f to "Soft",
                    2f to "Mid",
                    3f to "Bright",
                    4f to "Dyno 1",
                    5f to "Dyno 2"
                )
                nordTimbres.forEach { (timbreIdx, label) ->
                    OutlinedButton(
                        onClick = {
                            NativeAudioBridge.setParam("p_timbre", timbreIdx)
                        },
                        modifier = Modifier.height(26.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFE53935))
                    ) {
                        Text("🔴 $label", fontSize = 9.sp, color = Color(0xFFFFCDD2), maxLines = 1, softWrap = false)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(5.dp))

        // 2. HORIZONTAL CHANNEL / PART CHIPS
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SYNTH_CHANNELS.forEach { slot ->
                val isSelected = slot.channel == selectedChannel
                val chVoice = MidiState.soundFontSynth.getChannelVoice(slot.channel)
                    ?: MidiRhythmState.tracks.firstOrNull { it.channel - 1 == slot.channel }?.soundFontVoice
                    ?: VoiceEngine.channels.getOrNull(slot.channel)?.soundFontVoice
                    ?: MidiState.voiceManager?.channelSoundFontRemap?.get(slot.channel)
                val hasCustom = SoundFontSynthParamsManager.channelConfigs[slot.channel]?.customEnabled == true

                Surface(
                    color = if (isSelected) slot.badgeColor else Color(0xFF1C1C24),
                    shape = RoundedCornerShape(8.dp),
                    border = androidx.compose.foundation.BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) Color.White else slot.badgeColor.copy(alpha = 0.45f)
                    ),
                    modifier = Modifier
                        .testTag("synth_ch_${slot.channel}")
                        .clickable {
                            selectedChannel = slot.channel
                            SoundFontSynthParamsManager.activeSelectedChannel = slot.channel
                        }
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        horizontalAlignment = Alignment.Start
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                slot.shortTitle,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                softWrap = false
                            )
                            if (hasCustom) {
                                Text("⚡", fontSize = 9.sp, color = Color(0xFFFFD54F))
                            }
                        }
                        Text(
                            chVoice?.name ?: "Sem SF2",
                            fontSize = 9.sp,
                            color = if (chVoice != null) Color(0xFFE1BEE7) else Color.Gray,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 95.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (activeSectionTab != 4) {
            // 3. ACTIVE SOUNDFONT CARD + AUTO-SAVE TO SF2 FILE
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF181820)),
                shape = RoundedCornerShape(8.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF392852))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                        Text(
                            text = "${currentSlot.fullTitle} • ${activeVoice?.name ?: "Toque em Trocar SF2 para carregar"}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Preset Ativo: ${config.presetName}",
                                fontSize = 10.sp,
                                color = Color(0xFF80CBC4),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.clickable {
                                    SoundFontSynthParamsManager.autoBindToVoiceFile = !SoundFontSynthParamsManager.autoBindToVoiceFile
                                }
                            ) {
                                Checkbox(
                                    checked = SoundFontSynthParamsManager.autoBindToVoiceFile,
                                    onCheckedChange = { SoundFontSynthParamsManager.autoBindToVoiceFile = it },
                                    modifier = Modifier.size(18.dp),
                                    colors = CheckboxDefaults.colors(checkedColor = Color(0xFF8E24AA))
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(
                                    "Salvar no SF2",
                                    fontSize = 9.sp,
                                    color = Color(0xFFCE93D8),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { activeSectionTab = 4 },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828)),
                            modifier = Modifier
                                .height(30.dp)
                                .testTag("open_nord_reader_btn"),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Text("🔴 Nord Stage 4", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, softWrap = false)
                        }

                        Button(
                            onClick = { showSoundFontPicker = true },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6A1B9A)),
                            modifier = Modifier.height(30.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Text("🎵 Trocar SF2", fontSize = 10.sp, color = Color.White, maxLines = 1, softWrap = false)
                        }

                        OutlinedButton(
                            onClick = { showSoundFontManager = true },
                            modifier = Modifier.height(30.dp),
                            contentPadding = PaddingValues(horizontal = 7.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF7E57C2))
                        ) {
                            Text("📁", fontSize = 11.sp)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // 4. STUDIO INSTRUMENT TEMPLATES ROW (1-Tap Parameterization for Pianos, Strings, Guitars, Basses)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SoundFontSynthParamsManager.studioTemplates.forEach { tpl ->
                    val isCurrentPreset = config.presetName == tpl.config.presetName && config.customEnabled == tpl.config.customEnabled
                    Surface(
                        color = if (isCurrentPreset) Color(0xFF00695C) else Color(0xFF22222C),
                        shape = RoundedCornerShape(6.dp),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (isCurrentPreset) Color(0xFF4DB6AC) else Color(0xFF383846)
                        ),
                        modifier = Modifier
                            .testTag("synth_template_${tpl.id}")
                            .clickable {
                                applyConfig(tpl.config)
                                // Trigger a short preview chord or note so user hears the new envelope/filter immediately
                                coroutineScope.launch {
                                    MidiState.ensureSoundFontAudioActive(context)
                                    val note = if (selectedChannel == 10 || selectedChannel == 2) 48 else 60
                                    NativeAudioBridge.noteOn(selectedChannel, note, 108)
                                    delay(480)
                                    if (!holdMode) {
                                        NativeAudioBridge.noteOff(selectedChannel, note)
                                    }
                                }
                            }
                    ) {
                        Text(
                            text = tpl.label,
                            fontSize = 10.sp,
                            fontWeight = if (isCurrentPreset) FontWeight.Bold else FontWeight.Medium,
                            color = Color.White,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
        }

        // 5. PARAMETER CATEGORY TABS
        val sectionTitles = listOf(
            "📈 Envelope",
            "🎚️ Filtro",
            "🌊 Vibrato/Drive",
            "🌌 Efeitos/Tune",
            "🔴 Nord Stage"
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            sectionTitles.forEachIndexed { idx, title ->
                val selected = activeSectionTab == idx
                val isNordTab = idx == 4
                val bgColor = when {
                    selected && isNordTab -> Color(0xFFB71C1C)
                    selected -> Color(0xFF4A148C)
                    isNordTab -> Color(0xFF2D1418)
                    else -> Color(0xFF1A1A22)
                }
                val borderColor = when {
                    selected && isNordTab -> Color(0xFFFF8A80)
                    selected -> Color(0xFFBA68C8)
                    isNordTab -> Color(0xFFD32F2F)
                    else -> Color(0xFF2E2E3A)
                }
                Surface(
                    color = bgColor,
                    shape = RoundedCornerShape(6.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, borderColor),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("synth_tab_$idx")
                        .clickable { activeSectionTab = idx }
                ) {
                    Text(
                        text = title,
                        fontSize = 10.sp,
                        fontWeight = if (selected || isNordTab) FontWeight.Bold else FontWeight.Normal,
                        color = if (selected) Color.White else if (isNordTab) Color(0xFFFFCDD2) else Color(0xFFB0B0C0),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // 6. SCROLLABLE PARAMETER CONTROLS AREA
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            when (activeSectionTab) {
                0 -> {
                    // ENVELOPE AHDSR + LIVE GRAPH
                    AhdsrEnvelopeGraphCard(config = config)

                    SynthParamSliderCard(
                        title = "Attack (Ataque Inicial)",
                        subtitle = "Pianos/Violões: 2ms (rápido) • Cordas/Pads: 150ms a 600ms (suave)",
                        valueText = formatTimeSec(config.attackSec),
                        value = timeToSlider(config.attackSec, 0.001f, 3.0f),
                        onValueChange = {
                            val sec = sliderToTime(it, 0.001f, 3.0f)
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", attackSec = sec))
                        },
                        accentColor = Color(0xFF4FC3F7)
                    )

                    SynthParamSliderCard(
                        title = "Hold (Sustentação de Pico Inicial)",
                        subtitle = "Mantém o impacto máximo antes de iniciar a queda (Decay)",
                        valueText = formatTimeSec(config.holdSec),
                        value = (config.holdSec / 1.5f).coerceIn(0f, 1f),
                        onValueChange = {
                            val sec = (it * 1.5f).coerceIn(0f, 1.5f)
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", holdSec = sec))
                        },
                        accentColor = Color(0xFF29B6F6)
                    )

                    SynthParamSliderCard(
                        title = "Decay (Queda Natural da Corda)",
                        subtitle = "Tempo de queda após o ataque (Essencial para Pianos e Violões)",
                        valueText = String.format("%.2f s", config.decaySec),
                        value = timeToSlider(config.decaySec, 0.04f, 12.0f),
                        onValueChange = {
                            val sec = sliderToTime(it, 0.04f, 12.0f)
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", decaySec = sec))
                        },
                        accentColor = Color(0xFF26A69A)
                    )

                    SynthParamSliderCard(
                        title = "Sustain (Volume Mantido na Tecla Presa)",
                        subtitle = "Violão/Piano: 5% a 25% • Cordas/Órgão/Pad: 75% a 100%",
                        valueText = "${(config.sustainLevel * 100).roundToInt()}%",
                        value = config.sustainLevel.coerceIn(0f, 1f),
                        onValueChange = {
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", sustainLevel = it))
                        },
                        accentColor = Color(0xFF66BB6A)
                    )

                    SynthParamSliderCard(
                        title = "Release (Cauda ao Soltar a Tecla)",
                        subtitle = "Evita corte seco ao soltar acordes ou notas (300ms a 1.5s)",
                        valueText = formatTimeSec(config.releaseSec),
                        value = timeToSlider(config.releaseSec, 0.015f, 6.0f),
                        onValueChange = {
                            val sec = sliderToTime(it, 0.015f, 6.0f)
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", releaseSec = sec))
                        },
                        accentColor = Color(0xFFAB47BC)
                    )
                }

                1 -> {
                    // FILTER SECTION (2-Pole State Variable Resonant Filter in C++)
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF181822)),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Tipo de Filtro C++:",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                val modes = listOf(0 to "LPF (Passa-Baixa)", 1 to "BPF (Band-Pass)", 2 to "HPF (Passa-Alta)")
                                modes.forEach { (modeInt, modeLabel) ->
                                    val sel = config.filterType == modeInt
                                    Surface(
                                        color = if (sel) Color(0xFF00838F) else Color(0xFF282834),
                                        shape = RoundedCornerShape(6.dp),
                                        modifier = Modifier.clickable {
                                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", filterType = modeInt))
                                        }
                                    ) {
                                        Text(
                                            modeLabel,
                                            fontSize = 10.sp,
                                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                            color = Color.White,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    SynthParamSliderCard(
                        title = "Cutoff Frequency (Frequência de Corte)",
                        subtitle = "Controla o brilho do SoundFont (reduza para som mais macio/aveludado)",
                        valueText = "${config.cutoffHz.roundToInt()} Hz",
                        value = freqToSlider(config.cutoffHz),
                        onValueChange = {
                            val hz = sliderToFreq(it)
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", cutoffHz = hz))
                        },
                        accentColor = Color(0xFFFFB300)
                    )

                    SynthParamSliderCard(
                        title = "Resonance (Ressonância / Pico no Cutoff)",
                        subtitle = "Realça os harmônicos na frequência do Cutoff (estilo Synth / Wah)",
                        valueText = "${(config.resonance * 100).roundToInt()}%",
                        value = (config.resonance / 0.92f).coerceIn(0f, 1f),
                        onValueChange = {
                            val res = (it * 0.92f).coerceIn(0f, 0.92f)
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", resonance = res))
                        },
                        accentColor = Color(0xFFFF7043)
                    )

                    SynthParamSliderCard(
                        title = "Velocity -> Cutoff (Brilho pelo Toque)",
                        subtitle = "Toque fraco = som suave/fechado • Toque forte = som brilhante/aberto",
                        valueText = "${(config.velToFilter * 100).roundToInt()}%",
                        value = config.velToFilter.coerceIn(0f, 1f),
                        onValueChange = {
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", velToFilter = it))
                        },
                        accentColor = Color(0xFF26C6DA)
                    )

                    SynthParamSliderCard(
                        title = "Filter Envelope (Movimento do Filtro no Ataque)",
                        subtitle = "Abre o filtro no ataque da nota e fecha suavemente durante o Decay",
                        valueText = "${(config.filterEnvAmount * 100).roundToInt()}%",
                        value = ((config.filterEnvAmount + 1f) * 0.5f).coerceIn(0f, 1f),
                        onValueChange = {
                            val amt = (it * 2f - 1f).coerceIn(-1f, 1f)
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", filterEnvAmount = amt))
                        },
                        accentColor = Color(0xFFBA68C8)
                    )
                }

                2 -> {
                    // VIBRATO LFO, DRIVE & STEREO WIDTH
                    SynthParamSliderCard(
                        title = "Vibrato Depth (Profundidade do Vibrato LFO)",
                        subtitle = "Modulação de afinação para Cordas, Violinos, Guitarras Solo e Sopros",
                        valueText = "${config.vibratoDepthCents.roundToInt()} cents",
                        value = (config.vibratoDepthCents / 60f).coerceIn(0f, 1f),
                        onValueChange = {
                            val cents = (it * 60f).coerceIn(0f, 60f)
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", vibratoDepthCents = cents))
                        },
                        accentColor = Color(0xFFCE93D8)
                    )

                    SynthParamSliderCard(
                        title = "Vibrato Rate (Velocidade do Vibrato)",
                        subtitle = "Frequência da oscilação do LFO (padrão natural: 5.0 a 6.0 Hz)",
                        valueText = String.format("%.1f Hz", config.vibratoRateHz),
                        value = ((config.vibratoRateHz - 0.5f) / 13.5f).coerceIn(0f, 1f),
                        onValueChange = {
                            val hz = (0.5f + it * 13.5f).coerceIn(0.5f, 14.0f)
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", vibratoRateHz = hz))
                        },
                        accentColor = Color(0xFF9575CD)
                    )

                    SynthParamSliderCard(
                        title = "Vibrato Delay (Atraso Natural do Vibrato)",
                        subtitle = "O vibrato entra gradualmente após a nota ser sustentada",
                        valueText = formatTimeSec(config.vibratoDelaySec),
                        value = (config.vibratoDelaySec / 1.5f).coerceIn(0f, 1f),
                        onValueChange = {
                            val sec = (it * 1.5f).coerceIn(0f, 1.5f)
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", vibratoDelaySec = sec))
                        },
                        accentColor = Color(0xFF7986CB)
                    )

                    SynthParamSliderCard(
                        title = "Harmonic Drive / Saturação Quente",
                        subtitle = "1.0x = Limpo • 1.3x = Calor Analógico • 2.5x+ = Overdrive Guitarra",
                        valueText = String.format("%.2fx", config.driveGain),
                        value = ((config.driveGain - 1.0f) / 3.0f).coerceIn(0f, 1f),
                        onValueChange = {
                            val drv = (1.0f + it * 3.0f).coerceIn(1.0f, 4.0f)
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", driveGain = drv))
                        },
                        accentColor = Color(0xFFFF8A65)
                    )

                    SynthParamSliderCard(
                        title = "Abertura Estéreo (Stereo Width)",
                        subtitle = "0% = Mono (ideal p/ Baixo) • 100% = Original • 160% = Super Wide (Pads/Pianos)",
                        valueText = "${(config.stereoWidth * 100).roundToInt()}%",
                        value = (config.stereoWidth / 2.0f).coerceIn(0f, 1f),
                        onValueChange = {
                            val width = (it * 2.0f).coerceIn(0f, 2.0f)
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", stereoWidth = width))
                        },
                        accentColor = Color(0xFF4DB6AC)
                    )

                    SynthParamSliderCard(
                        title = "Sensibilidade Dinâmica ao Toque (Velocity)",
                        subtitle = "0% = Volume Fixo • 100% = Natural • 150%+ = Alta Expressividade",
                        valueText = "${(config.velSensitivity * 100).roundToInt()}%",
                        value = (config.velSensitivity / 2.0f).coerceIn(0f, 1f),
                        onValueChange = {
                            val sens = (it * 2.0f).coerceIn(0f, 2.0f)
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", velSensitivity = sens))
                        },
                        accentColor = Color(0xFFAED581)
                    )
                }

                3 -> {
                    // FX SENDS, PITCH TUNING & MASTER REVERB/CHORUS DSP
                    SynthParamSliderCard(
                        title = "Reverb Send do Canal (Ambiência / Sala)",
                        subtitle = "Quantidade de Reverb enviada por este instrumento",
                        valueText = "${config.reverbSend} / 127",
                        value = (config.reverbSend / 127f).coerceIn(0f, 1f),
                        onValueChange = {
                            val rev = (it * 127f).roundToInt().coerceIn(0, 127)
                            applyConfig(config.copy(reverbSend = rev))
                        },
                        accentColor = Color(0xFF4FC3F7)
                    )

                    SynthParamSliderCard(
                        title = "Chorus Send do Canal (Dobra Espacial)",
                        subtitle = "Ideal para Violões, Guitarras Clean, E.Pianos e Cordas",
                        valueText = "${config.chorusSend} / 127",
                        value = (config.chorusSend / 127f).coerceIn(0f, 1f),
                        onValueChange = {
                            val cho = (it * 127f).roundToInt().coerceIn(0, 127)
                            applyConfig(config.copy(chorusSend = cho))
                        },
                        accentColor = Color(0xFFBA68C8)
                    )

                    SynthParamSliderCard(
                        title = "Transposição de Semitom / Oitava (Coarse Tune)",
                        subtitle = "Ajusta a oitava ou tom base do SoundFont (-24 a +24 semitons)",
                        valueText = "${if (config.coarseTuneSemis > 0) "+" else ""}${config.coarseTuneSemis} st",
                        value = ((config.coarseTuneSemis + 24) / 48f).coerceIn(0f, 1f),
                        onValueChange = {
                            val semis = (it * 48f - 24f).roundToInt().coerceIn(-24, 24)
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", coarseTuneSemis = semis))
                        },
                        accentColor = Color(0xFFFFB74D)
                    )

                    SynthParamSliderCard(
                        title = "Ajuste Fino de Afinação (Fine Tune)",
                        subtitle = "Corrige SoundFonts ligeiramente desafinados (-100 a +100 cents)",
                        valueText = "${if (config.fineTuneCents > 0) "+" else ""}${config.fineTuneCents} cents",
                        value = ((config.fineTuneCents + 100) / 200f).coerceIn(0f, 1f),
                        onValueChange = {
                            val cents = (it * 200f - 100f).roundToInt().coerceIn(-100, 100)
                            applyConfig(config.copy(customEnabled = true, presetName = "Customizado", fineTuneCents = cents))
                        },
                        accentColor = Color(0xFFFF8A65)
                    )

                    // Master Reverb & Chorus DSP Calibration
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1826)),
                        shape = RoundedCornerShape(8.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF392E5C))
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "🏛️ Master Reverb & Chorus C++ (Global)",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFCE93D8)
                            )

                            CompactInlineSlider(
                                label = "Tamanho da Sala (Room)",
                                valueText = "${(SoundFontSynthParamsManager.masterReverbRoomSize * 100).roundToInt()}%",
                                value = SoundFontSynthParamsManager.masterReverbRoomSize,
                                onValueChange = {
                                    SoundFontSynthParamsManager.updateMasterReverb(
                                        it,
                                        SoundFontSynthParamsManager.masterReverbDamping,
                                        SoundFontSynthParamsManager.masterReverbWetScale
                                    )
                                }
                            )

                            CompactInlineSlider(
                                label = "Absorção de Agudos (Damp)",
                                valueText = "${(SoundFontSynthParamsManager.masterReverbDamping * 100).roundToInt()}%",
                                value = SoundFontSynthParamsManager.masterReverbDamping,
                                onValueChange = {
                                    SoundFontSynthParamsManager.updateMasterReverb(
                                        SoundFontSynthParamsManager.masterReverbRoomSize,
                                        it,
                                        SoundFontSynthParamsManager.masterReverbWetScale
                                    )
                                }
                            )

                            CompactInlineSlider(
                                label = "Profundidade do Chorus",
                                valueText = String.format("%.1f ms", SoundFontSynthParamsManager.masterChorusDepthMs),
                                value = (SoundFontSynthParamsManager.masterChorusDepthMs / 8.0f).coerceIn(0f, 1f),
                                onValueChange = {
                                    SoundFontSynthParamsManager.updateMasterChorus(
                                        SoundFontSynthParamsManager.masterChorusRateHz,
                                        (it * 8.0f).coerceIn(0.3f, 8.0f),
                                        SoundFontSynthParamsManager.masterChorusFeedback,
                                        SoundFontSynthParamsManager.masterChorusWetScale
                                    )
                                }
                            )
                        }
                    }
                }

                4 -> {
                    // CLAVIA NORD STAGE 4 / WX STAGE-IV READER, BINARY INSPECTOR & EDITOR
                    NordStageReaderPanel(
                        selectedChannel = selectedChannel,
                        currentSlotTitle = currentSlot.fullTitle,
                        activeVoice = activeVoice,
                        config = config,
                        onApplyConfig = { newCfg -> applyConfig(newCfg) },
                        onAssignVoiceToChannel = { sf ->
                            MidiState.ensureSoundFontAudioActive(context)
                            MidiState.soundFontSynth.setChannelVoice(selectedChannel, sf)
                            MidiState.voiceManager?.setSoundFontMapping(selectedChannel, sf)
                            VoiceEngine.channels.getOrNull(selectedChannel)?.let { chState ->
                                chState.isSoundFontMode = true
                                chState.soundFontVoice = sf
                                chState.voiceName = sf.name
                            }
                            MidiRhythmState.tracks.filter { it.channel - 1 == selectedChannel }.forEach { trk ->
                                trk.soundFontVoice = sf
                            }
                            if (MidiState.soundOutputEngine == SoundOutputEngine.YAMAHA_HARDWARE) {
                                MidiState.setSoundOutput(SoundOutputEngine.SOUNDFONT_INTERNAL, context)
                            }
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // 7. BOTTOM REAL-TIME AUDITION PIANO & HOLD BAR
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF16161E)),
            shape = RoundedCornerShape(10.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF4A148C))
        ) {
            Column(modifier = Modifier.padding(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Surface(
                            color = if (holdMode) Color(0xFFD84315) else Color(0xFF2C2C38),
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier
                                .testTag("synth_hold_btn")
                                .clickable {
                                    holdMode = !holdMode
                                    if (!holdMode) stopAllHeldNotes()
                                }
                        ) {
                            Text(
                                text = if (holdMode) "📌 HOLD ATIVO (${heldNotes.size})" else "📌 Segurar Nota",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }

                        Surface(
                            color = Color(0xFF1565C0),
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier
                                .testTag("synth_chord_test_btn")
                                .clickable {
                                    val base = (testOctave * 12).coerceIn(24, 84)
                                    val chordNotes = listOf(base, base + 4, base + 7, base + 12)
                                    if (holdMode) {
                                        stopAllHeldNotes()
                                        chordNotes.forEach { triggerNoteOn(it) }
                                    } else {
                                        coroutineScope.launch {
                                            chordNotes.forEach { triggerNoteOn(it) }
                                            delay(900)
                                            chordNotes.forEach { triggerNoteOff(it) }
                                        }
                                    }
                                }
                        ) {
                            Text(
                                "🎹 Acorde",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Surface(
                            color = Color(0xFF282834),
                            shape = RoundedCornerShape(4.dp),
                            modifier = Modifier.clickable { if (testOctave > 1) testOctave-- }
                        ) {
                            Text("-Oct", fontSize = 10.sp, color = Color.White, modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp))
                        }
                        Text(
                            "C$testOctave",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF80CBC4)
                        )
                        Surface(
                            color = Color(0xFF282834),
                            shape = RoundedCornerShape(4.dp),
                            modifier = Modifier.clickable { if (testOctave < 7) testOctave++ }
                        ) {
                            Text("+Oct", fontSize = 10.sp, color = Color.White, modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp))
                        }

                        // Velocity toggle (Soft / Med / Forte)
                        Surface(
                            color = Color(0xFF37474F),
                            shape = RoundedCornerShape(4.dp),
                            modifier = Modifier.clickable {
                                testVelocity = when (testVelocity) {
                                    in 0..75 -> 105
                                    in 76..115 -> 127
                                    else -> 62
                                }
                            }
                        ) {
                            Text(
                                text = when (testVelocity) {
                                    in 0..75 -> "Vel: Suave"
                                    in 76..115 -> "Vel: Normal"
                                    else -> "Vel: Forte"
                                },
                                fontSize = 9.sp,
                                color = Color(0xFFFFCC80),
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // 13-key interactive mini keyboard (C to C)
                val baseMidi = (testOctave * 12).coerceIn(12, 96)
                val noteNames = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B", "C")
                val blackFlags = listOf(false, true, false, true, false, false, true, false, true, false, true, false, false)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    for (idx in 0..12) {
                        val midiNote = (baseMidi + idx).coerceIn(0, 127)
                        val isBlack = blackFlags[idx]
                        val isActive = heldNotes.contains(midiNote)

                        val bgColor = when {
                            isActive -> Color(0xFF00E676)
                            isBlack -> Color(0xFF262630)
                            else -> Color(0xFFEAEAF0)
                        }
                        val txtColor = when {
                            isActive -> Color.Black
                            isBlack -> Color.White
                            else -> Color(0xFF1A1A22)
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(if (isBlack) 0.78f else 1f)
                                .clip(RoundedCornerShape(5.dp))
                                .background(bgColor)
                                .border(
                                    1.dp,
                                    if (isActive) Color.White else if (isBlack) Color(0xFF4A4A5A) else Color(0xFF9E9EA8),
                                    RoundedCornerShape(5.dp)
                                )
                                .pointerInput(midiNote, holdMode, testVelocity, selectedChannel) {
                                    detectTapGestures(
                                        onPress = {
                                            triggerNoteOn(midiNote)
                                            tryAwaitRelease()
                                            triggerNoteOff(midiNote)
                                        }
                                    )
                                },
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            Text(
                                text = noteNames[idx],
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                color = txtColor,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(bottom = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSoundFontPicker) {
        SoundFontPickerModal(
            title = "Selecionar SoundFont (${currentSlot.shortTitle})",
            currentVoice = activeVoice,
            previewChannel = selectedChannel,
            onVoiceSelected = { sf ->
                MidiState.ensureSoundFontAudioActive(context)
                MidiState.soundFontSynth.setChannelVoice(selectedChannel, sf)
                MidiState.voiceManager?.setSoundFontMapping(selectedChannel, sf)
                VoiceEngine.channels.getOrNull(selectedChannel)?.let { chState ->
                    chState.isSoundFontMode = true
                    chState.soundFontVoice = sf
                    chState.voiceName = sf.name
                }
                MidiRhythmState.tracks.filter { it.channel - 1 == selectedChannel }.forEach { trk ->
                    trk.soundFontVoice = sf
                }
                if (MidiState.soundOutputEngine == SoundOutputEngine.YAMAHA_HARDWARE) {
                    MidiState.setSoundOutput(SoundOutputEngine.SOUNDFONT_INTERNAL, context)
                }
                showSoundFontPicker = false
            },
            onDismiss = { showSoundFontPicker = false },
            onOpenImporter = {
                showSoundFontPicker = false
                showSoundFontManager = true
            }
        )
    }

    if (showSoundFontManager) {
        SoundFontHelpDialog(
            onDismiss = { showSoundFontManager = false }
        )
    }
}

@Composable
private fun AhdsrEnvelopeGraphCard(config: ChannelSynthConfig) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(82.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF14141C)),
        shape = RoundedCornerShape(8.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF2B2B3C))
    ) {
        Box(modifier = Modifier.fillMaxSize().padding(8.dp)) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height

                // Normalize segments into visual proportions
                val aNorm = (ln((config.attackSec.coerceIn(0.001f, 3f) / 0.001f).toDouble()) / ln(3000.0)).toFloat().coerceIn(0.03f, 0.28f)
                val hNorm = (config.holdSec / 1.5f).coerceIn(0f, 1f) * 0.14f
                val dNorm = (ln((config.decaySec.coerceIn(0.04f, 12f) / 0.04f).toDouble()) / ln(300.0)).toFloat().coerceIn(0.08f, 0.30f)
                val rNorm = (ln((config.releaseSec.coerceIn(0.015f, 6f) / 0.015f).toDouble()) / ln(400.0)).toFloat().coerceIn(0.06f, 0.24f)

                val x0 = 0f
                val y0 = h
                val xAttack = w * aNorm
                val yPeak = h * 0.08f
                val xHold = xAttack + w * hNorm
                val xDecay = xHold + w * dNorm
                val ySustain = h - (config.sustainLevel.coerceIn(0f, 1f) * (h * 0.88f)) - (h * 0.04f)
                val xSustainEnd = (w * (1f - rNorm)).coerceAtLeast(xDecay + w * 0.08f)
                val xReleaseEnd = w

                val fillPath = Path().apply {
                    moveTo(x0, y0)
                    lineTo(xAttack, yPeak)
                    lineTo(xHold, yPeak)
                    lineTo(xDecay, ySustain)
                    lineTo(xSustainEnd, ySustain)
                    lineTo(xReleaseEnd, y0)
                    close()
                }

                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(Color(0xFF7C4DFF).copy(alpha = 0.42f), Color.Transparent)
                    )
                )

                val strokePath = Path().apply {
                    moveTo(x0, y0)
                    lineTo(xAttack, yPeak)
                    lineTo(xHold, yPeak)
                    lineTo(xDecay, ySustain)
                    lineTo(xSustainEnd, ySustain)
                    lineTo(xReleaseEnd, y0)
                }

                drawPath(
                    path = strokePath,
                    color = Color(0xFF00E5FF),
                    style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                )

                // Key vertices
                listOf(
                    Offset(xAttack, yPeak),
                    Offset(xHold, yPeak),
                    Offset(xDecay, ySustain),
                    Offset(xSustainEnd, ySustain)
                ).forEach { pt ->
                    drawCircle(color = Color.White, radius = 3.5.dp.toPx(), center = pt)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().align(Alignment.TopStart),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "Curva AHDSR • Cutoff: ${config.cutoffHz.roundToInt()}Hz • Res: ${(config.resonance * 100).roundToInt()}%",
                    fontSize = 9.sp,
                    color = Color(0xFFB0BEC5),
                    maxLines = 1
                )
                Text(
                    if (config.customEnabled) "ATIVO EM TEMPO REAL" else "MODO ORIGINAL SF2",
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (config.customEnabled) Color(0xFF00E676) else Color(0xFFFFB74D),
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun SynthParamSliderCard(
    title: String,
    subtitle: String,
    valueText: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    accentColor: Color
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF181822)),
        shape = RoundedCornerShape(8.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                    Text(
                        text = title,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        fontSize = 9.sp,
                        color = Color(0xFF9E9EAE),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    color = accentColor.copy(alpha = 0.2f),
                    shape = RoundedCornerShape(5.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, accentColor.copy(alpha = 0.6f))
                ) {
                    Text(
                        text = valueText,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }

            Slider(
                value = value.coerceIn(0f, 1f),
                onValueChange = onValueChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp),
                colors = SliderDefaults.colors(
                    thumbColor = accentColor,
                    activeTrackColor = accentColor,
                    inactiveTrackColor = Color(0xFF2C2C3A)
                )
            )
        }
    }
}

@Composable
private fun CompactInlineSlider(
    label: String,
    valueText: String,
    value: Float,
    onValueChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            color = Color(0xFFD1C4E9),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(135.dp)
        )
        Slider(
            value = value.coerceIn(0f, 1f),
            onValueChange = onValueChange,
            modifier = Modifier
                .weight(1f)
                .height(22.dp)
        )
        Text(
            text = valueText,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.width(46.dp),
            textAlign = TextAlign.End
        )
    }
}

// Logarithmic helpers for natural musical feel on Time (ms/s) and Frequency (Hz) sliders
private fun timeToSlider(sec: Float, minSec: Float, maxSec: Float): Float {
    val clamped = sec.coerceIn(minSec, maxSec)
    return (ln((clamped / minSec).toDouble()) / ln((maxSec / minSec).toDouble())).toFloat().coerceIn(0f, 1f)
}

private fun sliderToTime(slider: Float, minSec: Float, maxSec: Float): Float {
    val ratio = (maxSec / minSec).toDouble()
    return (minSec * ratio.pow(slider.coerceIn(0f, 1f).toDouble())).toFloat().coerceIn(minSec, maxSec)
}

private fun freqToSlider(hz: Float): Float {
    val minHz = 80f
    val maxHz = 18000f
    val clamped = hz.coerceIn(minHz, maxHz)
    return (ln((clamped / minHz).toDouble()) / ln((maxHz / minHz).toDouble())).toFloat().coerceIn(0f, 1f)
}

private fun sliderToFreq(slider: Float): Float {
    val minHz = 80f
    val maxHz = 18000f
    val ratio = (maxHz / minHz).toDouble()
    return (minHz * ratio.pow(slider.coerceIn(0f, 1f).toDouble())).toFloat().coerceIn(minHz, maxHz)
}

private fun formatTimeSec(sec: Float): String {
    return if (sec < 0.1f) {
        "${(sec * 1000f).roundToInt()} ms"
    } else if (sec < 1.0f) {
        "${(sec * 1000f).roundToInt()} ms"
    } else {
        String.format("%.2f s", sec)
    }
}
