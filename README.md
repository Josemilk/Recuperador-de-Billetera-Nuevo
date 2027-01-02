# Recuperador de Billetera (Seed Recovery)

Aplicación Android para **generar y validar frases BIP-39**, derivar direcciones asociadas y **consultar saldos en blockchain** (sin inventar resultados).

## Qué hace

- Genera combinaciones de frases a partir de palabras conocidas o packs BIP-39.
- Valida checksum BIP-39 (no basta con que las palabras estén en la lista).
- Deriva direcciones prioritarias **BIP-44** (BTC, LTC, DOGE, BCH, ETH, TRX, etc.).
- Consulta saldos con endpoints públicos por cadena (`BlockchainApiClient` + providers).
- Muestra solo fondos con **saldo confirmado > 0**; errores de red no se presentan como cero.
- Buscador de coincidencias frase ↔ dirección, catálogo exportable, historial multi-cadena.
- Consultas en segundo plano con *Foreground Service* y checkpoint al pausar.

## Cadenas soportadas

| Símbolo | Derivación prioritaria | Consulta |
|---------|------------------------|----------|
| BTC | BIP44 `m/44'/0'/0'/0/0` (fallback BIP84/49 si falla la consulta) | mempool.space · blockstream.info |
| LTC | BIP44 coin 2 | litecoinspace · Blockchair |
| DOGE | BIP44 coin 3 | BlockCypher |
| BCH | BIP44 coin 145 CashAddr | Blockchair |
| ETH / USDT ERC-20 | BIP44 coin 60 | publicnode · llamarpc |
| TRX / USDT TRC-20 | BIP44 coin 195 | TronGrid |
| ETC, Arbitrum, Solana | rutas estándar | RPC / providers |

## Firmas de la APK release

Certificado de firma usado en CI (alias `Milka_1986`):

| Algoritmo | Fingerprint |
|-----------|-------------|
| **SHA-1** | `94:6F:93:CA:CA:A1:E0:D8:0B:8E:B2:67:B6:66:2D:52:30:D9:04:34` |
| **SHA-256** | `CF:44:50:5C:BE:72:37:20:23:93:39:A8:B6:9D:A4:00:8F:94:DF:32:23:3D:A2:AB:75:F2:2F:40:71:46:E4:0C` |

Secrets de Actions: `KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`, `KEY_ALIAS`.

Artefacto CI: **SeedRecovery-release-signed** (tras `assembleRelease` en la rama `main`).

## Build

```bash
./gradlew assembleDebug
./gradlew assembleRelease   # requiere keystore / env de CI
```

Workflow: `.github/workflows/build-apk.yml` (push a `main` o `workflow_dispatch`).

## Aviso

Herramienta de recuperación / auditoría de frases propias. No garantiza encontrar fondos. Las APIs públicas pueden limitar o fallar; un error nunca debe interpretarse como saldo cero.
