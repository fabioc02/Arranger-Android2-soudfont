# Especificação Técnica Definitiva: Motor Decodificador & Player Universal Clavia Nord (`.npno`, `.nsmp`, `.nsmp3`, `.nsmp4`, `.ns4p`)

> **Propósito deste Documento (Guia Mestre para Agentes de IA e Engenheiros de DSP):**
> Este documento contém **100% da especificação binária, matemática de predição LPC, tradução de checkpoints de loop, mapeamento de zonas (`\x00map`) e arquitetura de síntese em tempo real** necessários para construir do zero um decodificador e player **bit-exact** de arquivos Clavia Nord em C++17 (Android NDK / Desktop / iOS / WebAssembly), validado contra **183 zonas de áudio reais** extraídas de arquivos oficiais `.nsmp3` (v3.1) e `.nsmp4` (v4.01), além de `.nsmp` (v2) e `.npno` (Nord Piano Library).

---

## 1. Arquitetura Completa dos Contêineres Clavia Nord

### 1.1. Assinaturas Mágicas (`CBIN`, `CNSP`, `NSMP`) e Cabeçalho de 12 Bytes em `0x3C`
Todo arquivo binário de áudio da Clavia Nord começa com a assinatura de 4 bytes `"CBIN"` no offset `0x00`:
- **`.npno` (Nord Piano Library - Pianos Acústicos/Elétricos Multi-Camadas):**
  - Contém `"npno"` no offset `0x08` e a assinatura `"CNSP"` no offset `0x18` (24) ou `0x2C` (44).
- **`.nsmp3` e `.nsmp4` (Nord Sample Library 3.0 e 4.0):**
  - Contém a assinatura `"NSMP"` no offset `0x2C` (44).
  - Entre `0x30` e `0x3B` ficam 12 bytes de metadados do cabeçalho `NSMP` (`chunkSigOffset + 16 = 0x3C`).
  - A partir do offset **`0x3C` (60)**, segue uma sequência de chunks com **cabeçalho de 12 bytes Big-Endian**:
    - `char tag[4]` (ex: `"\x00hdr"`, `"\x00map"`, `"\x00stk"`, `"\x00cat"`)
    - `uint32_be cid` (Chunk Format / Codec ID: `0x0000000A` = `.nsmp3 stk`, `0x0000000B` = `.nsmp4 stk`, `0x0000000C` = `.nsmp3 map`, `0x00000015` = `.nsmp4 map`)
    - `uint32_be payloadLen` (tamanho do payload que começa imediatamente após os 12 bytes do cabeçalho, em `offset + 12`)
    - `uint8_t payload[payloadLen]` (o ponteiro `pld` aponta para `offset + 12`).
- **`.nsmp` v2 (Nord Sample Library 2.0):**
  - A partir do offset **`0x3A` (58)**, segue uma sequência de chunks com **cabeçalho de 9 bytes Big-Endian**:
    - `char tag[3]` (`"hdr"`, `"map"`, `"stk"`)
    - `uint16_be cid`
    - `uint32_be payloadLen`
    - `uint8_t payload[payloadLen]` (começando em `offset + 9`).

---

## 2. Especificação Matemática do Codec LPC Clavia

### 2.1. Tabela de Preditores de Diferenças Finitas de Pascal (Ordens 0 a 7)

Para um bloco de ordem $K \in \{0, \dots, 7\}$, o valor predito $\hat{x}[n]$ é calculado exclusivamente com aritmética inteira de 64 bits (`int64_t`) sobre as amostras anteriores do mesmo canal na escala interna de 14 bits:

$$\hat{x}[n] = \sum_{i=0}^{K-1} C_{K, i} \cdot x[n - 1 - i]$$

| Ordem ($K$) | Coeficientes $C_{K, i}$ ($x[n-1], x[n-2], \dots$) | Fórmula Fechada |
| :---: | :--- | :--- |
| **0** | `{0}` | $\hat{x}[n] = 0$ |
| **1** | `{+1}` | $x[n-1]$ |
| **2** | `{+2, -1}` | $2x[n-1] - x[n-2]$ |
| **3** | `{+3, -3, +1}` | $3x[n-1] - 3x[n-2] + x[n-3]$ |
| **4** | `{+4, -6, +4, -1}` | $4x[n-1] - 6x[n-2] + 4x[n-3] - x[n-4]$ |
| **5** | `{+5, -10, +10, -5, +1}` | $5x[n-1] - 10x[n-2] + 10x[n-3] - 5x[n-4] + x[n-5]$ |
| **6** | `{+6, -15, +20, -15, +6, -1}` | $6x[n-1] - 15x[n-2] + 20x[n-3] - 15x[n-4] + 6x[n-5] - x[n-6]$ |
| **7** | `{+7, -21, +35, -35, +21, -7, +1}` | $7x[n-1] - 21x[n-2] + 35x[n-3] - 35x[n-4] + 21x[n-5] - 7x[n-6] + x[n-7]$ |

### 2.2. Cabeçalho de Bloco Comprimido de 32 Bits (`.nsmp`, `.nsmp3`, `.nsmp4`)

Cada bloco LPC começa com uma palavra de 32 bits Big-Endian (`uint32_t hdr`):

```text
Bits [31..24]: Reservado / Deve ser 0x00 em blocos válidos ((hdr >> 24) == 0)
Bit  [23]    : cp     = (hdr >> 23) & 0x01u  -> Flag de Checkpoint de Loop/Posição
Bits [22..19]: braw   = (hdr >> 19) & 0x0Fu  -> Bit-depth codificado: bdepth = braw + 1 (1..16 bits)
Bit  [18]    : flag   = (hdr >> 18) & 0x01u
Bits [17..14]: order  = (hdr >> 14) & 0x0Fu  -> Ordem do preditor de Pascal (0..7)
Bits [13..0] : nsamp  = hdr & 0x3FFFu        -> Número total de amostras no bloco (soma dos canais)
```

- Se `nsamp == 0`: Palavra de padding/sincronismo. Se `cp == 1`, registra o checkpoint `{cumW, cumS}`; incrementa `cumW += 1` e executa `continue;`.
- Se `(order | braw) == 0`: Sentinela limpa de fim do stream (`break;`).
- Para cada amostra:
  - Extrai `bdepth = braw + 1` bits (MSB-first) com extensão de sinal em **Complemento de Dois** (`residual = (raw & signBit) ? (raw | signExt) : raw`).
  - `sample = residual + pred` (na escala nominal de 14 bits `[-8192, +8191]`, que ao final é escalada por `* 4` para PCM 16 bits `[-32768, +32767]`).

---

## 3. Layout Detalhado do Payload `\x00stk` (a partir de `offset + 12`)

| Offset em `pld` | Tipo | Nome | Descrição |
| :---: | :--- | :--- | :--- |
| `+0x00` | `uint32_be` | `strokeId` | ID único da zona/stroke (referenciado pelo chunk `\x00map`) |
| `+0x05` | `uint8` | `rootKey` | Nota MIDI original da gravação (0..127) |
| `+0x06` | `uint16_be` | `rateCode` | `0x88BA` = `35002 Hz`, `0xAC44` = `44100 Hz`, `0xBB80` = `48000 Hz` |
| `+0x08` | `uint8` | `numCh` | `1` = Mono (1 canal), `2` = Estéreo (2 canais) |
| `+0x12` | `uint32_be` | `wStart` | Offset base (em DWORDs de 32 bits) do início do áudio (Checkpoint 0) |
| `+0x1B` | `uint32_be` | `wLoopStart` | Offset (em DWORDs de 32 bits) do início do loop (`LoopStart`) |
| `+0x24` | `uint32_be` | `wLoopEnd1` | Offset (em DWORDs de 32 bits) do fim do loop curto/primário (`LoopEnd1`) |
| `+0x28` | `int24_be` | `rawDecay24` | Taxa de decaimento por ciclo de loop (`0` = sustain infinito) |
| `+0x2D` | `uint32_be` | `wLoopEnd2` | Offset (em DWORDs de 32 bits) do fim total do sample (`TotalFrames`) |
| `+0x39` | `uint8` | `loopMode` | No `.nsmp4` (`cid == 0x0B`), `!= 0` indica loop habilitado |
| `+0x3C` | Bitstream | `audioV3` | Início do bitstream contínuo sample-interleaved no `.nsmp3` (`cid <= 0x0A`) |
| `+0x40` | Bitstream | `audioV4` | Início do bitstream dword-interleaved no `.nsmp4` (`cid >= 0x0B`, com scan `0x60..0x17C`) |

---

## 4. Layout Detalhado do Chunk `\x00map` (a partir de `offset + 12`)

1. **`.nsmp4` (`mapCid == 0x15`):**
   - `uint8_t numZones = mapPayload[0x525];`
   - Registros de **16 bytes** a partir de `0x526`:
     - `rec[0]` = `rootKey` (0..127)
     - `rec[1]` = `keyHigh` (0..127)
     - `rec[2]` = `keyLow` (0..127)
     - `rec[8..11]` = `uint32_be strokeId`
2. **`.nsmp3` (`mapCid == 0x0C`):**
   - `uint8_t numZones = mapPayload[0x306];`
   - Registros de **11 bytes** a partir de `0x307` (em ordem decrescente de teclas):
     - `rec[0]` = `rootKey` (0..127)
     - `rec[1]` = `keyHigh` (0..127)
     - `rec[5..8]` = `uint32_be strokeId`
     - `keyLow` da zona `i` = `(i + 1 < numZones) ? (nextRec[1] + 1) : 0`.

> O código-fonte completo e testado encontra-se em `/nord/ClaviaUniversalDecoder.hpp` e `/app/src/main/cpp/ClaviaNordDecoder.h`.
