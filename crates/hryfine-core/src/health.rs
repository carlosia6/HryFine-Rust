//! Historial de salud y actividad (categoría `0x05`) de los relojes HryFine.
//!
//! Reconstruido de `SportIssuedUtil`, `HealthUtils.analusis`, `StepUtils`,
//! `HrUtils`, `DevBaseDataUtils.getBloodBean` y `SleepUtils` del APK 3.8.26.
//!
//! Flujo observado en la app oficial:
//! 1. La app envía `05/01` (`syncAllHistory`) para pedir el historial.
//! 2. El reloj manda tramas DF con categoría `0x05` y distintos subcomandos:
//!    - `0x02` pasos por hora (24 tramos de 1 hora),
//!    - `0x04` frecuencia cardiaca diaria,
//!    - `0x05` presión arterial diaria,
//!    - `0x09` resumen de sueño,
//!    - `0x0C` totales del día (pasos, distancia, calorías),
//!    - `0x08` fin de la actualización del historial.
//! 3. Cada trama DF se confirma con su ACK FD (`ack_for` en `frame.rs`).
//! 4. Tras `05/08` la app envía `05/06 [0]` (`realTimeStep(false)`) y termina.

use crate::frame::build_frame;

/// Categoría de actividad/salud.
pub const CAT_SPORT: u8 = 0x05;

/// `SportIssuedUtil.syncAllHistory()` -> `05/01`.
pub const SUB_SYNC_ALL_HISTORY: u8 = 0x01;
/// `SportIssuedUtil.todayHistory()` -> `05/0A`.
pub const SUB_TODAY_HISTORY: u8 = 0x0A;
/// `SportIssuedUtil.realTimeStep(bool)` -> `05/06 [bool]`.
pub const SUB_REAL_TIME_STEP: u8 = 0x06;

/// Subcomandos de respuesta del reloj (payload de la trama DF).
pub const SUB_STEP_HOURLY: u8 = 0x02;
pub const SUB_HEART_RATE: u8 = 0x04;
pub const SUB_BLOOD_PRESSURE: u8 = 0x05;
pub const SUB_HISTORY_END: u8 = 0x08;
pub const SUB_SLEEP: u8 = 0x09;
pub const SUB_STEP_TOTAL: u8 = 0x0C;

/// Pide el historial completo (`05/01`).
pub fn sync_all_history() -> Vec<u8> {
    build_frame(CAT_SPORT, SUB_SYNC_ALL_HISTORY, &[])
}

/// Pide el historial de hoy (`05/0A`).
pub fn today_history() -> Vec<u8> {
    build_frame(CAT_SPORT, SUB_TODAY_HISTORY, &[])
}

/// Activa o desactiva el modo de pasos en tiempo real (`05/06 [bool]`).
pub fn real_time_step(enabled: bool) -> Vec<u8> {
    build_frame(CAT_SPORT, SUB_REAL_TIME_STEP, &[if enabled { 1 } else { 0 }])
}

/// Fecha tal como la codifica el reloj (`DevBaseDataUtils.getDateBean`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct HealthDate {
    /// Año completo (2000 + el valor del reloj).
    pub year: u16,
    pub month: u8,
    pub day: u8,
}

impl HealthDate {
    /// Decodifica los dos bytes de fecha: `b0` = año<<1 | mes>>3, `b1` = mes<<5 | día.
    pub fn parse(bytes: [u8; 2]) -> Self {
        let year = 2000 + ((bytes[0] & 0x7F) >> 1) as u16;
        let month = ((bytes[0] & 0x01) << 3) | ((bytes[1] & 0xE0) >> 5);
        let day = bytes[1] & 0x1F;
        HealthDate { year, month, day }
    }
}

impl std::fmt::Display for HealthDate {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{:04}-{:02}-{:02}", self.year, self.month, self.day)
    }
}

// El reloj codifica los enteros en BIG-ENDIAN: la app los lee con
// `HexUtil.byte2IntLR`, que desplaza el primer byte a la posición más alta.
fn u16_be(data: &[u8], offset: usize) -> Option<u16> {
    let b = data.get(offset..offset + 2)?;
    Some(u16::from_be_bytes([b[0], b[1]]))
}

fn u32_be(data: &[u8], offset: usize) -> Option<u32> {
    let b = data.get(offset..offset + 4)?;
    Some(u32::from_be_bytes([b[0], b[1], b[2], b[3]]))
}

/// Totales del día (`StepUtils.getTotalStepData`, subcomando `0C`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct DailyTotals {
    pub steps: u32,
    /// Unidad cruda del reloj (la app la guarda tal cual en `DayStepEntity.distance`).
    pub distance: u32,
    pub calories: u32,
}

impl DailyTotals {
    /// Parsea los 12 bytes del payload: steps:u32, distance:u32, calories:u32 (BE).
    ///
    /// La app oficial descarta el día entero (deja todo a cero) si los valores
    /// superan los límites de cordura que usa `getTotalStepData`: 240 000 pasos,
    /// 192 000 de distancia o 4 464 000 de calorías.
    pub fn parse(payload: &[u8]) -> Option<Self> {
        let steps = u32_be(payload, 0)?;
        let distance = u32_be(payload, 4)?;
        let calories = u32_be(payload, 8)?;
        if steps > 240_000 || distance > 192_000 || calories > 4_464_000 {
            return Some(DailyTotals { steps: 0, distance: 0, calories: 0 });
        }
        Some(DailyTotals { steps, distance, calories })
    }
}

/// Tramo de una hora del día (`StepUtils.getSportBy1Hour`, subcomando `02`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct HourlySteps {
    /// Hora 0..24.
    pub hour: u8,
    pub steps: u16,
    pub distance: u16,
    pub calories: u32,
    /// El reloj marca `steps = 0xFFFF` cuando no hay dato para ese tramo.
    pub valid: bool,
}

/// Día con el desglose por horas: payload = fecha(2) + 24 tramos de 8 bytes.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HourlyDay {
    pub date: HealthDate,
    pub hours: Vec<HourlySteps>,
}

impl HourlyDay {
    pub const MIN_LEN: usize = 2;
    pub const SLOT_LEN: usize = 8;
    pub const MAX_SLOTS: usize = 24;

    pub fn parse(payload: &[u8]) -> Option<Self> {
        let date = HealthDate::parse([*payload.first()?, *payload.get(1)?]);
        let mut hours = Vec::new();
        for i in 0..Self::MAX_SLOTS {
            let off = 2 + i * Self::SLOT_LEN;
            if off + Self::SLOT_LEN > payload.len() {
                break;
            }
            let raw_steps = u16_be(payload, off)?;
            let distance = u16_be(payload, off + 2)?;
            let calories = u32_be(payload, off + 4)?;
            let valid = raw_steps != 0xFFFF;
            hours.push(HourlySteps {
                hour: i as u8,
                steps: if valid { raw_steps } else { 0 },
                distance: if valid { distance } else { 0 },
                calories: if valid { calories } else { 0 },
                valid,
            });
        }
        Some(HourlyDay { date, hours })
    }

    pub fn total_steps(&self) -> u32 {
        self.hours.iter().map(|h| h.steps as u32).sum()
    }
}

/// Una medición de frecuencia cardiaca (`HrUtils.getHrDataList`, subcomando `04`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct HeartSample {
    /// Segundos desde medianoche.
    pub time_of_day: u32,
    pub kind: u8,
    pub bpm: u8,
}

/// Día de frecuencia cardiaca: fecha(2) + contador(1) + `count` registros de 8 bytes.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HeartDay {
    pub date: HealthDate,
    pub samples: Vec<HeartSample>,
}

impl HeartDay {
    pub const HEADER_LEN: usize = 4;
    pub const RECORD_LEN: usize = 8;

    /// La app oficial solo conserva lecturas entre 40 y 160 lpm (inclusive).
    pub fn parse(payload: &[u8]) -> Option<Self> {
        let date = HealthDate::parse([*payload.first()?, *payload.get(1)?]);
        let count = *payload.get(3)? as usize;
        let mut samples = Vec::new();
        for i in 0..count {
            let off = Self::HEADER_LEN + i * Self::RECORD_LEN;
            if off + Self::RECORD_LEN > payload.len() {
                break;
            }
            let time_of_day = u32_be(payload, off)?;
            let kind = payload[off + 4];
            let bpm = payload[off + 7];
            if (40..=160).contains(&bpm) {
                samples.push(HeartSample { time_of_day, kind, bpm });
            }
        }
        Some(HeartDay { date, samples })
    }
}

/// Una medición de presión arterial (`DevBaseDataUtils.getBloodBean`, subcomando `05`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BloodPressureSample {
    /// Segundos desde medianoche.
    pub time_of_day: u32,
    pub systolic: u8,
    pub diastolic: u8,
}

/// Día de presión arterial: misma estructura que la frecuencia cardiaca.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BloodPressureDay {
    pub date: HealthDate,
    pub samples: Vec<BloodPressureSample>,
}

impl BloodPressureDay {
    pub const HEADER_LEN: usize = 4;
    pub const RECORD_LEN: usize = 8;

    /// La app oficial solo conserva 50 < sistólica <= 300 y 30 < diastólica <= 200.
    pub fn parse(payload: &[u8]) -> Option<Self> {
        let date = HealthDate::parse([*payload.first()?, *payload.get(1)?]);
        let count = *payload.get(3)? as usize;
        let mut samples = Vec::new();
        for i in 0..count {
            let off = Self::HEADER_LEN + i * Self::RECORD_LEN;
            if off + Self::RECORD_LEN > payload.len() {
                break;
            }
            let time_of_day = u32_be(payload, off)?;
            let systolic = payload[off + 6];
            let diastolic = payload[off + 7];
            // La app compara el byte sin signo con 300 (siempre cierto para u8);
            // los límites efectivos son sistólica > 50 y 30 < diastólica <= 200.
            if systolic > 50 && diastolic > 30 && diastolic <= 200 {
                samples.push(BloodPressureSample { time_of_day, systolic, diastolic });
            }
        }
        Some(BloodPressureDay { date, samples })
    }
}

/// Resumen diario de sueño (`SleepUtils.receiveTotalSleepData`, subcomando `09`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SleepDay {
    pub date: HealthDate,
    /// Minutos desde medianoche en que empezó el sueño.
    pub start_offset: u16,
    /// Minutos en sueño ligero.
    pub light_minutes: u16,
    /// Minutos en sueño profundo.
    pub deep_minutes: u16,
    /// Minutos desde medianoche en que terminó el sueño.
    pub end_offset: u16,
    /// Minutos despierto durante el periodo.
    pub awake_minutes: u16,
}

impl SleepDay {
    pub const LEN: usize = 12;

    /// Payload: fecha(0,1) inicio(2,3) ligero(4,5) profundo(6,7) fin(8,9) despierto(10,11), todo u16 BE.
    /// Si alguna duración supera 1439 minutos la app pone las tres a cero.
    pub fn parse(payload: &[u8]) -> Option<Self> {
        if payload.len() < Self::LEN {
            return None;
        }
        let date = HealthDate::parse([payload[0], payload[1]]);
        let start_offset = u16_be(payload, 2)?;
        let light = u16_be(payload, 4)?;
        let deep = u16_be(payload, 6)?;
        let end_offset = u16_be(payload, 8)?;
        let awake = u16_be(payload, 10)?;
        let sane = light <= 1439 && deep <= 1439 && awake <= 1439;
        Some(SleepDay {
            date,
            start_offset,
            light_minutes: if sane { light } else { 0 },
            deep_minutes: if sane { deep } else { 0 },
            end_offset,
            awake_minutes: if sane { awake } else { 0 },
        })
    }

    /// Minutos totales de sueño (ligero + profundo).
    pub fn total_minutes(&self) -> u16 {
        self.light_minutes.saturating_add(self.deep_minutes)
    }
}

/// Contenido ya interpretado de una trama DF de categoría `0x05`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum HealthEvent {
    StepTotal(DailyTotals),
    HourlySteps(HourlyDay),
    HeartRate(HeartDay),
    BloodPressure(BloodPressureDay),
    Sleep(SleepDay),
    /// El reloj termina de enviar el historial (`05/08`).
    HistoryEnd,
    /// Subcomando desconocido o de un sensor no soportado (temperatura, SpO2, deportes).
    Other(u8),
}

/// Interpreta una trama DF de salud. Devuelve `None` si el payload no tiene
/// el tamaño mínimo para su subcomando.
pub fn parse_health_frame(cat: u8, sub: u8, payload: &[u8]) -> Option<HealthEvent> {
    if cat != CAT_SPORT {
        return None;
    }
    match sub {
        SUB_STEP_TOTAL => DailyTotals::parse(payload).map(HealthEvent::StepTotal),
        SUB_STEP_HOURLY => HourlyDay::parse(payload).map(HealthEvent::HourlySteps),
        SUB_HEART_RATE => HeartDay::parse(payload).map(HealthEvent::HeartRate),
        SUB_BLOOD_PRESSURE => BloodPressureDay::parse(payload).map(HealthEvent::BloodPressure),
        SUB_SLEEP => SleepDay::parse(payload).map(HealthEvent::Sleep),
        SUB_HISTORY_END => Some(HealthEvent::HistoryEnd),
        other => Some(HealthEvent::Other(other)),
    }
}

/// Formatea segundos desde medianoche como `HH:MM:SS`.
pub fn format_time_of_day(seconds: u32) -> String {
    let s = seconds % 86_400;
    format!("{:02}:{:02}:{:02}", s / 3600, (s / 60) % 60, s % 60)
}

/// Formatea minutos desde medianoche como `HH:MM`.
pub fn format_minutes_of_day(minutes: u16) -> String {
    let m = minutes % 1440;
    format!("{:02}:{:02}", m / 60, m % 60)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Codifica una fecha como la espera el reloj (año-2000, mes, día).
    fn encode_date(year: u16, month: u8, day: u8) -> [u8; 2] {
        let y = (year - 2000) as u8;
        let b0 = ((y << 1) & 0xFE) | ((month >> 3) & 0x01);
        let b1 = ((month & 0x07) << 5) | (day & 0x1F);
        [b0, b1]
    }

    fn payload_date(year: u16, month: u8, day: u8) -> Vec<u8> {
        encode_date(year, month, day).to_vec()
    }

    #[test]
    fn requests_match_issued_util() {
        // 05/01 sin payload: DF 00 05 CK 05 01 01 00 00 (suma = 0xEB)
        let f = sync_all_history();
        assert_eq!(f, vec![0xDF, 0x00, 0x05, 0xEB, 0x05, 0x01, 0x01, 0x00, 0x00]);
        // 05/0A sin payload (suma = 0xF4)
        assert_eq!(today_history(), vec![0xDF, 0x00, 0x05, 0xF4, 0x05, 0x01, 0x0A, 0x00, 0x00][..9].to_vec());
        // 05/06 [01]: DF 00 06 CK 05 01 06 01 00 01
        let on = real_time_step(true);
        assert_eq!(on[2], 0x06);
        assert_eq!(on[6], 0x06);
        assert_eq!(on[9], 0x01);
        assert_eq!(on.len(), 10);
        let off = real_time_step(false);
        assert_eq!(off[9], 0x00);
        // checksum = suma de todos los bytes menos el propio checksum
        let sum = on.iter().enumerate().filter(|(i, _)| *i != 3).fold(0u8, |a, (_, b)| a.wrapping_add(*b));
        assert_eq!(on[3], sum);
    }

    #[test]
    fn date_bitfields_roundtrip() {
        for (y, m, d) in [(2026u16, 12u8, 14u8), (2025, 1, 1), (2024, 2, 29), (2031, 8, 7)] {
            let bytes = encode_date(y, m, d);
            let date = HealthDate::parse(bytes);
            assert_eq!((date.year, date.month, date.day), (y, m, d));
            assert_eq!(date.to_string(), format!("{:04}-{:02}-{:02}", y, m, d));
        }
    }

    #[test]
    fn total_steps_parse_and_sanity_limits() {
        let mut p = Vec::new();
        p.extend_from_slice(&5432u32.to_be_bytes());
        p.extend_from_slice(&3780u32.to_be_bytes());
        p.extend_from_slice(&210u32.to_be_bytes());
        assert_eq!(
            DailyTotals::parse(&p),
            Some(DailyTotals { steps: 5432, distance: 3780, calories: 210 })
        );
        // Valores fuera de rango: la app los deja todos a cero.
        let mut big = Vec::new();
        big.extend_from_slice(&240_001u32.to_be_bytes());
        big.extend_from_slice(&3780u32.to_be_bytes());
        big.extend_from_slice(&210u32.to_be_bytes());
        assert_eq!(DailyTotals::parse(&big), Some(DailyTotals { steps: 0, distance: 0, calories: 0 }));
        assert_eq!(DailyTotals::parse(&p[..8]), None);
    }

    #[test]
    fn hourly_steps_parse() {
        let mut p = payload_date(2026, 12, 14);
        for hour in 0..24u16 {
            if hour == 5 {
                // tramo sin dato
                p.extend_from_slice(&0xFFFFu16.to_be_bytes());
                p.extend_from_slice(&0xFFFFu16.to_be_bytes());
                p.extend_from_slice(&0xFFFFFFFFu32.to_be_bytes());
            } else {
                p.extend_from_slice(&(hour * 10).to_be_bytes());
                p.extend_from_slice(&(hour * 7).to_be_bytes());
                p.extend_from_slice(&(hour as u32 * 3).to_be_bytes());
            }
        }
        let day = HourlyDay::parse(&p).unwrap();
        assert_eq!(day.date, HealthDate { year: 2026, month: 12, day: 14 });
        assert_eq!(day.hours.len(), 24);
        assert_eq!(day.hours[3].steps, 30);
        assert_eq!(day.hours[3].distance, 21);
        assert_eq!(day.hours[3].calories, 9);
        assert!(!day.hours[5].valid);
        assert_eq!(day.hours[5].steps, 0);
        assert_eq!(day.total_steps(), (0..24u32).filter(|h| *h != 5).map(|h| h * 10).sum::<u32>());
    }

    #[test]
    fn hourly_steps_real_captured_slot() {
        // Trama real 05/02 de 194 bytes: fecha 32 33 (2025-01-19) y, en el tramo 10
        // (offset 82), los bytes 00 0A 00 06 00 00 00 EA -> 10 pasos, 6 de distancia,
        // 234 calorías en big-endian (como los lee HexUtil.byte2IntLR).
        let mut p = vec![0u8; 194];
        p[0] = 0x32;
        p[1] = 0x33;
        p[82..90].copy_from_slice(&[0x00, 0x0A, 0x00, 0x06, 0x00, 0x00, 0x00, 0xEA]);
        let day = HourlyDay::parse(&p).unwrap();
        assert_eq!(day.date.to_string(), "2025-01-19");
        assert_eq!(day.hours.len(), 24);
        let h10 = day.hours[10];
        assert!(h10.valid);
        assert_eq!((h10.steps, h10.distance, h10.calories), (10, 6, 234));
        assert_eq!(day.total_steps(), 10);
        // El tramo 10 es la hora 10:00.
        assert_eq!(h10.hour, 10);
    }

    #[test]
    fn hourly_steps_tolerates_short_payload() {
        let day = HourlyDay::parse(&payload_date(2026, 1, 2)).unwrap();
        assert!(day.hours.is_empty());
        assert!(HourlyDay::parse(&[0x00]).is_none());
    }

    #[test]
    fn heart_rate_parse_and_filters() {
        let mut p = payload_date(2026, 12, 14);
        p.push(0x00); // byte 2 sin uso
        p.push(4); // 4 registros, uno fuera de rango
        let record = |secs: u32, kind: u8, bpm: u8| {
            let mut r = Vec::new();
            r.extend_from_slice(&secs.to_be_bytes());
            r.push(kind);
            r.push(0xAA); // byte 5 sin uso
            r.push(0xBB); // byte 6 sin uso
            r.push(bpm);
            r
        };
        p.extend(record(3600, 1, 72));
        p.extend(record(7200, 1, 39)); // descartado (<40)
        p.extend(record(10_800, 0, 160)); // límite superior incluido
        p.extend(record(43_200, 1, 161)); // descartado (>160)
        let day = HeartDay::parse(&p).unwrap();
        assert_eq!(day.date.to_string(), "2026-12-14");
        assert_eq!(day.samples.len(), 2);
        assert_eq!(day.samples[0], HeartSample { time_of_day: 3600, kind: 1, bpm: 72 });
        assert_eq!(day.samples[1], HeartSample { time_of_day: 10_800, kind: 0, bpm: 160 });
    }

    #[test]
    fn heart_rate_respects_count_and_truncated_payload() {
        let mut p = payload_date(2026, 12, 14);
        p.push(0);
        p.push(5); // dice 5 pero solo hay un registro completo
        p.extend_from_slice(&60u32.to_be_bytes());
        p.extend_from_slice(&[1, 0, 0, 80]);
        let day = HeartDay::parse(&p).unwrap();
        assert_eq!(day.samples.len(), 1);
    }

    #[test]
    fn blood_pressure_parse_and_filters() {
        let mut p = payload_date(2026, 12, 14);
        p.push(0);
        p.push(5);
        let record = |secs: u32, sys: u8, dia: u8| {
            let mut r = Vec::new();
            r.extend_from_slice(&secs.to_be_bytes());
            r.extend_from_slice(&[0x00, 0x00]);
            r.push(sys);
            r.push(dia);
            r
        };
        p.extend(record(8 * 3600, 120, 80));
        p.extend(record(9 * 3600, 50, 80)); // sistólica 50 no es válida
        p.extend(record(10 * 3600, 255, 200)); // límites superiores incluidos
        p.extend(record(11 * 3600, 130, 30)); // diastólica 30 no es válida
        p.extend(record(12 * 3600, 130, 201)); // diastólica 201 no es válida
        let day = BloodPressureDay::parse(&p).unwrap();
        assert_eq!(day.samples.len(), 2);
        assert_eq!(day.samples[0], BloodPressureSample { time_of_day: 28_800, systolic: 120, diastolic: 80 });
        assert_eq!(day.samples[1], BloodPressureSample { time_of_day: 36_000, systolic: 255, diastolic: 200 });
    }

    #[test]
    fn sleep_parse_and_limits() {
        let mut p = payload_date(2026, 12, 14);
        for v in [1380u16, 240, 90, 480, 15] {
            p.extend_from_slice(&v.to_be_bytes());
        }
        let day = SleepDay::parse(&p).unwrap();
        assert_eq!(day.date.to_string(), "2026-12-14");
        assert_eq!(day.start_offset, 1380);
        assert_eq!(day.light_minutes, 240);
        assert_eq!(day.deep_minutes, 90);
        assert_eq!(day.end_offset, 480);
        assert_eq!(day.awake_minutes, 15);
        assert_eq!(day.total_minutes(), 330);
        assert_eq!(format_minutes_of_day(day.start_offset), "23:00");
        assert_eq!(format_minutes_of_day(day.end_offset), "08:00");

        // Trama real capturada del reloj E06B_T39 (sub 0x09):
        // 32 34 00 00 00 0F 02 44 00 00 00 00 -> 2025-01-20, ligero 15, profundo 580.
        let real = [0x32, 0x34, 0x00, 0x00, 0x00, 0x0F, 0x02, 0x44, 0x00, 0x00, 0x00, 0x00];
        let day = SleepDay::parse(&real).unwrap();
        assert_eq!(day.date.to_string(), "2025-01-20");
        assert_eq!(day.start_offset, 0);
        assert_eq!(day.light_minutes, 15);
        assert_eq!(day.deep_minutes, 580);
        assert_eq!(day.end_offset, 0);
        assert_eq!(day.awake_minutes, 0);
        assert_eq!(day.total_minutes(), 595);

        // duración > 1439: la app pone las tres duraciones a cero
        let mut bad = payload_date(2026, 12, 14);
        for v in [1000u16, 1440, 90, 480, 15] {
            bad.extend_from_slice(&v.to_be_bytes());
        }
        let day = SleepDay::parse(&bad).unwrap();
        assert_eq!((day.light_minutes, day.deep_minutes, day.awake_minutes), (0, 0, 0));

        assert!(SleepDay::parse(&p[..11]).is_none());
    }

    #[test]
    fn dispatch_health_frames() {
        let mut total = Vec::new();
        total.extend_from_slice(&100u32.to_be_bytes());
        total.extend_from_slice(&70u32.to_be_bytes());
        total.extend_from_slice(&5u32.to_be_bytes());
        assert_eq!(
            parse_health_frame(0x05, 0x0C, &total),
            Some(HealthEvent::StepTotal(DailyTotals { steps: 100, distance: 70, calories: 5 }))
        );
        assert_eq!(parse_health_frame(0x05, 0x08, &[]), Some(HealthEvent::HistoryEnd));
        assert_eq!(parse_health_frame(0x05, 0x0E, &[1, 2, 3]), Some(HealthEvent::Other(0x0E)));
        assert_eq!(parse_health_frame(0x19, 0x00, &[]), None);
        assert_eq!(parse_health_frame(0x05, 0x0C, &[1, 2]), None);
    }

    #[test]
    fn time_formatting() {
        assert_eq!(format_time_of_day(0), "00:00:00");
        assert_eq!(format_time_of_day(3661), "01:01:01");
        assert_eq!(format_time_of_day(86_399), "23:59:59");
        assert_eq!(format_time_of_day(86_400 + 59), "00:00:59");
    }
}
