# Firma fija del APK (obligatoria en CI)

Toda APK **release** generada por GitHub Actions debe firmarse con este certificado:

| Algoritmo | Fingerprint |
|-----------|-------------|
| **SHA-1** | `69:15:5C:1F:5D:D1:3B:90:16:01:A1:D6:20:39:97:4C:71:DA:D9:87` |
| **SHA-256** | `13:1A:C8:4A:42:40:B0:AD:92:1C:A7:00:F0:DB:D9:98:4B:75:54:FB:99:F4:0F:96:C9:7F:08:E9:5C:AC:95:2A` |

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
