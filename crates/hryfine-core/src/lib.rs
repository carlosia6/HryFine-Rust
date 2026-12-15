//! Núcleo libre del protocolo de los relojes que usa la app HryFine
//! (`com.lianhezhuli.hyfit`).
//!
//! Este crate no hace E/S: solo construye y decodifica tramas, y parsea las
//! respuestas. La capa BLE vive en `hryfine-cli` (escritorio) o en el plugin
//! nativo de la app Tauri (Android).
//!
//! Formato observado en el APK 3.8.26:
//!
//! Trama de datos (host -> reloj y reloj -> host):
//! ```text
//! DF lenHi lenLo CKSUM cat 01 sub payHi payLo payload...
//! ```
//! - `len = payload.len() + 5` (bytes que siguen al checksum).
//! - `CKSUM = suma de todos los demás bytes (mod 256)`.
//!
//! ACK (respuesta a una trama DF, y confirmación del reloj a nuestras tramas):
//! ```text
//! FD 00 05 CKSUM cat key auxHi auxLo status
//! ```
//! - `status = 0x01` éxito; `aux = 0` en el ACK que envía la app.

pub mod capabilities;
pub mod commands;
pub mod device_info;
pub mod frame;
pub mod health;
pub mod ota;
pub mod watchface;

pub use capabilities::{parse_capabilities, Capabilities};
pub use device_info::{parse_device_info, DeviceInfo};
pub use health::{
    format_minutes_of_day, format_time_of_day, parse_health_frame, real_time_step, sync_all_history,
    today_history, BloodPressureDay, BloodPressureSample, DailyTotals, HealthDate, HealthEvent,
    HeartDay, HeartSample, HourlyDay, HourlySteps, SleepDay,
};
pub use frame::{
    ack_for, build_ack, build_frame, checksum, AckFrame, DataFrame, FrameAccumulator, Packet,
    ProtocolError,
};
pub use ota::{
    build_control, build_file_crc, build_group_crc, build_packet, build_start, crc8, decode_ack,
    file_crc, plan_groups, OtaAck, OtaError, OtaGroup, StartParams,
};
pub use watchface::{parse_watch_faces, WatchFaceList};
