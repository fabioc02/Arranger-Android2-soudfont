# APK Pronto para Instalar (`ArrangerPro-Ready.apk` — 20,7 MB)

O exportador de ZIP do AI Studio zera arquivos com extensão `.apk` porque tenta decodificá-los como texto UTF-8. Para contornar isso com 100% de segurança, esta pasta contém o APK completo (`20.701.106 bytes`, SHA-256 `968574e80d313baa2e6cf5299494ada5f5c898f1150bb2466b4a82cb30232a34`) em dois formatos que o exportador preserva integralmente:

## Opção 1 — Apenas Renomear (Mais Rápido)
O arquivo **`ArrangerPro-Ready-RENOMEAR-PARA-APK.wav`** é o APK binário original com extensão `.wav` (a mesma usada na pasta `soundfonts/`).
- Basta renomear de:
  `ArrangerPro-Ready-RENOMEAR-PARA-APK.wav`
- Para:
  `ArrangerPro-Ready.apk`

## Opção 2 — Decodificar o Base64 ASCII no Terminal (Kali Linux / Linux)
Caso queira reconstruir a partir do arquivo de texto ASCII puro (`ArrangerPro-Ready.apk.b64`), rode no terminal dentro da pasta `apk_pronto`:

```bash
base64 -d ArrangerPro-Ready.apk.b64 > ArrangerPro-Ready.apk
```
