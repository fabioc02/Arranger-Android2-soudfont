package com.example.domain.ai

import com.example.ArrangerEngineType
import com.example.DrumKeyParams
import com.example.MidiRhythmState
import com.example.MidiState
import com.example.RecordedNote
import com.example.RhythmTrack
import com.example.StyleSection
import com.example.YamahaVoice
import com.example.data.parser.StyReader
import com.example.domain.arranger.ArrangerEngine
import com.example.domain.midi.CasmWriter
import com.example.domain.models.MidiEvent
import com.example.domain.models.VoiceEngine
import com.example.domain.soundfont.model.SoundOutputEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoopStutterFillAndFullAgentControlTest {

    private fun testSnapshot(bpm: Float = 112f): AiAppMusicalSnapshot = AiAppMusicalSnapshot(
        soundOutputEngine = SoundOutputEngine.YAMAHA_HARDWARE,
        currentArrangerEngine = ArrangerEngineType.YAMAHA,
        currentBpm = bpm,
        soundFontVoices = emptyList(),
        yamahaDrumKits = listOf(YamahaVoice("StandardKit1", 127, 0, 0)),
        yamahaInstruments = listOf(
            YamahaVoice("GrandPiano", 0, 113, 0),
            YamahaVoice("FingerBass", 0, 112, 33),
            YamahaVoice("CleanGuitar", 0, 112, 27),
            YamahaVoice("Accordion", 0, 112, 21),
            YamahaVoice("WarmPad", 0, 112, 89)
        )
    )

    @Test
    fun casmWriterEmitsSeparateSIntAndZeroRedundantTick0SetupIn8BarLoopAndFill() {
        val prevMeasures = HashMap(MidiRhythmState.sectionMeasures)
        val prevNum = HashMap(MidiRhythmState.sectionTimeSigNumerator)
        val prevDen = HashMap(MidiRhythmState.sectionTimeSigDenominator)
        try {
            MidiRhythmState.sectionTimeSigNumerator[StyleSection.MAIN_A] = 3
            MidiRhythmState.sectionTimeSigDenominator[StyleSection.MAIN_A] = 4
            MidiRhythmState.sectionMeasures[StyleSection.MAIN_A] = 8
            MidiRhythmState.sectionTimeSigNumerator[StyleSection.FILL_A] = 3
            MidiRhythmState.sectionTimeSigDenominator[StyleSection.FILL_A] = 4
            MidiRhythmState.sectionMeasures[StyleSection.FILL_A] = 1

            val drumTrackA = RhythmTrack("Rhythm 2", 10, 127, 0, 0, true).apply {
                drumParams[36] = DrumKeyParams(pitchCoarse = 62, level = 122, reverb = 10)
                drumParams[38] = DrumKeyParams(pitchCoarse = 66, level = 115, reverb = 28)
                notes = listOf(
                    RecordedNote(tick = 0, note = 36, velocity = 118, durationTicks = 240),
                    RecordedNote(tick = 1920, note = 38, velocity = 104, durationTicks = 240),
                    RecordedNote(tick = 7 * 3 * 1920, note = 36, velocity = 120, durationTicks = 240)
                )
            }
            val bassTrackA = RhythmTrack("Bass", 11, 0, 112, 33, false).apply {
                notes = listOf(
                    RecordedNote(tick = 0, note = 36, velocity = 112, durationTicks = 960),
                    RecordedNote(tick = 7 * 3 * 1920, note = 43, velocity = 108, durationTicks = 960)
                )
            }
            val drumFillA = RhythmTrack("Rhythm 2", 10, 127, 0, 0, true).apply {
                drumParams[36] = DrumKeyParams(pitchCoarse = 62, level = 122, reverb = 10)
                drumParams[38] = DrumKeyParams(pitchCoarse = 66, level = 115, reverb = 28)
                notes = listOf(
                    RecordedNote(tick = 0, note = 36, velocity = 118, durationTicks = 240),
                    RecordedNote(tick = 1920, note = 38, velocity = 110, durationTicks = 240),
                    RecordedNote(tick = 3840, note = 45, velocity = 116, durationTicks = 240),
                    RecordedNote(tick = 5280, note = 38, velocity = 122, durationTicks = 240)
                )
            }

            val bytes = CasmWriter.writeStyle(
                sections = mapOf(
                    StyleSection.MAIN_A to listOf(drumTrackA, bassTrackA),
                    StyleSection.FILL_A to listOf(drumFillA)
                ),
                ppq = 1920,
                tempoBpm = 96.0
            )
            val parsed = StyReader().read(bytes, "test_valsa_8bar.sty")
            assertTrue("STY salvo deve ser válido", parsed.valid)
            assertEquals("3/4", parsed.timeSignature)

            val sint = parsed.sections[com.example.domain.models.StyleSection.SInt]
            assertNotNull("Cabeçalho SInt separado deve existir", sint)

            val mainA = parsed.sections[com.example.domain.models.StyleSection.MainA]
            assertNotNull("Seção Main A deve existir", mainA)
            val expectedMainALen = 8L * 3L * 1920L // 8 compassos em 3/4
            assertEquals("Main A deve ter exatamente 8 compassos sem encurtamento", expectedMainALen, mainA!!.endTick - mainA.startTick)

            val mainATick0Events = mainA.tracks.values.flatMap { it.events }.filter { it.tick == 0L }
            val redundantMainACcOrPc = mainATick0Events.count {
                it is MidiEvent.ControlChange || it is MidiEvent.ProgramChange || it is MidiEvent.SysEx
            }
            assertEquals("Main A não deve conter rajadas redundantes de CC/PC/SysEx no tick 0", 0, redundantMainACcOrPc)

            val fillA = parsed.sections[com.example.domain.models.StyleSection.FillInAA]
            assertNotNull("Seção Fill In AA deve existir", fillA)
            assertEquals("Fill In AA deve ter exatamente 1 compasso em 3/4", 3L * 1920L, fillA!!.endTick - fillA.startTick)
            val fillTick0Setup = fillA.tracks.values.flatMap { it.events }.filter { it.tick == 0L }.count {
                it is MidiEvent.ControlChange || it is MidiEvent.ProgramChange || it is MidiEvent.SysEx
            }
            assertEquals("Fill In AA não deve conter rajadas redundantes de NRPN/CC no tick 0", 0, fillTick0Setup)
        } finally {
            MidiRhythmState.sectionMeasures.clear(); MidiRhythmState.sectionMeasures.putAll(prevMeasures)
            MidiRhythmState.sectionTimeSigNumerator.clear(); MidiRhythmState.sectionTimeSigNumerator.putAll(prevNum)
            MidiRhythmState.sectionTimeSigDenominator.clear(); MidiRhythmState.sectionTimeSigDenominator.putAll(prevDen)
        }
    }

    @Test
    fun arrangerEngineAlignsTruncated8BarLoopToExactBarBoundary() {
        val engine = ArrangerEngine(com.example.domain.arranger.ArrangerCoreState())
        val barTicks = 4 * 1920 // 7680
        val eightBars = 8L * barTicks // 61440

        // Simula .sty antigo cuja última nota foi clampada em loopLength - 2 sem evento END
        assertEquals(
            eightBars,
            engine.alignSectionLengthToBar(eightBars - 2L, barTicks, com.example.domain.models.StyleSection.MainA)
        )
        // Simula leve overrun de 40 ticks
        assertEquals(
            eightBars,
            engine.alignSectionLengthToBar(eightBars + 40L, barTicks, com.example.domain.models.StyleSection.MainA)
        )
        // Comprimento exato não é alterado
        assertEquals(
            eightBars,
            engine.alignSectionLengthToBar(eightBars, barTicks, com.example.domain.models.StyleSection.MainA)
        )
    }

    @Test
    fun fillContinuityRulesAndSanitizerPreventSparseTwoBarFillHole() {
        val snapshot = testSnapshot(120f)
        val p1 = AiStyleContextBuilder.buildPhase1SystemPrompt(snapshot, listOf(StyleSection.MAIN_A))
        assertTrue(p1.contains("CONTINUIDADE PERFEITA DE VIRADAS"))
        assertTrue(p1.contains("quantizeActions"))

        val basePlan = AiStyleSanitizerAndApplier.parseAndSanitize(
            rawJsonText = """
                {
                  "styleName": "Pop Teste",
                  "bpm": 120,
                  "sections": {
                    "MAIN_A": {"measures": 1, "patterns": {"10": [[0,36,118,1],[4,38,108,1]]}},
                    "FILL_A": {
                      "measures": 2,
                      "patterns": {
                        "10": [[0,36,118,1],[4,38,108,1],[8,36,112,1],[12,38,114,0.5],[14,45,116,0.5],[15,49,122,2],[16.5,49,100,1]]
                      }
                    }
                  }
                }
            """.trimIndent(),
            userPrompt = "Crie um pop 120 BPM",
            snapshot = snapshot
        )
        val fillA = basePlan.sections[StyleSection.FILL_A]
        assertNotNull(fillA)
        // Como o compasso 2 tinha apenas 1 nota esparsa, o sanitizador fecha em 1 compasso sem buraco!
        assertEquals(1, fillA!!.measures)
        val maxEnd = 4 * 1920 - 2
        fillA.notesByChannel[10]!!.forEach { n ->
            assertTrue("Nota de virada não pode ultrapassar fim do compasso", n.tick + n.durationTicks <= maxEnd)
        }

        val p2 = AiStyleContextBuilder.buildPhase2SystemPrompt(basePlan, listOf(StyleSection.FILL_A), snapshot)
        assertTrue(p2.contains("PROIBIDO BURACOS"))
        assertTrue(p2.contains("\"12\"")) // Exemplo de Fill inclui base harmônica + baixo + bateria
    }

    @Test
    fun naturalPortuguesePromptsDetectLeftAndRightHandVoiceRequests() {
        assertTrue(AiStyleContextBuilder.promptExplicitlyRequestsLiveVoices("escolha um instrumento pra mão esquerda e direita"))
        assertTrue(AiStyleContextBuilder.promptExplicitlyRequestsLiveVoices("crie um ritmo em 3/4 e coloque piano na direita e baixo na esquerda"))
        assertTrue(AiStyleContextBuilder.promptExplicitlyRequestsLiveVoices("quero um timbre de sanfona para a mão direita"))
        assertFalse(AiStyleContextBuilder.promptExplicitlyRequestsLiveVoices("crie um ritmo de forró 118 bpm com bateria encorpada e quantize o baixo em 1/16"))
    }

    @Test
    fun fullAgentControlQuantizesSpecificChannelAndAllChannelsAndAppliesTimeSigAndVoices() {
        val prevBpm = MidiRhythmState.bpm
        val prevSec = MidiRhythmState.currentSection
        val prevTracks = MidiRhythmState.sectionTracks.mapValues { (_, list) -> list.toList() }
        val prevMeasures = HashMap(MidiRhythmState.sectionMeasures)
        val prevNum = HashMap(MidiRhythmState.sectionTimeSigNumerator)
        val prevDen = HashMap(MidiRhythmState.sectionTimeSigDenominator)
        val prevEngine = MidiState.activeArrangerEngine
        val prevR1Name = VoiceEngine.channels[VoiceEngine.CH_RIGHT1].voiceName
        val prevR1Enabled = VoiceEngine.channels[VoiceEngine.CH_RIGHT1].isEnabled
        val prevR1Vol = VoiceEngine.channels[VoiceEngine.CH_RIGHT1].volume
        val prevLeftName = VoiceEngine.channels[VoiceEngine.CH_LEFT].voiceName
        val prevLeftEnabled = VoiceEngine.channels[VoiceEngine.CH_LEFT].isEnabled
        val prevLeftVol = VoiceEngine.channels[VoiceEngine.CH_LEFT].volume

        try {
            // Prepara pistas fora do tempo (off-grid) no MAIN_A
            val drumTrack = RhythmTrack("Rhythm 2", 10, 127, 0, 0, true).apply {
                notes = listOf(
                    RecordedNote(tick = 45, note = 36, velocity = 115, durationTicks = 240),
                    RecordedNote(tick = 1960, note = 38, velocity = 104, durationTicks = 240)
                )
            }
            val bassTrack = RhythmTrack("Bass", 11, 0, 112, 33, false).apply {
                notes = listOf(
                    RecordedNote(tick = 38, note = 36, velocity = 110, durationTicks = 800),
                    RecordedNote(tick = 515, note = 43, velocity = 95, durationTicks = 600),
                    RecordedNote(tick = 1885, note = 48, velocity = 112, durationTicks = 600)
                )
            }
            val chordTrack = RhythmTrack("Chord 1", 12, 0, 113, 0, false).apply {
                notes = listOf(
                    RecordedNote(tick = 60, note = 60, velocity = 90, durationTicks = 900)
                )
            }
            MidiRhythmState.sectionTimeSigNumerator[StyleSection.MAIN_A] = 4
            MidiRhythmState.sectionTimeSigDenominator[StyleSection.MAIN_A] = 4
            MidiRhythmState.sectionMeasures[StyleSection.MAIN_A] = 1
            MidiRhythmState.sectionTracks[StyleSection.MAIN_A] = listOf(drumTrack, bassTrack, chordTrack)

            val prompt = "Mude para 94 BPM no compasso 3/4, quantize o baixo em 1/16 com swing 55%, mute Chord 1, edite o bumbo da bateria e escolha acordeon na mão direita e baixo na esquerda."
            val patchJson = """
                {
                  "styleName": "Controle Total IA",
                  "summaryPt": "Aplicado 94 BPM, 3/4, quantize do baixo, mute CH12, edição de bumbo e vozes mão direita/esquerda.",
                  "bpm": 94,
                  "timeSigNumerator": 3,
                  "timeSigDenominator": 4,
                  "quantizeActions": [
                    {"channels": [11], "grid": "1/16", "swingPercent": 55, "strengthPercent": 100, "sections": ["MAIN_A"]}
                  ],
                  "channelActions": [
                    {"channel": 12, "mute": true}
                  ],
                  "drumSetup": {
                    "10": [{"note": 36, "pitchCoarse": 62, "pitchFine": 64, "level": 124, "pan": 64, "reverb": 10, "chorus": 0}]
                  },
                  "livePerformance": {
                    "voices": [
                      {"slot": 1, "enabled": true, "layerMode": 1, "soundSource": "YAMAHA", "yamahaVoiceName": "Accordion", "yamahaMsb": 0, "yamahaLsb": 112, "yamahaPc": 21, "volume": 108},
                      {"slot": 3, "enabled": true, "layerMode": 4, "soundSource": "YAMAHA", "yamahaVoiceName": "FingerBass", "yamahaMsb": 0, "yamahaLsb": 112, "yamahaPc": 33, "volume": 102}
                    ]
                  }
                }
            """.trimIndent()

            val plan = AiStyleSanitizerAndApplier.parseAndSanitize(
                rawJsonText = patchJson,
                userPrompt = prompt,
                snapshot = testSnapshot(120f),
                requireRhythmSections = false,
                applyMode = AiApplyMode.SURGICAL_PATCH
            )

            assertEquals(94f, plan.bpm, 0.01f)
            assertEquals(3, plan.timeSigNumerator)
            assertEquals(4, plan.timeSigDenominator)
            assertTrue(plan.timeSigExplicitlyChanged)
            assertEquals(1, plan.quantizeActions.size)
            assertEquals(listOf(11), plan.quantizeActions.first().channels)
            assertEquals(1, plan.channelActions.size)
            assertNotNull("livePerformance deve ser permitido quando usuário pede mão esquerda e direita", plan.livePerformance)

            AiStyleSanitizerAndApplier.applyToApp(plan, startPlayback = false, context = null)

            assertEquals(94f, MidiRhythmState.bpm, 0.01f)
            assertEquals(3, MidiRhythmState.sectionTimeSigNumerator[StyleSection.MAIN_A])
            assertEquals(4, MidiRhythmState.sectionTimeSigDenominator[StyleSection.MAIN_A])
            assertTrue("CH 12 deve estar mutado", chordTrack.isMuted)
            assertEquals(62, drumTrack.drumParams[36]?.pitchCoarse)
            assertEquals("Accordion", VoiceEngine.channels[VoiceEngine.CH_RIGHT1].voiceName)
            assertEquals("FingerBass", VoiceEngine.channels[VoiceEngine.CH_LEFT].voiceName)

            // Verifica quantização real do Baixo (step 0 -> 0, step 1 com swing 55% -> 480 + 48 = 528, step 4 -> 1920)
            assertEquals(0, bassTrack.notes[0].tick)
            assertEquals(528, bassTrack.notes[1].tick)
            assertEquals(1920, bassTrack.notes[2].tick)
            assertTrue(bassTrack.notes.all { it.isQuantized })
            // Bateria NÃO foi quantizada ainda pois o pedido foi somente para o canal 11!
            assertEquals(45, drumTrack.notes[0].tick)

            // Agora quantiza TODOS os canais ("ALL") em 1/16 reto (swing 50%)
            val quantAllPlan = AiStyleSanitizerAndApplier.parseAndSanitize(
                rawJsonText = """
                    {
                      "styleName": "Quantize Geral",
                      "summaryPt": "Todos os canais quantizados em 1/16.",
                      "quantizeActions": [{"channels": "ALL", "grid": "1/16", "swingPercent": 50, "strengthPercent": 100}]
                    }
                """.trimIndent(),
                userPrompt = "quantize todos os canais em 1/16",
                snapshot = testSnapshot(94f),
                requireRhythmSections = false,
                applyMode = AiApplyMode.SURGICAL_PATCH
            )
            assertEquals((9..16).toList(), quantAllPlan.quantizeActions.first().channels)
            AiStyleSanitizerAndApplier.applyToApp(quantAllPlan, startPlayback = false, context = null)
            assertEquals(0, drumTrack.notes[0].tick)
            assertEquals(1920, drumTrack.notes[1].tick)
            assertEquals(0, chordTrack.notes[0].tick)
        } finally {
            MidiRhythmState.bpm = prevBpm
            MidiRhythmState.currentSection = prevSec
            MidiRhythmState.sectionTracks.clear(); MidiRhythmState.sectionTracks.putAll(prevTracks)
            MidiRhythmState.sectionMeasures.clear(); MidiRhythmState.sectionMeasures.putAll(prevMeasures)
            MidiRhythmState.sectionTimeSigNumerator.clear(); MidiRhythmState.sectionTimeSigNumerator.putAll(prevNum)
            MidiRhythmState.sectionTimeSigDenominator.clear(); MidiRhythmState.sectionTimeSigDenominator.putAll(prevDen)
            MidiState.activeArrangerEngine = prevEngine
            VoiceEngine.channels[VoiceEngine.CH_RIGHT1].apply {
                voiceName = prevR1Name
                isEnabled = prevR1Enabled
                volume = prevR1Vol
            }
            VoiceEngine.channels[VoiceEngine.CH_LEFT].apply {
                voiceName = prevLeftName
                isEnabled = prevLeftEnabled
                volume = prevLeftVol
            }
        }
    }
}
