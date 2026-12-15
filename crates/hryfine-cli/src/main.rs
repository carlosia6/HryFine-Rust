//! `hryfine-cli`: cliente BLE de solo lectura para relojes HryFine.
//!
//! Uso:
//!   hryfine-cli scan [--timeout 10] [--all]
//!   hryfine-cli info [--name <substr>] [--address <addr>] [--timeout 10] [--raw]
//!   hryfine-cli selftest
//!
//! `info` solo envía consultas de lectura:
//!   - lectura GATT estándar de batería (180F/2A19)
//!   - `19/00` capacidades (de ahí salen rid, shape y format_id)
//!   - `F3/00` versión y nombre de proyecto del firmware
//!   - `0F/01` lista de esferas instaladas (respuesta `0F/09`)
//! No cambia ajustes, no escribe esferas y no envía datos a ninguna nube.

use std::error::Error;
use std::time::Duration;

use btleplug::api::{
    Central, CharPropFlags, Characteristic, Manager as _, Peripheral as _, ScanFilter, WriteType,
};
use btleplug::platform::{Adapter, Manager, Peripheral};
use futures::stream::{Stream, StreamExt};
use hryfine_core::commands;
use hryfine_core::{
    ack_for, parse_capabilities, parse_device_info, parse_watch_faces, DataFrame, FrameAccumulator,
    Packet,
};
use uuid::Uuid;

const BATTERY_SERVICE: &str = "0000180f-0000-1000-8000-00805f9b34fb";
const BATTERY_LEVEL_CHAR: &str = "00002a19-0000-1000-8000-00805f9b34fb";

type BoxError = Box<dyn Error + Send + Sync>;

fn hex(bytes: &[u8]) -> String {
    bytes
        .iter()
        .map(|b| format!("{b:02X}"))
        .collect::<Vec<_>>()
        .join(" ")
}

fn norm(uuid: &Uuid) -> String {
    uuid.to_string().to_lowercase()
}

fn is_known_service(uuid: &str) -> bool {
    uuid.starts_with("6e400001") || uuid.starts_with("6e40ff01") || uuid.starts_with("0000ff00")
}

fn score_write_char(uuid: &str) -> Option<u8> {
    if uuid.starts_with("6e400002") {
        Some(0) // preferida: NUS RX estándar
    } else if uuid.starts_with("6e40ff02") {
        Some(1) // variante IPS
    } else {
        None
    }
}

fn score_notify_char(uuid: &str) -> Option<u8> {
    if uuid.starts_with("6e400003") {
        Some(0)
    } else if uuid.starts_with("6e40ff03") {
        Some(1)
    } else {
        None
    }
}

#[derive(Clone, Debug)]
struct DeviceRow {
    peripheral: Peripheral,
    name: String,
    address: String,
    services: Vec<String>,
    rssi: Option<i16>,
}

async fn adapter() -> Result<Adapter, BoxError> {
    let manager = Manager::new().await?;
    let adapters = manager.adapters().await?;
    adapters.into_iter().next().ok_or_else(|| {
        "No se encontró ningún adaptador Bluetooth BLE en este equipo. \
         En Windows hace falta un adaptador Bluetooth (USB o interno) encendido. \
         Sin él, usa la app Android o ejecuta esta CLI en un PC con Bluetooth."
            .into()
    })
}

async fn scan_rows(
    adapter: &Adapter,
    scan_time: Duration,
    include_unnamed: bool,
) -> Result<Vec<DeviceRow>, BoxError> {
    adapter.start_scan(ScanFilter::default()).await?;
    tokio::time::sleep(scan_time).await;
    adapter.stop_scan().await?;

    let mut rows = Vec::new();
    for peripheral in adapter.peripherals().await? {
        let Ok(Some(props)) = peripheral.properties().await else {
            continue;
        };
        let name = props.local_name.unwrap_or_default();
        let services: Vec<String> = props.services.iter().map(norm).collect();
        let interesting = is_known_service_iter(&services) || looks_like_watch_name(&name);
        if !include_unnamed && name.is_empty() && !interesting {
            continue;
        }
        rows.push(DeviceRow {
            peripheral,
            name,
            address: props.address.to_string(),
            services,
            rssi: props.rssi,
        });
    }
    rows.sort_by(|a, b| {
        let ai = is_known_service_iter(&a.services) || looks_like_watch_name(&a.name);
        let bi = is_known_service_iter(&b.services) || looks_like_watch_name(&b.name);
        bi.cmp(&ai).then_with(|| a.name.cmp(&b.name))
    });
    Ok(rows)
}

fn is_known_service_iter(services: &[String]) -> bool {
    services.iter().any(|s| is_known_service(s))
}

fn looks_like_watch_name(name: &str) -> bool {
    let n = name.to_lowercase();
    ["smartwatch", "hry", "laxas", "watch", "band", "fit"]
        .iter()
        .any(|k| n.contains(k))
}

fn cmd_scan(timeout: Duration, all: bool) -> Result<(), BoxError> {
    let rt = tokio::runtime::Runtime::new()?;
    rt.block_on(async {
        let adapter = adapter().await?;
        let rows = scan_rows(&adapter, timeout, all).await?;
        if rows.is_empty() {
            println!("No se encontraron dispositivos BLE. ¿Está el reloj cerca y con Bluetooth encendido?");
            return Ok(());
        }
        for row in &rows {
            let rssi = row.rssi.map(|v| format!("{v} dBm")).unwrap_or_else(|| "-".into());
            let known = if is_known_service_iter(&row.services) || looks_like_watch_name(&row.name) {
                " <-- candidato"
            } else {
                ""
            };
            println!("{:<24} {:<18} rssi={:<8} servicios={}{known}", row.name, row.address, rssi, row.services.len());
            for s in &row.services {
                println!("    servicio {s}");
            }
        }
        Ok(())
    })
}

fn pick_device<'a>(
    rows: &'a [DeviceRow],
    name: Option<&str>,
    address: Option<&str>,
) -> Result<&'a DeviceRow, BoxError> {
    if let Some(addr) = address {
        let addr = addr.to_lowercase();
        return rows
            .iter()
            .find(|r| r.address.to_lowercase() == addr)
            .ok_or_else(|| {
                format!("No se encontró el dispositivo con dirección {addr} en el escaneo").into()
            });
    }
    if let Some(name) = name {
        let name = name.to_lowercase();
        let matches: Vec<&DeviceRow> = rows
            .iter()
            .filter(|r| r.name.to_lowercase().contains(&name))
            .collect();
        return match matches.as_slice() {
            [one] => Ok(one),
            [] => Err(
                format!("Ningún dispositivo se llama como '{name}'. Ejecuta `scan --all`.").into(),
            ),
            many => {
                let list = many
                    .iter()
                    .map(|r| format!("  {} ({})", r.name, r.address))
                    .collect::<Vec<_>>()
                    .join("\n");
                Err(
                    format!("Varios dispositivos coinciden con '{name}'; usa --address:\n{list}")
                        .into(),
                )
            }
        };
    }
    let candidates: Vec<&DeviceRow> = rows
        .iter()
        .filter(|r| is_known_service_iter(&r.services) || looks_like_watch_name(&r.name))
        .collect();
    match candidates.as_slice() {
        [one] => Ok(one),
        [] => {
            let list = rows
                .iter()
                .map(|r| format!("  {} ({})", r.name, r.address))
                .collect::<Vec<_>>()
                .join("\n");
            Err(format!("No se encontró un reloj candidato. Dispositivos vistos:\n{list}\nPrueba `info --name <nombre>` o `--address <dir>`.").into())
        }
        many => {
            let list = many
                .iter()
                .map(|r| format!("  {} ({})", r.name, r.address))
                .collect::<Vec<_>>()
                .join("\n");
            Err(format!("Varios candidatos; indica --name o --address:\n{list}").into())
        }
    }
}

fn choose_chars(chars: &[Characteristic]) -> Result<(Characteristic, Characteristic), BoxError> {
    let mut write: Option<(u8, &Characteristic)> = None;
    let mut notify: Option<(u8, &Characteristic)> = None;
    for c in chars {
        let u = norm(&c.uuid);
        if let Some(score) = score_write_char(&u) {
            if c.properties.contains(CharPropFlags::WRITE)
                || c.properties.contains(CharPropFlags::WRITE_WITHOUT_RESPONSE)
            {
                if write.as_ref().map_or(true, |(s, _)| score < *s) {
                    write = Some((score, c));
                }
            }
        }
        if let Some(score) = score_notify_char(&u) {
            if c.properties.contains(CharPropFlags::NOTIFY) {
                if notify.as_ref().map_or(true, |(s, _)| score < *s) {
                    notify = Some((score, c));
                }
            }
        }
    }
    let write = write
        .map(|(_, c)| c.clone())
        .ok_or("El reloj no expone la característica de escritura 6E400002/6E40FF02")?;
    let notify = notify
        .map(|(_, c)| c.clone())
        .ok_or("El reloj no expone la característica de notificación 6E400003/6E40FF03")?;
    Ok((write, notify))
}

async fn write_cmd(
    peripheral: &Peripheral,
    write_char: &Characteristic,
    data: &[u8],
) -> Result<(), BoxError> {
    match peripheral
        .write(write_char, data, WriteType::WithoutResponse)
        .await
    {
        Ok(()) => Ok(()),
        Err(first) => peripheral
            .write(write_char, data, WriteType::WithResponse)
            .await
            .map_err(|second| {
                format!("fallo al escribir en el reloj: {first}; con respuesta: {second}").into()
            }),
    }
}

/// Envía una consulta y espera una trama DF con `cat` (y `sub`, si se indica).
/// Confirma con ACK todas las tramas DF que lleguen, como hace la app oficial.
#[allow(clippy::too_many_arguments)]
async fn send_and_wait<S>(
    peripheral: &Peripheral,
    write_char: &Characteristic,
    notifications: &mut S,
    acc: &mut FrameAccumulator,
    command: &[u8],
    want_cat: u8,
    want_sub: Option<u8>,
    timeout: Duration,
    raw: bool,
) -> Result<Option<DataFrame>, BoxError>
where
    S: Stream<Item = btleplug::api::ValueNotification> + Unpin,
{
    write_cmd(peripheral, write_char, command).await?;
    let label = format!("TX {}", hex(command));
    if raw {
        println!("  {label}");
    }
    let deadline = tokio::time::Instant::now() + timeout;
    loop {
        let now = tokio::time::Instant::now();
        if now >= deadline {
            return Ok(None);
        }
        let remaining = deadline - now;
        let notif = match tokio::time::timeout(remaining, notifications.next()).await {
            Err(_) => return Ok(None),
            Ok(None) => {
                return Err("la conexión BLE se cerró mientras se esperaba respuesta".into())
            }
            Ok(Some(n)) => n,
        };
        if raw {
            println!("  RX {}", hex(&notif.value));
        }
        for packet in acc.push(&notif.value) {
            match packet {
                Packet::Ack(ack) => {
                    if raw {
                        println!(
                            "    ACK cat=0x{:02X} sub=0x{:02X} aux={} status={}",
                            ack.cat, ack.sub, ack.aux, ack.status
                        );
                    }
                }
                Packet::Data(data) => {
                    // El reloj deja de enviar si no se confirma cada DF.
                    let ack = ack_for(&data);
                    let _ = write_cmd(peripheral, write_char, &ack).await;
                    if raw {
                        println!(
                            "    DF cat=0x{:02X} sub=0x{:02X} payload={}",
                            data.cat,
                            data.sub,
                            hex(&data.payload)
                        );
                    }
                    if data.cat == want_cat && want_sub.map_or(true, |s| s == data.sub) {
                        return Ok(Some(data));
                    }
                }
            }
        }
    }
}

fn cmd_info(
    name: Option<&str>,
    address: Option<&str>,
    timeout: Duration,
    raw: bool,
) -> Result<(), BoxError> {
    let rt = tokio::runtime::Runtime::new()?;
    rt.block_on(async {
        let adapter = adapter().await?;
        let rows = scan_rows(&adapter, Duration::from_secs(6), false).await?;
        if rows.is_empty() {
            return Err("No se encontraron dispositivos BLE en el escaneo".into());
        }
        let row = pick_device(&rows, name, address)?;
        println!(
            "Conectando a {} ({})...",
            if row.name.is_empty() {
                "(sin nombre)"
            } else {
                &row.name
            },
            row.address
        );

        let peripheral = row.peripheral.clone();
        peripheral.connect().await?;
        let result = run_info(&peripheral, timeout, raw).await;
        let _ = peripheral.disconnect().await;
        result
    })
}

async fn run_info(peripheral: &Peripheral, timeout: Duration, raw: bool) -> Result<(), BoxError> {
    peripheral.discover_services().await?;
    let chars: Vec<Characteristic> = peripheral.characteristics().into_iter().collect();
    let (write_char, notify_char) = choose_chars(&chars)?;
    println!(
        "Canal BLE: escritura {} / notificación {}",
        write_char.uuid, notify_char.uuid
    );

    peripheral.subscribe(&notify_char).await?;
    let mut notifications = peripheral.notifications().await?;

    // 1. Lecturas GATT estándar (sin efectos secundarios): batería y Device Info.
    let read_char = |c: &Characteristic| c.properties.contains(CharPropFlags::READ);
    let battery_char = chars.iter().find(|c| {
        norm(&c.uuid) == BATTERY_LEVEL_CHAR
            && norm(&c.service_uuid) == BATTERY_SERVICE
            && read_char(c)
    });
    match battery_char {
        Some(c) => match tokio::time::timeout(Duration::from_secs(5), peripheral.read(c)).await {
            Ok(Ok(bytes)) if !bytes.is_empty() => {
                println!("Batería: {} % (GATT {})", bytes[0], hex(&bytes));
            }
            Ok(Ok(_)) => println!("Batería: el reloj devolvió una lectura vacía"),
            Ok(Err(e)) => println!("Batería: no se pudo leer 2A19 ({e})"),
            Err(_) => println!("Batería: tiempo agotado leyendo 2A19"),
        },
        None => println!("Batería: el reloj no expone 180F/2A19; se omite"),
    }

    // La app oficial lee 00002A26/2A27/2A28/2A25 de Device Information (180A) al
    // conectar; en algunos relojes la respuesta de esas lecturas empieza por 0xAA
    // y contiene las capacidades. Las leemos e imprimimos como diagnóstico.
    let mut feature_from_gatt: Option<Vec<u8>> = None;
    for (uuid, label) in [
        (
            "00002a26-0000-1000-8000-00805f9b34fb",
            "Firmware Revision (2A26)",
        ),
        (
            "00002a27-0000-1000-8000-00805f9b34fb",
            "Hardware Revision (2A27)",
        ),
        (
            "00002a28-0000-1000-8000-00805f9b34fb",
            "Software Revision (2A28)",
        ),
        (
            "00002a25-0000-1000-8000-00805f9b34fb",
            "Serial Number (2A25)",
        ),
    ] {
        let Some(c) = chars.iter().find(|c| {
            norm(&c.uuid) == uuid && norm(&c.service_uuid).starts_with("0000180a") && read_char(c)
        }) else {
            continue;
        };
        match tokio::time::timeout(Duration::from_secs(4), peripheral.read(c)).await {
            Ok(Ok(bytes)) => {
                let printable = String::from_utf8_lossy(&bytes)
                    .trim_matches('\0')
                    .to_string();
                println!("GATT {label}: hex={} texto={printable:?}", hex(&bytes));
                if bytes.first() == Some(&0xAA) && feature_from_gatt.is_none() {
                    feature_from_gatt = Some(bytes);
                }
            }
            Ok(Err(e)) => println!("GATT {label}: lectura fallida ({e})"),
            Err(_) => println!("GATT {label}: tiempo agotado"),
        }
    }
    if raw && !chars.is_empty() {
        println!("Características GATT:");
        for c in &chars {
            println!(
                "  {}  servicio {}  {:?}",
                c.uuid, c.service_uuid, c.properties
            );
        }
    }

    let mut acc = FrameAccumulator::new();

    // 2. Capacidades 19/00 -> perfil para la tienda (rid, shape, format_id).
    // La app no exige un subconjunto concreto en la respuesta de cat 0x19.
    let features = send_and_wait(
        peripheral,
        &write_char,
        &mut notifications,
        &mut acc,
        &commands::get_device_features(),
        commands::CAT_DEVICE_FEATURES,
        None,
        timeout,
        raw,
    )
    .await?;

    let print_caps = |prefix: &str, payload: &[u8]| -> Option<bool> {
        match parse_capabilities(payload) {
            Ok(caps) => {
                println!("{prefix} (payload {} bytes):", caps.payload_len);
                println!(
                    "  perfil tienda: rid={} shape={} format_id={}",
                    caps.rid,
                    caps.shape,
                    caps.format_id()
                );
                println!(
                    "  BLE3={} oxígeno={} temperatura={} contactos={} vibración={}",
                    caps.is_ble3,
                    caps.blood_oxygen,
                    caps.show_temperature,
                    caps.show_contact,
                    caps.viber
                );
                println!(
                    "  esferas: seleccionar={} personalizar={} subir={} elegir_papel={}",
                    caps.watchface_set,
                    caps.watchface_customize,
                    caps.watchface_push,
                    caps.choose_paper
                );
                println!(
                    "  code_format={} 565bmp={} is8Bytes={} binPreview={}",
                    caps.code_format, caps.is_565_bmp, caps.is_8_bytes, caps.bin_preview
                );
                println!(
                    "  bytes [0..4]={} [16..19]={}",
                    hex(&caps.raw_head),
                    hex(&caps.raw_tail)
                );
                Some(caps.is_8_bytes)
            }
            Err(e) => {
                println!(
                    "{prefix}: respuesta no reconocida ({e}); payload={}",
                    hex(payload)
                );
                None
            }
        }
    };

    let mut is_8_bytes = false;
    let mut caps_ok = false;
    match &features {
        Some(frame) => {
            if let Some(v) = print_caps("Capacidades 19/00", &frame.payload) {
                is_8_bytes = v;
                caps_ok = true;
            } else if let Some(bytes) = &feature_from_gatt {
                println!(
                    "Capacidades 19/00: se usa la lectura GATT con marca 0xAA como alternativa"
                );
                if let Some(v) = print_caps("Capacidades (GATT)", bytes) {
                    is_8_bytes = v;
                    caps_ok = true;
                }
            }
        }
        None => {
            println!("Capacidades 19/00: sin respuesta en {timeout:?}");
            if let Some(bytes) = &feature_from_gatt {
                if let Some(v) = print_caps("Capacidades (GATT)", bytes) {
                    is_8_bytes = v;
                    caps_ok = true;
                }
            }
        }
    }
    if !caps_ok {
        println!("Aviso: sin capacidades válidas; para las esferas se asume código de 2 bytes (format_id=2)");
    }

    // 3. Información de firmware F3/00 (la app tampoco filtra por sub).
    let info = send_and_wait(
        peripheral,
        &write_char,
        &mut notifications,
        &mut acc,
        &commands::get_device_info(),
        commands::CAT_DEVICE_INFO,
        None,
        timeout,
        raw,
    )
    .await?;
    match &info {
        Some(frame) => match parse_device_info(&frame.payload) {
            Ok(d) => println!(
                "Firmware F3/00: versión={:?} proyecto={:?}",
                d.firmware_version, d.firmware_name
            ),
            Err(e) => println!(
                "Firmware F3/00: no reconocido ({e}); payload={}",
                hex(&frame.payload)
            ),
        },
        None => println!("Firmware F3/00: sin respuesta en {timeout:?}"),
    }

    // 4. Esferas instaladas 0F/01 -> respuesta 0F/09.
    let faces = send_and_wait(
        peripheral,
        &write_char,
        &mut notifications,
        &mut acc,
        &commands::get_installed_watch_faces(),
        commands::CAT_WATCH_FACE,
        Some(commands::SUB_WATCH_FACE_LIST_RESPONSE),
        timeout,
        raw,
    )
    .await?;
    match &faces {
        Some(frame) => {
            match parse_watch_faces(&frame.payload, is_8_bytes) {
                Ok(list) => {
                    println!(
                        "Esferas instaladas (0F/09): activa={} total={} (códigos de {} bytes)",
                        list.current,
                        list.count,
                        if is_8_bytes { 8 } else { 2 }
                    );
                    for (i, code) in list.codes.iter().enumerate() {
                        let marker = if *code == list.current {
                            "  <-- activa"
                        } else {
                            ""
                        };
                        println!("  [{i:>2}] {code}{marker}");
                    }
                    if let (Some(u64v), Some(u32v)) = (list.trailing_u64, list.trailing_u32) {
                        println!("  cola: defaultPaperSize={u64v} (u64 BE) defaultDialSize={u32v} (u32 BE)");
                    }
                }
                Err(e) => println!(
                    "Esferas 0F/09: no reconocido ({e}); payload={}",
                    hex(&frame.payload)
                ),
            }
        }
        None => println!("Esferas instaladas 0F/01: sin respuesta en {timeout:?}"),
    }

    if !acc.pending().is_empty() {
        println!(
            "Aviso: quedaron {} bytes sin formar trama: {}",
            acc.pending().len(),
            hex(acc.pending())
        );
    }
    Ok(())
}

fn cmd_selftest() -> Result<(), BoxError> {
    // Comprueba que el núcleo compilado enlaza y que las tramas son coherentes.
    let f = commands::get_device_features();
    if f != [0xDF, 0x00, 0x05, 0xFE, 0x19, 0x01, 0x00, 0x00, 0x00] {
        return Err("la trama 19/00 no coincide con la esperada".into());
    }
    let mut acc = FrameAccumulator::new();
    let mut sample = hryfine_core::build_frame(0x19, 0x00, &[0xAA, 0x03, 0x51, 0x01]);
    sample.extend_from_slice(&hryfine_core::build_ack(0x19, 0x00, 0, 1));
    let packets = acc.push(&sample);
    if packets.len() != 2 {
        return Err("el acumulador no separó las dos tramas de prueba".into());
    }
    let caps = parse_capabilities(&[0xAA, 0x01, 0x51, 0x01]).map_err(|e| e.to_string())?;
    if caps.rid != 1 || caps.shape != 1 || caps.format_id() != "2" {
        return Err("el parser de capacidades devolvió un perfil inesperado".into());
    }
    println!("selftest OK: tramas, ACK, acumulador y parser de capacidades funcionan");
    Ok(())
}

fn usage() -> &'static str {
    "Uso:\n  hryfine-cli scan [--timeout <seg>] [--all]\n  hryfine-cli info [--name <substr>] [--address <dir>] [--timeout <seg>] [--raw]\n  hryfine-cli selftest\n\n`info` es de solo lectura: batería GATT, capacidades 19/00, firmware F3/00 y esferas instaladas 0F/01."
}

fn parse_secs(s: &str) -> Result<Duration, BoxError> {
    let n: u64 = s.parse().map_err(|_| format!("segundos inválidos: {s}"))?;
    Ok(Duration::from_secs(n.max(1)))
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    if args.is_empty() || matches!(args[0].as_str(), "-h" | "--help" | "help") {
        println!("{}", usage());
        return;
    }
    let result = match args[0].as_str() {
        "selftest" => cmd_selftest(),
        "scan" => {
            let mut timeout = Duration::from_secs(8);
            let mut all = false;
            let mut i = 1;
            let mut err = None;
            while i < args.len() {
                match args[i].as_str() {
                    "--all" => all = true,
                    "--timeout" => {
                        i += 1;
                        match args.get(i).map(|s| parse_secs(s)) {
                            Some(Ok(d)) => timeout = d,
                            Some(Err(e)) => {
                                err = Some(e);
                                break;
                            }
                            None => {
                                err = Some("falta el valor de --timeout".into());
                                break;
                            }
                        }
                    }
                    other => {
                        err = Some(format!("opción desconocida: {other}").into());
                        break;
                    }
                }
                i += 1;
            }
            match err {
                Some(e) => Err(e),
                None => cmd_scan(timeout, all),
            }
        }
        "info" => {
            let mut name: Option<String> = None;
            let mut address: Option<String> = None;
            let mut timeout = Duration::from_secs(8);
            let mut raw = false;
            let mut i = 1;
            let mut err = None;
            while i < args.len() {
                match args[i].as_str() {
                    "--raw" => raw = true,
                    "--name" | "--address" | "--timeout" => {
                        let key = args[i].clone();
                        i += 1;
                        let Some(value) = args.get(i) else {
                            err = Some(format!("falta el valor de {key}").into());
                            break;
                        };
                        match key.as_str() {
                            "--name" => name = Some(value.clone()),
                            "--address" => address = Some(value.clone()),
                            _ => match parse_secs(value) {
                                Ok(d) => timeout = d,
                                Err(e) => {
                                    err = Some(e);
                                    break;
                                }
                            },
                        }
                    }
                    other => {
                        err = Some(format!("opción desconocida: {other}").into());
                        break;
                    }
                }
                i += 1;
            }
            match err {
                Some(e) => Err(e),
                None => cmd_info(name.as_deref(), address.as_deref(), timeout, raw),
            }
        }
        other => Err(format!("subcomando desconocido: {other}\n\n{}", usage()).into()),
    };
    if let Err(e) = result {
        eprintln!("error: {e}");
        std::process::exit(1);
    }
}
