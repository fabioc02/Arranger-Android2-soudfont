package com.example.domain.ai

import com.example.ArrangerEngineType
import com.example.InstrumentDatabase
import com.example.MidiRhythmState
import com.example.MidiState
import com.example.RightHandHarmonyEffectMode
import com.example.StyleSection
import com.example.YamahaVoice
import com.example.domain.preset.MultiVoicePresetBank
import com.example.domain.soundfont.model.SoundFontVoice
import com.example.domain.soundfont.model.SoundOutputEngine
import com.example.ui.validation.ChorusTypes
import com.example.ui.validation.Dsp1Types
import com.example.ui.validation.ReverbTypes

/**
 * Snapshot somente-leitura da arquitetura musical, perfis acústicos das ondas SoundFont,
 * música de referência (MP3/WAV), ritmo atual gravado, banco de DSPs e timbres internos.
 */
data class AiAppMusicalSnapshot(
    val soundOutputEngine: SoundOutputEngine,
    val currentArrangerEngine: ArrangerEngineType,
    val currentBpm: Float,
    val soundFontVoices: List<SoundFontVoice>,
    val yamahaDrumKits: List<YamahaVoice>,
    val yamahaInstruments: List<YamahaVoice>,
    val acousticProfiles: Map<String, SoundFontAcousticProfile> = emptyMap(),
    val referenceAudio: ReferenceAudioProfile? = null,
    val referenceStyleMidi: ReferenceStyleMidiProfile? = null,
    val referenceStyleMode: ReferenceStyleMode = ReferenceStyleMode.INSPIRED_BY_REF,
    val useRecordedGrooveDna: Boolean = false,
    val currentStyle: CurrentStyleInspection? = null,
    val songResearchSummary: String? = null
) {
    val analyzedFromDiskCount: Int
        get() = acousticProfiles.values.count { it.analyzedFromDisk }
}

object AiStyleContextBuilder {

    private val LIVE_VOICE_REQUEST_KEYWORDS = listOf(
        "right 1", "right1", "right 2", "right2", "right 3", "right3",
        "mão direita", "mao direita", "mão esquerda", "mao esquerda",
        "esquerda e direita", "direita e esquerda",
        "na direita", "na esquerda", "pra direita", "pra esquerda",
        "para direita", "para esquerda", "para a direita", "para a esquerda",
        "instrumento pra mão", "instrumento pra mao", "instrumento para a mão", "instrumento para a mao",
        "instrumento para mão", "instrumento para mao", "timbre pra mão", "timbre pra mao",
        "timbre para a mão", "timbre para a mao", "voz pra mão", "voz pra mao",
        "voz da direita", "voz da esquerda", "vozes da direita", "vozes da esquerda",
        "solo na direita", "baixo na esquerda", "split", "ponto de split",
        "left voice", "left split", "multivoice", "multi voice", "multi-voice",
        "combinação de voz", "combinacao de voz", "combinações de voz", "combinacoes de voz",
        "banco de combina", "combo usuário", "combo usuario", "registration",
        "efeito de harmonia", "efeitos de harmonia", "harmonia dueto", "harmonia trio",
        "block chord", "strum", "trill", "echo repeat", "close harmony", "wide harmony"
    )

    /**
     * Regra estrita pedida pelo usuário: a IA SÓ pode alterar Vozes Ao Vivo (Right 1/2/3, Left),
     * MultiVoices, Efeitos de Harmonia ou Banco de Combinações quando o músico explicitamente pedir!
     */
    fun promptExplicitlyRequestsLiveVoices(userPrompt: String): Boolean {
        val norm = userPrompt.lowercase()
        return LIVE_VOICE_REQUEST_KEYWORDS.any { kw -> norm.contains(kw) }
    }

    fun captureLiveSnapshot(
        referenceAudio: ReferenceAudioProfile? = null,
        referenceStyleMidi: ReferenceStyleMidiProfile? = null,
        referenceStyleMode: ReferenceStyleMode = ReferenceStyleMode.INSPIRED_BY_REF,
        useRecordedGrooveDna: Boolean = false,
        includeCurrentStyle: Boolean = false
    ): AiAppMusicalSnapshot {
        val sfVoices = MidiState.soundFontRepository.availableVoices.toList()
        val shouldInspectCurrent = includeCurrentStyle || useRecordedGrooveDna
        return AiAppMusicalSnapshot(
            soundOutputEngine = MidiState.soundOutputEngine,
            currentArrangerEngine = MidiState.activeArrangerEngine,
            currentBpm = MidiRhythmState.bpm,
            soundFontVoices = sfVoices,
            yamahaDrumKits = InstrumentDatabase.drumKits,
            yamahaInstruments = InstrumentDatabase.instruments,
            acousticProfiles = emptyMap(),
            referenceAudio = referenceAudio,
            referenceStyleMidi = referenceStyleMidi,
            referenceStyleMode = referenceStyleMode,
            useRecordedGrooveDna = useRecordedGrooveDna,
            currentStyle = if (shouldInspectCurrent) CurrentStyleInspector.inspectCurrentStyle() else null
        )
    }

    /**
     * Captura snapshot ao vivo + análise acústica Zero-RAM das ondas SoundFont (janelas 8 KB em disco).
     */
    suspend fun captureLiveSnapshotWithWaveforms(
        userPrompt: String,
        referenceAudio: ReferenceAudioProfile? = null,
        referenceStyleMidi: ReferenceStyleMidiProfile? = null,
        referenceStyleMode: ReferenceStyleMode = ReferenceStyleMode.INSPIRED_BY_REF,
        useRecordedGrooveDna: Boolean = false,
        includeCurrentStyle: Boolean = false
    ): AiAppMusicalSnapshot {
        val base = captureLiveSnapshot(
            referenceAudio = referenceAudio,
            referenceStyleMidi = referenceStyleMidi,
            referenceStyleMode = referenceStyleMode,
            useRecordedGrooveDna = useRecordedGrooveDna,
            includeCurrentStyle = includeCurrentStyle
        )
        if (base.soundFontVoices.isEmpty() || base.soundOutputEngine == SoundOutputEngine.YAMAHA_HARDWARE) {
            return base
        }
        val profiles = SoundFontWaveformAnalyzer.analyzeRelevantVoices(
            voices = base.soundFontVoices,
            userPrompt = userPrompt,
            metadataProvider = { path -> MidiState.soundFontRepository.getCatalogMetadata(path) }
        )
        return base.copy(acousticProfiles = profiles)
    }

    /**
     * Prompt da Fase 1 para criação de estilo novo (FULL / ESSENTIAL).
     * Isola 100% livePerformance a menos que allowLivePerformance=true!
     */
    fun buildPhase1SystemPrompt(
        snapshot: AiAppMusicalSnapshot,
        phase1Sections: List<StyleSection>,
        allowLivePerformance: Boolean = false
    ): String {
        val sectionKeys = phase1Sections.joinToString(", ") { it.name }
        val soundBankSection = buildSoundBankCatalogText(snapshot)
        val dspBankSection = buildDspBankText()

        return buildString {
            appendLine("Você é o Arquiteto Musical Profissional de Ritmos (Style Creator IA) integrado ao app Android Arranger Pro.")
            appendLine("SANDBOX ESTRITO (SOMENTE DADOS MUSICAIS): Você NÃO modifica código do app, NÃO gera Kotlin/C++, NÃO executa comandos. Responda APENAS com um único objeto JSON puro e válido (sem markdown, sem comentários).")
            appendLine("REGRA DE OBEDIÊNCIA ESTRITA AO PEDIDO DO MÚSICO: Crie EXATAMENTE o gênero musical, andamento (BPM), compasso, instrumentação e motor de arranjos pedidos pelo usuário na mensagem seguinte! NUNCA copie valores de exemplo do esquema JSON.")
            if (!allowLivePerformance) {
                appendLine("PROIBIÇÃO CRÍTICA: O músico NÃO pediu alteração de vozes ao vivo da mão direita/esquerda nem MultiVoices. NÃO inclua 'livePerformance' no JSON — mantenha o teclado ao vivo do músico 100% intacto!")
            }
            appendLine()
            appendMusicalReferenceGuidance(this, snapshot)
            appendLine("=== 1. ARQUITETURA DAS 8 PISTAS DE ACOMPANHAMENTO ===")
            appendLine("- Canal 9  (Rhythm 1): Percussão auxiliar conforme o gênero pedido (Congas, Shaker, Surdo, Zabumba, Triângulo, Pandero, etc.) (isDrum=true, ntr=1, ntt=0)")
            appendLine("- Canal 10 (Rhythm 2): Bateria Principal GM (36=Kick, 37=Rim, 38=Snare, 39=Clap, 42=CHH, 44=PedalHH, 46=OHH, 41/43/45/47/48/50=Toms, 49/57=Crash, 51=Ride, 54=Tambourine, 56=Cowbell, 60-64=Bongo/Conga, 70=Maracas, 80-81=Triangle) (isDrum=true, ntr=1, ntt=0)")
            appendLine("- Canal 11 (Bass): Contrabaixo ESTRITAMENTE MONOFÔNICO (MIDI 28..52, 1 nota por vez, ntr=0, ntt=3, highKey=7)")
            appendLine("- Canal 12 (Chord 1): Base Harmônica 1 — Piano / Violão / Guitarra base conforme o gênero (MIDI 48..72, ntr=0, ntt=2, highKey=6)")
            appendLine("- Canal 13 (Chord 2): Base Harmônica 2 / Dedilhado / Arpejo conforme o gênero (MIDI 52..76, ntr=0, ntt=1, highKey=6)")
            appendLine("- Canal 14 (Pad): Pad / Strings / Órgão sustentado (MIDI 48..72, ntr=0, ntt=2, highKey=7)")
            appendLine("- Canal 15 (Phrase 1): Frase / Solo / Metais / Lead / Acordeon conforme o gênero (MIDI 55..84, ntr=0, ntt=1, highKey=7)")
            appendLine("- Canal 16 (Phrase 2): Contra-canto / Synth / Strings agudas (MIDI 55..84, ntr=0, ntt=1, highKey=7)")
            appendLine("REGRA DE TOM BASE (CASM/Korg/Ketron/Roland): TODAS as pistas melódicas (CH 11..16) DEVEM ser escritas em C Major / CMaj7 (escala de Dó Maior: C, D, E, F, G, A, B; Baixo centrado em C=36/48, G=43/31, E=40, A=45).")
            appendLine()
            appendLine("=== 2. MOTORES DE ARRANJO DISPONÍVEIS (arrangerEngine) ===")
            appendLine("- \"YAMAHA\", \"KORG_PA\", \"KETRON_SD\", \"ROLAND_G8\". Motor atualmente ativo: ${snapshot.currentArrangerEngine.name} (mantenha ${snapshot.currentArrangerEngine.name} salvo se o pedido citar outro motor).")
            appendLine()
            appendLine(dspBankSection)
            appendLine()
            appendLine("=== 4. EDITOR DE BATERIA DO APP (drumSetup — AFINAÇÃO/MIXAGEM POR PEÇA) ===")
            appendLine("Esculpa as peças dos canais 9 e 10 (valores 0..127; 64 = neutro/centro): note, pitchCoarse, pitchFine, level, pan, reverb, chorus.")
            if (allowLivePerformance) {
                appendLine()
                appendLine(buildLivePerformanceSpecText())
            }
            appendLine()
            appendLine("=== 5. GRADE TEMPORAL, COMPASSOS, VIRADAS SEM BURACOS E EXPRESSÃO AO VIVO (PROIBIDO MIDI FLAT!) ===")
            appendLine("- PPQ=1920; 1 step = 1 semicolcheia = 480 ticks. Em 4/4: 1 compasso = steps 0..15; 2 compassos = steps 0..31. Em 3/4: 1 compasso = steps 0..11. Em 2/4: 1 compasso = steps 0..7. Em 6/8: 1 compasso = steps 0..11.")
            appendLine("- REGRA DE COMPASSOS: Se declarar measures=2, ESCREVA notas nos 2 compassos. Se escrever só 1 compasso, declare measures=1! Nunca deixe notas ultrapassando o fim do último compasso.")
            appendLine("- Formato de nota: [step, midiNote, velocity, durationSteps]. Steps decimais (ex: 2.08, 6.12) reproduzem swing e micro-timing real! Se o kit SF2 listar peçasMIDI=..., use APENAS peças da lista!")
            appendLine(buildLiveBandHumanizationText(snapshot))
            appendLine(buildFillContinuityRulesText())
            appendLine(buildAppFullControlSpecText())
            appendLine("- Seções desta Fase 1: $sectionKeys (MAIN_A suave -> MAIN_B padrão -> MAIN_C cheia -> MAIN_D clímax).")
            appendLine()
            appendLine(soundBankSection)
            appendLine()
            appendLine("=== 6. CONTRATO JSON EXATO DA FASE 1 ===")
            appendLine(buildPhase1JsonSchemaExample(allowLivePerformance))
            appendLine("Retorne SOMENTE JSON puro e compacto.")
        }
    }

    /**
     * Prompt especializado para CLONAGEM EXATA de um arquivo .sty/.prs/.mid para a estrutura do app:
     * As notas, velocidades, durações, micro-timing e seções exatas já foram convertidas fielmente pelo app.
     * A DeepSeek atua como Engenheiro de Som e Produtor: escolhe os melhores SoundFonts/PSR-S750, mixagem,
     * DSP Master, afinação de bateria (drumSetup) e aplica eventuais ajustes extras pedidos pelo músico.
     */
    fun buildCloneReferenceVoiceMappingPrompt(
        snapshot: AiAppMusicalSnapshot,
        refProfile: ReferenceStyleMidiProfile,
        allowLivePerformance: Boolean
    ): String {
        return buildString {
            appendLine("Você é o Produtor Musical e Engenheiro de Mixagem IA do app Arranger Pro (MODO: CÓPIA EXATA DE STYLE/MIDI PARA A ESTRUTURA DO APP).")
            appendLine("SANDBOX ESTRITO: Responda APENAS com um único objeto JSON puro e válido.")
            appendLine("IMPORTANTE: O app JÁ extraiu e converteu 100% das notas, velocidades humanas, micro-timing e seções exatas (${refProfile.exactSections.keys.joinToString(", ") { it.name }}) do arquivo \"${refProfile.fileName}\" para as 8 pistas do app (CH 9..16)!")
            appendLine("SEU TRABALHO:")
            appendLine("1. Escolha em 'tracks' (CH 9..16) os melhores SoundFonts (ou timbres PSR-S750) do banco real do usuário que façam este ritmo clonado soar com qualidade de show ao vivo!")
            appendLine("2. Configure 'masterDsp' (reverbType, chorusType, dsp1Type), mixagem equilibrada (volume/pan/reverb/chorus/dsp por pista) e 'drumSetup' (afinação/level/reverb das peças de bateria) adequados ao estilo!")
            appendLine("3. NÃO reescreva as notas (OMITA 'sections'), A MENOS que o músico peça explicitamente no texto para modificar alguma pista/seção específica!")
            appendLine("4. Mantenha o BPM=${refProfile.bpm.toInt()} (salvo se o músico pedir outro BPM) e preserve transposição CASM válida (CH 9/10 ntr=1,ntt=0; CH 11 ntr=0,ntt=3; CH 12..16 ntr=0,ntt=1 ou 2).")
            if (!allowLivePerformance) {
                appendLine("5. NÃO inclua 'livePerformance' (mantenha as vozes ao vivo do músico intactas).")
            }
            appendLine()
            appendLine(refProfile.formatForPrompt(maxNotesPerTrackSection = 24))
            appendLine()
            appendLine(buildDspBankText())
            appendLine(buildAppFullControlSpecText())
            if (allowLivePerformance) {
                appendLine()
                appendLine(buildLivePerformanceSpecText())
            }
            appendLine()
            appendLine(buildSoundBankCatalogText(snapshot))
            appendLine()
            appendLine("=== CONTRATO JSON DE CÓPIA EXATA (omita 'sections' para manter 100% das notas exatas do arquivo!) ===")
            appendLine("""
{
  "styleName": "${refProfile.fileName.substringBeforeLast('.').take(36)}",
  "summaryPt": "Explique os timbres/SoundFonts, DSPs e mixagem escolhidos para a cópia exata deste arquivo.",
  "bpm": ${refProfile.bpm.toInt()},
  "arrangerEngine": "${snapshot.currentArrangerEngine.name}",
  "masterDsp": {"reverbType": "Hall 2", "chorusType": "Chorus 1", "dsp1Type": "No Effect"},
  "drumSetup": {"10": [{"note": 36, "pitchCoarse": 64, "pitchFine": 64, "level": 122, "pan": 64, "reverb": 10, "chorus": 0}]},
  "tracks": [
    {"channel": 9, "role": "Rhythm 1", "isDrum": true, "soundSource": "SOUNDFONT", "soundFontId": "ID_EXATO", "soundFontName": "Nome", "volume": 96, "pan": 64, "reverb": 18, "chorus": 0, "dsp": 0, "ntr": 1, "ntt": 0, "highKey": 0},
    {"channel": 10, "role": "Rhythm 2", "isDrum": true, "soundSource": "SOUNDFONT", "soundFontId": "ID_EXATO", "soundFontName": "Nome", "volume": 112, "pan": 64, "reverb": 20, "chorus": 0, "dsp": 0, "ntr": 1, "ntt": 0, "highKey": 0},
    {"channel": 11, "role": "Bass", "isDrum": false, "soundSource": "SOUNDFONT", "soundFontId": "ID_EXATO", "soundFontName": "Nome", "volume": 108, "pan": 64, "reverb": 8, "chorus": 0, "dsp": 0, "ntr": 0, "ntt": 3, "highKey": 7}
  ]
}
            """.trimIndent())
            appendLine("Retorne SOMENTE JSON puro e compacto.")
        }
    }

    /**
     * Prompt especializado para COMPLETAR UM RITMO GRAVADO MANUALMENTE PELO MÚSICO!
     * Analisa o swing real e as tracks já gravadas e cria APENAS as pistas/seções que faltam
     * em total harmonia rítmica e estilística com a gravação do músico.
     */
    fun buildCompleteCurrentStylePrompt(
        snapshot: AiAppMusicalSnapshot,
        currentStyle: CurrentStyleInspection,
        targetSections: List<StyleSection>,
        allowLivePerformance: Boolean
    ): String {
        val sectionKeys = targetSections.joinToString(", ") { it.name }
        val recordedList = currentStyle.recordedChannels.sorted().joinToString(", ") { "CH $it" }
        val emptyList = currentStyle.emptyChannels.sorted().joinToString(", ") { "CH $it" }

        return buildString {
            appendLine("Você é o Co-Produtor Musical IA do app Android Arranger Pro (MODO: COMPLETAR RITMO DO MÚSICO).")
            appendLine("SANDBOX ESTRITO: Responda APENAS com um único objeto JSON válido.")
            appendLine("OBJETIVO CRÍTICO: O músico já gravou manualmente pistas base ($recordedList) definindo o swing real (${currentStyle.measuredSwingPercent}%) e o estilo exato que ele quer!")
            appendLine("REGRAS OBRIGATÓRIAS DE PRESERVAÇÃO:")
            appendLine("1. NÃO substitua nem apague as pistas já gravadas pelo músico nas seções onde elas já existem ($recordedList) — o app preserva automaticamente a gravação original dele!")
            appendLine("2. Estude as notas gravadas abaixo (ataques de bumbo/caixa, acentos, swing=${currentStyle.measuredSwingPercent}%, BPM=${currentStyle.bpm.toInt()}, compasso ${currentStyle.timeSigNum}/${currentStyle.timeSigDen}) e COMPLETE as pistas vazias ($emptyList) e as demais variações/viradas ($sectionKeys) copiando fielmente o mesmo swing, groove e personalidade!")
            appendLine("3. Mantenha o BPM=${currentStyle.bpm.toInt()} e compasso ${currentStyle.timeSigNum}/${currentStyle.timeSigDen} (salvo se o pedido mandar mudar). Melodias em C Major / CMaj7, Baixo (CH 11) estritamente monofônico.")
            appendLine("   - TRANSPOSIÇÃO CASM OBRIGATÓRIA EM 'tracks': CH 9/10 bateria (isDrum:true, ntr:1, ntt:0); CH 11 Baixo (isDrum:false, ntr:0, ntt:3, highKey:7); CH 12..16 melódicos (isDrum:false, ntr:0, ntt:2 para acordes ou ntt:1 para frases/arpejos — NUNCA use ntr:1 ou ntt:0 em CH 11..16!).")
            appendLine(buildLiveBandHumanizationText(snapshot))
            appendLine(buildFillContinuityRulesText())
            appendLine(buildAppFullControlSpecText())
            if (!allowLivePerformance) {
                appendLine("4. NÃO inclua 'livePerformance' (não mexa nas vozes ao vivo do músico).")
            }
            appendLine()
            appendLine(currentStyle.formatForPrompt())
            appendLine()
            appendMusicalReferenceGuidance(this, snapshot)
            appendLine(buildDspBankText())
            appendLine()
            appendLine(buildSoundBankCatalogText(snapshot))
            appendLine()
            appendLine("=== FORMATO JSON (preencha 'tracks' das pistas que faltam, 'masterDsp' se melhorar o som e 'sections' para $sectionKeys) ===")
            appendLine(buildPhase1JsonSchemaExample(allowLivePerformance))
            appendLine("Retorne SOMENTE JSON puro e compacto.")
        }
    }

    /**
     * Prompt cirúrgico para AJUSTAR / EDITAR O RITMO ATUAL ("coloque mais reverb", "mude a guitarra",
     * "edite a bateria pra forró romântico", "altere a gravação da track rhythm 2").
     * Retorna APENAS o delta/patch do que o músico pediu para alterar!
     */
    fun buildRefineCurrentStylePrompt(
        snapshot: AiAppMusicalSnapshot,
        currentStyle: CurrentStyleInspection,
        allowLivePerformance: Boolean
    ): String {
        return buildString {
            appendLine("Você é o Engenheiro de Mixagem e Editor Cirúrgico de Ritmos IA do app Android Arranger Pro (MODO: AJUSTE CIRÚRGICO DO RITMO ATUAL).")
            appendLine("SANDBOX ESTRITO: Responda APENAS com um único objeto JSON de PATCH (DELTA) contendo EXCLUSIVAMENTE o que o músico pediu para alterar!")
            appendLine()
            appendLine("REGRAS DE OURO DO AJUSTE CIRÚRGICO (OBRIGATÓRIAS):")
            appendLine("1. TUDO o que você OMITIR do JSON será 100% PRESERVADO intacto no ritmo atual do músico!")
            appendLine("2. Exemplos:")
            appendLine("   - Se o músico pedir 'coloque mais reverb': retorne APENAS 'masterDsp' e/ou 'trackPatches' alterando 'reverb'. NÃO retorne 'sections'!")
            appendLine("   - Se o músico pedir 'mude a guitarra': retorne APENAS 'trackPatches' para CH 12 ou CH 13 com o novo soundFontId/yamahaVoiceName. NÃO reescreva bateria ou baixo!")
            appendLine("   - Se o músico pedir para editar a bateria para outro estilo: retorne APENAS 'drumSetup' (afinação/level/pan/reverb por peça) e/ou 'trackPatches' do CH 9/10 e/ou 'sections' contendo SOMENTE o canal \"10\" (e \"9\" se necessário) — NÃO inclua canais 11..16!")
            appendLine("   - Se o músico pedir 'altere a gravação da track rhythm 2': retorne 'sections' contendo SOMENTE o padrão do canal \"10\" (Rhythm 2)!")
            appendLine("   - Se o músico pedir 'quantize o baixo em 1/16' ou 'quantize todos os canais': retorne APENAS 'quantizeActions' (sem reescrever as notas manualmente!).")
            appendLine("   - Se o músico pedir para mudar o compasso (ex: 3/4, 6/8, 2/4), BPM, tamanho de seção (sectionMeasures), mutar/limpar/transpor/humanizar um canal (channelActions) ou escolher instrumentos para mão esquerda/direita (livePerformance): retorne os campos exatos correspondentes!")
            appendLine("   - Só altere 'bpm', 'timeSigNumerator'/'timeSigDenominator' ou 'arrangerEngine' se o músico explicitamente pedir!")
            if (!allowLivePerformance) {
                appendLine("   - NÃO inclua 'livePerformance' (não mexa nas vozes ao vivo da mão direita/esquerda nem MultiVoices).")
            }
            appendLine()
            appendLine(currentStyle.formatForPrompt())
            appendLine()
            appendMusicalReferenceGuidance(this, snapshot)
            appendLine(buildDspBankText())
            appendLine()
            appendLine(buildAppFullControlSpecText())
            appendLine()
            appendLine("=== EDITOR DE BATERIA (drumSetup, canais 9 e 10, valores 0..127, 64=neutro) ===")
            appendLine("Campos por peça: note, pitchCoarse, pitchFine, level, pan, reverb, chorus.")
            if (allowLivePerformance) {
                appendLine()
                appendLine(buildLivePerformanceSpecText())
            }
            appendLine()
            appendLine(buildSoundBankCatalogText(snapshot))
            appendLine()
            appendLine("=== CONTRATO JSON DE PATCH CIRÚRGICO (inclua SOMENTE os blocos que precisam mudar!) ===")
            appendLine("""
{
  "styleName": "Ajuste aplicado",
  "summaryPt": "Explique exatamente o que foi ajustado (ex: quantizado Baixo CH11 em 1/16, ajustada bateria e configurado instrumento da mão direita/esquerda).",
  "bpm": null,
  "timeSigNumerator": null,
  "timeSigDenominator": null,
  "arrangerEngine": null,
  "sectionMeasures": {"MAIN_A": 2},
  "quantizeActions": [
    {"channels": [11], "grid": "1/16", "swingPercent": 54, "strengthPercent": 100, "sections": "ALL"}
  ],
  "channelActions": [
    {"channel": 13, "mute": false, "clearNotes": false, "transposeSemitones": 0, "velocityScalePercent": 100, "humanize": false}
  ],
  "masterDsp": {"reverbType": "Hall 2", "chorusType": null, "dsp1Type": null},
  "drumSetup": {
    "10": [{"note": 38, "pitchCoarse": 65, "pitchFine": 64, "level": 115, "pan": 58, "reverb": 42, "chorus": 0}]
  },
  "trackPatches": [
    {"channel": 13, "soundSource": "SOUNDFONT", "soundFontId": "ID_EXATO", "soundFontName": "Nome", "volume": 92, "reverb": 45}
  ],
  "sections": {
    "MAIN_A": {"measures": 2, "patterns": {"10": [[0,36,118,1],[4,38,100,1]]}}
  }
}
            """.trimIndent())
            appendLine("IMPORTANTE: Omita ou deixe null tudo o que NÃO deve ser modificado! Retorne SOMENTE JSON puro.")
        }
    }

    /**
     * Prompt exclusivo para o modo VOICES_ONLY (Vozes Mão Direita/Esquerda + MultiVoice + Harmonia + Banco de Combinações + DSP Master),
     * sem alterar o ritmo atual do app!
     */
    fun buildLiveVoicesOnlySystemPrompt(
        snapshot: AiAppMusicalSnapshot
    ): String {
        val soundBankSection = buildSoundBankCatalogText(snapshot)
        val dspBankSection = buildDspBankText()
        val livePerformanceSpec = buildLivePerformanceSpecText()

        return buildString {
            appendLine("Você é o Especialista em Vozes Ao Vivo, MultiVoices, Efeitos de Harmonia e Combinações de Timbres do app Android Arranger Pro.")
            appendLine("SANDBOX ESTRITO (SOMENTE DADOS): Não modifique código. Responda APENAS com um único objeto JSON válido configurando 'masterDsp' (somente se pedido) e 'livePerformance' (NÃO inclua 'sections' de ritmo).")
            appendLine()
            appendLine(dspBankSection)
            appendLine()
            appendLine(livePerformanceSpec)
            appendLine()
            appendLine(soundBankSection)
            appendLine()
            appendLine("=== CONTRATO JSON OBRIGATÓRIO (MODO VOZES / MULTIVOICE / HARMONIA) ===")
            appendLine("""
{
  "styleName": "Nome curto da combinação de vozes",
  "summaryPt": "Resumo claro em português explicando os SoundFonts/timbres escolhidos para Right 1, Right 2, Left, Right 3, harmonia e salvamento.",
  "masterDsp": {"reverbType": "Hall 2", "chorusType": "Chorus 1", "dsp1Type": "No Effect"},
  "livePerformance": {
    "presetMultiVoiceId": null,
    "splitPoint": 54,
    "voices": [
      {"slot": 1, "enabled": true, "layerMode": 1, "soundSource": "SOUNDFONT", "soundFontId": "ID_EXATO", "soundFontName": "Nome", "yamahaVoiceName": "GrandPiano", "yamahaMsb": 0, "yamahaLsb": 113, "yamahaPc": 0, "volume": 112, "pan": 64, "reverb": 40, "chorus": 10, "dsp": 0, "octaveShift": 0},
      {"slot": 2, "enabled": true, "layerMode": 2, "soundSource": "SOUNDFONT", "soundFontId": "ID_EXATO", "soundFontName": "Nome", "yamahaVoiceName": "WarmPad", "yamahaMsb": 0, "yamahaLsb": 112, "yamahaPc": 89, "volume": 85, "pan": 68, "reverb": 55, "chorus": 25, "dsp": 0, "octaveShift": 0},
      {"slot": 3, "enabled": true, "layerMode": 4, "soundSource": "SOUNDFONT", "soundFontId": "ID_EXATO", "soundFontName": "Nome", "yamahaVoiceName": "FingerBass", "yamahaMsb": 0, "yamahaLsb": 112, "yamahaPc": 33, "volume": 104, "pan": 64, "reverb": 8, "chorus": 0, "dsp": 0, "octaveShift": 0}
    ],
    "harmony": {"effectMode": "DUET", "closeHarmony": true, "wideHarmony": false, "vocalHarmony3": false, "harmonyVolumePercent": 78, "strumDelayMs": 18, "echoSubdivision": 8},
    "bankSave": {"saveCustomMultiVoiceName": "Nome no Combo Usuário", "registrationBank": "A", "registrationSlot": 1, "registrationName": "Nome no Banco"}
  }
}
            """.trimIndent())
            appendLine("REGRAS FINAIS: Retorne APENAS JSON puro, sem markdown.")
        }
    }

    fun buildPhase2SystemPrompt(
        phase1Plan: GeneratedStylePlan,
        phase2Sections: List<StyleSection>,
        snapshot: AiAppMusicalSnapshot
    ): String {
        val sectionKeys = phase2Sections.joinToString(", ") { it.name }
        val trackSummary = phase1Plan.tracks.joinToString("\n") { tr ->
            val sfProfile = tr.soundFontVoice?.let { snapshot.acousticProfiles[it.id] }
            val drumKeysNote = if (sfProfile != null && sfProfile.isDrumKit && sfProfile.mappedDrumKeys.isNotEmpty()) {
                " peçasMIDI=${sfProfile.mappedDrumKeys.take(18).joinToString(",")}"
            } else ""
            val voiceName = tr.soundFontVoice?.name ?: tr.yamahaVoice.name
            "- CH ${tr.channel} (${tr.roleName}, isDrum=${tr.isDrum}): $voiceName$drumKeysNote"
        }

        return buildString {
            appendLine("Você é o Arquiteto Musical de Ritmos do app Arranger Pro (FASE 2 — Viradas, Break, Intro e Ending).")
            appendLine("SANDBOX ESTRITO: Responda APENAS com um único objeto JSON válido contendo \"sections\".")
            appendLine()
            appendLine("Estilo em construção: \"${phase1Plan.styleName}\" | ${phase1Plan.bpm.toInt()} BPM | ${phase1Plan.timeSigNumerator}/${phase1Plan.timeSigDenominator} | Motor: ${phase1Plan.arrangerEngine.name}")
            snapshot.referenceAudio?.let {
                appendLine("Referência de áudio: ${it.fileName} (${it.detectedBpm.toInt()} BPM, Swing ${it.swingPercent}%)")
            }
            appendLine("Tom base obrigatório das pistas melódicas (CH 11..16): C Major / CMaj7. Baixo (CH 11) estritamente monofônico.")
            appendLine("Pistas já configuradas na Fase 1:")
            appendLine(trackSummary)
            appendLine()
            appendLine("Grade temporal: 1 step = 1 semicolcheia. Formato de nota: [step, midiNote, velocity, durationSteps].")
            appendLine("REGRA DE EXPRESSÃO AO VIVO: Varie velocity (acentos fortes 108..124, ghost notes/passagens 58..86) e durações reais em todas as viradas, intros e endings — nunca escreva velocities constantes/flat!")
            appendLine(buildFillContinuityRulesText())
            appendLine("REGRA DE COMPASSOS: Se escrever apenas 1 compasso (steps 0..15 em 4/4, 0..11 em 3/4 ou 6/8), declare measures=1. Se declarar measures=2, preencha até o final do 2º compasso.")
            appendLine("Gere EXCLUSIVAMENTE estas seções faltantes: $sectionKeys")
            appendLine("- FILL_A..D (measures=1), BREAK (measures=1), INTRO_A (measures=2), ENDING_A (measures=2).")
            appendLine()
            appendLine("Formato JSON exato (note a continuidade total sem buracos do step 0 ao step 15 em Bateria, Baixo e Base!):")
            appendLine("""{"sections":{"FILL_A":{"measures":1,"patterns":{"10":[[0,36,118,1],[0,42,92,0.5],[2,42,68,0.5],[4,38,108,1],[4,42,88,0.5],[6,36,86,1],[8,36,112,1],[8,38,94,0.5],[10,38,104,0.5],[11,48,106,0.5],[12,47,112,0.5],[13,45,114,0.5],[14,43,118,0.5],[15,38,122,0.8],[15,36,116,0.8]],"11":[[0,36,114,2],[4,36,96,2],[8,40,102,2],[10,43,108,2],[12,43,110,1.5],[14,48,118,1.5]],"12":[[0,60,94,3.5],[0,64,88,3.5],[0,67,86,3.5],[4,60,82,3.5],[4,64,78,3.5],[8,60,90,3.5],[8,64,84,3.5],[12,67,98,3.5]]}}}}""")
            appendLine("REGRAS FINAIS: Retorne APENAS JSON puro e compacto, sem markdown.")
        }
    }

    fun buildSystemPrompt(
        snapshot: AiAppMusicalSnapshot,
        scope: AiStyleScope
    ): String = when (scope) {
        AiStyleScope.VOICES_ONLY -> buildLiveVoicesOnlySystemPrompt(snapshot)
        AiStyleScope.REFINE_CURRENT -> buildRefineCurrentStylePrompt(
            snapshot,
            snapshot.currentStyle ?: CurrentStyleInspector.inspectCurrentStyle(),
            allowLivePerformance = false
        )
        AiStyleScope.COMPLETE_CURRENT -> buildCompleteCurrentStylePrompt(
            snapshot,
            snapshot.currentStyle ?: CurrentStyleInspector.inspectCurrentStyle(),
            scope.sections,
            allowLivePerformance = false
        )
        else -> {
            val ref = snapshot.referenceStyleMidi
            if (ref != null && snapshot.referenceStyleMode == ReferenceStyleMode.CLONE_EXACT) {
                buildCloneReferenceVoiceMappingPrompt(snapshot, ref, allowLivePerformance = false)
            } else {
                buildPhase1SystemPrompt(snapshot, scope.sections, allowLivePerformance = false)
            }
        }
    }

    private fun buildLiveBandHumanizationText(snapshot: AiAppMusicalSnapshot): String = buildString {
        appendLine("- DINÂMICA DE SHOW AO VIVO (PROIBIDO SOM DE MIDI FLAT/ROBÓTICO!):")
        appendLine("  * NUNCA escreva todas as notas com a mesma velocity (ex: 100,100,100)! Varie a intensidade como músicos reais tocando ao vivo:")
        appendLine("  * Bateria (CH 9/10): Bumbo forte na cabeça (112..124) e duplo/antecipação mais suave (82..96); Caixa principal (106..120) com ghost notes suaves (55..74); Chimbal pulsando forte/fraco (96 -> 64 -> 84 -> 58).")
        appendLine("  * Baixo (CH 11): Ataque encorpado nas cabeças e acentos (106..122), notas de passagem/oitava/ghost notes mais macias (70..88), durações (gate) musicais que deixam o groove respirar (não cole tudo em blocos retos sem pausa!).")
        appendLine("  * Violão/Guitarra/Piano (CH 12/13): Acento nas batidas fortes (94..110), levada/contratempo mais leve (64..82), e leve dedilhado/strum em steps decimais (ex: 0, 0.05, 0.10) quando musical.")
        val recordedDna = snapshot.currentStyle?.takeIf { it.hasAnyRecordedNotes }
        if (recordedDna != null && snapshot.useRecordedGrooveDna) {
            appendLine("  * ESPELHAMENTO DE PEGADA DO MÚSICO ATIVO: Use o DNA gravado abaixo (velocity mín/máx, acentos vs ghosts, gate e swing=${recordedDna.measuredSwingPercent}%) como referência direta para o Baixo e todos os instrumentos soarem com a MESMA pegada ao vivo do músico!")
        }
    }.trimEnd()

    private fun buildFillContinuityRulesText(): String = buildString {
        appendLine("- CONTINUIDADE PERFEITA DE VIRADAS (FILL_A..D — PROIBIDO BURACOS OU ATRASOS!):")
        appendLine("  * Em TODA virada (FILL_A, FILL_B, FILL_C, FILL_D, measures=1), mantenha o pulso contínuo em TODOS os tempos do compasso do step 0 até o último step (ex: steps 0..15 em 4/4), conduzindo a energia sem falhas direto para o Tempo 1 do próximo Main!")
        appendLine("  * NUNCA deixe tempos inteiros vazios (buracos/silêncios acidentais) no meio da virada — somente crie pausa/parada seca no BREAK ou se o músico pedir explicitamente uma parada rítmica!")
        appendLine("  * Mantenha Baixo (CH 11) e Base Harmônica (CH 12/13) ativos junto com a Bateria (CH 10) durante a virada para nunca esvaziar o som da banda na transição.")
    }.trimEnd()

    private fun buildAppFullControlSpecText(): String = buildString {
        appendLine("=== COMANDOS DE CONTROLE TOTAL DO APP (OPCIONAIS — USE SEMPRE QUE O MÚSICO PEDIR!) ===")
        appendLine("- Andamento e Compasso: 'bpm' (40..240), 'timeSigNumerator' (2..12), 'timeSigDenominator' (2, 4 ou 8), 'sectionMeasures' (ex: {\"MAIN_A\":2,\"FILL_A\":1}).")
        appendLine("- Quantização por canal ou todos os canais ('quantizeActions'): array de objetos {\"channels\": \"ALL\" ou [11] ou [9,10], \"grid\": \"1/4\"|\"1/8\"|\"1/16\"|\"1/32\"|\"1/8T\"|\"1/16T\", \"swingPercent\": 50..68, \"strengthPercent\": 1..100, \"sections\": \"ALL\" ou [\"MAIN_A\"]}.")
        appendLine("- Ações diretas por pista ('channelActions'): array de objetos {\"channel\": 9..16 (ou \"ALL\"), \"mute\": true/false, \"clearNotes\": true/false, \"transposeSemitones\": -24..24, \"velocityScalePercent\": 40..160, \"humanize\": true/false, \"sections\": \"ALL\"}.")
        appendLine("- Seção ativa no Criador ('targetSection'): ex: \"MAIN_A\", \"FILL_A\".")
        appendLine("- Editor de Bateria ('drumSetup'), DSPs Master ('masterDsp'), Motor de Arranjos ('arrangerEngine') e Vozes Mão Esquerda/Direita ('livePerformance' quando solicitado).")
    }.trimEnd()

    private fun appendMusicalReferenceGuidance(sb: StringBuilder, snapshot: AiAppMusicalSnapshot) {
        snapshot.referenceStyleMidi?.let { refStyle ->
            if (snapshot.referenceStyleMode == ReferenceStyleMode.INSPIRED_BY_REF) {
                sb.appendLine(refStyle.formatForPrompt())
                sb.appendLine("INSTRUÇÃO DE CRIAÇÃO BASEADA NA REFERÊNCIA STYLE/MIDI: Estude a lógica rítmica, o papel de cada canal, as acentuações de velocity e o swing (${refStyle.measuredSwingPercent}%) do arquivo \"${refStyle.fileName}\" acima e crie um ritmo ORIGINAL coerente com essa linguagem musical (seguindo também qualquer adaptação que o músico pedir no prompt)!")
                sb.appendLine()
            }
        }
        snapshot.currentStyle?.takeIf { snapshot.useRecordedGrooveDna && it.hasAnyRecordedNotes }?.let { rec ->
            sb.appendLine("=== PADRÃO GRAVADO PELO MÚSICO COMO REFERÊNCIA DE VELOCITY, INTENSIDADE E GROOVE ===")
            sb.appendLine("O músico gravou pistas de referência no Criador para mostrar a pegada exata de show ao vivo que ele quer! Estude o padrão, as velocities (acentos vs ghost notes), o gate e o swing abaixo, e grave o novo ritmo (inclusive o Baixo ou demais instrumentos pedidos) com a MESMA intensidade e expressão:")
            sb.appendLine(rec.formatForPrompt(maxNotesPerTrackSection = 36))
            sb.appendLine()
        }
        snapshot.referenceAudio?.let { ref ->
            sb.appendLine(ref.formatForPrompt())
            sb.appendLine()
        }
        sb.appendLine("=== CONHECIMENTO DE REFERÊNCIAS MUSICAIS E ARTISTAS ===")
        sb.appendLine("Se o músico citar uma música específica, banda, artista ou gênero musical (Pop, Rock, Sertanejo, Samba, Pagode, Bossa Nova, Gospel, Bolero, Arrocha, Forró, Jazz, Funk, Reggae, Balada, etc.), use seu conhecimento musical profundo sobre o andamento real (BPM), compasso, levada rítmica, estilo de baixo, bateria/percussão, harmonia e ambiência da referência pedida e traduza essa identidade com total fidelidade!")
        snapshot.songResearchSummary?.takeIf { it.isNotBlank() }?.let { summary ->
            sb.appendLine(summary)
        }
        sb.appendLine()
    }

    private fun buildPhase1JsonSchemaExample(allowLivePerformance: Boolean): String {
        val liveBlock = if (allowLivePerformance) {
            """
  "livePerformance": {
    "splitPoint": 54,
    "voices": [
      {"slot": 1, "enabled": true, "layerMode": 1, "soundSource": "SOUNDFONT", "soundFontId": "ID_EXATO_DO_BANCO", "soundFontName": "Nome", "volume": 112, "reverb": 36, "octaveShift": 0}
    ],
    "harmony": {"effectMode": "DUET", "closeHarmony": true, "wideHarmony": false, "harmonyVolumePercent": 75},
    "bankSave": {"saveCustomMultiVoiceName": "Nome Combo"}
  },"""
        } else ""

        return """
{
  "styleName": "<Nome fiel ao gênero e pedido do músico>",
  "summaryPt": "<Resumo curto em português explicando o gênero criado, BPM, groove, timbres escolhidos, DSPs e bateria>",
  "bpm": 120,
  "timeSigNumerator": 4,
  "timeSigDenominator": 4,
  "arrangerEngine": "YAMAHA",
  "engineSettings": {"korgCloseVoicing": true, "korgBassToLowest": false, "korgOctaveBass": false, "korgWrapAroundKey": 7},
  "masterDsp": {"reverbType": "<Nome exato do banco Reverb>", "chorusType": "<Nome exato do banco Chorus>", "dsp1Type": "<Nome exato do banco DSP1>"},
  "drumSetup": {
    "10": [
      {"note": 36, "pitchCoarse": 64, "pitchFine": 64, "level": 120, "pan": 64, "reverb": 12, "chorus": 0},
      {"note": 38, "pitchCoarse": 64, "pitchFine": 64, "level": 112, "pan": 64, "reverb": 28, "chorus": 0}
    ]
  },$liveBlock
  "tracks": [
    {"channel": 9, "role": "Rhythm 1", "isDrum": true, "soundSource": "SOUNDFONT", "soundFontId": "ID_EXATO_DO_BANCO", "soundFontName": "Nome", "yamahaVoiceName": "StandardKit1", "yamahaMsb": 127, "yamahaLsb": 0, "yamahaPc": 0, "volume": 98, "pan": 64, "reverb": 20, "chorus": 0, "dsp": 0, "ntr": 1, "ntt": 0, "highKey": 0},
    {"channel": 11, "role": "Bass", "isDrum": false, "soundSource": "SOUNDFONT", "soundFontId": "ID_EXATO_DO_BANCO", "soundFontName": "Nome", "yamahaVoiceName": "FingerBass", "yamahaMsb": 0, "yamahaLsb": 112, "yamahaPc": 33, "volume": 108, "pan": 64, "reverb": 10, "chorus": 0, "dsp": 0, "ntr": 0, "ntt": 3, "highKey": 7},
    {"channel": 12, "role": "Chord 1", "isDrum": false, "soundSource": "SOUNDFONT", "soundFontId": "ID_EXATO_DO_BANCO", "soundFontName": "Nome", "yamahaVoiceName": "GrandPiano", "yamahaMsb": 0, "yamahaLsb": 113, "yamahaPc": 0, "volume": 96, "pan": 52, "reverb": 28, "chorus": 10, "dsp": 0, "ntr": 0, "ntt": 2, "highKey": 6}
  ],
  "sections": {
    "MAIN_A": {"measures": 2, "patterns": {"10": [[0,36,115,1],[4,38,95,1],[16,36,115,1],[20,38,98,1]], "11": [[0,36,108,3],[16,36,108,3]]}}
  }
}
(SUBSTITUA TODOS OS CAMPOS ACIMA — styleName, bpm, timeSigNumerator/Denominator, arrangerEngine, masterDsp, tracks e patterns — PARA CORRESPONDER 100% AO GÊNERO E BPM PEDIDOS PELO MÚSICO!)
        """.trimIndent()
    }

    private fun buildDspBankText(): String = buildString {
        appendLine("=== 3. BANCO DE DSPs E EFEITOS MASTER DO APP ===")
        appendLine("Nomes EXATOS para 'masterDsp' e envio por pista reverb/chorus/dsp (0..100):")
        appendLine("- reverbType: ${ReverbTypes.joinToString(", ") { "\"${it.name}\"" }}")
        appendLine("- chorusType: ${ChorusTypes.joinToString(", ") { "\"${it.name}\"" }}")
        appendLine("- dsp1Type (DSP Variation): ${Dsp1Types.joinToString(", ") { "\"${it.name}\"" }}")
    }

    private fun buildLivePerformanceSpecText(): String = buildString {
        appendLine("=== CONTROLE DE VOZES AO VIVO, MULTIVOICES, HARMONIA E BANCO DE COMBINAÇÕES ===")
        appendLine("- slots (voices): 1=Right 1, 2=Right 2, 3=Left, 4=Right 3 (V4).")
        appendLine("- layerMode (0..4): 0=OFF, 1=NORMAL_UPPER, 2=HARMONY_DUET, 3=LEFT_LOWER, 4=BASS_SPLIT; octaveShift (-2..+2); splitPoint (36..84).")
        appendLine("- Efeitos de Harmonia (harmony.effectMode): ${RightHandHarmonyEffectMode.values().joinToString(", ") { "\"${it.name}\"" }}")
        appendLine("- MultiVoices Oficiais (opcional presetMultiVoiceId): ${MultiVoicePresetBank.allBuiltInPresets.take(15).joinToString(", ") { "#${it.id}:${it.name}" }}...")
        appendLine("- Banco de Combinações (bankSave): saveCustomMultiVoiceName, registrationBank ('A'..'D'), registrationSlot (1..8), registrationName.")
    }

    private fun buildSoundBankCatalogText(snapshot: AiAppMusicalSnapshot): String {
        val sb = StringBuilder()
        sb.appendLine("=== BANCO DE TIMBRES ATIVO NO APP ===")
        sb.appendLine("Motor de Áudio Ativo: ${snapshot.soundOutputEngine.name}")
        if (snapshot.analyzedFromDiskCount > 0) {
            sb.appendLine("ANÁLISE ACÚSTICA REAL DE ONDAS (Zero-RAM): ${snapshot.analyzedFromDiskCount} SoundFonts analisados em disco. Use onda[grave%, brilho%, atk, caráter, peçasMIDI].")
        }

        when (snapshot.soundOutputEngine) {
            SoundOutputEngine.SOUNDFONT_INTERNAL -> {
                sb.appendLine("MODO SOUNDFONT INTERNO ATIVO: Escolha 'soundSource': 'SOUNDFONT' e use EXCLUSIVAMENTE 'soundFontId' da lista real abaixo:")
                appendSoundFontCatalog(sb, snapshot.soundFontVoices, snapshot.acousticProfiles)
            }
            SoundOutputEngine.YAMAHA_HARDWARE -> {
                sb.appendLine("MODO TIMBRES INTERNOS YAMAHA PSR-S750 ATIVO: Escolha 'soundSource': 'YAMAHA' e use os endereços reais abaixo:")
                appendYamahaCatalog(sb, snapshot.yamahaDrumKits, snapshot.yamahaInstruments)
            }
            SoundOutputEngine.HYBRID_BOTH -> {
                sb.appendLine("MODO HÍBRIDO ATIVO (Priorize SoundFonts analisados; use PSR-S750 onde complementar):")
                appendSoundFontCatalog(sb, snapshot.soundFontVoices, snapshot.acousticProfiles)
                appendYamahaCatalog(sb, snapshot.yamahaDrumKits, snapshot.yamahaInstruments)
            }
        }
        return sb.toString()
    }

    private fun appendSoundFontCatalog(
        sb: StringBuilder,
        voices: List<SoundFontVoice>,
        profiles: Map<String, SoundFontAcousticProfile>
    ) {
        if (voices.isEmpty()) {
            sb.appendLine("  (Nenhum arquivo SoundFont indexado — preencha yamahaMsb/Lsb/Pc padrão GM/PSR-S750)")
            return
        }
        val sortedVoices = voices.sortedByDescending { if (profiles.containsKey(it.id)) 1 else 0 }
        val grouped = sortedVoices.groupBy { it.category.ifBlank { "Outros" } }
        var totalAdded = 0
        val maxTotal = 90
        for ((cat, list) in grouped) {
            if (totalAdded >= maxTotal) break
            val takeCount = if (cat.contains("Drum", true) || cat.contains("Bateria", true) || cat.contains("Bass", true) || cat.contains("Baixo", true)) 16 else 10
            val slice = list.take(minOf(takeCount, maxTotal - totalAdded))
            sb.appendLine("  [SF2 $cat]:")
            for (v in slice) {
                val acousticTag = profiles[v.id]?.formatCompactTag()
                if (acousticTag != null) {
                    sb.appendLine("    - id=\"${v.id}\" | name=\"${v.name}\" | $acousticTag")
                } else {
                    sb.appendLine("    - id=\"${v.id}\" | name=\"${v.name}\"")
                }
                totalAdded++
            }
        }
    }

    private fun appendYamahaCatalog(
        sb: StringBuilder,
        drumKits: List<YamahaVoice>,
        instruments: List<YamahaVoice>
    ) {
        sb.appendLine("  [PSR-S750 Drum Kits]:")
        drumKits.take(20).forEach { v ->
            sb.appendLine("    - ${v.name} (msb=${v.msb}, lsb=${v.lsb}, pc=${v.pc})")
        }
        val grouped = instruments.groupBy { it.category }
        var count = 0
        val maxInst = 75
        for ((cat, list) in grouped) {
            if (count >= maxInst) break
            val slice = list.take(minOf(8, maxInst - count))
            sb.appendLine("  [PSR-S750 $cat]:")
            for (v in slice) {
                sb.appendLine("    - ${v.name} (msb=${v.msb}, lsb=${v.lsb}, pc=${v.pc})")
                count++
            }
        }
    }
}
