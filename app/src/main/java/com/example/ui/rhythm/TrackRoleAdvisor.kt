package com.example.ui.rhythm

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.InstrumentDatabase
import com.example.RhythmTrack

/**
 * Guia Oficial e Validador Não-Bloqueante de Funções de Tracks (Canais 9..16)
 * nos 4 Motores de Arranjo (Yamaha SFF1/SFF2, Korg Pa, Ketron SD e Roland G8).
 *
 * Identifica para cada track (Ch 9 a Ch 16):
 * - Quais instrumentos são tradicionalmente gravados nela
 * - Qual regra de transposição (NTR / NTT / BassOn / Guitar Mode / Drum Mode) os motores aplicam
 * - Qual faixa de oitavas recomendada evita inversões estranhas (High Key & Note Low/High Limits)
 * - Emite apenas avisos educativos suaves (NUNCA bloqueia instrumentos ou notas fora do padrão).
 */
object TrackRoleAdvisor {

    data class TrackRoleSpec(
        val channel1Based: Int,
        val trackCode: String,
        val roleTitle: String,
        val typicalInstruments: String,
        val transpositionRuleSummary: String,
        val recommendedRecordingChord: String,
        val recommendedRangeLow: Int,
        val recommendedRangeHigh: Int,
        val recommendedRangeLabel: String,
        val engineBehaviorNotes: String,
        val expectsDrumKit: Boolean,
        val badgeColorHex: Long
    )

    data class TrackAdvisoryWarning(
        val title: String,
        val message: String,
        val tip: String
    )

    val ALL_TRACK_ROLES: List<TrackRoleSpec> = listOf(
        TrackRoleSpec(
            channel1Based = 9,
            trackCode = "CH 9 • RHY1 (Sub-Rhythm)",
            roleTitle = "Percussão & Bateria Auxiliar",
            typicalInstruments = "Congas, Bongôs, Timbales, Shakers, Pandeiro, Percussão Latina/Brasileira ou Kit Auxiliar",
            transpositionRuleSummary = "NTR: Root Fixed • NTT: Bypass (Sem Transposição Harmônica) • Drum Mode ON",
            recommendedRecordingChord = "Fixo (Mapa GM/XG de Percussão — não muda com os acordes)",
            recommendedRangeLow = 27,
            recommendedRangeHigh = 87,
            recommendedRangeLabel = "D#1 (27) .. D#6 (87) [Mapa Drum/Perc]",
            engineBehaviorNotes = "Nos 4 motores (Yamaha/Korg/Ketron/Roland), o Canal 9 ignora mudanças de acorde na mão esquerda para manter cada peça de percussão na sua tecla fixa.",
            expectsDrumKit = true,
            badgeColorHex = 0xFFC62828
        ),
        TrackRoleSpec(
            channel1Based = 10,
            trackCode = "CH 10 • RHY2 (Main Drums)",
            roleTitle = "Kit de Bateria Principal",
            typicalInstruments = "Standard Kit, Room Kit, Power Kit, Pop/Rock Kit, Brush Kit, Studio Kit (GM/XG/SF2)",
            transpositionRuleSummary = "NTR: Root Fixed • NTT: Bypass (Sem Transposição Harmônica) • Drum Mode ON",
            recommendedRecordingChord = "Fixo (Bumbo C1=36, Caixa D1=38, Chimbal F#1=42 / A#1=46)",
            recommendedRangeLow = 27,
            recommendedRangeHigh = 87,
            recommendedRangeLabel = "D#1 (27) .. D#6 (87) [Mapa GM/XG]",
            engineBehaviorNotes = "Canal universal de bateria. Suporta Round-Robin e Drum Setup por peça sem sofrer transposição de acordes.",
            expectsDrumKit = true,
            badgeColorHex = 0xFFB71C1C
        ),
        TrackRoleSpec(
            channel1Based = 11,
            trackCode = "CH 11 • BASS",
            roleTitle = "Contrabaixo (Acústico / Elétrico / Synth Bass)",
            typicalInstruments = "Finger Bass, Pick Bass, Acoustic Bass, Fretless, Slap Bass, Synth Bass (GM PC 32..39)",
            transpositionRuleSummary = "NTR: Root Trans • NTT: Bass (BassOn = SIM) • RTR: Pitch Shift to Root",
            recommendedRecordingChord = "Gravar em CMaj7 (ou C Maior): Tônica=C, 3ª=E, 5ª=G, 7ª=B",
            recommendedRangeLow = 28,
            recommendedRangeHigh = 55,
            recommendedRangeLabel = "E1 (28) .. G3 (55) • High Key: G",
            engineBehaviorNotes = "Segue a fundamental do acorde (ou o baixo invertido On-Bass / Dedilhado de Baixo da mão esquerda) e ajusta a 3ª/7ª automaticamente em acordes menores/dominantes.",
            expectsDrumKit = false,
            badgeColorHex = 0xFF2E7D32
        ),
        TrackRoleSpec(
            channel1Based = 12,
            trackCode = "CH 12 • CHD1 (Chord 1)",
            roleTitle = "Violão Base / Guitarra Rítmica (Base Principal)",
            typicalInstruments = "Nylon Guitar, Steel Guitar, Clean/Muted Guitar, Cavaquinho, Viola (GM PC 24..31)",
            transpositionRuleSummary = "NTR: Root Trans / Guitar • NTT: Chord • RTR: Pitch Shift",
            recommendedRecordingChord = "Gravar em CMaj7 (C3, E3, G3, B3) + Strum Delay opcional",
            recommendedRangeLow = 44,
            recommendedRangeHigh = 66,
            recommendedRangeLabel = "G#2 (44) .. F#4 (66) • High Key: F#",
            engineBehaviorNotes = "Ideal para levadas de violão/guitarra com batidas (Strum). Os motores mantêm o voicing fechado dentro da tessitura G#2..F#4 para evitar acordes agudos artificiais.",
            expectsDrumKit = false,
            badgeColorHex = 0xFF1565C0
        ),
        TrackRoleSpec(
            channel1Based = 13,
            trackCode = "CH 13 • CHD2 (Chord 2)",
            roleTitle = "Piano / Elétrico / Sanfona / Base Harmônica 2",
            typicalInstruments = "Acoustic Piano, Rhodes/EP, Clavinet, Organ, Accordion/Sanfona (GM PC 0..23)",
            transpositionRuleSummary = "NTR: Root Trans / Root Fixed • NTT: Chord • RTR: Pitch Shift",
            recommendedRecordingChord = "Gravar em CMaj7 (C3, E3, G3, B3)",
            recommendedRangeLow = 44,
            recommendedRangeHigh = 69,
            recommendedRangeLabel = "G#2 (44) .. A4 (69) • High Key: F#",
            engineBehaviorNotes = "Segunda base rítmico-harmônica (comping de piano, clavinet ou sanfona base). Converte as notas C-E-G-B para as notas exatas do acorde tocado.",
            expectsDrumKit = false,
            badgeColorHex = 0xFF0277BD
        ),
        TrackRoleSpec(
            channel1Based = 14,
            trackCode = "CH 14 • PAD",
            roleTitle = "Cordas (Strings) / Pad / Coral Sustentado",
            typicalInstruments = "Strings Ensemble, Warm Pad, Choir Aahs, Synth Strings, Slow Brass (GM PC 48..54, 88..95)",
            transpositionRuleSummary = "NTR: Root Trans / Root Fixed • NTT: Chord (Voice Leading Suave)",
            recommendedRecordingChord = "Gravar em CMaj7 com notas longas sustentadas (C3..E5)",
            recommendedRangeLow = 48,
            recommendedRangeHigh = 76,
            recommendedRangeLabel = "C3 (48) .. E5 (76) • High Key: G",
            engineBehaviorNotes = "Camada de sustentação contínua (tapete harmônico). Mantém encadeamento suave de vozes nas trocas de acordes sem saltos bruscos de oitava.",
            expectsDrumKit = false,
            badgeColorHex = 0xFF6A1B9A
        ),
        TrackRoleSpec(
            channel1Based = 15,
            trackCode = "CH 15 • PHR1 (Phrase 1)",
            roleTitle = "Metais (Brass) / Riff Melódico / Solo 1",
            typicalInstruments = "Brass Section, Trumpet, Sax, Trombone, Accordion Solo, Pluck/Koto (GM PC 56..79)",
            transpositionRuleSummary = "NTR: Root Trans • NTT: Melody / Melodic Minor (Intro/Ending)",
            recommendedRecordingChord = "Gravar em CMaj7 usando a escala de Dó Maior (C, D, E, F, G, A, B)",
            recommendedRangeLow = 52,
            recommendedRangeHigh = 84,
            recommendedRangeLabel = "E3 (52) .. C6 (84) • High Key: G",
            engineBehaviorNotes = "Para ataques de metais, convenções e frases melódicas. Com NTT: Melodia, notas de passagem (D, F, A) são preservadas na escala do novo acorde!",
            expectsDrumKit = false,
            badgeColorHex = 0xFFEF6C00
        ),
        TrackRoleSpec(
            channel1Based = 16,
            trackCode = "CH 16 • PHR2 (Phrase 2)",
            roleTitle = "Arpejo / Synth Lead / Guitarra Solo / Riff 2",
            typicalInstruments = "Synth Lead, Bell/Pluck Arpeggio, Overdrive/Distortion Guitar, Flute/Lead (GM PC 80..103)",
            transpositionRuleSummary = "NTR: Root Trans • NTT: Melody / Parallel • RTR: Retrigger / Pitch Shift",
            recommendedRecordingChord = "Gravar em CMaj7 (Escala/Arpejo de Dó Maior: E3..C6)",
            recommendedRangeLow = 52,
            recommendedRangeHigh = 84,
            recommendedRangeLabel = "E3 (52) .. C6 (84) • High Key: G",
            engineBehaviorNotes = "Ideal para arpejos rápidos, contracantos agudos e riffs de sintetizador ou guitarra solo sem embolar com os acordes graves.",
            expectsDrumKit = false,
            badgeColorHex = 0xFFD84315
        )
    )

    fun getRoleForChannel(channel1Based: Int): TrackRoleSpec {
        return ALL_TRACK_ROLES.firstOrNull { it.channel1Based == channel1Based }
            ?: ALL_TRACK_ROLES.last()
    }

    /**
     * Analisa de forma 100% não-bloqueante se o timbre ou as notas gravadas na track
     * fogem do padrão tradicional daquele canal nos motores de arranjo, retornando
     * uma dica amigável (ou null se estiver tudo dentro do padrão).
     */
    fun inspectTrackNonBlocking(track: RhythmTrack): TrackAdvisoryWarning? {
        val role = getRoleForChannel(track.channel)
        val sf = track.soundFontVoice
        val yVoice = InstrumentDatabase.instruments.find {
            it.msb == track.bankMsb && it.lsb == track.bankLsb && it.pc == track.program
        } ?: InstrumentDatabase.drumKits.find {
            it.msb == track.bankMsb && it.lsb == track.bankLsb && it.pc == track.program
        }

        val voiceName = (sf?.name ?: yVoice?.name ?: "").lowercase()
        val voiceCat = (sf?.category ?: yVoice?.category ?: "").lowercase()
        val isVoiceDrumLike = (sf != null && (sf.bank >= 120 || voiceCat.contains("bateria") || voiceCat.contains("drum") || voiceCat.contains("percuss") || voiceName.contains("kit") || voiceName.contains("drum"))) ||
            (sf == null && (track.bankMsb == 127 || track.bankMsb == 126 || voiceCat.contains("bateria") || voiceCat.contains("drum")))

        // Caso 1: Canal 9 ou 10 (Percussão/Bateria) usando instrumento melódico com DRUM desligado
        if (track.channel in 9..10 && (!track.isDrumTrack || !isVoiceDrumLike)) {
            if (!track.isDrumTrack) {
                return TrackAdvisoryWarning(
                    title = "💡 Dica de Track (${role.trackCode}): Modo Melódico em Canal de Bateria",
                    message = "O Canal ${track.channel} é tradicionalmente usado para ${role.roleTitle} (fixo, sem transposição), mas está com o modo DRUM desativado.",
                    tip = "Você pode usar livremente este instrumento aqui! Se quiser que ele siga os acordes da mão esquerda, prefira os canais CH 12..16; se for bateria/percussão, ative o botão 'DRUM'."
                )
            }
        }

        // Caso 2: Canal 11..16 (Melódico/Harmônico) marcado como DRUM ou com Kit de Bateria selecionado
        if (track.channel in 11..16 && (track.isDrumTrack || isVoiceDrumLike)) {
            return TrackAdvisoryWarning(
                title = "💡 Aviso Educativo (${role.trackCode}): Kit de Bateria em Canal Harmônico",
                message = "O Canal ${track.channel} (${role.roleTitle}) aplica regras de transposição harmônica (${role.transpositionRuleSummary}).",
                tip = "O instrumento não foi bloqueado, mas se as peças de bateria mudarem de nota ao trocar de acorde, ative o botão 'DRUM' nesta track ou use os canais CH 9 / CH 10."
            )
        }

        // Caso 3: Canal 11 (Bass) com instrumento muito agudo ou notas fora da região E1..G3
        if (track.channel == 11) {
            val isBassVoice = voiceName.contains("bass") || voiceName.contains("baixo") || voiceName.contains("baixon") ||
                voiceCat.contains("baixo") || voiceCat.contains("bass") || (sf == null && track.program in 32..39)
            if (!isBassVoice && voiceName.isNotBlank()) {
                return TrackAdvisoryWarning(
                    title = "💡 Dica de Instrumento (CH 11 • BASS): Timbre Não-Baixo Selecionado",
                    message = "O Canal 11 usa a tabela NTT: Bass (BassOn = SIM), projetada para linhas de Contrabaixo (${role.typicalInstruments}).",
                    tip = "Você pode manter '${sf?.name ?: yVoice?.name}' normalmente para efeitos criativos, ou escolher um timbre de Baixo para resposta ideal de fundamental e On-Bass."
                )
            }
        }

        // Caso 4: Verifica se há notas gravadas muito fora da região recomendada (apenas aviso educativo, sem bloquear!)
        if (!track.isDrumTrack && track.notes.isNotEmpty() && track.channel in 11..16) {
            val minNote = track.notes.minOf { it.note }
            val maxNote = track.notes.maxOf { it.note }
            if (minNote < role.recommendedRangeLow - 5 || maxNote > role.recommendedRangeHigh + 5) {
                return TrackAdvisoryWarning(
                    title = "💡 Dica de Tessitura (${role.trackCode}): Notas Fora da Oitava Padrão",
                    message = "Há notas gravadas entre MIDI $minNote..$maxNote, enquanto a faixa recomendada para ${role.roleTitle} é ${role.recommendedRangeLabel}.",
                    tip = "As notas continuam tocando normalmente! Se notar saltos de oitava ao trocar acordes, use o botão '🧩 OMB10 / MIX -> Normalizar Limites' para enquadrar na tessitura ideal."
                )
            }
        }

        return null
    }
}

/**
 * Barra recolhível (escondida por padrão para não poluir a interface) com:
 * 1. Identificação rápida do papel da Track selecionada (CH 9..16)
 * 2. Aviso suave não-bloqueante (somente quando o instrumento ou tessitura foge do padrão)
 * 3. Botão compacto "📘 Guia de Tracks (Ch 9-16)" que abre/fecha o mini-tutorial completo.
 */
@Composable
fun TrackRoleCollapsibleBanner(
    selectedTrack: RhythmTrack?,
    modifier: Modifier = Modifier
) {
    var showTutorialModal by remember { mutableStateOf(false) }
    var showInlineDetails by remember { mutableStateOf(false) }
    val isRecording = com.example.MidiRhythmState.isRecording

    // Nunca manter tutoriais ou dicas abertos atrapalhando durante a gravação!
    LaunchedEffect(isRecording) {
        if (isRecording) {
            showInlineDetails = false
            showTutorialModal = false
        }
    }

    val role = remember(selectedTrack?.channel) {
        selectedTrack?.let { TrackRoleAdvisor.getRoleForChannel(it.channel) }
    }
    val advisoryWarning = remember(
        selectedTrack?.channel,
        selectedTrack?.isDrumTrack,
        selectedTrack?.program,
        selectedTrack?.bankMsb,
        selectedTrack?.soundFontVoice?.id
    ) {
        selectedTrack?.let { TrackRoleAdvisor.inspectTrackNonBlocking(it) }
    }

    if (showTutorialModal && !isRecording) {
        TrackRoleTutorialDialog(
            currentChannel1Based = selectedTrack?.channel ?: 10,
            onDismiss = { showTutorialModal = false }
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Barra compacta de 1 linha (não polui a interface e nunca abre sozinha na gravação)
        Surface(
            color = Color(0xFF141C24),
            shape = RoundedCornerShape(6.dp),
            border = androidx.compose.foundation.BorderStroke(
                1.dp,
                if (advisoryWarning != null && !isRecording) Color(0xFFFFB300) else Color(0xFF263238)
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                if (!isRecording) {
                                    showInlineDetails = !showInlineDetails
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (role != null) {
                            Surface(
                                color = Color(role.badgeColorHex),
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Text(
                                    text = role.trackCode,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                            }
                            Text(
                                text = "${role.roleTitle} • ${role.recommendedRangeLabel}",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFCFD8DC),
                                maxLines = 1
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (showInlineDetails) {
                            Surface(
                                color = Color(0xFFB71C1C),
                                shape = RoundedCornerShape(4.dp),
                                modifier = Modifier.clickable { showInlineDetails = false }
                            ) {
                                Text(
                                    text = "✕ Fechar Dica",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        } else if (advisoryWarning != null && !isRecording) {
                            Surface(
                                color = Color(0xFFFF6F00).copy(alpha = 0.25f),
                                shape = RoundedCornerShape(4.dp),
                                modifier = Modifier
                                    .testTag("track_role_warning_badge")
                                    .clickable { showInlineDetails = !showInlineDetails }
                            ) {
                                Text(
                                    text = "⚠️ Dica de Papel",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFFFD54F),
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }

                        if (!isRecording) {
                            Surface(
                                color = Color(0xFF006064),
                                shape = RoundedCornerShape(4.dp),
                                modifier = Modifier
                                    .testTag("track_role_tutorial_button")
                                    .clickable { showTutorialModal = !showTutorialModal }
                            ) {
                                Text(
                                    text = "📘 Guia de Tracks (Ch 9-16)",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF80DEEA),
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }

                // Painel expansível SOMENTE sob demanda (escondido por padrão e fechado automaticamente ao gravar)
                AnimatedVisibility(visible = showInlineDetails && !isRecording && role != null) {
                    if (role != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .background(Color(0xFF0B1016), RoundedCornerShape(6.dp))
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "🎸 Instrumentos Típicos: ${role.typicalInstruments}",
                                    fontSize = 10.sp,
                                    color = Color(0xFF80D8FF),
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f)
                                )
                                Surface(
                                    color = Color(0xFFB71C1C),
                                    shape = RoundedCornerShape(4.dp),
                                    modifier = Modifier.clickable { showInlineDetails = false }
                                ) {
                                    Text(
                                        text = "✕ Fechar",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                text = "⚙️ Regra nos Motores (Yamaha/Korg/Ketron/Roland): ${role.transpositionRuleSummary}",
                                fontSize = 10.sp,
                                color = Color.White
                            )
                            Text(
                                text = "🎯 Como Gravar: ${role.recommendedRecordingChord} • Tessitura: ${role.recommendedRangeLabel}",
                                fontSize = 10.sp,
                                color = Color(0xFFA5D6A7)
                            )
                            Text(
                                text = "ℹ️ ${role.engineBehaviorNotes}",
                                fontSize = 9.sp,
                                color = Color(0xFFB0BEC5)
                            )

                            if (advisoryWarning != null) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp)
                                        .background(Color(0xFF3E2723).copy(alpha = 0.55f), RoundedCornerShape(5.dp))
                                        .border(1.dp, Color(0xFFFFB300).copy(alpha = 0.5f), RoundedCornerShape(5.dp))
                                        .padding(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = advisoryWarning.title,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFFFD54F)
                                    )
                                    Text(
                                        text = advisoryWarning.message,
                                        fontSize = 9.sp,
                                        color = Color(0xFFFFECB3)
                                    )
                                    Text(
                                        text = "✅ Livre (Não Bloqueado): ${advisoryWarning.tip}",
                                        fontSize = 9.sp,
                                        color = Color(0xFFA5D6A7),
                                        fontWeight = FontWeight.Medium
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
fun TrackRoleTutorialDialog(
    currentChannel1Based: Int,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        ),
        containerColor = Color(0xFF0F172A),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "📘 Guia Oficial das 8 Tracks (Canais 9 a 16)",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF00E5FF),
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB71C1C)),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Text("✕ Fechar", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    "Onde gravar cada instrumento para que os 4 motores (Yamaha, Korg, Ketron e Roland) transponham perfeitamente (Nenhum instrumento é bloqueado!)",
                    fontSize = 11.sp,
                    color = Color(0xFFB0BEC5)
                )
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(390.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(TrackRoleAdvisor.ALL_TRACK_ROLES) { spec ->
                    val isCurrent = spec.channel1Based == currentChannel1Based
                    Surface(
                        color = if (isCurrent) Color(0xFF1E293B) else Color(0xFF131B26),
                        shape = RoundedCornerShape(8.dp),
                        border = androidx.compose.foundation.BorderStroke(
                            width = if (isCurrent) 1.5.dp else 1.dp,
                            color = if (isCurrent) Color(0xFF00E5FF) else Color(0xFF263238)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    color = Color(spec.badgeColorHex),
                                    shape = RoundedCornerShape(4.dp)
                                ) {
                                    Text(
                                        text = spec.trackCode,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                if (isCurrent) {
                                    Text(
                                        text = "★ TRACK SELECIONADA",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color(0xFF00E5FF)
                                    )
                                }
                            }

                            Text(
                                text = spec.roleTitle,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Text(
                                text = "🎵 Instrumentos Típicos: ${spec.typicalInstruments}",
                                fontSize = 10.sp,
                                color = Color(0xFF80D8FF)
                            )
                            Text(
                                text = "⚙️ Regra do Motor: ${spec.transpositionRuleSummary}",
                                fontSize = 10.sp,
                                color = Color(0xFFFFD54F)
                            )
                            Text(
                                text = "🎯 Gravação & Tessitura: ${spec.recommendedRecordingChord} • ${spec.recommendedRangeLabel}",
                                fontSize = 10.sp,
                                color = Color(0xFFA5D6A7)
                            )
                            Text(
                                text = spec.engineBehaviorNotes,
                                fontSize = 9.sp,
                                color = Color(0xFFCFD8DC)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00ACC1))
            ) {
                Text("Fechar Guia", fontWeight = FontWeight.Bold)
            }
        }
    )
}
