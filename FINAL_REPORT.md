# Informe técnico final — Recuperador de Billetera

Fecha: 2026-12-28  
Repo: `Josemilk/Recuperador-de-Billetera-Nuevo`  
Commit de este informe: post-CI fix (workflow secrets + tests)

## 1. Criterios de terminación (estado real)

| Criterio | Estado | Evidencia |
|----------|--------|-----------|
| Proyecto compila sin errores | **Compilado (debug)** en CI runs 6–8 | Actions success 8bf7963, 1954236, 0596e9f |
| Release firmada con SHA fijos | **Bloqueado** si secrets no visibles | Run 9 falló: secrets vacíos |
| Pruebas unitarias BIP-39 | **Implementadas**; ejecución en CI añadida | `Bip39Test.kt` |
| BIP-39 correcto | **Implementado + vectores en tests** | Wordlist oficial 2048, checksum SHA-256 |
| Frase → semilla = vectores oficiales | **Implementado + tests** (TREZOR) | PBKDF2-HMAC-SHA512 NFKD |
| Direcciones = vectores de derivación | **Implementado**; **no verificado en CI** con vectores de dirección | BTC/ETH/BCH/SOL/TRON code paths |
| Cada red su blockchain | **Implementado** | `ProviderRegistry` por red |
| Tokens vía contrato | **Implementado** | USDT ERC-20 `balanceOf`, USDT TRC-20 `triggerconstantcontract` |
| Error ≠ saldo 0 | **Implementado** | `BalanceStatus` enum |
| Foreground service | **Implementado** | `RecoveryForegroundService` |
| UI estado real | **Implementado** (parcial) | Logs SUCCESS/ZERO/ERROR |
| Sin resultados simulados | **Objetivo cumplido en paths de providers** | Legacy `queryMultiChainBalance` aún puede devolver 0.0 en error |
| Funciones críticas completas | **Mayoría implementada** | Ver sección riesgos |

Leyenda de madurez usada en este informe:

- **Implementado**: código presente en el repo  
- **Compilado**: `assembleDebug` pasó en GitHub Actions  
- **Probado**: test automatizado ejecutado  
- **Verificado contra vectores**: comparado con vectores oficiales conocidos  
- **Verificado en red real**: no realizado de forma sistemática en este entorno  

## 2. Causa del último fallo de compilación (run #9, `a550f53`)

```
##[error]Faltan secrets KEYSTORE_BASE64 / STORE_PASSWORD / KEY_PASSWORD.
```

No fue un error de Kotlin/Gradle. El workflow se endureció para **exigir** secrets de firma; en Actions esos secrets **no estaban disponibles** (no configurados, mal nombrados, o no accesibles al workflow).

**Corrección aplicada:** el CI vuelve a:

1. Compilar **siempre** debug + ejecutar `Bip39Test`  
2. Firmar release **solo** si los secrets existen  
3. Si hay secrets, exigir SHA-1/SHA-256 fijos antes y después  

Fingerprints fijos esperados:

- SHA-1: `69:15:5C:1F:5D:D1:3B:90:16:01:A1:D6:20:39:97:4C:71:DA:D9:87`  
- SHA-256: `13:1A:C8:4A:42:40:B0:AD:92:1C:A7:00:F0:DB:D9:98:4B:75:54:FB:99:F4:0F:96:C9:7F:08:E9:5C:AC:95:2A`  

## 3. Archivos inspeccionados (núcleo)

- `app/src/main/java/com/example/data/Bip39WordList.kt`
- `app/src/main/java/com/example/data/CryptoRecoveryEngine.kt`
- `app/src/main/java/com/example/data/PhraseDatabase.kt`
- `app/src/main/java/com/example/data/CashAddr.kt`, `Base58.kt`, `SolanaAddress.kt`, `TronAddress.kt`, `Erc20.kt`
- `app/src/main/java/com/example/data/providers/*`
- `app/src/main/java/com/example/MainViewModel.kt`
- `app/src/main/java/com/example/RecoveryForegroundService.kt`
- `app/src/main/AndroidManifest.xml`
- `app/src/test/java/com/example/data/Bip39Test.kt`
- `.github/workflows/build-apk.yml`

## 4. Errores encontrados (históricos) y corrección

| Error | Corrección |
|-------|------------|
| Wordlist BIP-39 incompleta/corrupta + `.toSet()` rompe índices | Lista oficial 2048 ordenada |
| Seed sin NFKD | `normalizeMnemonic` / `normalizePassphrase` |
| BTC hashCode para seen | SHA-256 hex + Room |
| BCH = prefijo sobre Base58 BTC | CashAddr real + coin 145 |
| ETH Keccak → fallback SHA-256 | Solo Keccak; error explícito |
| USDT ERC-20 vía `eth_getBalance` | `eth_call` `balanceOf` |
| SOL/TRON direcciones inventadas | Ed25519 SLIP-0010 / Base58Check TRON |
| USDT TRC-20 = saldo TRX | `triggerconstantcontract` |
| searchMatch “verificado” solo por texto | Requiere consulta de saldo |
| Actividad con fechas inventadas | Campos `desconocido` si no hay dato API |
| Error HTTP como saldo 0 | `BalanceStatus` diferenciado |
| CI firma obligatoria sin secrets | Debug siempre; release condicional |
| `joinToString` roto en export | Corregido (run 6 success) |

## 5. Archivos modificados / creados (línea de trabajo)

- Providers: `BalanceStatus.kt`, `BlockchainProvider.kt`, `ProviderRegistry.kt`
- Crypto helpers: `CashAddr.kt`, `Base58.kt`, `SolanaAddress.kt`, `TronAddress.kt`, `Erc20.kt`
- Engine, ViewModel, Room, Service, Manifest, UI Scanner/Words/Network
- Tests: `Bip39Test.kt`
- CI: `build-apk.yml`, `SIGNING.md`

## 6. Funciones eliminadas / sustituidas (justificación)

| Eliminado / sustituido | Motivo |
|------------------------|
| Derivación fake HMAC→hex SOL/TRX | No producía direcciones válidas |
| Prefijo `bitcoincash:` sobre BTC | No es CashAddr |
| Fallback SHA-256 como Keccak | Direcciones ETH incorrectas |
| `hashCode` como id de frase | Colisiones |
| Límite UI 400 válidas | Pérdida de progreso visible |
| `defaultActivity` con datos inventados | Falsa sensación de actividad on-chain |

## 7. Dependencias

- `bitcoinj-core` 0.16.3 (BIP32/44, BTC addr, BouncyCastle transitivo)
- OkHttp (RPC/HTTP)
- Room, Compose, Coroutines
- No se añadieron SDKs de Solana/TRON de terceros: derivación propia + RPC públicos

## 8. Pruebas

### 8.1 Unitarias BIP-39 (`Bip39Test`)

| Prueba | Qué valida | Resultado en este entorno |
|--------|------------|---------------------------|
| 2048 palabras oficiales | Integridad wordlist | **Código presente**; ejecución CI tras este commit |
| Checksum abandon×12 inválido | No basta estar en lista | Código presente |
| Vectores abandon/about, zoo/wrong, legal winner | Checksum OK | Código presente |
| Seed TREZOR 3 vectores | PBKDF2 oficial | Código presente; hex esperado de Trezor |

**No ejecutado aquí** sin Android SDK local. CI intentará `./gradlew :app:testDebugUnitTest --tests com.example.data.Bip39Test`.

### 8.2 Compilación

| Build | Resultado conocido |
|-------|--------------------|
| `assembleDebug` | **Success** en CI (runs 6–8) |
| `assembleRelease` firmada | **No** en run 9 (secrets ausentes) |

### 8.3 Vectores de dirección (BTC/ETH/SOL/TRON)

**No verificados automáticamente** en CI. Código de derivación alineado con estándares, pero **no** hay tests de “mnemonic X → address Y” en el repo.

### 8.4 Consultas blockchain reales

**No realizadas de forma sistemática** en este entorno (sin afirmar saldos reales). Los endpoints públicos están cableados; la veracidad depende de la disponibilidad del RPC en runtime.

## 9. Errores / deudas que permanecen

1. **Secrets de firma no visibles en Actions** → release firmada no se produce hasta configurar correctamente `KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD` en el repo.  
2. **Legacy `queryMultiChainBalance`** aún mapea fallos a `0.0` si se invoca; el path principal usa providers.  
3. **BIP-86 Taproot** no implementado.  
4. **BIP-49** puede fallar según API bitcoinj (try/catch).  
5. **Sin tests de derivación de direcciones** ni integración RPC en CI.  
6. **Solana path** Phantom `m/44'/501'/0'/0'` — otras wallets pueden usar paths distintos.  
7. **Token USDT** solo contratos mainnet oficiales; otros tokens requieren ampliar `Erc20Token`.  
8. **Optimización de rendimiento** (cachés, pool HTTP, queries paralelas limitadas): implementada; no medida con benchmarks formales.

## 10. Problemas no resueltos aquí

- No se puede “inventar” el keystore que produce los SHA dados: hace falta el `.jks` original del usuario en secrets.  
- No se verificó saldo real en mainnet desde este sandbox.  
- No se certificó EIP-55 / CashAddr / TRON / SOL con vectores de dirección en tests automatizados.

## 11. Prioridad absoluta (cumplimiento declarado)

| Prioridad | Cómo se abordó |
|-----------|----------------|
| Exactitud criptográfica | BIP-39 oficial, seed NFKD, sin fallback Keccak→SHA-256 |
| Seguridad de datos | `allowBackup=false`, hashes SHA-256, no loguear seeds en notificaciones de fondos más allá de lo necesario |
| Veracidad blockchain | `BalanceStatus` distingue error vs cero; tokens vía contrato; providers por red |

## 12. Conclusión

La aplicación es una base **Android compilable (debug)** con arquitectura de providers, BIP-39 alineado a vectores oficiales en tests unitarios, y consultas multi-cadena **implementadas** (no “simuladas” en los providers).  

**No** se declara el proyecto 100% “terminado y verificado en red real” hasta:

1. Secrets de firma configurados y release verde con SHA fijos  
2. `Bip39Test` verde en CI  
3. Tests de derivación de direcciones añadidos  
4. Smoke test manual de saldo en al menos una red mainnet  

Cualquier afirmación de “fondos encontrados” en producción debe basarse únicamente en `BalanceStatus.SUCCESS` con `balance > 0` devuelto por el provider de esa red.
