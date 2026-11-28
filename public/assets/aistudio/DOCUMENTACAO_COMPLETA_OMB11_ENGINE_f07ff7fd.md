# ESPECIFICACAO TECNICA COMPLETA: MOTOR DE ARRANJADOR ONE MAN BAND v11.0 & REGRAS YAMAHA SFF1 / SFF2
Referencia de Engenharia Reversa Binaria (jmseq.dll v11.0, jmsynth.dll, omb.cfg e .trk)
Alvo: Implementacao em C++17/C++20 para Android (Oboe/JNI) e Linux Desktop (ALSA/JACK/PipeWire + FluidSynth/SF2/SFZ)

================================================================================
1. VISAO GERAL DA ARQUITETURA DO MOTOR (jmseq.dll & jmsynth.dll)
================================================================================
O motor do One Man Band 11.0 opera em 4 subsistemas em tempo real:
1. Parser de Estilos Yamaha SFF1 (CASM -> CSEG -> Ctab) e SFF2 (CASM -> CSEG -> Ctb2 + cntt):
   - Le o arquivo .sty (Standard MIDI File Format 0 com marcadores de secao FF 06 e bloco binario CASM no final).
2. Pre-Processador de Normalizacao e Compatibilidade (StyleTweaker - 0x1005CD90):
   - Corrige sonoridade de estilos da internet (Style Loudness Correction: Off, Average, Fixed).
   - Remove notas de efeito exclusivas do Tyros (MegaVoice - 0x10037EA0).
   - Remapeia percussao fora do padrao GM (< 27 ou > 87) e aplica curva de velocity sem clipping (0x1005CF45).
3. Motor de Transposicao Harmonica em Tempo Real (AccompCreateSequence - 0x1005A8D0):
   - Converte as notas da matriz do estilo (gravadas tipicamente em CMaj7) para qualquer uma das 12 fundamentais (0..11) x 34 tipos de acorde (0..33).
   - Respeita NTR, NTT, BassOn, RTR, lowKey/highKey, noteLowLimit/noteHighLimit e Tracks Alternativas no mesmo canal (noteMuteMask e chordMuteMask).
4. Motor de Humanizacao de 5 Eixos (SmfEditHumanize - 0x10034DE0) + Gerador de MultiVoices (4 camadas) + Troca de Estilo Sem Engasgo (Glitch-Free Style Switching - 0x1002D850).

================================================================================
2. ESTRUTURA FISICA DO ARQUIVO .STY (YAMAHA SFF1 E SFF2)
================================================================================
Um arquivo .sty possui duas partes:
1. Bloco MIDI (MThd + MTrk):
   - Contem todos os eventos de notas, Control Changes (CC) e Program Changes (PC) de todas as secoes em uma unica track SMF Format 0.
   - As secoes sao delimitadas por Meta-Eventos FF 06 (Marker):
     * SFF1 ou SFF2 (Cabecalho do formato no tick 0)
     * SInt (Style Init: inicializacao de vozes/volumes/efeitos antes das secoes)
     * Main A, Main B, Main C, Main D
     * Intro A, Intro B, Intro C, Intro D (no OMB 11: Pre Intro, Intro A, Intro B, Intro C)
     * Fill In AA, Fill In BB, Fill In CC, Fill In DD, Fill In BA (Break)
     * Ending A, Ending B, Ending C, Ending D (no OMB 11: Ending A, Ending B, Ending C, Post Ending)
2. Bloco Binario CASM (Chord Assimilation):
   - Localizado logo apos o fim do MTrk (FF 2F 00).
   - Possui cabecalho ASCII "CASM" + uint32_be length.
   - Contem um ou mais blocos "CSEG" (Chord Segment).
   - Dentro de cada "CSEG":
     * "Sdec": String ASCII separada por virgulas listando para quais secoes aquele CSEG vale (ex.: "Main A,Main B,Fill In AA").
     * "Ctab" (SFF1) ou "Ctb2" (SFF2): Um bloco para cada track/canal fonte (0..15), definindo como transpor e rotear a track.
     * "cntt" (Opcional): Sobrescreve o NTT e a flag BassOn.

================================================================================
3. PARSER EXATO DE Ctab (SFF1) E Ctb2 (SFF2) (0x10058F92..0x10059418)
================================================================================
No One Man Band 11.0, o parser (0x10058F92) aceita tanto "Ctab" quanto "Ctb2".
A diferenca fisica exata no binario do .sty e que o "Ctb2" insere 2 bytes extras (middleLowNote e middleHighNote) nos offsets 0x15 e 0x16 antes dos 5 bytes de regras de transposicao:

Layout Binario Byte-a-Byte Comum (Offsets 0x00..0x13):
- 0x00 (1 byte)  : srcTrack (Canal MIDI de origem no .sty: 0..15)
- 0x01..0x08 (8B): name (Nome ASCII da track, ex.: "Rhythm1 ", "Bass    ", "Chord1  ")
- 0x09 (1 byte)  : destChannel (Canal de destino do arranjador: 0x08..0x0F = Canais MIDI 9..16)
- 0x0A (1 byte)  : editable (0 = Read-only, 1 = Editavel)
- 0x0B..0x0C (2B): noteMuteMask (Big-Endian uint16. Bits 0..11 indicam fundamentais ativas: Bit 11=C, Bit 10=C#, ..., Bit 0=B. Padrao = 0x0FFF)
- 0x0D..0x11 (5B): chordMuteMask (Big-Endian 40 bits. Bits 0..33 indicam para quais dos 34 tipos de acorde esta track toca. Padrao = 0x3FFFFFFFF)
- 0x12 (1 byte)  : sourceChord (Fundamental da matriz gravada: 0=C, 1=C# ... 11=B)
- 0x13 (1 byte)  : sourceChordType (Tipo do acorde gravado na matriz: padrao 2 = Maj7)

Divergencia a partir do Offset 0x14 (Ctab vs Ctb2):
[Em Ctab - SFF1]:
- 0x14 (1 byte): NTR (0 = Root Transposition, 1 = Root Fixed)
- 0x15 (1 byte): NTT (Bits 0..6 = Tipo de tabela 0..5; Bit 7 (0x80) = BassOn)
- 0x16 (1 byte): highKey (Limite superior da fundamental antes de dobrar 1 oitava abaixo; padrao F#=6 ou G=7)
- 0x17 (1 byte): noteLowLimit (Nota MIDI minima permitida apos transposicao, 0..127)
- 0x18 (1 byte): noteHighLimit (Nota MIDI maxima permitida apos transposicao, 0..127)
- 0x19 (1 byte): RTR (Retrigger Rule 0..5)

[Em Ctb2 - SFF2]:
- 0x14 (1 byte): NTR (0 = Transposition, 1 = Fixed, 2 = Guitar Mode. Regra do OMB 11 em 0x1005921E: se NTR > 1, converter NTR = 0)
- 0x15 (1 byte): middleLowNote (Limite inferior da faixa central do Ctb2 - pulado no modo padrao)
- 0x16 (1 byte): middleHighNote (Limite superior da faixa central do Ctb2 - pulado no modo padrao)
- 0x17 (1 byte): NTT (Bits 0..6 = Tipo de tabela; Bit 7 (0x80) = BassOn)
- 0x18 (1 byte): highKey
- 0x19 (1 byte): noteLowLimit
- 0x1A (1 byte): noteHighLimit
- 0x1B (1 byte): RTR

Regra de Fallback SFF2 para NTT > 5 (0x100592E9..0x10059323):
bool bassOn = (rawNtt & 0x80) != 0;
uint8_t ntt = rawNtt & 0x7F;
if (ntt > 5) {
    if (destChannel == 8 || destChannel == 9) {
        ntt = 0; // Canais 9 e 10 (Percussao/Bateria) -> Bypass (0)
    } else if (destChannel == 10) {
        ntt = 3; // Canal 11 (Baixo) -> Bass (3)
    } else {
        ntt = 2; // Canais 12..16 (Pads, Guitars, Strings, Brass) -> Chord (2)
    }
}
Se houver sub-chunk "cntt" logo apos "Ctab"/"Ctb2", ler byte 1:
bassOn = (cnttByte1 & 0x80) != 0;
ntt = cnttByte1 & 0x7F; (aplicando o mesmo fallback se ntt > 5).

================================================================================
4. TABELA OFICIAL DOS 34 TIPOS DE ACORDE (0x10007720 & 0x10006AF0)
================================================================================
O motor harmonico (ChordTypeA) indexa 34 tipos de acorde (0..33) e preenche um vetor de 5 slots de semitons (intervals[0..4], onde -1 indica slot inativo).
Ordem dos slots: [1a, 3a, 5a, 7a, 9a].

struct Omb11ChordDefinition {
    uint8_t id;
    const char* name;
    int8_t intervals[5];
};

static constexpr Omb11ChordDefinition kOmb11ChordTable[34] = {
    {  0, "",          { 0,  4,  7, -1, -1 } }, // 0x00: Major
    {  1, "6",         { 0,  4,  7,  9, -1 } }, // 0x01: Major 6th
    {  2, "Maj7",      { 0,  4,  7, 11, -1 } }, // 0x02: Major 7th (Padrao da Matriz)
    {  3, "Maj7(#11)", { 0,  4,  6, 11, -1 } }, // 0x03: Major 7th #11
    {  4, "add(9)",    { 0,  4,  7,  2, -1 } }, // 0x04: Major add9
    {  5, "Maj7(9)",   { 0,  4,  7, 11,  2 } }, // 0x05: Major 7th 9th
    {  6, "6(9)",      { 0,  4,  7,  9,  2 } }, // 0x06: Major 6th 9th
    {  7, "aug",       { 0,  4,  8, -1, -1 } }, // 0x07: Augmented
    {  8, "m",         { 0,  3,  7, -1, -1 } }, // 0x08: Minor
    {  9, "m6",        { 0,  3,  7,  9, -1 } }, // 0x09: Minor 6th
    { 10, "m7",        { 0,  3,  7, 10, -1 } }, // 0x0A: Minor 7th
    { 11, "m7b5",      { 0,  3,  6, 10, -1 } }, // 0x0B: Minor 7th flat 5 (Half-diminished)
    { 12, "madd(9)",   { 0,  3,  7,  2, -1 } }, // 0x0C: Minor add9
    { 13, "m7(9)",     { 0,  3,  7, 10,  2 } }, // 0x0D: Minor 7th 9th
    { 14, "m7(11)",    { 0,  3,  7, 10,  5 } }, // 0x0E: Minor 7th 11th
    { 15, "mMaj7",     { 0,  3,  7, 11, -1 } }, // 0x0F: Minor Major 7th
    { 16, "mMaj7(9)",  { 0,  3,  7, 11,  2 } }, // 0x10: Minor Major 7th 9th
    { 17, "dim",       { 0,  3,  6, -1, -1 } }, // 0x11: Diminished
    { 18, "dim7",      { 0,  3,  6,  9, -1 } }, // 0x12: Diminished 7th
    { 19, "7",         { 0,  4,  7, 10, -1 } }, // 0x13: Dominant 7th
    { 20, "7sus4",     { 0,  5,  7, 10, -1 } }, // 0x14: Dominant 7th sus4
    { 21, "7b5",       { 0,  4,  6, 10, -1 } }, // 0x15: Dominant 7th flat 5
    { 22, "7(9)",      { 0,  4,  7, 10,  2 } }, // 0x16: Dominant 9th
    { 23, "7(#11)",    { 0,  4,  6, 10, -1 } }, // 0x17: Dominant 7th #11
    { 24, "7(13)",     { 0,  4,  7, 10,  9 } }, // 0x18: Dominant 13th
    { 25, "7(b9)",     { 0,  4,  7, 10,  1 } }, // 0x19: Dominant 7th flat 9
    { 26, "7(b13)",    { 0,  4,  7, 10,  8 } }, // 0x1A: Dominant 7th flat 13
    { 27, "7(#9)",     { 0,  4,  7, 10,  3 } }, // 0x1B: Dominant 7th sharp 9
    { 28, "Maj7aug",   { 0,  4,  7, 11,  8 } }, // 0x1C: Major 7th Augmented
    { 29, "7aug",      { 0,  4,  8, 10, -1 } }, // 0x1D: Dominant 7th Augmented
    { 30, "1+8",       { 0,  0,  0, -1, -1 } }, // 0x1E: Octave (Root only)
    { 31, "1+5",       { 0,  7,  7, -1, -1 } }, // 0x1F: Power Chord (Root + 5th)
    { 32, "sus4",      { 0,  5,  7, -1, -1 } }, // 0x20: Suspended 4th
    { 33, "1+2+5",     { 0,  2,  7, -1, -1 } }  // 0x21: Suspended 2nd (sus2)
};

================================================================================
5. REGRAS DE TRANSPOSICAO EM TEMPO REAL (NTR, NTT, BassOn, RTR, highKey)
================================================================================
5.1. Filtro de Track Alternativa no Mesmo Canal (noteMuteMask e chordMuteMask):
Multiplas tracks da mesma secao podem apontar para o mesmo destChannel (Ch 9..16). Antes de tocar qualquer nota de uma track:
bool isRootAllowed  = (ctab.noteMuteMask & (1 << (11 - (playedRoot % 12)))) != 0;
bool isChordAllowed = (ctab.chordMuteMask & (1ULL << playedChordType)) != 0;
if (!isRootAllowed || !isChordAllowed) return; // Track silenciada para este acorde

5.2. Calculo do Deslocamento da Fundamental (NTR e highKey):
- Se NTR == 0 (Root Transposition):
  int deltaRoot = (playedRoot - ctab.sourceChord + 12) % 12;
  if (playedRoot > ctab.highKey) deltaRoot -= 12; // Dobra 1 oitava abaixo se ultrapassar highKey
- Se NTR == 1 (Root Fixed):
  int deltaRoot = 0;

5.3. Tabelas de Transposicao de Notas (NTT = 0..5):
Sendo relPitch = (srcNote - ctab.sourceChord + 120) % 12:
- NTT = 0 (Bypass): outNote = srcNote (usado em Ch 9 e Ch 10).
- NTT = 1 (Melody): Mantem notas da escala e ajusta a 3a (4 -> intervals[1]), 5a (7 -> intervals[2]), 7a (11 -> intervals[3] se != -1, senao resolve em 9 ou 0) e 9a (2 -> intervals[4] se != -1).
- NTT = 2 (Chord): Mapeia os graus do acorde da matriz (0 -> intervals[0], 4 -> intervals[1], 7 -> intervals[2], 11 -> intervals[3] != -1 ? intervals[3] : intervals[0]).
- NTT = 3 (Bass): Prioriza fundamental (0), quinta (intervals[2]), terca (intervals[1]) e setima (intervals[3]). Se BassOn (bit 7 do NTT) estiver ativo e o usuario tocar Slash Chord (bassNote != playedRoot), substitui relPitch == 0 por bassNote.
- NTT = 4 (Melodic Minor) e NTT = 5 (Harmonic Minor): Reduzem 3a e/ou 6a quando o acorde tocado e menor.

5.4. Limites de Oitava (noteLowLimit e noteHighLimit):
while (outNote < ctab.noteLowLimit)  outNote += 12;
while (outNote > ctab.noteHighLimit) outNote -= 12;

5.5. Regra de Retrigger (RTR = 0..5) na Mudanca de Acorde:
- RTR = 0 (Stop): Envia NoteOff imediato.
- RTR = 1 (Pitch Shift) / RTR = 2 (Pitch Shift to Root): Move altura sem re-ataque ou faz legato.
- RTR = 3 (Retrigger): Envia NoteOff da nota antiga e dispara NoteOn imediato com a nova nota transposta.
- RTR = 4 (Retrigger to Root): Dispara NoteOn na nova fundamental.
- RTR = 5 (Note Generator): Re-articula conforme os slots ativos do novo acorde.

================================================================================
6. DETECCAO DE ACORDES (4 MODOS DE FINGERING)
================================================================================
1. Fingered (Padrao): Requer 3 ou mais notas para reconhecer os 34 tipos de acorde (ou intervalos 1+5 / 1+8).
2. One Finger:
   - 1 nota = Maior (id=0)
   - Fundamental + nota branca abaixo = Setima Dominante (id=19)
   - Fundamental + nota preta abaixo = Menor (id=8)
   - Fundamental + branca + preta abaixo = Menor com Setima (id=10)
3. Full Keyboard (Pianist Mode): Analisa acordes de 3 ou mais notas em toda a extensao do teclado, mantendo o baixo na nota mais grave quando BassOn estiver ativo.
4. Rootless (Jazz Voicings): Reconhece acordes de 3 ou 4 notas onde a fundamental foi omitida (3a + 5a + 7a + 9a ou 3a + 7a + 9a + 13a).

================================================================================
7. PRE-PROCESSADOR DE ESTILOS (StyleTweaker - 0x1005CD90)
================================================================================
7.1. Style Loudness Correction (Off, Average, Fixed) (0x1005D380..0x1005D540):
- Calcula channelLoudness = CC7_Volume * (CC11_Expression / 127.0f) * (meanNoteVelocity / 100.0f).
- Modo Average (Padrao): Multiplica os CC7 de todos os canais por targetLoudness / styleAverageLoudness (targetLoudness = 95), preservando a mixagem relativa do estilo.
- Modo Fixed: Normaliza cada canal individualmente para o alvo (Drums=100, Bass=95, Chords=85).

7.2. Compatibilidade GM / XG / Identical e Filtro MegaVoice (0x1005CD90 & 0x10037EA0):
- Remocao de Notas de Ruido MegaVoice: Em estilos Tyros/SFF2, canais com Bank MSB = 8 (MegaVoice) possuem notas de efeito (escorregados/batidas) acima de C6 (84) ou abaixo de E1 (28). A funcao 0x10037EA0 remove o NoteOn e o NoteOff pareado.
- Remapeamento de Bateria Fora do Padrao GM (< 27 ou > 87): Nos canais 9 e 10, notas < 27 ou > 87 sao silenciadas ou dobradas para a janela GM (27..87).
- Normalizacao de Bank Select: Canais 11..16 usam Bank MSB=0, LSB=0 se o banco original nao existir no SF2; Canal 10 usa Drum Bank (127/128); Canal 9 roteia para Drum Bank quando MSB=126 ou 127.

7.3. Curva de Velocity Sem Clipping (0x1005CF45):
- Se deltaVel > 0: newVel = vel + ((127 - vel) * deltaVel) / 100
- Se deltaVel < 0: newVel = vel + (vel * deltaVel) / 100
- Clamp final em [1, 127].

================================================================================
8. TROCA DE ESTILO SEM ENGASGO (Glitch-Free Style Switching - 0x1002D850)
================================================================================
- Ao trocar de estilo .sty com o arranjador tocando, fazer o parse em background e aplicar a troca exatamente na fronteira do proximo compasso (Bar Boundary).
- NUNCA enviar SysEx GM Reset (F0 7E 7F 09 01 F7) na troca de estilo (para nao cortar a cauda de reverb/audio).
- Enviar apenas para os canais 9..16 os defaults do OMB 11 (0x1000270E..0x10002833):
  CC123=0 (All Notes Off), PitchBend=0, CC0=0, CC32=0, CC1=0, CC5=0, CC7=127, CC10=64, CC11=127, CC71=64, CC72=64, CC73=64, CC74=64, CC91=40, CC93=0.
- Em seguida aplicar os eventos SInt / iniciais do novo estilo.

================================================================================
9. MOTOR HUMANIZER DE 5 EIXOS (SmfEditHumanize - 0x10034DE0..0x100356D0)
================================================================================
1. Bass Variety (0x10034EFE): No canal 11, substitui notas de passagem pela 5a/8a ou cria aproximacao cromatica 1/8 antes do compasso seguinte conforme a porcentagem bassVariety.
2. Pitch / Octave Variety (0x1003511E): Nos canais 12..16, desloca notas individuais em +12 ou -12 semitons (respeitando noteLowLimit e noteHighLimit) conforme pitchVariety.
3. Velocity Variety (0x10035210): Aplica jitter aleatorio deltaV = ((rand() % 21) - 10) * velocityVariety / 50.
4. NoteStart Variety: Micro-timing de +- (rand() % 6) * (variety * ppqn / 960) ticks.
5. NoteLength Variety (0x10035340): Para notas com duracao entre barTicks/8 e (barTicks*7)/8, aplica deltaDur = ((rand() % 19) - 9) * ((noteLengthVariety * barTicks) / 800).

================================================================================
10. ESTRUTURA DAS 42 MULTIVOICES (omb.cfg Offset 0x2DD5) E HARMONIA DA MAO DIREITA
================================================================================
- Cada MultiVoice em omb.cfg tem 88 bytes (4 sub-vozes * 22 bytes).
- Cada sub-voz contem 11 inteiros de 16 bits Big-Endian (>11h):
  [0] mode (0=Off, 1=Right Hand Normal, 2=Right Hand Harmony/Duet, 3=Left Hand Lower, 4=Solo Monofonico)
  [1] octave (-2..+2)
  [2] patch (0..127)
  [3] bank_msb (0..127)
  [4] bank_lsb (0..127)
  [5] volume (0..127)
  [6] reverb (0..127)
  [7] chorus (0..127)
  [8] modulation (0..127)
  [9] pan (0..127, 64=centro)
  [10] channel_offset (0..3 -> Canais MIDI 1..4 Upper / 5..8 Lower)
- Quando mode == 2 (Right Hand Harmony): para cada nota melodyNote tocada na mao direita, consulta os intervalos ativos do acorde atual (kOmb11ChordTable[playedChordType]) e dispara a nota do acorde localizada de 3 a 5 semitons abaixo de melodyNote.

================================================================================
11. ARQUIVOS EXTRAIDOS DISPONIVEIS NO GOOGLE DRIVE (/content/drive/MyDrive/AgentNexora)
================================================================================
- multivoices_omb11_completo.json : Todas as 42 MultiVoices do OMB 11 decodificadas.
- multivoices_omb10.json          : Todas as 48 MultiVoices do OMB 10 decodificadas.
- OMB10_Stylemaker_Blocks/        : Blocos .trk ("OMB trackfile\x01\x00") convertidos para .mid + catalog_tracks.json.
- OMB11_Descomprimido/            : Todos os 83 arquivos originais do One Man Band v11.0.
