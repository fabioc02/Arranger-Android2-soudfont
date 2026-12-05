package com.example.ui.validation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.MidiState
import com.example.VelocityCurve
import com.example.domain.models.VoiceEngine
import com.example.domain.soundfont.model.SoundOutputEngine
import com.example.ui.arranger.SoundFontHelpDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun ExternalMidiControlPanel(onOpenRhythmCreator: (() -> Unit)? = null) {
    val scrollState = rememberScrollState()
    val context = LocalContext.current
    var showSoundFontHelpDialog by remember { mutableStateOf(false) }
    var showInfoPopup by remember { mutableStateOf(false) }

    if (showSoundFontHelpDialog) {
        SoundFontHelpDialog(
            onDismiss = { showSoundFontHelpDialog = false }
        )
    }

    if (showInfoPopup) {
        AlertDialog(
            onDismissRequest = { showInfoPopup = false },
            title = { Text("Controle de Timbres (Mão Direita & Esquerda)", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "• Selecione timbres SoundFont (.SF2/.SFZ) ou timbres internos do Yamaha PSR-S750 para Right 1, Right 2 e Left.\n" +
                    "• Ao ativar a parte Left (Mão Esquerda), o Split do teclado é ativado automaticamente no ponto configurado (ex: F#2).\n" +
                    "• No Criador de Ritmos, ative o botão 'Arranger' para tocar com esses timbres junto com o ritmo.",
                    fontSize = 12.sp
                )
            },
            confirmButton = {
                TextButton(onClick = { showInfoPopup = false }) { Text("Fechar") }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(12.dp)
            .verticalScroll(scrollState)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f).padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    "Timbres Ao Vivo (EXT MIDI)",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Surface(
                    onClick = { showInfoPopup = true },
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.size(22.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("ⓘ", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    }
                }
            }
            if (onOpenRhythmCreator != null) {
                Button(
                    onClick = onOpenRhythmCreator,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF009688)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text("Rhythm Creator", fontSize = 11.sp, maxLines = 1)
                }
            }
        }
        
        Spacer(modifier = Modifier.height(10.dp))

        // Sound Engine Routing Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(10.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val soundEngine = MidiState.soundOutputEngine
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Motor Sonoro:",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                    Text(
                        when (soundEngine) {
                            SoundOutputEngine.YAMAHA_HARDWARE -> "🎹 Yamaha PSR-S750"
                            SoundOutputEngine.SOUNDFONT_INTERNAL -> "🎵 SoundFont C++ / Oboe"
                            SoundOutputEngine.HYBRID_BOTH -> "🔀 Híbrido (Ambos)"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = {
                            val next = when (soundEngine) {
                                SoundOutputEngine.YAMAHA_HARDWARE -> SoundOutputEngine.SOUNDFONT_INTERNAL
                                SoundOutputEngine.SOUNDFONT_INTERNAL -> SoundOutputEngine.HYBRID_BOTH
                                SoundOutputEngine.HYBRID_BOTH -> SoundOutputEngine.YAMAHA_HARDWARE
                            }
                            MidiState.setSoundOutput(next, context)
                            val liveIndices = listOf(VoiceEngine.CH_RIGHT1, VoiceEngine.CH_RIGHT2, VoiceEngine.CH_LEFT)
                            if (next == SoundOutputEngine.SOUNDFONT_INTERNAL) {
                                liveIndices.forEach { idx ->
                                    VoiceEngine.channels[idx].isSoundFontMode = true
                                    VoiceEngine.channels[idx].sendVoiceConfigToDevice()
                                }
                            } else if (next == SoundOutputEngine.YAMAHA_HARDWARE) {
                                liveIndices.forEach { idx ->
                                    VoiceEngine.channels[idx].isSoundFontMode = false
                                    VoiceEngine.channels[idx].sendVoiceConfigToDevice()
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = when (soundEngine) {
                                SoundOutputEngine.YAMAHA_HARDWARE -> Color(0xFF37474F)
                                SoundOutputEngine.SOUNDFONT_INTERNAL -> Color(0xFF6A1B9A)
                                SoundOutputEngine.HYBRID_BOTH -> Color(0xFF00695C)
                            }
                        ),
                        modifier = Modifier.weight(1f).height(34.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) {
                        Text(soundEngine.shortName, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }

                    Button(
                        onClick = {
                            val nextPoly = if (MidiState.polyphonyMode == 128) 64 else 128
                            MidiState.setPolyphony(nextPoly)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (MidiState.polyphonyMode == 128) Color(0xFFE65100) else Color(0xFF5D4037)
                        ),
                        modifier = Modifier.height(34.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) {
                        Text("⚡ ${MidiState.polyphonyMode}V", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }

                    Button(
                        onClick = { showSoundFontHelpDialog = true },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF512DA8)),
                        modifier = Modifier.weight(1f).height(34.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) {
                        Text("📁 SoundFonts", fontSize = 11.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Split Mode Selector Bar (Full Keyboard vs Left Split)
        val leftChIdx = VoiceEngine.CH_LEFT
        val leftVeState = VoiceEngine.channels[leftChIdx]
        val isSplitOn = MidiState.isLeftSplitEnabled && leftVeState.isEnabled
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1A222D)),
            shape = RoundedCornerShape(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        MidiState.isLeftSplitEnabled = false
                        MidiState.isLeftVoiceHoldEnabled = false
                        leftVeState.isEnabled = false
                        com.example.domain.midi.GlobalMidiRouter.releaseHeldLeftVoiceNotes()
                        com.example.domain.audio.NativeAudioBridge.allNotesOff(leftChIdx)
                        com.example.domain.midi_core.MidiDispatcher.sendControlChange(leftChIdx, 123, 0)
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
                        maxLines = 1
                    )
                }

                Button(
                    onClick = {
                        val nextSplit = !isSplitOn
                        MidiState.isLeftSplitEnabled = nextSplit
                        leftVeState.isEnabled = nextSplit
                        if (nextSplit) {
                            if (MidiState.voice3Assignment != 1 && MidiState.voice3Assignment != 2) {
                                MidiState.voice3Assignment = 1
                            }
                            leftVeState.sendVoiceConfigToDevice()
                        } else {
                            MidiState.isLeftVoiceHoldEnabled = false
                            com.example.domain.midi.GlobalMidiRouter.releaseHeldLeftVoiceNotes()
                            com.example.domain.audio.NativeAudioBridge.allNotesOff(leftChIdx)
                            com.example.domain.midi_core.MidiDispatcher.sendControlChange(leftChIdx, 123, 0)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isSplitOn) Color(0xFF00838F) else Color(0xFF2C3542)
                    ),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.weight(1.1f).height(34.dp)
                ) {
                    Text(
                        text = if (isSplitOn) "✂️ Split ON (${MidiState.midiNoteName(MidiState.splitPoint)})"
                        else "✂️ Split Mão Esq.",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1
                    )
                }

                Button(
                    onClick = {
                        val nextHold = !MidiState.isLeftVoiceHoldEnabled
                        MidiState.isLeftVoiceHoldEnabled = nextHold
                        if (nextHold) {
                            MidiState.isLeftSplitEnabled = true
                            leftVeState.isEnabled = true
                            if (MidiState.voice3Assignment != 1 && MidiState.voice3Assignment != 2) {
                                MidiState.voice3Assignment = 1
                            }
                            leftVeState.sendVoiceConfigToDevice()
                        } else {
                            com.example.domain.midi.GlobalMidiRouter.releaseHeldLeftVoiceNotes()
                            com.example.domain.audio.NativeAudioBridge.allNotesOff(leftChIdx)
                            com.example.domain.midi_core.MidiDispatcher.sendControlChange(leftChIdx, 123, 0)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (MidiState.isLeftVoiceHoldEnabled) Color(0xFFD84315) else Color(0xFF2C3542)
                    ),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.weight(0.95f).height(34.dp)
                ) {
                    Text(
                        text = if (MidiState.isLeftVoiceHoldEnabled) "🔒 Left Hold: ON" else "🔓 Left Hold",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        
        // Touch Sensitivity Control - Responsive 2x2 grid for compact screens
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(10.dp)
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Text(
                    "Sensibilidade das Teclas (Curva de Velocity)",
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        RadioButton(selected = MidiState.velocityCurve == VelocityCurve.NORMAL, onClick = { MidiState.velocityCurve = VelocityCurve.NORMAL })
                        Text("Normal", fontSize = 12.sp, maxLines = 1)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        RadioButton(selected = MidiState.velocityCurve == VelocityCurve.SOFT, onClick = { MidiState.velocityCurve = VelocityCurve.SOFT })
                        Text("Soft", fontSize = 12.sp, maxLines = 1)
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        RadioButton(selected = MidiState.velocityCurve == VelocityCurve.HARD, onClick = { MidiState.velocityCurve = VelocityCurve.HARD })
                        Text("Hard", fontSize = 12.sp, maxLines = 1)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        RadioButton(selected = MidiState.velocityCurve == VelocityCurve.FIXED, onClick = { MidiState.velocityCurve = VelocityCurve.FIXED })
                        Text("Fixed", fontSize = 12.sp, maxLines = 1)
                    }
                }
                if (MidiState.velocityCurve == VelocityCurve.FIXED) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("Fixed Vel:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Slider(value = MidiState.fixedVelocity.toFloat(), onValueChange = { MidiState.fixedVelocity = it.toInt() }, valueRange = 1f..127f, modifier = Modifier.weight(1f).padding(horizontal = 6.dp))
                        Text(MidiState.fixedVelocity.toString(), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        
        Spacer(modifier = Modifier.height(14.dp))
        PartControlSection("Right 1 (Mão Direita 1)", VoiceEngine.CH_RIGHT1, { VoiceEngine.CH_RIGHT1 = it }, { showSoundFontHelpDialog = true })
        Spacer(modifier = Modifier.height(14.dp))
        PartControlSection("Right 2 (Mão Direita 2)", VoiceEngine.CH_RIGHT2, { VoiceEngine.CH_RIGHT2 = it }, { showSoundFontHelpDialog = true })
        Spacer(modifier = Modifier.height(14.dp))
        PartControlSection("Left (Mão Esquerda)", VoiceEngine.CH_LEFT, { VoiceEngine.CH_LEFT = it }, { showSoundFontHelpDialog = true })
        
        Spacer(modifier = Modifier.height(20.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.onSurfaceVariant, thickness = 1.dp)
        Spacer(modifier = Modifier.height(12.dp))
        
        MidiDiagnosticPanel()
        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
        DSPControlPanel()
    }
}

@Composable
fun PartControlSection(
    title: String,
    channelIndex: Int,
    onChannelChange: (Int) -> Unit,
    onOpenSoundFontDialog: () -> Unit
) {
    val state = VoiceEngine.channels[channelIndex]
    val context = LocalContext.current

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(10.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Text(
                        title,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Surface(
                        onClick = {
                            val nextSf = !state.isSoundFontMode
                            state.isSoundFontMode = nextSf
                            if (!state.isEnabled) {
                                state.isEnabled = true
                                if (channelIndex == VoiceEngine.CH_LEFT) {
                                    MidiState.isLeftSplitEnabled = true
                                }
                            }
                            if (nextSf) {
                                MidiState.ensureSoundFontAudioActive(context)
                                if (MidiState.soundOutputEngine == SoundOutputEngine.YAMAHA_HARDWARE) {
                                    MidiState.setSoundOutput(SoundOutputEngine.SOUNDFONT_INTERNAL, context)
                                }
                            }
                            state.sendVoiceConfigToDevice()
                        },
                        color = if (state.isSoundFontMode) Color(0xFF6A1B9A) else Color(0xFF00838F),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            text = if (state.isSoundFontMode) "🎵 SoundFont" else "🎹 PSR-S750",
                            fontSize = 10.sp,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            maxLines = 1
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Button(
                        onClick = {
                            val testNote = if (channelIndex == VoiceEngine.CH_LEFT) 48 else 60
                            MidiState.ensureSoundFontAudioActive(context)
                            if (state.isSoundFontMode && state.soundFontVoice != null) {
                                MidiState.soundFontSynth.auditionVoice(state.soundFontVoice!!, testNote)
                            } else {
                                com.example.domain.midi_core.MidiDispatcher.sendNoteOn(channelIndex, testNote, 110)
                                CoroutineScope(Dispatchers.IO).launch {
                                    delay(350)
                                    com.example.domain.midi_core.MidiDispatcher.sendNoteOff(channelIndex, testNote, 0)
                                }
                            }
                        },
                        modifier = Modifier.height(30.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
                    ) {
                        Text("🔊 Testar", fontSize = 10.sp, maxLines = 1)
                    }
                    Switch(
                        checked = state.isEnabled,
                        onCheckedChange = {
                            state.isEnabled = it
                            if (channelIndex == VoiceEngine.CH_LEFT) {
                                MidiState.isLeftSplitEnabled = it
                            }
                            if (!it) {
                                com.example.domain.audio.NativeAudioBridge.allNotesOff(channelIndex)
                                com.example.domain.midi_core.MidiDispatcher.sendControlChange(channelIndex, 123, 0)
                            } else {
                                state.sendVoiceConfigToDevice()
                            }
                        }
                    )
                }
            }
            
            if (state.isEnabled) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("MIDI CH: ${channelIndex + 1}", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(72.dp))
                    Slider(
                        value = (channelIndex + 1).toFloat(),
                        onValueChange = { onChannelChange(it.toInt() - 1) },
                        valueRange = 1f..16f,
                        modifier = Modifier.weight(1f)
                    )
                }
                
                InterchangeableVoiceSelector(
                    label = "$title Timbre",
                    channel = channelIndex,
                    isSoundFont = state.isSoundFontMode,
                    soundFontVoice = state.soundFontVoice,
                    yamahaVoiceName = state.voiceName,
                    yamahaMsb = state.msb,
                    yamahaLsb = state.lsb,
                    yamahaPc = state.pc,
                    onModeChange = { isSf ->
                        state.isSoundFontMode = isSf
                        if (isSf) {
                            MidiState.ensureSoundFontAudioActive(context)
                            if (MidiState.soundOutputEngine == SoundOutputEngine.YAMAHA_HARDWARE) {
                                MidiState.setSoundOutput(SoundOutputEngine.SOUNDFONT_INTERNAL, context)
                            }
                            if (MidiState.soundFontRepository.availableVoices.isEmpty()) {
                                CoroutineScope(Dispatchers.IO).launch {
                                    com.example.domain.soundfont.repository.SoundFontStorageManager.scanAll(context)
                                    if (MidiState.soundFontRepository.availableVoices.isEmpty()) {
                                        kotlinx.coroutines.withContext(Dispatchers.Main) {
                                            onOpenSoundFontDialog()
                                        }
                                    }
                                }
                            }
                        }
                        state.sendVoiceConfigToDevice()
                    },
                    onYamahaSelected = { voice ->
                        state.isSoundFontMode = false
                        state.voiceName = voice.name
                        state.msb = voice.msb
                        state.lsb = voice.lsb
                        state.pc = voice.pc
                        state.sendVoiceConfigToDevice()
                    },
                    onSoundFontSelected = { sf ->
                        state.isEnabled = true
                        if (channelIndex == VoiceEngine.CH_LEFT) {
                            MidiState.isLeftSplitEnabled = true
                        }
                        state.isSoundFontMode = true
                        state.soundFontVoice = sf
                        state.voiceName = sf.name
                        MidiState.ensureSoundFontAudioActive(context)
                        if (MidiState.soundOutputEngine == SoundOutputEngine.YAMAHA_HARDWARE) {
                            MidiState.setSoundOutput(SoundOutputEngine.SOUNDFONT_INTERNAL, context)
                        }
                        state.sendVoiceConfigToDevice()

                        val rhythmVoices = com.example.MidiRhythmState.tracks.mapNotNull { it.soundFontVoice }
                        val liveVoices = listOf(
                            VoiceEngine.channels[VoiceEngine.CH_RIGHT1].soundFontVoice,
                            VoiceEngine.channels[VoiceEngine.CH_RIGHT2].soundFontVoice,
                            VoiceEngine.channels[VoiceEngine.CH_LEFT].soundFontVoice
                        ).filterNotNull()
                        MidiState.soundFontRepository.preloadActiveRhythmAndParts(rhythmVoices, liveVoices)
                    },
                    onOpenSoundFontDialog = onOpenSoundFontDialog
                )
                
                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Oitava:", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Button(
                            onClick = {
                                com.example.domain.midi.GlobalMidiRouter.releaseChannelShiftedNotes(channelIndex)
                                state.octaveShift = (state.octaveShift - 1).coerceIn(-3, 3)
                            },
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier.size(width = 28.dp, height = 24.dp)
                        ) { Text("-1", fontSize = 10.sp) }
                        Text(
                            text = if (state.octaveShift > 0) "+${state.octaveShift}" else "${state.octaveShift}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                        Button(
                            onClick = {
                                com.example.domain.midi.GlobalMidiRouter.releaseChannelShiftedNotes(channelIndex)
                                state.octaveShift = (state.octaveShift + 1).coerceIn(-3, 3)
                            },
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier.size(width = 28.dp, height = 24.dp)
                        ) { Text("+1", fontSize = 10.sp) }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Transp:", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Button(
                            onClick = {
                                com.example.domain.midi.GlobalMidiRouter.releaseChannelShiftedNotes(channelIndex)
                                state.semitoneShift = (state.semitoneShift - 1).coerceIn(-12, 12)
                            },
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier.size(width = 28.dp, height = 24.dp)
                        ) { Text("-1", fontSize = 10.sp) }
                        Text(
                            text = if (state.semitoneShift > 0) "+${state.semitoneShift}st" else "${state.semitoneShift}st",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                        Button(
                            onClick = {
                                com.example.domain.midi.GlobalMidiRouter.releaseChannelShiftedNotes(channelIndex)
                                state.semitoneShift = (state.semitoneShift + 1).coerceIn(-12, 12)
                            },
                            contentPadding = PaddingValues(0.dp),
                            modifier = Modifier.size(width = 28.dp, height = 24.dp)
                        ) { Text("+1", fontSize = 10.sp) }
                    }
                }

                CcSlider("Volume (CC7)", state.volume, { state.volume = it }, { state.sendControlChange(7, state.volume) })
                CcSlider("Pan / Balanço (CC10)", state.pan, { state.pan = it }, { state.sendControlChange(10, state.pan) })
                CcSlider("Reverb (CC91)", state.reverb, { state.reverb = it }, { state.sendControlChange(91, state.reverb) })
                CcSlider("Chorus (CC93)", state.chorus, { state.chorus = it }, { state.sendControlChange(93, state.chorus) })
                CcSlider("DSP / Var (CC94)", state.dsp, { state.dsp = it }, { state.sendControlChange(94, state.dsp) })
            }
        }
    }
}
