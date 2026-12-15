//! Parser de la respuesta `F3/00` (versión y proyecto del firmware).
//!
//! `NotifyWriteUtils.dataHandle` (caso `0xF3`) lee, sobre el payload:
//! `[len1][version (len1 bytes)][len2][nombre (len2 bytes)]`.

use std::fmt;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DeviceInfoError {
    Truncated,
}

impl fmt::Display for DeviceInfoError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "respuesta F3/00 truncada")
    }
}

impl std::error::Error for DeviceInfoError {}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DeviceInfo {
    /// `firmwareVersion` en la app.
    pub firmware_version: String,
    /// `firmwareName` (nombre de proyecto) en la app.
    pub firmware_name: String,
    /// Bytes que sobran después de los dos campos, si los hay.
    pub trailing: Vec<u8>,
}

fn read_string(payload: &[u8], pos: &mut usize) -> Result<String, DeviceInfoError> {
    let len = *payload.get(*pos).ok_or(DeviceInfoError::Truncated)? as usize;
    *pos += 1;
    let end = pos.checked_add(len).ok_or(DeviceInfoError::Truncated)?;
    let slice = payload.get(*pos..end).ok_or(DeviceInfoError::Truncated)?;
    *pos = end;
    // Los firmware suelen ser ASCII; si traen basura, mostrar reemplazo.
    Ok(String::from_utf8_lossy(slice)
        .trim_matches('\0')
        .to_string())
}

/// Parsea el payload de la respuesta `F3/00`.
pub fn parse_device_info(payload: &[u8]) -> Result<DeviceInfo, DeviceInfoError> {
    let mut pos = 0usize;
    let firmware_version = read_string(payload, &mut pos)?;
    let firmware_name = read_string(payload, &mut pos)?;
    Ok(DeviceInfo {
        firmware_version,
        firmware_name,
        trailing: payload[pos..].to_vec(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parsea_version_y_proyecto() {
        let mut p = Vec::new();
        p.push(5);
        p.extend_from_slice(b"1.2.3");
        p.push(4);
        p.extend_from_slice(b"HW01");
        let info = parse_device_info(&p).unwrap();
        assert_eq!(info.firmware_version, "1.2.3");
        assert_eq!(info.firmware_name, "HW01");
        assert!(info.trailing.is_empty());
    }

    #[test]
    fn rechaza_truncado() {
        assert_eq!(parse_device_info(&[]), Err(DeviceInfoError::Truncated));
        assert_eq!(
            parse_device_info(&[5, b'1']),
            Err(DeviceInfoError::Truncated)
        );
    }

    fn hex_bytes(s: &str) -> Vec<u8> {
        s.split_whitespace()
            .map(|b| u8::from_str_radix(b, 16).unwrap())
            .collect()
    }

    #[test]
    fn firmware_real_capturado() {
        // Respuesta F3/F3 capturada del Smartwatch real.
        let p = hex_bytes(
            "04 56 32 2E 33 31 45 30 36 42 5F 54 33 39 5F 42 5F 4C 43 5B 53 6D \
             61 72 74 77 61 74 63 68 5D 5F 53 53 74 79 6C 65 31 5F 32 34 30 78 \
             32 38 34 5F 48 72 79 46 69 6E 65",
        );
        let info = parse_device_info(&p).unwrap();
        assert_eq!(info.firmware_version, "V2.3");
        assert_eq!(
            info.firmware_name,
            "E06B_T39_B_LC[Smartwatch]_SStyle1_240x284_HryFine"
        );
        assert!(info.trailing.is_empty());
    }
}
