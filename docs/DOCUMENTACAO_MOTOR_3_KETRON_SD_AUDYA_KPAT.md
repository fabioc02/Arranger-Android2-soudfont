# DOSSIE COMPLETO — MOTOR 3: KETRON (KPAT / SD-SERIES / AUDYA / GROOVE & ARPEGGIO)

> **Arquivo original completo preservado no workspace em:** `/public/assets/aistudio/DOCUMENTACAO_MOTOR_3_KETRON_SD_AUDYA_KPAT_c3b69159.md`

---

## 1. Estrutura Geral do Motor 3 — Ketron (`KPAT` / `.pat` / `.pat2`)

- **Identificador de Motor (`styleEngineType == 3`)**: Estilos Ketron (`"KPAT"`, extensões `.pat` e `.pat2`, séries X1/XD9/SD1/SD5/SD7/SD9/Audya/Midjay).
- **Seções Nativas Criadas no `KetronLS()` (`0x011500..0x013400`)**:
  - `Main A`, `Main B`, `Main C`, `Main D` (ou `Main RIFF` dependendo da flag de Riff do estilo)
  - `Fill In 1`, `Fill In 2`, `Fill In 3`, `Fill In Break` (`Break`)
  - `Intro 1`, `Intro 2`, `Intro 3` (To End / Count In), `Intro 4`
  - `Ending 1`, `Ending 2`, `Ending 3`, `Ending To End`
  - `Count In`
- **Variações Harmônicas por Seção (3 Matrizes Harmônicas)**:
  - Cada seção Ketron possui **3 variações harmônicas independentes**:
    - `0 = MAJ` (Acordes Maiores)
    - `1 = MIN` (Acordes Menores)
    - `2 = 7TH` (Acordes de Sétima)
  - Máscaras de 12 bits de ativação harmônica (`0x0121bc..0x012358`):
    - `'111111111111'` (Todas as famílias / Global)
    - `'000111111111'`, `'111000000001'`
    - `'000000000111'` (`MAJ`), `'000000111000'` (`MIN`), `'000111000000'` (`7TH`), `'111000000000'`

---

## 2. Mapeamento de Tracks e Canais MIDI Ketron (`0x087eec..0x088002`)

O motor Ketron trabalha com até **18 tracks internas (`0..17`)** mapeadas para os canais do arranjador:

| Índice Interno (`0..17`) | Canal Alvo no Arranjador | Papel Musical / Grupo |
| :--- | :--- | :--- |
| `Track 0` | Canal `9` (MIDI Ch 10) | **Drum 1** (Bateria Principal) |
| `Track 1` | Canal `8` (MIDI Ch 9) | **Drum 2 / Percussion / Groove** (Percussão / Live Groove) |
| `Track 2` | Canal `4` (MIDI Ch 5) | **Bass** (Baixo) |
| `Track 3` | Canal `5` (MIDI Ch 6) | **Chord 1** (Acompanhamento 1) |
| `Track 4` | Canal `6` (MIDI Ch 7) | **Chord 2** (Acompanhamento 2) |
| `Track 5` | Canal `7` (MIDI Ch 8) | **Chord 3** (Acompanhamento 3) |
| `Track 6` | Canal `10` (MIDI Ch 11) | **Chord 4** (Acompanhamento 4) |
| `Track 7` | Canal `11` (MIDI Ch 12) | **Chord 5** (Acompanhamento 5) |
| `Track 8` | Canal `2` (MIDI Ch 3) | **Lower / Aux 1** |
| `Track 9` | Canal `3` (MIDI Ch 4) | **Aux 2** |
| `Track 10` | Canal `0` (MIDI Ch 1) | **Aux 3** |
| `Track 11..17` | Canais `12..17` | **Live Drums / Grooves / Real Chords (`GROUP 18`)** |

---

## 3. Regras Especiais de Vozes, Drum Kits e DSP Ketron (`0x087b00..0x087ee5`)

- **Remapeamento de Bancos/Programas Especiais Ketron**:
  - `0-4-3` -> `0-11-3`
  - `120-4-5` -> `0-11-3`
  - `0-4-43` -> `0-10-43`
  - `127-0-40` -> `0-66-0` (Live Guitar / Groove Map)
  - `127-0-41` -> `0-66-1`
  - `126-0-40` -> `0-66-2`
- **Tabela de Efeitos / DSP Ketron (`0x096000..0x0A2000`)**:
  - `OFF`, `LESLIE SLW`, `DISTO`, `CHORUS`, `DELAY`, `LESLIE FST`, `WHAA`

---

## 4. Transposição Harmônica e Modos Ketron (`0x078800..0x07A500` e `NTT12`)

- **Classificação Harmônica em Tempo Real**:
  - Seleciona a sub-trilha ativa (`MAJ`, `MIN`, `7TH`) conforme o acorde detectado na mão esquerda.
- **Regras de Transposição (`NTT12` Ketron/Korg)**:
  - Utiliza a matriz `NTT12` de 37 tipos de acordes x 12 semitons com modos específicos para:
    - **Bass**: Transposição paralela com ajuste de 3ª (`+4 <-> +3`), 5ª (`+7 -> +6/+8`) e 7ª (`+11 -> +10`), suporte a `BassToLowest` / `Manual Bass` e `Wrap-Around`.
    - **Chord 1..5**: Adaptação harmônica `Chord` / `Parallel` / `Close Voicing` respeitando a raiz de gravação da seção Ketron e os limites de oitava (Wrap-Around).
    - **Riff (`Main RIFF`)**: Tratamento especial da seção `Main D` / `Main RIFF` (`0x078fd9..0x079092`) com progressão harmônica sincronizada.

---

## 5. Loader Binário `KetronLS()` (`0x011500..0x013400`)

- **Offsets de Header por Versão KPAT**:
  - Versão 0: `824` (`0x338`)
  - Versão 1: `2104` (`0x838`)
  - Versão 2: `2616` (`0xA38`)
  - Versão 3+: `2360` (`0x938`)
- **Decodificação de Blocos de Eventos de 64 bytes (`0x012394..0x0133ca`)**:
  - Extrai eventos de nota (`Note On / Note Off`), `Program Change`, `Bank Select`, `Control Change` (Volume `CC7`, Pan `CC10`, Reverb `CC91`, Chorus `CC93`, Expression `CC11`), `Pitch Bend` e metadados de `Groove / Arpeggio`.
