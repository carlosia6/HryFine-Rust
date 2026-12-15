//! Parser de la respuesta `0F/09`: esferas instaladas en el reloj.
//!
//! Según `BleDataUtils.handleWatchFaceInfo(B[B)V` (caso 9), sobre el payload:
//! - `[0]` número de esferas (`num`)
//! - `[1 .. 1+codeLen]` código de la esfera activa (hex mayúsculas)
//! - `num` códigos de `codeLen` bytes cada uno
//! - últimos 8 bytes: `defaultPaperSize` (entero big-endian de 64 bits)
//! - últimos 4 bytes: `defaultDialSize` (entero big-endian de 32 bits)
//!
//! `codeLen` es 8 si el reloj tiene `is8Bytes` (capacidades `19/00`), si no 2.

use std::fmt;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum WatchFaceError {
    Empty,
    Truncated { needed: usize, available: usize },
}

impl fmt::Display for WatchFaceError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            WatchFaceError::Empty => write!(f, "payload de esferas vacío"),
            WatchFaceError::Truncated { needed, available } => write!(
                f,
                "payload de esferas truncado: necesita {needed} bytes, hay {available}"
            ),
        }
    }
}

impl std::error::Error for WatchFaceError {}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WatchFaceList {
    /// Byte 0: cantidad de esferas que declara el reloj.
    pub count: usize,
    /// Código de la esfera activa (hex en mayúsculas, p. ej. "0001").
    pub current: String,
    /// Códigos de todas las esferas instaladas.
    pub codes: Vec<String>,
    /// Últimos 8 bytes interpretados como entero BE (la app los guarda como
    /// `defaultPaperSize`).
    pub trailing_u64: Option<u64>,
    /// Últimos 4 bytes interpretados como entero BE (`defaultDialSize`).
    pub trailing_u32: Option<u32>,
}

fn hex_upper(bytes: &[u8]) -> String {
    let mut s = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        use std::fmt::Write as _;
        let _ = write!(s, "{b:02X}");
    }
    s
}

/// Parsea el payload de `0F/09`. `is_8_bytes` sale de las capacidades del reloj.
pub fn parse_watch_faces(
    payload: &[u8],
    is_8_bytes: bool,
) -> Result<WatchFaceList, WatchFaceError> {
    let first = *payload.first().ok_or(WatchFaceError::Empty)?;
    let count = first as usize;
    let code_len = if is_8_bytes { 8 } else { 2 };
    let codes_start = 1 + code_len;
    let needed = codes_start + count * code_len;
    if payload.len() < needed {
        return Err(WatchFaceError::Truncated {
            needed,
            available: payload.len(),
        });
    }
    let current = hex_upper(&payload[1..codes_start]);
    let codes = (0..count)
        .map(|i| {
            let start = codes_start + i * code_len;
            hex_upper(&payload[start..start + code_len])
        })
        .collect();

    let trailing_u64 = if payload.len() >= 8 {
        let mut b = [0u8; 8];
        b.copy_from_slice(&payload[payload.len() - 8..]);
        Some(u64::from_be_bytes(b))
    } else {
        None
    };
    let trailing_u32 = if payload.len() >= 4 {
        let mut b = [0u8; 4];
        b.copy_from_slice(&payload[payload.len() - 4..]);
        Some(u32::from_be_bytes(b))
    } else {
        None
    };

    Ok(WatchFaceList {
        count,
        current,
        codes,
        trailing_u64,
        trailing_u32,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lista_con_codigos_de_2_bytes() {
        // num=3, actual=0001, códigos 0001 0002 000A, cola de 8 bytes.
        let mut p = vec![3, 0x00, 0x01];
        p.extend_from_slice(&[0x00, 0x01, 0x00, 0x02, 0x00, 0x0A]);
        p.extend_from_slice(&[0x00, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00]);
        let list = parse_watch_faces(&p, false).unwrap();
        assert_eq!(list.count, 3);
        assert_eq!(list.current, "0001");
        assert_eq!(list.codes, vec!["0001", "0002", "000A"]);
        assert_eq!(list.trailing_u64, Some(0x0001_0000));
        assert_eq!(list.trailing_u32, Some(0x0001_0000));
    }

    #[test]
    fn lista_con_codigos_de_8_bytes() {
        let mut p = vec![2];
        p.extend_from_slice(&[1, 2, 3, 4, 5, 6, 7, 8]); // actual
        p.extend_from_slice(&[1, 2, 3, 4, 5, 6, 7, 8]); // code 0
        p.extend_from_slice(&[9, 10, 11, 12, 13, 14, 15, 16]); // code 1
        let list = parse_watch_faces(&p, true).unwrap();
        assert_eq!(list.current, "0102030405060708");
        assert_eq!(list.codes, vec!["0102030405060708", "090A0B0C0D0E0F10"]);
    }

    #[test]
    fn rechaza_truncado() {
        assert_eq!(parse_watch_faces(&[], false), Err(WatchFaceError::Empty));
        assert_eq!(
            parse_watch_faces(&[2, 0, 1], false),
            Err(WatchFaceError::Truncated {
                needed: 7,
                available: 3
            })
        );
    }

    fn hex_bytes(s: &str) -> Vec<u8> {
        s.split_whitespace()
            .map(|b| u8::from_str_radix(b, 16).unwrap())
            .collect()
    }

    #[test]
    fn esferas_reales_del_reloj_capturado() {
        // Respuesta 0F/09 capturada del Smartwatch real (5 esferas, codigos de 8 bytes).
        let p = hex_bytes(
            "05 00 00 00 01 00 00 09 EF 00 18 00 01 00 00 00 18 00 18 00 01 00 \
             03 00 1E 00 18 00 01 00 00 00 1D 00 00 01 01 00 00 00 52 00 00 00 \
             01 00 00 09 EF 00 01 B0 00 00 01 20 00",
        );
        let list = parse_watch_faces(&p, true).unwrap();
        assert_eq!(list.count, 5);
        assert_eq!(list.current, "00000001000009EF");
        assert_eq!(
            list.codes,
            vec![
                "0018000100000018",
                "001800010003001E",
                "001800010000001D",
                "0000010100000052",
                "00000001000009EF",
            ]
        );
        assert_eq!(list.trailing_u32, Some(0x0001_2000));
    }
}
