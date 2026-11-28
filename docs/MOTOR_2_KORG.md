# MOTOR 2: KORG Pa (STI/STY + CV1-CV6 + NTT)

## 1. ARQUITETURA GERAL

**Arquivos:** .sti, .sty
**Magic Bytes:** "KORG", "STI", "STY"

**Offsets MSIL:**
- Parser Principal: 0x0B04A2..0x0B6500
- Chord Variations: 0x091A00..0x096000
- Tabelas NTT: 0x07C668..0x07C800
- Voice Leading: 0x06000CDD

## 2. DIFERENCAS vs YAMAHA

**Korg (Avancado):**
- 6 Chord Variations (MAJ/MIN/7TH/MAJ7/MIN7/DIM-AUG)
- 439 tabelas NTT
- Voice Leading (Close Voicing)
- BassToLowest (inversao automatica)
- Wrap-Around Point
- 14 secoes

**Yamaha (Simples):**
- 1 variacao harmonica
- 35 tabelas NTT
- Sem voice leading
- Transposicao matematica

## 3. HEADER KORG STI/STY
- 0x00: Magic "KORG"/"STI"/"STY"
- 0x04: Version (uint32)
- 0x08: StyleName (64 bytes)
- 0x48: Tempo (uint16, BPM*10)
- 0x4A: TimeSignature
- 0x4B: NumSections
- 0x4C: NumChordVariations (1..6)

## 4. SECOES (14 total)
1. Intro 1/2/3 (MAJ/MIN/7TH)
2. Main A/B/C/D (MAJ/MIN/7TH)
3. Fill 1/2/3 (MAJ/MIN/7TH)
4. Break (MAJ/MIN/7TH)
5. Ending 1/2/3 (MAJ/MIN/7TH)

## 5. CHORD VARIATIONS (CV1-CV6)
Offset: 0x091A00..0x096000

**CV1 MAJ:** C, D, E, F, G, A, B
**CV2 MIN:** Cm, Dm, Em, Fm, Gm, Am, Bm
**CV3 7TH:** C7, D7, E7, F7, G7, A7, B7
**CV4 MAJ7:** Cmaj7, Dmaj7, etc.
**CV5 MIN7:** Cm7, Dm7, etc.
**CV6 DIM/AUG:** Cdim, Caug, etc.

## 6. TABELAS NTT KORG (439 tabelas)
Offset: 0x07C668..0x07C800
Cada tabela: 12 semitons
Cobre todas combinacoes nota+tipo_acorde

## 7. VOICE LEADING (Close Voicing)
Offset: 0x06000CDD

Algoritmo:
1. Encontrar notas comuns entre acordes
2. Manter notas comuns na mesma oitava
3. Mover outras para oitava mais proxima
4. Resultado: transicoes suaves

## 8. BASSTOLOWEST
Offset: 0x092A00..0x092B00

Inverte baixo para nota mais grave do acorde automaticamente.

## 9. WRAP-AROUND POINT
Offset: 0x092C00..0x092D00

Se nota < lowLimit: soma +12
Se nota > highLimit: subtrai -12
Padrao: E1 (MIDI 28) ate C5 (MIDI 72)

## 10. TRANSPOSICAO PARALELA KORG
Offset: 0x083B40..0x083D3F

Para baixo:
1. deltaRoot = targetRoot - sourceRoot
2. Desloca riff inteiro por deltaRoot
3. Corrige 3o grau (+4 <-> +3)
4. Corrige 5o grau (+7 -> +6 em dim)
5. Corrige 7o grau (+11 -> +10 em 7th)
6. Aplica Wrap-Around Point

## 11. FLUXO DE PARSING
1. LoadStyle -> verifica "KORG"/"STI"/"STY"
2. Parser KorgLoader
3. Para cada secao:
   a. Detectar CV1-CV6 pelo nome
   b. Extrair dados
   c. Aplicar NTT (439 tabelas)
   d. Voice Leading
   e. BassToLowest
   f. Wrap-Around
4. Humanizer 5 Eixos
5. Enviar para Oboe/AAudio
