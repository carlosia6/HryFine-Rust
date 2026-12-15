<div align="center">

<img src="assets/logo/logo.png" alt="HryFine Rust" width="150">

# HryFine Rust

**Controla tu smartwatch HryFine sin anuncios, sin telemetría y sin cuentas cerradas.**

<p>
  <a href="https://github.com/carlosia6/HryFine-Rust/releases/latest">
    <img src="https://img.shields.io/badge/Descargar-HryFine%20Rust.apk-2f74c0?style=for-the-badge&logo=android&logoColor=white" alt="Descargar">
  </a>
  <a href="#c%C3%B3mo-se-usa">
    <img src="https://img.shields.io/badge/C%C3%B3mo%20se%20usa-3%20pasos-3b82f6?style=for-the-badge" alt="Cómo se usa">
  </a>
</p>

Un solo `.apk` de ~7 MB. Nada de anuncios, Firebase, analítica ni cuentas obligatorias.

![versión](https://img.shields.io/badge/versi%C3%B3n-0.6.0-3b82f6)
![plataforma](https://img.shields.io/badge/Android-7.0%2B%20(arm64)-3ddc84)
![licencia](https://img.shields.io/badge/licencia-MIT-22c55e)
![rust](https://img.shields.io/badge/Rust-1.99-dea584)
![tauri](https://img.shields.io/badge/Tauri-2-24c8db)
![kotlin](https://img.shields.io/badge/BLE-Kotlin%20propio-7f52ff)

[Características](#caracter%C3%ADsticas) ·
[Cómo se usa](#c%C3%B3mo-se-usa) ·
[Ajustes del reloj](#ajustes-del-reloj) ·
[Descargar](#descargar) ·
[Compilar](#compilar-desde-el-c%C3%B3digo) ·
[Problemas](#problemas-conocidos) ·
[Privacidad](#privacidad-y-l%C3%ADmites)

<img src="docs/captura-escaneo.png" alt="HryFine Rust buscando el reloj" width="860">

</div>

---

## Características

- **Conexión BLE directa al reloj**, sin pasar por la nube de HryFine: batería, firmware, perfil de pantalla (`rid` / `shape` / `format_id`), tamaño máximo de esfera y esferas instaladas.
- **Búsqueda de reloj que prioriza el tuyo**: ordena primero el reloj HryFine (`Smartwatch`, nombres `Hry*`, `E06B*` o dispositivos que anuncian el servicio NUS/OTA), marca **Tu reloj** cuando coincide con la última dirección guardada y esconde los demás dispositivos cercanos en una sección plegable.
- **Conexión al último reloj en un toque**, también desde la hoja de búsqueda, para cuando el reloj ya no se está anunciando.
- **Primera vez sin líos**: el escaneo activo de 10 s encuentra el reloj aunque el nombre llegue en el scan response; si HryFine sigue en segundo plano, la app te avisa de que lo cierres por completo.
- **Acciones rápidas**: sincronizar hora (`02/01`) y hacer vibrar el reloj (`02/0B`).
- **Tienda de esferas gratuitas** compatible con el perfil real del reloj: catálogo de 80 esferas para `rid=10, shape=1, format_id=8`, búsqueda, paginación, miniaturas descargadas por Rust y caché en disco (lista 24 h, miniaturas y `.bin`).
- **Instalación OTA por `0000FF00`** (`D5`/`D6` + CRC-8) con progreso, activación automática y refresco de la lista de esferas. Puedes ver cuál está **Activa**, cuáles **Instaladas**, activar cualquier esfera instalada (`0F/03`) y **reinstalar** la anterior sin volver a descargarla.
- **Salud y actividad (`05/xx`)**: pasos, distancia, calorías, sueño, frecuencia cardiaca y presión arterial; selector de día con conservación de los días ya descargados. Todo se guarda solo en el teléfono.
- **Ejercicio y estadísticas**: registra caminar, correr, ciclismo, senderismo o fuerza con cronómetro, y consulta actividad y estadísticas deportivas por semana, mes o año.
- **Ajustes del reloj reconstruidos del APK original**: idioma español correcto (`02/15 [04]`), alarmas (hasta 7), recordatorio para beber agua, sedentarismo, levantar la muñeca, sueño, no molestar, método de uso, ahorro de energía, cámara remota, monitorización cardiaca, formato 24 h, unidades y más.
- **Botón atrás de Android cuidado**: cierra paneles, vuelve a Inicio desde cualquier pestaña y pide confirmación (**¿Salir de HryFine Rust?**) antes de cerrar la app.
- **Interfaz táctil ligera y sin rebordes de navegador**: sin selección de texto ni menú contextual al mantener pulsado, sin animaciones GPU costosas y adaptada a vertical y horizontal.
- **Sin anuncios, sin Firebase, sin analítica y sin permisos de SMS, llamadas, contactos o almacenamiento.** Solo Bluetooth e Internet.

---

## Cómo se usa

**1. Cierra HryFine por completo** — no basta con volver a Inicio. Ve a *Ajustes del teléfono › Aplicaciones › HryFine › Forzar detención* (o desactiva su Bluetooth). Mientras HryFine está conectado, el reloj deja de anunciarse y no aparecerá en la búsqueda.

**2. Conecta el reloj** — abre **Reloj** y pulsa `Buscar reloj`. Acepta los permisos de Bluetooth la primera vez. Cuando termine el escaneo (10 s), el reloj aparece arriba con la etiqueta **Tu reloj** o **Reloj HryFine**; pulsa sobre él para conectar. En las siguientes veces también puedes pulsar directamente `Conectar al último reloj`.

**3. Usa las pestañas** — **Inicio** (resumen diario), **Reloj** (estado, acciones rápidas, esferas instaladas), **Salud** (sincronizar historial), **Tienda** (esferas gratuitas) y **Ajustes** (perfil, tienda y **Ajustes del dispositivo**).

> **Si el reloj no aparece en la búsqueda:** comprueba que el Bluetooth del reloj está activo, que está cerca del teléfono y, sobre todo, que HryFine no sigue abierto en segundo plano. HryFine suele relanzarse solo; fuérzalo a detenerse y vuelve a pulsar `Buscar reloj`. La app muestra un aviso con estos pasos cuando no detecta ningún reloj HryFine.

> **¿Y si es la primera vez?** El botón `Conectar al último reloj` solo aparece cuando ya hay una dirección guardada. La primera vez hay que usar `Buscar reloj`; con HryFine cerrado, el reloj aparece primero en la lista. Tras conectarse una vez, su dirección queda guardada para las próximas.

<div align="center">
<img src="docs/captura-inicio.png" alt="Pantalla de inicio de HryFine Rust" width="860">
</div>

### El botón atrás

- Con un panel o diálogo abierto (búsqueda, confirmación de esfera, salida): lo cierra sin salir.
- Desde cualquier pestaña o subpantalla (Reloj, Salud, Tienda, Ajustes, Ajustes del dispositivo, Ejercicio, Estadísticas): vuelve a **Inicio**.
- En **Inicio**: muestra **¿Salir de HryFine Rust?** con *Cancelar* y *Salir*. La app solo se cierra si pulsas *Salir*.
- Si hay un escaneo o una transferencia en curso, avisa para esperar y no cierra nada.

---

## Ajustes del reloj

Dentro de **Ajustes › Ajustes del dispositivo**:

| Grupo | Ajustes |
|---|---|
| Pantalla e idioma | Idioma del reloj (39 idiomas oficiales; español = código `4`), formato 24 h, unidades métricas |
| Salud y bienestar | Monitorización cardiaca, monitorización del sueño, levantar la muñeca con horario, no molestar con horario, temperatura, oxígeno en sangre |
| Recordatorios | Alarmas (hasta 7, días L–D), recordatorio para beber agua (horario, intervalo, pausa de comida), sedentarismo (horario, intervalo) |
| Dispositivo | Método de uso, ahorro de energía, cámara remota (foto remota) |

> Algunos ajustes dependen del firmware del reloj. El modelo probado (`E06B_T39`) no reporta temperatura ni SpO2, así que esos interruptores se envían pero el reloj puede ignorarlos. La fecha/día en español de una esfera depende de que la propia esfera use el idioma del firmware.

---

## Descargar

**[HryFine Rust 0.6.0 para Android (APK firmado, arm64, ~7 MB)](https://github.com/carlosia6/HryFine-Rust/releases/latest)**

- Requisitos: Android 7.0 o superior (API 24) y teléfono `arm64-v8a`.
- Instálalo desde el teléfono o con `adb install -r HryFine-Rust-0.6.0-arm64.apk`.
- El APK está firmado con esquemas v2/v3. Mantiene el mismo paquete `com.hryfire.app` que las versiones anteriores, así que actualiza sobre HryFire 0.5.1 conservando perfil, ajustes y datos guardados.
- La primera vez que pulses **Buscar reloj**, Android pedirá permisos de Bluetooth (escanear y conectar). No pide ubicación en Android 12+.

---

## Compilar desde el código

Requisitos: Rust con targets Android, Node.js, JDK 21, Android SDK (plataformas 36/37, build-tools 36.1.0) y NDK 27.

```powershell
cd apps\hryfire
npm install
$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$env:NDK_HOME="$env:ANDROID_HOME\ndk\27.0.12077973"
$env:JAVA_HOME="C:\Program Files\Java\jdk-21"

# Depuración (WebView inspeccionable con chrome://inspect)
npx tauri android build --apk --debug --target aarch64 --ci

# Release (Rust optimizado con opt-level="z", LTO y strip)
npx tauri android build --apk --target aarch64 --ci

# Firmar (desde la raíz del repo)
cd ..\..
$bt="$env:ANDROID_HOME\build-tools\36.1.0"
& "$bt\apksigner.bat" sign --ks apps\hryfire\hryfire-release.keystore --ks-key-alias hryfire `
  --ks-pass pass:hryfire --key-pass pass:hryfire `
  --out dist\HryFine-Rust-0.6.0-arm64.apk `
  apps\hryfire\src-tauri\gen\android\app\build\outputs\apk\universal\release\app-universal-release-unsigned.apk
& "$bt\apksigner.bat" verify --verbose dist\HryFine-Rust-0.6.0-arm64.apk
```

El keystore `apps/hryfire/hryfire-release.keystore` (alias `hryfire`, contraseña `hryfire`) es de desarrollo/prueba. Para publicar o para una instalación a largo plazo, genera tu propio keystore y guárdalo fuera del repositorio.

> El proyecto Android nativo vive en `apps/hryfire/src-tauri/gen/android`. Ahí están las personalizaciones que no se regeneran solas: `BlePlugin.kt`, `MainActivity.kt`, iconos de la app, permisos del manifiesto y reglas de ProGuard. No borres `gen/android` sin conservarlas.

### Pruebas

```powershell
cargo test --workspace        # 42 tests unitarios del núcleo de protocolo
```

Verificado en el teléfono real (Infinix X6873 + reloj `E06B_T39` / `Smartwatch`):

- Escaneo con HryFine detenido: el reloj aparece **primero** con la etiqueta **Tu reloj**; el resto de dispositivos cercanos queda plegado.
- Conexión desde el escaneo en una instalación sin dirección guardada (primera vez) y conexión directa al último reloj.
- Batería, firmware `V2.3`, perfil `rid=10 / shape=1 / format_id=8`, máximo 73 728 bytes y 5 esferas instaladas.
- Tienda: 80 esferas gratuitas, miniaturas y descarga; instalación OTA de una esfera gratuita y activación.
- Salud: sincronización `05/xx` y guardado local; ajustes del dispositivo, idioma español (`02/15 [04]`), ejercicio y estadísticas.
- Botón atrás: paneles, vuelta a Inicio y confirmación de salida.

---

## Problemas conocidos

| Síntoma | Causa y solución |
|---|---|
| Al pulsar **Buscar reloj** no aparece el reloj y sí otros dispositivos | HryFine sigue abierto en segundo plano (aunque no lo veas) y mantiene el reloj ocupado, por lo que deja de anunciarse. Fuerza su detención en *Ajustes › Aplicaciones › HryFine › Forzar detención*, activa el Bluetooth del reloj y vuelve a escanear. También puedes usar `Conectar al último reloj`. |
| El reloj aparece en la lista pero no conecta | Solo un móvil puede mantener la conexión BLE a la vez. Cierra HryFine y cualquier otro dispositivo que esté conectado al reloj; acerca el reloj al teléfono y reintenta. |
| La tienda muestra «Vista previa no disponible» en alguna esfera | El CDN público de miniaturas a veces tarda o falla; la app reintenta y, si no, muestra la tarjeta con su título. La instalación de la esfera no depende de la miniatura. |
| La esfera no cambia el idioma de los días | El comando de idioma (`02/15`) ya se envía con el código correcto (`4` = español). Si la esfera trae los días pintados en inglés, no cambia con el idioma del firmware. |
| Temperatura u oxígeno en sangre no hacen nada | El reloj `E06B_T39` declara en sus capacidades que no reporta esas métricas. Otros modelos pueden soportarlas. |
| No aparecen frecuencia cardiaca o presión arterial en Salud | Depende de lo que el reloj tenga guardado y envíe en el historial. En las pruebas reales solo envió pasos, sueño y totales. |
| Las esferas instaladas cambian solas | Si vuelves a abrir HryFine y sincroniza su propia esfera activa, puede reemplazar la que instalaste con HryFine Rust. |
| Quiero borrar esferas de fábrica o quitar el deslizamiento entre esferas | No se encontró un comando para eso en el bytecode; lo controla el firmware del reloj. Sí puedes elegir cuál queda activa e instalar/reinstalar esferas. |
| Se pierden los ajustes al reinstalar | Solo ocurre si firmas con otro keystore: hay que desinstalar antes. El reloj no se modifica. |

---

## Privacidad y límites

- HryFine Rust **no incluye SDKs de anuncios, analítica ni rastreadores**, y no pide cuenta personal.
- La red se usa solo para el catálogo público de la tienda: lista, miniaturas y descarga de esferas gratuitas. Para reclamar una esfera gratuita se abre una sesión anónima con un UUID aleatorio; no se envía ningún dato personal.
- Solo se instalan **esferas gratuitas**; las de pago no están soportadas.
- Las esferas pertenecen a sus autores. HryFine Rust no aloja ni vende esferas; úsalo solo con contenido que puedas usar legalmente.
- Salud, entrenamientos, ajustes y perfil se guardan únicamente en el teléfono (`localStorage` de la WebView y caché local de la app).
- La conexión BLE vive mientras la app está en primer plano; no hay servicio en segundo plano ni notificaciones entrantes todavía.
- Proyecto independiente sin relación con Lianhe Zhuli (HryFine).

---

## Cómo está hecho

```text
apps/hryfire/
  ui/                                # HTML + CSS + JS vanilla, sin bundler ni frameworks
    assets/logo.png                  # logo de la app (cabecera y pantalla de conexión)
  src-tauri/src/lib.rs               # tienda y caché en Rust (reqwest + rustls)
  src-tauri/build.rs                 # ACL del plugin BLE en línea
  src-tauri/icons/                   # iconos de escritorio y Android
  src-tauri/gen/android/
    app/src/main/java/com/hryfire/app/
      BlePlugin.kt                   # escaneo BLE, GATT, NUS, OTA, salud y ajustes (Kotlin)
      MainActivity.kt                # registro del plugin y botón atrás nativo
    app/src/main/res/                # iconos de lanzador, nombre y tema
crates/
  hryfine-core/                      # protocolo DF/FD + OTA + salud (Rust, sin dependencias)
  hryfine-cli/                       # CLI de escritorio con btleplug (selftest, scan, info)
assets/logo/logo.png                 # logo del proyecto (esquinas transparentes)
docs/
  investigacion-hryfine.md           # protocolo BLE, API de la tienda, endpoints y SDKs del APK
  salud-hryfine.md                   # protocolo de salud 05/xx y pruebas
  captura-inicio.png, captura-escaneo.png
tools/
  hryfine_store.py                   # catálogo, detalle y descarga de esferas gratuitas
  cdp.mjs, cdp_eval.mjs              # depuración de la WebView (builds debug)
android/probe/                       # sonda Java de solo lectura usada para validar el protocolo
```

- **Rust + Tauri 2** para la app Android (~7 MB, `opt-level = "z"`, LTO, `strip`), con el catálogo y las descargas pasando por Rust y sin peticiones de red desde la WebView.
- **Plugin BLE Kotlin propio** (`BlePlugin.kt`, sin SDKs de terceros): escaneo con detección de servicio NUS/OTA, conexión GATT con cola única y reintentos, tramas `DF`/`FD` con ACK, NUS `6E400001`, OTA `0000FF00` (`D5`/`D6` + CRC-8), historial de salud y ajustes del dispositivo.
- **Núcleo Rust independiente** (`crates/hryfine-core`) con 42 tests unitarios: tramas, capacidades, firmware, esferas, OTA y salud.
- Documentación técnica completa en [apps/hryfire/README.md](apps/hryfire/README.md), [docs/investigacion-hryfine.md](docs/investigacion-hryfine.md) y [docs/salud-hryfine.md](docs/salud-hryfine.md).
- CLI de escritorio y utilidades: [crates/hryfine-cli](crates/hryfine-cli) y [tools/hryfine_store.py](tools/hryfine_store.py).

---

## Novedades 0.6.0

- **Nombre e identidad nuevos:** la app pasa a llamarse **HryFine Rust** en el lanzador, la cabecera, los diálogos y el README, con el logo nuevo en todos los iconos (lanzador Android, iconos Tauri y pantalla de conexión).
- **Búsqueda de reloj arreglada:** el orden de prioridad estaba invertido y enterraba el reloj al final; ahora el reloj HryFine aparece primero con etiqueta **Tu reloj / Reloj HryFine**, los dispositivos sin nombre ya no se descartan, se detecta el servicio NUS/OTA en el advertisement y los demás dispositivos cercanos quedan plegados.
- **Primera vez más claro:** escaneo de 10 s, botón `Conectar directamente al último reloj` también dentro de la hoja de búsqueda y aviso explícito cuando HryFine sigue en segundo plano.
- **Versión 0.6.0** (versionCode 6000), mismo paquete `com.hryfire.app` para conservar los datos al actualizar.

---

<div align="center">
<sub>Hecho con Rust y Tauri. Licencia MIT. HryFine Rust no está afiliado a Lianhe Zhuli.</sub>
</div>
