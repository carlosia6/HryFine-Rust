//! Construcción, validación y acumulación de tramas DF / FD.

/// Primer byte de una trama de datos.
pub const DATA_START: u8 = 0xDF;
/// Primer byte de un ACK.
pub const ACK_START: u8 = 0xFD;
/// Versión de protocolo que pone la app en el byte 5 de cada trama DF.
pub const PROTOCOL_VERSION: u8 = 0x01;
/// Cabecera DF en el aire: DF lenHi lenLo CKSUM cat 01 sub payHi payLo.
pub const DATA_HEADER_LEN: usize = 9;
/// Longitud fija de un ACK FD.
pub const ACK_LEN: usize = 9;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ProtocolError {
    TooShort,
    BadStart(u8),
    BadChecksum { expected: u8, found: u8 },
    BadLength { len: usize, available: usize },
}

impl std::fmt::Display for ProtocolError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            ProtocolError::TooShort => write!(f, "trama demasiado corta"),
            ProtocolError::BadStart(b) => write!(f, "byte inicial inesperado: 0x{b:02X}"),
            ProtocolError::BadChecksum { expected, found } => {
                write!(
                    f,
                    "checksum inválido: esperado 0x{expected:02X}, recibido 0x{found:02X}"
                )
            }
            ProtocolError::BadLength { len, available } => {
                write!(f, "longitud inválida: declara {len}, hay {available}")
            }
        }
    }
}

impl std::error::Error for ProtocolError {}

/// Suma módulo 256 usada por el protocolo.
pub fn checksum(bytes: &[u8]) -> u8 {
    bytes.iter().fold(0u8, |acc, b| acc.wrapping_add(*b))
}

/// Construye una trama DF lista para escribir en la característica RX.
///
/// `cat` y `sub` son la categoría y subcomando (p. ej. `0x19, 0x00` para
/// leer capacidades). El checksum se calcula sobre todos los bytes salvo él
/// mismo y se inserta en la posición 3.
pub fn build_frame(cat: u8, sub: u8, payload: &[u8]) -> Vec<u8> {
    let n = payload.len();
    debug_assert!(n + 5 <= u16::MAX as usize);
    let len = (n + 5) as u16;

    let mut frame = Vec::with_capacity(DATA_HEADER_LEN + n);
    frame.push(DATA_START);
    frame.extend_from_slice(&len.to_be_bytes());
    frame.push(cat);
    frame.push(PROTOCOL_VERSION);
    frame.push(sub);
    frame.extend_from_slice(&(n as u16).to_be_bytes());
    frame.extend_from_slice(payload);

    let sum = checksum(&frame);
    frame.insert(3, sum);
    frame
}

/// Construye un ACK FD. `aux` suele ser 0 y `status` 1 para confirmar.
pub fn build_ack(cat: u8, sub: u8, aux: u16, status: u8) -> Vec<u8> {
    let mut ack = vec![
        ACK_START,
        0x00,
        0x05,
        0x00,
        cat,
        sub,
        (aux >> 8) as u8,
        aux as u8,
        status,
    ];
    let sum = checksum(&ack);
    ack[3] = sum;
    ack
}

/// ACK que la app envía al recibir una trama DF: mismo `cat`/`sub`, aux 0, status 1.
pub fn ack_for(frame: &DataFrame) -> Vec<u8> {
    build_ack(frame.cat, frame.sub, 0x0000, 0x01)
}

/// Trama de datos ya validada.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DataFrame {
    pub cat: u8,
    pub sub: u8,
    pub payload: Vec<u8>,
}

/// ACK recibido del reloj (o construido por nosotros).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct AckFrame {
    pub cat: u8,
    pub sub: u8,
    pub aux: u16,
    pub status: u8,
}

impl AckFrame {
    pub fn is_ok(&self) -> bool {
        self.status == 0x01
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Packet {
    Data(DataFrame),
    Ack(AckFrame),
}

/// Parsea una trama DF completa.
pub fn parse_data_frame(bytes: &[u8]) -> Result<DataFrame, ProtocolError> {
    if bytes.len() < DATA_HEADER_LEN {
        return Err(ProtocolError::TooShort);
    }
    if bytes[0] != DATA_START {
        return Err(ProtocolError::BadStart(bytes[0]));
    }
    let declared_len = u16::from_be_bytes([bytes[1], bytes[2]]) as usize;
    if bytes.len() < declared_len + 4 {
        return Err(ProtocolError::BadLength {
            len: declared_len + 4,
            available: bytes.len(),
        });
    }
    let found = bytes[3];
    let expected = checksum(
        &bytes[..3]
            .iter()
            .chain(bytes[4..].iter())
            .copied()
            .collect::<Vec<_>>(),
    );
    if found != expected {
        return Err(ProtocolError::BadChecksum { expected, found });
    }
    let payload_len = u16::from_be_bytes([bytes[7], bytes[8]]) as usize;
    if payload_len + 5 != declared_len || bytes.len() < DATA_HEADER_LEN + payload_len {
        return Err(ProtocolError::BadLength {
            len: declared_len + 4,
            available: bytes.len(),
        });
    }
    Ok(DataFrame {
        cat: bytes[4],
        sub: bytes[6],
        payload: bytes[DATA_HEADER_LEN..DATA_HEADER_LEN + payload_len].to_vec(),
    })
}

/// Parsea un ACK FD completo.
pub fn parse_ack_frame(bytes: &[u8]) -> Result<AckFrame, ProtocolError> {
    if bytes.len() < ACK_LEN {
        return Err(ProtocolError::TooShort);
    }
    if bytes[0] != ACK_START {
        return Err(ProtocolError::BadStart(bytes[0]));
    }
    let found = bytes[3];
    let expected = checksum(
        &bytes[..3]
            .iter()
            .chain(bytes[4..ACK_LEN].iter())
            .copied()
            .collect::<Vec<_>>(),
    );
    if found != expected {
        return Err(ProtocolError::BadChecksum { expected, found });
    }
    Ok(AckFrame {
        cat: bytes[4],
        sub: bytes[5],
        aux: u16::from_be_bytes([bytes[6], bytes[7]]),
        status: bytes[8],
    })
}

/// Estado del parser para notificaciones BLE, que pueden llegar partidas o
/// pegadas. Se le van añadiendo bytes y devuelve las tramas completas.
#[derive(Debug, Default)]
pub struct FrameAccumulator {
    buffer: Vec<u8>,
}

impl FrameAccumulator {
    pub fn new() -> Self {
        Self::default()
    }

    /// Bytes pendientes de completar una trama.
    pub fn pending(&self) -> &[u8] {
        &self.buffer
    }

    /// Añade bytes recibidos y devuelve las tramas completas en orden.
    /// Los bytes basura se descartan buscando el siguiente DF/FD.
    pub fn push(&mut self, data: &[u8]) -> Vec<Packet> {
        self.buffer.extend_from_slice(data);
        let mut packets = Vec::new();
        loop {
            // Resincronizar con el siguiente inicio de trama conocido.
            while let Some(&first) = self.buffer.first() {
                if first == DATA_START || first == ACK_START {
                    break;
                }
                self.buffer.remove(0);
            }
            let Some(&first) = self.buffer.first() else {
                break;
            };

            if first == ACK_START {
                if self.buffer.len() < ACK_LEN {
                    break;
                }
                match parse_ack_frame(&self.buffer[..ACK_LEN]) {
                    Ok(ack) => {
                        self.buffer.drain(..ACK_LEN);
                        packets.push(Packet::Ack(ack));
                    }
                    Err(_) => {
                        // ACK corrupto: descartar el primer byte y resincronizar.
                        self.buffer.remove(0);
                    }
                }
            } else {
                // DF: hacen falta 3 bytes para conocer la longitud total.
                if self.buffer.len() < 3 {
                    break;
                }
                let total = u16::from_be_bytes([self.buffer[1], self.buffer[2]]) as usize + 4;
                if total < DATA_HEADER_LEN {
                    self.buffer.remove(0);
                    continue;
                }
                if self.buffer.len() < total {
                    break;
                }
                match parse_data_frame(&self.buffer[..total]) {
                    Ok(frame) => {
                        self.buffer.drain(..total);
                        packets.push(Packet::Data(frame));
                    }
                    Err(_) => {
                        self.buffer.remove(0);
                    }
                }
            }
        }
        packets
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn frame_sin_payload_coincide_con_la_app() {
        // SettingIssuedUtils.getDeviceFeatures(): getSendByte(0x19, 0x00, []).
        // IssuedUtil deja [DF,00,05,19,01,00,00,00] (byte 3 provisional) y
        // NotifyWriteUtils.addSumCheck inserta la suma en el byte 3.
        let frame = build_frame(0x19, 0x00, &[]);
        // suma = DF + 00 + 05 + 19 + 01 + 00 + 00 + 00 = 0xFE
        assert_eq!(
            frame,
            vec![0xDF, 0x00, 0x05, 0xFE, 0x19, 0x01, 0x00, 0x00, 0x00]
        );
    }

    #[test]
    fn frame_con_payload() {
        let frame = build_frame(0x0F, 0x03, &[0xAB, 0xCD]);
        // len = 2 + 5 = 7; suma = DF + 00 + 07 + 0F + 01 + 03 + 00 + 02 + AB + CD = 0x273 -> 0x73
        assert_eq!(frame[0..4], [0xDF, 0x00, 0x07, 0x73]);
        assert_eq!(&frame[4..], &[0x0F, 0x01, 0x03, 0x00, 0x02, 0xAB, 0xCD]);
        assert_eq!(parse_data_frame(&frame).unwrap().payload, vec![0xAB, 0xCD]);
    }

    #[test]
    fn ack_coincide_con_config_ack() {
        let ack = build_ack(0x19, 0x00, 0, 1);
        // suma = FD + 00 + 05 + 19 + 00 + 00 + 00 + 01 = 0x11C -> 0x1C
        assert_eq!(
            ack,
            vec![0xFD, 0x00, 0x05, 0x1C, 0x19, 0x00, 0x00, 0x00, 0x01]
        );
        let parsed = parse_ack_frame(&ack).unwrap();
        assert!(parsed.is_ok());
        assert_eq!(parsed.cat, 0x19);
        assert_eq!(parsed.sub, 0x00);
    }

    #[test]
    fn ack_for_usa_cat_y_sub_de_la_trama() {
        let data = DataFrame {
            cat: 0x0F,
            sub: 0x09,
            payload: vec![1, 2, 3],
        };
        let ack = ack_for(&data);
        let parsed = parse_ack_frame(&ack).unwrap();
        assert_eq!(
            (parsed.cat, parsed.sub, parsed.aux, parsed.status),
            (0x0F, 0x09, 0, 1)
        );
    }

    #[test]
    fn checksum_invalido_se_detecta() {
        let mut frame = build_frame(0x19, 0x00, &[]);
        frame[3] ^= 0xFF;
        assert!(matches!(
            parse_data_frame(&frame),
            Err(ProtocolError::BadChecksum { .. })
        ));
    }

    #[test]
    fn acumulador_reensambla_notificaciones_partidas_y_pegadas() {
        let a = build_frame(0x19, 0x00, &[0xAA, 0x00, 0x11, 0x01]);
        let b = build_ack(0x0F, 0x01, 0, 1);
        let mut stream = Vec::new();
        stream.extend_from_slice(&[0x00, 0xFF]); // basura inicial
        stream.extend_from_slice(&a[..4]);
        stream.extend_from_slice(&a[4..]);
        stream.extend_from_slice(&b);

        let mut acc = FrameAccumulator::new();
        let mut packets = Vec::new();
        // byte a byte
        for byte in &stream {
            packets.extend(acc.push(&[*byte]));
        }
        assert_eq!(packets.len(), 2);
        match &packets[0] {
            Packet::Data(f) => {
                assert_eq!((f.cat, f.sub), (0x19, 0x00));
                assert_eq!(f.payload, vec![0xAA, 0x00, 0x11, 0x01]);
            }
            _ => panic!("se esperaba DataFrame"),
        }
        assert!(matches!(
            packets[1],
            Packet::Ack(AckFrame {
                cat: 0x0F,
                sub: 0x01,
                ..
            })
        ));
        assert!(acc.pending().is_empty());
    }

    #[test]
    fn acumulador_espera_trama_incompleta() {
        let a = build_frame(0x0F, 0x03, &[1, 2, 3, 4, 5]);
        let mut acc = FrameAccumulator::new();
        assert!(acc.push(&a[..5]).is_empty());
        assert_eq!(acc.pending().len(), 5);
        let packets = acc.push(&a[5..]);
        assert_eq!(packets.len(), 1);
        assert!(acc.pending().is_empty());
    }
}
