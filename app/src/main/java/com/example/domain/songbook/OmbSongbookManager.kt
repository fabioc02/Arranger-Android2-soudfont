package com.example.domain.songbook

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.MidiRhythmState
import com.example.MidiState
import com.example.domain.arranger.ArrangerCommand
import com.example.domain.models.StyleSection
import com.example.domain.preset.MultiVoicePresetBank
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class OmbSongEntry(
    val id: String,
    val title: String,
    val artist: String = "",
    val styleName: String = "",
    val stylePath: String = "",
    val initialSectionName: String = "MainA",
    val bpm: Int = 120,
    val multiVoiceId: Int = 36, // 1..42 (ex: 36 = Piano, 40 = Piano + strings)
    val leadSheetText: String
) {
    val initialSection: StyleSection
        get() = StyleSection.entries.firstOrNull { it.name.equals(initialSectionName, ignoreCase = true) }
            ?: StyleSection.MainA
}

enum class LeadSheetLineType {
    SECTION_HEADER,
    CHORD_LINE,
    LYRIC_LINE
}

data class LeadSheetParsedLine(
    val lineIndex: Int,
    val text: String,
    val type: LeadSheetLineType
)

data class SongbookChordBar(
    val barIndex: Int,
    val chordSymbol: String,
    val sectionHint: StyleSection? = null,
    val midiNotes: List<Int>
)

data class OmbStyleBrowserItem(
    val id: String,
    val name: String,
    val category: String,
    val formatBadge: String, // "SFF1 (Ctab)" ou "SFF2 (Ctb2 GE)"
    val defaultBpm: Int,
    val timeSignature: String = "4/4",
    val description: String,
    val isBuiltIn: Boolean = true,
    val localFilePath: String = ""
)

/**
 * Gerenciador Oficial do Modo `Songs / Lyrics & Chords` (Cifra de Palco e Karaoke - `omb.cfg` + `live.htm` do One Man Band 11.0)
 * e do `Style Browser` (Navegador de Estilos SFF1 e SFF2 `Ctb2`).
 */
object OmbSongbookManager {

    val songs = mutableStateListOf<OmbSongEntry>()
    var selectedSongId by mutableStateOf<String?>(null)
    var fontSizeSp by mutableIntStateOf(16)
    var autoScrollEnabled by mutableStateOf(false)
    var autoScrollSpeed by mutableIntStateOf(3) // 1..10
    var autoPlayChordsEnabled by mutableStateOf(true)

    val styleBrowserItems = mutableStateListOf<OmbStyleBrowserItem>()
    val favoriteStyleIds = mutableStateListOf<String>()
    var selectedStyleCategory by mutableStateOf("Todos")
    var styleSearchQuery by mutableStateOf("")

    private var isInitialized = false

    val builtInOmbStyles = listOf(
        OmbStyleBrowserItem(
            id = "builtin_8beat_ballad",
            name = "8BeatBallad.sty",
            category = "Ballad & Pop",
            formatBadge = "SFF2 (Ctb2 GE)",
            defaultBpm = 74,
            description = "Balada Pop/Piano 8-Beat com Violão Dedilhado (SFF2 Guitar Edition), Strings Pad e Baixo Fingered."
        ),
        OmbStyleBrowserItem(
            id = "builtin_bossa_nova",
            name = "BossaNova.sty",
            category = "Latin & Brazil",
            formatBadge = "SFF2 (Ctb2 GE)",
            defaultBpm = 126,
            description = "Bossa Nova Brasileira autêntica com Violão Nylon sincopado (Strum 40t), Piano Rhodes e Baixo Acústico."
        ),
        OmbStyleBrowserItem(
            id = "builtin_bigband_swing",
            name = "BigBandSwing.sty",
            category = "Jazz & Swing",
            formatBadge = "SFF1 (Ctab)",
            defaultBpm = 122,
            description = "Swing Jazz Clássico estilo Frank Sinatra com Walking Bass (NTT BassLine), Brass Section e Jazz Guitar."
        ),
        OmbStyleBrowserItem(
            id = "builtin_pop_ballad",
            name = "PopBallad.sty",
            category = "Sertanejo & Ballad",
            formatBadge = "SFF2 (Ctb2 GE)",
            defaultBpm = 76,
            description = "Balada Romântica / Sertanejo Universitário com Violão Aço Strum, Pad Warm Strings e Fill-Ins dinâmicos."
        ),
        OmbStyleBrowserItem(
            id = "builtin_funk_clavinet",
            name = "FunkGroove120.sty",
            category = "Funk & Soul",
            formatBadge = "SFF2 (Ctb2 GE)",
            defaultBpm = 120,
            description = "Groove Funk 120 BPM extraído dos blocos oficiais do Stylemaker OMB 10/11 (Clavinet Funky + Slap Bass)."
        ),
        OmbStyleBrowserItem(
            id = "builtin_spanish_guitar",
            name = "SpanishRumba120.sty",
            category = "Latin & Brazil",
            formatBadge = "SFF2 (Ctb2 GE)",
            defaultBpm = 120,
            description = "Rumba Flamenca / Spanish Guitar 120 BPM com palhetada flamenca SFF2 Ctb2, Marimba e Percussão Latina."
        )
    )

    private val defaultOmb11Songs = listOf(
        OmbSongEntry(
            id = "omb11_song_1",
            title = "Let It Be (Stage Ballad)",
            artist = "The Beatles",
            styleName = "8BeatBallad.sty",
            initialSectionName = "MainA",
            bpm = 74,
            multiVoiceId = 40, // Piano + strings
            leadSheetText = """
                [Intro]
                C           G           Am          F
                C           G           F           C

                [Verso 1 - Main A]
                C                    G
                When I find myself in times of trouble
                Am                   Fmaj7
                Mother Mary comes to me
                C                    G              F           C
                Speaking words of wisdom, let it be
                C                    G
                And in my hour of darkness
                Am                        Fmaj7
                She is standing right in front of me
                C                    G              F           C
                Speaking words of wisdom, let it be

                [Refrão - Main B]
                Am          G           F           C
                Let it be, let it be, let it be, let it be
                C                    G              F           C
                Whisper words of wisdom, let it be
            """.trimIndent()
        ),
        OmbSongEntry(
            id = "omb11_song_2",
            title = "Garota de Ipanema (Bossa Nova)",
            artist = "Tom Jobim & Vinicius",
            styleName = "BossaNova.sty",
            initialSectionName = "MainA",
            bpm = 126,
            multiVoiceId = 28, // Jazz guit + pad
            leadSheetText = """
                [Parte A - Main A]
                Fmaj7                        G7
                Olha que coisa mais linda, mais cheia de graça
                Gm7                          Gb7
                É ela menina que vem e que passa
                Fmaj7                Gb7          Fmaj7      G7
                Num doce balanço a caminho do mar

                Fmaj7                        G7
                Moça do corpo dourado do sol de Ipanema
                Gm7                          Gb7
                O seu balançado é mais que um poema
                Fmaj7                Gb7          Fmaj7      Fmaj7
                É a coisa mais linda que eu já vi passar

                [Ponte - Main B]
                Gbmaj7                       B7
                Ah, por que estou tão sozinho?
                F#m7                         D7
                Ah, por que tudo é tão triste?
                Gm7                          Eb7
                Ah, a beleza que existe
                Am7              D7          Gm7         C7
                A beleza que não é só minha, que também passa sozinha
            """.trimIndent()
        ),
        OmbSongEntry(
            id = "omb11_song_3",
            title = "Fly Me To The Moon (Swing Jazz)",
            artist = "Frank Sinatra",
            styleName = "BigBandSwing.sty",
            initialSectionName = "MainB",
            bpm = 122,
            multiVoiceId = 16, // Brass section
            leadSheetText = """
                [Verso - Main B]
                Am7             Dm7         G7              Cmaj7
                Fly me to the moon, let me play among the stars
                Fmaj7           Bm7b5       E7              Am7
                Let me see what spring is like on a-Jupiter and Mars
                Dm7             G7          Cmaj7           Am7
                In other words, hold my hand
                Dm7             G7          Cmaj7           E7
                In other words, baby, kiss me

                [Clímax - Main C]
                Am7             Dm7         G7              Cmaj7
                Fill my heart with song and let me sing forevermore
                Fmaj7           Bm7b5       E7              Am7
                You are all I long for, all I worship and adore
                Dm7             G7          Em7             A7
                In other words, please be true
                Dm7             G7          C6              C6
                In other words, I love you
            """.trimIndent()
        ),
        OmbSongEntry(
            id = "omb11_song_4",
            title = "Evidências (Sertanejo / Balada)",
            artist = "Chitãozinho & Xororó",
            styleName = "PopBallad.sty",
            initialSectionName = "MainA",
            bpm = 76,
            multiVoiceId = 5, // Strings + horns
            leadSheetText = """
                [Intro]
                E           Eaug        A           B7
                E           B           C#m7        B7

                [Verso 1 - Main A]
                E                              B
                Quando eu digo que deixei de te amar
                C#m7                           G#m7
                É porque eu te amo
                A                              E
                Quando eu digo que não quero mais você
                F#m7                           B7
                É porque eu te quero

                [Pré-Refrão - Main B]
                C#m7                           G#m7
                Eu tenho medo de te dar meu coração
                A                              E
                E confessar que eu estou em tuas mãos
                F#m7             G#m7          A              B7
                Mas não posso imaginar o que vai ser de mim se eu te perder um dia

                [Refrão - Main C]
                E                    G#m7              C#m7        E7
                E nessa loucura de dizer que não te quero
                A                    Am6               E           C#m7
                Vou negando as aparências, disfarçando as evidências
                F#m7                 B7                E           B7
                Mas pra que viver fingindo se eu não posso enganar meu coração?
            """.trimIndent()
        )
    )

    fun ensureInitialized(context: Context) {
        if (isInitialized) {
            refreshUserStyles(context)
            return
        }
        isInitialized = true
        loadFromDisk(context)
        if (songs.isEmpty()) {
            songs.addAll(defaultOmb11Songs)
            selectedSongId = songs.firstOrNull()?.id
            saveToDisk(context)
        } else if (selectedSongId == null) {
            selectedSongId = songs.firstOrNull()?.id
        }
        refreshUserStyles(context)
    }

    fun refreshUserStyles(context: Context) {
        styleBrowserItems.clear()
        styleBrowserItems.addAll(builtInOmbStyles)
        val stylesDir = File(context.filesDir, "styles").apply { mkdirs() }
        val styFiles = (stylesDir.listFiles()?.toList() ?: emptyList()) +
            (context.filesDir.listFiles()?.filter { it.name.endsWith(".sty", ignoreCase = true) || it.name.endsWith(".prs", ignoreCase = true) || it.name.endsWith(".sst", ignoreCase = true) } ?: emptyList())
        styFiles.distinctBy { it.name.lowercase() }.forEach { file ->
            if (styleBrowserItems.none { it.name.equals(file.name, ignoreCase = true) }) {
                var isSff2 = false
                var detectedBpm = com.example.domain.preset.UserPresetBankManager.getSavedBpmForStyleOrNull(context, file.name)?.let { kotlin.math.round(it).toInt() }
                try {
                    val bytes = file.readBytes()
                    val latin = String(bytes, Charsets.ISO_8859_1)
                    isSff2 = latin.contains("Ctb2") || latin.contains("SFF2")
                    if (detectedBpm == null) {
                        for (idx in 0 until (bytes.size - 5)) {
                            if ((bytes[idx].toInt() and 0xFF) == 0xFF &&
                                (bytes[idx + 1].toInt() and 0xFF) == 0x51 &&
                                (bytes[idx + 2].toInt() and 0xFF) == 0x03
                            ) {
                                val micros = ((bytes[idx + 3].toInt() and 0xFF) shl 16) or
                                    ((bytes[idx + 4].toInt() and 0xFF) shl 8) or
                                    (bytes[idx + 5].toInt() and 0xFF)
                                if (micros in 200_000..3_000_000) {
                                    detectedBpm = kotlin.math.round(60_000_000.0 / micros.toDouble()).toInt().coerceIn(20, 300)
                                    break
                                }
                            }
                        }
                    }
                } catch (_: Exception) { }
                styleBrowserItems.add(
                    0,
                    OmbStyleBrowserItem(
                        id = "user_${file.name}",
                        name = file.name,
                        category = "Meus Estilos (.STY)",
                        formatBadge = if (isSff2) "SFF2 (Ctb2 GE)" else "SFF1 (Ctab)",
                        defaultBpm = detectedBpm ?: 120,
                        description = "Arquivo .STY importado pelo usuário (${file.length() / 1024} KB)",
                        isBuiltIn = false,
                        localFilePath = file.absolutePath
                    )
                )
            }
        }
    }

    fun saveImportedStyToBrowser(context: Context, fileName: String, bytes: ByteArray): File {
        val stylesDir = File(context.filesDir, "styles").apply { mkdirs() }
        val cleanName = if (fileName.endsWith(".sty", ignoreCase = true)) fileName else "$fileName.sty"
        val outFile = File(stylesDir, cleanName)
        outFile.writeBytes(bytes)
        refreshUserStyles(context)
        return outFile
    }

    fun toggleFavoriteStyle(styleId: String) {
        if (favoriteStyleIds.contains(styleId)) {
            favoriteStyleIds.remove(styleId)
        } else {
            favoriteStyleIds.add(styleId)
        }
    }

    /**
     * Carrega um item do Style Browser (seja um `.sty` salvo pelo usuário ou um estilo Built-in OMB 11.0 SFF1/SFF2)
     * e retorna um `StyFile` completo pronto para tocar com todas as seções (Intro A, Main A..D, Fill In AA..DD, Ending A).
     */
    fun loadOrBuildStyFile(context: Context, item: OmbStyleBrowserItem): com.example.domain.models.StyFile {
        if (!item.isBuiltIn && item.localFilePath.isNotBlank()) {
            val f = File(item.localFilePath)
            if (f.exists() && f.canRead()) {
                return com.example.data.parser.StyReader().read(f.readBytes(), f.name)
            }
        }
        return buildEmbeddedOmbStyle(item)
    }

    private fun buildEmbeddedOmbStyle(item: OmbStyleBrowserItem): com.example.domain.models.StyFile {
        val ppq = 1920
        val barTicks = ppq * 4L // 7680L
        val isBossa = item.id.contains("bossa") || item.id.contains("spanish")
        val isSwing = item.id.contains("swing")
        val isFunk = item.id.contains("funk")

        val casmRules = listOf(
            // Ch 10 (index 9): Drums (Bypass transposition)
            com.example.domain.models.CasmChannel(
                sourceChannel = 9,
                destChannel = 9,
                partName = "Rhythm1",
                ntr = com.example.domain.models.NTR.ROOT_FIXED,
                ntt = com.example.domain.models.NTT.BYPASS,
                isBassOn = false,
                sourceChordRoot = "C",
                sourceChordType = "Maj7",
                retriggerRule = com.example.domain.models.RTR.STOP
            ),
            // Ch 11 (index 10): Bass (Root Transposition + BassOn)
            com.example.domain.models.CasmChannel(
                sourceChannel = 10,
                destChannel = 10,
                partName = "Bass",
                ntr = com.example.domain.models.NTR.ROOT_TRANS,
                ntt = com.example.domain.models.NTT.BASS,
                isBassOn = true,
                sourceChordRoot = "C",
                sourceChordType = "Maj7",
                noteLowLimit = 28,
                noteHighLimit = 59,
                retriggerRule = com.example.domain.models.RTR.PITCH_SHIFT_TO_ROOT
            ),
            // Ch 12 (index 11): Chord 1 Guitar/EPiano
            com.example.domain.models.CasmChannel(
                sourceChannel = 11,
                destChannel = 11,
                partName = "Chord1",
                ntr = if (item.formatBadge.startsWith("SFF2")) com.example.domain.models.NTR.GUITAR else com.example.domain.models.NTR.ROOT_FIXED,
                ntt = com.example.domain.models.NTT.CHORD,
                isBassOn = false,
                sourceChordRoot = "C",
                sourceChordType = "Maj7",
                noteLowLimit = 48,
                noteHighLimit = 79,
                retriggerRule = com.example.domain.models.RTR.RETRIGGER
            ),
            // Ch 13 (index 12): Chord 2 Piano/Guitar
            com.example.domain.models.CasmChannel(
                sourceChannel = 12,
                destChannel = 12,
                partName = "Chord2",
                ntr = com.example.domain.models.NTR.ROOT_FIXED,
                ntt = com.example.domain.models.NTT.CHORD,
                isBassOn = false,
                sourceChordRoot = "C",
                sourceChordType = "Maj7",
                noteLowLimit = 52,
                noteHighLimit = 84,
                retriggerRule = com.example.domain.models.RTR.PITCH_SHIFT
            ),
            // Ch 14 (index 13): Pad Strings/Warm Pad
            com.example.domain.models.CasmChannel(
                sourceChannel = 13,
                destChannel = 13,
                partName = "Pad",
                ntr = com.example.domain.models.NTR.ROOT_FIXED,
                ntt = com.example.domain.models.NTT.CHORD,
                isBassOn = false,
                sourceChordRoot = "C",
                sourceChordType = "Maj7",
                noteLowLimit = 55,
                noteHighLimit = 88,
                retriggerRule = com.example.domain.models.RTR.PITCH_SHIFT
            ),
            // Ch 15 (index 14): Phrase 1 Brass/Lead
            com.example.domain.models.CasmChannel(
                sourceChannel = 14,
                destChannel = 14,
                partName = "Phrase1",
                ntr = com.example.domain.models.NTR.ROOT_TRANS,
                ntt = com.example.domain.models.NTT.MELODY,
                isBassOn = false,
                sourceChordRoot = "C",
                sourceChordType = "Maj7",
                noteLowLimit = 60,
                noteHighLimit = 91,
                retriggerRule = com.example.domain.models.RTR.PITCH_SHIFT
            )
        )

        fun buildSectionData(sec: StyleSection, densityLevel: Int, isFill: Boolean): com.example.domain.models.SectionData {
            val tracksMap = mutableMapOf<Int, com.example.domain.models.StyleTrack>()

            // 1. Drums (Channel index 9)
            val drumEvents = mutableListOf<com.example.domain.models.MidiEvent>()
            val totalEighths = 8
            for (step in 0 until totalEighths) {
                val tick = step * (ppq / 2L)
                // Hi-Hat or Ride
                val hatNote = if (densityLevel >= 3) 51 else 42
                drumEvents.add(com.example.domain.models.MidiEvent.NoteOn(tick, 9, hatNote, if (step % 2 == 0) 92 else 72))
                drumEvents.add(com.example.domain.models.MidiEvent.NoteOff(tick + 480L, 9, hatNote, 0))

                // Kick on 1 and 3 (or syncopated Bossa/Funk)
                if (step == 0 || step == 4 || (isBossa && step == 3) || (isFunk && step == 5)) {
                    drumEvents.add(com.example.domain.models.MidiEvent.NoteOn(tick, 9, 36, 108))
                    drumEvents.add(com.example.domain.models.MidiEvent.NoteOff(tick + 720L, 9, 36, 0))
                }
                // Snare / Rimshot on 2 and 4
                if (step == 2 || step == 6) {
                    val snareNote = if (isBossa && densityLevel <= 2) 37 else 38
                    drumEvents.add(com.example.domain.models.MidiEvent.NoteOn(tick, 9, snareNote, 100))
                    drumEvents.add(com.example.domain.models.MidiEvent.NoteOff(tick + 720L, 9, snareNote, 0))
                }
                if (isFill && step >= 4) {
                    val tom = when (step) { 4 -> 48; 5 -> 47; 6 -> 45; else -> 43 }
                    drumEvents.add(com.example.domain.models.MidiEvent.NoteOn(tick, 9, tom, 112))
                    drumEvents.add(com.example.domain.models.MidiEvent.NoteOff(tick + 640L, 9, tom, 0))
                }
            }
            if (isFill || sec == StyleSection.IntroA || sec == StyleSection.EndingA) {
                drumEvents.add(com.example.domain.models.MidiEvent.NoteOn(0L, 9, 49, 110))
                drumEvents.add(com.example.domain.models.MidiEvent.NoteOff(1600L, 9, 49, 0))
            }
            tracksMap[9] = com.example.domain.models.StyleTrack(drumEvents.size, drumEvents.sortedBy { it.tick })

            // 2. Bass in CMaj7 (Channel index 10)
            val bassProg = when {
                isSwing -> 32 // Acoustic Bass
                isFunk -> 36  // Slap Bass 1
                else -> 33    // Fingered Bass
            }
            val bassEvents = mutableListOf<com.example.domain.models.MidiEvent>(
                com.example.domain.models.MidiEvent.ProgramChange(0L, 10, bassProg)
            )
            val bassPattern = if (isSwing) {
                listOf(Triple(0L, 36, 1760L), Triple(1920L, 40, 1760L), Triple(3840L, 43, 1760L), Triple(5760L, 47, 1760L))
            } else if (isBossa) {
                listOf(Triple(0L, 36, 2720L), Triple(2880L, 43, 880L), Triple(3840L, 43, 2720L), Triple(6720L, 36, 880L))
            } else {
                listOf(Triple(0L, 36, 1760L), Triple(2880L, 43, 880L), Triple(3840L, 36, 1760L), Triple(5760L, 43, 1760L))
            }
            for ((t, pitch, dur) in bassPattern) {
                bassEvents.add(com.example.domain.models.MidiEvent.NoteOn(t, 10, pitch, (88 + densityLevel * 5).coerceAtMost(120)))
                bassEvents.add(com.example.domain.models.MidiEvent.NoteOff((t + dur).coerceAtMost(barTicks - 16), 10, pitch, 0))
            }
            tracksMap[10] = com.example.domain.models.StyleTrack(bassEvents.size, bassEvents.sortedBy { it.tick })

            // 3. Chord 1 Guitar Strum / Clavinet in CMaj7 (C4=60, E4=64, G4=67, B4=71) (Channel index 11)
            val ch1Prog = when {
                isBossa -> 24 // Nylon Guitar
                isFunk -> 7   // Clavinet
                isSwing -> 26 // Jazz Guitar
                else -> 25    // Steel Guitar
            }
            val ch1Events = mutableListOf<com.example.domain.models.MidiEvent>(
                com.example.domain.models.MidiEvent.ProgramChange(0L, 11, ch1Prog)
            )
            val strumHits = if (densityLevel >= 2) listOf(0L, 1920L, 2880L, 4800L, 5760L) else listOf(0L, 3840L)
            val chordPitches = intArrayOf(60, 64, 67, 71)
            for (hitTick in strumHits) {
                chordPitches.forEachIndexed { idx, pitch ->
                    val onTick = (hitTick + idx * 40L).coerceAtMost(barTicks - 120)
                    val offTick = (hitTick + 1520L).coerceAtMost(barTicks - 16)
                    val vel = (82 + densityLevel * 4 - idx * 2).coerceIn(50, 115)
                    ch1Events.add(com.example.domain.models.MidiEvent.NoteOn(onTick, 11, pitch, vel))
                    ch1Events.add(com.example.domain.models.MidiEvent.NoteOff(offTick, 11, pitch, 0))
                }
            }
            tracksMap[11] = com.example.domain.models.StyleTrack(ch1Events.size, ch1Events.sortedBy { it.tick })

            // 4. Chord 2 Piano / EPiano (Channel index 12)
            val ch2Prog = if (isBossa || isFunk) 4 else 0
            val ch2Events = mutableListOf<com.example.domain.models.MidiEvent>(
                com.example.domain.models.MidiEvent.ProgramChange(0L, 12, ch2Prog)
            )
            val pianoBeats = if (densityLevel >= 3) listOf(0L, 1920L, 3840L, 5760L) else listOf(0L, 3840L)
            for (bt in pianoBeats) {
                for (pitch in intArrayOf(60, 64, 67, 71)) {
                    ch2Events.add(com.example.domain.models.MidiEvent.NoteOn(bt, 12, pitch, 76 + densityLevel * 4))
                    ch2Events.add(com.example.domain.models.MidiEvent.NoteOff((bt + 1680L).coerceAtMost(barTicks - 16), 12, pitch, 0))
                }
            }
            tracksMap[12] = com.example.domain.models.StyleTrack(ch2Events.size, ch2Events.sortedBy { it.tick })

            // 5. Pad Strings (Channel index 13) - active in Main B, C, D
            if (densityLevel >= 2) {
                val padEvents = mutableListOf<com.example.domain.models.MidiEvent>(
                    com.example.domain.models.MidiEvent.ProgramChange(0L, 13, 48) // Strings Ensemble 1
                )
                for (pitch in intArrayOf(60, 64, 67, 71)) {
                    padEvents.add(com.example.domain.models.MidiEvent.NoteOn(0L, 13, pitch, 68 + densityLevel * 5))
                    padEvents.add(com.example.domain.models.MidiEvent.NoteOff(barTicks - 24L, 13, pitch, 0))
                }
                tracksMap[13] = com.example.domain.models.StyleTrack(padEvents.size, padEvents.sortedBy { it.tick })
            }

            // 6. Phrase 1 Brass / Synth Lead (Channel index 14) - active in Main C, D & Intro/Ending
            if (densityLevel >= 3 || sec == StyleSection.IntroA || sec == StyleSection.EndingA) {
                val phrProg = if (isSwing) 61 else 50
                val phrEvents = mutableListOf<com.example.domain.models.MidiEvent>(
                    com.example.domain.models.MidiEvent.ProgramChange(0L, 14, phrProg)
                )
                val melodyNotes = listOf(Triple(0L, 72, 1680L), Triple(1920L, 71, 1680L), Triple(3840L, 67, 1680L), Triple(5760L, 64, 1680L))
                for ((t, p, d) in melodyNotes) {
                    phrEvents.add(com.example.domain.models.MidiEvent.NoteOn(t, 14, p, 84))
                    phrEvents.add(com.example.domain.models.MidiEvent.NoteOff((t + d).coerceAtMost(barTicks - 16), 14, p, 0))
                }
                tracksMap[14] = com.example.domain.models.StyleTrack(phrEvents.size, phrEvents.sortedBy { it.tick })
            }

            return com.example.domain.models.SectionData(
                name = sec.name,
                tracks = tracksMap,
                startTick = 0L,
                endTick = barTicks,
                exists = true
            )
        }

        val sections = mapOf(
            StyleSection.IntroA to buildSectionData(StyleSection.IntroA, densityLevel = 2, isFill = false),
            StyleSection.IntroB to buildSectionData(StyleSection.IntroB, densityLevel = 3, isFill = false),
            StyleSection.MainA to buildSectionData(StyleSection.MainA, densityLevel = 1, isFill = false),
            StyleSection.MainB to buildSectionData(StyleSection.MainB, densityLevel = 2, isFill = false),
            StyleSection.MainC to buildSectionData(StyleSection.MainC, densityLevel = 3, isFill = false),
            StyleSection.MainD to buildSectionData(StyleSection.MainD, densityLevel = 4, isFill = false),
            StyleSection.FillInAA to buildSectionData(StyleSection.FillInAA, densityLevel = 2, isFill = true),
            StyleSection.FillInBB to buildSectionData(StyleSection.FillInBB, densityLevel = 3, isFill = true),
            StyleSection.FillInCC to buildSectionData(StyleSection.FillInCC, densityLevel = 4, isFill = true),
            StyleSection.FillInDD to buildSectionData(StyleSection.FillInDD, densityLevel = 4, isFill = true),
            StyleSection.Break to buildSectionData(StyleSection.Break, densityLevel = 1, isFill = true),
            StyleSection.EndingA to buildSectionData(StyleSection.EndingA, densityLevel = 2, isFill = false),
            StyleSection.EndingB to buildSectionData(StyleSection.EndingB, densityLevel = 3, isFill = false)
        )

        val casmSegments = sections.keys.map { sec ->
            com.example.domain.models.CasmSection(name = sec.name, channels = casmRules)
        }

        return com.example.domain.models.StyFile(
            valid = true,
            name = item.name,
            filePath = item.localFilePath.ifBlank { "builtin://${item.id}" },
            fileSize = 24576L,
            formatVersion = if (item.formatBadge.startsWith("SFF2")) com.example.domain.models.StyFormatVersion.SFF2 else com.example.domain.models.StyFormatVersion.SFF1,
            defaultBpm = item.defaultBpm.toDouble(),
            timeSignature = item.timeSignature,
            ppq = ppq,
            tracksCount = 6,
            sections = sections,
            casm = com.example.domain.models.StyleCasm(valid = true, sections = casmSegments)
        )
    }

    fun getSelectedSong(): OmbSongEntry? {
        return songs.firstOrNull { it.id == selectedSongId } ?: songs.firstOrNull()
    }

    /**
     * Seleciona uma música do Songbook e aplica instantaneamente seu Estilo `.sty`, Variação Inicial,
     * `BPM` e `MultiVoice (1..148)` como no One Man Band 11.0!
     */
    fun selectAndApplySong(
        context: Context,
        song: OmbSongEntry,
        viewModel: com.example.domain.arranger.ArrangerViewModel? = null
    ) {
        selectedSongId = song.id

        // 1. Aplica BPM
        val clampedBpm = song.bpm.coerceIn(40, 260)
        MidiRhythmState.bpm = clampedBpm.toFloat()
        viewModel?.setBpm(clampedBpm.toFloat())

        // 2. Aplica MultiVoice (OMB 11 1..42 ou OMB 10 101..148)
        MultiVoicePresetBank.allPresets.firstOrNull { it.id == song.multiVoiceId }?.let { preset ->
            MultiVoicePresetBank.applyPreset(preset)
        }

        // 3. Carrega o estilo .sty vinculado (arquivo local ou built-in do catálogo)
        if (viewModel != null) {
            val matchedItem = styleBrowserItems.firstOrNull {
                it.name.equals(song.styleName, ignoreCase = true) ||
                    it.name.substringBeforeLast('.').equals(song.styleName.substringBeforeLast('.'), ignoreCase = true)
            }
            if (matchedItem != null) {
                val sty = loadOrBuildStyFile(context, matchedItem)
                viewModel.loadStyle(sty)
            } else if (song.stylePath.isNotBlank()) {
                val file = File(song.stylePath)
                if (file.exists() && file.canRead()) {
                    try {
                        val sty = com.example.data.parser.StyReader().read(file.readBytes(), file.name)
                        viewModel.loadStyle(sty)
                    } catch (_: Exception) {}
                }
            }
        }

        // 4. Seleciona a Variação Inicial (Main A..D)
        viewModel?.engine?.sendCommand(ArrangerCommand.ChangeSection(song.initialSection))
    }

    fun saveOrUpdateSong(context: Context, entry: OmbSongEntry) {
        val idx = songs.indexOfFirst { it.id == entry.id }
        if (idx >= 0) {
            songs[idx] = entry
        } else {
            songs.add(0, entry)
        }
        selectedSongId = entry.id
        saveToDisk(context)
    }

    fun deleteSong(context: Context, songId: String) {
        songs.removeAll { it.id == songId }
        if (selectedSongId == songId) {
            selectedSongId = songs.firstOrNull()?.id
        }
        saveToDisk(context)
    }

    /**
     * Converte uma cifra textual (ex: `"CMaj7"`, `"Am7"`, `"Dm7"`, `"G7"`, `"F#m7"`, `"Bb"`)
     * em notas MIDI na oitava da mão esquerda (36..59) para acionar o detector de acordes do Arranger Engine!
     */
    fun chordSymbolToLeftHandNotes(symbol: String): List<Int> {
        val clean = symbol.trim().trim('|', '(', ')', ',', ';').substringBefore('/')
        if (clean.isEmpty()) return listOf(48, 52, 55)
        val rootChar = clean[0].uppercaseChar()
        var pos = 1
        var accidental = 0
        if (pos < clean.length) {
            if (clean[pos] == '#') {
                accidental = 1
                pos++
            } else if (clean[pos] == 'b') {
                accidental = -1
                pos++
            }
        }
        val basePc = when (rootChar) {
            'C' -> 0
            'D' -> 2
            'E' -> 4
            'F' -> 5
            'G' -> 7
            'A' -> 9
            'B' -> 11
            else -> 0
        }
        val rootPc = (basePc + accidental + 12) % 12
        val rootMidi = 36 + rootPc // C2..B2 range in left-hand split
        val suffix = clean.substring(pos)

        val intervals = when {
            suffix.startsWith("m7b5", ignoreCase = true) || suffix.contains("dim", ignoreCase = true) -> listOf(0, 3, 6, 10)
            suffix.startsWith("maj7", ignoreCase = true) || suffix.startsWith("M7") -> listOf(0, 4, 7, 11)
            suffix.startsWith("m7", ignoreCase = true) || suffix.startsWith("min7", ignoreCase = true) -> listOf(0, 3, 7, 10)
            suffix.startsWith("m6", ignoreCase = true) -> listOf(0, 3, 7, 9)
            suffix.startsWith("m", ignoreCase = true) && !suffix.startsWith("maj", ignoreCase = true) -> listOf(0, 3, 7)
            suffix.startsWith("7sus", ignoreCase = true) -> listOf(0, 5, 7, 10)
            suffix.startsWith("sus4", ignoreCase = true) || suffix == "4" -> listOf(0, 5, 7)
            suffix.startsWith("aug", ignoreCase = true) || suffix.startsWith("5+") || suffix.startsWith("+") -> listOf(0, 4, 8)
            suffix.startsWith("6") -> listOf(0, 4, 7, 9)
            suffix.startsWith("7") || suffix.startsWith("9") || suffix.startsWith("13") -> listOf(0, 4, 7, 10)
            else -> listOf(0, 4, 7)
        }
        return intervals.map { (rootMidi + it).coerceIn(36, 54) }
    }

    /**
     * Extrai a Grade de Compassos Sincronizados (4 compassos por linha: `| CMaj7 | Am7 | Dm7 | G7 |`)
     * diretamente da cifra da música selecionada, detectando também marcadores de seção (`[Main A]`, `[Main B]`, etc.).
     */
    fun extractChordGridBars(rawText: String): List<SongbookChordBar> {
        val parsed = parseLeadSheetLines(rawText)
        val bars = mutableListOf<SongbookChordBar>()
        var pendingSection: StyleSection? = null

        for (line in parsed) {
            when (line.type) {
                LeadSheetLineType.SECTION_HEADER -> {
                    val lower = line.text.lowercase()
                    pendingSection = when {
                        lower.contains("intro") -> StyleSection.IntroA
                        lower.contains("main d") || lower.contains("clímax") -> StyleSection.MainD
                        lower.contains("main c") || lower.contains("refrão") -> StyleSection.MainC
                        lower.contains("main b") || lower.contains("ponte") || lower.contains("pré") -> StyleSection.MainB
                        lower.contains("main a") || lower.contains("verso") || lower.contains("parte a") -> StyleSection.MainA
                        lower.contains("ending") || lower.contains("final") -> StyleSection.EndingA
                        else -> null
                    }
                }
                LeadSheetLineType.CHORD_LINE -> {
                    val tokens = line.text.trim().split(Regex("\\s+"))
                        .map { it.trim('|', ',', ';') }
                        .filter { it.isNotBlank() && it != "/" && it != "-" }
                    for (token in tokens) {
                        bars.add(
                            SongbookChordBar(
                                barIndex = bars.size,
                                chordSymbol = token,
                                sectionHint = pendingSection,
                                midiNotes = chordSymbolToLeftHandNotes(token)
                            )
                        )
                        pendingSection = null
                    }
                }
                LeadSheetLineType.LYRIC_LINE -> {}
            }
        }
        if (bars.isEmpty()) {
            val fallback = listOf("CMaj7", "Am7", "Dm7", "G7")
            fallback.forEachIndexed { idx, sym ->
                bars.add(SongbookChordBar(idx, sym, if (idx == 0) StyleSection.MainA else null, chordSymbolToLeftHandNotes(sym)))
            }
        }
        return bars
    }

    /**
     * Classifica cada linha do Lead Sheet em:
     * - `SECTION_HEADER`: Linhas entre colchetes `[Intro]`, `[Refrão]`, etc.
     * - `CHORD_LINE`: Linhas compostas majoritariamente por cifras (ex: `C   G/B   Am7   Fmaj7`)
     * - `LYRIC_LINE`: Linhas de letra da música
     */
    fun parseLeadSheetLines(rawText: String): List<LeadSheetParsedLine> {
        val chordTokenRegex = Regex(
            "^[A-G](#|b)?(m|maj|min|dim|aug|sus|add|M)?(2|4|5|6|7|9|11|13)*(\\([#b+-]?\\d+\\))*([#b+-]\\d+)*(/[A-G](#|b)?)?$"
        )
        return rawText.lines().mapIndexed { idx, line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                LeadSheetParsedLine(idx, line, LeadSheetLineType.SECTION_HEADER)
            } else {
                val tokens = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() && it != "|" && it != "/" && it != "-" }
                val chordMatches = tokens.count { token ->
                    val clean = token.trim('|', '(', ')', ',', ';')
                    clean.isNotEmpty() && chordTokenRegex.matches(clean)
                }
                val isChordLine = tokens.isNotEmpty() &&
                    (chordMatches.toFloat() / tokens.size.toFloat() >= 0.65f)
                LeadSheetParsedLine(
                    lineIndex = idx,
                    text = line,
                    type = if (isChordLine) LeadSheetLineType.CHORD_LINE else LeadSheetLineType.LYRIC_LINE
                )
            }
        }
    }

    /**
     * Extrai Letras (Meta `0x05` Lyrics / `0x01` Text) e Acordes Yamaha XF (`FF 7F ... 43 7B 01`)
     * de arquivos `.mid`, `.kar` ou `.txt` para o formato de Cifra de Palco do One Man Band 11.0!
     */
    fun importLeadSheetFromBytes(fileName: String, bytes: ByteArray): Pair<String, String> {
        val cleanTitle = fileName.substringBeforeLast('.').replace('_', ' ').trim().ifBlank { "Nova Música" }
        // Verifica se é um arquivo SMF MIDI/KAR ("MThd")
        if (bytes.size >= 14 &&
            bytes[0] == 'M'.code.toByte() &&
            bytes[1] == 'T'.code.toByte() &&
            bytes[2] == 'h'.code.toByte() &&
            bytes[3] == 'd'.code.toByte()
        ) {
            val extracted = extractMidiKarLyricsAndXfChords(bytes)
            if (extracted.isNotBlank()) {
                return cleanTitle to extracted
            }
        }
        // Fallback texto puro (.txt / .chd / .lrc)
        val text = try {
            String(bytes, Charsets.UTF_8)
        } catch (_: Exception) {
            String(bytes, Charsets.ISO_8859_1)
        }
        return cleanTitle to text.replace("\r\n", "\n").trim()
    }

    private data class TimedToken(val tick: Long, val text: String, val isChord: Boolean)

    private fun extractMidiKarLyricsAndXfChords(bytes: ByteArray): String {
        val tokens = mutableListOf<TimedToken>()
        var pos = 0
        val n = bytes.size

        fun readU16(offset: Int): Int {
            return ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
        }

        fun readU32(offset: Int): Int {
            return ((bytes[offset].toInt() and 0xFF) shl 24) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)
        }

        if (n < 14) return ""
        val headerLen = readU32(4)
        pos = 8 + headerLen

        while (pos + 8 <= n) {
            val isMTrk = bytes[pos] == 'M'.code.toByte() &&
                bytes[pos + 1] == 'T'.code.toByte() &&
                bytes[pos + 2] == 'r'.code.toByte() &&
                bytes[pos + 3] == 'k'.code.toByte()
            val chunkLen = readU32(pos + 4).coerceAtLeast(0)
            val trackEnd = (pos + 8 + chunkLen).coerceAtMost(n)
            if (!isMTrk) {
                pos = trackEnd
                continue
            }

            var p = pos + 8
            var currentTick = 0L
            var runningStatus = 0

            fun readVlq(): Long {
                var value = 0L
                var count = 0
                while (p < trackEnd && count < 4) {
                    val b = bytes[p++].toInt() and 0xFF
                    value = (value shl 7) or (b and 0x7F).toLong()
                    if ((b and 0x80) == 0) break
                    count++
                }
                return value
            }

            while (p < trackEnd) {
                currentTick += readVlq()
                if (p >= trackEnd) break
                val statusByte = bytes[p].toInt() and 0xFF

                if (statusByte == 0xFF) {
                    p++
                    if (p >= trackEnd) break
                    val metaType = bytes[p++].toInt() and 0xFF
                    val len = readVlq().toInt().coerceAtLeast(0)
                    if (p + len > trackEnd) break
                    val data = bytes.copyOfRange(p, p + len)
                    p += len

                    if (metaType == 0x05 || metaType == 0x01) {
                        val str = String(data, Charsets.ISO_8859_1)
                        if (!str.startsWith("@") && !str.startsWith("%")) {
                            tokens.add(TimedToken(currentTick, str, isChord = false))
                        }
                    } else if (metaType == 0x7F && data.size >= 5) {
                        // Yamaha XF Chord Meta Event: 43 7B 01 <root> <type>
                        if ((data[0].toInt() and 0xFF) == 0x43 &&
                            (data[1].toInt() and 0xFF) == 0x7B &&
                            (data[2].toInt() and 0xFF) == 0x01
                        ) {
                            val chordName = decodeYamahaXfChord(
                                data[3].toInt() and 0xFF,
                                data[4].toInt() and 0xFF
                            )
                            if (chordName.isNotEmpty()) {
                                tokens.add(TimedToken(currentTick, chordName, isChord = true))
                            }
                        }
                    }
                } else if (statusByte == 0xF0 || statusByte == 0xF7) {
                    p++
                    val len = readVlq().toInt().coerceAtLeast(0)
                    p = (p + len).coerceAtMost(trackEnd)
                } else {
                    val effectiveStatus = if ((statusByte and 0x80) != 0) {
                        p++
                        runningStatus = statusByte
                        statusByte
                    } else {
                        runningStatus
                    }
                    val hi = effectiveStatus and 0xF0
                    val dataBytes = if (hi == 0xC0 || hi == 0xD0) 1 else 2
                    p = (p + dataBytes).coerceAtMost(trackEnd)
                }
            }
            pos = trackEnd
        }

        if (tokens.isEmpty()) return ""
        tokens.sortWith(compareBy<TimedToken> { it.tick }.thenByDescending { it.isChord })

        val sb = StringBuilder()
        var currentChordLine = StringBuilder()
        var currentLyricLine = StringBuilder()

        fun flushLine() {
            val cLine = currentChordLine.toString().trimEnd()
            val lLine = currentLyricLine.toString().trim()
            if (cLine.isNotBlank()) sb.appendLine(cLine)
            if (lLine.isNotBlank()) sb.appendLine(lLine)
            currentChordLine = StringBuilder()
            currentLyricLine = StringBuilder()
        }

        for (tk in tokens) {
            if (tk.isChord) {
                val targetCol = currentLyricLine.length
                while (currentChordLine.length < targetCol) {
                    currentChordLine.append(' ')
                }
                if (currentChordLine.isNotEmpty() && currentChordLine.last() != ' ') {
                    currentChordLine.append("  ")
                }
                currentChordLine.append(tk.text)
            } else {
                val raw = tk.text
                if (raw.contains('/') || raw.contains('\\') || raw.contains('\n') || raw.contains('\r')) {
                    val cleaned = raw.replace("/", "\n").replace("\\", "\n").replace("\r\n", "\n").replace("\r", "\n")
                    val parts = cleaned.split('\n')
                    parts.forEachIndexed { idx, part ->
                        currentLyricLine.append(part)
                        if (idx < parts.size - 1 || currentLyricLine.length > 52) {
                            flushLine()
                        }
                    }
                } else {
                    currentLyricLine.append(raw)
                    if (currentLyricLine.length > 56 && raw.endsWith(" ")) {
                        flushLine()
                    }
                }
            }
        }
        flushLine()
        return sb.toString().trim()
    }

    private fun decodeYamahaXfChord(rootByte: Int, typeByte: Int): String {
        val noteIndex = (rootByte and 0x0F).coerceIn(0, 12)
        val accidental = (rootByte shr 4) and 0x07
        val baseNote = when (noteIndex) {
            1 -> "C"
            2 -> "D"
            3 -> "E"
            4 -> "F"
            5 -> "G"
            6 -> "A"
            7 -> "B"
            else -> return ""
        }
        val accStr = when (accidental) {
            1, 2 -> "#"
            4, 5 -> "b"
            else -> ""
        }
        val suffix = when (typeByte and 0x3F) {
            0 -> ""
            1 -> "6"
            2 -> "Maj7"
            3 -> "Maj7(#11)"
            4 -> "add(9)"
            5 -> "Maj7(9)"
            6 -> "6(9)"
            7 -> "aug"
            8 -> "m"
            9 -> "m6"
            10 -> "m7"
            11 -> "m7b5"
            12 -> "m(9)"
            13 -> "m7(9)"
            14 -> "m7(11)"
            15 -> "mMaj7"
            16 -> "mMaj7(9)"
            17 -> "dim"
            18 -> "dim7"
            19 -> "7"
            20 -> "7sus4"
            21 -> "7b5"
            22 -> "7(9)"
            23 -> "7(#11)"
            24 -> "7(13)"
            25 -> "7(b9)"
            26 -> "7(b13)"
            27 -> "7(#9)"
            28 -> "Maj7aug"
            29 -> "7aug"
            30 -> "1+8"
            31 -> "1+5"
            32 -> "sus4"
            33 -> "1+2+5"
            else -> ""
        }
        return "$baseNote$accStr$suffix"
    }

    private fun getSongbookFile(context: Context): File {
        return File(context.filesDir, "omb11_songbook.json")
    }

    private fun saveToDisk(context: Context) {
        try {
            val arr = JSONArray()
            for (s in songs) {
                val obj = JSONObject().apply {
                    put("id", s.id)
                    put("title", s.title)
                    put("artist", s.artist)
                    put("styleName", s.styleName)
                    put("stylePath", s.stylePath)
                    put("initialSectionName", s.initialSectionName)
                    put("bpm", s.bpm)
                    put("multiVoiceId", s.multiVoiceId)
                    put("leadSheetText", s.leadSheetText)
                }
                arr.put(obj)
            }
            getSongbookFile(context).writeText(arr.toString(2))
        } catch (_: Exception) {}
    }

    private fun loadFromDisk(context: Context) {
        try {
            val f = getSongbookFile(context)
            if (!f.exists()) return
            val arr = JSONArray(f.readText())
            songs.clear()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                songs.add(
                    OmbSongEntry(
                        id = obj.optString("id", "song_$i"),
                        title = obj.optString("title", "Música ${i + 1}"),
                        artist = obj.optString("artist", ""),
                        styleName = obj.optString("styleName", ""),
                        stylePath = obj.optString("stylePath", ""),
                        initialSectionName = obj.optString("initialSectionName", "MainA"),
                        bpm = obj.optInt("bpm", 120),
                        multiVoiceId = obj.optInt("multiVoiceId", 36),
                        leadSheetText = obj.optString("leadSheetText", "")
                    )
                )
            }
        } catch (_: Exception) {}
    }
}
