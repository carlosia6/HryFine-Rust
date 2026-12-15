//! Parser de la respuesta de capacidades (`19/00`).
//!
//! Reconstruido a partir de `NotifyWriteUtils.readFeatures([B)V` del APK
//! 3.8.26. La app recibe `receiveBytes[9..]` (payload de la trama DF) y
//! comprueba que el primer byte sea `0xAA`.
//!
//! Offsets usados por la app (sobre el payload):
//! - `[0]`   marca `0xAA`
//! - `[1]`   bit 0x80 BLE3, 0x40 contactos, 0x10 temperatura, 0x08 formato 12/24,
//!           0x04 unidades, 0x02 idiomas, 0x01 oxígeno en sangre
//! - `[2]`   bit 0x80 esferas (seleccionar), 0x40 personalizar, 0x20 subir,
//!           0x10 elegir papel; nibble bajo = `deviceResolutionRatio` (rid)
//! - `[3]`   bit 0x40 vibración; nibble bajo = `deviceScreenShape` (shape)
//! - `[16]`  bits 0x80 escaneo/conexión, 0x40 OTA; si (byte & 0x3F) != 0,
//!           `rid = (byte & 0x3F) + 15`
//! - `[17]`  `codeFormat`
//! - `[18]`  si `codeFormat == 8`: 0x80 bitmap 565, 0x40 códigos de 8 bytes
//!           (`is8Bytes`), 0x20 preview binaria
//!
//! `PlatformUtils.getFormatId()` devuelve `"8"` si `is8Bytes`, si no `"2"`.
//! Esos tres valores (`rid`, `shape`, `format_id`) son los que filtra la API
//! de la tienda de esferas.

use std::fmt;

pub const FEATURE_MARKER: u8 = 0xAA;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CapabilitiesError {
    Empty,
    BadMarker(u8),
}

impl fmt::Display for CapabilitiesError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            CapabilitiesError::Empty => write!(f, "payload de capacidades vacío"),
            CapabilitiesError::BadMarker(b) => write!(
                f,
                "marca de capacidades inesperada: 0x{b:02X} (se esperaba 0xAA)"
            ),
        }
    }
}

impl std::error::Error for CapabilitiesError {}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Capabilities {
    /// Longitud del payload recibido.
    pub payload_len: usize,
    /// Perfil BLE3 (bit 0x80 del byte 1).
    pub is_ble3: bool,
    pub show_contact: bool,
    pub show_temperature: bool,
    pub hour_unit_switch: bool,
    pub unit_switch: bool,
    pub language_enable: bool,
    pub blood_oxygen: bool,
    /// `isSupportWatchFaceSet` (bit 0x80 de byte 2).
    pub watchface_set: bool,
    /// `isSupportWatchFaceCustomize` (bit 0x40 de byte 2).
    pub watchface_customize: bool,
    /// `isSupportWatchFacePush` (bit 0x20 de byte 2).
    pub watchface_push: bool,
    pub choose_paper: bool,
    /// `deviceResolutionRatio` final; es el `rid` de la tienda.
    pub rid: u8,
    /// `deviceScreenShape`; es el `shape` de la tienda.
    pub shape: u8,
    pub viber: bool,
    /// `codeFormat` (byte 17) si el payload llega a 18 bytes.
    pub code_format: u8,
    /// `is565Bmp` (bit 0x80 de byte 18 cuando `code_format == 8`).
    pub is_565_bmp: bool,
    /// `is8Bytes` (bit 0x40 de byte 18 cuando `code_format == 8`).
    pub is_8_bytes: bool,
    /// `binPreviewFlag` (bit 0x20 de byte 18 cuando `code_format == 8`).
    pub bin_preview: bool,
    /// Bytes crudos de `[1..=3]` y `[16..=18]` para depurar relojes raros.
    pub raw_head: [u8; 4],
    pub raw_tail: [u8; 3],
}

impl Capabilities {
    /// `PlatformUtils.getFormatId()`: `"8"` o `"2"`.
    pub fn format_id(&self) -> &'static str {
        if self.is_8_bytes {
            "8"
        } else {
            "2"
        }
    }

    /// Bits de `feature` que usa el catálogo para `dial/get_list` (`"1F"` o `"3F"`).
    /// La app lo calcula a partir de la temperatura y otras banderas; de momento
    /// se expone el valor observado en las pruebas de la tienda.
    pub fn store_feature(&self) -> &'static str {
        "1F"
    }
}

/// Parsea el payload de una respuesta `19/00` (debe empezar por `0xAA`).
pub fn parse_capabilities(payload: &[u8]) -> Result<Capabilities, CapabilitiesError> {
    if payload.is_empty() {
        return Err(CapabilitiesError::Empty);
    }
    if payload[0] != FEATURE_MARKER {
        return Err(CapabilitiesError::BadMarker(payload[0]));
    }
    let get = |i: usize| payload.get(i).copied().unwrap_or(0);
    let b1 = get(1);
    let b2 = get(2);
    let b3 = get(3);
    let b16 = get(16);
    let b17 = get(17);
    let b18 = get(18);

    // rid: nibble bajo de byte 2; si el payload trae el byte 16 y sus 6 bits
    // bajos no son cero, la app lo reemplaza por (bits & 0x3F) + 15.
    let mut rid = b2 & 0x0F;
    if payload.len() >= 17 {
        let ext = b16 & 0x3F;
        if ext != 0 {
            rid = ext + 15;
        }
    }

    let code_format = if payload.len() >= 18 { b17 } else { 0 };
    let flags18 = if payload.len() >= 19 && code_format == 8 {
        b18
    } else {
        0
    };

    Ok(Capabilities {
        payload_len: payload.len(),
        is_ble3: b1 & 0x80 != 0,
        show_contact: b1 & 0x40 != 0,
        show_temperature: b1 & 0x10 != 0,
        hour_unit_switch: b1 & 0x08 != 0,
        unit_switch: b1 & 0x04 != 0,
        language_enable: b1 & 0x02 != 0,
        blood_oxygen: b1 & 0x01 != 0,
        watchface_set: b2 & 0x80 != 0,
        watchface_customize: b2 & 0x40 != 0,
        watchface_push: b2 & 0x20 != 0,
        choose_paper: b2 & 0x10 != 0,
        rid,
        shape: b3 & 0x0F,
        viber: b3 & 0x40 != 0,
        code_format,
        is_565_bmp: flags18 & 0x80 != 0,
        is_8_bytes: flags18 & 0x40 != 0,
        bin_preview: flags18 & 0x20 != 0,
        raw_head: [get(0), b1, b2, b3],
        raw_tail: [b16, b17, b18],
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn payload(len: usize) -> Vec<u8> {
        let mut p = vec![0u8; len];
        p[0] = 0xAA;
        p
    }

    #[test]
    fn perfil_clasico_de_2_bytes() {
        let mut p = payload(20);
        p[1] = 0x01; // oxígeno
        p[2] = 0xE2; // watchface set/customize/push + rid 2
        p[3] = 0x45; // viber + shape 5
        p[17] = 2; // codeFormat 2
        let c = parse_capabilities(&p).unwrap();
        assert_eq!(c.rid, 2);
        assert_eq!(c.shape, 5);
        assert_eq!(c.format_id(), "2");
        assert!(c.watchface_set && c.watchface_customize && c.watchface_push);
        assert!(c.blood_oxygen && c.viber);
        assert!(!c.is_8_bytes);
    }

    #[test]
    fn perfil_8_bytes() {
        let mut p = payload(20);
        p[1] = 0x80; // BLE3
        p[2] = 0x83; // watchface set + rid 3
        p[3] = 0x01; // shape 1
        p[17] = 8;
        p[18] = 0x40; // is8Bytes
        let c = parse_capabilities(&p).unwrap();
        assert!(c.is_ble3);
        assert_eq!(c.code_format, 8);
        assert!(c.is_8_bytes);
        assert!(!c.is_565_bmp);
        assert_eq!(c.format_id(), "8");
        assert_eq!((c.rid, c.shape), (3, 1));
    }

    #[test]
    fn rid_extendido_desde_byte_16() {
        let mut p = payload(20);
        p[2] = 0x02;
        p[16] = 0x05; // bits bajos 5 -> rid = 20
        let c = parse_capabilities(&p).unwrap();
        assert_eq!(c.rid, 20);
    }

    #[test]
    fn payload_corto_no_panica() {
        let c = parse_capabilities(&[0xAA, 0x81, 0x41]).unwrap();
        assert_eq!(c.rid, 1);
        assert_eq!(c.shape, 0);
        assert_eq!(c.format_id(), "2");
    }

    #[test]
    fn rechaza_marca_incorrecta() {
        assert_eq!(parse_capabilities(&[]), Err(CapabilitiesError::Empty));
        assert_eq!(
            parse_capabilities(&[0x55]),
            Err(CapabilitiesError::BadMarker(0x55))
        );
    }

    fn hex_bytes(s: &str) -> Vec<u8> {
        s.split_whitespace()
            .map(|b| u8::from_str_radix(b, 16).unwrap())
            .collect()
    }

    #[test]
    fn perfil_real_capturado_rid10_shape1_format8() {
        // Respuesta 19/00 capturada del Smartwatch real (E06B_T39_B_LC, 240x284).
        let p = hex_bytes(
            "AA CE EA 81 DF F6 FC 38 00 00 00 00 00 00 F0 66 40 08 DF \
             10 00 00 00 40 00 00",
        );
        let c = parse_capabilities(&p).unwrap();
        assert_eq!(c.payload_len, 26);
        assert_eq!(c.rid, 10);
        assert_eq!(c.shape, 1);
        assert_eq!(c.format_id(), "8");
        assert_eq!(c.code_format, 8);
        assert!(c.is_ble3);
        assert!(c.show_contact);
        assert!(!c.show_temperature);
        assert!(c.hour_unit_switch && c.unit_switch && c.language_enable);
        assert!(!c.blood_oxygen);
        assert!(c.watchface_set && c.watchface_customize && c.watchface_push);
        assert!(!c.choose_paper && !c.viber);
        assert!(c.is_565_bmp && c.is_8_bytes && !c.bin_preview);
    }
}
