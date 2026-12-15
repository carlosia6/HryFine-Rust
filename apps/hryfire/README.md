# HryFine Rust (Android)

App ligera para controlar un smartwatch HryFine sin publicidad, telemetría ni cuentas cerradas. Construida con **Rust + Tauri 2** y un **plugin BLE Kotlin propio** (sin SDKs de terceros).

## Arquitectura

```text
ui/ (HTML + CSS + JS vanilla, sin bundler)
        │ window.__TAURI__.core.invoke
        ▼
Rust (src-tauri/src/lib.rs)
  ├─ store_list / store_fetch / store_thumb / store_forget_session
  │    HTTPS a dial.lhzl666.com + descarga de .bin (reqwest + rustls)
  └─ plugin "ble" registrado con Builder::new("ble") → enruta plugin:ble|* a Kotlin
        │ JNI / PluginManager
        ▼
BlePlugin.kt (Kotlin, android.bluetooth)
  ├─ escaneo BLE y conexión GATT
  ├─ NUS 6E400001: DF/FD (info, hora, buscar reloj)
  └─ OTA FF00: FF01 notify, FF02 write, D5/D6 + CRC-8
```

- **Sin peticiones de red desde el WebView.** El catálogo, las miniaturas (data URLs) y los archivos `.bin` pasan por Rust. Así la release no necesita `usesCleartextTraffic` y el CSP puede ser estricto (`img-src 'self' data:`).
- **Sin WebView pesado:** HTML/CSS/JS mínimos, sin framework ni animaciones costosas. El APK release arm64 ocupa ~7 MB.
- **ACL del plugin:** `src-tauri/build.rs` declara un `InlinedPlugin` llamado `ble` con sus comandos y permiso por defecto; `capabilities/default.json` incluye `ble:default`. El plugin Kotlin se registra en `MainActivity.onCreate` con `getPluginManager().load(null, "ble", plugin, "{}")`.

## Comandos que expone la app

| Comando JS | Tipo | Descripción |
|---|---|---|
| `store_list` | Rust | Lista esferas gratuitas (`is_payment=0`, `binsize=máx`, `rid`, `shape`, `format_id`) |
| `store_fetch` | Rust | Verifica precio 0, abre sesión anónima, reclama la esfera, descarga y decodifica el `.bin` → base64 |
| `store_thumb` | Rust | Descarga una miniatura del CDN y la devuelve como data URL |
| `store_forget_session` | Rust | Olvida el `authcode` anónimo en memoria |
| `ble_scan` | Kotlin | Escanea `durationMs` y devuelve `{devices:[{name,address,rssi}]}` |
| `ble_connect` | Kotlin | Conecta, descubre servicios, activa notificaciones NUS/OTA, lee batería/capacidades/firmware/esferas y devuelve el snapshot |
| `ble_refresh` | Kotlin | Repite la lectura de batería/capacidades/firmware/esferas |
| `ble_disconnect` | Kotlin | Cierra GATT |
| `ble_set_time` | Kotlin | Envía `02/01` con la hora local empaquetada en 32 bits |
| `ble_find_watch` | Kotlin | Envía `02/0B` con `[01]` para hacer vibrar el reloj |
| `ble_upload_face` | Kotlin | Inicia la subida OTA de una esfera (código de 16 hex + base64) |
| `ble_upload_status` | Kotlin | Estado de la transferencia para la barra de progreso |
| `ble_sync_health` | Kotlin | Pide el historial de salud (`05/01`), interpreta las tramas `05/xx`, espera `05/08` y devuelve `{today, hourly, heart, bloodPressure, sleep, otherSubs, frames, ended, reason}` |
| `ble_exit_app` | Kotlin | Cierra la actividad de la app; solo se invoca tras confirmar «Salir» en el diálogo de salida |

`plugin:ble|ble_scan` llega a Kotlin como `bleScan` porque Tauri convierte el nombre a lowerCamelCase en móvil; por eso los métodos `@Command` de `BlePlugin.kt` usan camelCase.

## Flujo de conexión (Kotlin)

1. Permisos: `BLUETOOTH_SCAN` + `BLUETOOTH_CONNECT` (Android 12+) o `ACCESS_FINE_LOCATION` (Android ≤ 11). El manifiesto declara `neverForLocation`; no se pide ubicación en Android moderno.
2. `connectGatt` → `discoverServices` → localiza NUS (`6E400001`) y OTA (`0000FF00`).
3. `requestMtu(185)` (el reloj concede 256). Activa CCCD de `6E400003` y luego de `0000FF01`, con reintentos si el stack GATT está ocupado.
4. Cola GATT única para lecturas/escrituras; los `writeCharacteristic`/`writeDescriptor` que devuelven `false` se reintentan (el stack Android solo permite una operación a la vez).
5. Consultas secuenciales: lectura GATT de batería (`2A19`), `19/00` capacidades, `F3/00` firmware, `0F/01` esferas → `0F/09`.
6. Cada trama `DF` recibida se confirma con un ACK `FD cat sub 00 00 01` con prioridad en la cola.

## Flujo OTA (Kotlin, verificado en hardware)

- El archivo es el `.bin` ya decodificado (no el texto base64).
- `D5 05 01 01 00 00 00 06 <mtuArg:u16> <tamano:u32> <checksum>` por `FF02` (MTU solicitado 185 → `mtuArg = 182`).
- Respuesta `FF01`: `D5 05 01 81 <status> <len> <packetBytes:u16> <interval:u16> <groupPacNum:u8> <timeoutUnits:u8> <checksum>`.
  - `status=13` significa **esfera demasiado grande**; el reloj E06B_T39 admite 73 728 bytes (últimos 4 bytes del payload `0F/09`).
  - Concedido en las pruebas: `packetBytes=182`, `interval=20`, `groupPacNum=10`, `timeoutUnits=20`.
- Se envían grupos de 10 tramas `D6 <trozo de 181 bytes>` y después `D5 05 01 02 00 00 00 01 <crc8_grupo>`; el reloj confirma con `D5 05 01 82 00 00 00 00 5D`.
- Al acabar: `D5 05 01 03 00 00 00 01 <crc8_archivo>` y ACK `D5 05 01 83 00 00 00 00 5E`.
- CRC-8: polinomio `0x31`, init 0, sin xor final. Se calcula sobre los datos originales (sin `D6`).
- La esfera queda activada automáticamente; `0F/01` posterior la muestra como activa.

La misma lógica está en `crates/hryfine-core/src/ota.rs` con tests de vectores reales.

## Flujo de salud (Kotlin + Rust, protocolo verificado con la sonda)

- La pestaña **Salud** (HTML/CSS/JS) muestra pasos, distancia, calorías, sueño, frecuencia cardiaca y presión arterial; el último resultado se guarda solo en `localStorage` (`hryfire.health.v1`).
- `ble_sync_health` envía `05/01` (`syncAllHistory`) por el canal NUS, confirma cada trama `05/xx` con su ACK y la interpreta en Kotlin:
  - Todos los enteros multibyte de salud van en **big-endian** (`HexUtil.byte2IntLR` de HryFine).
  - `05/0C` totales del día (`steps`, `distance`, `calories` u32 BE, con los mismos límites de cordura que la app oficial);
  - `05/02` pasos por hora (fecha + 24 tramos de 8 bytes; `steps=0xFFFF` = sin dato);
  - `05/04` frecuencia cardiaca diaria (fecha, contador y registros de 8 bytes; se conservan 40–160 lpm);
  - `05/05` presión arterial diaria (sistólica/diastólica en los bytes 6 y 7 de cada registro; se conservan sistólica > 50 y 30 < diastólica ≤ 200);
  - `05/09` resumen de sueño (minutos: inicio, ligero, profundo, fin, despierto; duraciones > 1439 se anulan);
  - `05/08` fin del historial → la app responde `05/06 [0]` y resuelve la consulta.
- Un temporizador de silencio de 5 s por trama (15 s si no llega nada) evita que la UI quede colgada si el reloj no envía `05/08`; el resultado incluye `ended=false` en ese caso.
- `crates/hryfine-core/src/health.rs` replica los parsers y constructores de comandos en Rust, con 12 tests unitarios. El protocolo se validó con la sonda de solo lectura `android/probe/.../HealthActivity.java` contra el reloj real: `05/01` → `05/07`, `05/02` (3 días), `05/09`, `05/08` → `05/06` y ACK final. La captura está en `analysis/health-probe-log-utf8.txt`.
- Prueba real en el APK release 0.2.0: la UI mostró **117 pasos, 73 de distancia, 2 847 kcal, 9 h 55 min de sueño** (`frames=6 hourly=72 heart=0 bp=0 sleep=1 ended=true`). El reloj no envió frecuencia cardiaca ni presión arterial en esa sincronización.
- Este reloj no reporta temperatura ni SpO2 (`show_temperature=false`, `blood_oxygen=false`); los subcomandos `05/0D`, `05/0E` se registran como no interpretados.

## Estructura de archivos relevantes

```text
apps/hryfire/
  package.json                 # @tauri-apps/cli
  ui/index.html, styles.css, app.js
  src-tauri/Cargo.toml         # bin + lib, reqwest(rustls), md-5, base64, rand
  src-tauri/tauri.conf.json    # frontendDist ../ui, CSP estricto, withGlobalTauri
  src-tauri/src/lib.rs         # comandos de tienda + plugin ble
  src-tauri/build.rs           # ACL InlinedPlugin("ble")
  src-tauri/capabilities/default.json
  src-tauri/icons/             # iconos generados
  src-tauri/gen/android/
    app/src/main/AndroidManifest.xml      # permisos Bluetooth + INTERNET
    app/src/main/java/com/hryfire/app/
      MainActivity.kt                     # registra BlePlugin, permisos y arranque manual de respaldo de Rust
      BlePlugin.kt                        # BLE + OTA + salud completos
    app/proguard-rules.pro                # conserva BlePlugin y métodos @Command
    app/build.gradle.kts                  # proyecto Android generado por Tauri
  hryfire-release.keystore     # keystore de prueba (alias hryfire, pass hryfire)
```

## Compilar

```powershell
cd apps/hryfire
npm install
$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$env:NDK_HOME="$env:ANDROID_HOME\ndk\27.0.12077973"
$env:JAVA_HOME="C:\Program Files\Java\jdk-21"

# Debug (WebView inspeccionable con chrome://inspect; APK grande)
npx tauri android build --apk --debug --target aarch64 --ci

# Release (sin firma)
npx tauri android build --apk --target aarch64 --ci
```

Salidas:

- Debug: `src-tauri/gen/android/app/build/outputs/apk/universal/debug/app-universal-debug.apk`
- Release sin firmar: `src-tauri/gen/android/app/build/outputs/apk/universal/release/app-universal-release-unsigned.apk`

Firmar (desde la raíz del repo):

```powershell
$bt="$env:ANDROID_HOME\build-tools\36.1.0"
& "$bt\apksigner.bat" sign --ks apps/hryfire/hryfire-release.keystore --ks-key-alias hryfire `
  --ks-pass pass:hryfire --key-pass pass:hryfire `
  --out dist/HryFine-Rust-0.6.0-arm64.apk `
  apps/hryfire/src-tauri/gen/android/app/build/outputs/apk/universal/release/app-universal-release-unsigned.apk
& "$bt\apksigner.bat" verify --verbose dist/HryFine-Rust-0.6.0-arm64.apk
```

## Pruebas realizadas con el reloj real (E06B_T39, Smartwatch)

- Escaneo, conexión, batería, firmware `V2.3`, perfil `rid=10/shape=1/format_id=8`, máximo 73 728 bytes y lista de 5 esferas.
- Tienda: 80 esferas gratuitas compatibles; búsqueda y miniaturas perezosas por Rust.
- OTA desde la app: "Winter Coffee" (`0000000100000905`, 65 750 bytes) descargada, enviada y activada; la lista `0F/09` se refrescó sola. La sonda también subió "Jianmo Light Black" (`0000010100000488`, 17 639 bytes) y rechazó correctamente una esfera de 95 729 bytes con `status=13`.
- Hora y buscar reloj ejecutados desde la UI.
- Release (~7 MB) instalado y probado: el plugin sobrevive a R8/ProGuard. En la primera prueba release se detectó que el stack GATT podía estar ocupado tras el CCCD; se corrigió reintentando las escrituras/descriptores (`writeCharacteristic`/`writeDescriptor` falsos) y se volvió a validar la conexión en release.
- **0.2.0 (release no debuggable, 7,0 MB):** arranque con el respaldo de `MainActivity`, conexión al reloj (perfil `rid=10/shape=1/format_id=8`, 5 esferas), pestaña **Salud** con sincronización real (`frames=6`, `hourly=72`, `sleep=1`, `ended=true`; pasos del día 117, distancia 73, calorías 2 847, sueño 9 h 55 min) y datos guardados en el teléfono. `cargo test --workspace`: **42 tests en verde** (12 de salud, incluida la endianness big-endian corregida).

## Limitaciones conocidas

- Solo esferas gratuitas; no hay compra ni inicio de sesión personal.
- Solo `arm64-v8a` (el APK publicado).
- La conexión BLE vive mientras la app está en primer plano; no hay servicio en segundo plano ni notificaciones todavía.
- **Pantalla en blanco corregida:** en este teléfono AndroidX Startup dejaba `ProcessLifecycleOwner` en estado `INITIALIZED`, así que `WryActivity` nunca recibía `ON_CREATE` y `Rust::run()` no arrancaba. `MainActivity.onResume` comprueba ese estado y, si sigue en `INITIALIZED`, llama una sola vez a `Rust.onFirstActivityCreate()` / `onFirstActivityCreateWry()`. Si el ciclo de vida normal funciona, no hace nada. Verificado en release 0.2.0.
- En esta sincronización el reloj no envió `05/04` (frecuencia) ni `05/05` (presión); la UI muestra esas listas vacías. El registro de sueño disponible es antiguo (2025-01-20) y trae inicio/fin a 00:00.
- Las esferas instaladas por HryFine Rust pueden ser reemplazadas si HryFine vuelve a sincronizar su propia esfera activa.
- Si se reinstala con otro keystore hay que desinstalar antes (se pierden los ajustes locales, no el reloj).

## Cambios 0.3.0

- **WebView/nativo:** la app sigue usando Tauri (WebView del sistema), pero se eliminó la selección de texto y el menú contextual por pulsación larga, se quitaron `backdrop-filter` y degradados GPU, y la UI se adapta a horizontal/rotación.
- **Caché de tienda en Rust:** `store_list` guarda la respuesta 24 h en `app_cache_dir()/hryfire/lists` y devuelve la copia caducada si falla la red; `store_thumb` guarda miniaturas; `store_fetch` guarda el `.bin` decodificado y sus metadatos (`hryfire/dials/<id>.bin|json`). El botón de recarga fuerza la petición a la API.
- **Esferas:** botón **Activar** en esferas instaladas (`0F/03`, código de 8 bytes) y en la tienda etiquetas **Activa / Instalada / Instalar**. Al instalar otra esfera se guarda la anterior (si HryFine Rust conoce su id y binario) y aparece una tarjeta **Reinstalar**. El deslizamiento entre esferas en el reloj lo controla el firmware; no se encontró comando para borrar esferas de fábrica ni para desactivar el deslizamiento.
- **Salud por día:** al entrar en la pestaña o sincronizar, `healthDay` vuelve a la fecha local de hoy. El selector permite elegir días anteriores presentes en el historial; `today` solo se usa para el día en que se sincronizó y para el resto se suman los tramos horarios. Los días descargados se fusionan en `localStorage` (`hryfire.health.v1`).
- **Ajustes del reloj (SettingIssuedUtils):**
  - `02/15 [04]` idioma español (código 4; `DeviceLanguageUtils.getLanguage(4) = "es"` y `getLanguageCode("es") = 4`; el 7 era italiano).
  - `02/0D [0|1]` monitorización cardiaca; `02/0C` foto remota; `02/19` temperatura; `02/1C` oxígeno.
  - `02/1A` formato de hora (0 = 24 h) y `02/1B` unidades (0 = métrico).
  - `02/14 [activo, inicioHi, inicioLo, finHi, finLo]` no molestar, minutos desde medianoche en big-endian.
  - La fecha/día de la semana en español depende de que el firmware de la esfera use el idioma del sistema; si la esfera trae días pintados en inglés, no cambia con `02/15`.
- Comandos Kotlin añadidos: `ble_select_face`, `ble_set_language`, `ble_set_toggle`, `ble_set_disturb` (declarados también en `build.rs`).
- APK 0.3.0 compilado, firmado e instalado en el teléfono; `cargo test --workspace` sigue en 42 tests en verde.


## Cambios 0.5.0

- **Nuevo inicio:** panel diario con anillo de pasos, distancia, calorias, sueno, frecuencia, bateria y resumen de hoy; accesos directos a Ejercicio y Estadisticas.
- **Ejercicio:** registro con deportes (caminar, correr, ciclismo, senderismo, fuerza), cronometro, inicio/pausa/finalizar y metricas estimadas; los entrenamientos se guardan en el telefono.
- **Estadisticas:** actividad y estadisticas deportivas por semana, mes o ano; selector de fecha con flechas, selector nativo y gesto de deslizar; resumen, grafico de barras y desglose.
- **Ajustes del dispositivo en pantalla propia:** dentro de Ajustes se abre una pantalla dedicada organizada en Pantalla e idioma, Salud y bienestar, Recordatorios y Dispositivo y bienestar.
- **Idioma (corregido en 0.5.1):** el codigo de espanol es 4 (DeviceLanguageUtils.getLanguage(4) = "es"); el 35 asignado en 0.5.0 era rumano y el 7 de 0.3.0 era italiano. Selector con todos los idiomas de la tabla oficial.
- **Ajustes nuevos reconstruidos de SettingIssuedUtils:** 02/09 levantar muneca (activo + horario), 02/0F monitorizacion del sueno, 02/14 no molestar, 02/06 metodo de uso, 02/21 beber agua, 02/05 sedentarismo, 02/02 alarma (hasta 7, mascara de dias L-D), 1A/09 ahorro de energia, 02/0C camara remota.
- **Miniaturas de la tienda:** store_thumb reintenta hasta 3 veces, detecta el MIME real por bytes (PNG/GIF/JPEG/WebP/BMP/SVG) y el frontend prueba la URL directa del CDN si falla la descarga Rust; CSP y manifiesto permiten el CDN HTTP de miniaturas. Se validaron las 80 miniaturas de la primera pagina en la WebView real.
- **Verificacion:** prueba QA via CDP en la WebView real (inicio, ejercicio, estadisticas semana/mes/ano, estadisticas deportivas, ajustes del dispositivo, 80 miniaturas cargadas sin fallos). APK release firmado ~7,1 MB.
- **Nota 0.5.1:** en 0.5.0 el envio real de `02/15 [35]` se comprobo, pero 35 no es espanol; la correccion a `[04]` se hizo en 0.5.1.

## Cambios 0.5.1

- **Idioma espanol corregido de verdad:** `02/15` envia el codigo **4**. Verificado en el bytecode de `DeviceLanguageUtils`: `getLanguage(int)` (switch con first_key=1) devuelve `"es"` para 4, y `getLanguageCode("es")` devuelve 4. El selector usa ahora los codigos oficiales (0=English, 1/2=zh, 3=fr, 4=es, 5=pl, 6=pt, 7=it, 8=de, ... 38=sk), no la tabla desplazada anterior.
- **Migracion:** al cargar ajustes guardados de versiones previas se restablece el idioma a Espanol (4) una sola vez (`languageVersion: 2`), para no arrastrar el 35/7 erroneo.
- APK: `dist/HryFire-0.5.1-arm64.apk`.
- **Boton atras de Android:** MainActivity registra un OnBackPressedCallback que consulta `window.__hryfireHandleBack` en la WebView. Si hay un panel o diálogo abierto lo cierra (salvo escaneo o transferencia en curso); desde cualquier pestaña o subpantalla vuelve a Inicio; en Inicio (o si la WebView aún no cargó, con un diálogo nativo de respaldo) muestra «¿Salir de HryFine Rust?» con Cancelar/Salir. La app solo se cierra al confirmar `ble_exit_app`. Verificado en el teléfono real: atrás en Inicio muestra el diálogo, atrás de nuevo lo cierra sin salir, atrás desde Ajustes y Ajustes del dispositivo vuelve a Inicio, y Salir cierra la app.

## Cambios 0.6.0

- **Nombre e iconos:** la app se llama **HryFine Rust** (`strings.xml`, `tauri.conf.json`, título de ventana, cabecera, diálogos y README). El logo `HryFine RUST.png` se procesó con esquinas transparentes y se aplicó a `assets/logo/logo.png`, iconos Tauri (`icons/`), mipmaps Android (`ic_launcher`, `ic_launcher_round`, `ic_launcher_foreground` en todas las densidades) y la UI (`ui/assets/logo.png` en cabecera y pantalla de conexión). Se mantiene el paquete `com.hryfire.app` para actualizar sobre versiones previas sin perder datos.
- **Escaneo BLE arreglado:** el orden de la lista estaba invertido (los desconocidos salían primero y `Smartwatch` quedaba al final). Ahora se ordena por prioridad descendente: último reloj guardado, nombre `Smartwatch`/`Hry*`/`Laxas`/`E06B*`, servicio NUS/OTA anunciado en el advertisement y, por último, señal RSSI. Los dispositivos sin nombre ya no se descartan; se marcan como `compatible` si anuncian `6E400001`, `0000FF00` o `6E40FF01`, y se fusionan los datos de los distintos paquetes del scan response.
- **UI de búsqueda:** el reloj aparece primero con etiqueta **Tu reloj** / **Reloj HryFine** / **Compatible**; los demás dispositivos cercanos se pliegan en «Otros dispositivos cercanos». Si no se reconoce ningún reloj HryFine, se muestra un aviso explicando que HryFine puede seguir conectado en segundo plano y cómo forzar su detención. El escaneo dura 10 s y hay un botón `Conectar directamente al último reloj` dentro de la propia hoja de búsqueda.
- **Verificación real 0.6.0:** con HryFine en segundo plano el escaneo no encuentra el reloj (no se anuncia); tras forzar la detención de HryFine aparece `Smartwatch` (`41:42:4F:76:D9:F7`, -58 dBm) primero con la etiqueta **Tu reloj**, se conecta desde el escaneo (flujo de primera vez) y muestra el estado conectado. `cargo test --workspace`: 42 tests en verde.
- APK: `dist/HryFine-Rust-0.6.0-arm64.apk` (versionName 0.6.0, versionCode 6000).
