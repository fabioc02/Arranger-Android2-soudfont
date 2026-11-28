# ESPECIFICACAO TECNICA COMPLETA: ONE MAN BAND 10 + REGRAS YAMAHA + INTEGRACAO OMB 11
Arquivo separado complementar (nao sobrescreve DOCUMENTACAO_COMPLETA_OMB11_ENGINE.md)

==============================================================================
1. ARQUITETURA DOS 16 CANAIS MIDI DO ARRANJADOR (OMB 10 & OMB 11)
==============================================================================
A) BARRAMENTO DE PERFORMANCE AO VIVO (Canais MIDI 1 a 8 - Indices 0..7):
   - Canal 1 (idx 0): Right Hand Upper 1 (Voz Principal da Mao Direita)
   - Canal 2 (idx 1): Right Hand Upper 2 (2a Camada / Dual Voice da MultiVoice)
   - Canal 3 (idx 2): Right Hand Upper 3 (3a Camada / Harmony / Trio)
   - Canal 4 (idx 3): Right Hand Upper 4 (4a Camada / Block Harmony / Echo)
   - Canal 5 (idx 4): Left Hand Lower 1 (Voz da Mao Esquerda abaixo do Split)
   - Canal 6 (idx 5): Left Hand Lower 2 (2a Camada da Mao Esquerda)
   - Canal 7 (idx 6): Solo Monofonico / Lead Auxiliar
   - Canal 8 (idx 7): Metronomo / Click Track / Auxiliar

B) BARRAMENTO DE ACOMPANHAMENTO DO ESTILO .STY (Canais MIDI 9 a 16 - idx 8..15):
   - Canal 9  (idx 8) : Sub-Rhythm / Percussao (Congas, Bongos, Shakers)
   - Canal 10 (idx 9) : Main Rhythm / Bateria Principal (Standard Drum Kit)
   - Canal 11 (idx 10): Bass (Baixo Acustico, Fingered, Picked, Synth Bass)
   - Canal 12 (idx 11): Chord 1 (Violao Base, Guitarra Ritmica, Piano Base)
   - Canal 13 (idx 12): Chord 2 (2a Guitarra, EPiano, Clavinet, Organ)
   - Canal 14 (idx 13): Pad (Strings, Warm Pad, Choir, Brass Sustain)
   - Canal 15 (idx 14): Phrase 1 (Riffs de Metais, Arpejos, Solos de Apoio)
   - Canal 16 (idx 15): Phrase 2 (2a Frase Melodica, Contra-canto)

==============================================================================
2. MAQUINA DE ESTADOS DAS 16 SECOES E TRANSICOES EM TEMPO REAL
==============================================================================
2.1. Lista das Secoes (Marcadores MIDI FF 06 no arquivo .sty):
- SInt        : Style Init (Setup de Bank, Patch, Volume, Pan, Reverb no tick 0)
- Pre Intro   : Preparacao antes da Intro (OMB 11)
- Intro A/B/C/D : Introducoes (1 a 16 compassos)
- Main A/B/C/D  : Variacoes Principais em loop continuo
- Fill In AA/BB/CC/DD : Viradas de 1 compasso que desembocam em Main A/B/C/D
- Fill In BA  : Break / Parada Ritmica de 1 compasso
- Ending A/B/C/D e Post Ending : Finalizacoes + parada automatica do clock

2.2. Regras de Transicao no Clock MIDI (PPQN):
1. Mid-Bar Fill-In Entry (Entrada Imediata na Virada):
   - Se o arranjador esta tocando Main A na metade do compasso (ex: beat 2.5)
     e o usuario aperta Fill In + Main B, o motor salta IMEDIATAMENTE para a
     mesma posicao relativa (beat 2.5) dentro de Fill In BB, toca ate o fim do
     compasso e entra em Main B no tick 0 do compasso seguinte.
   - Se faltarem menos de 1/8 de compasso para acabar, agenda o Fill inteiro
     para o tick 0 do proximo compasso.
2. Sync Start e Sync Stop:
   - Sync Start ON: Inicia o clock no exato instante do NoteOn de um acorde
     valido na mao esquerda.
   - Sync Stop ON: Para o ritmo ao soltar todas as teclas da mao esquerda.
3. Fade In / Fade Out:
   - Multiplica CC11 (Expression) dos canais 9..16 por uma rampa linear de
     0.0 a 1.0 (ou 1.0 a 0.0) durante 6 segundos.

==============================================================================
3. ALGORITMO C++ COMPLETO DE TRANSPOSICAO NOTA-A-NOTA (NTT 0 A 5)
==============================================================================
// Funcao C++ pronta para converter qualquer nota da matriz do estilo (.sty)
int transposeStyleNote(
    int srcNote,
    int sourceRoot,      // ctab.sourceChord (0=C .. 11=B)
    int ntr,             // 0 = Root Transposition, 1 = Root Fixed
    int ntt,             // 0=Bypass, 1=Melody, 2=Chord, 3=Bass, 4=MelMin, 5=HarmMin
    bool bassOn,         // bit 7 do NTT (Slash Chords)
    int highKey,         // ctab.highKey (0..11)
    int lowLimit,        // ctab.noteLowLimit (0..127)
    int highLimit,       // ctab.noteHighLimit (0..127)
    int playedRoot,      // 0..11
    const int8_t slots[5], // Intervalos do acorde atual [1a, 3a, 5a, 7a, 9a]
    int playedBassNote   // 0..11 (nota mais grave na mao esquerda)
) {
    if (ntt == 0) return srcNote; // Bypass para Bateria/Percussao

    int s0 = slots[0];
    int s1 = (slots[1] >= 0) ? slots[1] : 4;
    int s2 = (slots[2] >= 0) ? slots[2] : 7;
    int s3 = slots[3];
    int s4 = slots[4];

    int diffFromSrc = srcNote - sourceRoot;
    int deg = (diffFromSrc % 12 + 12) % 12;
    int octaveBase = srcNote - deg;
    int mappedDeg = deg;

    if (ntt == 2) {
        // NTT = 2 (CHORD): Fecha as notas nos graus do acorde atual
        if (deg == 0) mappedDeg = s0;
        else if (deg == 1 || deg == 2) mappedDeg = (s4 >= 0) ? s4 : s0;
        else if (deg == 3 || deg == 4 || deg == 5) mappedDeg = s1;
        else if (deg >= 6 && deg <= 8) mappedDeg = s2;
        else mappedDeg = (s3 >= 0) ? s3 : s0;
    } else if (ntt == 1 || ntt == 4 || ntt == 5) {
        // NTT = 1 (MELODY), 4 (MELODIC MINOR), 5 (HARMONIC MINOR)
        bool isMinor = (s1 == 3);
        if (deg == 0) mappedDeg = 0;
        else if (deg == 1) mappedDeg = 1;
        else if (deg == 2) mappedDeg = (s4 >= 0) ? s4 : 2;
        else if (deg == 3 || deg == 4) mappedDeg = s1;
        else if (deg == 5) mappedDeg = 5;
        else if (deg == 6 || deg == 7) mappedDeg = s2;
        else if (deg == 8) mappedDeg = 8;
        else if (deg == 9) mappedDeg = (ntt == 5 && isMinor) ? 8 : 9;
        else {
            if (s3 >= 0) mappedDeg = s3;
            else if (ntt == 4 && isMinor) mappedDeg = 10;
            else mappedDeg = isMinor ? 10 : 11;
        }
    } else if (ntt == 3) {
        // NTT = 3 (BASS)
        if (deg == 0) mappedDeg = 0;
        else if (deg == 2) mappedDeg = (s4 >= 0) ? s4 : 2;
        else if (deg == 3 || deg == 4) mappedDeg = s1;
        else if (deg == 7) mappedDeg = s2;
        else if (deg == 9) mappedDeg = (s3 == 9) ? 9 : ((s1 == 3) ? 8 : 9);
        else if (deg >= 10) mappedDeg = (s3 >= 0) ? s3 : 7;
    }

    int outNote = octaveBase + mappedDeg;

    if (ntr == 0) {
        int effRoot = playedRoot;
        if (bassOn && deg == 0 && playedBassNote >= 0) effRoot = playedBassNote;
        int deltaRoot = (effRoot - sourceRoot + 12) % 12;
        if (effRoot > highKey) deltaRoot -= 12;
        outNote += deltaRoot;
    } else {
        int absPitch = (playedRoot + mappedDeg) % 12;
        int curPitch = (outNote % 12 + 12) % 12;
        int diff = absPitch - curPitch;
        if (diff > 6)  diff -= 12;
        if (diff < -6) diff += 12;
        outNote += diff;
    }

    if (lowLimit < highLimit) {
        while (outNote < lowLimit)  outNote += 12;
        while (outNote > highLimit) outNote -= 12;
    }
    if (outNote < 0) outNote = 0;
    if (outNote > 127) outNote = 127;
    return outNote;
}

==============================================================================
4. FILTRO ANTI-RETRIGGER NA MAO ESQUERDA (CORRECAO DO NOTE-OFF)
==============================================================================
- O detector de acordes mantem:
  * activeKeysMask: Bits das teclas fisicamente abaixadas agora.
  * latchedChordMask: Bits das teclas que formaram o ultimo acorde reconhecido.
- Em qualquer evento NoteOff na mao esquerda:
  * Remove a tecla de activeKeysMask.
  * Se (activeKeysMask & ~latchedChordMask) == 0 (as teclas que restam sao
    apenas parte do acorde que ja estava tocando enquanto o musico tira a mao),
    NAO recalcular o acorde e NUNCA disparar Retrigger (RTR) nem NoteOn!

==============================================================================
5. TODOS OS MODOS DE HARMONIA DA MAO DIREITA E MULTIVOICES (OMB 10 & OMB 11)
==============================================================================
- 48 MultiVoices do OMB 10 (.voi) + 42 MultiVoices do OMB 11 (omb.cfg 0x2DD5).
- Cada MultiVoice tem 4 sub-vozes (Camadas 1 a 4), cada uma com 11 campos int16 BE:
  [0] mode (0=Off, 1=Right Normal, 2=Right Harmony, 3=Left Lower, 4=Solo Mono)
  [1] octave (-2..+2), [2] patch (0..127), [3] bank_msb, [4] bank_lsb,
  [5] volume, [6] reverb, [7] chorus, [8] modulation, [9] pan, [10] ch_offset.
- Tipos de Harmonia Automatica na Mao Direita (baseados no acorde da esquerda):
  1. Duet: 1 voz de harmonia (3 a 5 semitons abaixo da melodia no acorde).
  2. Trio: 2 vozes de harmonia (graus imediatamente abaixo da melodia).
  3. Block / 4-Way Close: 3 vozes fechadas abaixo da melodia na mesma oitava.
  4. Octave: Dobra a melodia 12 semitons abaixo.
  5. Right-Hand Strum: Atraso progressivo de 12ms a 25ms entre as camadas.
  6. Echo / Repeat / Trill: Repeticoes sincronizadas com o BPM (1/4, 1/8, 1/16).

==============================================================================
6. FORMATO BINARIO DOS BLOCOS DO STYLEMAKER (.TRK - "OMB trackfile\x01\x00")
==============================================================================
- Assinatura de 15 bytes: "OMB trackfile\x01\x00".
- Arvore recursiva de categorias (Bass, Drum, Guitar, Keys, Other, Rhythm).
- Cada pattern contem configuracao Ctab completa (sourceChord, sourceChordType,
  NTR, NTT, highKey, lowLimit, highLimit, RTR) + array de eventos MIDI de 8B.
- Botoes de edicao de Track no Stylemaker:
  * CMaj7: Define sourceChord e sourceChordType da track e normaliza notas.
  * Strum: Aplica atraso de palhetada (5 a 25 ticks) da nota grave para a aguda.
