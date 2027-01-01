package com.example.domain.ai

import com.example.ArrangerEngineType
import com.example.InstrumentDatabase
import com.example.MidiRhythmState
import com.example.RecordedNote
import com.example.StyleSection
import com.example.domain.soundfont.model.SoundOutputEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class ReferenceStyleMidiAndLiveDnaTest {

    @Test
    fun standardMidi_parsesChannelsVelocitiesTempoAndClonesToAppStructure() {
        val midiBytes = buildRealStandardMidiBytes(
            bpm = 132,
            ppq = 480
        )

        val profile = ReferenceStyleMidiAnalyzer.analyzeBytes(midiBytes, "GrooveLive132.mid")
        assertNotNull("Standard MIDI should parse cleanly", profile)
        profile!!

        assertEquals(ReferenceFileFormat.STANDARD_MIDI, profile.format)
        assertEquals(132f, profile.bpm, 1.5f)
        assertEquals(4, profile.timeSigNum)
        assertEquals(4, profile.timeSigDen)
        assertTrue("Expected at least MAIN_A section", profile.exactSections.containsKey(StyleSection.MAIN_A))

        val mainA = profile.exactSections.getValue(StyleSection.MAIN_A)
        val drumNotes = mainA.notesByChannel[10].orEmpty()
        val bassNotes = mainA.notesByChannel[11].orEmpty()
        val chordNotes = mainA.notesByChannel[12].orEmpty()

        assertTrue("Drums on GM ch 10 must map to CH 10", drumNotes.isNotEmpty())
        assertTrue("Bass (GM PC 33) must map to CH 11", bassNotes.isNotEmpty())
        assertTrue("Piano chords (GM PC 0) must map to CH 12", chordNotes.isNotEmpty())

        // Verify authentic live human velocities are preserved (not flattened!)
        val bassVels = bassNotes.map { it.velocity }
        assertTrue("Bass velocities must retain dynamic spread (min=${bassVels.min()}, max=${bassVels.max()})", bassVels.max() - bassVels.min() >= 30)

        val snapshot = createTestSnapshot(referenceStyleMidi = profile, mode = ReferenceStyleMode.CLONE_EXACT)
        val clonePlan = profile.toExactClonePlan(snapshot = snapshot, userPrompt = "Copiar exato")

        assertEquals(132f, clonePlan.bpm, 1.5f)
        assertEquals(8, clonePlan.tracks.size)
        val bassTrack = clonePlan.tracks.first { it.channel == 11 }
        val chordTrack = clonePlan.tracks.first { it.channel == 12 }
        val drumTrack = clonePlan.tracks.first { it.channel == 10 }

        // Melodic tracks MUST be transposable in Arranger Mode (NTR=0, NTT>0)
        assertEquals(0, bassTrack.ntr)
        assertEquals(3, bassTrack.ntt)
        assertEquals(0, chordTrack.ntr)
        assertTrue("Chord track NTT must be transposable (1..9)", chordTrack.ntt in 1..9)
        assertTrue("Drum track must remain drum", drumTrack.isDrum)

        // Prompt formatting for INSPIRED_BY_REF must include velocity DNA and real note patterns
        val promptBlock = profile.formatForPrompt()
        assertTrue(promptBlock.contains("GrooveLive132.mid"))
        assertTrue(promptBlock.contains("CH 11"))
        assertTrue(promptBlock.contains("Vel "))
    }

    @Test
    fun yamahaStyWithMarkersAndCasm_clonesExactSectionsAndMergesAiVoices() {
        val styBytes = buildRealYamahaStyBytes(bpm = 104, ppq = 480)
        val profile = ReferenceStyleMidiAnalyzer.analyzeBytes(styBytes, "ForroShow104.sty")
        assertNotNull("Yamaha STY should parse cleanly", profile)
        profile!!

        assertEquals(ReferenceFileFormat.YAMAHA_STYLE, profile.format)
        assertEquals(104f, profile.bpm, 1.5f)
        assertTrue("Must parse Main A", profile.exactSections.containsKey(StyleSection.MAIN_A))
        assertTrue("Must parse Main B", profile.exactSections.containsKey(StyleSection.MAIN_B))

        val mainANotesBefore = profile.exactSections.getValue(StyleSection.MAIN_A).notesByChannel[11].orEmpty()
        assertTrue(mainANotesBefore.isNotEmpty())

        val snapshot = createTestSnapshot(referenceStyleMidi = profile, mode = ReferenceStyleMode.CLONE_EXACT)
        val aiVoiceJson = """
            {
              "styleName": "Forró Show Clonado",
              "summaryPt": "Cópia exata com timbres profissionais e Hall 2.",
              "bpm": 104,
              "arrangerEngine": "KORG_PA",
              "masterDsp": {"reverbType": "Hall 2", "chorusType": "Chorus 1", "dsp1Type": "No Effect"},
              "tracks": [
                {"channel": 10, "role": "Rhythm 2", "isDrum": true, "soundSource": "YAMAHA", "yamahaVoiceName": "StandardKit1", "volume": 116, "reverb": 22, "ntr": 1, "ntt": 0, "highKey": 0},
                {"channel": 11, "role": "Bass", "isDrum": false, "soundSource": "YAMAHA", "yamahaVoiceName": "FingerBass", "volume": 110, "reverb": 10, "ntr": 0, "ntt": 3, "highKey": 7}
              ]
            }
        """.trimIndent()

        val merged = AiStyleSanitizerAndApplier.parseCloneVoiceMappingAndMerge(
            rawJsonText = aiVoiceJson,
            userPrompt = "Copie este style no motor Korg",
            refProfile = profile,
            snapshot = snapshot
        )

        assertEquals("Forró Show Clonado", merged.styleName)
        assertEquals(ArrangerEngineType.KORG_PA, merged.arrangerEngine)
        assertEquals("Hall 2", merged.masterDsp.reverbType)
        // Exact notes & velocities from the .sty must remain 100% preserved!
        assertEquals(mainANotesBefore, merged.sections.getValue(StyleSection.MAIN_A).notesByChannel[11])
    }

    @Test
    fun liveVelocityDna_capturesUserBassDynamicsAndShapesOnlyFlatAiTracks() {
        // User records an expressive live-show bass line (strong beat accents 120, soft ghost notes 66..78, slight human timing)
        val liveBassEvents = listOf(
            GeneratedNoteEvent(tick = 12, note = 36, velocity = 122, durationTicks = 780),
            GeneratedNoteEvent(tick = 965, note = 43, velocity = 72, durationTicks = 340),
            GeneratedNoteEvent(tick = 1910, note = 36, velocity = 116, durationTicks = 720),
            GeneratedNoteEvent(tick = 2895, note = 40, velocity = 68, durationTicks = 310),
            GeneratedNoteEvent(tick = 3850, note = 43, velocity = 118, durationTicks = 800),
            GeneratedNoteEvent(tick = 4815, note = 48, velocity = 76, durationTicks = 360)
        )

        val dna = CurrentStyleInspector.computeTrackDynamicsDna(liveBassEvents)
        assertNotNull(dna)
        dna!!

        assertEquals(68, dna.minVelocity)
        assertEquals(122, dna.maxVelocity)
        assertTrue("Velocity range must detect live expression", dna.velocityRange >= 50)
        assertTrue("Strong beat vel (${dna.strongBeatAvgVelocity}) must exceed off-beat (${dna.offBeatAvgVelocity})", dna.strongBeatAvgVelocity > dna.offBeatAvgVelocity + 25)
        assertTrue("Live feel flag must be true", dna.isExpressiveLiveFeel)

        // 1. Dynamic AI notes MUST NOT be altered
        val dynamicAi = listOf(
            GeneratedNoteEvent(0, 36, 118, 480),
            GeneratedNoteEvent(480, 43, 74, 480),
            GeneratedNoteEvent(960, 36, 108, 480),
            GeneratedNoteEvent(1440, 40, 68, 480)
        )
        val untouched = AiStyleSanitizerAndApplier.humanizeOnlyIfFlatVelocities(
            channel = 11,
            notes = dynamicAi,
            ticksPerBeat = 1920,
            ticksPerMeasure = 7680,
            refDna = dna
        )
        assertEquals("Already dynamic AI notes must stay 100% untouched", dynamicAi, untouched)

        // 2. Completely flat robotic AI notes (100,100,100,100) SHOULD be shaped using the user's live DNA!
        val flatAi = listOf(
            GeneratedNoteEvent(0, 36, 100, 480),
            GeneratedNoteEvent(480, 43, 100, 480),
            GeneratedNoteEvent(1920, 36, 100, 480),
            GeneratedNoteEvent(2400, 40, 100, 480)
        )
        val humanized = AiStyleSanitizerAndApplier.humanizeOnlyIfFlatVelocities(
            channel = 11,
            notes = flatAi,
            ticksPerBeat = 1920,
            ticksPerMeasure = 7680,
            refDna = dna
        )
        val humVels = humanized.map { it.velocity }
        assertTrue("Flat AI notes should now have live dynamic spread (min=${humVels.min()}, max=${humVels.max()})", humVels.max() - humVels.min() >= 20)
        assertTrue("Downbeat note must be accented over 16th offbeat", humanized[0].velocity > humanized[1].velocity + 15)
    }

    @Test
    fun contextBuilder_injectsRecordedGrooveDnaWhenEnabledAndStaysUnbiasedWhenFree() {
        // Put recorded Bass notes into MidiRhythmState.MAIN_A and inspect
        MidiRhythmState.currentSection = StyleSection.MAIN_A
        MidiRhythmState.bpm = 118f
        val mainATracks = MidiRhythmState.sectionTracks[StyleSection.MAIN_A].orEmpty()
        val bassTrack = mainATracks.firstOrNull { it.channel == 11 }
        if (bassTrack != null) {
            bassTrack.notes = listOf(
                RecordedNote(tick = 0, note = 36, velocity = 121, durationTicks = 900),
                RecordedNote(tick = 960, note = 43, velocity = 70, durationTicks = 400),
                RecordedNote(tick = 1920, note = 36, velocity = 115, durationTicks = 900),
                RecordedNote(tick = 2880, note = 40, velocity = 66, durationTicks = 400)
            )
        }
        val inspection = CurrentStyleInspector.inspectCurrentStyle()
        val snapshotWithDna = createTestSnapshot(useRecordedGrooveDna = true, currentStyle = inspection)
        val dnaPrompt = AiStyleContextBuilder.buildPhase1SystemPrompt(
            snapshot = snapshotWithDna,
            phase1Sections = listOf(StyleSection.MAIN_A)
        )
        assertTrue("Prompt with Groove DNA enabled must include recorded live velocity DNA", dnaPrompt.contains("DNA DE VELOCITY, INTENSIDADE E PEGADA AO VIVO"))
        assertTrue("Prompt must forbid flat MIDI velocities", dnaPrompt.contains("PROIBIDO SOM DE MIDI FLAT"))

        // Free prompt mode without any reference or DNA must NOT hardcode Forró 94 bias
        val freeSnapshot = createTestSnapshot()
        val freePrompt = AiStyleContextBuilder.buildPhase1SystemPrompt(
            snapshot = freeSnapshot,
            phase1Sections = listOf(StyleSection.MAIN_A)
        )
        assertFalse("Free prompt must not be biased to hardcoded 'Forró Romântico'", freePrompt.contains("Forró Romântico"))
        assertFalse("Free prompt must not inject recorded DNA when disabled", freePrompt.contains("PADRÃO GRAVADO PELO MÚSICO COMO REFERÊNCIA"))

        // Cleanup
        bassTrack?.notes = emptyList()
    }

    // --- Test Fixtures (Real Binary MIDI & Yamaha STY Generators) ---

    private fun createTestSnapshot(
        referenceStyleMidi: ReferenceStyleMidiProfile? = null,
        mode: ReferenceStyleMode = ReferenceStyleMode.INSPIRED_BY_REF,
        useRecordedGrooveDna: Boolean = false,
        currentStyle: CurrentStyleInspection? = null
    ): AiAppMusicalSnapshot = AiAppMusicalSnapshot(
        soundOutputEngine = SoundOutputEngine.YAMAHA_HARDWARE,
        currentArrangerEngine = ArrangerEngineType.YAMAHA,
        currentBpm = 120f,
        soundFontVoices = emptyList(),
        yamahaDrumKits = InstrumentDatabase.drumKits,
        yamahaInstruments = InstrumentDatabase.instruments,
        referenceStyleMidi = referenceStyleMidi,
        referenceStyleMode = mode,
        useRecordedGrooveDna = useRecordedGrooveDna,
        currentStyle = currentStyle
    )

    private fun buildRealStandardMidiBytes(bpm: Int, ppq: Int): ByteArray {
        val usPerQuarter = 60_000_000 / bpm
        val track0 = buildMidiTrackChunk { out ->
            // Tempo Meta 0x51
            writeVarInt(out, 0)
            out.write(0xFF); out.write(0x51); out.write(0x03)
            out.write((usPerQuarter shr 16) and 0xFF)
            out.write((usPerQuarter shr 8) and 0xFF)
            out.write(usPerQuarter and 0xFF)
            // Time Signature 4/4 Meta 0x58
            writeVarInt(out, 0)
            out.write(0xFF); out.write(0x58); out.write(0x04)
            out.write(4); out.write(2); out.write(24); out.write(8)
            // End of Track
            writeVarInt(out, 0)
            out.write(0xFF); out.write(0x2F); out.write(0x00)
        }

        val track1 = buildMidiTrackChunk { out ->
            // Program changes: CH 0 = Piano (PC 0), CH 1 = Finger Bass (PC 33)
            writeVarInt(out, 0); out.write(0xC0); out.write(0)
            writeVarInt(out, 0); out.write(0xC1); out.write(33)

            // 2 measures (8 beats) of Drum (ch 9), Bass (ch 1) with live velocities, and Piano (ch 0)
            val step = ppq / 2 // 8th note
            val bassVels = intArrayOf(120, 72, 114, 68, 118, 76, 112, 64)
            val bassNotes = intArrayOf(36, 43, 36, 40, 43, 48, 43, 40)
            for (i in 0 until 8) {
                val drumPitch = if (i % 2 == 0) 36 else 38
                val drumVel = if (i % 2 == 0) 122 else 104
                // NoteOn at delta 0 (except after previous step)
                writeVarInt(out, if (i == 0) 0 else step / 2)
                out.write(0x99); out.write(drumPitch); out.write(drumVel)
                writeVarInt(out, 0)
                out.write(0x91); out.write(bassNotes[i]); out.write(bassVels[i])
                if (i % 2 == 0) {
                    writeVarInt(out, 0)
                    out.write(0x90); out.write(60); out.write(98)
                    writeVarInt(out, 0)
                    out.write(0x90); out.write(64); out.write(88)
                    writeVarInt(out, 0)
                    out.write(0x90); out.write(67); out.write(92)
                }
                // NoteOff after half an 8th
                writeVarInt(out, step / 2)
                out.write(0x89); out.write(drumPitch); out.write(0)
                writeVarInt(out, 0)
                out.write(0x81); out.write(bassNotes[i]); out.write(0)
                if (i % 2 == 0) {
                    writeVarInt(out, 0); out.write(0x80); out.write(60); out.write(0)
                    writeVarInt(out, 0); out.write(0x80); out.write(64); out.write(0)
                    writeVarInt(out, 0); out.write(0x80); out.write(67); out.write(0)
                }
            }
            writeVarInt(out, 0); out.write(0xFF); out.write(0x2F); out.write(0x00)
        }

        val out = ByteArrayOutputStream()
        out.write("MThd".toByteArray(Charsets.US_ASCII))
        writeInt32(out, 6)
        writeInt16(out, 1) // Format 1
        writeInt16(out, 2) // 2 tracks
        writeInt16(out, ppq)
        out.write(track0)
        out.write(track1)
        return out.toByteArray()
    }

    private fun buildRealYamahaStyBytes(bpm: Int, ppq: Int): ByteArray {
        val usPerQuarter = 60_000_000 / bpm
        val track = buildMidiTrackChunk { out ->
            // Tempo + TimeSig 4/4
            writeVarInt(out, 0); out.write(0xFF); out.write(0x51); out.write(0x03)
            out.write((usPerQuarter shr 16) and 0xFF)
            out.write((usPerQuarter shr 8) and 0xFF)
            out.write(usPerQuarter and 0xFF)
            writeVarInt(out, 0); out.write(0xFF); out.write(0x58); out.write(0x04)
            out.write(4); out.write(2); out.write(24); out.write(8)

            // Marker "Main A" at tick 0
            writeMetaText(out, 0, 0x06, "Main A")
            // CH 10 (index 9) drum + CH 11 (index 10) bass
            writeVarInt(out, 0); out.write(0x99); out.write(36); out.write(118)
            writeVarInt(out, 0); out.write(0x9A); out.write(36); out.write(115)
            writeVarInt(out, ppq); out.write(0x89); out.write(36); out.write(0)
            writeVarInt(out, 0); out.write(0x8A); out.write(36); out.write(0)
            writeVarInt(out, 0); out.write(0x9A); out.write(43); out.write(74)
            writeVarInt(out, ppq * 3); out.write(0x8A); out.write(43); out.write(0)

            // Marker "Main B" at measure 2 (tick 4*ppq)
            writeMetaText(out, 0, 0x06, "Main B")
            writeVarInt(out, 0); out.write(0x99); out.write(36); out.write(122)
            writeVarInt(out, 0); out.write(0x9A); out.write(36); out.write(120)
            writeVarInt(out, ppq * 2); out.write(0x89); out.write(36); out.write(0)
            writeVarInt(out, 0); out.write(0x8A); out.write(36); out.write(0)
            writeVarInt(out, ppq * 2); out.write(0xFF); out.write(0x2F); out.write(0x00)
        }

        val out = ByteArrayOutputStream()
        out.write("MThd".toByteArray(Charsets.US_ASCII))
        writeInt32(out, 6)
        writeInt16(out, 0)
        writeInt16(out, 1)
        writeInt16(out, ppq)
        out.write(track)
        // Minimal valid CASM chunk marker so StyReader treats it as SFF1 Style
        out.write("CASM".toByteArray(Charsets.US_ASCII))
        writeInt32(out, 0)
        return out.toByteArray()
    }

    private fun buildMidiTrackChunk(bodyBuilder: (ByteArrayOutputStream) -> Unit): ByteArray {
        val body = ByteArrayOutputStream()
        bodyBuilder(body)
        val bodyBytes = body.toByteArray()
        val chunk = ByteArrayOutputStream()
        chunk.write("MTrk".toByteArray(Charsets.US_ASCII))
        writeInt32(chunk, bodyBytes.size)
        chunk.write(bodyBytes)
        return chunk.toByteArray()
    }

    private fun writeMetaText(out: ByteArrayOutputStream, delta: Int, metaType: Int, text: String) {
        val bytes = text.toByteArray(Charsets.US_ASCII)
        writeVarInt(out, delta)
        out.write(0xFF); out.write(metaType); writeVarInt(out, bytes.size)
        out.write(bytes)
    }

    private fun writeVarInt(out: ByteArrayOutputStream, value: Int) {
        var v = value.coerceAtLeast(0)
        val buf = IntArray(4)
        var count = 0
        buf[count++] = v and 0x7F
        v = v ushr 7
        while (v > 0) {
            buf[count++] = (v and 0x7F) or 0x80
            v = v ushr 7
        }
        for (i in count - 1 downTo 0) out.write(buf[i])
    }

    private fun writeInt32(out: ByteArrayOutputStream, v: Int) {
        out.write((v shr 24) and 0xFF)
        out.write((v shr 16) and 0xFF)
        out.write((v shr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun writeInt16(out: ByteArrayOutputStream, v: Int) {
        out.write((v shr 8) and 0xFF)
        out.write(v and 0xFF)
    }
}
