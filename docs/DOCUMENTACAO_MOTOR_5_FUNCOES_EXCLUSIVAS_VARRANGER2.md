# DOSSIE 5: TODAS AS 201 FUNCOES E MOTORES EXCLUSIVOS DO vArranger2

> **Arquivo original completo preservado no workspace em:** `/public/assets/aistudio/DOCUMENTACAO_MOTOR_5_FUNCOES_EXCLUSIVAS_VARRANGER2_68c37c9a.md`

---

## 1. Dispatcher Central das 201 Funções (`0x06A808..0x06B67C`)

- **Switch Central de 201 Comandos (`0x06a811`)**:
  - `Cases 0..15`: Disparo direto de seções do arranjador:
    - `Main A`, `Main B`, `Main C`, `Main D`
    - `Fill In 1`, `Fill In 2`, `Fill In 3`, `Fill In Break`
    - `Intro 1`, `Intro 2`, `Intro 3`
    - `Ending 1`, `Ending 2`, `Ending 3`, `Ending 4`
  - Controles de transporte, seleção de tracks (`0..17`), controle de volume/expressão (`CC7`, `CC11`), Pan (`CC10`), Reverb (`CC91`), Chorus (`CC93`), Mute/Solo por track (`CheckBox` de mute/solo nas 16 tracks de estilo/teclado), seleção de `Right 1..4` (canais `12..15`) e `Left 1..3` (canais `2, 3, 0`).

---

## 2. Motor Second Voice e Zonas Right 1..4 & Left 1..3 (`0x06B8C0..0x06BC50`)

- **Zonas de Mão Direita (`Right 1..4`)**:
  - Canais internos `12, 13, 14, 15` (`0x06b9b1..0x06bad8`).
  - **Second Voice (`2nd Voice`)**: Canal interno `1` (`0x06bad9..0x06bb0d`), ativado pelo flag `0x04000677` (`SecondVoiceEnabled`).
- **Zonas de Mão Esquerda (`Left 1..3`)**:
  - Canais internos `2, 3, 0` (`0x06d2b9..0x06d37d`), com suporte ao modo `(BY STYLE)` (`0x04000748 == 253 / 0xFD`) ou timbre fixo do usuário (`254 / 0xFE = OFF`).
- **Filtros de Key Range e Velocity Range por Zona**:
  - `0x0400073d` (`KeyLow`), `0x0400073e` (`KeyHigh`), `0x0400073f` (`VelLow`), `0x04000740` (`VelHigh`).

---

## 3. Motor MIDI IN, Manual Bass, Full Keyboard e Split (`0x06CE80..0x06E650`)

- **Modos de Divisão e Reconhecimento**:
  - **Split Point (`0x04000679`)**: Separa zona esquerda (reconhecimento de acordes + Left/Manual Bass) da zona direita (`Right 1..4` + `2nd Voice`).
  - **Manual Bass (`0x0400067e`)**: Quando ativo, redireciona a nota mais grave / mão esquerda para o canal de Baixo (`Channel 4`), silenciando o baixo automático do estilo enquanto preserva a bateria/acordes conforme configuração (`0x0779b0..0x077bf7`).
  - **Full Keyboard / Pianist Mode (`0x04000678`)**: Permite tocar em toda a extensão do teclado (`Right 1..4`) enquanto o reconhecedor de acordes (`0x04000661` / `0x04000662`) extrai a harmonia de todo o teclado (exigindo >= 3 notas para formar acorde no modo Full Keyboard).
  - **Oitavas Independentes**:
    - `0x0400067a`: Transpose Global (`-11..+11` semitons).
    - `0x0400067b`: `OCTAVE` (Right / Upper, em saltos de 12 semitons).
    - `0x0400067c`: `OCTAVE LEFT` (Left / Lower).
    - `0x0400067d`: `OCTAVE BASS` (Manual Bass).
  - **Pedais e Controles Contínuos**:
    - `CC 64` (Sustain / Damper), `CC 66` (Sostenuto), `CC 1` (Modulation), `CC 11` (Expression), Channel Aftertouch (`0xD0`) e Pitch Bend (`0xE0`).

---

## 4. Motor Hammond Drawbars `CC 20..29` (`0x07356C..0x0737CA`)

- Controla os 9 Drawbars + controle adicional do órgão Hammond virtual via **MIDI CC `20` a `29`** (`0x04000717..0x04000720`), enviando simultaneamente para as portas de saída ativas (`0x04000620`, `0x04000621`, `0x04000622`) e exibindo a assinatura `[DRW:...]` na UI.

---

## 5. Efeitos Master/Aux, Remapeamento de Kits/Guitarras e UI Sync (`0x0749B0..0x07B800`)

- **Presets de Efeitos DSP**:
  - **Reverb**: `ROOM`, `STUDIO`, `CLUB`, `HALL`, `THEATRE`, `STAGE`, `ARENA`, `OFF`.
  - **Chorus**: `CHORUS 1..5`, `FLANGER`, `SHORT DEL`, `FEEDBACK`, `OFF`.
  - **Delay**: `DELAY 1..8`, `OFF`.
  - **Distortion / Leslie**: `DISTO 1..8`, `LESLIE SL`, `LESLIE FT`, `OFF`.
- **Remapeamento de Drum Kits, Live Guitars e Curvas de Velocity (`0x07a257..0x07b800`)**:
  - Filtros de extensão de notas por tipo de instrumento (`0x07a276`: `25..94`, `28..96`, `36..83`, `36..88`).
  - Remapeamento de peças de bateria e kits especiais Ketron/Roland/Korg (`127-0-40`, `127-0-41`, `126-0-40`, `126-0-43`, `127-0-27`, `127-0-57`, `127-0-56`, `127-0-87`, `127-0-88`).
  - Curvas de compensação de oitava (`+12`) e velocity para timbres MegaVoice / Live Guitar (`8-0-0`, `8-0-1`, `8-0-2`, `8-0-3`, `8-1-3`..`8-7-3`, `8-0-6`, `0-115-18`, `104-0-17`, etc.).

---

## 6. Motor vRIFF Sequencer e Persistência de Song Chords (`0x0621E0..0x063000` e `0x084A15..0x084D52`)

- **vRIFF / Chord Sequencer (`0x084a15..0x084d52`)**:
  - Duas listas sincronizadas por compasso (`0x040005fe`) e tempo/tick (`0x0400069f`):
    - `0x040005ff`: Sequência de Acordes (`Root`, `ChordType`, `BassNote`), disparando `SetChord` (`0x06000d04`) automaticamente na posição exata do compasso e transpondo conforme o `Global Transpose` (`0x0400067a`).
    - `0x04000600`: Sequência de Seções (`Main A..D`, `Fill In`, `Intro`, `Count In`, `Ending`), trocando variações e fills automaticamente durante a reprodução.

---

## 7. Motor SetChord / Retrigger / Fade In-Out / Tap Tempo (`0x08A330..0x08B650` e `0x097DF0..0x09FC80`)

- **`SetChord(root, chordType, bassNote, ...)` (`0x08a34c..0x08a5a9`)**:
  - Classifica os 35+ tipos de acordes na família harmônica ativa (`0x04000665`: `0 = MAJ`, `1 = MIN`, `2 = 7TH`) para seleção instantânea de matrizes Korg/Ketron/Roland.
  - Em tempo real (com o estilo rodando), recalcula e re-dispara (`Retrigger` / `Pitch Shift`) as notas ativas nas tracks de acompanhamento (`Bass` e `Chord 1..5`) sem cortar a bateria (`Channels 8 e 9`), tratando especificamente cada motor:
    - `styleEngineType == 1` (Yamaha): `0x08a603..0x08a8a4` e `0x08ab03..0x08ad02`.
    - `styleEngineType == 2` (Korg): `0x08a8a6..0x08aaa4` e `0x08ad03..0x08af11` (inclui cálculo de `BassToLowest` no Canal 4 em `0x08aa00..0x08aa46` e `0x08ae69..0x08aeaf` com wrap-around em `MIDI 28 / E1`).
    - `styleEngineType == 4` (Roland): `0x08af12..0x08afa6`.
- **Fade In / Fade Out (`0x097df0..0x0980cd`)**:
  - Rampa suave de 32 passos (`0x04000654 = 32`) escalando o volume mestre do arranjador; no término do `Fade Out`, executa `Stop` automático do estilo e restaura o volume de referência (`0x04000656`).
- **Tap Tempo (`0x09fb3c..0x09fc4b`)**:
  - Mede deltas em milissegundos entre batidas (`reset` automático se `delta > 1700 ms`), calcula a média móvel de BPM e atualiza imediatamente o clock do estilo em execução.

---

## 8. Reconhecedor de Acordes em Tempo Real de 38 Tipos + `BassToLowest` (`0x088080..0x089200`)

- **Tabelas de Adaptação Harmônica por Tipo de Acorde (`0x088080..0x088dc2`)**:
  - Matrizes de 12 semitons para 34+ tipos de acordes (`Maj`, `6`, `Maj7`, `Maj7#11`, `add9`, `Maj7(9)`, `6(9)`, `aug`, `m`, `m6`, `m7`, `m7b5`, `m(9)`, `m7(9)`, `m7(11)`, `mMaj7`, `mMaj7(9)`, `dim`, `dim7`, `7th`, `7sus4`, `7b5`, `7(9)`, `7(#11)`, `7(13)`, `7(b9)`, `7(b13)`, `7(#9)`, `Maj7aug`, `7aug`, `1+8`, `1+5`, `sus4`, `1+2+5`, `cc`).
  - Ajustes cirúrgicos de 3ª (`0x0887b0`), 5ª (`0x0888ba`) e 7ª (`0x088863`) entre o acorde fonte da trilha e o acorde alvo tocado.
- **Reconhecedor de Acordes (`0x088dfc..0x089200`)**:
  - Combina notas da mão esquerda (`0x04000661`) e notas de baixo/pedal (`0x04000662`), normaliza para 1 oitava, detecta inversões, acordes de 2, 3 e 4+ notas (incluindo `Fingered`, `One Finger` / atalhos de 2 notas em `0x0400060c`), e identifica o `BassNote` real mais grave quando **`BassToLowest` (`0x0400067f`)** está ativo (exibindo `Root Type/Bass` na UI, ex: `C Maj7/E`).
