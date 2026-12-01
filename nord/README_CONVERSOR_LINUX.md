# Conversor Universal Clavia Nord para SoundFont 2 (`.sf2`), `.sfz`, `.wav` (48 kHz) e `.json`

Este programa standalone em **C++17 para Linux** (`nord2sf2.cpp` + `ClaviaUniversalDecoder.hpp`) converte arquivos originais da Clavia Nord (`.nsmp4`, `.nsmp3`, `.nsmp`, `.npno`) em:

1. **`<NomeDoSample>.sf2` (SoundFont 2.01 completo):**
   - Detecta automaticamente se o sample é **Mono (1 canal)** ou **Estéreo (2 canais)**.
   - Quando **Estéreo**, cria os pares `leftSample` (`sampleType = 4`, `pan = -500`) e `rightSample` (`sampleType = 2`, `pan = +500`) vinculados via `sampleLink` seguindo o padrão oficial SoundFont 2.01.
   - Mantém **100% das zonas e `rootKey` originais da Nord** por padrão (cobrindo todo o teclado de `0` a `127` exatamente como o chunk `\x00map` da Nord especifica), ou permite limitar para `N` zonas por canal (ex: `--max-zones 38` $\rightarrow$ 38 zonas por canal = 76 samples em estéreo) recalibrando as faixas sem deixar buracos no teclado.
   - Reamostra o áudio para **48000 Hz** usando **Interpolação Hermite Cúbica de 4 Pontos** (preservando os transientes agudos e recalibrando os pontos de loop para 48 kHz).
   - Detecta automaticamente **Pianos / Decaimento Natural** vs. **Pads / Strings / Sustain com Loop**:
     - Em pianos (`.npno` ou `.nsmp3/.nsmp4` de piano/EP/clav), aplica envelope de decaimento natural (`hold = 0.35s`, `decay = 14s` até `-100 dB`, `release = 1.15s`) e respeita a taxa de decaimento natural do loop da Nord (`loopDecayPerSample`).
     - Em instrumentos sustentados (Pads, Strings, Organs), aplica loop contínuo exato traduzido dos checkpoints do bitstream da Nord (`cp = (hdr >> 23) & 1`).
2. **`<NomeDoSample>.sfz`:** Mapeamento SFZ completo apontando para a pasta de WAVs, com `lokey`, `hikey`, `pitch_keycenter`, `loop_mode`, `loop_start`, `loop_end` e envelope `ampeg_*`.
3. **`<NomeDoSample>_samples/*.wav`:** Pasta contendo todas as amostras extraídas em WAV PCM 16-bit @ **48000 Hz**, incluindo o chunk RIFF `smpl` com a nota raiz (`MIDI Unity Note`) e os pontos de loop embutidos no próprio WAV.
4. **`<NomeDoSample>.json`:** Documento JSON detalhado contendo informações globais do instrumento (formato de origem, modo mono/estéreo, taxas de amostragem, envelope, total de zonas) e a lista completa de todas as zonas com notas MIDI (`C2`, `G#4`, etc.), duração, pontos de loop e caminho de cada WAV.

---

## Como Compilar no Linux

Dentro da pasta `nord/`:

```bash
g++ -O3 -std=c++17 nord2sf2.cpp -o nord2sf2
```

---

## Como Usar

### 1. Converter arquivos `.nsmp3`, `.nsmp4`, `.nsmp` ou `.npno` mantendo 100% das zonas originais da Nord (Recomendado)

```bash
./nord2sf2 -o ./convertidos *.nsmp3 *.nsmp4
```

> **Sobre o número de amostras (38 por canal / 76 em estéreo vs. Original da Nord):**
> - Por padrão (`--max-zones 0`), o programa usa **exatamente todas as zonas originais que a Nord gravou no arquivo** (por exemplo: `Piano Korg M1` tem 20 zonas; `HonkTonkPiano` tem 30 zonas estéreo = 60 samples no SF2; `Piano80` tem 37 zonas; `SwingStr` tem 41 zonas estéreo = 82 samples no SF2; `OrchStrings` tem 43 zonas estéreo = 86 samples no SF2). Manter a contagem nativa de cada arquivo da Nord é o que deixa o SoundFont **100% idêntico ao teclado Nord original**, sem desperdiçar memória nem descartar amostras gravadas.
> - Se você quiser forçar um teto fixo de **38 zonas por canal (76 amostras em estéreo)** para padronizar bancos grandes, basta passar `--max-zones 38`:
>   ```bash
>   ./nord2sf2 -o ./convertidos --max-zones 38 *.nsmp3 *.nsmp4
>   ```
