# Firma fija del APK (obligatoria en CI)

Toda APK **release** generada por GitHub Actions debe firmarse con este certificado:

| Algoritmo | Fingerprint |
|-----------|-------------|
| **SHA-1** | `94:6F:93:CA:CA:A1:E0:D8:0B:8E:B2:67:B6:66:2D:52:30:D9:04:34` |
| **SHA-256** | `CF:44:50:5C:BE:72:37:20:23:93:39:A8:B6:9D:A4:00:8F:94:DF:32:23:3D:A2:AB:75:F2:2F:40:71:46:E4:0C` |

El workflow **falla** si:

1. Faltan secrets `KEYSTORE_BASE64`, `STORE_PASSWORD` o `KEY_PASSWORD`
2. El keystore no produce exactamente esos fingerprints
3. La APK release firmada no coincide al verificar con `keytool -printcert`

## Secrets

| Secret | Descripción |
|--------|-------------|
| `KEYSTORE_BASE64` | `.jks` en Base64 (`base64 -w0 keystore.jks`) |
| `STORE_PASSWORD` | Password del keystore |
| `KEY_PASSWORD` | Password de la key |
| `KEY_ALIAS` | Opcional (default `upload`) |

## Comprobar localmente

```bash
keytool -list -v -keystore tu.jks -alias upload
keytool -printcert -jarfile app-release.apk
```
