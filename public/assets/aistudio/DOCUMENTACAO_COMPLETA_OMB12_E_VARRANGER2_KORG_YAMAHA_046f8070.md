# DOSSIE COMPLETO : ONE MAN BAND v12.2 (`jmseq.dll`) & vARRANGER2 (`.NET MSIL` ␔ MOTORES YAMAHA, KORG, KETRON E ROLAND)

## 1. Resumo Executivo e Hashes dos Binarios Auditados
1. **One Man Band v12.2 Demo (`SetupOmb12Demo.exe` -> `app/omb.exe` + `app/jmseq.dll`)**:
   - `app/omb.exe`: `16.730.344 bytes` (Frontend reescrito em RealBasic / Xojo com suporte ao app Android `JmRemote`, janela `Chords and Lyrics` e `VSTi` via `jmdxi.dll`).
   - `app/jmseq.dll`: `589.824 bytes` (`SHA-256: b7c2769cec297caea8bbb8fc79e72e5bc7683a8e58b3d8b24c09729079497110`, PDB: `c:\Project\JmSeq\Release\jmseq.pdb`).
   - **Descoberta Critica sobre o OMB 12.2**: Todo o motor de arranjo, parser `CASM` (`CSEG`, `Sdec`, `Ctab`, `Ctb2`), tabela `NTT` (`35 x 12`), algoritmo `WalkBass` e humanizador `SmfEditHumanize` do **One Man Band v12.2** residem dentro da DLL nativa C++ **`jmseq.dll` (`589.824 bytes`)**, mantendo exatamente a mesma arquitetura matemática do **One Man Band v11.0**!
2. **vArranger2 (`vArranger2_unpacked-cleaned.Patched.exe`)**:
   - Tamanho: `1.836.032 bytes` (`SHA-256: cb00931cef44972ce116d8b4caed3dcceeba3804bab58e03a948a47c0363ab50`).
   - Plataforma: **.NET Framework v4.0 (`v4.0.30319`, Microsoft.VisualBasic / WinForms MSIL)**.
   - Streams `.NET` localizados em `BSJB = 0x1160B0`:
     - `#~` (Metadata Tables): `file_off = 0x116124`, `size = 364.976 bytes`
     - `#Strings` (Identifier Symbols): `file_off = 0x16F2D4`, `size = 118.684 bytes`
     - `#US` (User Strings UTF-16LE): `file_off = 0x18C270`, `size = 78.448 bytes`
     - `#Blob` (Signatures & Arrays): `file_off = 0x19F4F0`, `size = 46.648 bytes`

---

## 2. Arquitetura Multi-Motor do `vArranger2` (Yamaha vs Korg vs Ketron vs Roland)

### 2.1 O Dispatcher Universal de Estilos (`LoadStyle` em `0x060800..0x061D50`)
Ao carregar qualquer arquivo de estilo, a função `LoadStyle` (`0x060099` / `0x060B73`) inspeciona os Magic Bytes iniciais do arquivo e seleciona um dos **4 Motores de Arranjo Nativos**:
1. **`"MThd"` (`0x0609E5`) -> Motor Yamaha (`SFF1` / `SFF2` ␔ `.sty`, `.prs`, `.pst`, `.bcs`)**:
   - Lê os tracks SMF (`MTrk`) e aciona o parser `CASM` (`0x0AD55F`) -> `Sdec` (`0x0AEF7C`) -> `Ctab` (`0x0AEF9D`) -> `Ctb2` (`0x0AEFAD`) -> `Cntt` (`0x0AEFCA`).
2. **`"KPAT"` (`0x060A28`) -> Motor Ketron (`SD1 / SD2 / SD4 / SD5 / SD8 / Audya ␔ .pat`)**:
   - Aciona o parser `KetronLS()` (`0x194027`), que mapeia até **3 variações harmônicas reais por seção (`MAJ`, `MIN`, `7TH`)** além de `Riff`, `Break`, `Fill In 1U/1D` e `Live Drums` (`GROUP 18`).
3. **`"G8"` (`0x060A72`) e `"EV"` (`0x060A88`) -> Motor Roland (`G-800 / G-1000 / E-86 / VA-7 / BK ␔ .stl`)**:
   - Decodifica os blocos de variação harmônica (`MAJ / MIN / 7TH`) nativos da série Roland G/E/VA.
4. **Motor Korg (`Pa-Series / i-Series ␔ STI / STY` em `0x0F8CAE` e `0x0FB58B`)**:
   - Utiliza o modelo de **Matrizes Harmônicas Multi-Acorde (`Chord Variations` ␔ `MAJ / MIN / 7TH` ou `CV1..CV6`)** combinado com **`BassToLowest` (`Bass Inversion`)**, **`Wrap-Around Point`** e **`Voice Leading` (`Chord Mode`)**.

---

## 3. Como Funciona o Motor Harmônico Multi-Matriz (`MAJ / MIN / 7TH` ␔ Korg / Ketron / Roland em `0x092700..0x093600`)

Diferente do motor Yamaha (onde o estilo possui apenas **1 gravação** em `CMaj7` e tudo depende da matemática da tabela `NTT`), o motor de estilo **Korg / Ketron / Roland** no `vArranger2` (`0x0927F7..0x093577`) estrutura cada seção rítmica em **3 sub-padrões harmônicos reais**:

| Seção do Arranjador | Sub-Padrão Maior (`MAJ`) | Sub-Padrão Menor (`MIN`) | Sub-Padrão Sétima (`7TH`) |
| :--- | :--- | :--- | :--- |
| **Variation A (`Arrange A`)** | `Arrange A MAJ` (`0x092907`) | `Arrange A MIN` (`0x09293D`) | `Arrange A 7TH` (`0x092973`) |
| **Variation B (`Arrange B`)** | `Arrange B MAJ` (`0x0929A9`) | `Arrange B MIN` (`0x0929DF`) | `Arrange B 7TH` (`0x092A14`) |
| **Variation C (`Arrange C`)** | `Arrange C MAJ` (`0x092A49`) | `Arrange C MIN` (`0x092A7E`) | `Arrange C 7TH` (`0x092AB3`) |
| **Variation D (`Arrange D`)** | `Arrange D MAJ` (`0x092AE8`) | `Arrange D MIN` (`0x092B4A`) | `Arrange D 7TH` (`0x092BAC`) |
| **Intro 1 / 2 / 3** | `Intro 1..3 MAJ` (`0x092E76`) | `Intro 1..3 MIN` (`0x092EAC`) | `Intro 1..3 7TH` (`0x092EE2`) |
| **Fill 1 / 2 / 3** | `Fill 1..3 MAJ` (`0x092C0E`) | `Fill 1..3 MIN` (`0x092C42`) | `Fill 1..3 7TH` (`0x092C76`) |
| **Break** | `Break MAJ` (`0x092DDD`) | `Break MIN` (`0x092E10`) | `Break 7TH` (`0x092E43`) |
| **Ending 1 / 2 / 3** | `Ending 1..3 MAJ` (`0x093057`) | `Ending 1..3 MIN` (`0x09308D`) | `Ending 1..3 7TH` (`0x0930C3`) |

### Por que o Baixo e o Acompanhamento Korg Pa / Ketron Soam Mais Naturais?
1. **Seleção de Riff Real por Família Harmônica (`MAJ` vs `MIN` vs `7TH`)**:
   - Quando o músico toca um acorde menor (`Dm`, `Am7`), o motor Korg/Ketron **não** apenas abaixa a terça de um riff gravado em Dó Maior: ele chaveia instantaneamente para a pista **`Arrange X MIN`** (ou `CV2`), que foi gravada com um *groove* de baixo e fraseado de guitarra específicos para acorde menor!
2. **Transposição Paralela com `Wrap-Around` + `Voice Leading` (Modo Korg Pa)**:
   - Nas pistas de baixo (`GROUP 8 (BASS)`): o motor Korg transpõe a linha de baixo de forma **paralela à tônica (`Parallel / Root`)**, ajustando apenas a 3ª, 5ª (em diminutos/`b5`) e 7ª que colidirem com a escala do acorde, e aplica o **`Wrap-Around Point`**: se a transposição empurrar uma nota do fraseado abaixo do limite grave do contrabaixo (`E1 = MIDI 28` ou o `Wrap Point` da pista), apenas o segmento que ultrapassou o limite é dobrado `+12 semitons` acima, preservando o desenho melódico do baixo.
   - Modo **`BASS TO LOWEST` (`BassToLowest` em `0x0358E6` e `0x09A99E`)**: Quando ativado (*Bass Inversion / Fingered On Bass*), a nota mais grave pressionada na mão esquerda assume imediatamente a fundamental do baixo, enquanto as demais pistas (`Chord 1..5`) mantêm a harmonia completa do acorde invertido.
   - Modo **`MANUAL BASS` (`0x035927`) e `OCTAVE BASS` (`0x035832`)**: Permite tocar o baixo diretamente na mão esquerda com sustain e volume dedicados (`ManualBassVolume`, `ManualBassSustain`).

---

## 4. Dissecação Byte-a-Byte do Parser `CASM` (`Ctab` / `Ctb2` / `Cntt`) no `vArranger2` (`0x0AEF70..0x0AFC00`)

No bloco MSIL `0x0AEF70..0x0AFC00`, o `vArranger2` lê os offsets exatos de `Ctab` e `Ctb2`:
- **Offsets lidos no `Ctab` (`0x0AF5A8..0x0AF761`)**:
  - `+12 (0x0C)`: `chordMuteMask` byte 4
  - `+16 (0x10)`: `noteMuteMask` / flags
  - `+18 (0x12)`: `sourceChordNote` (`0..11`, onde `0 = C`)
  - `+19 (0x13)`: `sourceChordType` (`0..34`, onde `2 = Maj7`)
  - `+20 (0x14)`: **`NTR` (Note Transposition Rule)** (`0 = Root Transposition`, `1 = Root Fixed`, `2 = Guitar`)
  - `+21 (0x15)`: **`NTT` (Note Transposition Table)** (`0 = Bypass`, `1 = Melody`, `2 = Chord`, `3 = Bass`, `4 = Melodic Minor`, etc.)
  - `+24 (0x18)`: `noteLowLimit` (`Note Low`)
  - `+25 (0x19)`: `noteHighLimit` (`Note High`)
  - `+26 (0x1A)`: **`RTR` (Retrigger Rule)** (`0 = Stop`, `1 = Pitch Shift`, `2 = Pitch Shift to Root`, `3 = Retrigger`, `4 = Retrigger to Root`, `5 = Note Generator`)
- **Leitura Especial do `Ctb2` (`0x0AF9D5..0x0AFAEB`) e `Cntt` (`0x0AEFCA`)**:
  - Quando a sub-seção é **`Ctb2`** (`SFF2`), o `vArranger2` lê a zona principal (`Main` em `+28`, `+29`, `+30`, `+31`):
    - `+28 (0x1C)`: `NTR` (`0 = Transposition`, `1 = Fixed`, `2 = Guitar`)
    - `+29 (0x1D)`: `NTT` com **máscara do bit 7 (`& 0x80` = `ldc.i4 128` em `0x0AF9ED` e `0x0AFA83`)** indicando a flag **`Bass On`** do SFF2, e os bits `0..6` (`& 0x7F`) indicando o código `NTT` (`0..10`)!
    - `+30 (0x1E)`: `highKey`
    - `+31 (0x1F)`: `noteLowLimit` / `noteHighLimit`
  - E quando existe um chunk **`Cntt`** (`0x0AEFCA`), ele sobrescreve o `NTT` e a flag `Bass` (bit 7 = `0x80`) da pista correspondente!

### Trace MSIL Extraído Diretamente do Binário do `vArranger2` (`0x0AEF70..0x0AFC00`):
```text
0x0aef77: ldc.i4.4
0x0aef7c: ldstr      'Sdec'
0x0aef81: ldc.i4.0
0x0aef82: call       token=0x0a00005f
0x0aef87: ldc.i4.0
0x0aef91: call       token=0x06001379
0x0aef96: callvirt   token=0x0600106f
0x0aef9d: ldstr      'Ctab'
0x0aefa2: ldc.i4.0
0x0aefa3: call       token=0x0a00005f
0x0aefa8: ldc.i4.0
0x0aefad: ldstr      'Ctb2'
0x0aefb2: ldc.i4.0
0x0aefb3: call       token=0x0a00005f
0x0aefb8: ldc.i4.0
0x0aefbb: or
0x0aefc3: callvirt   token=0x06001071
0x0aefca: ldstr      'Cntt'
0x0aefcf: ldc.i4.0
0x0aefd0: call       token=0x0a00005f
0x0aefd5: ldc.i4.0
0x0aefdd: callvirt   token=0x06001072
0x0af00a: ldc.i4.1
0x0af00c: and
0x0af011: ldsfld     field=0x0a000027
0x0af017: ldc.i4.0
0x0af021: ldc.i4.0
0x0af02b: ldc.i4.4
0x0af02c: call       token=0x06001379
0x0af031: ldstr      'MTrk'
0x0af036: ldc.i4.0
0x0af037: call       token=0x0a00005f
0x0af03c: ldc.i4.0
0x0af044: ldfld      field=0x040007ec
0x0af050: ldc.i4.1
0x0af053: ldc.i4.2
0x0af056: ldc.i4.5
0x0af057: call       token=0x0a0001a4
0x0af060: ldc.i4.5
0x0af061: stfld      field=0x040007ec
0x0af067: ldfld      field=0x040007ec
0x0af074: ldc.i4.2
0x0af077: ldc.i4.5
0x0af07a: ldc.i4.1
0x0af07f: ldc.i4.4
0x0af084: call       token=0x06001377
0x0af08c: ldc.i4.4
0x0af095: ldc.i4.0
0x0af09f: ldc.i4     239 (0xef)
0x0af0a6: ldc.i4.0
0x0af0a9: ldc.i4.1
0x0af0ab: and
0x0af0b0: ldsfld     field=0x0a000027
0x0af0ba: ldc.i4.s   127 (0x7f)
0x0af0bd: ldc.i4.4
0x0af0c6: ldc.i4.s   16 (0x10)
0x0af0c8: div
0x0af0ce: ldc.i4.s   16 (0x10)
0x0af0d5: ldc.i4.1
0x0af0df: ldc.i4.1
0x0af0e4: ldc.i4.s   12 (0x0c)
0x0af0ea: ldc.i4.s   13 (0x0d)
0x0af0ee: or
0x0af0f1: ldc.i4.0
0x0af0fd: ldc.i4.1
0x0af104: ldc.i4     240 (0xf0)
0x0af112: ldc.i4.1
0x0af115: ldc.i4.0
0x0af11c: callvirt   token=0x06001073
0x0af125: ldc.i4.1
0x0af127: ldc.i4.1
0x0af12a: and
0x0af133: ldc.i4.0
0x0af136: call       token=0x0a00018d
0x0af13d: ldc.i4.0
0x0af13e: ldc.i4.0
0x0af13f: call       token=0x06001379
0x0af14a: ldc.i4.0
0x0af14d: ldc.i4.0
0x0af150: ldc.i4.0
0x0af155: ldstr      ' - STOP - Please send this file to expert@varranger.fr'
0x0af15a: call       token=0x0600138b
0x0af163: stfld      field=0x040007da
0x0af16c: stfld      field=0x040007d9
0x0af175: stfld      field=0x040007db
0x0af17e: stfld      field=0x040007dc
0x0af187: stfld      field=0x040007dd
0x0af18f: stfld      field=0x040007de
0x0af197: stfld      field=0x040007df
0x0af1a0: stfld      field=0x040007e0
0x0af1a9: stfld      field=0x040007e1
0x0af1b2: stfld      field=0x040007e2
0x0af1bc: stfld      field=0x040007d8
0x0af1c5: stfld      field=0x040007d7
0x0af1cb: ldfld      field=0x040007ec
0x0af1d2: ldc.i4.1
0x0af1d5: ldc.i4.2
0x0af1d8: ldc.i4.5
0x0af1dd: callvirt   token=0x06001051
0x0af1e2: callvirt   token=0x0a00022c
0x0af1e9: ldc.i4.1
0x0af1fb: ldc.i4.1
0x0af205: ldc.i4.1
0x0af20c: callvirt   token=0x06001073
0x0af215: ldc.i4.1
0x0af217: ldc.i4.1
0x0af21a: and
0x0af223: ldc.i4.0
0x0af226: call       token=0x0a00018d
0x0af22d: ldc.i4.0
0x0af22e: ldc.i4.0
0x0af22f: call       token=0x06001379
0x0af23a: ldc.i4.0
0x0af23d: ldc.i4.0
0x0af240: ldc.i4.0
0x0af244: ldc.i4.1
0x0af24c: callvirt   token=0x06001073
0x0af262: ldc.i4     255 (0xff)
0x0af286: callvirt   token=0x0a000261
0x0af28c: ldsfld     field=0x0a000027
```

---

## 5. Como Implementar o Sistema Dual ("Motor Yamaha" + "Motor Korg Pa") no Seu App

Com base na engenharia reversa completa do **One Man Band 10/11/12 (`jmseq.dll`)** e do **vArranger2 (`vArranger2_unpacked-cleaned.Patched.exe`)**, o seu aplicativo pode oferecer uma chave seletora de **Motor de Arranjo (`Arranger Engine Mode`)**:

1. **MODO 1: MOTOR YAMAHA (`CASM SFF1/SFF2 + OMB Humanizer`)**:
   - Usa as regras estritas do chunk `CASM` (`Ctab`/`Ctb2`/`Cntt`), onde a pista de Baixo (`NTT = 3` ou bit `0x80` ativo em `Ctb2`/`Cntt`) aplica a tabela harmônica `NTT = 3` + `WalkBass` + `Humanizer 5 Eixos`.
2. **MODO 2: MOTOR KORG Pa-SERIES (`Korg Pa Parallel Bass + Voice Leading + BassToLowest`)**:
   - **Para a Pista de Baixo (`Bass`)**:
     - Em vez de remodelar todas as notas pela matriz rígida `CMaj7` da Yamaha, aplica a **Transposição Paralela Inteligente da Korg (`Korg Parallel NTT`)**:
       - Desloca o riff de baixo inteiro pelo intervalo exato da nova Tônica (`deltaRoot = targetRoot - sourceRoot`).
       - Corrige cirurgicamente apenas o **3º grau** (`+4 <-> +3` semitons conforme o acorde alvo seja Maior ou Menor/Diminuto), o **5º grau** (`+7 -> +6` em acordes `dim`/`m7b5` ou `+8` em `aug`) e o **7º grau** (`+11 -> +10` em acordes com `7ª menor` / dominante).
       - Aplica o **`Korg Wrap-Around Point`** (padrão `E1 = MIDI 28` ou configurável por estilo): se a nota transposta cair abaixo do `Wrap Point`, soma `+12` semitons; se passar de `C3 = MIDI 60`, subtrai `-12` semitons, mantendo a melodia do baixo sempre encorpada na região grave ideal do Pa4X/Pa5X.
       - Suporta **`BassToLowest` (Inversão de Baixo em Tempo Real)**: se o acorde for invertido na mão esquerda (ex.: `C/E` ou `G/B`), a nota fundamental do tempo forte (`beat 1`) do baixo crava a nota mais grave pressionada pelo músico, enquanto as notas de passagem continuam caminhando na escala do acorde!
   - **Para as Pistas de Acompanhamento (`Chord 1..5 / Pad / Strings / Brass`)**:
     - Aplica o **`Korg Voice Leading (Close Voicing)`**: mantém as notas comuns entre o acorde anterior e o novo acorde na mesma oitava (movendo cada voz pelo menor caminho em semitons dentro da janela `[noteLowLimit..noteHighLimit]`), evitando aqueles saltos bruscos de bloco inteiro quando você muda de `C` para `F` ou `G7`!
