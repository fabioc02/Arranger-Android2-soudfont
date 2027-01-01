package com.example


import androidx.compose.foundation.gestures.detectDragGestures

import androidx.compose.foundation.gestures.detectDragGestures



import androidx.compose.foundation.gestures.detectDragGestures



import androidx.compose.ui.input.pointer.pointerInput






import androidx.compose.material.icons.Icons



import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import com.example.ui.arranger.SoundFontPickerModal



import androidx.compose.material3.Icon



import androidx.compose.ui.draw.clip




import android.content.Context



import androidx.compose.foundation.Canvas



import androidx.compose.foundation.background



import androidx.compose.foundation.border



import androidx.compose.foundation.clickable



import androidx.compose.foundation.layout.*



import androidx.compose.foundation.lazy.LazyColumn



import androidx.compose.foundation.lazy.items



import androidx.compose.foundation.rememberScrollState



import androidx.compose.foundation.verticalScroll



import androidx.compose.foundation.horizontalScroll



import androidx.compose.material3.*



import androidx.compose.runtime.*



import androidx.compose.ui.Alignment



import androidx.compose.ui.Modifier



import androidx.compose.ui.graphics.Color



import androidx.compose.ui.platform.LocalContext



import androidx.compose.ui.text.font.FontWeight



import androidx.compose.ui.unit.dp



import androidx.compose.ui.unit.sp

import com.squareup.moshi.Moshi

import kotlinx.coroutines.Dispatchers

import kotlinx.coroutines.delay

import kotlinx.coroutines.launch

import java.io.File



import androidx.activity.compose.rememberLauncherForActivityResult



import androidx.activity.result.contract.ActivityResultContracts


import android.net.Uri

import java.io.InputStream

import java.io.OutputStream

import java.io.FileOutputStream

import androidx.compose.foundation.shape.RoundedCornerShape
import java.io.FileInputStream


data class RecordedCC(
    val tick: Int,
    val cc: Int,
    var value: Int
)


data class RecordedNote(
    var tick: Int,
    val note: Int,
    var velocity: Int,
    var durationTicks: Int = 1,
    val timestampMs: Long = System.currentTimeMillis(),
    var originalTick: Int = tick,
    val timestampNs: Long = 0L,
    val rawOnTick: Int = tick,
    var rawDurationTicks: Int = durationTicks,
    var isBeingRecorded: Boolean = false,
    var panOverride: Int = -1,    // -1 = Usa o Pan da Peça/Canal; 0..127 = Pan L/C/R individual desta batida no loop!
    var pitchOffset: Int = 0,     // -24..+24 semitons de afinação individual desta batida no loop!
    val recordSequenceId: Long = 0L, // Ordem cronológica estrita (LIFO) de gravação nota por nota!
    var takeId: Int = 0,          // Identificador do passe/peça de gravação para Quantize (Q) e Unquantize (U) individual por peça!
    var isQuantized: Boolean = false // Indica se esta nota/peça específica está atualmente quantizada
)


data class DrumKeyParams(
    var pitchCoarse: Int = 64,
    var pitchFine: Int = 64,
    var level: Int = 127,
    var pan: Int = 64,
    var reverb: Int = 0,
    var chorus: Int = 0
)

class RhythmTrack(
    var name: String, 
    channel: Int,
    defaultBankMsb: Int = 0,
    defaultBankLsb: Int = 112,
    defaultProgram: Int = 0,
    defaultIsDrumTrack: Boolean = false
) {
    var isDrumTrack by mutableStateOf(defaultIsDrumTrack)
    var roundRobinEnabled by mutableStateOf(defaultIsDrumTrack)
    var soundFontVoice by mutableStateOf<com.example.domain.soundfont.model.SoundFontVoice?>(null)
    private val _notes = mutableListOf<RecordedNote>()
    private val _ccEvents = mutableListOf<RecordedCC>()
    
    // Atomic immutable O(1) tick snapshots for lock-free real-time playback with ZERO missing-note clear() windows
    @Volatile
    private var notesByTickSnapshot: Map<Int, List<RecordedNote>> = emptyMap()
    @Volatile
    private var ccByTickSnapshot: Map<Int, List<RecordedCC>> = emptyMap()
    @Volatile
    private var notesListSnapshot: List<RecordedNote> = emptyList()
    @Volatile
    private var ccListSnapshot: List<RecordedCC> = emptyList()

    @Volatile
    var unquantizedBackupNotes: List<RecordedNote>? = null

    @Volatile
    var currentTakeId: Int = 1
    @Volatile
    var lastRecordedPitch: Int = -1
    @Volatile
    var needNewTakeOnNextNote: Boolean = false

    var notesVersion by mutableStateOf(0)
    var ccVersion by mutableStateOf(0)

    var notes: List<RecordedNote>
        get() {
            notesVersion
            return notesListSnapshot
        }
        set(value) {
            synchronized(_notes) {
                if (value.isEmpty()) {
                    unquantizedBackupNotes = null
                    currentTakeId = 1
                    lastRecordedPitch = -1
                    needNewTakeOnNextNote = false
                }
                _notes.clear()
                _notes.addAll(value)
                rebuildNoteIndex()
                recalculateSmartLimitsFromRecordedNotesLocked()
            }
            notesVersion++
        }

    var ccEvents: List<RecordedCC>
        get() {
            ccVersion
            return ccListSnapshot
        }
        set(value) {
            synchronized(_ccEvents) {
                _ccEvents.clear()
                _ccEvents.addAll(value)
                rebuildCCIndex()
            }
            ccVersion++
        }

    fun getNotesAt(tick: Int): List<RecordedNote>? = notesByTickSnapshot[tick]
    fun getCCsAt(tick: Int): List<RecordedCC>? = ccByTickSnapshot[tick]

    private fun rebuildNoteIndex() {
        val nextMap = HashMap<Int, MutableList<RecordedNote>>(_notes.size)
        for (n in _notes) {
            var list = nextMap[n.tick]
            if (list == null) {
                list = ArrayList(2)
                nextMap[n.tick] = list
            }
            list.add(n)
        }
        notesByTickSnapshot = nextMap
        notesListSnapshot = ArrayList(_notes)
    }

    private fun rebuildCCIndex() {
        val nextMap = HashMap<Int, MutableList<RecordedCC>>(_ccEvents.size)
        for (c in _ccEvents) {
            var list = nextMap[c.tick]
            if (list == null) {
                list = ArrayList(2)
                nextMap[c.tick] = list
            }
            list.add(c)
        }
        ccByTickSnapshot = nextMap
        ccListSnapshot = ArrayList(_ccEvents)
    }

    fun addNote(note: RecordedNote) {
        synchronized(_notes) {
            // Overdub/Replace rule: Remove overlapping note of same pitch within 5 ticks from a previous pass
            val iter = _notes.iterator()
            while (iter.hasNext()) {
                val n = iter.next()
                if (n.note == note.note &&
                    kotlin.math.abs(n.tick - note.tick) <= 5 &&
                    kotlin.math.abs(note.timestampNs - n.timestampNs) > 120_000_000L
                ) {
                    iter.remove()
                    break
                }
            }
            _notes.add(note)
            rebuildNoteIndex()
            recalculateSmartLimitsFromRecordedNotesLocked()
        }
        notesVersion++
    }

    /**
     * Botão UNDO Profissional (LIFO — Da Última Nota Gravada para a Primeira):
     * Mesmo após quantizar a track (que reordena `_notes` por `tick` da esquerda para a direita no compasso),
     * o Undo SEMPRE localiza e apaga a nota com o maior `recordSequenceId` (ou `timestampNs`/`timestampMs`),
     * apagando nota por nota exatamente na ordem inversa em que foram tocadas!
     */
    fun undoLastRecordedNote(): RecordedNote? {
        var removed: RecordedNote? = null
        synchronized(_notes) {
            if (_notes.isEmpty()) return null
            var targetIdx = _notes.lastIndex
            var bestSeq = Long.MIN_VALUE
            var bestTsNs = Long.MIN_VALUE
            for (i in _notes.indices) {
                val n = _notes[i]
                val seq = n.recordSequenceId
                val ts = if (n.timestampNs > 0L) n.timestampNs else (n.timestampMs * 1_000_000L)
                if (seq > bestSeq || (seq == bestSeq && ts >= bestTsNs)) {
                    bestSeq = seq
                    bestTsNs = ts
                    targetIdx = i
                }
            }
            removed = _notes.removeAt(targetIdx)
            rebuildNoteIndex()
            recalculateSmartLimitsFromRecordedNotesLocked()
        }
        notesVersion++
        return removed
    }

    fun clearRecordingFlags() {
        synchronized(_notes) {
            for (n in _notes) {
                n.isBeingRecorded = false
            }
        }
    }

    fun notifyNoteModified() {
        synchronized(_notes) {
            rebuildNoteIndex()
            recalculateSmartLimitsFromRecordedNotesLocked()
        }
        notesVersion++
    }

    /**
     * Regra Obrigatória OMB 10/11 (Limites Inteligentes de Oitava do Stylemaker):
     * - Enquanto a track estiver vazia (durante a primeira gravação), usa noteLowLimit = 0 e noteHighLimit = 127.
     * - Assim que a track possui notas gravadas, calcula minNote e maxNote e define:
     *   noteLowLimit = max(0, minNote - 5) e noteHighLimit = min(127, maxNote + 7),
     *   garantindo que os 12 tons (com highKey = 7 G: deltaRoot de -4 a +7) soem sempre na região
     *   natural gravada sem saltos bruscos de 1 oitava para o sub-grave ao passar de Sol para Lá!
     */
    private fun recalculateSmartLimitsFromRecordedNotesLocked() {
        if (isDrumTrack || channel == 9 || channel == 10 || _notes.isEmpty()) {
            noteLowLimit = 0
            noteHighLimit = 127
            return
        }
        var minN = 127
        var maxN = 0
        for (n in _notes) {
            if (n.note < minN) minN = n.note
            if (n.note > maxN) maxN = n.note
        }
        if (channel == 11) {
            noteLowLimit = (minN - 12).coerceIn(24, 32)
            noteHighLimit = (maxN + 12).coerceIn(55, 76)
        } else {
            noteLowLimit = (minN - 5).coerceIn(0, 127)
            noteHighLimit = (maxN + 7).coerceIn(noteLowLimit, 127)
        }
    }

    fun recalculateSmartLimitsFromRecordedNotes() {
        synchronized(_notes) {
            recalculateSmartLimitsFromRecordedNotesLocked()
        }
    }

    fun effectiveNoteLowLimit(): Int {
        if (isDrumTrack || channel == 9 || channel == 10) return 0
        synchronized(_notes) {
            if (_notes.isEmpty()) return 0
        }
        return noteLowLimit.coerceIn(0, 127)
    }

    fun effectiveNoteHighLimit(): Int {
        if (isDrumTrack || channel == 9 || channel == 10) return 127
        synchronized(_notes) {
            if (_notes.isEmpty()) return 127
        }
        return noteHighLimit.coerceIn(effectiveNoteLowLimit(), 127)
    }

    fun addCC(cc: RecordedCC) {
        synchronized(_ccEvents) {
            // Deduplicate: If same CC type exists at same tick, update value instead of appending endlessly
            for (existing in _ccEvents) {
                if (existing.tick == cc.tick && existing.cc == cc.cc) {
                    existing.value = cc.value
                    return
                }
            }
            _ccEvents.add(cc)
            rebuildCCIndex()
        }
        ccVersion++
    }

    var channel by mutableStateOf(channel)
    var volume by mutableStateOf(100)
    var pan by mutableStateOf(64)
    var reverb by mutableStateOf(0)
    var chorus by mutableStateOf(0)
    var dsp by mutableStateOf(0)
    var isMuted by mutableStateOf(false)
    // Padrão Oficial OMB Stylemaker: sourceChord = 0 (C), sourceChordType = 2 (Maj7)
    var sourceRoot by mutableStateOf<com.example.domain.models.Chord?>(
        com.example.domain.models.Chord(0, com.example.domain.models.ChordType.Major7)
    )
    // Parâmetros Ctab da Track no Stylemaker:
    // Canais 13, 15 e 16 usam NTT = 1 (Melody - Preserva Melodia) por padrão para nunca esmagar notas da escala em tríades!
    var ntr by mutableStateOf(if (defaultIsDrumTrack || channel == 9 || channel == 10) 1 else 0)
    var ntt by mutableStateOf(
        when {
            defaultIsDrumTrack || channel == 9 || channel == 10 -> 0 // Bypass
            channel == 11 -> 3 // Bass
            channel == 13 || channel == 15 || channel == 16 -> 1 // Melody (Preserva Melodia/Dedilhado)
            else -> 2 // Chord (Canais 12 e 14 - alternável na UI para Melody)
        }
    )
    var highKey by mutableStateOf(
        when {
            defaultIsDrumTrack || channel == 9 || channel == 10 -> 0
            channel == 12 || channel == 13 -> 6 // F#
            else -> 7 // G
        }
    )
    var noteLowLimit by mutableStateOf(0)
    var noteHighLimit by mutableStateOf(127)
    
    var bankMsb by mutableStateOf(defaultBankMsb)
    var bankLsb by mutableStateOf(defaultBankLsb)
    var program by mutableStateOf(defaultProgram)
    
    var isLearning by mutableStateOf(false)
    val drumParams = androidx.compose.runtime.mutableStateMapOf<Int, DrumKeyParams>()
    
    fun toState(): TrackState {
        synchronized(_notes) {
            synchronized(_ccEvents) {
                return TrackState(
                    name = name,
                    channel = channel,
                    bankMsb = bankMsb,
                    bankLsb = bankLsb,
                    program = program,
                    volume = volume,
                    isMuted = isMuted,
                    isDrumTrack = isDrumTrack,
                    notes = _notes.toList(),
                    ccEvents = _ccEvents.toList(),
                    pan = pan,
                    reverb = reverb,
                    chorus = chorus,
                    dsp = dsp,
                    sourceRoot = sourceRoot ?: com.example.domain.models.Chord(0, com.example.domain.models.ChordType.Major7),
                    drumParams = drumParams.toMap(),
                    soundFontVoice = soundFontVoice,
                    roundRobinEnabled = roundRobinEnabled,
                    ntr = ntr,
                    ntt = ntt,
                    highKey = highKey,
                    noteLowLimit = noteLowLimit,
                    noteHighLimit = noteHighLimit
                )
            }
        }
    }

    fun fromState(state: TrackState) {
        name = state.name
        channel = state.channel
        bankMsb = state.bankMsb
        bankLsb = state.bankLsb
        program = state.program
        volume = state.volume
        isMuted = state.isMuted
        isDrumTrack = state.isDrumTrack
        roundRobinEnabled = state.roundRobinEnabled
        soundFontVoice = state.soundFontVoice
        notes = state.notes
        ccEvents = state.ccEvents
        pan = state.pan
        reverb = state.reverb
        chorus = state.chorus
        dsp = state.dsp
        sourceRoot = state.sourceRoot ?: com.example.domain.models.Chord(0, com.example.domain.models.ChordType.Major7)
        ntr = state.ntr
        ntt = state.ntt
        highKey = state.highKey
        noteLowLimit = state.noteLowLimit
        noteHighLimit = state.noteHighLimit
        drumParams.clear()
        drumParams.putAll(state.drumParams)
    }
}


data class TrackState(
    val name: String, val channel: Int, val bankMsb: Int, val bankLsb: Int, val program: Int,
    val volume: Int, val isMuted: Boolean, val isDrumTrack: Boolean, val notes: List<RecordedNote>,
    val ccEvents: List<RecordedCC> = emptyList(), val pan: Int = 64, val reverb: Int = 0, val chorus: Int = 0,
    val dsp: Int = 0,
    val sourceRoot: com.example.domain.models.Chord? = com.example.domain.models.Chord(0, com.example.domain.models.ChordType.Major7),
    val drumParams: Map<Int, DrumKeyParams> = emptyMap(),
    val soundFontVoice: com.example.domain.soundfont.model.SoundFontVoice? = null,
    val roundRobinEnabled: Boolean = isDrumTrack,
    val ntr: Int = if (isDrumTrack || channel == 9 || channel == 10) 1 else 0,
    val ntt: Int = when {
        isDrumTrack || channel == 9 || channel == 10 -> 0
        channel == 11 -> 3
        channel == 13 || channel == 15 || channel == 16 -> 1
        else -> 2
    },
    val highKey: Int = when {
        isDrumTrack || channel == 9 || channel == 10 -> 0
        channel == 12 || channel == 13 -> 6
        else -> 7
    },
    val noteLowLimit: Int = 0,
    val noteHighLimit: Int = 127
)


data class RhythmState(
    val bpm: Float,
    val timeSigNumerator: Int,
    val timeSigDenominator: Int,
    val measures: Int,
    val tracks: List<TrackState>
)

@Composable
fun MidiRhythmCreatorDialog(visible: Boolean, onDismiss: () -> Unit) {
    var showExtMidi by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var showSoundFontHelpDialog by remember { mutableStateOf(false) }
    var showSaveRhythmDialog by remember { mutableStateOf(false) }
    var showLoadRhythmDialog by remember { mutableStateOf(false) }
    var showSaveSuccessDialog by remember { mutableStateOf(false) }
    var showOmbStylemakerDialog by remember { mutableStateOf(false) }
    var lastSavedStyleResult by remember { mutableStateOf<com.example.domain.midi.StyleSaveResult?>(null) }
    var rhythmNameInput by remember { mutableStateOf("Meu Ritmo") }
    var savedRhythmsList by remember { mutableStateOf(listOf<com.example.domain.rhythm.SavedRhythmHeader>()) }

    val context = androidx.compose.ui.platform.LocalContext.current
    if (!visible) return
    if (MidiRhythmState.showDrumSetup) {
        com.example.ui.drumsetup.DrumSetupDialog(onDismiss = { MidiRhythmState.showDrumSetup = false })
    }
    if (showSoundFontHelpDialog) {
        com.example.ui.arranger.SoundFontHelpDialog(
            onDismiss = { showSoundFontHelpDialog = false },
            onSoundFontsUpdated = { }
        )
    }
    if (showOmbStylemakerDialog) {
        val currentTrack = MidiRhythmState.tracks.getOrNull(MidiRhythmState.selectedTrackIndex)
        com.example.ui.rhythm.OmbStylemakerDialog(
            selectedTrack = currentTrack,
            onDismiss = { showOmbStylemakerDialog = false }
        )
    }

    if (showSaveSuccessDialog && lastSavedStyleResult != null) {
        val res = lastSavedStyleResult!!
        AlertDialog(
            onDismissRequest = { showSaveSuccessDialog = false },
            title = {
                Text("🎉 Ritmo Yamaha Salvo no Celular!", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "O arquivo no formato padrão Yamaha (.STY) foi gerado e salvo com sucesso no armazenamento interno do celular:",
                        fontSize = 12.sp
                    )

                    Surface(
                        color = Color(0xFF1B5E20).copy(alpha = 0.12f),
                        shape = RoundedCornerShape(8.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF2E7D32)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("📁 Pastas onde o arquivo .STY está gravado:", fontWeight = FontWeight.Bold, fontSize = 11.sp, color = Color(0xFF2E7D32))
                            if (res.allSavedPaths.isNotEmpty()) {
                                res.allSavedPaths.forEach { path ->
                                    Text("• $path", fontSize = 10.sp, color = Color.Black)
                                }
                            } else {
                                Text("• ${res.primaryPath}", fontSize = 10.sp, color = Color.Black)
                            }
                        }
                    }

                    Text(
                        "✅ Compatível com Yamaha PSR-S750 e teclados com suporte a Pendrive.\nVocê pode copiar o arquivo direto pelo computador via cabo USB ou compartilhar agora.",
                        fontSize = 11.sp,
                        color = Color.DarkGray
                    )
                }
            },
            confirmButton = {
                if (res.shareUri != null) {
                    Button(
                        onClick = {
                            showSaveSuccessDialog = false
                            com.example.domain.midi.FileExporter.shareStyle(
                                context,
                                res.shareUri,
                                rhythmNameInput.ifBlank { "Ritmo" } + ".sty"
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF9C27B0))
                    ) {
                        Text("📤 Compartilhar / Enviar", fontSize = 11.sp)
                    }
                }
            },
            dismissButton = {
                Button(onClick = { showSaveSuccessDialog = false }) {
                    Text("OK")
                }
            }
        )
    }

    if (showSaveRhythmDialog) {
        AlertDialog(
            onDismissRequest = { showSaveRhythmDialog = false },
            title = { Text("Salvar Ritmo (.STY e Projeto)") },
            text = {
                Column {
                    Text("O ritmo será compilado com tabelas CASM e salvo como arquivo .STY na memória do celular (pastas Música e Downloads), além de ser salvo no projeto do app.", fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = rhythmNameInput,
                        onValueChange = { rhythmNameInput = it },
                        label = { Text("Nome do Ritmo") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val cleanName = rhythmNameInput.ifBlank { "Ritmo" }
                    // Finaliza imediatamente a duração real de qualquer nota que ainda estivesse aberta antes de salvar!
                    MidiRhythmState.clearActiveNotes()
                    // Sincroniza qualquer timbre SoundFont ou Yamaha escolhido no Mixer do Arranjador para todas as seções
                    // antes de aplicar e salvar, garantindo que o Baixo (Ch 11) e demais tracks nunca percam seu timbre ao salvar!
                    MidiRhythmState.sectionTracks.values.forEach { trkList ->
                        trkList.forEach { trk ->
                            val ch = (trk.channel - 1).coerceIn(0, 15)
                            if (trk.soundFontVoice == null) {
                                val activeSf = MidiState.soundFontSynth.getChannelVoice(ch)
                                    ?: MidiState.voiceManager?.takeIf { it.isChannelSoundFont(ch) }?.channelSoundFontRemap?.get(ch)
                                    ?: com.example.domain.models.VoiceEngine.channels.getOrNull(ch)?.takeIf { it.isSoundFontMode }?.soundFontVoice
                                if (activeSf != null) {
                                    trk.soundFontVoice = activeSf
                                }
                            }
                        }
                    }
                    MidiRhythmState.tracks.forEach { trk ->
                        MidiRhythmState.applyTrackVoice(trk, force = true)
                    }
                    val sectionStateMap = MidiRhythmState.sectionTracks.mapValues { (_, trkList) ->
                        trkList.map { it.toState() }
                    }
                    com.example.domain.rhythm.RhythmProjectManager.saveRhythm(
                        context = context,
                        name = cleanName,
                        bpm = MidiRhythmState.bpm,
                        measures = MidiRhythmState.measures,
                        timeSigNum = MidiRhythmState.timeSigNumerator,
                        timeSigDen = MidiRhythmState.timeSigDenominator,
                        sectionTracks = sectionStateMap
                    )
                    // Persist SoundFont assignments & Synth DSP profile linked to this .sty file
                    com.example.domain.preset.UserPresetBankManager.saveStyleProfile(
                        context = context,
                        styleName = "$cleanName.sty",
                        bpm = MidiRhythmState.bpm
                    )

                    kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        val styleData = com.example.domain.midi.CasmWriter.writeStyle(
                            MidiRhythmState.sectionTracks,
                            MidiRhythmState.PPQ,
                            MidiRhythmState.bpm.toDouble()
                        )
                        var compiledSty: com.example.domain.models.StyFile? = null
                        try {
                            com.example.domain.songbook.OmbSongbookManager.saveImportedStyToBrowser(
                                context = context,
                                fileName = "$cleanName.sty",
                                bytes = styleData
                            )
                            compiledSty = com.example.data.parser.StyReader().read(styleData, "$cleanName.sty")
                        } catch (_: Throwable) {
                        }
                        val saveResult = com.example.domain.midi.FileExporter.saveStyleFile(
                            context = context,
                            styleData = styleData,
                            fileName = "$cleanName.sty",
                            openShareChooser = false
                        )
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            if (compiledSty != null) {
                                MidiRhythmState.currentStyle = compiledSty
                            }
                            lastSavedStyleResult = saveResult
                            showSaveSuccessDialog = true
                        }
                    }
                    showSaveRhythmDialog = false
                }) {
                    Text("Salvar")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveRhythmDialog = false }) { Text("Cancelar") }
            }
        )
    }

    if (showLoadRhythmDialog) {
        AlertDialog(
            onDismissRequest = { showLoadRhythmDialog = false },
            title = { Text("Carregar Ritmo Salvo") },
            text = {
                if (savedRhythmsList.isEmpty()) {
                    Text("Nenhum ritmo salvo no app ainda. Crie e salve um ritmo primeiro!", fontSize = 12.sp, color = Color.Gray)
                } else {
                    androidx.compose.foundation.lazy.LazyColumn(
                        modifier = Modifier.fillMaxWidth().height(260.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(savedRhythmsList.size) { idx ->
                            val header = savedRhythmsList[idx]
                            Surface(
                                onClick = {
                                    val loaded = com.example.domain.rhythm.RhythmProjectManager.loadRhythm(context, header.id)
                                    if (loaded != null) {
                                        MidiRhythmState.bpm = loaded.bpm
                                        MidiRhythmState.currentTick = 0
                                        MidiRhythmState.uiTick = 0
                                        MidiRhythmState.pendingSectionTickReset = true
                                        MidiRhythmState.creatorCoreState.resetTick()

                                        loaded.sectionTracks.forEach { (secName, trackStates) ->
                                            val sec = com.example.StyleSection.values().find { it.name == secName }
                                            if (sec != null) {
                                                val restoredList = trackStates.map { state ->
                                                    RhythmTrack(state.name, state.channel, state.bankMsb, state.bankLsb, state.program, state.isDrumTrack).apply {
                                                        fromState(state)
                                                    }
                                                }
                                                MidiRhythmState.sectionTracks[sec] = restoredList
                                            }
                                        }

                                        // Restore per-section measures and time signatures
                                        com.example.StyleSection.values().forEach { sec ->
                                            val m = loaded.sectionMeasures[sec.name] ?: loaded.measures
                                            val num = loaded.sectionTimeSigNum[sec.name] ?: loaded.timeSigNum
                                            val den = loaded.sectionTimeSigDen[sec.name] ?: loaded.timeSigDen
                                            MidiRhythmState.sectionMeasures[sec] = m
                                            MidiRhythmState.sectionTimeSigNumerator[sec] = num
                                            MidiRhythmState.sectionTimeSigDenominator[sec] = den
                                        }
                                        MidiRhythmState.creatorCoreState.timeSigNumerator = MidiRhythmState.timeSigNumerator
                                        MidiRhythmState.creatorCoreState.timeSigDenominator = MidiRhythmState.timeSigDenominator

                                        // Restore complete SoundFont / DrumKit / Live Voices snapshot if saved
                                        val snapshotApplied = if (loaded.userSetupSnapshot != null) {
                                            com.example.domain.preset.UserPresetBankManager.applySnapshot(context, loaded.userSetupSnapshot)
                                            true
                                        } else {
                                            com.example.domain.preset.UserPresetBankManager.loadStyleProfileIfExists(context, "${loaded.name}.sty")
                                        }

                                        if (!snapshotApplied) {
                                            val allRhythmVoices = MidiRhythmState.sectionTracks.values
                                                .flatten()
                                                .mapNotNull { it.soundFontVoice }
                                                .distinctBy { "${it.filePath}:${it.bank}:${it.program}" }

                                            if (allRhythmVoices.isNotEmpty()) {
                                                if (MidiState.soundOutputEngine == com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE) {
                                                    MidiState.setSoundOutput(com.example.domain.soundfont.model.SoundOutputEngine.HYBRID_BOTH, context)
                                                } else {
                                                    MidiState.ensureSoundFontAudioActive(context)
                                                }
                                            }

                                            val liveVoices = listOf(
                                                com.example.domain.models.VoiceEngine.channels[com.example.domain.models.VoiceEngine.CH_RIGHT1].soundFontVoice,
                                                com.example.domain.models.VoiceEngine.channels[com.example.domain.models.VoiceEngine.CH_RIGHT2].soundFontVoice,
                                                com.example.domain.models.VoiceEngine.channels[com.example.domain.models.VoiceEngine.CH_LEFT].soundFontVoice
                                            ).filterNotNull()
                                            MidiState.soundFontRepository.preloadActiveRhythmAndParts(allRhythmVoices, liveVoices)

                                            MidiRhythmState.tracks.forEach { track ->
                                                MidiRhythmState.applyTrackVoice(track, force = true)
                                            }
                                            com.example.domain.models.VoiceEngine.sendAllToDevice()
                                        }

                                        // Compila e sincroniza imediatamente o StyFile com o StyleCreator
                                        kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                            try {
                                                val compiledBytes = com.example.domain.midi.CasmWriter.writeStyle(
                                                    MidiRhythmState.sectionTracks,
                                                    MidiRhythmState.PPQ,
                                                    MidiRhythmState.bpm.toDouble()
                                                )
                                                val compiledSty = com.example.data.parser.StyReader().read(compiledBytes, "${loaded.name}.sty")
                                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                                    MidiRhythmState.currentStyle = compiledSty
                                                }
                                            } catch (_: Throwable) {
                                            }
                                        }
                                    }
                                    showLoadRhythmDialog = false
                                },
                                shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(header.name, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        Text("${header.bpm.toInt()} BPM • ${header.measures} Comp • ${header.usedSoundFontsCount} SFs", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                                    }
                                    IconButton(onClick = {
                                        com.example.domain.rhythm.RhythmProjectManager.deleteRhythm(context, header.id)
                                        savedRhythmsList = com.example.domain.rhythm.RhythmProjectManager.listSavedRhythms(context)
                                    }) {
                                        Icon(androidx.compose.material.icons.Icons.Default.Close, contentDescription = "Excluir", tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLoadRhythmDialog = false }) { Text("Fechar") }
            }
        )
    }


    





    
    val ppq = MidiRhythmState.PPQ
    val ticksPerBeat = MidiRhythmState.getTicksPerBeat()
    val ticksPerMeasure = MidiRhythmState.getTicksPerMeasure()
    val totalTicks = MidiRhythmState.getTotalTicks()

    DisposableEffect(MidiRhythmState.selectedTrackIndex, MidiState.isArrangerMode, showExtMidi) {
        if (!showExtMidi && !MidiState.isArrangerMode && MidiRhythmState.tracks.isNotEmpty()) {
            val track = MidiRhythmState.tracks.getOrNull(MidiRhythmState.selectedTrackIndex)
            if (track != null) {
                com.example.domain.midi.GlobalMidiRouter.overrideRightHandChannel = track.channel - 1
                MidiRhythmState.syncChordToTrackSource(track)
                MidiRhythmState.applyTrackVoice(track)
            }
        } else {
            com.example.domain.midi.GlobalMidiRouter.overrideRightHandChannel = null
            if (!showExtMidi && MidiState.isArrangerMode) {
                MidiState.ensureSoundFontAudioActive(context)
                com.example.domain.models.VoiceEngine.sendAllToDevice()
            }
        }
        onDispose {
            if (!MidiRhythmState.isRecording) {
                com.example.domain.midi.GlobalMidiRouter.overrideRightHandChannel = null
            }
        }
    }

    LaunchedEffect(MidiRhythmState.isRecording) {
        if (MidiRhythmState.isRecording) {
            val recTrack = MidiRhythmState.tracks.getOrNull(MidiRhythmState.selectedTrackIndex)
            MidiRhythmState.syncChordToTrackSource(recTrack)
            if (recTrack != null) {
                com.example.domain.midi.GlobalMidiRouter.overrideRightHandChannel = recTrack.channel - 1
                MidiRhythmState.applyTrackVoice(recTrack, force = true)
            }
            if (!MidiRhythmState.isPlaying) {
                MidiRhythmState.isPlaying = true
                MidiRhythmState.isPaused = false
            }
        }
    }

    // Keep playback engine running even when switching to Leitor Nord tab!
    LaunchedEffect(MidiRhythmState.bpm) {
        MidiRhythmState.creatorCoreState.bpm = MidiRhythmState.bpm
    }

    LaunchedEffect(MidiRhythmState.isPlaying, MidiRhythmState.isPaused) {
        MidiRhythmState.syncPlaybackEngine()
    }




    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        var kbdOffsetX by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0f) }
        var kbdOffsetY by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(8f) }
        var showVirtualKeyboardDialog by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }

        Box(modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 6.dp)) {
            if (showExtMidi) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Button(
                        onClick = {
                            showExtMidi = false
                            if (MidiState.isArrangerMode) {
                                MidiState.ensureSoundFontAudioActive(context)
                                com.example.domain.models.VoiceEngine.sendAllToDevice()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                    ) {
                        Text("← Voltar ao Rhythm Creator", fontWeight = FontWeight.Bold)
                    }
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        com.example.ui.validation.ExternalMidiControlPanel(null)
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize().padding(bottom = 4.dp)) {
                    // Top Global Controls
                    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                        androidx.compose.foundation.layout.FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    MidiState.setLocalControlOff(true)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = if (MidiRhythmState.isLocalControlOff) Color(0xFF1976D2) else Color.DarkGray),
                                modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 8.dp)
                            ) { Text(if (MidiRhythmState.isLocalControlOff) "Local OFF (Ativo)" else "Local OFF", fontSize = 12.sp) }

                            Button(
                                onClick = {
                                    MidiState.setLocalControlOff(false)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = if (!MidiRhythmState.isLocalControlOff) Color(0xFF2E7D32) else Color.DarkGray),
                                modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 8.dp)
                            ) { Text(if (!MidiRhythmState.isLocalControlOff) "Local ON (Ativo)" else "Local ON", fontSize = 12.sp) }

                            val uiContext = androidx.compose.ui.platform.LocalContext.current
                            val soundEngine = MidiState.soundOutputEngine
                            Button(
                                onClick = {
                                    val next = when (soundEngine) {
                                        com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE -> com.example.domain.soundfont.model.SoundOutputEngine.SOUNDFONT_INTERNAL
                                        com.example.domain.soundfont.model.SoundOutputEngine.SOUNDFONT_INTERNAL -> com.example.domain.soundfont.model.SoundOutputEngine.HYBRID_BOTH
                                        com.example.domain.soundfont.model.SoundOutputEngine.HYBRID_BOTH -> com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE
                                    }
                                    MidiState.setSoundOutput(next, uiContext)
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = when (soundEngine) {
                                        com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE -> Color(0xFF37474F)
                                        com.example.domain.soundfont.model.SoundOutputEngine.SOUNDFONT_INTERNAL -> Color(0xFF6A1B9A)
                                        com.example.domain.soundfont.model.SoundOutputEngine.HYBRID_BOTH -> Color(0xFF00695C)
                                    }
                                ),
                                modifier = Modifier.height(32.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) {
                                Text(soundEngine.shortName, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }

                            Button(
                                onClick = { showSoundFontHelpDialog = true },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF512DA8)),
                                modifier = Modifier.height(32.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) {
                                Text("📁 SoundFonts (Pastas)", fontSize = 11.sp, color = Color.White)
                            }

                            val isUsb = MidiState.audioTrackBackend.isUsbInterfaceConnected
                            val isP2 = MidiState.audioTrackBackend.isWiredHeadphonesConnected
                            val devDesc = MidiState.audioTrackBackend.activeAudioDeviceDescription
                            Button(
                                onClick = {
                                    MidiState.oboeAudioBackend.maximizeSystemVolume(uiContext)
                                    android.widget.Toast.makeText(uiContext, "Saída: $devDesc • Volume Android no Máximo (100%)", android.widget.Toast.LENGTH_SHORT).show()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isUsb) Color(0xFF00796B) else if (isP2) Color(0xFF1565C0) else Color(0xFF455A64)
                                ),
                                modifier = Modifier.height(32.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) {
                                Text(if (isUsb) "🔌 USB Audio" else if (isP2) "🎧 P2 (Aux/Amp)" else "🔊 Falante", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            }

                            val currentTrack = MidiRhythmState.tracks.getOrNull(MidiRhythmState.selectedTrackIndex)
                            val rootName = currentTrack?.sourceRoot?.let {
                                "${com.example.domain.chord.NoteUtils.NOTE_NAMES[it.rootKey % 12]}${it.type.displayName}"
                            } ?: "CMaj7"
                            Text("💡 Origem: $rootName", fontSize = 10.sp, color = Color.Gray, modifier = Modifier.padding(end=4.dp))
                            Button(
                                onClick = {
                                    if (!MidiRhythmState.isRecording) {
                                        MidiState.isArrangerMode = false
                                        com.example.domain.midi.GlobalMidiRouter.releaseAllLiveNotesAndSustain()
                                        MidiRhythmState.syncChordToTrackSource(currentTrack)
                                        if (currentTrack != null) {
                                            val recCh = (currentTrack.channel - 1).coerceIn(0, 15)
                                            com.example.domain.midi.GlobalMidiRouter.overrideRightHandChannel = recCh
                                            MidiRhythmState.applyTrackVoice(currentTrack, force = true)
                                            com.example.domain.midi_core.MidiDispatcher.sendControlChange(recCh, 64, 0)
                                            com.example.domain.midi_core.MidiDispatcher.sendControlChange(recCh, 66, 0)
                                        }
                                        MidiRhythmState.lastRecordingSnapshots[MidiRhythmState.currentSection] = MidiRhythmState.tracks.map { track -> 
                                            RhythmTrack(track.name, track.channel, track.bankMsb, track.bankLsb, track.program, track.isDrumTrack).apply {
                                                fromState(track.toState())
                                            }
                                        }
                                        MidiRhythmState.isRecording = true
                                        if (!MidiRhythmState.isPlaying) {
                                            MidiRhythmState.isPlaying = true
                                            MidiRhythmState.isPaused = false
                                        }
                                    } else {
                                        MidiRhythmState.isRecording = false
                                        com.example.domain.midi.GlobalMidiRouter.releaseCreatorMonitoredNotes()
                                        MidiRhythmState.clearActiveNotes()
                                        if (currentTrack != null) {
                                            val recCh = (currentTrack.channel - 1).coerceIn(0, 15)
                                            com.example.domain.midi_core.MidiDispatcher.sendControlChange(recCh, 64, 0)
                                            com.example.domain.midi_core.MidiDispatcher.sendControlChange(recCh, 66, 0)
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = if (MidiRhythmState.isRecording) Color.Red else Color.DarkGray),
                                modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 8.dp)
                            ) { Text(if (MidiRhythmState.isRecording) "● REC ON" else "REC", fontSize = 12.sp, fontWeight = FontWeight.Bold) }

                            var showInputMenu by remember { mutableStateOf(false) }
                            Box {
                                Button(
                                    onClick = { showInputMenu = true },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF37474F)),
                                    modifier = Modifier.height(32.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp)
                                ) {
                                    Text("In: ${MidiRhythmState.recordInputSource.displayName}", fontSize = 11.sp, color = Color.White)
                                }
                                DropdownMenu(expanded = showInputMenu, onDismissRequest = { showInputMenu = false }) {
                                    MidiRhythmState.RecordInputSource.values().forEach { source ->
                                        DropdownMenuItem(
                                            text = { Text(source.displayName) },
                                            onClick = {
                                                MidiRhythmState.recordInputSource = source
                                                showInputMenu = false
                                            }
                                        )
                                    }
                                }
                            }
                            
                            var showSectionMenu by remember { mutableStateOf(false) }
                            Box {
                                Button(onClick = { showSectionMenu = true }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1565C0)), modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 8.dp)) {
                                    Text("Seção: ${MidiRhythmState.currentSection.name} (${MidiRhythmState.measures}c • ${MidiRhythmState.timeSigNumerator}/${MidiRhythmState.timeSigDenominator})", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                                DropdownMenu(expanded = showSectionMenu, onDismissRequest = { showSectionMenu = false }) {
                                    com.example.StyleSection.values().forEach { section ->
                                        val secMeas = MidiRhythmState.sectionMeasures[section] ?: 2
                                        val secNum = MidiRhythmState.sectionTimeSigNumerator[section] ?: 4
                                        val secDen = MidiRhythmState.sectionTimeSigDenominator[section] ?: 4
                                        DropdownMenuItem(
                                            text = { Text("${section.name} ($secMeas Comp • $secNum/$secDen)") },
                                            onClick = {
                                                if (section.name.startsWith("FILL") && MidiRhythmState.isPlaying && !MidiRhythmState.isRecording) {
                                                    MidiRhythmState.fillMode = MidiRhythmState.FillMode.YAMAHA_TRANSITION
                                                }
                                                MidiRhythmState.switchSection(section)
                                                showSectionMenu = false
                                            }
                                        )
                                    }
                                }
                            }

                            // Alternador de Modo de Virada / Fill-in: Loop Fixo (Gravação) vs Virada Yamaha (Auto-retorno)
                            Button(
                                onClick = {
                                    MidiRhythmState.fillMode = if (MidiRhythmState.fillMode == MidiRhythmState.FillMode.RECORD_LOOP) {
                                        MidiRhythmState.FillMode.YAMAHA_TRANSITION
                                    } else {
                                        MidiRhythmState.FillMode.RECORD_LOOP
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (MidiRhythmState.fillMode == MidiRhythmState.FillMode.YAMAHA_TRANSITION) Color(0xFFFF6D00) else Color(0xFF00796B)
                                ),
                                modifier = Modifier.height(32.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) {
                                Text(MidiRhythmState.fillMode.label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            }

                            // Botão rápido para testar a Virada do início (Tick 0 -> Main)
                            Button(
                                onClick = {
                                    MidiRhythmState.isRecording = false
                                    MidiRhythmState.clearActiveNotes()
                                    MidiRhythmState.fillMode = MidiRhythmState.FillMode.YAMAHA_TRANSITION
                                    val targetFill = when (MidiRhythmState.currentSection) {
                                        com.example.StyleSection.MAIN_B, com.example.StyleSection.FILL_B -> com.example.StyleSection.FILL_B
                                        com.example.StyleSection.MAIN_C, com.example.StyleSection.FILL_C -> com.example.StyleSection.FILL_C
                                        com.example.StyleSection.MAIN_D, com.example.StyleSection.FILL_D -> com.example.StyleSection.FILL_D
                                        else -> com.example.StyleSection.FILL_A
                                    }
                                    MidiRhythmState.switchSection(targetFill)
                                    if (!MidiRhythmState.isPlaying) {
                                        MidiRhythmState.isPlaying = true
                                        MidiRhythmState.isPaused = false
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD84315)),
                                modifier = Modifier.height(32.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) {
                                Text("🥁 Testar Virada (Do Início)", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            }
                            
                            val context = androidx.compose.ui.platform.LocalContext.current
                            Button(
                                onClick = {
                                    rhythmNameInput = "Ritmo ${System.currentTimeMillis() % 1000}"
                                    showSaveRhythmDialog = true
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                                modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 8.dp)
                            ) { Text("💾 SALVAR", fontSize = 11.sp, fontWeight = FontWeight.Bold) }

                            Button(
                                onClick = {
                                    savedRhythmsList = com.example.domain.rhythm.RhythmProjectManager.listSavedRhythms(context)
                                    showLoadRhythmDialog = true
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00838F)),
                                modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 8.dp)
                            ) { Text("📂 CARREGAR", fontSize = 11.sp, fontWeight = FontWeight.Bold) }

                            Button(
                                onClick = {
                                    val nextPoly = if (com.example.MidiState.polyphonyMode == 128) 64 else 128
                                    com.example.MidiState.setPolyphony(nextPoly)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = if (com.example.MidiState.polyphonyMode == 128) Color(0xFFE65100) else Color(0xFF5D4037)),
                                modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 8.dp)
                            ) { Text("⚡ ${com.example.MidiState.polyphonyMode} Vozes", fontSize = 11.sp, fontWeight = FontWeight.Bold) }

                            Button(
                                onClick = {
                                    if (rhythmNameInput.isBlank()) {
                                        rhythmNameInput = "Ritmo ${System.currentTimeMillis() % 1000}"
                                    }
                                    showSaveRhythmDialog = true
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF9C27B0)),
                                modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 8.dp)
                            ) { Text("EXPORT STY", fontSize = 11.sp, fontWeight = FontWeight.Bold) }

                            Button(
                                onClick = { showOmbStylemakerDialog = true },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00ACC1)),
                                modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 8.dp)
                            ) { Text("🧩 OMB10 / MIX", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White) }
                            
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.background(Color.DarkGray, androidx.compose.foundation.shape.RoundedCornerShape(8.dp)).padding(horizontal = 4.dp).height(32.dp)) {
                                androidx.compose.material3.IconButton(onClick = { MidiRhythmState.measures = (MidiRhythmState.measures - 1).coerceAtLeast(1) }, modifier = Modifier.size(24.dp)) {
                                    Text("-", color = Color.White, fontSize = 12.sp)
                                }
                                Text("${MidiRhythmState.currentSection.name}: ${MidiRhythmState.measures} Meas", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                androidx.compose.material3.IconButton(onClick = { MidiRhythmState.measures = (MidiRhythmState.measures + 1).coerceAtMost(8) }, modifier = Modifier.size(24.dp)) {
                                    Text("+", color = Color.White, fontSize = 12.sp)
                                }
                            }

                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.background(Color.DarkGray, androidx.compose.foundation.shape.RoundedCornerShape(8.dp)).padding(horizontal = 4.dp).height(32.dp)) {
                                androidx.compose.material3.IconButton(onClick = { MidiRhythmState.timeSigNumerator = (MidiRhythmState.timeSigNumerator - 1).coerceAtLeast(1) }, modifier = Modifier.size(24.dp)) {
                                    Text("-", color = Color.White, fontSize = 12.sp)
                                }
                                Text(
                                    "${MidiRhythmState.timeSigNumerator}/${MidiRhythmState.timeSigDenominator}",
                                    color = Color(0xFF80D8FF),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.clickable {
                                        MidiRhythmState.timeSigDenominator = when (MidiRhythmState.timeSigDenominator) {
                                            4 -> 8
                                            8 -> 2
                                            else -> 4
                                        }
                                    }
                                )
                                androidx.compose.material3.IconButton(onClick = { MidiRhythmState.timeSigNumerator = (MidiRhythmState.timeSigNumerator + 1).coerceAtMost(16) }, modifier = Modifier.size(24.dp)) {
                                    Text("+", color = Color.White, fontSize = 12.sp)
                                }
                            }
                            
                            var showSubdivisionDialog by remember { mutableStateOf(false) }
                            if (showSubdivisionDialog) {
                                RhythmSubdivisionDialog(
                                    currentSubdivision = MidiRhythmState.currentSubdivision,
                                    onSubdivisionSelected = {
                                        MidiRhythmState.currentSubdivision = it
                                    },
                                    onQuantizeCurrentTrack = {
                                        MidiRhythmState.quantizeTrack()
                                    },
                                    onUnquantizeCurrentTrack = {
                                        MidiRhythmState.unquantizeTrack()
                                    },
                                    onDismiss = { showSubdivisionDialog = false }
                                )
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .background(Color(0xFF263238), androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                                    .padding(horizontal = 2.dp)
                                    .height(32.dp)
                            ) {
                                androidx.compose.material3.IconButton(
                                    onClick = {
                                        val all = RhythmSubdivision.values()
                                        val curIdx = all.indexOf(MidiRhythmState.currentSubdivision)
                                        val prevIdx = if (curIdx > 0) curIdx - 1 else all.size - 1
                                        MidiRhythmState.currentSubdivision = all[prevIdx]
                                    },
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Text("◀", color = Color.White, fontSize = 8.sp)
                                }
                                Text(
                                    "Div: ${MidiRhythmState.currentSubdivision.shortLabel}",
                                    color = Color(0xFF80D8FF),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                    modifier = Modifier.clickable { showSubdivisionDialog = true }
                                )
                                androidx.compose.material3.IconButton(
                                    onClick = {
                                        val all = RhythmSubdivision.values()
                                        val curIdx = all.indexOf(MidiRhythmState.currentSubdivision)
                                        val nextIdx = (curIdx + 1) % all.size
                                        MidiRhythmState.currentSubdivision = all[nextIdx]
                                    },
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Text("▶", color = Color.White, fontSize = 8.sp)
                                }
                            }
                        }

                        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                        androidx.compose.foundation.layout.FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(onClick = { showExtMidi = true }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF009688)), modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Text("EXT MIDI", color = Color.White, fontSize = 12.sp)
                            }
                            Button(onClick = { MidiRhythmState.showDrumSetup = true }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF673AB7)), modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Text("DRUM SETUP", color = Color.White, fontSize = 12.sp)
                            }
                            Button(onClick = { 
                                com.example.domain.midi_core.MidiDispatcher.sendSysEx(byteArrayOf(0xF0.toByte(), 0x43, 0x10, 0x4C, 0x00, 0x00, 0x7E, 0x00, 0xF7.toByte()))
                            }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF5722)), modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 8.dp)) {
                                Text("INIT XG", color = Color.White, fontSize = 12.sp)
                            }
                            Button(
                                onClick = {
                                    val nextArranger = !MidiState.isArrangerMode
                                    MidiState.isArrangerMode = nextArranger
                                    if (nextArranger) {
                                        MidiRhythmState.isRecording = false
                                        MidiRhythmState.clearActiveNotes()
                                        com.example.domain.midi.GlobalMidiRouter.overrideRightHandChannel = null
                                        MidiState.ensureSoundFontAudioActive(context)
                                        com.example.domain.models.VoiceEngine.sendAllToDevice()
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = if (MidiState.isArrangerMode) Color.Magenta else Color.DarkGray),
                                modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 8.dp)
                            ) { Text("Arranger", color = Color.White, fontSize = 12.sp) }
                            
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.background(Color.DarkGray, androidx.compose.foundation.shape.RoundedCornerShape(8.dp)).padding(horizontal = 4.dp).height(32.dp)
                            ) {
                                androidx.compose.material3.IconButton(onClick = { MidiState.splitPoint = (MidiState.splitPoint - 1).coerceAtLeast(24) }, modifier = Modifier.size(24.dp)) {
                                    Text("-", color = Color.White, fontSize = 12.sp)
                                }
                                Text("Split: ${MidiState.midiNoteName(MidiState.splitPoint)}", color = Color.White, fontSize = 10.sp)
                                androidx.compose.material3.IconButton(onClick = { MidiState.splitPoint = (MidiState.splitPoint + 1).coerceAtMost(96) }, modifier = Modifier.size(24.dp)) {
                                    Text("+", color = Color.White, fontSize = 12.sp)
                                }
                            }
                            
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.background(Color.DarkGray, androidx.compose.foundation.shape.RoundedCornerShape(8.dp)).padding(horizontal = 4.dp).height(32.dp).width(200.dp)
                            ) {
                                Text("Tempo", color = Color.White, fontSize = 10.sp, modifier = Modifier.padding(end=4.dp))
                                androidx.compose.foundation.layout.Box(modifier = Modifier.clickable { MidiRhythmState.bpm = (MidiRhythmState.bpm - 1f).coerceAtLeast(40f) }.padding(horizontal=4.dp)) {
                                    Text("-", color = Color.White, fontSize = 16.sp)
                                }
                                Slider(
                                    value = MidiRhythmState.bpm,
                                    valueRange = 40f..300f,
                                    onValueChange = { MidiRhythmState.bpm = it },
                                    modifier = Modifier.weight(1f).height(24.dp)
                                )
                                androidx.compose.foundation.layout.Box(modifier = Modifier.clickable { MidiRhythmState.bpm = (MidiRhythmState.bpm + 1f).coerceAtMost(300f) }.padding(horizontal=4.dp)) {
                                    Text("+", color = Color.White, fontSize = 14.sp)
                                }
                                Text("${MidiRhythmState.bpm.toInt()}", color = Color.White, fontSize = 10.sp, modifier = Modifier.padding(start=4.dp))
                            }
                            var showMetronomeConfigDialog by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
                            if (showMetronomeConfigDialog) {
                                com.example.ui.arranger.MetronomeDialog(onDismiss = { showMetronomeConfigDialog = false })
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Button(
                                    onClick = { 
                                        MidiRhythmState.metronomeEnabled = !MidiRhythmState.metronomeEnabled
                                        com.example.domain.metronome.MetronomeConfig.enabled = MidiRhythmState.metronomeEnabled
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = if (MidiRhythmState.metronomeEnabled) Color(0xFFE91E63) else Color.DarkGray),
                                    modifier = Modifier.height(32.dp), contentPadding = PaddingValues(horizontal = 8.dp)
                                ) { Text(if (MidiRhythmState.metronomeEnabled) "Click ON" else "Click OFF", color = Color.White, fontSize = 12.sp) }

                                IconButton(
                                    onClick = { showMetronomeConfigDialog = true },
                                    modifier = Modifier.size(32.dp).padding(start = 2.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Settings,
                                        contentDescription = "Configurar Click",
                                        tint = Color.LightGray,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                        
                        // NEW ROW for Play/Stop and Virtual Keyboard Toggle
                        Row(modifier = Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            Button(
                                onClick = { 
                                    MidiRhythmState.isPlaying = !MidiRhythmState.isPlaying
                                    MidiRhythmState.isPaused = false
                                    if (!MidiRhythmState.isPlaying) { MidiRhythmState.currentTick = 0; MidiRhythmState.uiTick = 0 }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = if (MidiRhythmState.isPlaying) Color.Red else Color.Green),
                                modifier = Modifier.height(36.dp).weight(1f).padding(end = 4.dp)
                            ) { Text(if (MidiRhythmState.isPlaying) "⏹ STOP (Rhythm)" else "▶ PLAY (Rhythm)", fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) }
                            
                            Button(
                                onClick = { showVirtualKeyboardDialog = !showVirtualKeyboardDialog },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF673AB7)),
                                modifier = Modifier.height(36.dp).weight(1f).padding(start = 4.dp)
                            ) { Text("🎹 Teclado Virtual", fontSize = 12.sp) }
                        }
                        
                    }
                    
                    if (MidiState.isArrangerMode) {
                        val r1State = com.example.domain.models.VoiceEngine.channels[com.example.domain.models.VoiceEngine.CH_RIGHT1]
                        val r2State = com.example.domain.models.VoiceEngine.channels[com.example.domain.models.VoiceEngine.CH_RIGHT2]
                        val leftState = com.example.domain.models.VoiceEngine.channels[com.example.domain.models.VoiceEngine.CH_LEFT]
                        val r1Name = r1State.soundFontVoice?.let { "${it.name} (SF2)" } ?: r1State.voiceName
                        val r2Name = r2State.soundFontVoice?.let { "${it.name} (SF2)" } ?: r2State.voiceName
                        val leftName = leftState.soundFontVoice?.let { "${it.name} (SF2)" } ?: leftState.voiceName

                        Surface(
                            color = Color(0xFF1A222D),
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFAB47BC)),
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Surface(
                                            color = if (r1State.isEnabled) Color(0xFF6A1B9A) else Color(0xFF37474F),
                                            shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
                                            modifier = Modifier.clickable {
                                                r1State.isEnabled = !r1State.isEnabled
                                                r1State.sendVoiceConfigToDevice()
                                            }
                                        ) {
                                            Text(
                                                text = "R1: ${r1Name.take(14)}",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                            )
                                        }
                                        Surface(
                                            color = if (r2State.isEnabled) Color(0xFF4527A0) else Color(0xFF37474F),
                                            shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
                                            modifier = Modifier.clickable {
                                                r2State.isEnabled = !r2State.isEnabled
                                                r2State.sendVoiceConfigToDevice()
                                            }
                                        ) {
                                            Text(
                                                text = "R2: ${r2Name.take(14)}",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                            )
                                        }
                                        Surface(
                                            color = if (leftState.isEnabled && MidiState.isLeftSplitEnabled) Color(0xFF00838F) else Color(0xFF37474F),
                                            shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
                                            modifier = Modifier.clickable {
                                                val next = !(leftState.isEnabled && MidiState.isLeftSplitEnabled)
                                                leftState.isEnabled = next
                                                MidiState.isLeftSplitEnabled = next
                                                leftState.sendVoiceConfigToDevice()
                                            }
                                        ) {
                                            Text(
                                                text = if (leftState.isEnabled && MidiState.isLeftSplitEnabled) "L (Split): ${leftName.take(12)}" else "L (Split OFF)",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                            )
                                        }
                                    }
                                    TextButton(
                                        onClick = { showExtMidi = true },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        modifier = Modifier.height(26.dp)
                                    ) {
                                        Text("⚙ Timbres", fontSize = 10.sp, color = Color(0xFF80CBC4), fontWeight = FontWeight.Bold)
                                    }
                                }
                                // Botões rápidos de Variação / Virada no modo Arranger de teste (respeitando Compassos e Fórmula de Compasso de cada seção)
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val testSections = listOf(
                                        com.example.StyleSection.INTRO_A,
                                        com.example.StyleSection.MAIN_A,
                                        com.example.StyleSection.FILL_A,
                                        com.example.StyleSection.MAIN_B,
                                        com.example.StyleSection.FILL_B,
                                        com.example.StyleSection.MAIN_C,
                                        com.example.StyleSection.FILL_C,
                                        com.example.StyleSection.MAIN_D,
                                        com.example.StyleSection.FILL_D,
                                        com.example.StyleSection.ENDING_A
                                    )
                                    testSections.forEach { sec ->
                                        val isCurrent = MidiRhythmState.currentSection == sec
                                        val isFill = sec.name.startsWith("FILL")
                                        val secMeas = MidiRhythmState.sectionMeasures[sec] ?: 2
                                        val secNum = MidiRhythmState.sectionTimeSigNumerator[sec] ?: 4
                                        val secDen = MidiRhythmState.sectionTimeSigDenominator[sec] ?: 4
                                        Surface(
                                            color = when {
                                                isCurrent && isFill -> Color(0xFFFF6D00)
                                                isCurrent -> Color(0xFF1E88E5)
                                                isFill -> Color(0xFF4E342E)
                                                else -> Color(0xFF263238)
                                            },
                                            shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
                                            modifier = Modifier.clickable {
                                                MidiRhythmState.isRecording = false
                                                if (isFill) {
                                                    MidiRhythmState.fillMode = MidiRhythmState.FillMode.YAMAHA_TRANSITION
                                                }
                                                MidiRhythmState.switchSection(sec)
                                                if (!MidiRhythmState.isPlaying) {
                                                    MidiRhythmState.isPlaying = true
                                                    MidiRhythmState.isPaused = false
                                                }
                                            }
                                        ) {
                                            Text(
                                                text = "${sec.name.replace("_", " ")} ($secMeas•$secNum/$secDen)",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        com.example.ui.validation.ChordEducationalPanel(activeNotes = MidiRhythmState.activeArrangerNotes, currentChord = MidiRhythmState.detectedChord, compact = true)
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    // Guia Recolhível Não-Bloqueante de Função das Tracks (CH 9..16)
                    com.example.ui.rhythm.TrackRoleCollapsibleBanner(
                        selectedTrack = MidiRhythmState.tracks.getOrNull(MidiRhythmState.selectedTrackIndex),
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                    // Tracks
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(MidiRhythmState.tracks.size) { index ->
                            val track = MidiRhythmState.tracks[index]
                            val isSelected = index == MidiRhythmState.selectedTrackIndex
                            val roleSpec = remember(track.channel) {
                                com.example.ui.rhythm.TrackRoleAdvisor.getRoleForChannel(track.channel)
                            }
                            
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                                    .border(2.dp, if (isSelected) Color.Yellow else Color.Transparent)
                                    .background(if (isSelected) Color.DarkGray else Color.LightGray)
                                    .clickable { MidiRhythmState.selectTrack(index) }
                                    .padding(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(track.name, fontWeight = FontWeight.Bold, color = if (isSelected) Color.White else Color.Black)
                                    Text(
                                        text = "${roleSpec.roleTitle} (${roleSpec.recommendedRangeLabel.substringBefore(" •")})",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isSelected) Color(0xFF80DEEA) else Color(0xFF37474F)
                                    )
                                }
                                
                                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                                androidx.compose.foundation.layout.FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text("CH${track.channel}", fontSize = 10.sp, color = if(isSelected) Color.LightGray else Color.DarkGray, modifier = Modifier.align(Alignment.CenterVertically))
                                    
                                    var showVoiceDialog by remember { mutableStateOf(false) }
                                    if (showVoiceDialog) {
                                        var voiceTab by remember { mutableStateOf(if (track.soundFontVoice != null) 1 else 0) }
                                        val sfVoices = MidiState.soundFontRepository.availableVoices
                                        val availableCategories = remember(sfVoices.size) {
                                            listOf("Todos") + sfVoices.map { it.category }.distinct().sorted()
                                        }
                                        var selectedCategory by remember { mutableStateOf("Todos") }

                                        androidx.compose.material3.AlertDialog(
                                            onDismissRequest = { showVoiceDialog = false },
                                            title = {
                                                Column {
                                                    Text("Selecionar Instrumento (Canal ${track.channel})")
                                                    Text(
                                                        text = "💡 Recomendado para ${roleSpec.trackCode}: ${roleSpec.typicalInstruments} (Livre — qualquer instrumento permitido)",
                                                        fontSize = 10.sp,
                                                        color = Color(0xFF00ACC1),
                                                        fontWeight = FontWeight.SemiBold
                                                    )
                                                }
                                            },
                                            text = {
                                                Column(modifier = Modifier.fillMaxWidth()) {
                                                    TabRow(selectedTabIndex = voiceTab) {
                                                        Tab(
                                                            selected = voiceTab == 0,
                                                            onClick = { voiceTab = 0 },
                                                            text = { Text("🎹 Yamaha PSR-S750", fontSize = 11.sp) }
                                                        )
                                                        Tab(
                                                            selected = voiceTab == 1,
                                                            onClick = { voiceTab = 1 },
                                                            text = { Text("🎵 SoundFonts (${sfVoices.size})", fontSize = 11.sp) }
                                                        )
                                                    }

                                                    Spacer(modifier = Modifier.height(8.dp))

                                                    if (voiceTab == 0) {
                                                        val previewScope = androidx.compose.runtime.rememberCoroutineScope()
                                                        val defaultYamahaCat = remember(track.channel, track.isDrumTrack) {
                                                            when {
                                                                track.isDrumTrack || track.channel == 9 || track.channel == 10 -> "Bateria (Drum Kits)"
                                                                track.channel == 11 -> "Baixo (Bass)"
                                                                else -> "Todos"
                                                            }
                                                        }
                                                        var yamahaSearchQuery by remember { mutableStateOf("") }
                                                        var selectedYamahaCategory by remember(track.channel, track.isDrumTrack) { mutableStateOf(defaultYamahaCat) }
                                                        val allYamahaVoices = remember(track.channel, track.isDrumTrack) {
                                                            if (track.channel == 9 || track.channel == 10 || track.isDrumTrack) {
                                                                com.example.InstrumentDatabase.drumKits + com.example.InstrumentDatabase.instruments
                                                            } else {
                                                                com.example.InstrumentDatabase.instruments + com.example.InstrumentDatabase.drumKits
                                                            }
                                                        }
                                                        val yamahaCategories = remember {
                                                            listOf("Todos") + com.example.InstrumentDatabase.allCategories
                                                        }

                                                        Column(modifier = Modifier.fillMaxWidth()) {
                                                            OutlinedTextField(
                                                                value = yamahaSearchQuery,
                                                                onValueChange = { yamahaSearchQuery = it },
                                                                placeholder = { Text("🔍 Buscar voz PSR-S750 (Bass, Guitar, Accordion, Kit...)", fontSize = 11.sp) },
                                                                singleLine = true,
                                                                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                                                            )

                                                            val catScroll = rememberScrollState()
                                                            Row(
                                                                modifier = Modifier.fillMaxWidth().horizontalScroll(catScroll).padding(bottom = 6.dp),
                                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                            ) {
                                                                yamahaCategories.forEach { cat ->
                                                                    val count = if (cat == "Todos") {
                                                                        allYamahaVoices.size
                                                                    } else {
                                                                        allYamahaVoices.count { it.category == cat }
                                                                    }
                                                                    FilterChip(
                                                                        selected = selectedYamahaCategory == cat,
                                                                        onClick = { selectedYamahaCategory = cat },
                                                                        label = { Text(if (cat == "Todos") "Todos ($count)" else "$cat ($count)", fontSize = 10.sp) },
                                                                        modifier = Modifier.height(26.dp)
                                                                    )
                                                                }
                                                            }

                                                            val filteredYamaha = remember(allYamahaVoices, selectedYamahaCategory, yamahaSearchQuery) {
                                                                val q = yamahaSearchQuery.trim().lowercase()
                                                                allYamahaVoices.filter { v ->
                                                                    val vCat = v.category
                                                                    val matchesCat = (selectedYamahaCategory == "Todos") || (vCat == selectedYamahaCategory)
                                                                    val matchesQuery = q.isEmpty() ||
                                                                        v.name.lowercase().contains(q) ||
                                                                        vCat.lowercase().contains(q) ||
                                                                        "${v.msb}-${v.lsb}-${v.pc}".contains(q)
                                                                    matchesCat && matchesQuery
                                                                }
                                                            }

                                                            Text(
                                                                "${filteredYamaha.size} vozes PSR-S750 encontradas",
                                                                fontSize = 10.sp,
                                                                color = Color.Gray,
                                                                modifier = Modifier.padding(bottom = 4.dp)
                                                            )

                                                            LazyColumn(modifier = Modifier.height(280.dp)) {
                                                                items(filteredYamaha, key = { "${it.name}_${it.msb}_${it.lsb}_${it.pc}" }) { voice ->
                                                                    val isSelected = track.soundFontVoice == null &&
                                                                        track.bankMsb == voice.msb &&
                                                                        track.bankLsb == voice.lsb &&
                                                                        track.program == voice.pc
                                                                    val vCategory = voice.category
                                                                    Surface(
                                                                        onClick = {
                                                                            track.soundFontVoice = null
                                                                            track.bankMsb = voice.msb
                                                                            track.bankLsb = voice.lsb
                                                                            track.program = voice.pc

                                                                            val isSelectedDrum = voice.msb == 127 || voice.msb == 126 ||
                                                                                com.example.InstrumentDatabase.drumKits.any {
                                                                                    it.msb == voice.msb && it.lsb == voice.lsb && it.pc == voice.pc
                                                                                }
                                                                            if (track.isDrumTrack != isSelectedDrum) {
                                                                                track.isDrumTrack = isSelectedDrum
                                                                                MidiRhythmState.sendXgPartModeForTrack(track.channel - 1, isSelectedDrum)
                                                                            }
                                                                            // Propagate selected Yamaha voice across all sections so switching variations never reverts to Piano!
                                                                            MidiRhythmState.sectionTracks.values.forEach { secTrks ->
                                                                                secTrks.getOrNull(index)?.let { t ->
                                                                                    t.soundFontVoice = null
                                                                                    t.bankMsb = voice.msb
                                                                                    t.bankLsb = voice.lsb
                                                                                    t.program = voice.pc
                                                                                    t.isDrumTrack = isSelectedDrum
                                                                                }
                                                                            }
                                                                            MidiRhythmState.applyTrackVoice(track, force = true)
                                                                            showVoiceDialog = false
                                                                        },
                                                                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                                                        color = if (isSelected) Color(0xFF1B5E20).copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceVariant,
                                                                        shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp)
                                                                    ) {
                                                                        Row(
                                                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                                                                            verticalAlignment = Alignment.CenterVertically,
                                                                            horizontalArrangement = Arrangement.SpaceBetween
                                                                        ) {
                                                                            Column(modifier = Modifier.weight(1f)) {
                                                                                Text(
                                                                                    voice.name,
                                                                                    fontSize = 12.sp,
                                                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                                                                )
                                                                                Text(
                                                                                    "$vCategory  •  MSB ${voice.msb} | LSB ${voice.lsb} | PC ${voice.pc}",
                                                                                    fontSize = 10.sp,
                                                                                    color = Color.Gray
                                                                                )
                                                                            }
                                                                            TextButton(
                                                                                onClick = {
                                                                                    val ch = (track.channel - 1).coerceIn(0, 15)
                                                                                    com.example.domain.midi_core.MidiDispatcher.sendProgramChange(ch, voice.msb, voice.lsb, voice.pc)
                                                                                    val previewNote = when {
                                                                                        voice.msb == 127 || voice.msb == 126 -> 36
                                                                                        track.channel == 11 -> 48
                                                                                        else -> 60
                                                                                    }
                                                                                    com.example.domain.midi_core.MidiDispatcher.sendNoteOn(ch, previewNote, 100)
                                                                                    previewScope.launch {
                                                                                        kotlinx.coroutines.delay(350)
                                                                                        com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, previewNote, 0)
                                                                                    }
                                                                                },
                                                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                                                                modifier = Modifier.height(28.dp)
                                                                            ) {
                                                                                Text("🔊 Ouvir", fontSize = 10.sp)
                                                                            }
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    } else {
                                                        // SoundFonts Tab
                                                        if (sfVoices.isEmpty()) {
                                                            Column(
                                                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                                            ) {
                                                                Text("Nenhum SoundFont indexado ainda.", fontSize = 12.sp, color = Color.Gray)
                                                                Text("Toque abaixo para abrir a pasta do Korg Triton ou importar arquivos .sf2 / .sfz.", fontSize = 11.sp, color = Color.DarkGray)
                                                                Button(
                                                                    onClick = {
                                                                        showVoiceDialog = false
                                                                        showSoundFontHelpDialog = true
                                                                    },
                                                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF512DA8))
                                                                ) {
                                                                    Text("📁 Abrir Pasta / Importar SoundFonts", fontSize = 11.sp)
                                                                }
                                                            }
                                                        } else {
                                                            // SoundFonts Tab with full search & category management
                                                            var sfSearchQuery by remember { mutableStateOf("") }
                                                            var voiceToReclassifyInTrack by remember { mutableStateOf<com.example.domain.soundfont.model.SoundFontVoice?>(null) }

                                                            Column(modifier = Modifier.fillMaxWidth()) {
                                                                // Search bar
                                                                OutlinedTextField(
                                                                    value = sfSearchQuery,
                                                                    onValueChange = { sfSearchQuery = it },
                                                                    placeholder = { Text("🔍 Buscar Triton, Rhodes, kit...", fontSize = 12.sp) },
                                                                    singleLine = true,
                                                                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                                                                )

                                                                // Category chips
                                                                val allCategoriesList = remember(sfVoices.size) {
                                                                    listOf("Todos") + com.example.domain.soundfont.repository.SoundFontCategoryManager.getAllCategories()
                                                                }
                                                                val scrollStateCat = rememberScrollState()
                                                                Row(
                                                                    modifier = Modifier.fillMaxWidth().horizontalScroll(scrollStateCat).padding(bottom = 6.dp),
                                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                                ) {
                                                                    allCategoriesList.forEach { cat ->
                                                                        val count = if (cat == "Todos") sfVoices.size else sfVoices.count { it.category.equals(cat, ignoreCase = true) }
                                                                        FilterChip(
                                                                            selected = selectedCategory == cat,
                                                                            onClick = { selectedCategory = cat },
                                                                            label = { Text(if (count > 0 && cat != "Todos") "$cat ($count)" else cat, fontSize = 10.sp) },
                                                                            modifier = Modifier.height(26.dp)
                                                                        )
                                                                    }
                                                                }

                                                                val filteredSf = sfVoices.filter { sf ->
                                                                    val matchesCat = (selectedCategory == "Todos") || sf.category.equals(selectedCategory, ignoreCase = true)
                                                                    val matchesQuery = if (sfSearchQuery.isBlank()) true else {
                                                                        val q = sfSearchQuery.trim().lowercase()
                                                                        sf.name.lowercase().contains(q) || sf.category.lowercase().contains(q) || sf.filePath.lowercase().contains(q)
                                                                    }
                                                                    matchesCat && matchesQuery
                                                                }

                                                                Text("${filteredSf.size} de ${sfVoices.size} instrumentos", fontSize = 10.sp, color = Color.Gray, modifier = Modifier.padding(bottom = 4.dp))

                                                                LazyColumn(modifier = Modifier.height(280.dp)) {
                                                                    items(filteredSf, key = { it.id }) { sf ->
                                                                        val isLoaded = MidiState.soundFontRepository.isVoiceLoaded(sf)
                                                                        val isSelected = track.soundFontVoice?.id == sf.id
                                                                        Card(
                                                                            onClick = {
                                                                                try {
                                                                                    val catLower = sf.category.lowercase()
                                                                                    val nameLower = sf.name.lowercase()
                                                                                    val isSfDrumOrPerc = sf.bank >= 120 ||
                                                                                        catLower.contains("bateria") || catLower.contains("drum") || catLower.contains("percuss") ||
                                                                                        nameLower.contains("drum") || nameLower.contains("kit") || nameLower.contains("bateria") ||
                                                                                        nameLower.contains("percuss")
                                                                                    track.soundFontVoice = sf
                                                                                    track.reverb = 0
                                                                                    track.chorus = 0
                                                                                    track.dsp = 0
                                                                                    // Automatically disable Round-Robin if a melodic instrument (e.g. Piano) is chosen on Channel 9/10
                                                                                    track.roundRobinEnabled = track.isDrumTrack && isSfDrumOrPerc
                                                                                    // Propagate SoundFont to the same track across all sections so switching variations preserves the voice
                                                                                    MidiRhythmState.sectionTracks.values.forEach { secTrks ->
                                                                                        secTrks.getOrNull(index)?.let { t ->
                                                                                            t.soundFontVoice = sf
                                                                                            t.reverb = 0
                                                                                            t.chorus = 0
                                                                                            t.dsp = 0
                                                                                            t.roundRobinEnabled = t.isDrumTrack && isSfDrumOrPerc
                                                                                        }
                                                                                    }
                                                                                    MidiRhythmState.selectTrack(index, sendMidiVoice = false)
                                                                                    MidiState.ensureSoundFontAudioActive(context)
                                                                                    if (MidiState.soundOutputEngine == com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE) {
                                                                                        MidiState.setSoundOutput(com.example.domain.soundfont.model.SoundOutputEngine.HYBRID_BOTH, context)
                                                                                    }
                                                                                    MidiRhythmState.applyTrackVoice(track, force = true)
                                                                                    val previewNote = if (isSfDrumOrPerc) 36 else 60
                                                                                    MidiState.soundFontSynth.auditionVoice(sf, previewNote)
                                                                                } catch (e: Throwable) {
                                                                                    android.util.Log.e("MidiRhythmCreator", "Error selecting voice", e)
                                                                                } finally {
                                                                                    showVoiceDialog = false
                                                                                }
                                                                            },
                                                                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                                                            colors = CardDefaults.cardColors(
                                                                                containerColor = if (isSelected) Color(0xFFEDE7F6) else MaterialTheme.colorScheme.surfaceVariant
                                                                            )
                                                                        ) {
                                                                            Row(
                                                                                modifier = Modifier.padding(8.dp).fillMaxWidth(),
                                                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                                                verticalAlignment = Alignment.CenterVertically
                                                                            ) {
                                                                                Column(modifier = Modifier.weight(1f)) {
                                                                                    Text(sf.name, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF4A148C))
                                                                                    Text("${sf.category} • ${sf.fileType.name} Stereo • ${sf.fileSizeFormatted}", fontSize = 10.sp, color = Color.Gray)
                                                                                }

                                                                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                                                                    // Audition preview note (isolated channel, no memory pile-up)
                                                                                    IconButton(
                                                                                        onClick = {
                                                                                            val previewNote = if (track.isDrumTrack || sf.category.contains("bateria", ignoreCase = true) || sf.category.contains("drum", ignoreCase = true)) 36 else 60
                                                                                            MidiState.ensureSoundFontAudioActive(context)
                                                                                            MidiState.soundFontSynth.auditionVoice(sf, previewNote)
                                                                                        },
                                                                                        modifier = Modifier.size(28.dp)
                                                                                    ) {
                                                                                        Text("🔊", fontSize = 12.sp)
                                                                                    }

                                                                                    // Reclassify category button
                                                                                    IconButton(
                                                                                        onClick = { voiceToReclassifyInTrack = sf },
                                                                                        modifier = Modifier.size(28.dp)
                                                                                    ) {
                                                                                        Text("🏷️", fontSize = 12.sp)
                                                                                    }

                                                                                    Surface(
                                                                                        color = if (isLoaded) Color(0xFFC8E6C9) else Color(0xFFE0E0E0),
                                                                                        shape = RoundedCornerShape(4.dp)
                                                                                    ) {
                                                                                        Text(
                                                                                            text = if (isLoaded) "⚡ RAM" else "💾 Sob Demanda",
                                                                                            fontSize = 9.sp,
                                                                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                                                                                            color = Color.Black
                                                                                        )
                                                                                    }
                                                                                }
                                                                            }
                                                                        }
                                                                    }
                                                                }

                                                                voiceToReclassifyInTrack?.let { targetSf ->
                                                                    com.example.ui.arranger.ReclassifyCategoryDialog(
                                                                        voice = targetSf,
                                                                        categories = com.example.domain.soundfont.repository.SoundFontCategoryManager.getAllCategories(),
                                                                        onDismiss = { voiceToReclassifyInTrack = null },
                                                                        onCategoryAssigned = { newCat ->
                                                                            com.example.domain.soundfont.repository.SoundFontCategoryManager.assignCategory(context, targetSf, newCat)
                                                                            MidiState.soundFontRepository.updateVoiceCategory(targetSf.id, newCat)
                                                                            voiceToReclassifyInTrack = null
                                                                            android.widget.Toast.makeText(context, "\"${targetSf.name}\" agora é: $newCat", android.widget.Toast.LENGTH_SHORT).show()
                                                                        }
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            },
                                            confirmButton = { Button(onClick = { showVoiceDialog = false }) { Text("Fechar") } }
                                        )
                                    }
                                    val yVoice = remember(track.bankMsb, track.bankLsb, track.program) {
                                        com.example.InstrumentDatabase.instruments.find { it.msb == track.bankMsb && it.lsb == track.bankLsb && it.pc == track.program }
                                            ?: com.example.InstrumentDatabase.drumKits.find { it.msb == track.bankMsb && it.lsb == track.bankLsb && it.pc == track.program }
                                    }
                                    Button(
                                        onClick = { showVoiceDialog = true },
                                        modifier = Modifier.height(28.dp),
                                        contentPadding = PaddingValues(horizontal = 6.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (track.soundFontVoice != null) Color(0xFF6A1B9A) else Color(0xFF00838F)
                                        )
                                    ) {
                                        val label = if (track.soundFontVoice != null) {
                                            "🎵 ${track.soundFontVoice?.name?.take(14)}"
                                        } else {
                                            "🎹 ${yVoice?.name?.take(12) ?: "${track.bankMsb}-${track.bankLsb}-${track.program}"}"
                                        }
                                        Text(label, fontSize = 10.sp, color = Color.White, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    }

                                    Button(onClick = { track.isMuted = !track.isMuted }, colors = ButtonDefaults.buttonColors(containerColor = if (track.isMuted) Color.Red else Color.Gray), modifier = Modifier.height(28.dp).width(36.dp), contentPadding = PaddingValues(0.dp)) { Text("M", fontSize = 10.sp) }
                                    
                                    Button(onClick = { 
                                        track.isDrumTrack = !track.isDrumTrack
                                        track.roundRobinEnabled = track.isDrumTrack
                                        val xgPart = track.channel - 1
                                        MidiState.soundFontSynth.setChannelDrumMode(xgPart, track.isDrumTrack)
                                        MidiState.soundFontSynth.setChannelRoundRobin(xgPart, track.roundRobinEnabled)
                                        MidiRhythmState.sendXgPartModeForTrack(xgPart, track.isDrumTrack)
                                    }, colors = ButtonDefaults.buttonColors(containerColor = if (track.isDrumTrack) Color.Blue else Color.Gray), modifier = Modifier.height(28.dp), contentPadding = PaddingValues(horizontal = 4.dp)) { Text("DRUM", fontSize = 10.sp) }

                                    if (track.isDrumTrack || track.channel in 9..10) {
                                        Button(
                                            onClick = {
                                                track.roundRobinEnabled = !track.roundRobinEnabled
                                                val ch0 = track.channel - 1
                                                if (track.roundRobinEnabled && !track.isDrumTrack) {
                                                    track.isDrumTrack = true
                                                    MidiState.soundFontSynth.setChannelDrumMode(ch0, true)
                                                }
                                                MidiState.soundFontSynth.setChannelRoundRobin(ch0, track.roundRobinEnabled)
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = if (track.roundRobinEnabled) Color(0xFF00C853) else Color(0xFF546E7A)
                                            ),
                                            modifier = Modifier.height(28.dp),
                                            contentPadding = PaddingValues(horizontal = 5.dp)
                                        ) {
                                            Text(
                                                text = if (track.roundRobinEnabled) "RR: ON" else "RR: OFF",
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (track.roundRobinEnabled) Color.Black else Color.White
                                            )
                                        }
                                    }

                                    if (!track.isDrumTrack) {
                                        val isBassTrack = track.channel == 11 || track.name.contains("Bass", true)
                                        val rootLabel = if (isBassTrack) "C (Fixo)" else (track.sourceRoot?.let { com.example.domain.chord.NoteUtils.NOTE_NAMES[it.rootKey % 12] } ?: "C")
                                        Text("Ref: $rootLabel", fontSize = 10.sp, color = if (isSelected) Color.Cyan else Color.DarkGray, modifier = Modifier.align(Alignment.CenterVertically).padding(horizontal = 4.dp))

                                        Button(
                                            onClick = {
                                                val wasSelected = MidiRhythmState.selectedTrackIndex == index
                                                MidiRhythmState.selectTrack(index)
                                                showVirtualKeyboardDialog = if (wasSelected) !showVirtualKeyboardDialog else true
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = if (showVirtualKeyboardDialog && isSelected) Color(0xFFB71C1C)
                                                else if (isBassTrack) Color(0xFFFF8F00) else Color(0xFF5E35B1)
                                            ),
                                            modifier = Modifier.height(28.dp),
                                            contentPadding = PaddingValues(horizontal = 6.dp)
                                        ) {
                                            Text(
                                                text = if (showVirtualKeyboardDialog && isSelected) "✕ FECHAR GUIA"
                                                else if (isBassTrack) "🎹 GUIA BAIXO (TOM C)" else "🎹 GUIA NOTAS",
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (showVirtualKeyboardDialog && isSelected) Color.White
                                                else if (isBassTrack) Color.Black else Color.White
                                            )
                                        }
                                    }

                                    Button(onClick = { 
                                        track.undoLastRecordedNote()
                                    }, colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray), modifier = Modifier.height(28.dp), contentPadding = PaddingValues(horizontal = 4.dp)) { Text("Undo", fontSize = 10.sp) }

                                    Button(onClick = { track.notes = emptyList() }, colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray), modifier = Modifier.height(28.dp), contentPadding = PaddingValues(horizontal = 4.dp)) { Text("Del", fontSize = 10.sp) }
                                    
                                    Button(onClick = {
                                        MidiRhythmState.quantizeTrack(index)
                                    }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFF9800)), modifier = Modifier.height(28.dp), contentPadding = PaddingValues(horizontal = 4.dp)) { Text("Q", fontSize = 10.sp) }
                                    
                                    Button(onClick = {
                                        MidiRhythmState.unquantizeTrack(index)
                                    }, colors = ButtonDefaults.buttonColors(containerColor = Color.Gray), modifier = Modifier.height(28.dp), contentPadding = PaddingValues(horizontal = 4.dp)) { Text("U", fontSize = 10.sp) }

                                    if (!track.isDrumTrack) {
                                        var showStrumDialog by remember { mutableStateOf(false) }
                                        var showSourceChordDialog by remember { mutableStateOf(false) }
                                        var strumStatusMessage by remember { mutableStateOf<String?>(null) }
                                        var cmaj7StatusMessage by remember { mutableStateOf<String?>(null) }
                                        val dialogScope = rememberCoroutineScope()

                                        if (showStrumDialog) {
                                            var selectedStrumTicks by remember { mutableStateOf(40) }
                                            val strumOptions = listOf(
                                                Triple(0, "Off (0ms / Bloco Seco)", "Alinha todas as notas do acorde no mesmo instante (sem atraso)."),
                                                Triple(30, "Curto (~8ms / 30 ticks)", "Palhetada rápida de guitarra funk/pop (+30 ticks por corda)."),
                                                Triple(40, "Padrão OMB (~10ms / 40 ticks)", "Padrão oficial do Stylemaker One Man Band (+40 ticks e -2 vel por corda)."),
                                                Triple(60, "Médio (~16ms / 60 ticks)", "Rasgueado natural de violão acústico (+60 ticks por corda)."),
                                                Triple(105, "Longo (~28ms / 105 ticks)", "Dedilhado/arpejo aberto de balada ou guarânia (+105 ticks por corda).")
                                            )
                                            androidx.compose.material3.AlertDialog(
                                                onDismissRequest = { showStrumDialog = false },
                                                containerColor = Color(0xFF1A222D),
                                                title = {
                                                    Text(
                                                        "🎸 Humanizador de Palhetada (Guitar Strum) — ${track.name}",
                                                        color = Color(0xFFFFB300),
                                                        fontSize = 15.sp,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                },
                                                text = {
                                                    Column(
                                                        modifier = Modifier.verticalScroll(rememberScrollState()),
                                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                                    ) {
                                                        Surface(
                                                            color = Color(0xFF0D141C),
                                                            shape = RoundedCornerShape(8.dp)
                                                        ) {
                                                            Column(modifier = Modifier.padding(10.dp)) {
                                                                Text("💡 O que faz na prática:", color = Color(0xFF00E5FF), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                                Text(
                                                                    "No violão real, as 4 ou 6 cordas não soam no mesmo milissegundo: a palheta passa da corda mais grave para a mais aguda (downstroke) e depois da mais aguda para a mais grave (upstroke). Esta função aplica um atraso progressivo em ticks (1920 PPQN) e reduz -2 de velocity a cada corda em todos os acordes de 3+ notas da faixa.",
                                                                    color = Color(0xFFCFD8DC),
                                                                    fontSize = 11.sp
                                                                )
                                                                Spacer(modifier = Modifier.height(4.dp))
                                                                Text(
                                                                    "🧪 Como testar agora: Escolha 'Médio (~16ms)' ou 'Longo (~28ms)', clique em '🔊 Ouvir Palhetada' para escutar o efeito na hora e depois em 'Aplicar na Track'!",
                                                                    color = Color(0xFF69F0AE),
                                                                    fontSize = 10.sp
                                                                )
                                                            }
                                                        }

                                                        Text(
                                                            "Notas atuais na track: ${track.notes.size} notas",
                                                            color = if (track.notes.isEmpty()) Color(0xFFFF8A80) else Color(0xFF80CBC4),
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.Bold
                                                        )

                                                        strumOptions.forEach { (ticks, label, desc) ->
                                                            val isChosen = selectedStrumTicks == ticks
                                                            Surface(
                                                                color = if (isChosen) Color(0xFFE65100).copy(alpha = 0.28f) else Color(0xFF263238),
                                                                shape = RoundedCornerShape(6.dp),
                                                                modifier = Modifier.fillMaxWidth()
                                                            ) {
                                                                Row(
                                                                    modifier = Modifier
                                                                        .fillMaxWidth()
                                                                        .padding(8.dp),
                                                                    verticalAlignment = Alignment.CenterVertically
                                                                ) {
                                                                    RadioButton(
                                                                        selected = isChosen,
                                                                        onClick = { selectedStrumTicks = ticks }
                                                                    )
                                                                    Column(modifier = Modifier.weight(1f)) {
                                                                        Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                                                        Text(desc, color = Color(0xFFB0BEC5), fontSize = 10.sp)
                                                                    }
                                                                }
                                                            }
                                                        }

                                                        Row(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                        ) {
                                                            Button(
                                                                onClick = {
                                                                    val ch0 = (track.channel - 1).coerceIn(0, 15)
                                                                    val chordNotes = listOf(48, 52, 55, 59) // CMaj7 (C3, E3, G3, B3)
                                                                    val delayMs = when (selectedStrumTicks) {
                                                                        0 -> 0L
                                                                        30 -> 10L
                                                                        40 -> 14L
                                                                        60 -> 22L
                                                                        else -> 36L
                                                                    }
                                                                    dialogScope.launch {
                                                                        chordNotes.forEachIndexed { idx, n ->
                                                                            val vel = (105 - idx * 4).coerceIn(40, 127)
                                                                            com.example.domain.midi_core.MidiDispatcher.sendNoteOn(ch0, n, vel)
                                                                            if (delayMs > 0) kotlinx.coroutines.delay(delayMs)
                                                                        }
                                                                        kotlinx.coroutines.delay(550L)
                                                                        chordNotes.forEach { n ->
                                                                            com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch0, n, 0)
                                                                        }
                                                                    }
                                                                },
                                                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00897B)),
                                                                modifier = Modifier.weight(1f)
                                                            ) {
                                                                Text("🔊 Ouvir Palhetada", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                            }

                                                            if (track.notes.isEmpty()) {
                                                                Button(
                                                                    onClick = {
                                                                        val count = com.example.domain.rhythm.OmbStylemakerToolkit.applyGuitarStrumHumanization(
                                                                            track = track,
                                                                            loopLengthTicks = MidiRhythmState.getTotalTicks(),
                                                                            strumDelayTicks1920 = selectedStrumTicks,
                                                                            generateSampleIfEmpty = true
                                                                        )
                                                                        strumStatusMessage = "Levada de Violão CMaj7 gerada com Strum ($count acordes)!"
                                                                    },
                                                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7B1FA2)),
                                                                    modifier = Modifier.weight(1f)
                                                                ) {
                                                                    Text("🎸 Gerar Violão CMaj7", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                                }
                                                            }
                                                        }

                                                        strumStatusMessage?.let { msg ->
                                                            Text(msg, color = Color(0xFF69F0AE), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                        }
                                                    }
                                                },
                                                confirmButton = {
                                                    Button(
                                                        onClick = {
                                                            MidiRhythmState.selectedTrackIndex = index
                                                            val count = com.example.domain.rhythm.OmbStylemakerToolkit.applyGuitarStrumHumanization(
                                                                track = track,
                                                                loopLengthTicks = MidiRhythmState.getTotalTicks(),
                                                                strumDelayTicks1920 = selectedStrumTicks,
                                                                generateSampleIfEmpty = track.notes.isEmpty()
                                                            )
                                                            strumStatusMessage = "Strum aplicado em $count acordes da faixa ${track.name}!"
                                                            showStrumDialog = false
                                                        },
                                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE65100))
                                                    ) {
                                                        Text(
                                                            if (track.notes.isEmpty()) "Gerar Levada + Aplicar Strum" else "Aplicar Strum na Track",
                                                            fontWeight = FontWeight.Bold
                                                        )
                                                    }
                                                },
                                                dismissButton = {
                                                    TextButton(onClick = { showStrumDialog = false }) {
                                                        Text("Fechar", color = Color.LightGray)
                                                    }
                                                }
                                            )
                                        }

                                        if (showSourceChordDialog) {
                                            val currentSrc = track.sourceRoot ?: com.example.domain.models.Chord(0, com.example.domain.models.ChordType.Major7)
                                            var selectedSrcRoot by remember { mutableStateOf(currentSrc.rootKey % 12) }
                                            var selectedSrcType by remember { mutableStateOf(currentSrc.type) }
                                            var recRoot by remember { mutableStateOf(MidiRhythmState.recordingBaseRootKey % 12) }
                                            var recType by remember { mutableStateOf(MidiRhythmState.recordingBaseChordType) }
                                            val rootNames = com.example.domain.chord.NoteUtils.NOTE_NAMES
                                            val commonTypes = listOf(
                                                com.example.domain.models.ChordType.Major7,
                                                com.example.domain.models.ChordType.Major,
                                                com.example.domain.models.ChordType.Minor7,
                                                com.example.domain.models.ChordType.Minor,
                                                com.example.domain.models.ChordType.Dominant7,
                                                com.example.domain.models.ChordType.Major6,
                                                com.example.domain.models.ChordType.Minor6,
                                                com.example.domain.models.ChordType.Diminished,
                                                com.example.domain.models.ChordType.Sus4
                                            )

                                            androidx.compose.material3.AlertDialog(
                                                onDismissRequest = { showSourceChordDialog = false },
                                                containerColor = Color(0xFF1A222D),
                                                title = {
                                                    Text(
                                                        "🎯 Acorde Matriz CASM (Source Chord) & Normalizador CMaj7 — ${track.name}",
                                                        color = Color(0xFF26A69A),
                                                        fontSize = 14.sp,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                },
                                                text = {
                                                    Column(
                                                        modifier = Modifier.verticalScroll(rememberScrollState()),
                                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                                    ) {
                                                        Surface(
                                                            color = Color(0xFF0D141C),
                                                            shape = RoundedCornerShape(8.dp)
                                                        ) {
                                                            Column(modifier = Modifier.padding(10.dp)) {
                                                                Text("💡 Por que todo estilo profissional usa CMaj7 como Matriz?", color = Color(0xFF00E5FF), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                                Text(
                                                                    "No padrão Yamaha SFF1/SFF2 e One Man Band (Ctab/Ctb2), as faixas do ritmo são gravadas em Dó com Sétima Maior (CMaj7 = Dó, Mi, Sol, Si). Assim, o motor sabe exatamente qual nota é a Tônica (C), a 3ª (E), a 5ª (G) e a 7ª (B) para transpor sem erros para qualquer um dos 34 tipos de acordes quando você toca na mão esquerda!",
                                                                    color = Color(0xFFCFD8DC),
                                                                    fontSize = 11.sp
                                                                )
                                                                Spacer(modifier = Modifier.height(4.dp))
                                                                Text(
                                                                    "🧪 Como usar: Se você gravou um riff em outro tom (ex: Lá menor ou Sol Maior), escolha abaixo em qual acorde você gravou e clique em 'Normalizar Notas Gravadas para CMaj7'!",
                                                                    color = Color(0xFF69F0AE),
                                                                    fontSize = 10.sp
                                                                )
                                                            }
                                                        }

                                                        Text("1. Acorde Matriz da Track no Ctab/Ctb2 (Source Chord):", color = Color(0xFF80CBC4), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .horizontalScroll(rememberScrollState()),
                                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                        ) {
                                                            for (r in 0..11) {
                                                                FilterChip(
                                                                    selected = selectedSrcRoot == r,
                                                                    onClick = {
                                                                        selectedSrcRoot = r
                                                                        track.sourceRoot = com.example.domain.models.Chord(r, selectedSrcType)
                                                                        MidiRhythmState.syncChordToTrackSource(track)
                                                                    },
                                                                    label = { Text(rootNames[r], fontSize = 10.sp) }
                                                                )
                                                            }
                                                        }
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .horizontalScroll(rememberScrollState()),
                                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                        ) {
                                                            commonTypes.forEach { ct ->
                                                                FilterChip(
                                                                    selected = selectedSrcType == ct,
                                                                    onClick = {
                                                                        selectedSrcType = ct
                                                                        track.sourceRoot = com.example.domain.models.Chord(selectedSrcRoot, ct)
                                                                        MidiRhythmState.syncChordToTrackSource(track)
                                                                    },
                                                                    label = { Text(ct.displayName, fontSize = 10.sp) }
                                                                )
                                                            }
                                                        }

                                                        HorizontalDivider(color = Color.DarkGray)

                                                        Text("2. Converter Notas Gravadas em Outro Tom para CMaj7:", color = Color(0xFFFFCC80), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                        Text("Em qual tom você tocou/gravou esta faixa?", color = Color.LightGray, fontSize = 10.sp)
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .horizontalScroll(rememberScrollState()),
                                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                        ) {
                                                            for (r in 0..11) {
                                                                FilterChip(
                                                                    selected = recRoot == r,
                                                                    onClick = {
                                                                        recRoot = r
                                                                        MidiRhythmState.recordingBaseRootKey = r
                                                                    },
                                                                    label = { Text(rootNames[r], fontSize = 10.sp) }
                                                                )
                                                            }
                                                        }
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .horizontalScroll(rememberScrollState()),
                                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                        ) {
                                                            commonTypes.forEach { ct ->
                                                                FilterChip(
                                                                    selected = recType == ct,
                                                                    onClick = {
                                                                        recType = ct
                                                                        MidiRhythmState.recordingBaseChordType = ct
                                                                    },
                                                                    label = { Text(ct.displayName, fontSize = 10.sp) }
                                                                )
                                                            }
                                                        }

                                                        Button(
                                                            onClick = {
                                                                val changed = com.example.domain.rhythm.OmbStylemakerToolkit.normalizeTrackToCMaj7(
                                                                    track = track,
                                                                    recordedRootKey = recRoot,
                                                                    recordedChordType = recType,
                                                                    loopLengthTicks = MidiRhythmState.getTotalTicks()
                                                                )
                                                                selectedSrcRoot = 0
                                                                selectedSrcType = com.example.domain.models.ChordType.Major7
                                                                cmaj7StatusMessage = if (track.notes.isEmpty()) {
                                                                    "Matriz definida para CMaj7 (grave notas na faixa ou gere um bloco OMB para converter)."
                                                                } else {
                                                                    "Sucesso! $changed de ${track.notes.size} notas convertidas de ${rootNames[recRoot]} ${recType.displayName} para CMaj7!"
                                                                }
                                                                val ch0 = (track.channel - 1).coerceIn(0, 15)
                                                                dialogScope.launch {
                                                                    val previewNotes = listOf(48, 52, 55, 59)
                                                                    previewNotes.forEach { n -> com.example.domain.midi_core.MidiDispatcher.sendNoteOn(ch0, n, 95) }
                                                                    kotlinx.coroutines.delay(450L)
                                                                    previewNotes.forEach { n -> com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch0, n, 0) }
                                                                }
                                                            },
                                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00897B)),
                                                            modifier = Modifier.fillMaxWidth()
                                                        ) {
                                                            Text("🎯 Normalizar Notas Gravadas para CMaj7 Agora", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                        }

                                                        cmaj7StatusMessage?.let { msg ->
                                                            Text(msg, color = Color(0xFF69F0AE), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                        }
                                                    }
                                                },
                                                confirmButton = {
                                                    Button(
                                                        onClick = {
                                                            track.sourceRoot = com.example.domain.models.Chord(selectedSrcRoot, selectedSrcType)
                                                            MidiRhythmState.syncChordToTrackSource(track)
                                                            showSourceChordDialog = false
                                                        },
                                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00897B))
                                                    ) {
                                                        Text("Salvar Matriz (${rootNames[selectedSrcRoot]} ${selectedSrcType.displayName})", fontWeight = FontWeight.Bold)
                                                    }
                                                },
                                                dismissButton = {
                                                    TextButton(onClick = { showSourceChordDialog = false }) {
                                                        Text("Fechar", color = Color.LightGray)
                                                    }
                                                }
                                            )
                                        }

                                        Button(
                                            onClick = {
                                                MidiRhythmState.selectedTrackIndex = index
                                                showStrumDialog = true
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE65100)),
                                            modifier = Modifier.height(28.dp),
                                            contentPadding = PaddingValues(horizontal = 5.dp)
                                        ) { Text("🎸Strum", fontSize = 9.sp, fontWeight = FontWeight.Bold) }

                                        val srcChordLabel = track.sourceRoot?.let {
                                            "${com.example.domain.chord.NoteUtils.NOTE_NAMES[it.rootKey % 12]}${it.type.displayName}"
                                        } ?: "CMaj7"
                                        Button(
                                            onClick = {
                                                MidiRhythmState.selectedTrackIndex = index
                                                showSourceChordDialog = true
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00897B)),
                                            modifier = Modifier.height(28.dp),
                                            contentPadding = PaddingValues(horizontal = 5.dp)
                                        ) { Text("🎯$srcChordLabel", fontSize = 9.sp, fontWeight = FontWeight.Bold) }

                                        if (track.channel in 12..16) {
                                            val isMelodyNtt = (track.ntt == 1 || track.ntt >= 4)
                                            Button(
                                                onClick = {
                                                    track.ntt = if (isMelodyNtt) 2 else 1
                                                },
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = if (isMelodyNtt) Color(0xFF1E88E5) else Color(0xFF6D4C41)
                                                ),
                                                modifier = Modifier.height(28.dp),
                                                contentPadding = PaddingValues(horizontal = 5.dp)
                                            ) {
                                                Text(
                                                    if (isMelodyNtt) "🎵NTT:Melodia" else "🎹NTT:Acorde",
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color.White
                                                )
                                            }
                                        }
                                    }
                                    
                                    var showCopyDialog by remember { mutableStateOf(false) }
                                    if (showCopyDialog) {
                                        var selectedSection by remember { mutableStateOf(MidiRhythmState.currentSection) }
                                        var targetTrackIdx by remember { mutableStateOf(index) }
                                        androidx.compose.material3.AlertDialog(
                                            onDismissRequest = { showCopyDialog = false },
                                            title = { Text("Copy ${track.name}") },
                                            text = {
                                                Column {
                                                    Text("To Section:")
                                                    var secMenu by remember { mutableStateOf(false) }
                                                    Box {
                                                        Button(onClick = { secMenu = true }) { Text(selectedSection.name) }
                                                        DropdownMenu(expanded = secMenu, onDismissRequest = { secMenu = false }) {
                                                            com.example.StyleSection.values().forEach { sec ->
                                                                DropdownMenuItem(text = { Text(sec.name) }, onClick = { selectedSection = sec; secMenu = false })
                                                            }
                                                        }
                                                    }
                                                    Spacer(modifier = Modifier.height(16.dp))
                                                    Text("To Track:")
                                                    var trkMenu by remember { mutableStateOf(false) }
                                                    Box {
                                                        val targetTracks = MidiRhythmState.sectionTracks[selectedSection] ?: emptyList()
                                                        val trkName = targetTracks.getOrNull(targetTrackIdx)?.name ?: "Track ${targetTrackIdx+1}"
                                                        Button(onClick = { trkMenu = true }) { Text(trkName) }
                                                        DropdownMenu(expanded = trkMenu, onDismissRequest = { trkMenu = false }) {
                                                            targetTracks.forEachIndexed { i, t ->
                                                                DropdownMenuItem(text = { Text(t.name) }, onClick = { targetTrackIdx = i; trkMenu = false })
                                                            }
                                                        }
                                                    }
                                                }
                                            },
                                            confirmButton = {
                                                Button(onClick = {
                                                    val targetTracks = MidiRhythmState.sectionTracks[selectedSection]
                                                    if (targetTracks != null) {
                                                        val targetTrack = targetTracks.getOrNull(targetTrackIdx)
                                                        if (targetTrack != null) {
                                                            targetTrack.notes = track.notes.map { it.copy() }
                                                            targetTrack.ccEvents = track.ccEvents.map { it.copy() }
                                                        }
                                                    }
                                                    showCopyDialog = false
                                                }) { Text("Copy") }
                                            },
                                            dismissButton = {
                                                Button(onClick = { showCopyDialog = false }) { Text("Cancel") }
                                            }
                                        )
                                    }
                                    Button(onClick = { showCopyDialog = true }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2196F3)), modifier = Modifier.height(28.dp), contentPadding = PaddingValues(horizontal = 4.dp)) { Text("Copy", fontSize = 10.sp) }
                                }
                                
                                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                                androidx.compose.foundation.layout.FlowRow(
                                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    val sliderColors = SliderDefaults.colors(
                                        thumbColor = if (isSelected) Color.Cyan else Color.Blue,
                                        activeTrackColor = if (isSelected) Color.Cyan else Color.Blue,
                                        inactiveTrackColor = if (isSelected) Color.Gray else Color.LightGray
                                    )
                                    val textColor = if (isSelected) Color.White else Color.Black
                                    
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.width(60.dp)) {
                                        Text("Vol", fontSize = 8.sp, color = textColor, modifier = Modifier.width(20.dp))
                                        Slider(value = track.volume.toFloat(), valueRange = 0f..127f, onValueChange = { track.volume = it.toInt(); com.example.domain.midi_core.MidiDispatcher.sendControlChange(track.channel - 1, 7, track.volume) }, colors = sliderColors, modifier = Modifier.height(24.dp).weight(1f))
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.width(60.dp)) {
                                        Text("Pan", fontSize = 8.sp, color = textColor, modifier = Modifier.width(20.dp))
                                        Slider(value = track.pan.toFloat(), valueRange = 0f..127f, onValueChange = { track.pan = it.toInt(); com.example.domain.midi_core.MidiDispatcher.sendControlChange(track.channel - 1, 10, track.pan) }, colors = sliderColors, modifier = Modifier.height(24.dp).weight(1f))
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.width(60.dp)) {
                                        Text("Rev", fontSize = 8.sp, color = textColor, modifier = Modifier.width(20.dp))
                                        Slider(value = track.reverb.toFloat(), valueRange = 0f..127f, onValueChange = { track.reverb = it.toInt(); com.example.domain.midi_core.MidiDispatcher.sendControlChange(track.channel - 1, 91, track.reverb) }, colors = sliderColors, modifier = Modifier.height(24.dp).weight(1f))
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.width(60.dp)) {
                                        Text("Cho", fontSize = 8.sp, color = textColor, modifier = Modifier.width(20.dp))
                                        Slider(value = track.chorus.toFloat(), valueRange = 0f..127f, onValueChange = { track.chorus = it.toInt(); com.example.domain.midi_core.MidiDispatcher.sendControlChange(track.channel - 1, 93, track.chorus) }, colors = sliderColors, modifier = Modifier.height(24.dp).weight(1f))
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.width(60.dp)) {
                                        Text("DSP", fontSize = 8.sp, color = textColor, modifier = Modifier.width(20.dp))
                                        Slider(value = track.dsp.toFloat(), valueRange = 0f..127f, onValueChange = { track.dsp = it.toInt(); com.example.domain.midi_core.MidiDispatcher.sendControlChange(track.channel - 1, 94, track.dsp) }, colors = sliderColors, modifier = Modifier.height(24.dp).weight(1f))
                                    }
                                }
                                
                                Spacer(modifier = Modifier.height(8.dp))
                                
                                // Timeline Canvas
                                    Canvas(modifier = Modifier.fillMaxWidth().height(40.dp).background(Color.White).clip(androidx.compose.ui.graphics.RectangleShape)) {
                                        val w = size.width
                                        val h = size.height
                                        val measWidth = w / MidiRhythmState.measures
                                        for (i in 0..MidiRhythmState.measures) {
                                            drawLine(Color.DarkGray, start = androidx.compose.ui.geometry.Offset(i * measWidth, 0f), end = androidx.compose.ui.geometry.Offset(i * measWidth, h), strokeWidth = 2f)
                                        }
                                        val beatsPerMeas = MidiRhythmState.timeSigNumerator
                                        val beatWidth = measWidth / beatsPerMeas
                                        for (m in 0 until MidiRhythmState.measures) {
                                            for (b in 1 until beatsPerMeas) {
                                                val x = (m * measWidth) + (b * beatWidth)
                                                drawLine(Color(0xFF333333), start = androidx.compose.ui.geometry.Offset(x, 0f), end = androidx.compose.ui.geometry.Offset(x, h), strokeWidth = 1f)
                                            }
                                        }
                                        if (MidiRhythmState.currentSubdivision != RhythmSubdivision.OFF) {
                                            val subTicks = MidiRhythmState.currentSubdivision.stepTicks
                                            val numSteps = totalTicks / subTicks
                                            if (numSteps in 2..128) {
                                                val stepW = w / (totalTicks.toFloat() / subTicks.toFloat())
                                                for (s in 1 until numSteps) {
                                                    val sx = s * stepW
                                                    drawLine(Color(0xFFB0BEC5), start = androidx.compose.ui.geometry.Offset(sx, 0f), end = androidx.compose.ui.geometry.Offset(sx, h), strokeWidth = 0.8f)
                                                }
                                            }
                                        }
                                        val trackNotes = track.notes
                                        for (i in trackNotes.indices) {
                                            val note = trackNotes[i]
                                            val nx = (note.tick.toFloat() / totalTicks.toFloat()) * w
                                            val nw = kotlin.math.max(2f, (note.durationTicks.toFloat() / totalTicks.toFloat()) * w)
                                            drawRect(Color(0xFF03A9F4), topLeft = androidx.compose.ui.geometry.Offset(nx, 4f), size = androidx.compose.ui.geometry.Size(nw, h - 8f))
                                        }
                                        val px = (MidiRhythmState.uiTick.toFloat() / totalTicks.toFloat()).coerceIn(0f, 1f) * w
                                        drawLine(Color.Red, start = androidx.compose.ui.geometry.Offset(px, 0f), end = androidx.compose.ui.geometry.Offset(px, h), strokeWidth = 2f)
                                    }
                                }
                            }
                        }
                    }
                    
                                    }

                Box(
                    modifier = Modifier
                        .offset { androidx.compose.ui.unit.IntOffset(kbdOffsetX.toInt(), kbdOffsetY.toInt()) }
                ) {
                        if (showVirtualKeyboardDialog) {
                            androidx.activity.compose.BackHandler {
                                showVirtualKeyboardDialog = false
                            }
                            val selectedTrk = MidiRhythmState.tracks.getOrNull(MidiRhythmState.selectedTrackIndex)
                            androidx.compose.material3.Card(
                                modifier = Modifier.fillMaxWidth().padding(4.dp),
                                elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 6.dp),
                                colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = Color(0xFF212121))
                            ) {
                                Column(modifier = Modifier.fillMaxWidth().padding(6.dp)) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .pointerInput(Unit) {
                                                detectDragGestures { change, dragAmount ->
                                                    change.consume()
                                                    kbdOffsetX += dragAmount.x
                                                    kbdOffsetY += dragAmount.y
                                                }
                                            },
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            "🎹 Teclado Virtual & Guia (Arraste aqui)",
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Button(
                                                onClick = {
                                                    if (!MidiRhythmState.isRecording) {
                                                        MidiState.isArrangerMode = false
                                                        com.example.domain.midi.GlobalMidiRouter.releaseAllLiveNotesAndSustain()
                                                        MidiRhythmState.syncChordToTrackSource(selectedTrk)
                                                        if (selectedTrk != null) {
                                                            val recCh = (selectedTrk.channel - 1).coerceIn(0, 15)
                                                            com.example.domain.midi.GlobalMidiRouter.overrideRightHandChannel = recCh
                                                            MidiRhythmState.applyTrackVoice(selectedTrk, force = true)
                                                            com.example.domain.midi_core.MidiDispatcher.sendControlChange(recCh, 64, 0)
                                                            com.example.domain.midi_core.MidiDispatcher.sendControlChange(recCh, 66, 0)
                                                        }
                                                        MidiRhythmState.isRecording = true
                                                        if (!MidiRhythmState.isPlaying) {
                                                            MidiRhythmState.isPlaying = true
                                                            MidiRhythmState.isPaused = false
                                                        }
                                                    } else {
                                                        MidiRhythmState.isRecording = false
                                                        com.example.domain.midi.GlobalMidiRouter.releaseCreatorMonitoredNotes()
                                                        MidiRhythmState.clearActiveNotes()
                                                    }
                                                },
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = if (MidiRhythmState.isRecording) Color.Red else Color(0xFF424242)
                                                ),
                                                modifier = Modifier.height(26.dp),
                                                contentPadding = PaddingValues(horizontal = 6.dp)
                                            ) {
                                                Text(if (MidiRhythmState.isRecording) "● REC" else "REC", fontSize = 10.sp, color = Color.White, maxLines = 1, softWrap = false)
                                            }
                                            Button(
                                                onClick = {
                                                    if (MidiRhythmState.isPlaying) {
                                                        MidiRhythmState.isPlaying = false
                                                        MidiRhythmState.isRecording = false
                                                        com.example.domain.midi.GlobalMidiRouter.releaseCreatorMonitoredNotes()
                                                        MidiRhythmState.clearActiveNotes()
                                                    } else {
                                                        MidiState.isArrangerMode = false
                                                        MidiRhythmState.syncChordToTrackSource(selectedTrk)
                                                        MidiRhythmState.isPlaying = true
                                                        MidiRhythmState.isPaused = false
                                                    }
                                                },
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = if (MidiRhythmState.isPlaying) Color(0xFFE65100) else Color(0xFF2E7D32)
                                                ),
                                                modifier = Modifier.height(26.dp),
                                                contentPadding = PaddingValues(horizontal = 6.dp)
                                            ) {
                                                Text(if (MidiRhythmState.isPlaying) "■ STOP" else "▶ PLAY", fontSize = 10.sp, color = Color.White, maxLines = 1, softWrap = false)
                                            }
                                            Button(
                                                onClick = { showVirtualKeyboardDialog = false },
                                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB71C1C)),
                                                modifier = Modifier.height(26.dp),
                                                contentPadding = PaddingValues(horizontal = 8.dp)
                                            ) {
                                                Text("✕ Fechar", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, softWrap = false)
                                            }
                                        }
                                    }
                                    
                                    com.example.ui.arranger.VirtualKeyboard(
                                        track = selectedTrk,
                                        onConfigChange = { rKey, cType ->
                                            selectedTrk?.sourceRoot = com.example.domain.models.Chord(rKey, cType)
                                            MidiRhythmState.syncChordToTrackSource(selectedTrk)
                                        },
                                        onNotePress = { note ->
                                            if (selectedTrk != null) {
                                                val ch = selectedTrk.channel - 1
                                                val isBass = selectedTrk.channel == 11 || selectedTrk.name.contains("Bass", true)
                                                val rawPitch = note + 48
                                                val midiPitch = if (isBass && com.example.MidiRhythmState.autoCorrectRootC && !selectedTrk.isDrumTrack) {
                                                    com.example.MidiRhythmState.snapToRootC(rawPitch)
                                                } else {
                                                    rawPitch
                                                }
                                                val (status, ref) = com.example.MidiRhythmState.evaluateNoteAgainstTrack(midiPitch, selectedTrk)
                                                com.example.MidiRhythmState.lastEvaluatedNote = midiPitch
                                                com.example.MidiRhythmState.lastEvaluatedStatus = status
                                                com.example.MidiRhythmState.lastEvaluatedNoteName = com.example.domain.chord.NoteUtils.NOTE_NAMES[midiPitch % 12] + (midiPitch / 12 - 1)
                                                com.example.MidiRhythmState.lastEvaluatedReference = ref

                                                val now = System.nanoTime()
                                                com.example.domain.midi_core.MidiDispatcher.sendNoteOn(ch, midiPitch, 100, now)
                                                if (com.example.MidiRhythmState.isRecording) {
                                                    val statusByte = 0x90 or (ch and 0x0F)
                                                    com.example.MidiRhythmState.processIncomingMidi(statusByte, midiPitch, 100, now)
                                                }
                                            }
                                        },
                                        onNoteRelease = { note ->
                                            if (selectedTrk != null) {
                                                val ch = selectedTrk.channel - 1
                                                val isBass = selectedTrk.channel == 11 || selectedTrk.name.contains("Bass", true)
                                                val rawPitch = note + 48
                                                val midiPitch = if (isBass && com.example.MidiRhythmState.autoCorrectRootC && !selectedTrk.isDrumTrack) {
                                                    com.example.MidiRhythmState.snapToRootC(rawPitch)
                                                } else {
                                                    rawPitch
                                                }
                                                val offNow = System.nanoTime()
                                                com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, midiPitch, 0, offNow)
                                                if (com.example.MidiRhythmState.isRecording) {
                                                    val offStatus = 0x80 or (ch and 0x0F)
                                                    com.example.MidiRhythmState.processIncomingMidi(offStatus, midiPitch, 0, offNow)
                                                }
                                            }
                                        }
                                    )
                                }
                            }
                        }

                }
            } // Closes outer Box
        } // Closes Surface
}

@Composable
fun RhythmSubdivisionDialog(
    currentSubdivision: RhythmSubdivision,
    onSubdivisionSelected: (RhythmSubdivision) -> Unit,
    onQuantizeCurrentTrack: () -> Unit,
    onUnquantizeCurrentTrack: () -> Unit,
    onDismiss: () -> Unit
) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        androidx.compose.material3.Surface(
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp,
            modifier = Modifier.fillMaxWidth().padding(8.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    "Subdivisões & Grade Rítmica",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    "Resoluções otimizadas para Forró, Piseiro, Galope, Baião e todos os estilos:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp)
                )

                Spacer(modifier = Modifier.height(8.dp))

                LazyColumn(modifier = Modifier.heightIn(max = 330.dp)) {
                    items(RhythmSubdivision.values()) { sub ->
                        val isSelected = currentSubdivision == sub
                        Card(
                            onClick = {
                                onSubdivisionSelected(sub)
                            },
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                            ),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(10.dp)
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = { onSubdivisionSelected(sub) }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text(
                                        sub.displayName,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        sub.description,
                                        fontSize = 10.sp,
                                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            onUnquantizeCurrentTrack()
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Text("Desfazer Quant.", fontSize = 11.sp)
                    }

                    Button(
                        onClick = {
                            onQuantizeCurrentTrack()
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        Text("Quantizar Pista", fontSize = 11.sp)
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("Fechar")
                }
            }
        }
    }
}
