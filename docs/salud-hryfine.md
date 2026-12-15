# Historial de salud y actividad (`05/xx`) — protocolo y app HryFire

Reconstruido de `SportIssuedUtil`, `HealthUtils.analusis`, `StepUtils`, `HrUtils`,
`DevBaseDataUtils` y `SleepUtils` del APK HryFine 3.8.26, y probado con el reloj
E06B_T39 (`Smartwatch`).

## Flujo

1. La app envía `05/01` (`syncAllHistory`, sin payload) por el canal NUS.
   - `DF 00 05 EB 05 01 01 00 00`
2. El reloj responde con varias tramas DF de categoría `0x05`; cada una se confirma
   con su ACK genérico `FD 00 05 <sum> 05 <sub> 00 00 01`.
3. Los subcomandos observados en el bytecode:

| Sub | Significado | Payload |
|---|---|---|
| `0x02` | Pasos por hora | fecha(2) + 24 tramos de 8 bytes: `steps:u16`, `distance:u16`, `calories:u32` (BE). `steps=0xFFFF` = sin dato. |
| `0x04` | Frecuencia cardiaca diaria | fecha(2), relleno(1), `count:u8`, luego `count` registros de 8 bytes: `segundos:u32` BE, tipo(`[4]`), `bpm` en `[7]`. Se conservan 40–160 lpm. |
| `0x05` | Presión arterial diaria | fecha(2), relleno(1), `count:u8`, registros de 8 bytes: `segundos:u32` BE, relleno(2), `sistólica` en `[6]`, `diastólica` en `[7]`. Se conservan sistólica > 50 y 30 < diastólica ≤ 200. |
| `0x09` | Resumen de sueño | fecha(2), `inicio:u16`, `ligero:u16`, `profundo:u16`, `fin:u16`, `despierto:u16` (minutos, BE). Si alguna duración > 1439 la app las pone a 0. |
| `0x0C` | Totales del día | `steps:u32`, `distance:u32`, `calories:u32` (BE, 12 bytes). Si pasos > 240 000, distancia > 192 000 o calorías > 4 464 000 se descarta el día. |
| `0x08` | Fin de la actualización | Sin payload. La app responde con `05/06 [0]` (`realTimeStep(false)`). |
| `0x0D` | Temperatura | No soportada por este reloj (`show_temperature=false`). |
| `0x0E` | Oxígeno en sangre | No soportado por este reloj (`blood_oxygen=false`). |
| `0x0F` / `0x10` | Modos de deporte / entrenamientos | Se registran como subcomandos no interpretados. |

### Fecha del reloj

`DevBaseDataUtils.getDateBean`:

```
year  = 2000 + ((b0 & 0x7F) >> 1)
month = ((b0 & 0x01) << 3) | ((b1 & 0xE0) >> 5)
day   = b1 & 0x1F
```

### Tiempo

- **Todos los enteros multibyte son BIG-ENDIAN.** La app los lee con `HexUtil.byte2IntLR`, que desplaza el primer byte a la posición más alta. Un tramo real `00 0A 00 06 00 00 00 EA` es 10 pasos, 6 de distancia y 234 kcal (no 2560/1536/3925868544, que es lo que da la lectura little-endian).
- Frecuencia cardiaca y presión arterial: segundos desde medianoche (u32 BE).
- Sueño: minutos desde medianoche (inicio y fin) y duraciones en minutos, en BE. La trama real `32 34 00 00 00 0F 02 44 00 00 00 00` es del 2025-01-20: ligero 15 min y profundo 580 min (9 h 55 min).
- Pasos por hora: el tramo `i` (0..23) corresponde a la hora `i` en punto.

## Implementación

- **Núcleo Rust** (`crates/hryfine-core/src/health.rs`):
  `sync_all_history()`, `today_history()`, `real_time_step(bool)`,
  `parse_health_frame()`, `HealthDate`, `DailyTotals`, `HourlyDay`, `HeartDay`,
  `BloodPressureDay`, `SleepDay`. Sin dependencias; 12 tests unitarios con
  vectores construidos a partir del bytecode y tramas reales del reloj.
- **Plugin Kotlin** (`apps/hryfire/.../BlePlugin.kt`): comando `ble_sync_health`.
  Envía `05/01`, interpreta cada trama `05/xx`, reinicia un temporizador de
  silencio de 5 s por trama, termina con `05/08` (o al vencer 5 s de silencio /
  15 s sin datos), envía `05/06 [0]` y devuelve un JSON con `today`, `hourly`,
  `heart`, `bloodPressure`, `sleep`, `otherSubs`, `frames`, `ended` y `reason`.
- **Interfaz** (`apps/hryfire/ui`): pestaña **Salud** con resumen (pasos,
  distancia, calorías, sueño, última frecuencia, última presión), gráfico de
  pasos por hora, listas de frecuencia cardiaca, presión arterial y sueño.
  El último resultado se guarda solo en `localStorage` del teléfono
  (`hryfire.health.v1`). No se envía nada a ninguna nube.

## Cómo probar

1. Instalar el APK, abrir HryFire y conectar el reloj (con HryFine cerrado).
2. Ir a **Salud** y pulsar **Sincronizar salud**.
3. En logcat (`adb logcat -s HryFireBle`) deben aparecer las líneas
   `health sync request 05/01`, `health frame sub=0x..`, y
   `health sync finished ... frames=.. ended=true`.
4. La UI debe mostrar el resumen y las lecturas; al desconectar, los últimos
   datos siguen visibles desde el almacenamiento local.

## Resultado real en la app HryFire 0.2.0 (release)

- Secuencia completa desde la UI (pestaña **Salud** → **Sincronizar salud**):
  `05/01` → `05/07 [01]`, `05/02` ×3 días (72 tramos), `05/09` sueño, `05/08 [01]`
  → `05/06 [00]` y ACK `05/13`/`05/06`. Log: `frames=6 hourly=72 heart=0 bp=0 sleep=1 ended=true`.
- Resumen mostrado: **117 pasos, 73 de distancia, 2 847 kcal** (suma de los tramos
  de hoy 2026-12-14) y **9 h 55 min de sueño** (registro del 2025-01-20).
- El reloj no envió tramas `05/04` (frecuencia) ni `05/05` (presión): la UI las
  muestra vacías. Tampoco reporta temperatura ni SpO2.
- Capturas de la UI en `analysis/hryfire-v020-release-*.xml` y log de la sonda
  en `analysis/health-probe-log-utf8.txt`.

## Límites conocidos

- Depende de que el reloj conserve historial en su memoria; si HryFine ya lo
  sincronizó y borró, HryFire solo verá lo que quede.
- La distancia se muestra en las unidades crudas del reloj (la app oficial
  guarda el valor tal cual en `DayStepEntity.distance`).
- Este reloj no reporta temperatura ni SpO2; esos subcomandos se ignoran.
- Datos de bienestar, no diagnósticos médicos.
