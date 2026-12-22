package com.example.ui.drumsetup

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.window.DialogProperties
import com.example.DrumKeyParams
import com.example.InstrumentDatabase
import com.example.MidiRhythmState
import com.example.MidiState
import com.example.RecordedNote
import com.example.RhythmTrack
import com.example.domain.audio.NativeAudioBridge
import com.example.domain.midi_core.MidiDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

val drumKeyNames = mapOf(
    27 to "High Q", 28 to "Slap", 29 to "Scratch Push", 30 to "Scratch Pull",
    31 to "Sticks", 32 to "Square Click", 33 to "Metronome Click", 34 to "Metronome Bell",
    35 to "Acoustic Bass Drum", 36 to "Bass Drum 1 (Bumbo)", 37 to "Side Stick (Aro)", 38 to "Acoustic Snare (Caixa)",
    39 to "Hand Clap (Palma)", 40 to "Electric Snare (Caixa 2)", 41 to "Low Floor Tom (Surdo)", 42 to "Closed Hi-Hat (Chimbal F.)",
    43 to "High Floor Tom", 44 to "Pedal Hi-Hat", 45 to "Low Tom", 46 to "Open Hi-Hat (Chimbal Ab.)",
    47 to "Low-Mid Tom", 48 to "Hi-Mid Tom", 49 to "Crash Cymbal 1 (Ataque)", 50 to "High Tom",
    51 to "Ride Cymbal 1 (Condução)", 52 to "Chinese Cymbal", 53 to "Ride Bell (Cúpula)", 54 to "Tambourine (Pandeiro)",
    55 to "Splash Cymbal", 56 to "Cowbell", 57 to "Crash Cymbal 2", 58 to "Vibraslap",
    59 to "Ride Cymbal 2", 60 to "Hi Bongo", 61 to "Low Bongo", 62 to "Mute Hi Conga",
    63 to "Open Hi Conga", 64 to "Low Conga", 65 to "High Timbale", 66 to "Low Timbale",
    67 to "High Agogo", 68 to "Low Agogo", 69 to "Cabasa (Ganzá)", 70 to "Maracas",
    71 to "Short Whistle", 72 to "Long Whistle", 73 to "Short Guiro (Reco)", 74 to "Long Guiro",
    75 to "Claves", 76 to "Hi Wood Block", 77 to "Low Wood Block", 78 to "Mute Cuica",
    79 to "Open Cuica", 80 to "Mute Triangle (Triângulo F.)", 81 to "Open Triangle (Triângulo Ab.)",
    82 to "Shaker", 83 to "Jingle Bell", 84 to "Bell Tree", 85 to "Castanets",
    86 to "Mute Surdo", 87 to "Open Surdo"
)

private val tunableDrumKeys = (27..87).toList()

@Composable
fun DrumSetupDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Garante que o DRUM SETUP sempre opere em uma Pista de Bateria (Rhythm 1 CH 9 ou Rhythm 2 CH 10),
    // mesmo que o usuário tenha aberto o diálogo enquanto a pista de Baixo (CH 11) estava selecionada!
    val drumTracks = remember(MidiRhythmState.currentSection, MidiRhythmState.tracks) {
        MidiRhythmState.tracks.filter { it.isDrumTrack || it.channel == 9 || it.channel == 10 }
    }
    val initialDrumTrack = remember(drumTracks, MidiRhythmState.selectedTrackIndex) {
        val sel = MidiRhythmState.tracks.getOrNull(MidiRhythmState.selectedTrackIndex)
        when {
            sel != null && (sel.isDrumTrack || sel.channel == 9 || sel.channel == 10) -> sel
            else -> drumTracks.firstOrNull { it.notes.isNotEmpty() }
                ?: drumTracks.firstOrNull { it.channel == 10 }
                ?: drumTracks.firstOrNull()
                ?: MidiRhythmState.tracks.firstOrNull()
        }
    }

    var selectedDrumChannel by remember { mutableStateOf(initialDrumTrack?.channel ?: 10) }
    val currentTrack: RhythmTrack? = MidiRhythmState.tracks.firstOrNull { it.channel == selectedDrumChannel }
        ?: initialDrumTrack

    val outChannel = ((currentTrack?.channel ?: 10) - 1).coerceIn(0, 15)
    val sfVoice = currentTrack?.soundFontVoice
    val isUsingSoundFont = sfVoice != null

    // 0 = Afinação Geral da Peça, 1 = Dinâmica L/R & Pitch por Batida do Loop
    var editorModeTab by remember { mutableStateOf(0) }
    var hitRefreshVersion by remember { mutableStateOf(0) }

    var expandedKit by remember { mutableStateOf(false) }
    val defaultKit = InstrumentDatabase.drumKits.find {
        it.pc == currentTrack?.program && it.msb == currentTrack?.bankMsb
    }?.name ?: "StandardKit1"
    var currentKitName by remember(currentTrack?.program, sfVoice, selectedDrumChannel) {
        mutableStateOf(sfVoice?.name ?: defaultKit)
    }
    var resetTrigger by remember { mutableStateOf(0) }
    var selectedKey by remember { mutableStateOf(36) }

    val initialParams = currentTrack?.drumParams?.get(selectedKey)
        ?: MidiState.liveDrumParams[selectedKey]
        ?: DrumKeyParams()

    var pitchCoarse by remember(selectedKey, resetTrigger, selectedDrumChannel) { mutableStateOf(initialParams.pitchCoarse.toFloat()) }
    var pitchFine by remember(selectedKey, resetTrigger, selectedDrumChannel) { mutableStateOf(initialParams.pitchFine.toFloat()) }
    var level by remember(selectedKey, resetTrigger, selectedDrumChannel) { mutableStateOf(initialParams.level.toFloat()) }
    var pan by remember(selectedKey, resetTrigger, selectedDrumChannel) { mutableStateOf(initialParams.pan.toFloat()) }
    var reverb by remember(selectedKey, resetTrigger, selectedDrumChannel) { mutableStateOf(initialParams.reverb.toFloat()) }
    var chorus by remember(selectedKey, resetTrigger, selectedDrumChannel) { mutableStateOf(initialParams.chorus.toFloat()) }

    val coarseSemitones = pitchCoarse.toInt() - 64
    val fineCents = pitchFine.toInt() - 64
    val levelInt = level.toInt()
    val panInt = pan.toInt()
    val panLabel = formatPanLabel(panInt)
    val reverbInt = reverb.toInt()
    val chorusInt = chorus.toInt()

    // Sincroniza modo Drum no canal ativo (sem enviar XG System Reset 7E 00 nem Program Change que apagaria a afinação!)
    LaunchedEffect(currentTrack, selectedDrumChannel) {
        currentTrack?.let { trk ->
            trk.isDrumTrack = true
            val ch = (trk.channel - 1).coerceIn(0, 15)
            MidiState.soundFontSynth.setChannelDrumMode(ch, true)
            MidiRhythmState.sendXgPartModeForTrack(ch, true)
            if (trk.drumParams.isNotEmpty()) {
                MidiRhythmState.applyDrumTuningToChannel(ch, trk.drumParams)
            }
        }
    }

    fun applyDrumParam(paramId: Int, value: Int) {
        val updated = DrumKeyParams(
            pitchCoarse = pitchCoarse.toInt(),
            pitchFine = pitchFine.toInt(),
            level = level.toInt(),
            pan = pan.toInt(),
            reverb = reverb.toInt(),
            chorus = chorus.toInt()
        )
        currentTrack?.isDrumTrack = true
        MidiState.soundFontSynth.setChannelDrumMode(outChannel, true)
        currentTrack?.drumParams?.put(selectedKey, updated)
        MidiState.liveDrumParams[selectedKey] = updated

        // Propaga a afinação da peça para todas as seções (MAIN A..D, FILL A..D, INTRO, ENDING) nas pistas de bateria
        MidiRhythmState.sectionTracks.values.forEach { secTrks ->
            secTrks.filter { it.isDrumTrack || it.channel == 9 || it.channel == 10 }.forEach { t ->
                t.drumParams[selectedKey] = updated.copy()
            }
        }

        // 1. Aplica imediatamente no Sintetizador C++ Oboe SoundFont (resampling de pitch real + volume + pan L/R)
        NativeAudioBridge.setDrumKeyTuning(
            note = selectedKey,
            pitchCoarse = updated.pitchCoarse,
            pitchFine = updated.pitchFine,
            level = updated.level,
            pan = updated.pan,
            reverb = updated.reverb,
            chorus = updated.chorus
        )

        // 2. Aplica via GM2 / Yamaha XG NRPN (PSR-S750/S950 Data List p. 82) nos canais de bateria (Ch 9 e Ch 10)
        val nrpnMsb = when (paramId) {
            0 -> 0x18 // 24: Drum Pitch Coarse
            1 -> 0x19 // 25: Drum Pitch Fine
            2 -> 0x1A // 26: Drum Instrument Level
            4 -> 0x1C // 28: Drum Pan
            5 -> 0x1D // 29: Drum Reverb Send
            6 -> 0x1E // 30: Drum Chorus Send
            else -> -1
        }
        if (nrpnMsb != -1) {
            listOf(8, 9, outChannel).distinct().forEach { drumCh ->
                MidiDispatcher.sendControlChange(drumCh, 99, nrpnMsb)
                MidiDispatcher.sendControlChange(drumCh, 98, selectedKey and 0x7F)
                MidiDispatcher.sendControlChange(drumCh, 6, value and 0x7F)
            }
        }

        // 3. Aplica via Yamaha XG Drum Setup SysEx (PSR-S750/S950 Data List p. 89: F0 43 10 4C 3n rr pp dd F7)
        // Envia para Setup 1 (0x30 - Ch 10 / DRUMS1) e Setup 2 (0x31 - Ch 9 / DRUMS2) para garantir resposta imediata!
        for (setupNum in 0..1) {
            val setupByte = (0x30 + setupNum).toByte()
            val sysex = byteArrayOf(
                0xF0.toByte(), 0x43, 0x10, 0x4C,
                setupByte,
                (selectedKey and 0x7F).toByte(),
                (paramId and 0x7F).toByte(),
                (value and 0x7F).toByte(),
                0xF7.toByte()
            )
            MidiDispatcher.sendSysEx(sysex)
        }
    }

    fun triggerAudition(
        key: Int,
        overridePan: Int = -1,
        pitchOffsetSt: Int = 0,
        velocity: Int = 115
    ) {
        if (isUsingSoundFont) {
            MidiState.ensureSoundFontAudioActive(context)
        }
        val effCoarse = (pitchCoarse.toInt() + pitchOffsetSt).coerceIn(0, 127)
        val effPan = if (overridePan in 0..127) overridePan else pan.toInt()
        NativeAudioBridge.setDrumKeyTuning(
            note = key,
            pitchCoarse = effCoarse,
            pitchFine = pitchFine.toInt(),
            level = level.toInt(),
            pan = effPan,
            reverb = reverb.toInt(),
            chorus = chorus.toInt()
        )
        MidiDispatcher.sendControlChange(outChannel, 99, 28)
        MidiDispatcher.sendControlChange(outChannel, 98, key and 0x7F)
        MidiDispatcher.sendControlChange(outChannel, 6, effPan and 0x7F)
        MidiDispatcher.sendControlChange(outChannel, 99, 24)
        MidiDispatcher.sendControlChange(outChannel, 98, key and 0x7F)
        MidiDispatcher.sendControlChange(outChannel, 6, effCoarse and 0x7F)
        scope.launch {
            MidiDispatcher.sendNoteOn(outChannel, key, velocity.coerceIn(1, 127))
            delay(280)
            MidiDispatcher.sendNoteOff(outChannel, key, 0)
        }
    }

    fun persistAndClose() {
        MidiRhythmState.tracks.filter { it.isDrumTrack || it.channel == 9 || it.channel == 10 }.forEach { trk ->
            val ch = (trk.channel - 1).coerceIn(0, 15)
            MidiRhythmState.sendXgPartModeForTrack(ch, true)
            if (trk.drumParams.isNotEmpty()) {
                MidiRhythmState.applyDrumTuningToChannel(ch, trk.drumParams)
            }
        }
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = { persistAndClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.92f),
        title = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "🥁 DRUM SETUP — Afinador & Dinâmica L/R por Batida",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    // Seletor rápido de Canal de Bateria (Rhythm 1 CH 9 vs Rhythm 2 CH 10)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(9 to "Rhy 1 (CH 9)", 10 to "Rhy 2 (CH 10)").forEach { (chNum, label) ->
                            val isSel = selectedDrumChannel == chNum
                            val hasNotes = MidiRhythmState.tracks.firstOrNull { it.channel == chNum }?.notes?.isNotEmpty() == true
                            Button(
                                onClick = { selectedDrumChannel = chNum },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isSel) Color(0xFFD84315) else Color(0xFF37474F)
                                ),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(26.dp)
                            ) {
                                Text(
                                    text = if (hasNotes) "$label ●" else label,
                                    fontSize = 10.sp,
                                    fontWeight = if (isSel) FontWeight.ExtraBold else FontWeight.Normal,
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
                Text(
                    text = if (isUsingSoundFont) "🎵 Ativo: SoundFont (${sfVoice?.name}) • Canal ${outChannel + 1} (${MidiRhythmState.currentSection.displayName})"
                    else "🎹 Ativo: Yamaha XG ($currentKitName) • Canal ${outChannel + 1} (${MidiRhythmState.currentSection.displayName})",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top Action Bar: Kit Selector + Play/Stop Loop + Test Piece + RR + Reset All
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        Button(
                            onClick = { expandedKit = true },
                            modifier = Modifier.fillMaxWidth().height(34.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Text(
                                text = "Kit: $currentKitName",
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        DropdownMenu(expanded = expandedKit, onDismissRequest = { expandedKit = false }) {
                            InstrumentDatabase.drumKits.forEach { kit ->
                                DropdownMenuItem(
                                    text = { Text("${kit.name} (${kit.msb}-${kit.lsb}-${kit.pc})", fontSize = 12.sp) },
                                    onClick = {
                                        currentKitName = kit.name
                                        currentTrack?.let { trk ->
                                            trk.soundFontVoice = null
                                            trk.bankMsb = kit.msb
                                            trk.bankLsb = kit.lsb
                                            trk.program = kit.pc
                                            trk.isDrumTrack = true
                                            MidiRhythmState.sectionTracks.values.forEach { secTrks ->
                                                secTrks.filter { it.channel == trk.channel }.forEach { t ->
                                                    t.soundFontVoice = null
                                                    t.bankMsb = kit.msb
                                                    t.bankLsb = kit.lsb
                                                    t.program = kit.pc
                                                    t.isDrumTrack = true
                                                }
                                            }
                                            MidiRhythmState.applyTrackVoice(trk, force = true)
                                        }
                                        expandedKit = false
                                    }
                                )
                            }
                        }
                    }

                    Button(
                        onClick = {
                            MidiRhythmState.isPlaying = !MidiRhythmState.isPlaying
                            MidiRhythmState.isPaused = false
                            if (!MidiRhythmState.isPlaying) {
                                MidiRhythmState.currentTick = 0
                                MidiRhythmState.uiTick = 0
                            }
                            MidiRhythmState.syncPlaybackEngine()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (MidiRhythmState.isPlaying) Color(0xFFD32F2F) else Color(0xFF00897B)
                        ),
                        modifier = Modifier.height(34.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Text(
                            text = if (MidiRhythmState.isPlaying) "⏹ Parar Loop" else "▶ Ouvir Loop",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1
                        )
                    }

                    Button(
                        onClick = { triggerAudition(selectedKey) },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                        modifier = Modifier.height(34.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Text("🔊 Peça", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }

                    var rrEnabled by remember { mutableStateOf(MidiState.soundFontSynth.drumRoundRobinEnabled) }
                    Button(
                        onClick = {
                            val next = !rrEnabled
                            rrEnabled = next
                            MidiState.soundFontSynth.setDrumRoundRobin(next)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (rrEnabled) Color(0xFF1565C0) else Color(0xFF424242)
                        ),
                        modifier = Modifier.height(34.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Text(
                            text = if (rrEnabled) "RR 4x: ON" else "RR 4x: OFF",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1
                        )
                    }

                    Button(
                        onClick = {
                            currentTrack?.drumParams?.clear()
                            MidiRhythmState.sectionTracks.values.forEach { secTrks ->
                                secTrks.filter { it.channel == selectedDrumChannel }.forEach { it.drumParams.clear() }
                            }
                            MidiState.liveDrumParams.clear()
                            NativeAudioBridge.resetDrumTuning()
                            MidiState.soundFontSynth.resetDrumRoundRobin()
                            currentTrack?.let {
                                MidiRhythmState.resetLastVoiceAppliedKey()
                                MidiRhythmState.applyTrackVoice(it, force = true)
                            }
                            resetTrigger++
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.height(34.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Text("Resetar", fontSize = 11.sp, color = MaterialTheme.colorScheme.onError, maxLines = 1)
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Left Column: Drum Pieces List (GM Standard 27..87) com contador de batidas gravadas no loop
                    val noteCountsByKey = remember(currentTrack?.notesVersion, selectedDrumChannel, hitRefreshVersion) {
                        currentTrack?.notes?.groupingBy { it.note }?.eachCount() ?: emptyMap()
                    }
                    LazyColumn(
                        modifier = Modifier.weight(0.42f).fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        items(tunableDrumKeys) { key ->
                            val isSelected = key == selectedKey
                            val isModified = currentTrack?.drumParams?.containsKey(key) == true
                            val hitCount = noteCountsByKey[key] ?: 0
                            val isRecorded = hitCount > 0
                            val name = drumKeyNames[key] ?: "Peça $key"
                            Surface(
                                color = when {
                                    isSelected -> MaterialTheme.colorScheme.primaryContainer
                                    isModified -> Color(0xFFFFF3E0)
                                    isRecorded -> MaterialTheme.colorScheme.tertiaryContainer
                                    else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                                },
                                shape = RoundedCornerShape(6.dp),
                                onClick = {
                                    selectedKey = key
                                    triggerAudition(key)
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                                    Text(
                                        text = "$key: $name",
                                        fontSize = 11.sp,
                                        fontWeight = if (isSelected || isModified || isRecorded) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (isRecorded) {
                                            Text(
                                                "● $hitCount batida(s) no loop",
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                        if (isModified) {
                                            Text("⚡ Afinado", fontSize = 9.sp, color = Color(0xFFE65100))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Right Column: Sub-Abas (1. Afinação Geral da Peça | 2. Dinâmica L/R por Batida do Loop)
                    Column(
                        modifier = Modifier
                            .weight(0.58f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val selectedKeyHits = remember(currentTrack?.notesVersion, selectedKey, selectedDrumChannel, hitRefreshVersion) {
                            (currentTrack?.notes ?: emptyList())
                                .filter { it.note == selectedKey }
                                .sortedBy { it.tick }
                        }

                        // Abas de modo do editor
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Button(
                                onClick = { editorModeTab = 0 },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (editorModeTab == 0) Color(0xFF6A1B9A) else Color(0xFF37474F)
                                ),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.weight(1f).height(32.dp)
                            ) {
                                Text("🎛️ Afinação da Peça", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                            }
                            Button(
                                onClick = { editorModeTab = 1 },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (editorModeTab == 1) Color(0xFF00838F) else Color(0xFF37474F)
                                ),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                modifier = Modifier.weight(1f).height(32.dp)
                            ) {
                                Text(
                                    "🔀 Batidas L/R (${selectedKeyHits.size})",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1
                                )
                            }
                        }

                        if (editorModeTab == 0) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Peça $selectedKey: ${drumKeyNames[selectedKey] ?: ""}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        TextButton(
                                            onClick = {
                                                pitchCoarse = 64f
                                                pitchFine = 64f
                                                level = 127f
                                                pan = 64f
                                                reverb = 0f
                                                chorus = 0f
                                                currentTrack?.drumParams?.remove(selectedKey)
                                                MidiState.liveDrumParams.remove(selectedKey)
                                                NativeAudioBridge.setDrumKeyTuning(selectedKey, 64, 64, 127, 64, 0, 0)
                                                applyDrumParam(0, 64)
                                                applyDrumParam(1, 64)
                                                applyDrumParam(2, 127)
                                                applyDrumParam(4, 64)
                                            },
                                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                            modifier = Modifier.height(24.dp)
                                        ) {
                                            Text("Zerar Peça", fontSize = 10.sp)
                                        }
                                    }
                                }

                                // Pitch Coarse (-64..+63 semitones)
                                Text(
                                    text = "Afinação Grossa (Pitch): ${if (coarseSemitones > 0) "+$coarseSemitones" else "$coarseSemitones"} st",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Slider(
                                    value = pitchCoarse,
                                    valueRange = 0f..127f,
                                    onValueChange = {
                                        pitchCoarse = it
                                        applyDrumParam(0, pitchCoarse.toInt())
                                    },
                                    onValueChangeFinished = { triggerAudition(selectedKey) },
                                    modifier = Modifier.height(28.dp)
                                )

                                // Pitch Fine (-64..+63 cents)
                                Text(
                                    text = "Afinação Fina (Fine): ${if (fineCents > 0) "+$fineCents" else "$fineCents"} cents",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Slider(
                                    value = pitchFine,
                                    valueRange = 0f..127f,
                                    onValueChange = {
                                        pitchFine = it
                                        applyDrumParam(1, pitchFine.toInt())
                                    },
                                    onValueChangeFinished = { triggerAudition(selectedKey) },
                                    modifier = Modifier.height(28.dp)
                                )

                                // Level (0..127)
                                Text(
                                    text = "Volume da Peça (Level): $levelInt",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Slider(
                                    value = level,
                                    valueRange = 0f..127f,
                                    onValueChange = {
                                        level = it
                                        applyDrumParam(2, level.toInt())
                                    },
                                    modifier = Modifier.height(28.dp)
                                )

                                // Pan Geral da Peça (0..127, 64=Center) + Atalhos L / C / R
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Pan Geral (L/R): $panLabel",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        listOf(0 to "◀ L", 32 to "L50", 64 to "● C", 96 to "R50", 127 to "R ▶").forEach { (pVal, lbl) ->
                                            Surface(
                                                onClick = {
                                                    pan = pVal.toFloat()
                                                    applyDrumParam(4, pVal)
                                                    triggerAudition(selectedKey, overridePan = pVal)
                                                },
                                                color = if (kotlin.math.abs(panInt - pVal) <= 4) Color(0xFF00838F) else Color(0xFF37474F),
                                                shape = RoundedCornerShape(4.dp)
                                            ) {
                                                Text(
                                                    text = lbl,
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color.White,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                                Slider(
                                    value = pan,
                                    valueRange = 0f..127f,
                                    onValueChange = {
                                        pan = it
                                        applyDrumParam(4, pan.toInt())
                                    },
                                    modifier = Modifier.height(28.dp)
                                )

                                // Reverb Send (0..127)
                                Text(
                                    text = "Reverb da Peça: $reverbInt",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Slider(
                                    value = reverb,
                                    valueRange = 0f..127f,
                                    onValueChange = {
                                        reverb = it
                                        applyDrumParam(5, reverb.toInt())
                                    },
                                    modifier = Modifier.height(28.dp)
                                )

                                // Chorus Send (0..127)
                                Text(
                                    text = "Chorus da Peça: $chorusInt",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Slider(
                                    value = chorus,
                                    valueRange = 0f..127f,
                                    onValueChange = {
                                        chorus = it
                                        applyDrumParam(6, chorus.toInt())
                                    },
                                    modifier = Modifier.height(28.dp)
                                )

                                Spacer(modifier = Modifier.height(6.dp))
                                Button(
                                    onClick = { triggerAudition(selectedKey) },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6A1B9A)),
                                    modifier = Modifier.fillMaxWidth().height(36.dp)
                                ) {
                                    Text("🔊 Testar Peça Afinada", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        } else {
                            // =========================================================================
                            // ABA 2: DINÂMICA POR BATIDA DO LOOP (ENDEREÇAMENTO L / C / R, VELOCITY & PITCH POR HIT)
                            // =========================================================================
                            val ticksPerBeat = MidiRhythmState.getTicksPerBeat().coerceAtLeast(1)
                            val ticksPerMeasure = MidiRhythmState.getTicksPerMeasure().coerceAtLeast(1)

                            Surface(
                                color = Color(0xFF16222F),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "🔀 ${drumKeyNames[selectedKey] ?: "Peça $selectedKey"} — ${selectedKeyHits.size} Batida(s) no Loop (${MidiRhythmState.currentSection.displayName})",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF80DEEA)
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Button(
                                            onClick = {
                                                // Alterna automaticamente todas as batidas desta peça entre L (20) e R (108)
                                                selectedKeyHits.forEachIndexed { idx, hit ->
                                                    hit.panOverride = if (idx % 2 == 0) 20 else 108
                                                }
                                                currentTrack?.notifyNoteModified()
                                                hitRefreshVersion++
                                            },
                                            enabled = selectedKeyHits.isNotEmpty(),
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00838F)),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.height(26.dp)
                                        ) {
                                            Text("⚡ Alternar L ↔ R Auto", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                        }
                                        Button(
                                            onClick = {
                                                // Espalha progressivamente da Esquerda para a Direita (ex: virada de tons/bumbo)
                                                val n = selectedKeyHits.size
                                                if (n > 1) {
                                                    selectedKeyHits.forEachIndexed { idx, hit ->
                                                        hit.panOverride = ((idx * 127) / (n - 1)).coerceIn(0, 127)
                                                    }
                                                } else if (n == 1) {
                                                    selectedKeyHits[0].panOverride = 64
                                                }
                                                currentTrack?.notifyNoteModified()
                                                hitRefreshVersion++
                                            },
                                            enabled = selectedKeyHits.isNotEmpty(),
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF5E35B1)),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.height(26.dp)
                                        ) {
                                            Text("🌊 Varredura L ➔ R", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                        }
                                        Button(
                                            onClick = {
                                                selectedKeyHits.forEach { hit ->
                                                    hit.panOverride = -1
                                                    hit.pitchOffset = 0
                                                }
                                                currentTrack?.notifyNoteModified()
                                                hitRefreshVersion++
                                            },
                                            enabled = selectedKeyHits.isNotEmpty(),
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF455A64)),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.height(26.dp)
                                        ) {
                                            Text("🎯 Resetar Batidas", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                        }
                                        Button(
                                            onClick = {
                                                // Adiciona 4 batidas padrão (1 por tempo do compasso 1) se o usuário quiser testar/criar direto daqui
                                                val trk = currentTrack ?: return@Button
                                                val totalTicks = MidiRhythmState.getTotalTicks()
                                                val nextBeatIdx = selectedKeyHits.size
                                                val targetTick = ((nextBeatIdx * ticksPerBeat) % totalTicks).coerceIn(0, (totalTicks - 1).coerceAtLeast(0))
                                                trk.addNote(
                                                    RecordedNote(
                                                        tick = targetTick,
                                                        note = selectedKey,
                                                        velocity = 110,
                                                        durationTicks = 480,
                                                        originalTick = targetTick,
                                                        rawDurationTicks = 480
                                                    )
                                                )
                                                hitRefreshVersion++
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.height(26.dp)
                                        ) {
                                            Text("➕ Inserir Batida", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                        }
                                    }
                                }
                            }

                            if (selectedKeyHits.isEmpty()) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier.fillMaxSize()
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxSize().padding(16.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Text(
                                            "Nenhuma batida gravada para '${drumKeyNames[selectedKey] ?: "Peça $selectedKey"}' no Canal ${selectedDrumChannel}.",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            "Selecione na lista à esquerda uma peça marcada com '● batida(s) no loop', troque entre Rhy 1 (CH 9) e Rhy 2 (CH 10) no topo, ou clique em '➕ Inserir Batida' acima para criar batidas no loop.",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            } else {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    items(selectedKeyHits.size) { idx ->
                                        val hit = selectedKeyHits[idx]
                                        val measureNum = (hit.tick / ticksPerMeasure) + 1
                                        val tickInMeasure = hit.tick % ticksPerMeasure
                                        val beatNum = (tickInMeasure / ticksPerBeat) + 1
                                        val subTick = tickInMeasure % ticksPerBeat

                                        val effHitPan = if (hit.panOverride in 0..127) hit.panOverride else panInt
                                        val isCustomPan = hit.panOverride in 0..127

                                        Surface(
                                            color = Color(0xFF1C2632),
                                            shape = RoundedCornerShape(8.dp),
                                            border = androidx.compose.foundation.BorderStroke(
                                                1.dp,
                                                if (isCustomPan || hit.pitchOffset != 0) Color(0xFF00E5FF) else Color(0xFF37474F)
                                            ),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                // Header da Batida (#1, #2, #3, #4...) + Posição no Compasso + Botão Ouvir Hit
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            text = "Batida #${idx + 1} • Compasso $measureNum • Tempo $beatNum (Tick +$subTick)",
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.ExtraBold,
                                                            color = Color.White
                                                        )
                                                        Text(
                                                            text = "Saída Estéreo: ${formatPanLabel(effHitPan)}" +
                                                                (if (isCustomPan) " [Individual]" else " [Padrão da Peça]") +
                                                                " • Vel: ${hit.velocity}" +
                                                                (if (hit.pitchOffset != 0) " • Pitch: ${if (hit.pitchOffset > 0) "+${hit.pitchOffset}" else "${hit.pitchOffset}"} st" else ""),
                                                            fontSize = 9.sp,
                                                            color = if (isCustomPan) Color(0xFF64FFDA) else Color(0xFFB0BEC5)
                                                        )
                                                    }
                                                    Button(
                                                        onClick = {
                                                            triggerAudition(
                                                                key = selectedKey,
                                                                overridePan = effHitPan,
                                                                pitchOffsetSt = hit.pitchOffset,
                                                                velocity = hit.velocity
                                                            )
                                                        },
                                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                        modifier = Modifier.height(26.dp)
                                                    ) {
                                                        Text("🔊 Ouvir Hit", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                                    }
                                                }

                                                // Botões rápidos de endereçamento de Canal L / C / R para esta batida
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text("Canal:", fontSize = 9.sp, color = Color(0xFF90A4AE), fontWeight = FontWeight.Bold)
                                                    val panPresets = listOf(
                                                        0 to "◀ L100",
                                                        28 to "◀ L55",
                                                        64 to "● Centro",
                                                        100 to "R55 ▶",
                                                        127 to "R100 ▶",
                                                        -1 to "Padrão"
                                                    )
                                                    panPresets.forEach { (presetPan, label) ->
                                                        val isPresetSel = if (presetPan == -1) {
                                                            hit.panOverride == -1
                                                        } else {
                                                            hit.panOverride in 0..127 && kotlin.math.abs(hit.panOverride - presetPan) <= 6
                                                        }
                                                        Surface(
                                                            onClick = {
                                                                hit.panOverride = presetPan
                                                                currentTrack?.notifyNoteModified()
                                                                hitRefreshVersion++
                                                                val testPan = if (presetPan in 0..127) presetPan else panInt
                                                                triggerAudition(selectedKey, overridePan = testPan, pitchOffsetSt = hit.pitchOffset, velocity = hit.velocity)
                                                            },
                                                            color = when {
                                                                !isPresetSel -> Color(0xFF263238)
                                                                presetPan in 0..45 -> Color(0xFFD84315)   // L (Laranja/Vermelho)
                                                                presetPan in 80..127 -> Color(0xFF1565C0) // R (Azul)
                                                                presetPan == 64 -> Color(0xFF00897B)      // Centro (Verde)
                                                                else -> Color(0xFF546E7A)
                                                            },
                                                            shape = RoundedCornerShape(4.dp)
                                                        ) {
                                                            Text(
                                                                text = label,
                                                                fontSize = 9.sp,
                                                                fontWeight = if (isPresetSel) FontWeight.ExtraBold else FontWeight.Normal,
                                                                color = Color.White,
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                                            )
                                                        }
                                                    }
                                                }

                                                // Slider contínuo L/R + Velocity + Pitch da batida
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Text("Pan L/R:", fontSize = 9.sp, color = Color(0xFFB0BEC5), modifier = Modifier.width(44.dp))
                                                    Slider(
                                                        value = effHitPan.toFloat(),
                                                        valueRange = 0f..127f,
                                                        onValueChange = { newPan ->
                                                            hit.panOverride = newPan.toInt().coerceIn(0, 127)
                                                            currentTrack?.notifyNoteModified()
                                                            hitRefreshVersion++
                                                        },
                                                        modifier = Modifier.weight(1f).height(22.dp)
                                                    )
                                                }

                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Text("Força:", fontSize = 9.sp, color = Color(0xFFB0BEC5), modifier = Modifier.width(44.dp))
                                                    Slider(
                                                        value = hit.velocity.toFloat(),
                                                        valueRange = 1f..127f,
                                                        onValueChange = { newVel ->
                                                            hit.velocity = newVel.toInt().coerceIn(1, 127)
                                                            currentTrack?.notifyNoteModified()
                                                            hitRefreshVersion++
                                                        },
                                                        modifier = Modifier.weight(1f).height(22.dp)
                                                    )
                                                    Text("Pitch:", fontSize = 9.sp, color = Color(0xFFB0BEC5))
                                                    Slider(
                                                        value = hit.pitchOffset.toFloat(),
                                                        valueRange = -24f..24f,
                                                        onValueChange = { newPitch ->
                                                            hit.pitchOffset = newPitch.toInt().coerceIn(-24, 24)
                                                            currentTrack?.notifyNoteModified()
                                                            hitRefreshVersion++
                                                        },
                                                        modifier = Modifier.weight(0.8f).height(22.dp)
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
            }
        },
        confirmButton = {
            Button(onClick = { persistAndClose() }) {
                Text("Concluir")
            }
        }
    )
}

private fun formatPanLabel(panValue: Int): String = when {
    panValue <= 2 -> "100% Esq (L64)"
    panValue >= 125 -> "100% Dir (R63)"
    panValue < 64 -> "Esq L${64 - panValue}"
    panValue > 64 -> "Dir R${panValue - 64}"
    else -> "Centro (C)"
}
