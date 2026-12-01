package com.example.ui.rhythm

import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.MidiRhythmState
import com.example.RhythmTrack
import com.example.domain.chord.NoteUtils
import com.example.domain.models.Chord
import com.example.domain.models.ChordType
import com.example.domain.rhythm.OmbStylemakerToolkit

@Composable
fun OmbStylemakerDialog(
    selectedTrack: RhythmTrack?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val track = selectedTrack ?: MidiRhythmState.tracks.getOrNull(MidiRhythmState.selectedTrackIndex)
    var selectedTab by remember { mutableStateOf(0) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var importedCandidates by remember { mutableStateOf<List<OmbStylemakerToolkit.ImportableTrackCandidate>>(emptyList()) }
    var importedFileName by remember { mutableStateOf("") }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                var displayName = "estilo.sty"
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && cursor.moveToFirst()) {
                        displayName = cursor.getString(nameIdx) ?: displayName
                    }
                }
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes != null && bytes.isNotEmpty()) {
                    importedFileName = displayName
                    importedCandidates = OmbStylemakerToolkit.inspectExternalFileTracks(bytes, displayName)
                    statusMessage = if (importedCandidates.isNotEmpty()) {
                        "Encontradas ${importedCandidates.size} faixas em \"$displayName\" (convertidas para 1920 PPQN)."
                    } else {
                        "Nenhuma nota MIDI encontrada em \"$displayName\"."
                    }
                }
            } catch (e: Throwable) {
                statusMessage = "Erro ao ler arquivo: ${e.message}"
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(
                    "🧩 One Man Band 10 Stylemaker & Assembly",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF00E5FF)
                )
                if (track != null) {
                    val tmpl = OmbStylemakerToolkit.getSmartTemplateForChannel(track.channel)
                    Text(
                        "Pista Ativa: ${track.name} (CH ${track.channel}) • ${tmpl.roleTitle}",
                        fontSize = 11.sp,
                        color = Color(0xFFB0BEC5)
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = Color(0xFF1A222D),
                    contentColor = Color.White
                ) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text("🎛️ Ctab & Violão", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text("🧩 Mix & Match", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                    )
                    Tab(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        text = { Text("📦 Blocos OMB10", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                    )
                }

                statusMessage?.let { msg ->
                    Surface(
                        color = Color(0xFF1B5E20).copy(alpha = 0.25f),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = msg,
                            fontSize = 11.sp,
                            color = Color(0xFFA5D6A7),
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }

                if (track != null) {
                    TrackRoleCollapsibleBanner(selectedTrack = track)
                }

                if (selectedTab == 0 && track != null) {
                    val tmpl = OmbStylemakerToolkit.getSmartTemplateForChannel(track.channel)
                    Surface(
                        color = Color(0xFF16202A),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                "Regra Automática CASM / Ctab (OMB10 Stylemaker):",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF80D8FF)
                            )
                            Text(
                                "• Source Chord: CMaj7 (SrcRoot=C, SrcType=2) • NTR: ${tmpl.ntr.displayName}",
                                fontSize = 10.sp,
                                color = Color.White
                            )
                            Text(
                                "• NTT Main: ${tmpl.nttMain.displayName} | Intro/End: ${tmpl.nttIntroEnding.displayName} | BassOn: ${if (tmpl.bassOn) "SIM (0x80)" else "NÃO"}",
                                fontSize = 10.sp,
                                color = Color.White
                            )
                            Text(
                                "• High Key: ${tmpl.highKeyName} | Limite de Oitava: ${tmpl.noteLowName} .. ${tmpl.noteHighName}",
                                fontSize = 10.sp,
                                color = Color(0xFFFFD54F)
                            )
                            Text(
                                "• RTR (Troca de Acorde): ${tmpl.rtr.displayName} | Loop Clamp: totalTicks - 2",
                                fontSize = 10.sp,
                                color = Color(0xFFA5D6A7)
                            )
                        }
                    }

                    // Seletor de Tom Base de Gravação + Normalização para CMaj7
                    Text(
                        "1. Tom Base em que Você Gravou a Faixa (Normaliza para CMaj7):",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        for (rootIdx in 0..11) {
                            val isSel = MidiRhythmState.recordingBaseRootKey == rootIdx
                            Surface(
                                color = if (isSel) Color(0xFF00ACC1) else Color(0xFF263238),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.clickable {
                                    MidiRhythmState.recordingBaseRootKey = rootIdx
                                }
                            ) {
                                Text(
                                    text = NoteUtils.NOTE_NAMES[rootIdx],
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isSel) Color.Black else Color.White,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    val chordChoices = listOf(
                        ChordType.Major7 to "Maj7",
                        ChordType.Major to "Maj",
                        ChordType.Minor to "m",
                        ChordType.Minor7 to "m7",
                        ChordType.Dominant7 to "7",
                        ChordType.Major6 to "6"
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        for ((cType, label) in chordChoices) {
                            val isSel = MidiRhythmState.recordingBaseChordType == cType
                            Surface(
                                color = if (isSel) Color(0xFF7B1FA2) else Color(0xFF263238),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.clickable {
                                    MidiRhythmState.recordingBaseChordType = cType
                                }
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    Button(
                        onClick = {
                            val count = OmbStylemakerToolkit.normalizeTrackToCMaj7(
                                track = track,
                                recordedRootKey = MidiRhythmState.recordingBaseRootKey,
                                recordedChordType = MidiRhythmState.recordingBaseChordType,
                                loopLengthTicks = MidiRhythmState.getTotalTicks()
                            )
                            val rootName = NoteUtils.NOTE_NAMES[MidiRhythmState.recordingBaseRootKey]
                            statusMessage = "Faixa ${track.name} normalizada de $rootName ${MidiRhythmState.recordingBaseChordType.displayName} para CMaj7 ($count notas ajustadas aos limites ${tmpl.noteLowName}..${tmpl.noteHighName})."
                            Toast.makeText(context, statusMessage, Toast.LENGTH_SHORT).show()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00897B)),
                        modifier = Modifier.fillMaxWidth().height(36.dp)
                    ) {
                        Text(
                            "🎯 Normalizar para CMaj7 + Enquadrar Limites (${tmpl.noteLowName}..${tmpl.noteHighName})",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    // Humanizador de Batida de Violão (AcGuitar Strum Delay)
                    Button(
                        onClick = {
                            val count = OmbStylemakerToolkit.applyGuitarStrumHumanization(
                                track = track,
                                loopLengthTicks = MidiRhythmState.getTotalTicks()
                            )
                            statusMessage = if (count > 0) {
                                "🎸 Strum OMB10 aplicado em $count acordes (+40 ticks @ 1920 PPQN e -2 vel por corda)!"
                            } else {
                                "Nenhum acorde de 3+ notas simultâneas encontrado em ${track.name} para aplicar Strum."
                            }
                            Toast.makeText(context, statusMessage, Toast.LENGTH_SHORT).show()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE65100)),
                        modifier = Modifier.fillMaxWidth().height(36.dp)
                    ) {
                        Text(
                            "🎸 Humanizar Batida de Violão (OMB Strum +2 ticks / -2 vel)",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                } else if (selectedTab == 1 && track != null) {
                    Text(
                        "Importe qualquer faixa (Bateria, Baixo, Violão, Metais) de um arquivo .STY, .MID ou .TRK (OMB trackfile) com conversão automática para 1920 PPQN:",
                        fontSize = 11.sp,
                        color = Color(0xFFB0BEC5)
                    )
                    Button(
                        onClick = {
                            filePickerLauncher.launch(arrayOf("*/*"))
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1565C0)),
                        modifier = Modifier.fillMaxWidth().height(36.dp)
                    ) {
                        Text("📂 Escolher Arquivo .STY / .MID / .TRK para Importar Faixa", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }

                    if (importedCandidates.isNotEmpty()) {
                        Text(
                            "Faixas disponíveis em $importedFileName (toque para importar em ${track.name}):",
                            fontSize = 10.sp,
                            color = Color(0xFF80D8FF),
                            fontWeight = FontWeight.Bold
                        )
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().height(230.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(importedCandidates) { cand ->
                                Card(
                                    onClick = {
                                        OmbStylemakerToolkit.importCandidateIntoTrack(
                                            candidate = cand,
                                            targetTrack = track,
                                            loopLengthTicks = MidiRhythmState.getTotalTicks()
                                        )
                                        MidiRhythmState.applyTrackVoice(track, force = true)
                                        statusMessage = "✅ Importado \"${cand.trackLabel}\" (${cand.noteCount} notas) para ${track.name}!"
                                        Toast.makeText(context, statusMessage, Toast.LENGTH_SHORT).show()
                                    },
                                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(cand.trackLabel, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                            Text(
                                                "${cand.noteCount} notas • Prog ${cand.program} (Bank ${cand.bankMsb}/${cand.bankLsb}) • Vol ${cand.volume}",
                                                fontSize = 9.sp,
                                                color = Color(0xFF90CAF9)
                                            )
                                        }
                                        Text(
                                            "IMPORTAR",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFF00E676)
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else if (selectedTab == 2 && track != null) {
                    Text(
                        "Catálogo Oficial de Blocos Musicais do Stylemaker One Man Band 10 (já em CMaj7 e 1920 PPQN):",
                        fontSize = 11.sp,
                        color = Color(0xFFB0BEC5)
                    )
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().height(270.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        items(OmbStylemakerToolkit.OFFICIAL_OMB10_BLOCKS) { block ->
                            Card(
                                onClick = {
                                    val targetTrk = MidiRhythmState.tracks.firstOrNull { it.channel == block.targetChannel1Based } ?: track
                                    OmbStylemakerToolkit.applyOfficialOmbBlockToTrack(
                                        block = block,
                                        targetTrack = targetTrk,
                                        loopLengthTicks = MidiRhythmState.getTotalTicks()
                                    )
                                    MidiRhythmState.applyTrackVoice(targetTrk, force = true)
                                    statusMessage = "✅ Bloco OMB10 \"${block.name}\" aplicado em ${targetTrk.name} (CH ${targetTrk.channel})!"
                                    Toast.makeText(context, statusMessage, Toast.LENGTH_SHORT).show()
                                },
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = block.name,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFF80D8FF)
                                        )
                                        Text(
                                            text = "${block.sectionCategory} • CH ${block.targetChannel1Based}",
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFFFFD54F)
                                        )
                                    }
                                    Text(
                                        text = block.description,
                                        fontSize = 10.sp,
                                        color = Color(0xFFCFD8DC)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Fechar")
            }
        },
        containerColor = Color(0xFF0F172A),
        titleContentColor = Color.White,
        textContentColor = Color.White
    )
}
