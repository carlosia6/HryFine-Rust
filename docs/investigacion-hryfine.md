# HryFine (com.lianhezhuli.hyfit) — investigación para reemplazo libre en Rust/Tauri

Fecha: 2026-12-14
APK analizado: `apk/hryfine-3.8.26.apk` (versionCode 229, targetSdk 36, minSdk 24)
Teléfono: Infinix GT 30 Pro (`Infinix_X6873`)
Reloj emparejado: `Smartwatch` — BLE `41:42:4F:76:D9:F7` (sufijo `D9:F7`), BR/EDR `D9:A2`

## 1. Qué se confirmó en la app oficial

- La pantalla de inicio muestra un anuncio en vídeo dentro de HryFine ("Belleza con Maquillaje"), confirmando publicidad en la UI.
- SDKs de anuncios empaquetados: AppLovin MAX, IronSource/LevelPlay, Vungle y Google Mobile Ads.
- Telemetría: Firebase/Google Analytics y APMInsight de Tencent (`libapminsighta.so`, `libapminsightb.so`).
- Permisos invasivos solicitados: `READ_SMS`, `RECEIVE_SMS`, `READ_CALL_LOG`, `READ_CONTACTS`, `AD_ID`, `ACCESS_ADSERVICES_*`, ubicación, cámara, etc.
- Protección de código: `libpglarmor.so`, `libnms.so`, `libabpartool.so` (ofuscación/VMP).

## 2. Protocolo BLE del reloj

### Canales GATT

| UUID | Uso observado / documentado |
|---|---|
| `6E400001-B5A3-F393-E0A9-E50E24DCCA9F` | Servicio principal (estilo Nordic UART, termina en `9F`) |
| `6E400002-...-9F` | RX: escritura host → reloj |
| `6E400003-...-9F` | TX: notificaciones reloj → host |
| `0000FF00-...-9B34FB` | Servicio OTA / transferencia de archivos (esferas, contactos) |
| `0000FF01-...` | OTA notify/lectura ACK |
| `0000FF02-...` | OTA escritura |
| `0000FF03-...`, `0000FF04-...` | OTA RX cmd/dat en `SampleGattAttributes` |
| `0000180A-...`, `2A26/2A27/2A28` | Device Information (algunos relojes lo reutilizan) |
| `0000180F-...`, `2A19` | Batería estándar |

### Trama normal (NUS)

```
DF lenHi lenLo CKSUM cat 01 sub payHi payLo payload...
```

- `len = payloadLen + 5` (big-endian).
- `CKSUM = suma de todos los bytes excepto el propio byte 3, mod 256`, insertado en offset 3.
- `cat` = grupo de comando; `sub` = comando.
- Los comandos sin payload llevan `payHi=0, payLo=0`.

Respuesta/ACK:

```
FD 00 05 CKSUM cat key auxHi auxLo status
```

- `status = 01` indica éxito.
- Los DF recibidos del reloj deben confirmarse con ACK; si no, el reloj deja de enviar.

### Comandos conocidos (categorías `02`, `05`, `0F`, `19`, etc.)

- `02/01` ajustar hora; `02/02` alarma; `02/0B` buscar/vibrar; `02/0D` LED de pulso; `02/0E` presión; `02/11` llamada entrante; `02/12` notificación; `02/1A` formato 12/24h; `02/1B` unidades; `02/1C` SpO2; `02/1D` clima; `02/21` recordatorio de agua.
- `05/01` sincronizar historial; `05/02` pasos 15 min; `05/04` frecuencia cardiaca; `05/09` sueño; `05/0A` totales de hoy; `05/0C` pasos en tiempo real; `05/0F` modos deporte; `05/10` entrenamientos.
- `0F/01` listar esferas instaladas; `0F/03` seleccionar esfera (recibe el código hex); `0F/0A` actualizar código de esfera.
- `19/00` leer capacidades; `F3/00` versión/proyecto; `03/00` vincular; `04/00` desvincular.
- `0C/xx` eventos del reloj (botones de música/cámara).

Referencias cruzadas: `polosmart-pbs163-ble` (MIT) y `bandbridge` (MIT) documentan y verifican estos comandos en hardware compatible; `Jieli-watch-research` aporta el detalle de ACK y límites de esferas.

### Datos de capacidades que usa la tienda

La app obtiene de la respuesta de características (`readFeatures` en `NotifyWriteUtils`):

- `deviceResolutionRatio`: nibble bajo de un byte (0–15) → se envía como `rid`.
- `deviceScreenShape`: nibble bajo de otro byte (0–15) → se envía como `shape` (la API exige `shape > 0`).
- `is8Bytes`: bit booleano → `PlatformUtils.getFormatId()` devuelve `"8"` si es true, si no `"2"` → `format_id`.
- `codeFormat`, `is565Bmp`, `binPreviewFlag`, etc. definen el formato de imagen de la esfera.

**Pendiente:** confirmar para este reloj concreto `rid`, `shape` y `format_id` (leyendo `19/00` o `F3/00` desde un cliente propio). La app oficial los tiene en memoria; no se pudieron leer de preferencias sin root.

## 3. Firma y API de la tienda de esferas

Base: `https://dial.lhzl666.com/api/`

Parámetros públicos (`Constans.getPubQueryMap()`):

- `appid=hfa6481b99d`
- `bundle_id=3`
- `lang=<idioma del sistema>`
- `nonce=<aleatorio 0..999999>`
- `timestamp=<epoch en segundos>`

Firma (`SignUtils.getSign`, clave embebida `5317efb0d5949ae2144d3c8040cafdbb`):

1. Añadir `timestamp`.
2. Si el flag de login es true, añadir `authcode` (vacío si no hay sesión; se omite al firmar).
3. Ordenar las claves del mapa alfabéticamente.
4. Concatenar `clave=valor&` omitiendo valores vacíos o `"0"`.
5. Añadir `key=<clave>` y calcular MD5.
6. El resultado se envía **en mayúsculas** (`HexUtil.encodeHexStr(bytes, false)` usa dígitos en mayúscula).

Endpoints relevantes (Retrofit `Request`):

| Método | Endpoint | Uso |
|---|---|---|
| GET | `dial/get_list` | Lista de esferas de la tienda |
| GET | `dial/get_detail` | Detalle de una esfera y URL del `.bin` |
| GET | `dial_local/get_list` | Detalle de esferas locales por `local_code` |
| GET | `order/get_onwer_dials` | Esferas compradas por el usuario (typo original) |
| GET | `order/get_owner_detail` | Detalle de esfera adquirida |
| GET | `order/del_owner` | Eliminar esfera del usuario |
| POST | `order/create_order_by_now` | Crear pedido |
| POST | `pay_predeposit/pay_order` | Pago con saldo |
| POST | `census/add_dial_down` | Estadística de descargas (telemetría) |
| GET | `https://ota.lianhezhuli.com/api/hry/get_update` | Actualización de firmware/app |
| GET | `https://dial.lhzl666.com/api/` + `advert_config/...`, `advert_census/...` | Configuración/telemetría de anuncios |

Prueba real (2026-12-14) con `rid=1`, `shape=1`, `format_id=2`, `feature=1F`, `is_payment=1`, `page=1`, `limit=10`:

- `code: "success"`, `total: 538`, `last_page: 54`.
- Hay esferas gratuitas (`price: "0.00"`), p. ej. id 72 "8570" (alias "Ray", 50069 bytes) y id 58 "8170" (alias "Maze", 32229 bytes).
- `rid=1, shape=2`: 185 esferas. `rid=3, shape=1`: 305. `rid=2`: 0. Confirma que `rid`/`shape` filtran el catálogo.
- `dial/get_detail` devolvió HTTP 403 con página de WAF ("sitio bloqueado") usando el mismo cliente que `get_list`; hay que revisar cabeceras/cookies o el orden/params exactos antes de integrar la descarga.

Notas legales/éticas: el catálogo pertenece a su operador; para la app propia conviene descargar solo las esferas gratuitas que el usuario elija, no reasignar cuentas ni eludir pagos, y ofrecer importación de archivos propios. El tráfico de la app oficial no debe capturarse con datos de terceros.

## 4. Flujo de subida de esfera al reloj (según la app)

1. `DialDetailActivity` / `OwnerDialDetailActivity` obtienen el archivo (normalmente `.bin`, texto codificado en base64; la app usa `StringUtils.decodeInfo()` + `Base64Utils.decodeToBytes()` o `getFileBuffer`).
2. Crean `OTAUtils(context, 5, 1, bytes, "", false)` → `mainCommandId=5`, `secondCommandId=1` (esfera).
3. Activan notificación en `OTAServerUuid`/`OTANotifyUuid` (FF00/FF01), piden MTU 185 y notificaciones en `6E400001`/`6E400003`.
4. `OTAUtils` divide el archivo en bloques y los envía con cabecera `0xD6` por `FF02`; los ACK llegan por `FF01` (`0xD5 ...`); al final envía dos tramas CRC (`CommandUtils.getCRCBytes`).
5. Tras la subida, se selecciona la esfera con `SettingIssuedUtils.setWatchFace(código)` (`0F/03`) y/o `setUpdateDialCode` (`0F/0A`).
6. También existe `isSupportWatchFaceCustomize` / `setCustomWatchFace` (`0F/03` con payload de 11 bytes) y `setCustomWatchFace8` (payload de 17 bytes) para esferas personalizadas.

**Pendiente:** reconstruir byte a byte `OTAUtils.sendData` y `CommandUtils.getCRCBytes` (fácil con el dump de `classes5.dex` ya generado) y validar con una esfera gratuita en el reloj, haciendo copia de la esfera original. No se ha escrito nada en el reloj todavía.

## 5. Proyectos abiertos útiles

- `https://github.com/jsphu/polosmart-pbs163-ble` — MIT. Protocolo NUS/DF-FD, comandos de salud y settings, verificado en PBS163.
- `https://github.com/kereemsunay/bandbridge` — MIT. Misma familia, parsers de salud, ACK framing, app React Native/Health Connect.
- `https://github.com/develmts/Jieli-watch-research` — investigación de reloj con HryFine/LaxasFit; UUIDs, consultas, límites de esferas. **Sin licencia** para reutilizar código; usar solo como referencia.
- `https://github.com/InsertX2k/hryfine_ultra3_com_protocol` — protocolo Ultra 3 (NUS + OTA FF00); revisar licencia antes de reutilizar.
- `https://github.com/harry-leon/hryfine-livwell-frost-mod` — mod Smali de HryFine para quitar anuncios/desbloquear salud; no es código reutilizable, pero confirma qué comprobaciones hacen.

## 6. Arquitectura propuesta (Rust + Tauri v2 para Android)

### Principios

- Sin cuenta obligatoria, sin publicidad, sin Firebase/AppsFlyer/APM, sin permisos de SMS/llamadas/contactos salvo que el usuario activenotificaciones o contactos.
- La app solo usa red para: catálogo de esferas gratuitas (opcional) y clima (opcional, con proveedor configurable). Todo lo demás BLE/local.
- Base de datos local SQLite (historial de salud, esferas descargadas, ajustes).

### Capas

```
┌────────────────────────────────────────────┐
│  UI Tauri v2 (TypeScript/HTML/CSS ligero)  │
│  usa WebView del sistema                   │
└──────────────────┬─────────────────────────┘
                   │ comandos Tauri (JSON)
┌──────────────────▼─────────────────────────┐
│  Núcleo Rust (crate `hryfine-core`)        │
│  - protocolo DF/FD + ACK                  │
│  - comandos de salud/ajustes/notificaciones│
│  - parser de esferas (.bin) y CRC         │
│  - cliente HTTPS con firma MD5            │
│  - SQLite (rusqlite)                      │
└───────┬───────────────────────┬────────────┘
        │ plugin Kotlin         │ reqwest (rustls)
┌───────▼──────────────┐  ┌─────▼──────────────┐
│ Android BLE +        │  │ Tienda de esferas  │
│ notificaciones +     │  │ (solo esferas      │
│ foreground service   │  │ gratuitas / propias)│
└──────────────────────┘  └────────────────────┘
```

- **BLE en Android:** Tauri v2 permite plugins nativos Kotlin. Implementar un plugin pequeño `ble` con `BluetoothGatt`, cola de escritura con ACK, MTU 185, reconexión y `ForegroundService` de tipo `connectedDevice`; exponerlo a Rust mediante `invoke`. `btleplug` no es fiable en Android; mejor el plugin Kotlin propio. El núcleo Rust puede ser compartido con una CLI de escritorio vía `btleplug`.
- **Notificaciones:** `NotificationListenerService` Kotlin que filtra apps permitidas y llama al comando Rust `push_notification`; sin leer SMS.
- **Salud:** lectura BLE y almacenamiento local; exportación opcional a Health Connect mediante plugin Kotlin (sin nube).
- **Tamaño/recursos:** Tauri v2 usa WebView del sistema, el APK ronda unos pocos MB; el núcleo Rust con `opt-level="z"`, `lto=true`, `strip=true`. Evitar WebView pesado, animaciones y SDKs nativos.
- **Permisos Android:** `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `INTERNET` (opcional), `ACCESS_FINE_LOCATION` solo si se necesita escanear en Android < 12; nada de SMS/llamadas/contactos por defecto.

### Estructura de repo sugerida

```
HryFire/
  crates/
    hryfine-core/      # protocolo, tramas, parsers, tienda, DB
    hryfine-cli/       # CLI de escritorio para pruebas (btleplug)
  apps/
    android/           # proyecto Tauri v2 + plugin Kotlin BLE
  docs/
    investigacion-hryfine.md
  tools/
    hryfine_store.py   # prueba de API de tienda (sin cuenta)
```

## 7. Siguientes pasos concretos

1. **Identificar el perfil de pantalla del reloj** (`rid`, `shape`, `format_id`): leer `19/00` con un cliente mínimo; alternativa temporal: permitir elegir perfil en la app.
2. **Probar BLE de solo lectura** con el reloj (sin modificar ajustes): batería, `19/00`, `F3/00`, `0F/01` (esferas instaladas). Validar que la app oficial no está usando el reloj en ese momento o usar una copia.
3. **Descargar una esfera gratuita** y resolver el 403 de `dial/get_detail` (cabeceras, WAF o parámetros). Guardar el `.bin` en local.
4. **Implementar `hryfine-core`** con trama DF/FD, checksum, ACK, time sync, find watch y notificaciones; tests unitarios con tramas conocidas.
5. **Implementar OTA de esferas** (D5/D6/CRC) y probar con la esfera gratuita en el reloj tras respaldar la esfera actual.
6. **UI Tauri** mínima: estado de conexión, batería, pasos/historial, esferas (instaladas + tienda gratuita + archivo local), ajustes.
7. **Endurecer privacidad:** sin telemetría, sin red por defecto salvo tienda/clima, auditoría de permisos y de dependencias.

## 8. Evidencia de esta investigación

- `analysis/classes5/` — 2.307 clases propias descompiladas (dexdump).
- `analysis/api_endpoints.txt` — endpoints Retrofit extraídos con anotaciones.
- `analysis/hryfine-logcat.txt`, `analysis/ui_*.xml` — capturas de UI/logcat del teléfono.
- `tools/hryfine_store.py` — cliente de prueba de la tienda con firma correcta.

## 9. Implementación inicial: `hryfine-core` + `hryfine-cli` (2026-12-14)

Se creó el workspace Cargo con dos crates:

- `crates/hryfine-core` — sin dependencias externas. Implementa:
  - Tramas `DF` (datos) y `FD` (ACK) con checksum módulo 256, constructor de ACK y acumulador para notificaciones BLE partidas o pegadas (`frame.rs`).
  - Comandos de solo lectura: `19/00` capacidades, `F3/00` firmware/proyecto, `0F/01` esferas instaladas, `20/00` identificación de producto (`commands.rs`).
  - Parser de capacidades (`capabilities.rs`), de firmware (`device_info.rs`) y de esferas instaladas (`watchface.rs`).
- `crates/hryfine-cli` — CLI de escritorio con `btleplug` (`scan`, `info`, `selftest`). Envía solo consultas de lectura y confirma cada trama `DF` recibida con el ACK que genera `hryfine-core`.

### Detalles verificados en el bytecode (APK 3.8.26)

- **Trama DF** (`IssuedUtil.getSendByte` + `NotifyWriteUtils.addSumCheck`): `DF lenHi lenLo CKSUM cat 01 sub payHi payLo payload...`. `len = payloadLen + 5`; `CKSUM` es la suma de todos los demás bytes (incluido `DF`, `len`, `cat`, `01`, `sub`, `pay*` y payload) módulo 256.
- **ACK** (`AckPackageConfigUtils.configAck`): `FD 00 05 CKSUM cat sub 00 00 01`; al recibir un `DF` la app confirma con `(cat = byte[4], sub = byte[6], aux = 0, status = 1)`.
- **Batería**: no es un comando DF; la app lee la característica GATT estándar `00002A19` del servicio `0000180F` (`NotifyWriteUtils.onRead`).
- **Capacidades `19/00`**: el payload de la respuesta empieza por `0xAA` (`NotifyWriteUtils.readFeatures`). Offsets: `[1]` bits BLE3/contactos/temperatura/12-24h/unidades/idioma/oxígeno; `[2]` bits esferas (seleccionar/personalizar/subir/elegir papel) y nibble bajo `rid`; `[3]` bit vibración y nibble bajo `shape`; `[16]` si `(b & 0x3F) != 0` entonces `rid = (b & 0x3F) + 15`; `[17]` `codeFormat`; `[18]` si `codeFormat == 8`: `0x80` bitmap 565, `0x40` códigos de 8 bytes (`is8Bytes`), `0x20` preview bin. `format_id = "8"` si `is8Bytes`, si no `"2"`.
- **Firmware `F3/00`**: payload `[len1][versión][len2][nombre de proyecto]`.
- **Esferas instaladas**: se piden con `0F/01` (`NotifyWriteUtils.syncProcess`) y el reloj responde con `0F/09` (`BleDataUtils.handleWatchFaceInfo`, caso 9). Payload: `[num][código activo][num × códigos][8 bytes cola]`; cada código mide 8 bytes si `is8Bytes`, si no 2.
- La app también lee características GATT `180A` (`2A26`, `2A27`, `2A28`, `2A25`) al conectar; en algunos relojes esas lecturas pueden empezar por `0xAA` y contener capacidades. La CLI las lee e imprime como diagnóstico y usa ese payload como alternativa si `19/00` no responde.

### Pruebas realizadas

- `cargo test --workspace`: 18 tests unitarios del núcleo en verde (tramas conocidas, checksum, ACK, reensamblado, parsers, casos truncados).
- `hryfine-cli selftest`: OK.
- `hryfine-cli scan`: en este PC devuelve el aviso de que no hay adaptador Bluetooth BLE (el equipo solo tiene Wi-Fi Realtek RTL8188EE y el servicio `bthserv` está detenido). **No se pudo probar aún contra el reloj real.**

### Pendientes inmediatos

1. Ejecutar `hryfine-cli info --name Smartwatch --raw` en un PC con Bluetooth (o dongle USB BLE) para confirmar `rid`, `shape`, `format_id`, firmware y esferas instaladas.
2. Si no hay Bluetooth en el PC: construir el plugin BLE Kotlin de la app Tauri Android (o una app sonda mínima) reutilizando `hryfine-core` y leer el reloj desde el teléfono.
3. Con el perfil confirmado, continuar con OTA de esferas (`FF00`/`D5`/`D6`/CRC) y la UI Tauri.

## 10. Sonda Android y perfil real del reloj (2026-12-14)

Como el PC no tiene adaptador Bluetooth, se construyó una sonda Android mínima en Java (sin Gradle ni dependencias externas) en `android/probe/`:

- `src/com/hryfire/probe/MainActivity.java` — escanea BLE, conecta al candidato, enumera GATT, activa notificaciones NUS, lee batería/Device Info y envía solo `19/00`, `F3/00` y `0F/01`; confirma con ACK cada `DF` recibido. No escribe ajustes, no sube esferas y no usa red.
- `AndroidManifest.xml` — permisos mínimos `BLUETOOTH_SCAN` (con `neverForLocation`) y `BLUETOOTH_CONNECT`; `ACCESS_FINE_LOCATION` solo para Android ≤ 11.
- `build.ps1` — compila con `javac`, `d8`, `aapt2 link`, `zipalign` y `apksigner` del SDK local; genera `hryprobe.apk` (~25 KB).
- Log crudo de la ejecución real: `analysis/probe-hryfine-log.txt`.

### Cómo repetirla

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File android/probe/build.ps1
adb -s 192.168.1.54:44959 install -r -g android/probe/hryprobe.apk
adb -s 192.168.1.54:44959 logcat -c
adb -s 192.168.1.54:44959 shell "am force-stop com.lianhezhuli.hyfit; sleep 2; am start -n com.hryfire.probe/.MainActivity"
# esperar ~35 s y recoger:
adb -s 192.168.1.54:44959 logcat -d -v time -s HryProbe:I
```

Notas: el puerto de conexión Wi-Fi puede cambiar; usar el que muestre `adb devices`. El reloj se anuncia como `Smartwatch` en `41:42:4F:76:D9:F7`, RSSI ≈ -48 dBm. Se puede forzar la MAC con `am start -n com.hryfire.probe/.MainActivity --es address 41:42:4F:76:D9:F7`. HryFine se cerró temporalmente; su proceso volvió a arrancar solo y después se trajo de nuevo a primer plano para que el reloj se reconectara.

### Tabla GATT real del Smartwatch (E06B_T39_B_LC)

| Servicio | Características | Propiedades | Uso |
|---|---|---|---|
| `0000180F` | `2A19` | `0x12` (read + notify) + CCCD | Batería: lectura real `0x64` = 100 % |
| `0000180A` | `2A25`, `2A27`, `2A26`, `2A28` | `0x02` (read) | Device Info: `2A25="10000004"`, `2A26="10000"`, `2A27="10000"`, `2A28` devuelve un bloque de 26 bytes con el mismo prefijo que las capacidades |
| `0000FF10` | `FFF1` | `0x0C` (write + write_no_response) | Servicio propietario adicional |
| `0000FF12` | `FF13` / `FF14` | `FF13=0x08` (write), `FF14=0x12` (read + notify) + CCCD | Servicio propietario adicional |
| `6E400001-…-9F` | `6E400003` / `6E400002` | `6E400003=0x12` (notify) + CCCD; `6E400002=0x0C` (write + write_no_response) | Canal principal NUS (DF/FD). La app escribe con `WRITE_TYPE_NO_RESPONSE` |
| `0000FF00` | `FF01` / `FF02` | `FF01=0x12` (notify) + CCCD; `FF02=0x0C` (write + write_no_response) | Canal OTA / transferencia de esferas (`D5`/`D6`) |

En este reloj **no** existe `6E40FF01-...-9E`; el canal de datos es `6E400001-...-9F` y el de OTA es `0000FF00` (no `6E40FF01`).

Detalles de enlace observados:

- Las escrituras sin respuesta (`WRITE_TYPE_NO_RESPONSE`) funcionaron; no hizo falta pedir MTU para estas consultas (las notificaciones llegan en fragmentos de 20 bytes y el acumulador las rearma).
- A nuestros `DF`, el reloj responde con `FD cat sub 00 09 01` (aux = 9, status = 1); la app responde a los `DF` del reloj con `FD cat sub 00 00 01`, y el reloj sigue enviando.
- El reloj responde a `F3/00` con `DF` de `cat=0xF3` y `sub=0xF3` (eco del comando), no `sub=0x00`.
- La sonda no hizo ninguna escritura de ajuste ni de esfera.

### Resultados reales

**Firmware (`F3/00`):**

- Payload (55 bytes): `04` + `"V2.3"` + `31` (longitud 49) + `"E06B_T39_B_LC[Smartwatch]_SStyle1_240x284_HryFine"`.
- Versión: `V2.3`; proyecto: `E06B_T39_B_LC[Smartwatch]_SStyle1_240x284_HryFine` → pantalla **240×284**, estilo `SStyle1`.
- `2A26`/`2A27` devuelven `"10000"`; `2A25` devuelve `"10000004"`.

**Capacidades (`19/00`):**

- Payload (26 bytes): `AA CE EA 81 DF F6 FC 38 00 00 00 00 00 00 F0 66 40 08 DF 10 00 00 00 40 00 00`.
- Perfil para la tienda: **`rid=10`, `shape=1`, `format_id=8`**.
- `code_format=8`, `is8Bytes=true`, `is565Bmp=true`, `binPreview=false`; códigos de esfera de **8 bytes**.
- Banderas activas: BLE3, contactos, formato 12/24 h, unidades, idioma, seleccionar/personalizar/subir esferas. En los bits leídos aparecen como no activas: temperatura, SpO2, elegir papel y vibración (revisar si el reloj expone esas funciones por otros comandos).
- El bloque de `2A28` tiene el mismo prefijo `AA CE EA 81…` que el payload de `19/00`; sirve como fuente alternativa si no se pudiera usar el canal NUS.

**Esferas instaladas (`0F/01` → `0F/09`):**

- Payload (57 bytes): `05` (5 esferas) + esfera activa + 5 códigos de 8 bytes + cola de 8 bytes `00 01 B0 00 00 01 20 00`.
- Activa: `00000001000009EF`.
- Códigos instalados: `0018000100000018`, `001800010003001E`, `001800010000001D`, `0000010100000052`, `00000001000009EF`.
- Cola: `trailing_u64 = 0x0001B00000012000`; últimos 4 bytes `0x12000 = 73728` (la app los interpreta como `defaultDialSize`); los 4 anteriores `0x1B000 = 110592` (posible `defaultPaperSize`).

**Tienda con el perfil real (`rid=10`, `shape=1`, `format_id=8`):**

- `feature=1F` y `feature=3F` devuelven el mismo total: **984 esferas** (123 páginas con `limit=8`).
- Los `title` de las esferas son códigos hexadecimales de 16 caracteres (8 bytes), coherentes con `format_id=8`; con `format_id=2` el mismo `rid`/`shape` devuelve 991 esferas, pero no corresponde a este reloj.
- Ejemplos gratuitos (`price=0.00`): id 13438 `00000101000001BD` (95 729 bytes), id 13435 `00000001000001E9` (202 919 bytes), id 13430 `001E01010000001F` (131 290 bytes).

### Pruebas del núcleo

- `crates/hryfine-core` incluye ahora pruebas de regresión con los payloads reales capturados (`19/00`, `F3/F3`, `0F/09`).
- La sonda Android ejecutada contra el reloj real completó todo el flujo (`PROBE_DONE`) y cerró el GATT.

### Siguientes pasos

1. Reconstruir byte a byte el OTA de esferas por `0000FF00` (`FF02` escritura, `FF01` notificación, tramas `D6`/`D5`, CRC) y probarlo con una esfera gratuita tras respaldar la actual.
2. Resolver el HTTP 403 de `dial/get_detail` (cabeceras/orden de parámetros/cookies) para descargar el `.bin` de una esfera gratuita.
3. Implementar en `hryfine-core` los comandos de lectura de salud/notificaciones y el plugin BLE Android de la app Tauri.

## 11. OTA de esferas validado contra el reloj real (2026-12-14)

Se implement? una sonda de subida (`HryUpload`, log real en `analysis/upload-hryfine-log.txt`) y despu?s la app HryFire, y se valid? el flujo completo por `0000FF00`:

- Escritura en `FF02`, notificaciones en `FF01`; se pide MTU 185 (el tel?fono/reloj concede 256) y se activan las notificaciones NUS y OTA (con 2 s de espera antes de la OTA, como `OTAUtils.startOTA`).
- **Inicio:** `D5 05 01 01 00 00 00 06 <mtuArg:u16> <tama?o:u32> <checksum>` por `FF02` (`mtuArg = 182` en las pruebas; la app oficial usa `getPeripheralMtu() - 3`).
- **ACK de inicio (`0x81`):** `D5 05 01 81 <status> <len=6> <packetBytes:u16> <interval:u16> <groupPacNum:u8> <timeoutUnits:u8> <checksum>`.
  - `status = 13` significa **esfera demasiado grande**. El reloj E06B_T39 admite **73 728 bytes** (?ltimos 4 bytes del payload `0F/09` = `0x12000`).
  - Valores concedidos: `packetBytes=182`, `interval=20`, `groupPacNum=10`, `timeoutUnits=20` (timeout de grupo = 100 s; la app usa m?nimo 20 s).
- **Datos:** cada paquete es `D6` + hasta `min(packetBytes, MTU_ATT - 3) - 1` bytes (181 bytes en las pruebas). Se env?an `groupPacNum` (10) paquetes por grupo y luego `D5 05 01 02 00 00 00 01 <CRC8 del grupo> <checksum>`; el reloj confirma con `D5 05 01 82 00 00 00 00 5D`.
- **CRC-8:** polinomio `0x31`, semilla 0, sin xor final; se calcula sobre los datos originales (sin el byte `D6`), acumulando por paquete para el CRC de grupo y para el CRC del archivo completo (el CRC de grupo se reinicia en cada grupo; el de archivo no).
- **Fin:** tras el ?ltimo grupo se env?a `D5 05 01 03 00 00 00 01 <CRC8 del archivo> <checksum>`; el reloj responde `D5 05 01 83 00 00 00 00 5E` (`status = 0`). La esfera queda activa autom?ticamente y `0F/01` ya la muestra como activa.
- **Respaldo/restauraci?n:** el protocolo no permite leer el binario de una esfera instalada. Las esferas de f?brica no se borran al subir una nueva: se reemplaza la activa en la lista de 5; para restaurar la original basta seleccionar su c?digo con `0F/03` o reinstalarla desde la tienda (`00000001000009EF`, id 12754, gratuita).

### Pruebas reales de subida

1. Esfera gratuita id 13438 (`00000101000001BD`, 95 729 bytes): **rechazada** con `D5 05 01 81 00 0D 00 00 69` (`status=13`, demasiado grande). No se envi? ning?n paquete de datos.
2. Esfera gratuita id 13120 "Jianmo Light Black" (`0000010100000488`, 17 639 bytes, 98 paquetes en 10 grupos): subida completa en ~2 s con la sonda; CRC de archivo `A8`, ACK `0x83` status 0, activa y visible en `0F/09`. La lista pas? de 5 a 5 esferas sustituyendo la activa.
3. Esfera gratuita id 13146 "Winter Coffee" (`0000000100000905`, 65 750 bytes, 364 paquetes en 37 grupos): subida completa desde la **app HryFire** en ~5 s; activa y refrescada autom?ticamente en la UI.

## 12. Tienda: firma, sesi?n an?nima y descarga del `.bin`

- **Lista:** `GET dial/get_list` con `appid=hfa6481b99d`, `bundle_id=3`, `lang`, `nonce`, `timestamp` (segundos), `rid`, `shape`, `format_id`, `feature`, `is_payment`, `binsize`, `sort`, `page`, `limit` y `sign` (MD5 en may?sculas).
- Para el reloj real (`rid=10, shape=1, format_id=8`):
  - `is_payment=0&binsize=73728` devuelve **80 esferas gratuitas** que caben en el reloj (el cat?logo total con `is_payment=1` es 984).
  - `dial/get_detail` con `User-Agent: okhttp/3.12.1` devuelve **HTTP 403** (WAF). Con un User-Agent de navegador (`Mozilla/5.0 ... Chrome/120 Mobile`) devuelve 200. Para esferas no compradas, `bin_file` viene vac?o.
- **Descarga de una esfera gratuita (sin cuenta personal):**
  1. `dial/get_detail` ? comprobar `price == "0.00"`.
  2. `POST login_anonymous/login` con `uuid` aleatorio de 32 hex y `pid=""` ? `authcode` an?nimo (JWT, ~30 d?as).
  3. `POST order/create_order_by_now` con `buy_num=1`, `dial_id`, `client="Smartwatch"` y `authcode` a?adido a la firma ? pedido de coste 0.
  4. `GET order/get_owner_detail?dail_id=<id>` con `authcode` ? `bin_file` (p. ej. `http://hrycdn.768.plus/file/dial/bin/20251229174657/0000010100000488.bin`).
  5. El archivo descargado es texto base64 ofuscado; `StringUtils.decodeInfo` reemplaza `md5("ZZ22")?"="`, `md5("Z22Z")?"+"`, `md5("XGHJ")?"/"` y luego se decodifica base64. El tama?o decodificado coincide con `bin_file_size` de la lista (el `bin_size` del detalle de propietario es el tama?o del base64).
- **Miniaturas:** las URLs `http://hrycdn.768.plus/...` son GIF/PNG p?blicos. La app las descarga mediante Rust y las entrega al WebView como data URLs, sin peticiones de red desde la WebView ni tr?fico HTTP en claro de la app.

## 13. App HryFire (Rust + Tauri 2 + plugin Kotlin propio)

La app est? en `apps/hryfire/` (ver `apps/hryfire/README.md` para detalle de comandos y compilaci?n):

- **UI:** HTML/CSS/JS vanilla sin bundler ni frameworks; pesta?as Reloj, Salud, Tienda y Ajustes; estado de conexi?n, bater?a, firmware, perfil, esferas instaladas, acciones r?pidas, cat?logo de 80 esferas gratuitas con b?squeda y miniaturas perezosas, confirmaci?n antes de escribir, progreso OTA y ajustes de privacidad.
- **Rust (`src-tauri/src/lib.rs`):** `store_list`, `store_fetch` (verifica precio 0, sesi?n an?nima, reclama, descarga y decodifica), `store_thumb` (data URL) y `store_forget_session`; red con `reqwest` + `rustls`. Registra el plugin `ble` para enrutar `plugin:ble|*` en Android.
- **ACL:** `build.rs` declara `InlinedPlugin::new().commands([...]).default_permission(AllowAllCommands)` para `ble`; `capabilities/default.json` incluye `ble:default`.
- **Plugin Kotlin (`src-tauri/gen/android/app/src/main/java/com/hryfire/app/BlePlugin.kt`):** escaneo, conexi?n GATT con reintentos de operaciones ocupadas, cola ?nica de escrituras/ACKs, notificaciones NUS/OTA, lectura de bater?a (`180F/2A19`), capacidades (`19/00`), firmware (`F3/00`), esferas (`0F/01`?`0F/09`), sincronizar hora (`02/01`, campos empaquetados en 32 bits big-endian: a?o-2000:6, mes:4, d?a:5, hora:5, minuto:6, segundo:6), buscar reloj (`02/0B [01]`) y subida OTA completa (`ble_upload_face` + `ble_upload_status`).
- **Permisos Android:** solo `INTERNET`, `BLUETOOTH_SCAN` (`neverForLocation`), `BLUETOOTH_CONNECT` y Bluetooth heredado / ubicaci?n hasta Android 11. Sin SMS, llamadas, contactos, almacenamiento ni ubicaci?n en Android 12+.
- **Release:** APK firmado `dist/HryFire-0.2.0-arm64.apk` (~7 MB, solo `arm64-v8a`). Reglas ProGuard conservan `BlePlugin` y sus m?todos `@Command`.

### Pruebas de la app

- Debug y release (release con R8/ProGuard) en Infinix X6873 + Smartwatch: escaneo, conexi?n, bater?a 95-100 %, `V2.3`, `rid=10/shape=1/format_id=8`, 5 esferas, 80 esferas gratuitas en la tienda, b?squeda, miniaturas y cat?logo completo.
- Instalaci?n desde la app de "Winter Coffee" (id 13146, 65 750 bytes): descarga, OTA, activaci?n y refresco de la lista.
- Hora y buscar reloj confirmados desde la UI.
- En una primera prueba release el stack GATT rechaz? una escritura por estar ocupado tras el CCCD; se a?adi? reintento de `writeCharacteristic`/`writeDescriptor` cuando devuelven `false` y se valid? de nuevo la conexi?n en release.
- `cargo test --workspace`: **30 tests en verde** (incluye 9 tests nuevos de `crates/hryfine-core/src/ota.rs` con tramas reales del reloj: inicio, ACK 0x81/0x82/0x83, rechazo status 13, CRC-8 y planificaci?n de 98 paquetes/10 grupos).
- `tools/hryfine_store.py` actualizado: lista, detalle y `--download` de esferas gratuitas con sesi?n an?nima y decodificaci?n.

### Compilar y firmar

```powershell
cd apps/hryfire
npm install
$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$env:NDK_HOME="$env:ANDROID_HOME\ndk\27.0.12077973"
$env:JAVA_HOME="C:\Program Files\Java\jdk-21"

# Debug (WebView inspeccionable con chrome://inspect)
npx tauri android build --apk --debug --target aarch64 --ci

# Release sin firmar (~7 MB)
npx tauri android build --apk --target aarch64 --ci

# Firmar con el keystore de prueba (desde la ra?z del repo)
$bt="$env:ANDROID_HOME\build-tools\36.1.0"
& "$bt\apksigner.bat" sign --ks apps/hryfire/hryfire-release.keystore --ks-key-alias hryfire `
  --ks-pass pass:hryfire --key-pass pass:hryfire --out dist/HryFire-0.2.0-arm64.apk `
  apps/hryfire/src-tauri/gen/android/app/build/outputs/apk/universal/release/app-universal-release-unsigned.apk
```

> El keystore `apps/hryfire/hryfire-release.keystore` (alias `hryfire`, contrase?a `hryfire`) es de prueba. Para publicar o conservar actualizaciones a largo plazo, genera uno propio y gu?rdalo fuera del repositorio. El proyecto Android nativo personalizado vive en `apps/hryfire/src-tauri/gen/android`; no borres esa carpeta sin conservar `BlePlugin.kt`, `MainActivity.kt`, el manifiesto y `proguard-rules.pro`.

## 14. Pendientes / ideas siguientes

- Notificaciones entrantes (`02/12`), salud (pasos, frecuencia cardiaca, sue?o) y m?s ajustes del reloj en la UI.
- Alarmas, recordatorios y esferas personalizadas (los comandos `0F/03` con payload personalizado y `0F/0A` ya est?n identificados en el bytecode).
- Servicio en segundo plano opcional para mantener la conexi?n y notificaciones.
- La CLI de escritorio (`hryfine-cli`) sigue siendo de solo lectura.

## 15. App 0.2.0: salud (`05/xx`) y correccion de la WebView en blanco (2026-12-14)

- **Salud:** nueva pestaña **Salud** en HryFire con `ble_sync_health`. Reconstruido de `SportIssuedUtil`, `HealthUtils.analusis`, `StepUtils`, `HrUtils`, `DevBaseDataUtils` y `SleepUtils`; detalle en [salud-hryfine.md](salud-hryfine.md). Los enteros multibyte son **big-endian** (la app usa `HexUtil.byte2IntLR`).
- **Prueba real (APK release 0.2.0):** `05/01` -> `05/07`, `05/02` x3 dias (72 tramos), `05/09`, `05/08` -> `05/06`; `frames=6 hourly=72 heart=0 bp=0 sleep=1 ended=true`. Resumen mostrado: 117 pasos, 73 de distancia, 2 847 kcal y 9 h 55 min de sueno (registro del 2025-01-20). No llegaron tramas de frecuencia ni presion.
- **Sonda:** `android/probe/.../HealthActivity.java` (solo lectura del historial); captura en `analysis/health-probe-log-utf8.txt`.
- **Pantalla en blanco:** `ProcessLifecycleOwner` se quedaba en `INITIALIZED` en este telefono, por lo que `WryActivity` no recibia `ON_CREATE` y `Rust::run()` no arrancaba. `MainActivity.onResume` detecta ese estado y llama una sola vez a `Rust.onFirstActivityCreate()` / `onFirstActivityCreateWry()`. Verificado en release 0.2.0 (UI, conexion BLE y sincronizacion de salud).
- **APK final:** `dist/HryFire-0.2.0-arm64.apk` (versionName 0.2.0, versionCode 2000, firmado v2/v3, solo arm64-v8a). `cargo test --workspace`: 42 tests en verde.

## 15. Ajustes del reloj y app HryFire 0.3.0 (2026-12-14)

- **Seleccionar esfera instalada:** `SettingIssuedUtils.setWatchFace(String)` envía `getSendByte(0x0F, 0x03, HexUtil.hexStringToBytes(code))`; para este reloj son 8 bytes (16 hex). Implementado como `ble_select_face` y botón **Activar**.
- **Idioma:** `setLanguage(int)` -> `02/15 [lang]`; `DeviceLanguageUtils.getLanguage(4)` devuelve `"es"` y `getLanguageCode("es")` devuelve 4 (corregido en 0.5.1; el 7 es italiano y el 35 rumano). Tabla completa (código -> idioma): 0=en (por defecto), 1=zh, 2=zh-, 3=fr, 4=es, 5=pl, 6=pt, 7=it, 8=de, 9=nl, 10=tr, 11=ru, 12=cz, 13=fa, 14=hu, 15=el, 16=ar, 17=tl, 18=ms, 19=in, 20=vi, 21=th, 22=my, 23=hi, 24=ko, 25=ja, 26=sv, 27=iw, 28=fi, 29=uk, 30=hr, 31=km, 32=bg, 33=ur, 34=da, 35=ro, 36=sl, 37=bn, 38=sk. El idioma afecta al firmware; las esferas con días de la semana pintados en inglés no cambian.
- **Interruptores:** `switchHeart` -> `02/0D [bool]`; `switchPhoto` -> `02/0C`; `switchTemperature` -> `02/19`; `switchBloodOxygen` -> `02/1C`; `settingHourUnit` -> `02/1A [bool xor 1]`; `settingUnit` -> `02/1B [bool xor 1]`.
- **No molestar:** `settingDisturbMode(PowerLowerBean)` -> `02/14 [powerSwitch, startMin:u16 BE, endMin:u16 BE]`.
- **Tienda con caché:** Rust guarda la lista 24 h (`hryfire/lists`), miniaturas (`hryfire/thumbs`) y binarios (`hryfire/dials/<id>.bin` + `.json`). Si la API falla, se sirve la lista cacheada. `store_fetch` reutiliza el binario cacheado antes de consultar la red.
- **Salud por día:** la UI mantiene `healthDay` (por defecto la fecha local de hoy, se reinicia al entrar en la pestaña o sincronizar), ofrece selector de días y fusiona el historial descargado. Para días distintos al de sincronización, los pasos/distancia/calorías se calculan sumando los tramos horarios.
- **Límites de "solo una esfera":** no se encontró en el bytecode un comando para borrar esferas de fábrica ni para desactivar el cambio por deslizamiento; `0F/03` solo selecciona la activa. El deslizamiento lo decide el firmware del reloj.
- **APK 0.3.0:** `dist/HryFire-0.3.0-arm64.apk`, firmado, ~7 MB.
