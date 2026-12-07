# 02 - Fique Amor — MIDI por Canal (PSR-S750 / App Montador)

## 📋 Informações Gerais

| Item | Valor |
|---|---|
| **Música** | 02 - Fique Amor |
| **BPM** | 172.3 |
| **Compasso** | 4/4 |
| **Ticks por beat** | 480 |
| **Total de seções** | 12 |
| **Total de canais** | 8 (CH9 a CH16) |
| **Total de arquivos** | 96 (12 seções × 8 canais) |
| **Formato** | MIDI tipo 1, 1 canal por arquivo |

## 🎹 Mapa de Canais (padrão Yamaha Arranger)

| Canal | Track | Program (GM) | Instrumento Sugerido | Função |
|---|---|---|---|---|
| **CH9** | Rhythm2 | 44 | Standard Kit 2 / Latin Kit | Bateria 2 / Percussão |
| **CH10** | Rhythm1 | 1 | Standard Kit 1 | Bateria 1 |
| **CH11** | Bass | 35 | Fretless Bass / Pick Bass | Baixo |
| **CH12** | Chord1 | 1 | Acoustic Piano / Nylon Guitar | Acorde 1 |
| **CH13** | Chord2 | 22 | Accordion / Harmonica | Acorde 2 |
| **CH14** | Pad | 50 | Strings / Synth Pad | Pad |
| **CH15** | Phrase1 | 67 | Sax Section / Brass | Frase 1 |
| **CH16** | Phrase2 | 67 | Sax Section / Brass | Frase 2 |

## 📐 Estrutura das Seções

| Seção | Compassos | Duração (172.3 BPM) |
|---|---|---|
| Intro A | 4 | 5.57s |
| Main A | 4 | 5.57s |
| Main B | 4 | 5.57s |
| Main C | 4 | 5.57s |
| Main D | 4 | 5.57s |
| Fill In A | 1 | 1.39s |
| Fill In B | 1 | 1.39s |
| Fill In C | 1 | 1.39s |
| Fill In D | 1 | 1.39s |
| Break | 4 | 5.57s |
| Ending A | 4 | 5.57s |
| Ending B | 4 | 5.57s |

## 📁 Nomenclatura dos Arquivos

```
SECAO_CHxx_NomeTrack.mid
```

**Exemplos:**
- `Intro_A_CH10_Rhythm1.mid` → Bateria 1 da Intro A
- `Main_B_CH11_Bass.mid` → Baixo do Main B
- `Fill_In_C_CH15_Phrase1.mid` → Frase 1 do Fill In C

## 🔧 Como Importar no App Montador

### Passo a passo (por seção):

1. Selecione o **motor de arranjo** (Yamaha / Korg / Ketron / Roland)
2. Crie uma **nova seção** (ex: Intro A)
3. Para cada canal (CH9 a CH16):
   - Clique em **Importar MIDI** no slot do canal
   - Selecione o arquivo correspondente: `Intro_A_CH09_Rhythm2.mid`, `Intro_A_CH10_Rhythm1.mid`, etc.
4. Ajuste a **voz/instrumento** de cada canal no banco de sons do teclado
5. Repita para as 12 seções
6. **Salve como .sty**

### Ordem de importação recomendada:

```
Intro A → Main A → Main B → Main C → Main D
→ Fill In A → Fill In B → Fill In C → Fill In D
→ Break → Ending A → Ending B
```

## 🎛️ Vozes Sugeridas por Motor

### Yamaha (PSR-S750)

| Canal | Voice |
|---|---|
| CH9 | Standard Kit 2 |
| CH10 | Standard Kit 1 |
| CH11 | Fretless Bass |
| CH12 | Acoustic Piano |
| CH13 | French Musette (Acordeon) |
| CH14 | Strings |
| CH15 | Sax Section |
| CH16 | Sax Section |

### Korg

| Canal | Program |
|---|---|
| CH9 | Standard Kit 2 |
| CH10 | Standard Kit 1 |
| CH11 | Fretless Bass |
| CH12 | Grand Piano |
| CH13 | Accordion |
| CH14 | Strings Ensemble |
| CH15 | Sax Ensemble |
| CH16 | Sax Ensemble |

### Ketron

| Canal | Voice |
|---|---|
| CH9 | Standard Kit 2 |
| CH10 | Standard Kit 1 |
| CH11 | Fretless Bass |
| CH12 | Grand Piano |
| CH13 | Musette |
| CH14 | Strings |
| CH15 | Sax |
| CH16 | Sax |

### Roland

| Canal | Voice |
|---|---|
| CH9 | Standard Kit 2 |
| CH10 | Standard Kit 1 |
| CH11 | Fretless Bass |
| CH12 | Acoustic Piano |
| CH13 | Accordion |
| CH14 | Strings |
| CH15 | Sax |
| CH16 | Sax |

## 📊 Detalhamento por Seção (notas por canal)

| Seção | CH9 | CH10 | CH11 | CH12 | CH13 | CH14 | CH15 | CH16 |
|---|---|---|---|---|---|---|---|---|
| Intro A | 11 | 24 | 20 | 19 | 13 | 20 | 19 | 11 |
| Main A | 12 | 24 | 19 | 15 | 13 | 18 | 15 | 12 |
| Main B | 11 | 24 | 19 | 18 | 13 | 18 | 18 | 11 |
| Main C | 12 | 25 | 19 | 19 | 13 | 18 | 19 | 12 |
| Main D | 11 | 24 | 19 | 17 | 13 | 18 | 17 | 11 |
| Fill In A | 2 | 6 | 6 | 2 | 0 | 5 | 2 | 2 |
| Fill In B | 6 | 6 | 5 | 4 | 0 | 6 | 4 | 6 |
| Fill In C | 1 | 7 | 4 | 5 | 4 | 5 | 5 | 1 |
| Fill In D | 3 | 6 | 5 | 5 | 9 | 2 | 5 | 3 |
| Break | 11 | 24 | 20 | 18 | 13 | 18 | 18 | 11 |
| Ending A | 12 | 24 | 20 | 16 | 13 | 19 | 16 | 12 |
| Ending B | 11 | 24 | 19 | 17 | 13 | 19 | 17 | 11 |

## ⚠️ Notas Técnicas

- Cada arquivo contém **apenas 1 canal MIDI** (o canal indicado no nome)
- **Program Change** já incluído no início de cada arquivo
- **Marcador de seção** no track 0 (facilita identificação)
- **Notas que atravessavam fronteiras** entre seções foram fechadas com `note_off` no tick 0
- **Tempo fixo** de 348837 µs/beat (172.3 BPM) em todos os arquivos
- Compatível com **Yamaha SFF1/SFF2**, **Korg**, **Ketron**, **Roland**

## 📦 Conteúdo do ZIP

```
02_Fique_Amor_MIDI_POR_CANAL.zip
├── Intro_A_CH09_Rhythm2.mid
├── Intro_A_CH10_Rhythm1.mid
├── ... (96 arquivos no total)
└── Ending_B_CH16_Phrase2.mid
```