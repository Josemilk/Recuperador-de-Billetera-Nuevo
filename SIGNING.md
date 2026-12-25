# Firma fija del APK

La APK de **release** debe firmarse siempre con el mismo certificado:

| Algoritmo | Fingerprint |
|-----------|-------------|
| **SHA-1** | `69:15:5C:1F:5D:D1:3B:90:16:01:A1:D6:20:39:97:4C:71:DA:D9:87` |
| **SHA-256** | `13:1A:C8:4A:42:40:B0:AD:92:1C:A7:00:F0:DB:D9:98:4B:75:54:FB:99:F4:0F:96:C9:7F:08:E9:5C:AC:95:2A` |

El workflow de GitHub Actions **verifica** estos valores. Si el keystore no produce exactamente esos fingerprints, el job falla.

## Configurar secrets (obligatorio para release firmada)

En el repo de GitHub → **Settings → Secrets and variables → Actions → New repository secret**:

1. **KEYSTORE_BASE64**  
   Contenido del archivo `.jks` / `.keystore` en Base64:

   ```bash
   # Linux / macOS
   base64 -w0 tu-keystore.jks > keystore.b64
   # macOS (sin -w0):
   base64 -i tu-keystore.jks | tr -d '\n' > keystore.b64
   ```

   Copia el contenido de `keystore.b64` al secret.

2. **STORE_PASSWORD** — contraseña del keystore  
3. **KEY_PASSWORD** — contraseña de la key  
4. **KEY_ALIAS** (opcional) — por defecto `upload`

## Comprobar fingerprints de tu keystore

```bash
keytool -list -v -keystore tu-keystore.jks -alias upload
```

Deben coincidir con la tabla de arriba.

## Qué genera el workflow

- **Siempre**: APK **debug** (artefacto `SeedRecovery-debug`)
- **Si hay secrets**: APK **release firmada** (artefacto `SeedRecovery-release-signed`)

Descarga los artefactos en la pestaña **Actions** del run correspondiente.
