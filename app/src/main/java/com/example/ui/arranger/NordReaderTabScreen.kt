package com.example.ui.arranger

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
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

private data class NordChannelSlot(
    val channel: Int,
    val shortTitle: String,
    val fullTitle: String,
    val accentColor: Color
)

private val NORD_CHANNEL_SLOTS = listOf(
    NordChannelSlot(0, "CH1 • Right 1", "Right 1 (Mão Direita 1)", Color(0xFFC61A27)),
    NordChannelSlot(1, "CH2 • Right 2", "Right 2 (Mão Direita 2)", Color(0xFF8E24AA)),
    NordChannelSlot(2, "CH3 • Left", "Left (Mão Esquerda)", Color(0xFF00838F)),
    NordChannelSlot(10, "CH11 • Bass", "Bass (Contrabaixo)", Color(0xFF2E7D32)),
    NordChannelSlot(11, "CH12 • Chord 1", "Chord 1 (Violão/Base 1)", Color(0xFF1565C0)),
    NordChannelSlot(12, "CH13 • Chord 2", "Chord 2 (Piano/Guitar 2)", Color(0xFF0277BD)),
    NordChannelSlot(13, "CH14 • Pad", "Pad / Cordas (Strings)", Color(0xFF6A1B9A)),
    NordChannelSlot(14, "CH15 • Phrase 1", "Phrase 1 (Metais/Solo 1)", Color(0xFFEF6C00)),
    NordChannelSlot(15, "CH16 • Phrase 2", "Phrase 2 (Lead/Solo 2)", Color(0xFFD84315)),
    NordChannelSlot(8, "CH9 • Rhy 1", "Rhythm 1 (Percussão)", Color(0xFFB71C1C)),
    NordChannelSlot(9, "CH10 • Rhy 2", "Rhythm 2 (Bateria Principal)", Color(0xFFC62828))
)

@Composable
fun NordReaderTabScreen() {
    val context = LocalContext.current

    var selectedChannel by remember {
        mutableIntStateOf(SoundFontSynthParamsManager.activeSelectedChannel.coerceIn(0, 15))
    }
    LaunchedEffect(SoundFontSynthParamsManager.activeSelectedChannel) {
        selectedChannel = SoundFontSynthParamsManager.activeSelectedChannel.coerceIn(0, 15)
    }

    var testOctave by remember { mutableIntStateOf(4) }
    val heldNotes = remember { mutableStateListOf<Int>() }

    LaunchedEffect(Unit) {
        SoundFontSynthParamsManager.init(context)
        MidiState.ensureSoundFontAudioActive(context)
    }

    DisposableEffect(selectedChannel) {
        SoundFontSynthParamsManager.activeSelectedChannel = selectedChannel
        onDispose {
            heldNotes.toList().forEach { note ->
                NativeAudioBridge.noteOff(selectedChannel, note)
                MidiState.soundFontSynth.noteOff(selectedChannel, note)
            }
            heldNotes.clear()
        }
    }

    val currentSlot = NORD_CHANNEL_SLOTS.find { it.channel == selectedChannel } ?: NORD_CHANNEL_SLOTS.first()
    val matchingCreatorTrack = MidiRhythmState.tracks.firstOrNull { it.channel - 1 == selectedChannel }
    val activeVoice: SoundFontVoice? = MidiState.soundFontSynth.getChannelVoice(selectedChannel)
        ?: matchingCreatorTrack?.soundFontVoice
        ?: VoiceEngine.channels.getOrNull(selectedChannel)?.soundFontVoice
        ?: MidiState.voiceManager?.channelSoundFontRemap?.get(selectedChannel)

    fun triggerAuditionOn(note: Int) {
        MidiState.ensureSoundFontAudioActive(context)
        if (MidiState.soundOutputEngine == SoundOutputEngine.YAMAHA_HARDWARE) {
            MidiState.setSoundOutput(SoundOutputEngine.SOUNDFONT_INTERNAL, context)
        }
        if (!heldNotes.contains(note)) heldNotes.add(note)
        NativeAudioBridge.noteOn(selectedChannel, note, 108)
        if (!MidiState.oboeAudioBackend.isNativeActive) {
            MidiState.soundFontSynth.noteOn(selectedChannel, note, 108)
        }
    }

    fun triggerAuditionOff(note: Int) {
        heldNotes.remove(note)
        NativeAudioBridge.noteOff(selectedChannel, note)
        MidiState.soundFontSynth.noteOff(selectedChannel, note)
    }

    fun panicAllNotesOff() {
        heldNotes.toList().forEach { note ->
            NativeAudioBridge.noteOff(selectedChannel, note)
            MidiState.soundFontSynth.noteOff(selectedChannel, note)
        }
        heldNotes.clear()
        NativeAudioBridge.allNotesOff(-1)
        MidiState.soundFontSynth.panic()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0E0E12))
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        // 1. Top Studio Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 900.dp)
                .align(Alignment.CenterHorizontally),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "🎹 Leitor Nord Stage 4",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Motor C++ (.nsmp / .npno / .ns4p) • Tonewheel Organ + Leslie",
                    fontSize = 10.sp,
                    color = Color(0xFFB0BEC5),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            OutlinedButton(
                onClick = { panicAllNotesOff() },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("nord_panic_button"),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFEF5350))
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Silenciar notas (Panic)",
                    tint = Color(0xFFEF5350)
                )
                Spacer(modifier = Modifier.padding(2.dp))
                Text("Panic OFF", fontSize = 11.sp, color = Color(0xFFEF5350), fontWeight = FontWeight.Bold)
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // 2. Horizontal Channel Strip (48dp touch targets)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            NORD_CHANNEL_SLOTS.forEach { slot ->
                val isSelected = slot.channel == selectedChannel
                val chVoice = MidiState.soundFontSynth.getChannelVoice(slot.channel)
                    ?: MidiRhythmState.tracks.firstOrNull { it.channel - 1 == slot.channel }?.soundFontVoice
                    ?: VoiceEngine.channels.getOrNull(slot.channel)?.soundFontVoice
                    ?: MidiState.voiceManager?.channelSoundFontRemap?.get(slot.channel)

                Surface(
                    color = if (isSelected) slot.accentColor else Color(0xFF1C1C24),
                    shape = RoundedCornerShape(8.dp),
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        if (isSelected) Color.White.copy(alpha = 0.7f) else Color(0xFF2D2E3B)
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("nord_channel_chip_${slot.channel}")
                        .clickable {
                            selectedChannel = slot.channel
                            SoundFontSynthParamsManager.activeSelectedChannel = slot.channel
                        }
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = slot.shortTitle,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1
                        )
                        Text(
                            text = chVoice?.name ?: "Sem sample",
                            fontSize = 9.sp,
                            color = if (chVoice != null) Color(0xFF80DEEA) else Color(0xFF90A4AE),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // 3. Dedicated Nord Stage Reader Panel
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .widthIn(max = 900.dp)
                .align(Alignment.CenterHorizontally)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            NordStageReaderPanel(
                selectedChannel = selectedChannel,
                currentSlotTitle = currentSlot.fullTitle,
                activeVoice = activeVoice,
                config = ChannelSynthConfig(customEnabled = false, presetName = "Original do SF2"),
                onApplyConfig = {},
                onAssignVoiceToChannel = { nordVoice ->
                    MidiState.ensureSoundFontAudioActive(context)
                    if (MidiState.soundOutputEngine == SoundOutputEngine.YAMAHA_HARDWARE) {
                        MidiState.setSoundOutput(SoundOutputEngine.SOUNDFONT_INTERNAL, context)
                    }
                    VoiceEngine.channels.getOrNull(selectedChannel)?.let { ve ->
                        ve.isEnabled = true
                        ve.isSoundFontMode = true
                        ve.soundFontVoice = nordVoice
                        ve.voiceName = nordVoice.name
                    }
                    MidiRhythmState.tracks.filter { it.channel - 1 == selectedChannel }.forEach { trk ->
                        trk.soundFontVoice = nordVoice
                    }
                    MidiState.voiceManager?.setSoundFontMapping(selectedChannel, nordVoice)
                    MidiState.soundFontSynth.setChannelVoice(selectedChannel, nordVoice)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("nord_stage_reader_panel")
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        HorizontalDivider(color = Color(0xFF282A36))
        Spacer(modifier = Modifier.height(6.dp))

        // 4. Compact Audition Keys (48dp touch targets)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 900.dp)
                .align(Alignment.CenterHorizontally),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = { testOctave = (testOctave - 1).coerceIn(1, 7) },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("nord_octave_down"),
                contentPadding = PaddingValues(horizontal = 8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF263238))
            ) {
                Text("C${testOctave - 1} -", fontSize = 10.sp, color = Color.White, maxLines = 1)
            }

            val whiteOffsets = listOf(0 to "C", 2 to "D", 4 to "E", 5 to "F", 7 to "G", 9 to "A", 11 to "B", 12 to "C")
            whiteOffsets.forEach { (semi, label) ->
                val midiNote = ((testOctave + 1) * 12 + semi).coerceIn(0, 127)
                val isHeld = heldNotes.contains(midiNote)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isHeld) Color(0xFFC61A27) else Color(0xFFECEFF1))
                        .border(1.dp, Color(0xFF455A64), RoundedCornerShape(6.dp))
                        .testTag("nord_audition_key_$midiNote")
                        .pointerInput(selectedChannel, midiNote) {
                            detectTapGestures(
                                onPress = {
                                    triggerAuditionOn(midiNote)
                                    tryAwaitRelease()
                                    triggerAuditionOff(midiNote)
                                }
                            )
                        }
                ) {
                    Text(
                        text = "$label${if (semi == 12) testOctave + 1 else testOctave}",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isHeld) Color.White else Color(0xFF1A1A24),
                        maxLines = 1
                    )
                }
            }

            Button(
                onClick = { testOctave = (testOctave + 1).coerceIn(1, 7) },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("nord_octave_up"),
                contentPadding = PaddingValues(horizontal = 8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF263238))
            ) {
                Text("+ C${testOctave + 1}", fontSize = 10.sp, color = Color.White, maxLines = 1)
            }
        }
    }
}
