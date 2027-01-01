package com.example.domain.arranger

import com.example.ArrangerEngineType
import com.example.MidiRhythmState
import com.example.MidiState
import com.example.RecordedNote
import com.example.RhythmTrack
import com.example.StyleSection
import com.example.data.parser.StyReader
import com.example.domain.ai.AiAppMusicalSnapshot
import com.example.domain.ai.AiApplyMode
import com.example.domain.ai.AiStyleSanitizerAndApplier
import com.example.domain.casm.CasmPlaybackEngine
import com.example.domain.midi.CasmWriter
import com.example.domain.models.Chord
import com.example.domain.models.ChordType
import com.example.domain.models.NTT
import com.example.domain.models.NTR
import com.example.domain.soundfont.model.SoundOutputEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RecordingAndAiCompletionAuditTest {

    @Before
    fun setUp() {
        MidiRhythmState.isRecording = false
        MidiRhythmState.isPlaying = false
        MidiRhythmState.currentStyle = null
        MidiRhythmState.currentSection = StyleSection.MAIN_A
        MidiRhythmState.sectionTracks[StyleSection.MAIN_A] = MidiRhythmState.createDefaultTracks()
        MidiRhythmState.sectionMeasures[StyleSection.MAIN_A] = 2
        MidiRhythmState.sectionTimeSigNumerator[StyleSection.MAIN_A] = 4
        MidiRhythmState.sectionTimeSigDenominator[StyleSection.MAIN_A] = 4
        MidiRhythmState.bpm = 100f
        MidiState.activeArrangerEngine = ArrangerEngineType.YAMAHA
        MidiState.soundOutputEngine = SoundOutputEngine.YAMAHA_HARDWARE
    }

    @Test
    fun aiCompletedMelodicTracksAlwaysTransposeEvenIfJsonEmitsDrumNtrNttBypass() {
        // 1. Músico grava manualmente 3 tracks: CH 10 (Bateria), CH 11 (Baixo) e CH 12 (Chord 1)
        val mainTracks = MidiRhythmState.sectionTracks[StyleSection.MAIN_A]!!
        mainTracks.first { it.channel == 10 }.notes = listOf(
            RecordedNote(tick = 0, note = 36, velocity = 110, durationTicks = 240)
        )
        mainTracks.first { it.channel == 11 }.apply {
            ntr = 0
            ntt = 3
            sourceRoot = Chord(0, ChordType.Major7)
            notes = listOf(
                RecordedNote(tick = 0, note = 36, velocity = 108, durationTicks = 480)
            )
        }
        mainTracks.first { it.channel == 12 }.apply {
            ntr = 0
            ntt = 2
            sourceRoot = Chord(0, ChordType.Major7)
            notes = listOf(
                RecordedNote(tick = 0, note = 60, velocity = 95, durationTicks = 480),
                RecordedNote(tick = 0, note = 64, velocity = 95, durationTicks = 480),
                RecordedNote(tick = 0, note = 67, velocity = 95, durationTicks = 480)
            )
        }

        // 2. Simula resposta JSON do DeepSeek que copiou erroneamente ntr=1 e ntt=0 (BYPASS) do exemplo de bateria nas tracks melódicas 13..16!
        val aiJsonWithBuggyBypass = """
            {
              "styleName": "Forro Completado IA",
              "summaryPt": "Tracks 13 a 16 completadas",
              "bpm": 100,
              "timeSigNumerator": 4,
              "timeSigDenominator": 4,
              "arrangerEngine": "YAMAHA",
              "tracks": [
                {"channel": 13, "role": "Sanfona", "isDrum": false, "ntr": 1, "ntt": 0, "highKey": 6, "volume": 96},
                {"channel": 14, "role": "Pad", "isDrum": false, "ntr": 1, "ntt": 0, "highKey": 7, "volume": 85},
                {"channel": 15, "role": "Phrase 1", "isDrum": false, "ntr": 1, "ntt": 0, "highKey": 7, "volume": 90},
                {"channel": 16, "role": "Phrase 2", "isDrum": false, "ntr": 1, "ntt": 0, "highKey": 7, "volume": 88}
              ],
              "sections": {
                "MAIN_A": {
                  "measures": 2,
                  "patterns": {
                    "13": [[0, 60, 96, 4], [8, 64, 94, 4]],
                    "14": [[0, 60, 80, 16], [0, 64, 80, 16], [0, 67, 80, 16]],
                    "15": [[0, 72, 92, 4], [16, 76, 92, 4]],
                    "16": [[0, 67, 86, 8]]
                  }
                }
              }
            }
        """.trimIndent()

        val snapshot = AiAppMusicalSnapshot(
            soundOutputEngine = SoundOutputEngine.YAMAHA_HARDWARE,
            currentArrangerEngine = ArrangerEngineType.YAMAHA,
            currentBpm = 100f,
            soundFontVoices = emptyList(),
            yamahaDrumKits = emptyList(),
            yamahaInstruments = emptyList()
        )

        val plan = AiStyleSanitizerAndApplier.parseAndSanitize(
            rawJsonText = aiJsonWithBuggyBypass,
            snapshot = snapshot,
            userPrompt = "complete o ritmo baseado nas minhas 3 tracks",
            applyMode = AiApplyMode.COMPLETE_PRESERVE_USER_TRACKS,
            preservedUserChannels = setOf(10, 11, 12)
        )

        AiStyleSanitizerAndApplier.applyToApp(
            plan = plan,
            context = null,
            startPlayback = false
        )

        // currentStyle antigo deve ter sido limpo
        assertNull("currentStyle externo deve ser limpo ao completar estilo com IA", MidiRhythmState.currentStyle)

        val mergedMainA = MidiRhythmState.sectionTracks[StyleSection.MAIN_A]!!
        // Tracks do usuário (10, 11, 12) preservadas intactas
        assertEquals(1, mergedMainA.first { it.channel == 11 }.notes.size)
        assertEquals(3, mergedMainA.first { it.channel == 12 }.notes.size)

        // Tracks melódicas completadas pela IA (13..16) DEVEM ter ntr=0 e ntt != 0 (nunca BYPASS!)
        val coreState = ArrangerCoreState()
        val casm = CasmPlaybackEngine(coreState)
        val chordF = Chord(5, ChordType.Major, 5)
        val chordG = Chord(7, ChordType.Dominant7, 7)

        for (ch in 11..16) {
            val trk = mergedMainA.first { it.channel == ch }
            assertFalse("CH $ch não pode ser marcado como bateria", trk.isDrumTrack)
            assertEquals("CH $ch deve usar NTR=0 (ROOT_TRANS)", 0, trk.ntr)
            assertTrue("CH $ch deve usar NTT ativo (1..9), nunca BYPASS(0)", trk.ntt in 1..9)
            assertTrue("CH $ch deve ter notas", trk.notes.isNotEmpty())

            val baseRule = casm.createDefaultRule(ch - 1, "Main A").copy(
                ntr = NTR.ROOT_TRANS,
                ntt = when (trk.ntt) {
                    1 -> NTT.MELODY
                    2 -> NTT.CHORD
                    3 -> NTT.BASS
                    else -> NTT.CHORD
                },
                isBassOn = (ch == 11 || trk.ntt == 3),
                noteLowLimit = trk.effectiveNoteLowLimit(),
                noteHighLimit = trk.effectiveNoteHighLimit(),
                highKey = trk.highKey
            )

            val srcNote = trk.notes.first().note
            val noteInC = casm.processNoteWithRule(
                originalNote = srcNote,
                rule = baseRule,
                currentChord = Chord(0, ChordType.Major, 0),
                currentBassNote = 0,
                overrideSourceRootKey = 0,
                overrideSourceChordType = ChordType.Major7
            )
            val noteInF = casm.processNoteWithRule(
                originalNote = srcNote,
                rule = baseRule,
                currentChord = chordF,
                currentBassNote = 5,
                overrideSourceRootKey = 0,
                overrideSourceChordType = ChordType.Major7
            )
            val noteInG7 = casm.processNoteWithRule(
                originalNote = srcNote,
                rule = baseRule,
                currentChord = chordG,
                currentBassNote = 7,
                overrideSourceRootKey = 0,
                overrideSourceChordType = ChordType.Major7
            )
            assertNotEquals("CH $ch deve transpor de C para F!", noteInC, noteInF)
            assertNotEquals("CH $ch deve transpor de C para G7!", noteInC, noteInG7)
        }

        // Exportar para .sty via CasmWriter e reler via StyReader também deve preservar CASM transponível em CH 11..16
        val styBytes = CasmWriter.writeStyle(MidiRhythmState.sectionTracks, MidiRhythmState.PPQ, 100.0)
        val parsedSty = StyReader().read(styBytes, "test_ai_completed.sty")
        val mainACasm = parsedSty.casm.findSection("Main A")!!
        for (outCh in 10..15) {
            val rule = mainACasm.channels.first { it.destChannel == outCh }
            assertEquals("CASM .sty CH ${outCh + 1} deve ter ROOT_TRANS", NTR.ROOT_TRANS, rule.ntr)
            assertNotEquals("CASM .sty CH ${outCh + 1} nunca pode ter NTT.BYPASS", NTT.BYPASS, rule.ntt)
        }
    }

    @Test
    fun recordingBlocksSustainCc64AndClosesCrossChannelNoteOffAndCapsOrphanDuration() {
        val mainTracks = MidiRhythmState.sectionTracks[StyleSection.MAIN_A]!!
        val chord1Idx = mainTracks.indexOfFirst { it.channel == 12 }
        val chord1 = mainTracks[chord1Idx]
        chord1.notes = emptyList()
        MidiRhythmState.selectedTrackIndex = chord1Idx
        MidiRhythmState.recordInputSource = MidiRhythmState.RecordInputSource.RIGHT_1
        MidiRhythmState.inputQuantizeEnabled = false
        MidiRhythmState.isRecording = true
        MidiRhythmState.isPlaying = false
        MidiRhythmState.currentTick = 0

        val t0 = System.nanoTime()
        // 1. Pressiona C4 no CH 0 (Right 1)
        MidiRhythmState.processIncomingMidi(0x90, 60, 100, t0)
        assertTrue("Nota C4 deve estar marcada como gravando ao vivo", MidiRhythmState.isPitchCurrentlyHeldLive(60))

        // 2. Pedal de Sustain CC#64 = 127 pressionado durante a gravação NÃO deve ser gravado na pista
        MidiRhythmState.processIncomingMidi(0xB0, 64, 127, t0 + 10_000_000L)
        assertTrue("CC#64 (Sustain) nunca deve ser gravado em track.ccEvents", chord1.ccEvents.none { it.cc == 64 })

        // 3. NoteOff chega em canal secundário (CH 5, fora de RIGHT_1) — ainda assim DEVE fechar a nota C4 sem travar!
        MidiRhythmState.processIncomingMidi(0x85, 60, 0, t0 + 150_000_000L)
        assertFalse("NoteOff em canal secundário deve encerrar nota aberta sem travar", MidiRhythmState.isPitchCurrentlyHeldLive(60))
        val recordedC4 = chord1.notes.last()
        assertFalse("isBeingRecorded deve virar false após NoteOff", recordedC4.isBeingRecorded)
        assertTrue("Duração gravada de 150ms deve ser curta (não loop inteiro)", recordedC4.durationTicks < 2000)

        // 4. Nota órfã (sem NoteOff) seguida de clearActiveNotes() nunca pode virar sustain do loop inteiro
        val orphanT0 = t0 - 3_000_000_000L
        MidiRhythmState.processIncomingMidi(0x90, 64, 95, orphanT0)
        MidiRhythmState.clearActiveNotes()
        val orphanE4 = chord1.notes.last { it.note == 64 }
        assertFalse("clearActiveNotes deve finalizar isBeingRecorded", orphanE4.isBeingRecorded)
        assertTrue("Nota órfã deve ter duração limitada (< 1920 ticks), nunca loop inteiro", orphanE4.durationTicks <= 960)

        MidiRhythmState.isRecording = false
    }

    @Test
    fun aiPromptsAreNotMockedOrAnchoredToForro94AndHonorExplicitPromptBpm() {
        val snapshot = AiAppMusicalSnapshot(
            soundOutputEngine = SoundOutputEngine.YAMAHA_HARDWARE,
            currentArrangerEngine = ArrangerEngineType.YAMAHA,
            currentBpm = 110f,
            soundFontVoices = emptyList(),
            yamahaDrumKits = emptyList(),
            yamahaInstruments = emptyList()
        )
        val phase1Prompt = com.example.domain.ai.AiStyleContextBuilder.buildPhase1SystemPrompt(
            snapshot = snapshot,
            phase1Sections = listOf(StyleSection.MAIN_A, StyleSection.MAIN_B),
            allowLivePerformance = false
        )
        assertFalse("Prompt da Fase 1 não pode conter âncora 'Forró Romântico 94'", phase1Prompt.contains("Forró Romântico 94"))
        assertFalse("Prompt da Fase 1 não pode conter âncora '\"bpm\": 94'", phase1Prompt.contains("\"bpm\": 94"))

        val fakeResponseWithDriftedBpm = """
            {
              "styleName": "Samba Enredo",
              "summaryPt": "Samba criado conforme pedido",
              "bpm": 94,
              "timeSigNumerator": 4,
              "timeSigDenominator": 4,
              "arrangerEngine": "YAMAHA",
              "tracks": [
                {"channel": 10, "role": "Rhythm 2", "isDrum": true, "ntr": 1, "ntt": 0, "highKey": 0},
                {"channel": 11, "role": "Bass", "isDrum": false, "ntr": 0, "ntt": 3, "highKey": 7}
              ],
              "sections": {
                "MAIN_A": {"measures": 1, "patterns": {"10": [[0,36,115,1]], "11": [[0,36,105,3]]}}
              }
            }
        """.trimIndent()

        val plan = AiStyleSanitizerAndApplier.parseAndSanitize(
            rawJsonText = fakeResponseWithDriftedBpm,
            snapshot = snapshot,
            userPrompt = "Crie um samba animado em 132 bpm",
            applyMode = AiApplyMode.REPLACE_FULL
        )
        assertEquals("BPM explícito pedido pelo usuário (132) deve prevalecer", 132f, plan.bpm, 0.01f)
    }
}
