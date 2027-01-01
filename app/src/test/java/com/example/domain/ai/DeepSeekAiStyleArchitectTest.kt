package com.example.domain.ai

import com.example.ArrangerEngineType
import com.example.InstrumentDatabase
import com.example.MidiRhythmState
import com.example.MidiState
import com.example.StyleSection
import com.example.domain.soundfont.model.InstrumentZone
import com.example.domain.soundfont.model.SampleHeader
import com.example.domain.soundfont.model.SoundFontMetadata
import com.example.domain.soundfont.model.SoundFontPreset
import com.example.domain.soundfont.model.SoundFontType
import com.example.domain.soundfont.model.SoundFontVoice
import com.example.domain.soundfont.model.SoundOutputEngine
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class DeepSeekAiStyleArchitectTest {

    private var savedOutputEngine = SoundOutputEngine.YAMAHA_HARDWARE
    private var savedArrangerEngine = ArrangerEngineType.YAMAHA
    private var savedBpm = 120f

    @Before
    fun setUp() {
        savedOutputEngine = MidiState.soundOutputEngine
        savedArrangerEngine = MidiState.activeArrangerEngine
        savedBpm = MidiRhythmState.bpm
        SoundFontWaveformAnalyzer.clearCache()
    }

    @After
    fun tearDown() {
        MidiRhythmState.isPlaying = false
        MidiRhythmState.isRecording = false
        MidiState.soundOutputEngine = savedOutputEngine
        MidiState.activeArrangerEngine = savedArrangerEngine
        MidiRhythmState.bpm = savedBpm
    }

    private fun sampleSoundFonts(): List<SoundFontVoice> = listOf(
        SoundFontVoice(
            id = "sf_drum_forro#128#0",
            name = "Bateria Forro Pro",
            category = "Drums",
            filePath = "/storage/forro_kit.sf2",
            fileType = SoundFontType.SF2,
            bank = 128,
            program = 0
        ),
        SoundFontVoice(
            id = "sf_bass_warm#0#33",
            name = "Baixo Quente Finger",
            category = "Bass",
            filePath = "/storage/warm_bass.sf2",
            fileType = SoundFontType.SF2,
            bank = 0,
            program = 33
        ),
        SoundFontVoice(
            id = "sf_sanfona#0#21",
            name = "Sanfona Scandalli",
            category = "Accordion",
            filePath = "/storage/sanfona.sf2",
            fileType = SoundFontType.SF2,
            bank = 0,
            program = 21
        )
    )

    @Test
    fun testContextBuilder_IncludesSoundBank_DspBank_DrumEditor_AndAcousticProfiles() {
        val bassProfile = SoundFontAcousticProfile(
            voiceId = "sf_bass_warm#0#33",
            lowPct = 78,
            midPct = 17,
            highPct = 5,
            attackMs = 8,
            crestFactor = 2.8f,
            toneCharacter = "Sub-grave Encorpado",
            keyRange = "E1..G4",
            isStereo = false,
            isDrumKit = false,
            analyzedFromDisk = true
        )
        val drumProfile = SoundFontAcousticProfile(
            voiceId = "sf_drum_forro#128#0",
            lowPct = 48,
            midPct = 30,
            highPct = 22,
            attackMs = 3,
            crestFactor = 6.2f,
            toneCharacter = "Bumbo/Grave Pesado",
            keyRange = "C1..A5",
            isStereo = true,
            isDrumKit = true,
            mappedDrumKeys = listOf(36, 38, 42, 46, 49, 54, 80, 81),
            analyzedFromDisk = true
        )
        val sfSnapshot = AiAppMusicalSnapshot(
            soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL,
            currentArrangerEngine = ArrangerEngineType.KORG_PA,
            currentBpm = 94f,
            soundFontVoices = sampleSoundFonts(),
            yamahaDrumKits = InstrumentDatabase.drumKits,
            yamahaInstruments = InstrumentDatabase.instruments,
            acousticProfiles = mapOf(
                bassProfile.voiceId to bassProfile,
                drumProfile.voiceId to drumProfile
            )
        )
        val sfPrompt = AiStyleContextBuilder.buildPhase1SystemPrompt(
            sfSnapshot,
            listOf(StyleSection.MAIN_A, StyleSection.MAIN_B, StyleSection.MAIN_C, StyleSection.MAIN_D)
        )
        assertTrue("Prompt deve listar SoundFont de bateria", sfPrompt.contains("sf_drum_forro#128#0"))
        assertTrue("Prompt deve incluir perfil de onda real do baixo", sfPrompt.contains("grave=78%"))
        assertTrue("Prompt deve incluir peças MIDI reais do kit SF2", sfPrompt.contains("peçasMIDI=36,38,42,46,49,54,80,81"))
        assertTrue("Prompt deve expor banco de DSPs (Hall 2, Chorus 1, Delay L,R)", sfPrompt.contains("Hall 2") && sfPrompt.contains("Delay L,R"))
        assertTrue("Prompt deve expor Editor de Bateria (drumSetup)", sfPrompt.contains("drumSetup"))
        assertTrue("Prompt deve reforçar sandbox somente-dados", sfPrompt.contains("SANDBOX ESTRITO"))
    }

    @Test
    fun testTruncatedAndLooseJson_IsRepairedAndParsedWithoutError() {
        val snapshot = AiAppMusicalSnapshot(
            soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL,
            currentArrangerEngine = ArrangerEngineType.YAMAHA,
            currentBpm = 120f,
            soundFontVoices = sampleSoundFonts(),
            yamahaDrumKits = InstrumentDatabase.drumKits,
            yamahaInstruments = InstrumentDatabase.instruments
        )

        // Simula resposta real truncada no meio (finish_reason == "length"), com números como string,
        // vírgula sobrando, tracks em mapa e notas em objeto {step, note, vel, dur}!
        val truncatedLooseJson = """
            ```json
            {
              "styleName": "Forró Romântico 94",
              "summaryPt": "Groove salvo mesmo com truncamento.",
              "bpm": "94",
              "timeSigNumerator": "4",
              "timeSigDenominator": "4",
              "arrangerEngine": "KORG_PA",
              "masterDsp": {
                "reverbType": "Hall 2",
                "chorusType": "Chorus 2",
                "dsp1Type": "Delay L,R"
              },
              "drumSetup": {
                "10": [
                  {"note": "36", "pitchCoarse": "62", "level": "124", "pan": "64", "reverb": "10", "chorus": "0"},
                  {"note": 38, "pitchCoarse": 66, "level": 114, "pan": 58, "reverb": 35, "chorus": 0},
                ]
              },
              "tracks": {
                "10": {"role": "Bateria", "isDrum": true, "soundSource": "SOUNDFONT", "soundFontId": "sf_drum_forro#128#0", "volume": "112", "dsp": "15"},
                "11": {"role": "Baixo", "isDrum": false, "soundSource": "SOUNDFONT", "soundFontId": "sf_bass_warm#0#33", "volume": "106"}
              },
              "sections": {
                "MAIN_A": {
                  "measures": "2",
                  "patterns": {
                    "10": [{"step": 0, "note": 36, "vel": 118, "dur": 1}, [4, 38, 98, 1]],
                    "11": [[0, 36, 110, 3], [6, 43, 96, 2]]
                  }
                },
                "MAIN_B": {
                  "measures": 2,
                  "patterns": {
                    "10": [[0, 36, 120, 1], [4, 38, 102, 1], [8, 36, 11
        """.trimIndent()

        val plan = AiStyleSanitizerAndApplier.parseAndSanitize(
            rawJsonText = truncatedLooseJson,
            userPrompt = "forro romantico 94 bpm korg",
            snapshot = snapshot
        )

        assertEquals("Forró Romântico 94", plan.styleName)
        assertEquals(94f, plan.bpm, 0.01f)
        assertEquals(ArrangerEngineType.KORG_PA, plan.arrangerEngine)
        assertEquals("Hall 2", plan.masterDsp.reverbType)
        assertEquals("Chorus 2", plan.masterDsp.chorusType)
        assertEquals("Delay L,R", plan.masterDsp.dsp1Type)
        assertEquals(2, plan.drumSetup[10]?.size)
        assertTrue("MAIN_A deve ter sido integralmente preservada", plan.sections.containsKey(StyleSection.MAIN_A))
        assertTrue("Notas completas de MAIN_B antes do corte devem ser salvas", plan.sections[StyleSection.MAIN_B]?.notesByChannel?.get(10)?.size == 2)
    }

    @Test
    fun testSanitizerAndApplier_AppliesMasterDsp_DrumSetup_Sandbox_AndMonophonicBass() {
        val snapshot = AiAppMusicalSnapshot(
            soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL,
            currentArrangerEngine = ArrangerEngineType.YAMAHA,
            currentBpm = 120f,
            soundFontVoices = sampleSoundFonts(),
            yamahaDrumKits = InstrumentDatabase.drumKits,
            yamahaInstruments = InstrumentDatabase.instruments
        )

        val rawAiJson = """
            {
              "styleName": "Forro Pro DSP",
              "summaryPt": "Forró 94 BPM com Korg Pa, DSP e bateria afinada.",
              "bpm": 94,
              "timeSigNumerator": 4,
              "timeSigDenominator": 4,
              "arrangerEngine": "KORG_PA",
              "masterDsp": {
                "reverbType": "Plate 1",
                "chorusType": "Symphonic 1",
                "dsp1Type": "Echo"
              },
              "drumSetup": {
                "10": [
                  {"note": 36, "pitchCoarse": 61, "pitchFine": 64, "level": 124, "pan": 64, "reverb": 8, "chorus": 0},
                  {"note": 38, "pitchCoarse": 67, "pitchFine": 64, "level": 112, "pan": 56, "reverb": 38, "chorus": 4}
                ]
              },
              "tracks": [
                {"channel": 10, "role": "Bateria", "isDrum": true, "soundSource": "SOUNDFONT", "soundFontId": "sf_drum_forro#128#0", "volume": 110, "dsp": 20},
                {"channel": 11, "role": "Baixo", "isDrum": false, "soundSource": "SOUNDFONT", "soundFontId": "../../etc/passwd", "soundFontName": "Baixo Quente Finger", "volume": 108},
                {"channel": 15, "role": "Sanfona", "isDrum": false, "soundSource": "SOUNDFONT", "soundFontId": "sf_sanfona#0#21", "volume": 95, "dsp": 35}
              ],
              "sections": {
                "MAIN_A": {
                  "measures": 2,
                  "patterns": {
                    "10": [[0, 36, 150, 1], [4, 38, 95, 1]],
                    "11": [[0, 36, 112, 8], [4, 43, 100, 4], [4, 48, 90, 2]]
                  }
                }
              }
            }
        """.trimIndent()

        val plan = AiStyleSanitizerAndApplier.parseAndSanitize(rawAiJson, "forro korg", snapshot)
        MidiState.soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL
        AiStyleSanitizerAndApplier.applyToApp(plan, startPlayback = false)

        assertEquals(ArrangerEngineType.KORG_PA, MidiState.activeArrangerEngine)
        val drumTrack = MidiRhythmState.sectionTracks[StyleSection.MAIN_A]!!.first { it.channel == 10 }
        assertEquals(20, drumTrack.dsp)
        assertEquals("Editor de bateria deve aplicar afinação do bumbo (36)", 61, drumTrack.drumParams[36]?.pitchCoarse)
        assertEquals("Editor de bateria deve aplicar reverb da caixa (38)", 38, drumTrack.drumParams[38]?.reverb)
        assertEquals("Editor de bateria deve sincronizar liveDrumParams", 67, MidiState.liveDrumParams[38]?.pitchCoarse)

        val bassTrack = MidiRhythmState.sectionTracks[StyleSection.MAIN_A]!!.first { it.channel == 11 }
        assertEquals("Path traversal bloqueado e resolvido para SF2 real", "sf_bass_warm#0#33", bassTrack.soundFontVoice?.id)
        assertEquals("Baixo monofônico deduplicado", 2, bassTrack.notes.size)
        assertTrue(bassTrack.notes[0].tick + bassTrack.notes[0].durationTicks < bassTrack.notes[1].tick)
    }

    @Test
    fun testZeroRamWaveformAnalyzer_DistinguishesSubBassFromBrightToneDirectlyFromDisk() {
        val tempSf2 = File.createTempFile("test_wave_", ".sf2")
        try {
            val sampleRate = 44100
            val samplesPerWave = 2048
            val smplOffset = 64L

            RandomAccessFile(tempSf2, "rw").use { raf ->
                // Header placeholder (64 bytes)
                raf.write(ByteArray(smplOffset.toInt()))
                // Wave 0: 80 Hz sub-bass sine wave (samples 0..2047)
                writeSinePcm16(raf, samplesPerWave, sampleRate, freqHz = 80.0)
                // Wave 1: 5500 Hz bright wave (samples 2048..4095)
                writeSinePcm16(raf, samplesPerWave, sampleRate, freqHz = 5500.0)
            }

            val bassVoice = SoundFontVoice(
                id = "test_bass#0#33",
                name = "Sub Bass Teste",
                category = "Bass",
                filePath = tempSf2.absolutePath,
                fileType = SoundFontType.SF2,
                bank = 0,
                program = 33
            )
            val brightVoice = SoundFontVoice(
                id = "test_bright#0#80",
                name = "Lead Brilhante Teste",
                category = "Synth",
                filePath = tempSf2.absolutePath,
                fileType = SoundFontType.SF2,
                bank = 0,
                program = 80
            )

            val fakeMeta = SoundFontMetadata(
                name = "TestBank",
                filePath = tempSf2.absolutePath,
                type = SoundFontType.SF2,
                presets = listOf(
                    SoundFontPreset(
                        bank = 0,
                        program = 33,
                        name = "Sub Bass Teste",
                        zones = listOf(
                            InstrumentZone(
                                lowKey = 24,
                                highKey = 60,
                                sampleHeader = SampleHeader(
                                    id = 0,
                                    name = "Bass80Hz",
                                    startOffset = 0L,
                                    endOffset = samplesPerWave.toLong(),
                                    startLoop = 0L,
                                    endLoop = samplesPerWave.toLong(),
                                    sampleRate = sampleRate
                                )
                            )
                        )
                    ),
                    SoundFontPreset(
                        bank = 0,
                        program = 80,
                        name = "Lead Brilhante Teste",
                        zones = listOf(
                            InstrumentZone(
                                lowKey = 48,
                                highKey = 96,
                                sampleHeader = SampleHeader(
                                    id = 1,
                                    name = "Bright5500Hz",
                                    startOffset = samplesPerWave.toLong(),
                                    endOffset = (samplesPerWave * 2).toLong(),
                                    startLoop = 0L,
                                    endLoop = samplesPerWave.toLong(),
                                    sampleRate = sampleRate
                                )
                            )
                        )
                    )
                ),
                smplChunkOffset = smplOffset,
                smplChunkLength = (samplesPerWave * 2 * 2).toLong()
            )

            val bassProfile = SoundFontWaveformAnalyzer.analyzeVoice(bassVoice) { fakeMeta }
            val brightProfile = SoundFontWaveformAnalyzer.analyzeVoice(brightVoice) { fakeMeta }

            assertNotNull(bassProfile)
            assertNotNull(brightProfile)
            assertTrue("Onda de 80 Hz deve ter alta energia grave (lowPct=${bassProfile!!.lowPct})", bassProfile.lowPct >= 65)
            assertTrue("Onda de 80 Hz deve ter baixo brilho (highPct=${bassProfile.highPct})", bassProfile.highPct <= 10)
            assertTrue("Onda de 5500 Hz deve ter alto brilho (highPct=${brightProfile!!.highPct})", brightProfile.highPct >= 50)
            assertTrue("Onda de 5500 Hz deve ter pouco sub-grave (lowPct=${brightProfile.lowPct})", brightProfile.lowPct <= 10)
            assertTrue("Perfil do baixo deve indicar leitura real em disco", bassProfile.analyzedFromDisk)
        } finally {
            tempSf2.delete()
        }
    }

    @Test
    fun testDeepSeekClient_TwoPhaseGeneration_MergesMainAndFillSectionsCleanly() = runTest {
        val snapshot = AiAppMusicalSnapshot(
            soundOutputEngine = SoundOutputEngine.YAMAHA_HARDWARE,
            currentArrangerEngine = ArrangerEngineType.YAMAHA,
            currentBpm = 94f,
            soundFontVoices = emptyList(),
            yamahaDrumKits = InstrumentDatabase.drumKits,
            yamahaInstruments = InstrumentDatabase.instruments
        )

        val unconfiguredClient = DeepSeekStyleClient(
            apiKeyProvider = { "DEEPSEEK_API_KEY_DEFAULT_VALUE" },
            transport = DeepSeekHttpTransport { _, _, _ ->
                fail("Não deve chamar a rede quando a chave ainda é placeholder")
                200 to ""
            }
        )
        try {
            unconfiguredClient.generateStyle("forro 94 bpm", AiStyleScope.ESSENTIAL, snapshot)
            fail("Deveria lançar MissingDeepSeekApiKeyException")
        } catch (_: MissingDeepSeekApiKeyException) {
            // Esperado
        }

        val phase1Envelope = """
            {
              "id": "chatcmpl-p1",
              "choices": [{
                "index": 0,
                "message": {
                  "role": "assistant",
                  "content": "{\"styleName\":\"Forro 2 Fases\",\"bpm\":94,\"arrangerEngine\":\"KORG_PA\",\"masterDsp\":{\"reverbType\":\"Hall 2\",\"chorusType\":\"Chorus 1\",\"dsp1Type\":\"Delay L,R\"},\"sections\":{\"MAIN_A\":{\"measures\":2,\"patterns\":{\"10\":[[0,36,115,1]],\"11\":[[0,36,105,3]]}},\"MAIN_B\":{\"measures\":2,\"patterns\":{\"10\":[[0,36,118,1],[4,38,100,1]]}}}}"
                }
              }]
            }
        """.trimIndent()

        val phase2Envelope = """
            {
              "id": "chatcmpl-p2",
              "choices": [{
                "index": 0,
                "message": {
                  "role": "assistant",
                  "content": "{\"sections\":{\"FILL_A\":{\"measures\":1,\"patterns\":{\"10\":[[12,38,110,0.5],[15,49,122,1]]}},\"BREAK\":{\"measures\":1,\"patterns\":{\"10\":[[0,36,125,1],[0,49,122,1]]}},\"INTRO_A\":{\"measures\":2,\"patterns\":{\"11\":[[0,36,105,4]]}},\"ENDING_A\":{\"measures\":2,\"patterns\":{\"11\":[[0,36,108,8]]}}}}"
                }
              }]
            }
        """.trimIndent()

        var callCount = 0
        val progressStages = mutableListOf<String>()
        val twoPhaseClient = DeepSeekStyleClient(
            apiKeyProvider = { "sk-test-valid-key" },
            transport = DeepSeekHttpTransport { url, _, _ ->
                assertEquals("https://api.deepseek.com/chat/completions", url)
                callCount++
                if (callCount == 1) 200 to phase1Envelope else 200 to phase2Envelope
            }
        )

        val plan = twoPhaseClient.generateStyle(
            userPrompt = "forro romantico 94 bpm motor korg",
            scope = AiStyleScope.FULL,
            snapshot = snapshot,
            onProgress = { progressStages.add(it) }
        )

        assertEquals("Estilo FULL deve executar 2 fases separadas para evitar truncamento", 2, callCount)
        assertTrue("Deve reportar progresso das 2 etapas", progressStages.size >= 2)
        assertEquals("Forro 2 Fases", plan.styleName)
        assertEquals("Hall 2", plan.masterDsp.reverbType)
        assertTrue(plan.sections.containsKey(StyleSection.MAIN_A))
        assertTrue(plan.sections.containsKey(StyleSection.MAIN_B))
        assertTrue(plan.sections.containsKey(StyleSection.FILL_A))
        assertTrue(plan.sections.containsKey(StyleSection.BREAK))
        assertTrue(plan.sections.containsKey(StyleSection.INTRO_A))
        assertTrue(plan.sections.containsKey(StyleSection.ENDING_A))
        assertNull("Modo YAMAHA_HARDWARE não deve forçar SoundFont", plan.tracks.first().soundFontVoice)
    }

    @Test
    fun testAutoTrimMeasures_EliminatesSilentTrailingMeasureWhilePreservingFullTwoMeasureGrooves() {
        val snapshot = AiAppMusicalSnapshot(
            soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL,
            currentArrangerEngine = ArrangerEngineType.KORG_PA,
            currentBpm = 94f,
            soundFontVoices = sampleSoundFonts(),
            yamahaDrumKits = InstrumentDatabase.drumKits,
            yamahaInstruments = InstrumentDatabase.instruments
        )

        val json = """
            {
              "styleName": "Auto Measure Teste",
              "bpm": 94,
              "timeSigNumerator": 4,
              "timeSigDenominator": 4,
              "arrangerEngine": "KORG_PA",
              "sections": {
                "MAIN_A": {
                  "measures": 2,
                  "patterns": {
                    "10": [[0, 36, 118, 1], [4, 38, 100, 1], [8, 36, 115, 1], [12, 38, 102, 1]],
                    "11": [[0, 36, 110, 4], [8, 43, 100, 4]]
                  }
                },
                "MAIN_B": {
                  "measures": 2,
                  "patterns": {
                    "10": [[0, 36, 118, 1], [16, 36, 118, 1], [20, 38, 105, 1]],
                    "11": [[0, 36, 110, 4], [16, 43, 105, 4]]
                  }
                }
              }
            }
        """.trimIndent()

        val plan = AiStyleSanitizerAndApplier.parseAndSanitize(json, "forro 1 compasso", snapshot)
        assertEquals(
            "MAIN_A declarou measures=2 mas só escreveu no compasso 1 (steps 0..15) — deve ajustar automaticamente para 1!",
            1,
            plan.sections[StyleSection.MAIN_A]?.measures
        )
        assertEquals(
            "MAIN_B ocupou de fato os 2 compassos (steps 0..20) — deve manter 2!",
            2,
            plan.sections[StyleSection.MAIN_B]?.measures
        )

        AiStyleSanitizerAndApplier.applyToApp(plan, startPlayback = false)
        assertEquals(1, MidiRhythmState.sectionMeasures[StyleSection.MAIN_A])
        assertEquals(2, MidiRhythmState.sectionMeasures[StyleSection.MAIN_B])
    }

    @Test
    fun testVoicesOnlyMode_AppliesRight1Right2Left_Harmony_AndSavesCustomMultiVoiceCombo() = runTest {
        val snapshot = AiAppMusicalSnapshot(
            soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL,
            currentArrangerEngine = ArrangerEngineType.KORG_PA,
            currentBpm = 94f,
            soundFontVoices = sampleSoundFonts(),
            yamahaDrumKits = InstrumentDatabase.drumKits,
            yamahaInstruments = InstrumentDatabase.instruments
        )

        val voicesEnvelope = """
            {
              "id": "chatcmpl-voices",
              "choices": [{
                "index": 0,
                "message": {
                  "role": "assistant",
                  "content": "{\"styleName\":\"Combo Forró IA\",\"summaryPt\":\"Sanfona no Right 1, Dueto e Baixo na esquerda.\",\"masterDsp\":{\"reverbType\":\"Hall 2\",\"chorusType\":\"Chorus 1\",\"dsp1Type\":\"No Effect\"},\"livePerformance\":{\"splitPoint\":54,\"voices\":[{\"slot\":1,\"enabled\":true,\"layerMode\":1,\"soundSource\":\"SOUNDFONT\",\"soundFontId\":\"sf_sanfona#0#21\",\"volume\":115,\"reverb\":40,\"octaveShift\":0},{\"slot\":3,\"enabled\":true,\"layerMode\":4,\"soundSource\":\"SOUNDFONT\",\"soundFontId\":\"sf_bass_warm#0#33\",\"volume\":104,\"reverb\":10,\"octaveShift\":0}],\"harmony\":{\"effectMode\":\"DUET\",\"closeHarmony\":true,\"wideHarmony\":false,\"harmonyVolumePercent\":80},\"bankSave\":{\"saveCustomMultiVoiceName\":\"Forró Ao Vivo IA\"}}}"
                }
              }]
            }
        """.trimIndent()

        val client = DeepSeekStyleClient(
            apiKeyProvider = { "sk-test-valid-key" },
            transport = DeepSeekHttpTransport { _, _, _ -> 200 to voicesEnvelope }
        )

        val plan = client.generateStyle(
            userPrompt = "coloque sanfona no right 1, baixo na mao esquerda, ative dueto e salve como Forró Ao Vivo IA",
            scope = AiStyleScope.VOICES_ONLY,
            snapshot = snapshot
        )

        assertTrue("Modo VOICES_ONLY não deve exigir seções de ritmo", !plan.hasRhythmSections)
        assertNotNull(plan.livePerformance)

        MidiState.soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL
        com.example.domain.preset.MultiVoicePresetBank.customUserPresets.removeAll { it.name == "Forró Ao Vivo IA" }
        AiStyleSanitizerAndApplier.applyToApp(plan, startPlayback = false)

        val r1 = com.example.domain.models.VoiceEngine.channels[com.example.domain.models.VoiceEngine.CH_RIGHT1]
        val left = com.example.domain.models.VoiceEngine.channels[com.example.domain.models.VoiceEngine.CH_LEFT]
        assertEquals("sf_sanfona#0#21", r1.soundFontVoice?.id)
        assertEquals("sf_bass_warm#0#33", left.soundFontVoice?.id)
        assertEquals(com.example.RightHandHarmonyEffectMode.DUET, MidiState.rightHandEffectMode)
        assertTrue(MidiState.enableCloseHarmony)
        assertTrue(
            "Combinação personalizada deve ser salva em Combos Usuário (MultiVoices)",
            com.example.domain.preset.MultiVoicePresetBank.customUserPresets.any { it.name == "Forró Ao Vivo IA" }
        )
    }

    @Test
    fun testStrictLiveVoiceIsolation_RhythmPromptNeverTouchesRight1OrMultiVoices() {
        val snapshot = AiAppMusicalSnapshot(
            soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL,
            currentArrangerEngine = ArrangerEngineType.KORG_PA,
            currentBpm = 94f,
            soundFontVoices = sampleSoundFonts(),
            yamahaDrumKits = InstrumentDatabase.drumKits,
            yamahaInstruments = InstrumentDatabase.instruments
        )

        // Configura um estado conhecido de Right 1 e Harmonia antes da IA rodar
        val r1 = com.example.domain.models.VoiceEngine.channels[com.example.domain.models.VoiceEngine.CH_RIGHT1]
        r1.soundFontVoice = null
        r1.voiceName = "MeuPianoOriginal"
        MidiState.rightHandEffectMode = com.example.RightHandHarmonyEffectMode.OFF

        // Mesmo que a DeepSeek alucine um bloco livePerformance em um pedido simples de ritmo,
        // a guarda estrita DEVE descartar 100% o bloco livePerformance!
        val hallucinatedLiveJson = """
            {
              "styleName": "Forró Isolado",
              "bpm": 94,
              "arrangerEngine": "KORG_PA",
              "livePerformance": {
                "voices": [{"slot": 1, "enabled": true, "layerMode": 1, "soundSource": "SOUNDFONT", "soundFontId": "sf_sanfona#0#21", "volume": 120}],
                "harmony": {"effectMode": "DUET", "closeHarmony": true}
              },
              "sections": {
                "MAIN_A": {
                  "measures": 1,
                  "patterns": {
                    "10": [[0, 36, 118, 1], [4, 38, 100, 1]],
                    "11": [[0, 36, 110, 4]]
                  }
                }
              }
            }
        """.trimIndent()

        val plan = AiStyleSanitizerAndApplier.parseAndSanitize(
            rawJsonText = hallucinatedLiveJson,
            userPrompt = "crie um forro romantico 94 bpm",
            snapshot = snapshot,
            applyMode = AiApplyMode.REPLACE_FULL
        )

        assertNull("Pedido de ritmo SEM menção a vozes ao vivo deve descartar livePerformance!", plan.livePerformance)
        MidiState.soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL
        AiStyleSanitizerAndApplier.applyToApp(plan, startPlayback = false)

        assertEquals("Right 1 não pode ter sido alterado!", "MeuPianoOriginal", r1.voiceName)
        assertNull("Right 1 não pode ter recebido SoundFont sem pedido!", r1.soundFontVoice)
        assertEquals(com.example.RightHandHarmonyEffectMode.OFF, MidiState.rightHandEffectMode)
    }

    @Test
    fun testCompleteCurrentStyle_PreservesUserRecordedDrumsAndBassWhileCompletingMissingTracks() = runTest {
        // 1. Músico grava manualmente Bateria (CH 10) e Baixo (CH 11) em MAIN_A com swing próprio!
        val userDrumTrack = com.example.RhythmTrack("Rhythm 2", 10, 127, 0, 0, true).apply {
            soundFontVoice = sampleSoundFonts()[0]
            notes = listOf(
                com.example.RecordedNote(tick = 0, note = 36, velocity = 121, durationTicks = 480),
                com.example.RecordedNote(tick = 1152, note = 42, velocity = 92, durationTicks = 240), // swing ~60%
                com.example.RecordedNote(tick = 1920, note = 38, velocity = 114, durationTicks = 480),
                com.example.RecordedNote(tick = 3072, note = 42, velocity = 90, durationTicks = 240)
            )
        }
        val userBassTrack = com.example.RhythmTrack("Bass", 11, 0, 112, 33, false).apply {
            soundFontVoice = sampleSoundFonts()[1]
            notes = listOf(
                com.example.RecordedNote(tick = 0, note = 36, velocity = 115, durationTicks = 1200),
                com.example.RecordedNote(tick = 1920, note = 43, velocity = 109, durationTicks = 1200)
            )
        }
        val mainATracks = (9..16).map { ch ->
            when (ch) {
                10 -> userDrumTrack
                11 -> userBassTrack
                else -> com.example.RhythmTrack("Track $ch", ch, 0, 112, 0, ch == 9)
            }
        }
        MidiRhythmState.bpm = 96f
        MidiRhythmState.currentSection = StyleSection.MAIN_A
        MidiRhythmState.sectionMeasures[StyleSection.MAIN_A] = 1
        MidiRhythmState.sectionTracks[StyleSection.MAIN_A] = mainATracks

        val inspected = CurrentStyleInspector.inspectCurrentStyle()
        assertTrue("Deve detectar CH 10 e CH 11 como gravados", inspected.recordedChannels == setOf(10, 11))
        assertTrue("Deve medir swing real >= 58% (medido=${inspected.measuredSwingPercent})", inspected.measuredSwingPercent >= 58)

        val snapshot = AiAppMusicalSnapshot(
            soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL,
            currentArrangerEngine = ArrangerEngineType.KORG_PA,
            currentBpm = 96f,
            soundFontVoices = sampleSoundFonts(),
            yamahaDrumKits = InstrumentDatabase.drumKits,
            yamahaInstruments = InstrumentDatabase.instruments,
            currentStyle = inspected
        )

        val completeJson = """
            {
              "styleName": "Meu Forró Completado",
              "summaryPt": "Preservadas bateria e baixo originais; adicionada sanfona e guitarra.",
              "bpm": 96,
              "arrangerEngine": "KORG_PA",
              "tracks": [
                {"channel": 10, "role": "Bateria", "isDrum": true, "volume": 80},
                {"channel": 11, "role": "Baixo", "isDrum": false, "volume": 80},
                {"channel": 15, "role": "Sanfona", "isDrum": false, "soundSource": "SOUNDFONT", "soundFontId": "sf_sanfona#0#21", "volume": 95}
              ],
              "sections": {
                "MAIN_A": {
                  "measures": 1,
                  "patterns": {
                    "10": [[0, 36, 50, 1]],
                    "11": [[0, 48, 50, 1]],
                    "15": [[0, 60, 100, 2], [4, 64, 96, 2], [8, 67, 102, 2]]
                  }
                }
              }
            }
        """.trimIndent()

        val plan = AiStyleSanitizerAndApplier.parseAndSanitize(
            rawJsonText = completeJson,
            userPrompt = "complete meu ritmo preservando bateria e baixo",
            snapshot = snapshot,
            applyMode = AiApplyMode.COMPLETE_PRESERVE_USER_TRACKS,
            preservedUserChannels = inspected.recordedChannels
        )

        MidiState.soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL
        AiStyleSanitizerAndApplier.applyToApp(plan, startPlayback = false)

        val resultingMainA = MidiRhythmState.sectionTracks[StyleSection.MAIN_A]!!
        val keptDrums = resultingMainA.first { it.channel == 10 }
        val keptBass = resultingMainA.first { it.channel == 11 }
        val addedSanfona = resultingMainA.first { it.channel == 15 }

        assertEquals("Bateria gravada pelo usuário deve ficar 100% intacta (4 notas)", 4, keptDrums.notes.size)
        assertEquals("Velocity original do bumbo do usuário preservada", 121, keptDrums.notes[0].velocity)
        assertEquals("Baixo gravado pelo usuário deve ficar 100% intacto (2 notas)", 2, keptBass.notes.size)
        assertEquals("Sanfona faltante deve ter sido preenchida pela IA", 3, addedSanfona.notes.size)
        assertEquals("sf_sanfona#0#21", addedSanfona.soundFontVoice?.id)
    }

    @Test
    fun testSurgicalRefinePatch_UpdatesOnlyReverbAndGuitarWithoutTouchingRecordedDrumsOrBass() {
        val snapshot = AiAppMusicalSnapshot(
            soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL,
            currentArrangerEngine = ArrangerEngineType.KORG_PA,
            currentBpm = 94f,
            soundFontVoices = sampleSoundFonts(),
            yamahaDrumKits = InstrumentDatabase.drumKits,
            yamahaInstruments = InstrumentDatabase.instruments
        )

        // Aplica um estilo base primeiro
        val baseJson = """
            {
              "styleName": "Base Forró",
              "bpm": 94,
              "arrangerEngine": "KORG_PA",
              "tracks": [
                {"channel": 10, "role": "Bateria", "isDrum": true, "soundSource": "SOUNDFONT", "soundFontId": "sf_drum_forro#128#0", "volume": 110, "reverb": 15},
                {"channel": 11, "role": "Baixo", "isDrum": false, "soundSource": "SOUNDFONT", "soundFontId": "sf_bass_warm#0#33", "volume": 105, "reverb": 10},
                {"channel": 13, "role": "Guitarra", "isDrum": false, "soundSource": "SOUNDFONT", "soundFontId": "sf_bass_warm#0#33", "volume": 80, "reverb": 20}
              ],
              "sections": {
                "MAIN_A": {
                  "measures": 1,
                  "patterns": {
                    "10": [[0, 36, 118, 1], [4, 38, 102, 1]],
                    "11": [[0, 36, 110, 4], [8, 43, 100, 4]],
                    "13": [[2, 64, 88, 1], [6, 67, 86, 1]]
                  }
                }
              }
            }
        """.trimIndent()
        MidiState.soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL
        val basePlan = AiStyleSanitizerAndApplier.parseAndSanitize(baseJson, "forro base", snapshot)
        AiStyleSanitizerAndApplier.applyToApp(basePlan, startPlayback = false)

        // Agora aplica um PATCH CIRÚRGICO pedindo só mais reverb e troca da pista CH 13!
        val patchJson = """
            {
              "styleName": "Mais Reverb + Nova Guitarra",
              "summaryPt": "Alterado reverb Master para Plate 2 e atualizado timbre/reverb do CH 13.",
              "bpm": null,
              "arrangerEngine": null,
              "masterDsp": {"reverbType": "Plate 2", "chorusType": null, "dsp1Type": null},
              "trackPatches": [
                {"channel": 13, "soundSource": "SOUNDFONT", "soundFontId": "sf_sanfona#0#21", "reverb": 58, "volume": 92}
              ]
            }
        """.trimIndent()

        val patchPlan = AiStyleSanitizerAndApplier.parseAndSanitize(
            rawJsonText = patchJson,
            userPrompt = "coloque mais reverb e mude a guitarra",
            snapshot = snapshot,
            applyMode = AiApplyMode.SURGICAL_PATCH
        )

        assertEquals("Plate 2", patchPlan.masterDsp.reverbType)
        assertNull("Chorus omitido no patch deve permanecer null", patchPlan.masterDsp.chorusType)
        assertEquals(1, patchPlan.trackPatches.size)

        AiStyleSanitizerAndApplier.applyToApp(patchPlan, startPlayback = false)

        val tracksAfter = MidiRhythmState.sectionTracks[StyleSection.MAIN_A]!!
        val drumsAfter = tracksAfter.first { it.channel == 10 }
        val bassAfter = tracksAfter.first { it.channel == 11 }
        val ch13After = tracksAfter.first { it.channel == 13 }

        assertEquals("BPM não citado deve continuar intacto", 94f, MidiRhythmState.bpm, 0.01f)
        assertEquals("Notas da bateria não podem ser apagadas", 2, drumsAfter.notes.size)
        assertEquals("Notas do baixo não podem ser apagadas", 2, bassAfter.notes.size)
        assertEquals("Reverb do baixo não citado continua intacto", 10, bassAfter.reverb)
        assertEquals("CH 13 deve receber o novo timbre", "sf_sanfona#0#21", ch13After.soundFontVoice?.id)
        assertEquals("CH 13 deve receber novo reverb", 58, ch13After.reverb)
        assertEquals("CH 13 deve receber novo volume", 92, ch13After.volume)
        assertEquals("Notas existentes do CH 13 preservadas quando patch não envia sections", 2, ch13After.notes.size)
    }

    @Test
    fun testReferenceAudioAnalyzer_Detects120BpmAndKickSnareGridFromSyntheticPcm() {
        val sampleRate = 11025
        val durationSec = 8.0
        val totalSamples = (sampleRate * durationSec).toInt()
        val pcm = FloatArray(totalSamples)

        // Sintetiza 8 segundos de batida exata em 120 BPM (0.5s por beat, 2.0s por compasso 4/4):
        // Bumbo 70 Hz nos tempos 1 e 3 (steps 0 e 8); Caixa 900 Hz nos tempos 2 e 4 (steps 4 e 12)
        val beatSamples = (sampleRate * 0.5).toInt()
        var beatIdx = 0
        while (beatIdx * beatSamples < totalSamples) {
            val start = beatIdx * beatSamples
            val isKick = (beatIdx % 2 == 0)
            val freq = if (isKick) 70.0 else 950.0
            val hitLen = (sampleRate * 0.09).toInt()
            for (i in 0 until hitLen) {
                val pos = start + i
                if (pos >= totalSamples) break
                val env = kotlin.math.exp(-i.toDouble() / (hitLen * 0.35))
                pcm[pos] += (sin(2.0 * PI * freq * i.toDouble() / sampleRate.toDouble()) * env * 0.85).toFloat()
            }
            beatIdx++
        }

        val profile = ReferenceAudioAnalyzer.analyzeMonoPcm(
            samples = pcm,
            sampleRate = sampleRate,
            fileName = "teste_120bpm.mp3",
            durationSec = durationSec.toFloat()
        )

        assertTrue(
            "Deve detectar 120 BPM próximo de 120 (detectado=${profile.detectedBpm})",
            profile.detectedBpm in 116f..124f
        )
        assertEquals(4, profile.estimatedTimeSigNum)
        assertTrue(
            "Steps de bumbo devem conter tempo 1 (step 0): ${profile.kickSteps16}",
            profile.kickSteps16.contains(0)
        )
        assertTrue(
            "Prompt formatado deve conter BPM e instruções de referência",
            profile.formatForPrompt().contains("teste_120bpm.mp3")
        )
    }

    private fun writeSinePcm16(raf: RandomAccessFile, sampleCount: Int, sampleRate: Int, freqHz: Double) {
        val buf = ByteArray(sampleCount * 2)
        for (i in 0 until sampleCount) {
            val angle = 2.0 * PI * freqHz * i.toDouble() / sampleRate.toDouble()
            val v = (sin(angle) * 28000.0).roundToInt().coerceIn(-32768, 32767)
            buf[i * 2] = (v and 0xFF).toByte()
            buf[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        raf.write(buf)
    }
}
