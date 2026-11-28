package com.example.ui.arranger

import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.MidiState
import com.example.domain.audio.NativeAudioBridge
import com.example.domain.soundfont.model.SoundFontType
import com.example.domain.soundfont.model.SoundFontVoice
import com.example.domain.soundfont.synth.ChannelSynthConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

data class NordZoneInspection(
    val index: Int,
    val keyLow: Int,
    val keyHigh: Int,
    val rootKey: Int,
    val fineTuneCents: Int,
    val gainDb: Float,
    val pitchTrack: Boolean,
    val strokeId: Int,
    val frames: Int,
    val sampleRate: Int,
    val channels: Int,
    val hasLoop: Boolean,
    val loopStart: Int,
    val loopEnd: Int
)

data class NordFileInspection(
    val valid: Boolean = false,
    val format: String = "",
    val outerMagic: String = "",
    val innerMagic: String = "",
    val version: Int = 0,
    val instrumentName: String = "",
    val category: String = "",
    val sampleRate: Int = 35002,
    val channels: Int = 2,
    val strokeCount: Int = 0,
    val zoneCount: Int = 0,
    val totalFrames: Long = 0L,
    val hasLoop: Boolean = false,
    val attackSec: Float = 0.002f,
    val decaySec: Float = 1.2f,
    val sustainLevel: Float = 0.9f,
    val releaseSec: Float = 0.45f,
    val cutoffHz: Float = 18500f,
    val zones: List<NordZoneInspection> = emptyList(),
    val error: String = ""
)

fun parseNordInspectionJson(jsonStr: String): NordFileInspection {
    if (jsonStr.isBlank()) return NordFileInspection(valid = false, error = "JSON vazio")

    fun extractString(src: String, key: String, def: String = ""): String {
        val m = Regex("\"$key\"\\s*:\\s*\"([^\"]*)\"").find(src)
        return m?.groupValues?.getOrNull(1) ?: def
    }

    fun extractBoolean(src: String, key: String, def: Boolean = false): Boolean {
        val m = Regex("\"$key\"\\s*:\\s*(true|false)").find(src)
        return m?.groupValues?.getOrNull(1)?.toBooleanStrictOrNull() ?: def
    }

    fun extractInt(src: String, key: String, def: Int = 0): Int {
        val m = Regex("\"$key\"\\s*:\\s*(-?\\d+)").find(src)
        return m?.groupValues?.getOrNull(1)?.toIntOrNull() ?: def
    }

    fun extractLong(src: String, key: String, def: Long = 0L): Long {
        val m = Regex("\"$key\"\\s*:\\s*(-?\\d+)").find(src)
        return m?.groupValues?.getOrNull(1)?.toLongOrNull() ?: def
    }

    fun extractFloat(src: String, key: String, def: Float = 0f): Float {
        val m = Regex("\"$key\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)").find(src)
        return m?.groupValues?.getOrNull(1)?.toFloatOrNull() ?: def
    }

    val valid = extractBoolean(jsonStr, "valid", false)
    if (!valid) {
        return NordFileInspection(
            valid = false,
            error = extractString(jsonStr, "error", "Formato Nord inválido")
        )
    }

    val zones = mutableListOf<NordZoneInspection>()
    val zonesIdx = jsonStr.indexOf("\"zones\"")
    if (zonesIdx >= 0) {
        val arrStart = jsonStr.indexOf('[', zonesIdx)
        val arrEnd = jsonStr.lastIndexOf(']')
        if (arrStart in 0 until arrEnd) {
            val arrBody = jsonStr.substring(arrStart + 1, arrEnd)
            val objRegex = Regex("\\{([^}]*)\\}")
            for (match in objRegex.findAll(arrBody)) {
                val zStr = match.groupValues[1]
                zones.add(
                    NordZoneInspection(
                        index = extractInt(zStr, "index", zones.size),
                        keyLow = extractInt(zStr, "keyLow", 0),
                        keyHigh = extractInt(zStr, "keyHigh", 127),
                        rootKey = extractInt(zStr, "rootKey", 60),
                        fineTuneCents = extractInt(zStr, "fineTuneCents", 0),
                        gainDb = extractFloat(zStr, "gainDb", 0f),
                        pitchTrack = extractBoolean(zStr, "pitchTrack", true),
                        strokeId = extractInt(zStr, "strokeId", 0),
                        frames = extractInt(zStr, "frames", 0),
                        sampleRate = extractInt(zStr, "sampleRate", 35002),
                        channels = extractInt(zStr, "channels", 2),
                        hasLoop = extractBoolean(zStr, "hasLoop", false),
                        loopStart = extractInt(zStr, "loopStart", 0),
                        loopEnd = extractInt(zStr, "loopEnd", 0)
                    )
                )
            }
        }
    }

    return NordFileInspection(
        valid = true,
        format = extractString(jsonStr, "format", "NSMP"),
        outerMagic = extractString(jsonStr, "outerMagic", "CBIN"),
        innerMagic = extractString(jsonStr, "innerMagic", "NSMP"),
        version = extractInt(jsonStr, "version", 4),
        instrumentName = extractString(jsonStr, "instrumentName", "Nord Stage Patch"),
        category = extractString(jsonStr, "category", "Nord Stage"),
        sampleRate = extractInt(jsonStr, "sampleRate", 35002),
        channels = extractInt(jsonStr, "channels", 2),
        strokeCount = extractInt(jsonStr, "strokeCount", 0),
        zoneCount = extractInt(jsonStr, "zoneCount", zones.size),
        totalFrames = extractLong(jsonStr, "totalFrames", 0L),
        hasLoop = extractBoolean(jsonStr, "hasLoop", false),
        attackSec = extractFloat(jsonStr, "attackSec", 0.002f),
        decaySec = extractFloat(jsonStr, "decaySec", 1.2f),
        sustainLevel = extractFloat(jsonStr, "sustainLevel", 0.9f),
        releaseSec = extractFloat(jsonStr, "releaseSec", 0.45f),
        cutoffHz = extractFloat(jsonStr, "cutoffHz", 18500f),
        zones = zones
    )
}

fun midiNoteName(note: Int): String {
    val names = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    val n = note.coerceIn(0, 127)
    val oct = (n / 12) - 1
    return "${names[n % 12]}$oct"
}

private val NordCrimson = Color(0xFFC61A27)
private val NordDarkCrimson = Color(0xFF5A0A12)
private val NordPanelBg = Color(0xFF1A0A0D)
private val NordSectionBg = Color(0xFF14171D)
private val NordAccentRed = Color(0xFFFF3B4E)
private val NordLedAmber = Color(0xFFFFB74D)
private val NordOledCyan = Color(0xFF4DD0E1)

@Composable
fun NordStageReaderPanel(
    selectedChannel: Int,
    currentSlotTitle: String = "",
    activeVoice: SoundFontVoice? = null,
    config: ChannelSynthConfig = ChannelSynthConfig(),
    onApplyConfig: (ChannelSynthConfig) -> Unit = {},
    onAssignVoiceToChannel: (SoundFontVoice) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var activeTab by remember { mutableIntStateOf(0) } // 0=Leitor, 1=Piano, 2=Synth, 3=Organ, 4=Efeitos Originais, 5=Global & 920 Params
    var nordLoadTarget by remember { mutableIntStateOf(0) }
    var loadedNordName by remember(activeVoice) {
        mutableStateOf(activeVoice?.takeIf { it.fileType == SoundFontType.NORD }?.name)
    }
    var nordInspection by remember { mutableStateOf<NordFileInspection?>(null) }

    LaunchedEffect(activeVoice?.filePath) {
        val path = activeVoice?.filePath
        if (!path.isNullOrBlank() && activeVoice.fileType == SoundFontType.NORD) {
            withContext(Dispatchers.IO) {
                val json = NativeAudioBridge.inspectNordFile(path)
                val parsed = parseNordInspectionJson(json)
                if (parsed.valid) {
                    nordInspection = parsed
                }
            }
        }
    }

    var programNameInput by remember(loadedNordName, nordInspection) {
        mutableStateOf(
            nordInspection?.takeIf { it.valid }?.instrumentName
                ?: loadedNordName?.substringBeforeLast('.')
                ?: "Custom Stage 4"
        )
    }
    var categoryInput by remember { mutableStateOf("Grand") }

    val nordFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            coroutineScope.launch {
                val result = withContext(Dispatchers.IO) {
                    try {
                        var displayName = "Nord_Stage_Patch.nsmp4"
                        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0 && cursor.moveToFirst()) {
                                displayName = cursor.getString(idx) ?: displayName
                            }
                        }
                        val nordDir = File(context.filesDir, "nord_library").apply { mkdirs() }
                        val destFile = File(nordDir, displayName)
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(destFile).use { output ->
                                input.copyTo(output)
                            }
                        }
                        val ok = when (nordLoadTarget) {
                            1 -> NativeAudioBridge.loadNordPiano(0, destFile.absolutePath)
                            2 -> NativeAudioBridge.loadNordPiano(1, destFile.absolutePath)
                            3 -> NativeAudioBridge.loadNordSample(0, destFile.absolutePath)
                            4 -> NativeAudioBridge.loadNordSample(1, destFile.absolutePath)
                            5 -> NativeAudioBridge.loadNordSample(2, destFile.absolutePath)
                            else -> NativeAudioBridge.loadNordFileToChannel(selectedChannel, destFile.absolutePath)
                        }
                        val inspected = parseNordInspectionJson(NativeAudioBridge.inspectNordFile(destFile.absolutePath))
                        MidiState.soundFontRepository.registerSoundFont(destFile)
                        val registeredVoice = MidiState.soundFontRepository.availableVoices.firstOrNull {
                            it.filePath == destFile.absolutePath
                        } ?: SoundFontVoice(
                            id = "${destFile.absolutePath}#0#0",
                            name = inspected.takeIf { it.valid }?.instrumentName ?: destFile.nameWithoutExtension,
                            category = inspected.takeIf { it.valid }?.category ?: "Nord Stage",
                            filePath = destFile.absolutePath,
                            fileType = SoundFontType.NORD,
                            fileSizeFormatted = String.format(Locale.US, "%.2f MB", destFile.length() / (1024f * 1024f))
                        )
                        Triple(ok, inspected, registeredVoice)
                    } catch (e: Throwable) {
                        Triple(false, NordFileInspection(valid = false, error = e.message ?: "Erro"), null)
                    }
                }
                val (ok, inspected, voice) = result
                nordInspection = inspected
                if (voice != null) {
                    loadedNordName = voice.name
                    onAssignVoiceToChannel(voice)
                }
                Toast.makeText(
                    context,
                    if (ok || inspected.valid) "Nord Stage 4 carregado: ${inspected.instrumentName.ifBlank { loadedNordName ?: "" }}"
                    else "Arquivo Nord inspecionado",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    val onOpenNordFilePicker: () -> Unit = {
        nordFileLauncher.launch(arrayOf("*/*"))
    }

    val onSaveNordProgram: (String, String) -> Unit = { pName, cat ->
        coroutineScope.launch {
            val savedPath = withContext(Dispatchers.IO) {
                val dir = File(context.filesDir, "nord_programs").apply { mkdirs() }
                val safeName = pName.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").ifBlank { "Stage4_Program" }
                val outFile = File(dir, "$safeName.ns4p")
                val ok = NativeAudioBridge.saveNordProgram(outFile.absolutePath, pName, cat)
                if (ok) outFile.absolutePath else null
            }
            Toast.makeText(
                context,
                if (savedPath != null) "Programa .NS4P salvo: $savedPath" else "Falha ao salvar .NS4P",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val onAuditionNote: (Int) -> Unit = { rootKey ->
        coroutineScope.launch {
            MidiState.ensureSoundFontAudioActive(context)
            NativeAudioBridge.noteOn(selectedChannel, rootKey, 110)
            delay(550)
            NativeAudioBridge.noteOff(selectedChannel, rootKey)
        }
    }

    // Reactive UI mirror of all 920 Nord Stage 4 parameters synced directly with C++ NordStageDspEngine
    val paramValues = remember {
        mutableStateMapOf<String, Float>().apply {
            NordStageParameterCatalog.allParameters.forEach { spec ->
                put(spec.id, spec.defaultVal)
            }
        }
    }

    fun getP(id: String, def: Float = 0f): Float = paramValues[id] ?: def

    fun setP(id: String, value: Float) {
        paramValues[id] = value
        NativeAudioBridge.setParam(id, value)
    }

    // Morph test controllers (Mod Wheel CC1, Control Pedal CC11)
    var morphWheelTest by remember { mutableFloatStateOf(0f) }
    var morphPedalTest by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                Brush.verticalGradient(
                    listOf(NordDarkCrimson, NordPanelBg, Color(0xFF0E1015))
                )
            )
            .border(1.5.dp, NordCrimson, RoundedCornerShape(12.dp))
            .padding(12.dp)
            .testTag("nord_stage_reader_panel"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Top Clavia Nord Stage 4 Red Hardware Header + OLED Display
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(NordCrimson)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "CLAVIA NORD STAGE 4 • WX STAGE-IV",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    Text(
                        text = "C++17 DSP ORIGINAL • ${NordStageParameterCatalog.allParameters.size} PARÂMETROS",
                        color = NordLedAmber,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = nordInspection?.takeIf { it.valid }?.let {
                        "${it.instrumentName}  •  [${it.format} v${it.version}]  •  ${it.sampleRate} Hz  •  ${it.strokeCount} Strokes / ${it.zoneCount} Zonas"
                    } ?: (loadedNordName ?: "Motor DSP Original Nord Stage 4 Ativo (Piano • Synth • Organ B3/Leslie • 6 FX Originais)"),
                    color = NordOledCyan,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = onOpenNordFilePicker,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NordCrimson,
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .height(36.dp)
                        .testTag("nord_load_file_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Carregar Arquivo Nord",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Abrir Nord", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = { onSaveNordProgram(programNameInput, categoryInput) },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = NordLedAmber),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .height(36.dp)
                        .testTag("nord_save_ns4p_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "Salvar Programa NS4P",
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Salvar .NS4P", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // 2. Workstation Section Tabs (6 Seções Completas)
        val tabTitles = listOf(
            "📂 LEITOR & ZONAS",
            "🎹 PIANO (A/B)",
            "🎛️ SYNTH (A/B/C)",
            "🎚️ ORGAN & LESLIE",
            "⚡ EFEITOS ORIGINAIS",
            "🔀 GLOBAL & 920 PARAMS"
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            tabTitles.forEachIndexed { idx, title ->
                val selected = activeTab == idx
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) NordCrimson else NordSectionBg)
                        .border(
                            1.dp,
                            if (selected) Color(0xFFFF8A80) else Color(0xFF343946),
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { activeTab = idx }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                        .testTag("nord_tab_$idx")
                ) {
                    Text(
                        text = title,
                        color = if (selected) Color.White else Color(0xFFB0B8C8),
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold
                    )
                }
            }
        }

        // 3. Active Workstation Tab Content
        when (activeTab) {
            0 -> NordReaderAndZonesTab(
                selectedChannel = selectedChannel,
                nordLoadTarget = nordLoadTarget,
                onSelectLoadTarget = { nordLoadTarget = it },
                nordInspection = nordInspection,
                programNameInput = programNameInput,
                onProgramNameChange = { programNameInput = it },
                categoryInput = categoryInput,
                onCategoryChange = { categoryInput = it },
                onAuditionNote = onAuditionNote
            )

            1 -> NordPianoSectionTab(
                getP = ::getP,
                setP = ::setP
            )

            2 -> NordSynthSectionTab(
                getP = ::getP,
                setP = ::setP
            )

            3 -> NordOrganAndLeslieTab(
                getP = ::getP,
                setP = ::setP
            )

            4 -> NordOriginalEffectsTab(
                selectedChannel = selectedChannel,
                morphWheelTest = morphWheelTest,
                onMorphWheelChange = {
                    morphWheelTest = it
                    NativeAudioBridge.controlChange(selectedChannel, 1, (it * 127f).toInt().coerceIn(0, 127))
                },
                morphPedalTest = morphPedalTest,
                onMorphPedalChange = {
                    morphPedalTest = it
                    NativeAudioBridge.controlChange(selectedChannel, 11, (it * 127f).toInt().coerceIn(0, 127))
                },
                getP = ::getP,
                setP = ::setP
            )

            5 -> NordGlobalAnd920ParamsTab(
                getP = ::getP,
                setP = ::setP,
                onResetDefaults = {
                    NordStageParameterCatalog.allParameters.forEach { spec ->
                        setP(spec.id, spec.defaultVal)
                    }
                }
            )
        }
    }
}

@Composable
private fun NordReaderAndZonesTab(
    selectedChannel: Int,
    nordLoadTarget: Int,
    onSelectLoadTarget: (Int) -> Unit,
    nordInspection: NordFileInspection?,
    programNameInput: String,
    onProgramNameChange: (String) -> Unit,
    categoryInput: String,
    onCategoryChange: (String) -> Unit,
    onAuditionNote: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "DESTINO DO ARQUIVO NORD (.NPNO • .NSMP • .NSMP3 • .NSMP4 • .NS4P):",
            color = Color(0xFFFF8A80),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )
        val targets = listOf(
            0 to "Canal Atual (CH${selectedChannel + 1})",
            1 to "Piano Slot A (CH1)",
            2 to "Piano Slot B (CH2)",
            3 to "Sample Synth A (CH1)",
            4 to "Sample Synth B (CH2)",
            5 to "Sample Synth C (CH3)"
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            targets.forEach { (id, label) ->
                val active = nordLoadTarget == id
                FilterChip(
                    selected = active,
                    onClick = { onSelectLoadTarget(id) },
                    label = { Text(label, fontSize = 10.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = NordCrimson,
                        selectedLabelColor = Color.White,
                        containerColor = NordSectionBg,
                        labelColor = Color(0xFFD0D6E2)
                    )
                )
            }
        }

        // Program Name & Category Bar for .NS4P Export
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(NordSectionBg)
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Nome do Patch (.NS4P):", color = Color(0xFFB0B8C8), fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF0B0D12))
                    .border(1.dp, Color(0xFF343946), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 5.dp)
            ) {
                BasicTextField(
                    value = programNameInput,
                    onValueChange = onProgramNameChange,
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold),
                    cursorBrush = SolidColor(NordAccentRed),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            val categories = listOf("Grand", "Upright", "EP", "Clav", "Organ", "Synth", "Pad", "Strings", "Brass")
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                categories.forEach { cat ->
                    val isCat = categoryInput == cat
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(if (isCat) NordCrimson else Color(0xFF232733))
                            .clickable { onCategoryChange(cat) }
                            .padding(horizontal = 7.dp, vertical = 4.dp)
                    ) {
                        Text(cat, color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Binary CBIN / NSMP / CNSP Inspector
        if (nordInspection != null && nordInspection.valid) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0E1117))
                    .border(1.dp, Color(0xFF2D3340), RoundedCornerShape(8.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "CONTAINER: ${nordInspection.outerMagic} / ${nordInspection.innerMagic} (${nordInspection.format} v${nordInspection.version})",
                        color = NordLedAmber,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "SR: ${nordInspection.sampleRate} Hz | ${if (nordInspection.channels == 2) "STEREO" else "MONO"} | FRAMES: ${nordInspection.totalFrames}",
                        color = Color(0xFF81C784),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = "HDR ENVELOPE: Atk=${String.format(Locale.US, "%.3fs", nordInspection.attackSec)} | Dec=${String.format(Locale.US, "%.2fs", nordInspection.decaySec)} | Sus=${(nordInspection.sustainLevel * 100).toInt()}% | Rel=${String.format(Locale.US, "%.2fs", nordInspection.releaseSec)} | Cutoff=${nordInspection.cutoffHz.toInt()} Hz | Loop=${if (nordInspection.hasLoop) "ATIVO" else "ONE-SHOT"}",
                    color = Color(0xFFB0BEC5),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )

                if (nordInspection.zones.isNotEmpty()) {
                    HorizontalDivider(color = Color(0xFF262B36))
                    Text(
                        text = "MAPA DE ZONAS DECODIFICADAS (\"map\" -> \"stk\" LPC Bitstream):",
                        color = Color(0xFFFF8A80),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        nordInspection.zones.take(24).forEach { z ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF171B24))
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "#${z.index + 1} [${midiNoteName(z.keyLow)}..${midiNoteName(z.keyHigh)}] Root=${midiNoteName(z.rootKey)} (${z.rootKey})",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Stk=${z.strokeId} | ${z.frames} fr | Fine=${z.fineTuneCents}c | ${if (z.hasLoop) "LOOP [${z.loopStart}..${z.loopEnd}]" else "1-SHOT"}",
                                    color = Color(0xFF90CAF9),
                                    fontSize = 9.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(NordCrimson)
                                        .clickable { onAuditionNote(z.rootKey) }
                                        .padding(horizontal = 7.dp, vertical = 3.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Default.PlayArrow,
                                            contentDescription = "Tocar Root Key",
                                            tint = Color.White,
                                            modifier = Modifier.size(12.dp)
                                        )
                                        Text("Root", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF10131A))
                    .border(1.dp, Color(0xFF282E3D), RoundedCornerShape(8.dp))
                    .padding(12.dp)
            ) {
                Text(
                    text = "Toque em 'Abrir Nord' acima para decodificar nativamente em C++17 qualquer arquivo Clavia Nord (.npno, .nsmp, .nsmp3, .nsmp4, .ns4p). Os efeitos genéricos de SoundFont são desativados automaticamente nos canais Nord e substituídos pela cadeia DSP original do Nord Stage 4.",
                    color = Color(0xFFB0B8C8),
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun NordPianoSectionTab(
    getP: (String, Float) -> Float,
    setP: (String, Float) -> Unit
) {
    var activeLayer by remember { mutableIntStateOf(0) } // 0 = pianoA, 1 = pianoB
    val mod = if (activeLayer == 0) "pianoA" else "pianoB"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(NordSectionBg)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Layer A / Layer B Header + Enable
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "PIANO LAYER A", 1 to "PIANO LAYER B").forEach { (idx, title) ->
                    val sel = activeLayer == idx
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (sel) NordCrimson else Color(0xFF232733))
                            .clickable {
                                activeLayer = idx
                                setP("piano.panelSelect", idx.toFloat())
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(title, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val enabled = getP("$mod.enable", if (activeLayer == 0) 1f else 0f) >= 0.5f
                Text(if (enabled) "ATIVO" else "MUTE", color = if (enabled) Color(0xFF81C784) else Color.Gray, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                Switch(
                    checked = enabled,
                    onCheckedChange = { setP("$mod.enable", if (it) 1f else 0f) }
                )
            }
        }

        // Piano Category Model (Grand, Upright, EP1, EP2, Clav, Digital, Marimba, Vibes)
        NordOptionSelectorRow(
            label = "CATEGORIA DO PIANO ($mod.model)",
            options = listOf("Grand", "Upright", "EP 1", "EP 2", "Clav", "Digital", "Marimba", "Vibes"),
            selectedIndex = getP("$mod.model", 0f).toInt(),
            onSelect = { setP("$mod.model", it.toFloat()) }
        )

        // KB Touch (Light, Medium, Heavy)
        NordOptionSelectorRow(
            label = "KB TOUCH CURVE (piano.kbdTouch)",
            options = listOf("Light (Suave)", "Medium (Linear)", "Heavy (Pesado)"),
            selectedIndex = getP("piano.kbdTouch", 1f).toInt(),
            onSelect = { setP("piano.kbdTouch", it.toFloat()) }
        )

        // Pre-FX Timbre EQ (Off, Soft, Mid, Bright, Dyno 1, Dyno 2)
        NordOptionSelectorRow(
            label = "TIMBRE EQ ORIGINAL NORD ($mod.eq)",
            options = listOf("Off", "Soft", "Mid", "Bright", "Dyno 1", "Dyno 2"),
            selectedIndex = getP("$mod.eq", 0f).toInt(),
            onSelect = { setP("$mod.eq", it.toFloat()) }
        )

        // Unison & Dynamic Compression
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                NordOptionSelectorRow(
                    label = "UNISON ($mod.unison)",
                    options = listOf("Off", "1 (±4c)", "2 (±8c)", "3 (±14c)"),
                    selectedIndex = getP("$mod.unison", 0f).toInt(),
                    onSelect = { setP("$mod.unison", it.toFloat()) }
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                NordOptionSelectorRow(
                    label = "DYN COMP ($mod.dynComp)",
                    options = listOf("Off", "Light 2:1", "Heavy 4:1"),
                    selectedIndex = getP("$mod.dynComp", 0f).toInt(),
                    onSelect = { setP("$mod.dynComp", it.toFloat()) }
                )
            }
        }

        // Acoustic String Resonance, Soft Release, Pedal Noise, Layer Detune
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            NordToggleChip(
                label = "Soft Release (Long)",
                checked = getP("$mod.softRelease", 0f) >= 0.5f,
                onToggle = { setP("$mod.softRelease", if (it) 1f else 0f) }
            )
            NordToggleChip(
                label = "String Resonance (Gen 3)",
                checked = getP("$mod.acoustic", 1f) >= 0.5f,
                onToggle = { setP("$mod.acoustic", if (it) 1f else 0f) }
            )
            NordToggleChip(
                label = "Dynamic Pedal Noise",
                checked = getP("$mod.pedalNoise", 1f) >= 0.5f,
                onToggle = { setP("$mod.pedalNoise", if (it) 1f else 0f) }
            )
            NordToggleChip(
                label = "Layer Detune",
                checked = getP("piano.layerDetune", 0f) >= 0.5f,
                onToggle = { setP("piano.layerDetune", if (it) 1f else 0f) }
            )
        }

        // Level & Octave Shift
        NordParamSlider(
            label = "Volume Piano Layer ($mod.level)",
            value = getP("$mod.level", 0.85f),
            min = 0f,
            max = 1f,
            valueText = "${(getP("$mod.level", 0.85f) * 100).toInt()}%",
            onValueChange = { setP("$mod.level", it) }
        )
        NordParamSlider(
            label = "Octave Shift ($mod.octaveShift)",
            value = getP("$mod.octaveShift", 0f),
            min = -2f,
            max = 2f,
            steps = 3,
            valueText = "${getP("$mod.octaveShift", 0f).toInt()} oct",
            onValueChange = { setP("$mod.octaveShift", kotlin.math.round(it)) }
        )
    }
}

@Composable
private fun NordSynthSectionTab(
    getP: (String, Float) -> Float,
    setP: (String, Float) -> Unit
) {
    var activeLayer by remember { mutableIntStateOf(0) } // 0=A, 1=B, 2=C
    val layerMod = when (activeLayer) {
        1 -> "synthB"
        2 -> "synthC"
        else -> "synthA"
    }
    val soundMod = "${layerMod}Sound"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(NordSectionBg)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "SYNTH A", 1 to "SYNTH B", 2 to "SYNTH C").forEach { (idx, title) ->
                    val sel = activeLayer == idx
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (sel) NordCrimson else Color(0xFF232733))
                            .clickable {
                                activeLayer = idx
                                setP("synth.panelSelect", idx.toFloat())
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(title, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            val enabled = getP("$layerMod.enable", if (activeLayer == 0) 1f else 0f) >= 0.5f
            Switch(
                checked = enabled,
                onCheckedChange = { setP("$layerMod.enable", if (it) 1f else 0f) }
            )
        }

        // Oscillator Engine Type & Filter Model
        NordOptionSelectorRow(
            label = "OSC ENGINE ($soundMod.oscType)",
            options = listOf("Analog", "Sample (NSMP)", "Wavetable", "FM"),
            selectedIndex = getP("$soundMod.oscType", 1f).toInt(),
            onSelect = { setP("$soundMod.oscType", it.toFloat()) }
        )

        NordOptionSelectorRow(
            label = "MODELO DE FILTRO ($soundMod.fltType)",
            options = listOf("LP12", "LP24", "Ladder M (Moog)", "LP+HP", "BandPass", "HP24"),
            selectedIndex = getP("$soundMod.fltType", 1f).toInt(),
            onSelect = { setP("$soundMod.fltType", it.toFloat()) }
        )

        // Filter Cutoff, Resonance, Filter Drive, KB Track
        val normFreq = getP("$soundMod.fltFreq", 0.82f)
        val freqHz = (20.0 * Math.pow(1000.0, normFreq.toDouble())).toInt()
        NordParamSlider(
            label = "Filter Cutoff ($soundMod.fltFreq)",
            value = normFreq,
            min = 0f,
            max = 1f,
            valueText = "$freqHz Hz",
            onValueChange = { setP("$soundMod.fltFreq", it) }
        )
        NordParamSlider(
            label = "Filter Resonance ($soundMod.fltRes)",
            value = getP("$soundMod.fltRes", 0.10f),
            min = 0f,
            max = 1f,
            valueText = "${(getP("$soundMod.fltRes", 0.10f) * 100).toInt()}%",
            onValueChange = { setP("$soundMod.fltRes", it) }
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                NordOptionSelectorRow(
                    label = "FILTER DRIVE ($soundMod.fltDrive)",
                    options = listOf("Off", "1 (+6dB)", "2 (+12dB)", "3 (+18dB)"),
                    selectedIndex = getP("$soundMod.fltDrive", 0f).toInt(),
                    onSelect = { setP("$soundMod.fltDrive", it.toFloat()) }
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                NordOptionSelectorRow(
                    label = "UNISON ($soundMod.oscUnison)",
                    options = listOf("Off", "1", "2", "3"),
                    selectedIndex = getP("$soundMod.oscUnison", 0f).toInt(),
                    onSelect = { setP("$soundMod.oscUnison", it.toFloat()) }
                )
            }
        }

        // Amp Envelope (Attack, Decay, Release, Velocity)
        Text("AMP ENVELOPE & FILTER ENVELOPE:", color = NordLedAmber, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                NordParamSlider(
                    label = "Amp Attack",
                    value = getP("$soundMod.ampEnvAtk", 0.003f),
                    min = 0.001f,
                    max = 3.0f,
                    valueText = String.format(Locale.US, "%.3fs", getP("$soundMod.ampEnvAtk", 0.003f)),
                    onValueChange = { setP("$soundMod.ampEnvAtk", it) }
                )
                NordParamSlider(
                    label = "Amp Decay",
                    value = getP("$soundMod.ampEnvDcy", 1.40f),
                    min = 0.02f,
                    max = 8.0f,
                    valueText = String.format(Locale.US, "%.2fs", getP("$soundMod.ampEnvDcy", 1.40f)),
                    onValueChange = { setP("$soundMod.ampEnvDcy", it) }
                )
                NordParamSlider(
                    label = "Amp Release",
                    value = getP("$soundMod.ampEnvRls", 0.42f),
                    min = 0.02f,
                    max = 6.0f,
                    valueText = String.format(Locale.US, "%.2fs", getP("$soundMod.ampEnvRls", 0.42f)),
                    onValueChange = { setP("$soundMod.ampEnvRls", it) }
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                NordParamSlider(
                    label = "Flt Env Amt",
                    value = getP("$soundMod.fltEnvAmt", 0f),
                    min = -1f,
                    max = 1f,
                    valueText = String.format(Locale.US, "%+.2f", getP("$soundMod.fltEnvAmt", 0f)),
                    onValueChange = { setP("$soundMod.fltEnvAmt", it) }
                )
                NordParamSlider(
                    label = "Vibrato Rate",
                    value = getP("$soundMod.vibRate", 5.8f),
                    min = 0.5f,
                    max = 14f,
                    valueText = String.format(Locale.US, "%.1f Hz", getP("$soundMod.vibRate", 5.8f)),
                    onValueChange = { setP("$soundMod.vibRate", it) }
                )
                NordParamSlider(
                    label = "Synth Level",
                    value = getP("$layerMod.level", 0.85f),
                    min = 0f,
                    max = 1f,
                    valueText = "${(getP("$layerMod.level", 0.85f) * 100).toInt()}%",
                    onValueChange = { setP("$layerMod.level", it) }
                )
            }
        }
    }
}

@Composable
private fun NordOrganAndLeslieTab(
    getP: (String, Float) -> Float,
    setP: (String, Float) -> Unit
) {
    var activeLayer by remember { mutableIntStateOf(0) } // 0 = organA, 1 = organB
    val orgMod = if (activeLayer == 0) "organA" else "organB"
    val dbMod = if (activeLayer == 0) "organADrawbars" else "organBDrawbars"
    val vpMod = if (activeLayer == 0) "organAVibPerc" else "organBVibPerc"
    val drawbarFeet = listOf("16'", "5 1/3'", "8'", "4'", "2 2/3'", "2'", "1 3/5'", "1 1/3'", "1'")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(NordSectionBg)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Organ A / B Switch + Master Organ Tonewheel Synth Enable
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "ORGAN LAYER A", 1 to "ORGAN LAYER B").forEach { (idx, title) ->
                    val sel = activeLayer == idx
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (sel) NordCrimson else Color(0xFF232733))
                            .clickable { activeLayer = idx }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(title, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val orgOn = getP("$orgMod.enable", 0f) >= 0.5f
                Text(
                    text = if (orgOn) "TONEWHEEL ON" else "ORGAN OFF",
                    color = if (orgOn) NordLedAmber else Color.Gray,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
                Switch(
                    checked = orgOn,
                    onCheckedChange = {
                        setP("organ.enable", if (it) 1f else 0f)
                        setP("$orgMod.enable", if (it) 1f else 0f)
                    }
                )
            }
        }

        // Organ Model (B3, Vox, Farfisa, Pipe 1, Pipe 2, B3 Bass)
        NordOptionSelectorRow(
            label = "MODELO DE ÓRGÃO ($orgMod.model)",
            options = listOf("B3 Tonewheel", "Vox Cont.", "Farfisa", "Pipe 1", "Pipe 2", "B3 Bass"),
            selectedIndex = getP("$orgMod.model", 0f).toInt(),
            onSelect = { setP("$orgMod.model", it.toFloat()) }
        )

        // Quick Drawbar Registration Presets
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val presets = listOf(
                "888000008 Gospel" to intArrayOf(8, 8, 8, 0, 0, 0, 0, 0, 8),
                "888888888 Full B3" to intArrayOf(8, 8, 8, 8, 8, 8, 8, 8, 8),
                "808000000 JazzJimmy" to intArrayOf(8, 0, 8, 0, 0, 0, 0, 0, 0),
                "008800000 Warm Pad" to intArrayOf(0, 0, 8, 8, 0, 0, 0, 0, 0),
                "888444222 Rock Jon" to intArrayOf(8, 8, 8, 4, 4, 4, 2, 2, 2)
            )
            presets.forEach { (pName, reg) ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF252A36))
                        .border(1.dp, NordCrimson, RoundedCornerShape(6.dp))
                        .clickable {
                            setP("organ.enable", 1f)
                            setP("$orgMod.enable", 1f)
                            for (i in 0 until 9) {
                                setP("$dbMod.org_Preset_kDb${i + 1}", reg[i].toFloat())
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(pName, color = NordLedAmber, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // 9 Physical Drawbars (0..8 steps, -3dB per step)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF0E1117))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val regString = (1..9).joinToString("") { i ->
                getP("$dbMod.org_Preset_kDb$i", 0f).toInt().toString()
            }
            Text(
                text = "9 DRAWBARS HARMÔNICOS ($dbMod) • REGISTRO ATUAL: [$regString]",
                color = NordOledCyan,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
            for (i in 1..9) {
                val key = "$dbMod.org_Preset_kDb$i"
                val v = getP(key, if (i <= 3 || i == 9) 8f else 0f)
                val barColor = when (i) {
                    1, 2 -> Color(0xFFD84315) // Brown Sub-harmonics
                    3, 4, 6, 9 -> Color.White // White fundamental octaves
                    else -> Color(0xFF90CAF9) // Black/Blue mutation harmonics
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "${drawbarFeet[i - 1].padEnd(6)} [${v.toInt()}]",
                        color = barColor,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.width(74.dp)
                    )
                    Slider(
                        value = v,
                        onValueChange = { setP(key, kotlin.math.round(it)) },
                        valueRange = 0f..8f,
                        steps = 7,
                        modifier = Modifier
                            .weight(1f)
                            .height(24.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = barColor,
                            activeTrackColor = NordCrimson
                        )
                    )
                }
            }
        }

        // B3 Percussion & Scanner Vibrato / Chorus
        Text("B3 PERCUSSION & SCANNER VIBRATO/CHORUS:", color = NordLedAmber, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            NordToggleChip(
                label = "Percussion ON",
                checked = getP("$vpMod.org_Preset_kB3PercEnable", 1f) >= 0.5f,
                onToggle = { setP("$vpMod.org_Preset_kB3PercEnable", if (it) 1f else 0f) }
            )
            NordToggleChip(
                label = if (getP("$vpMod.org_Preset_kB3PercHarmThird", 1f) >= 0.5f) "3rd (2 2/3')" else "2nd (4')",
                checked = getP("$vpMod.org_Preset_kB3PercHarmThird", 1f) >= 0.5f,
                onToggle = { setP("$vpMod.org_Preset_kB3PercHarmThird", if (it) 1f else 0f) }
            )
            NordToggleChip(
                label = if (getP("$vpMod.org_Preset_kB3PercDecayFast", 1f) >= 0.5f) "Fast (160ms)" else "Slow (420ms)",
                checked = getP("$vpMod.org_Preset_kB3PercDecayFast", 1f) >= 0.5f,
                onToggle = { setP("$vpMod.org_Preset_kB3PercDecayFast", if (it) 1f else 0f) }
            )
            NordToggleChip(
                label = if (getP("$vpMod.org_Preset_kB3PercLevelSoft", 0f) >= 0.5f) "Soft (-6dB)" else "Normal (0dB)",
                checked = getP("$vpMod.org_Preset_kB3PercLevelSoft", 0f) >= 0.5f,
                onToggle = { setP("$vpMod.org_Preset_kB3PercLevelSoft", if (it) 1f else 0f) }
            )
            NordToggleChip(
                label = "Scanner Vib/Chorus ON",
                checked = getP("$vpMod.org_Preset_kVibEnable", 0f) >= 0.5f,
                onToggle = { setP("$vpMod.org_Preset_kVibEnable", if (it) 1f else 0f) }
            )
        }

        NordOptionSelectorRow(
            label = "SCANNER VIBRATO / CHORUS ($vpMod.org_Preset_kVibMode)",
            options = listOf("V1", "C1", "V2", "C2", "V3", "C3"),
            selectedIndex = getP("$vpMod.org_Preset_kVibMode", 3f).toInt(),
            onSelect = { setP("$vpMod.org_Preset_kVibMode", it.toFloat()) }
        )

        // Inertial Dual-Rotor Leslie Speaker (800 Hz Crossover)
        HorizontalDivider(color = Color(0xFF282E3D))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "LESLIE ROTARY SPEAKER (Crossover 800 Hz • Horn + Bass Drum):",
                color = Color(0xFFFF8A80),
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
            NordToggleChip(
                label = "Leslie Rotary ON",
                checked = getP("organ.effectsLeslieEnable", 0f) >= 0.5f,
                onToggle = { setP("organ.effectsLeslieEnable", if (it) 1f else 0f) }
            )
        }
        NordOptionSelectorRow(
            label = "VELOCIDADE DOS ROTORES LESLIE (organ.effectsLeslieSpeed)",
            options = listOf("STOP (Brake)", "SLOW (Chorale 0.8Hz)", "FAST (Tremolo 6.65Hz)"),
            selectedIndex = getP("organ.effectsLeslieSpeed", 1f).toInt(),
            onSelect = { setP("organ.effectsLeslieSpeed", it.toFloat()) }
        )
        NordParamSlider(
            label = "Leslie Tube Overdrive (organ.effectsLeslieDrv)",
            value = getP("organ.effectsLeslieDrv", 0.18f),
            min = 0f,
            max = 1f,
            valueText = "${(getP("organ.effectsLeslieDrv", 0.18f) * 100).toInt()}%",
            onValueChange = { setP("organ.effectsLeslieDrv", it) }
        )
    }
}

@Composable
private fun NordOriginalEffectsTab(
    selectedChannel: Int,
    morphWheelTest: Float,
    onMorphWheelChange: (Float) -> Unit,
    morphPedalTest: Float,
    onMorphPedalChange: (Float) -> Unit,
    getP: (String, Float) -> Float,
    setP: (String, Float) -> Unit
) {
    var fxLayerIdx by remember { mutableIntStateOf(0) }
    val fxModules = listOf("pianoAFx", "pianoBFx", "synthAFx", "synthBFx", "synthCFx", "organFx")
    val fxMod = fxModules[fxLayerIdx]

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(NordSectionBg)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Layer FX Selector + Real-time Morph Controller Test
        Text(
            text = "CADEIA DE EFEITOS ORIGINAIS DO NORD STAGE 4 (6 ESTÁGIOS EM SÉRIE C++17):",
            color = NordLedAmber,
            fontSize = 10.sp,
            fontWeight = FontWeight.ExtraBold
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            fxModules.forEachIndexed { idx, name ->
                val sel = fxLayerIdx == idx
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (sel) NordCrimson else Color(0xFF232733))
                        .clickable { fxLayerIdx = idx }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text(name, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Morph Controllers (Mod Wheel CC1 & Control Pedal CC11)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xFF0E1117))
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                NordParamSlider(
                    label = "Morph Mod Wheel (CC1)",
                    value = morphWheelTest,
                    min = 0f,
                    max = 1f,
                    valueText = "${(morphWheelTest * 100).toInt()}%",
                    onValueChange = onMorphWheelChange
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                NordParamSlider(
                    label = "Morph Ctrl Pedal (CC11)",
                    value = morphPedalTest,
                    min = 0f,
                    max = 1f,
                    valueText = "${(morphPedalTest * 100).toInt()}%",
                    onValueChange = onMorphPedalChange
                )
            }
        }

        // STAGE 1: MOD 1 (Ring Mod, Tremolo, Auto-Pan, Wah-Wah, Auto-Wah 1, Auto-Wah 2)
        NordFxUnitCard(
            title = "1. MODULATION 1 ($fxMod.fx1*)",
            enabled = getP("$fxMod.fx1Enable", 0f) >= 0.5f,
            onEnableChange = { setP("$fxMod.fx1Enable", if (it) 1f else 0f) }
        ) {
            NordOptionSelectorRow(
                label = "TIPO DE EFEITO MOD 1",
                options = listOf("Ring Mod", "Tremolo", "Auto-Pan", "Wah-Wah", "Auto-Wah 1", "Auto-Wah 2"),
                selectedIndex = getP("$fxMod.fx1Type", 1f).toInt(),
                onSelect = { setP("$fxMod.fx1Type", it.toFloat()) }
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    NordParamSlider(
                        label = "Mod 1 Rate",
                        value = getP("$fxMod.fx1RateClkDiv", 0.45f),
                        min = 0f,
                        max = 1f,
                        valueText = "${(getP("$fxMod.fx1RateClkDiv", 0.45f) * 100).toInt()}%",
                        onValueChange = { setP("$fxMod.fx1RateClkDiv", it) }
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    NordParamSlider(
                        label = "Mod 1 Amount",
                        value = getP("$fxMod.fx1Amt", 0.45f),
                        min = 0f,
                        max = 1f,
                        valueText = "${(getP("$fxMod.fx1Amt", 0.45f) * 100).toInt()}%",
                        onValueChange = { setP("$fxMod.fx1Amt", it) }
                    )
                }
            }
        }

        // STAGE 2: MOD 2 (Phaser 1, Phaser 2, Flanger, Vibe, Chorus 1, Chorus 2, Ensemble)
        NordFxUnitCard(
            title = "2. MODULATION 2 ($fxMod.fx2*)",
            enabled = getP("$fxMod.fx2Enable", 0f) >= 0.5f,
            onEnableChange = { setP("$fxMod.fx2Enable", if (it) 1f else 0f) }
        ) {
            NordOptionSelectorRow(
                label = "TIPO DE EFEITO MOD 2",
                options = listOf("Phaser 1", "Phaser 2", "Flanger", "Vibe", "Chorus 1", "Chorus 2", "Ensemble"),
                selectedIndex = getP("$fxMod.fx2Type", 4f).toInt(),
                onSelect = { setP("$fxMod.fx2Type", it.toFloat()) }
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    NordParamSlider(
                        label = "Mod 2 Rate",
                        value = getP("$fxMod.fx2Rate", 0.35f),
                        min = 0f,
                        max = 1f,
                        valueText = "${(getP("$fxMod.fx2Rate", 0.35f) * 100).toInt()}%",
                        onValueChange = { setP("$fxMod.fx2Rate", it) }
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    NordParamSlider(
                        label = "Mod 2 Depth/Amount",
                        value = getP("$fxMod.fx2Amt", 0.45f),
                        min = 0f,
                        max = 1f,
                        valueText = "${(getP("$fxMod.fx2Amt", 0.45f) * 100).toInt()}%",
                        onValueChange = { setP("$fxMod.fx2Amt", it) }
                    )
                }
            }
        }

        // STAGE 3 & 4: AMP SIM / DRIVE / COMP + 3-BAND PARAMETRIC EQ
        NordFxUnitCard(
            title = "3 & 4. AMP SIM / TUBE DRIVE / FAST COMP + 3-BAND EQ ($fxMod.amp*)",
            enabled = getP("$fxMod.ampEnable", 0f) >= 0.5f,
            onEnableChange = { setP("$fxMod.ampEnable", if (it) 1f else 0f) }
        ) {
            NordOptionSelectorRow(
                label = "GABINETE / AMP MODEL ($fxMod.ampTypeNew)",
                options = listOf("Tube Overdrive", "Twin", "JC-120", "Small", "Rotary Leslie"),
                selectedIndex = getP("$fxMod.ampTypeNew", 0f).toInt(),
                onSelect = { setP("$fxMod.ampTypeNew", it.toFloat()) }
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    NordParamSlider(
                        label = "Tube Drive ($fxMod.ampDrive)",
                        value = getP("$fxMod.ampDrive", 0.20f),
                        min = 0f,
                        max = 1f,
                        valueText = "${(getP("$fxMod.ampDrive", 0.20f) * 100).toInt()}%",
                        onValueChange = { setP("$fxMod.ampDrive", it) }
                    )
                    NordParamSlider(
                        label = "EQ Bass 100Hz ($fxMod.ampBass)",
                        value = getP("$fxMod.ampBass", 0f),
                        min = -15f,
                        max = 15f,
                        valueText = String.format(Locale.US, "%+.1f dB", getP("$fxMod.ampBass", 0f)),
                        onValueChange = { setP("$fxMod.ampBass", it) }
                    )
                    NordParamSlider(
                        label = "EQ Mid Freq ($fxMod.ampMidFreq)",
                        value = getP("$fxMod.ampMidFreq", 1200f),
                        min = 200f,
                        max = 8000f,
                        valueText = "${getP("$fxMod.ampMidFreq", 1200f).toInt()} Hz",
                        onValueChange = { setP("$fxMod.ampMidFreq", it) }
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    NordParamSlider(
                        label = "Fast Comp ($fxMod.cmpAmt)",
                        value = getP("$fxMod.cmpAmt", 0f),
                        min = 0f,
                        max = 1f,
                        valueText = "${(getP("$fxMod.cmpAmt", 0f) * 100).toInt()}%",
                        onValueChange = { setP("$fxMod.cmpAmt", it) }
                    )
                    NordParamSlider(
                        label = "EQ Mid Gain ($fxMod.ampMid)",
                        value = getP("$fxMod.ampMid", 0f),
                        min = -15f,
                        max = 15f,
                        valueText = String.format(Locale.US, "%+.1f dB", getP("$fxMod.ampMid", 0f)),
                        onValueChange = { setP("$fxMod.ampMid", it) }
                    )
                    NordParamSlider(
                        label = "EQ Treble 4kHz ($fxMod.ampTreble)",
                        value = getP("$fxMod.ampTreble", 0f),
                        min = -15f,
                        max = 15f,
                        valueText = String.format(Locale.US, "%+.1f dB", getP("$fxMod.ampTreble", 0f)),
                        onValueChange = { setP("$fxMod.ampTreble", it) }
                    )
                }
            }
        }

        // STAGE 5: STEREO / PING-PONG / ANALOG TAPE DELAY
        NordFxUnitCard(
            title = "5. DELAY STEREO / PING-PONG / ANALOG TAPE ($fxMod.dly*)",
            enabled = getP("$fxMod.dlyEnable", 0f) >= 0.5f,
            onEnableChange = { setP("$fxMod.dlyEnable", if (it) 1f else 0f) }
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    NordOptionSelectorRow(
                        label = "PING-PONG ($fxMod.dlyFbkPingPong)",
                        options = listOf("Off", "PP 1", "PP 2", "PP 3"),
                        selectedIndex = getP("$fxMod.dlyFbkPingPong", 0f).toInt(),
                        onSelect = { setP("$fxMod.dlyFbkPingPong", it.toFloat()) }
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    NordOptionSelectorRow(
                        label = "FEEDBACK FILTER ($fxMod.dlyFbkFilt)",
                        options = listOf("Off", "LowPass", "HighPass", "BandPass"),
                        selectedIndex = getP("$fxMod.dlyFbkFilt", 0f).toInt(),
                        onSelect = { setP("$fxMod.dlyFbkFilt", it.toFloat()) }
                    )
                }
            }
            NordToggleChip(
                label = "Analog BBD Tape Mode ($fxMod.dlyMode)",
                checked = getP("$fxMod.dlyMode", 0f) >= 0.5f,
                onToggle = { setP("$fxMod.dlyMode", if (it) 1f else 0f) }
            )
            NordParamSlider(
                label = "Delay Time ($fxMod.dlyRateClkDiv)",
                value = getP("$fxMod.dlyRateClkDiv", 0.36f),
                min = 0.02f,
                max = 1.50f,
                valueText = "${(getP("$fxMod.dlyRateClkDiv", 0.36f) * 1000).toInt()} ms",
                onValueChange = { setP("$fxMod.dlyRateClkDiv", it) }
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    NordParamSlider(
                        label = "Feedback ($fxMod.dlyFbkAmt)",
                        value = getP("$fxMod.dlyFbkAmt", 0.35f),
                        min = 0f,
                        max = 0.92f,
                        valueText = "${(getP("$fxMod.dlyFbkAmt", 0.35f) * 100).toInt()}%",
                        onValueChange = { setP("$fxMod.dlyFbkAmt", it) }
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    NordParamSlider(
                        label = "Delay Mix ($fxMod.dlyMix)",
                        value = getP("$fxMod.dlyMix", 0.28f),
                        min = 0f,
                        max = 1f,
                        valueText = "${(getP("$fxMod.dlyMix", 0.28f) * 100).toInt()}%",
                        onValueChange = { setP("$fxMod.dlyMix", it) }
                    )
                }
            }
        }

        // STAGE 6: NORD STAGE 4 8-ALGORITHM REVERB
        NordFxUnitCard(
            title = "6. NORD STAGE 4 REVERB — 8 ALGORITMOS ($fxMod.rvb*)",
            enabled = getP("$fxMod.rvbEnable", 1f) >= 0.5f,
            onEnableChange = { setP("$fxMod.rvbEnable", if (it) 1f else 0f) }
        ) {
            NordOptionSelectorRow(
                label = "ESPAÇO ACÚSTICO ($fxMod.rvbType)",
                options = listOf("Booth", "Room", "Stage 1", "Stage 2", "Hall 1", "Hall 2", "Cathedral", "Spring"),
                selectedIndex = getP("$fxMod.rvbType", 3f).toInt(),
                onSelect = { setP("$fxMod.rvbType", it.toFloat()) }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                NordOptionSelectorRow(
                    label = "COLOR ($fxMod.rvbColor)",
                    options = listOf("Normal", "Bright", "Dark"),
                    selectedIndex = getP("$fxMod.rvbColor", 0f).toInt(),
                    onSelect = { setP("$fxMod.rvbColor", it.toFloat()) }
                )
                NordToggleChip(
                    label = "Chorale Mod",
                    checked = getP("$fxMod.rvbChorale", 0f) >= 0.5f,
                    onToggle = { setP("$fxMod.rvbChorale", if (it) 1f else 0f) }
                )
            }
            NordParamSlider(
                label = "Reverb Dry/Wet Amount ($fxMod.rvbAmt)",
                value = getP("$fxMod.rvbAmt", 0.26f),
                min = 0f,
                max = 1f,
                valueText = "${(getP("$fxMod.rvbAmt", 0.26f) * 100).toInt()}%",
                onValueChange = { setP("$fxMod.rvbAmt", it) }
            )
        }
    }
}

@Composable
private fun NordGlobalAnd920ParamsTab(
    getP: (String, Float) -> Float,
    setP: (String, Float) -> Unit,
    onResetDefaults: () -> Unit
) {
    var selectedModule by remember { mutableStateOf("common") }
    var searchQuery by remember { mutableStateOf("") }
    var showMorphSubParams by remember { mutableStateOf(true) }

    val filteredParams = remember(selectedModule, searchQuery, showMorphSubParams) {
        val baseList = if (searchQuery.isNotBlank()) {
            val q = searchQuery.trim().lowercase(Locale.ROOT)
            NordStageParameterCatalog.allParameters.filter {
                it.id.lowercase(Locale.ROOT).contains(q) || it.label.lowercase(Locale.ROOT).contains(q)
            }
        } else {
            NordStageParameterCatalog.parametersByModule[selectedModule].orEmpty()
        }
        if (showMorphSubParams) baseList else baseList.filter { !it.isMorphDelta }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(NordSectionBg)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "EXPLORADOR COMPLETO DOS ${NordStageParameterCatalog.allParameters.size} PARÂMETROS DE ESTADO (24 MÓDULOS)",
                color = NordLedAmber,
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold
            )
            OutlinedButton(
                onClick = onResetDefaults,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                modifier = Modifier.height(28.dp)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = "Reset", modifier = Modifier.size(13.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Reset Nord", fontSize = 9.sp)
            }
        }

        // Search box + Show Morph Deltas toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF0B0D12))
                    .border(1.dp, Color(0xFF343946), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = "Buscar Parâmetro Nord",
                    tint = Color(0xFF90CAF9),
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                BasicTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 11.sp),
                    cursorBrush = SolidColor(NordAccentRed),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            NordToggleChip(
                label = "Incluir .morph* (${NordStageParameterCatalog.allParameters.count { it.isMorphDelta }})",
                checked = showMorphSubParams,
                onToggle = { showMorphSubParams = it }
            )
        }

        // 24 Module Selector Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            NordStageParameterCatalog.modulesOrder.forEach { mod ->
                val count = NordStageParameterCatalog.parametersByModule[mod]?.size ?: 0
                val sel = selectedModule == mod && searchQuery.isBlank()
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (sel) NordCrimson else Color(0xFF232733))
                        .clickable {
                            selectedModule = mod
                            searchQuery = ""
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "$mod ($count)",
                        color = if (sel) Color.White else Color(0xFFB0B8C8),
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        Text(
            text = "Exibindo ${filteredParams.size} parâmetros em tempo real (C++17 NordStageDspEngine):",
            color = NordOledCyan,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            filteredParams.forEach { spec ->
                val cur = getP(spec.id, spec.defaultVal)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF0E1117))
                        .border(1.dp, Color(0xFF242A36), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    if (spec.options.isNotEmpty()) {
                        NordOptionSelectorRow(
                            label = "${spec.id} — ${spec.label}",
                            options = spec.options,
                            selectedIndex = cur.toInt().coerceIn(0, spec.options.lastIndex),
                            onSelect = { setP(spec.id, it.toFloat()) }
                        )
                    } else {
                        val valFormatted = if (spec.step > 0) {
                            "${cur.toInt()} ${spec.unit}".trim()
                        } else {
                            "${String.format(Locale.US, "%.3f", cur)} ${spec.unit}".trim()
                        }
                        NordParamSlider(
                            label = "${spec.id} — ${spec.label}",
                            value = cur,
                            min = spec.min,
                            max = spec.max,
                            steps = spec.step,
                            valueText = valFormatted,
                            onValueChange = {
                                val v = if (spec.step > 0) kotlin.math.round(it) else it
                                setP(spec.id, v)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NordFxUnitCard(
    title: String,
    enabled: Boolean,
    onEnableChange: (Boolean) -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF0E1117))
            .border(1.dp, if (enabled) NordCrimson else Color(0xFF282E3D), RoundedCornerShape(8.dp))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                color = if (enabled) NordLedAmber else Color(0xFF9098A8),
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold
            )
            NordToggleChip(
                label = if (enabled) "ON" else "BYPASS",
                checked = enabled,
                onToggle = onEnableChange
            )
        }
        content()
    }
}

@Composable
private fun NordOptionSelectorRow(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = label,
            color = Color(0xFFB0B8C8),
            fontSize = 9.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            options.forEachIndexed { idx, opt ->
                val sel = selectedIndex == idx
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (sel) NordCrimson else Color(0xFF232733))
                        .border(
                            1.dp,
                            if (sel) Color(0xFFFF8A80) else Color(0xFF343946),
                            RoundedCornerShape(5.dp)
                        )
                        .clickable { onSelect(idx) }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = opt,
                        color = if (sel) Color.White else Color(0xFFC5CCD9),
                        fontSize = 9.sp,
                        fontWeight = if (sel) FontWeight.ExtraBold else FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun NordToggleChip(
    label: String,
    checked: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (checked) NordCrimson else Color(0xFF232733))
            .border(
                1.dp,
                if (checked) Color(0xFFFF8A80) else Color(0xFF3A404F),
                RoundedCornerShape(6.dp)
            )
            .clickable { onToggle(!checked) }
            .padding(horizontal = 9.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = if (checked) Color.White else Color(0xFFB0B8C8),
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun NordParamSlider(
    label: String,
    value: Float,
    min: Float,
    max: Float,
    steps: Int = 0,
    valueText: String,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                color = Color(0xFFD0D6E2),
                fontSize = 9.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = valueText,
                color = NordOledCyan,
                fontSize = 9.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
        }
        Slider(
            value = value.coerceIn(min, max),
            onValueChange = onValueChange,
            valueRange = min..max,
            steps = steps,
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp),
            colors = SliderDefaults.colors(
                thumbColor = NordAccentRed,
                activeTrackColor = NordCrimson,
                inactiveTrackColor = Color(0xFF2A2F3C)
            )
        )
    }
}
