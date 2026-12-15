//! OTA de esferas (watchfaces) por el canal FF00, reconstruido de HryFine 3.8.26
//! y verificado contra un reloj E06B_T39 real.
//!
//! Resumen del flujo:
//! 1. El host escribe en FF02 una trama D5 de inicio: `D5 05 01 01 00 00 00 06
//!    <mtu-3:u16> <tamano:u32> <checksum>`. `mtu-3` es el MTU ATT solicitado menos 3.
//! 2. El reloj responde por FF01 otra trama D5 con operacion `0x81` (inicio).
//!    Si `status != 0` la rechaza (13 = esfera demasiado grande). Si `status == 0`,
//!    el payload trae: `packet_bytes:u16` (tamano maximo de la trama D6, incluido
//!    el byte 0xD6), `send_interval_ms:u16`, `packets_per_group:u8`,
//!    `timeout_units:u8` (timeout = units * 5000 ms).
//! 3. Los datos se parten en trozos de `packet_bytes - 1`; cada trozo se envia
//!    como `D6 <trozo>`. Se agrupan de `packets_per_group` en `packets_per_group`.
//!    Tras cada grupo se envia `D5 05 01 02 00 00 00 01 <crc8_grupo> <checksum>`
//!    y el reloj confirma con una trama D5 operacion `0x82`, status 0.
//! 4. Al terminar todos los grupos se envia el CRC-8 del archivo completo:
//!    `D5 05 01 03 00 00 00 01 <crc8_archivo> <checksum>`, y el reloj responde
//!    con operacion `0x83`, status 0.
//!
//! CRC-8: polinomio 0x31, init 0, sin xor final. Los CRC de grupo y de archivo
//! se calculan sobre los datos originales (sin el byte 0xD6).

/// Prefijo de las tramas de datos de archivo host -> reloj.
pub const DATA_PACKET: u8 = 0xD6;
/// Prefijo de las tramas de control (inicio, CRC de grupo, CRC de archivo).
pub const CONTROL_HEADER: u8 = 0xD5;
/// Categoria fija usada por OTAUtils: main=5 (CMD_WATCH_FACE).
pub const MAIN_CMD_WATCH_FACE: u8 = 5;
/// Subcomando fijo para esferas.
pub const SECOND_CMD_WATCH_FACE: u8 = 1;

pub const OP_START: u8 = 0x01;
pub const OP_GROUP_CRC: u8 = 0x02;
pub const OP_FILE_CRC: u8 = 0x03;

pub const ACK_START: u8 = 0x81;
pub const ACK_GROUP_CRC: u8 = 0x82;
pub const ACK_FILE_CRC: u8 = 0x83;
pub const ACK_EXTRA: u8 = 0x80;

/// Estado que devuelve el reloj cuando rechaza una esfera por tamano.
pub const STATUS_WATCHFACE_TOO_LARGE: u8 = 13;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum OtaError {
    InvalidParams,
    InvalidResponse,
    DeviceRejected { operation: u8, status: u8 },
}

impl std::fmt::Display for OtaError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            OtaError::InvalidParams => write!(f, "parametros OTA invalidos"),
            OtaError::InvalidResponse => write!(f, "respuesta OTA invalida"),
            OtaError::DeviceRejected { operation, status } => {
                if *operation == ACK_START && *status == STATUS_WATCHFACE_TOO_LARGE {
                    write!(f, "el reloj rechaza la esfera: demasiado grande (status 13)")
                } else {
                    write!(
                        f,
                        "el reloj rechaza la operacion OTA 0x{operation:02X} (status {status})"
                    )
                }
            }
        }
    }
}

impl std::error::Error for OtaError {}

/// CRC-8 con polinomio 0x31, init 0, sin xor final (algoritmo de OTAUtils.sendData).
pub fn crc8(data: &[u8], initial: u8) -> u8 {
    let mut crc = initial;
    for &byte in data {
        crc ^= byte;
        for _ in 0..8 {
            crc = if crc & 0x80 != 0 {
                (crc << 1) ^ 0x31
            } else {
                crc << 1
            };
        }
    }
    crc
}

/// CRC-8 del archivo completo.
pub fn file_crc(data: &[u8]) -> u8 {
    crc8(data, 0)
}

/// Construye una trama D5 de control. El checksum es la suma de todos los bytes
/// anteriores (incluido el propio byte D5) modulo 256.
pub fn build_control(operation: u8, payload: &[u8]) -> Vec<u8> {
    let mut frame = Vec::with_capacity(9 + payload.len());
    frame.push(CONTROL_HEADER);
    frame.push(MAIN_CMD_WATCH_FACE);
    frame.push(SECOND_CMD_WATCH_FACE);
    frame.push(operation);
    frame.push(0);
    frame.push(0);
    frame.extend_from_slice(&(payload.len() as u16).to_be_bytes());
    frame.extend_from_slice(payload);
    let sum = frame
        .iter()
        .fold(0u8, |acc, b| acc.wrapping_add(*b));
    frame.push(sum);
    frame
}

/// Trama D5 de inicio: `mtu_arg` es el MTU ATT menos 3; `file_size`, el numero de
/// bytes del archivo ya decodificado (no el tamano del base64).
pub fn build_start(mtu_arg: u16, file_size: u32) -> Vec<u8> {
    let mut payload = Vec::with_capacity(6);
    payload.extend_from_slice(&mtu_arg.to_be_bytes());
    payload.extend_from_slice(&file_size.to_be_bytes());
    build_control(OP_START, &payload)
}

/// Trama de datos D6 con un trozo del archivo.
pub fn build_packet(chunk: &[u8]) -> Vec<u8> {
    let mut frame = Vec::with_capacity(1 + chunk.len());
    frame.push(DATA_PACKET);
    frame.extend_from_slice(chunk);
    frame
}

/// Trama D5 con el CRC-8 de un grupo.
pub fn build_group_crc(crc: u8) -> Vec<u8> {
    build_control(OP_GROUP_CRC, &[crc])
}

/// Trama D5 con el CRC-8 del archivo completo.
pub fn build_file_crc(crc: u8) -> Vec<u8> {
    build_control(OP_FILE_CRC, &[crc])
}

/// Respuesta D5 decodificada del reloj por FF01.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OtaAck {
    pub operation: u8,
    pub status: u8,
    pub payload: Vec<u8>,
}

impl OtaAck {
    /// Comprueba operacion y status; devuelve el payload o el rechazo del reloj.
    pub fn expect_ok(&self, operation: u8) -> Result<&[u8], OtaError> {
        if self.operation != operation {
            return Err(OtaError::InvalidResponse);
        }
        if self.status != 0 {
            return Err(OtaError::DeviceRejected {
                operation: self.operation,
                status: self.status,
            });
        }
        Ok(&self.payload)
    }

    /// Interpreta el ACK de inicio (operacion 0x81) como parametros de transferencia.
    pub fn start_params(&self) -> Result<StartParams, OtaError> {
        let payload = self.expect_ok(ACK_START)?;
        StartParams::parse(payload)
    }
}

/// Decodifica una trama D5 completa recibida por FF01.
pub fn decode_ack(frame: &[u8]) -> Result<OtaAck, OtaError> {
    if frame.len() < 9 || frame[0] != CONTROL_HEADER {
        return Err(OtaError::InvalidResponse);
    }
    let payload_len = u16::from_be_bytes([frame[6], frame[7]]) as usize;
    if frame.len() != payload_len + 9 {
        return Err(OtaError::InvalidResponse);
    }
    let sum = frame[..frame.len() - 1]
        .iter()
        .fold(0u8, |acc, b| acc.wrapping_add(*b));
    if sum != *frame.last().unwrap() {
        return Err(OtaError::InvalidResponse);
    }
    Ok(OtaAck {
        operation: frame[3],
        status: frame[5],
        payload: frame[8..8 + payload_len].to_vec(),
    })
}

/// Parametros que el reloj devuelve en el ACK de inicio (0x81).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct StartParams {
    /// Tamano maximo de la trama D6 completa, incluido el byte 0xD6.
    pub packet_bytes: u16,
    pub send_interval_ms: u16,
    /// Numero de paquetes D6 por grupo antes de enviar el CRC de grupo.
    pub packets_per_group: u8,
    /// Unidades de 5000 ms para el timeout de cada grupo.
    pub timeout_units: u8,
}

impl StartParams {
    pub fn parse(payload: &[u8]) -> Result<Self, OtaError> {
        if payload.len() < 6 {
            return Err(OtaError::InvalidResponse);
        }
        let packet_bytes = u16::from_be_bytes([payload[0], payload[1]]);
        let send_interval_ms = u16::from_be_bytes([payload[2], payload[3]]);
        let packets_per_group = payload[4];
        let timeout_units = payload[5];
        if packet_bytes < 2 || packets_per_group == 0 {
            return Err(OtaError::InvalidResponse);
        }
        Ok(StartParams {
            packet_bytes,
            send_interval_ms,
            packets_per_group,
            timeout_units,
        })
    }

    /// Tiempo maximo de espera del ACK de grupo (minimo 20 s).
    pub fn group_timeout_ms(&self) -> u64 {
        let units = if self.timeout_units == 0 { 4 } else { self.timeout_units as u64 };
        (units * 5000).max(20_000)
    }

    /// Trozo de archivo maximo por paquete D6.
    pub fn chunk_size(&self) -> usize {
        (self.packet_bytes as usize).saturating_sub(1).max(1)
    }
}

/// Grupo listo para enviar: tramas D6 y CRC-8 del grupo.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OtaGroup {
    pub packets: Vec<Vec<u8>>,
    pub crc: u8,
    /// Bytes de archivo (sin cabecera D6) contenidos en este grupo.
    pub data_bytes: usize,
}

/// Planifica los grupos de una esfera. Debe llamarse con los parametros que
/// devuelve el reloj; `packet_bytes` no puede superar el limite ATT (MTU - 3).
pub fn plan_groups(data: &[u8], params: &StartParams) -> Result<Vec<OtaGroup>, OtaError> {
    if data.is_empty() || params.packet_bytes < 2 || params.packets_per_group == 0 {
        return Err(OtaError::InvalidParams);
    }
    let chunk_size = params.chunk_size();
    let per_group = params.packets_per_group as usize;
    let mut groups = Vec::new();
    let mut offset = 0usize;
    while offset < data.len() {
        let mut packets = Vec::with_capacity(per_group);
        let mut crc = 0u8;
        let start = offset;
        for _ in 0..per_group {
            if offset >= data.len() {
                break;
            }
            let end = (offset + chunk_size).min(data.len());
            let chunk = &data[offset..end];
            crc = crc8(chunk, crc);
            packets.push(build_packet(chunk));
            offset = end;
        }
        groups.push(OtaGroup {
            packets,
            crc,
            data_bytes: offset - start,
        });
    }
    Ok(groups)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn crc8_known_vector() {
        // CRC-8 polinomio 0x31, init 0, sin xor final.
        assert_eq!(crc8(b"123456789", 0), 0xA2);
        assert_eq!(crc8(b"", 0), 0x00);
        assert_eq!(crc8(&[0x00], 0), 0x00);
        assert_eq!(file_crc(b"123456789"), 0xA2);
    }

    #[test]
    fn start_frame_matches_real_probe() {
        // Trama real enviada al reloj E06B_T39 con MTU 256 -> arg=182 y 95729 bytes.
        let frame = build_start(182, 95729);
        assert_eq!(
            frame,
            vec![0xD5, 0x05, 0x01, 0x01, 0x00, 0x00, 0x00, 0x06, 0x00, 0xB6, 0x00, 0x01, 0x75, 0xF1, 0xFF]
        );
        // Segunda esfera real: 17639 bytes.
        assert_eq!(
            build_start(182, 17639),
            vec![0xD5, 0x05, 0x01, 0x01, 0x00, 0x00, 0x00, 0x06, 0x00, 0xB6, 0x00, 0x00, 0x44, 0xE7, 0xC3]
        );
    }

    #[test]
    fn crc_control_frames_match_real_probe() {
        assert_eq!(build_group_crc(0xCE), vec![0xD5, 0x05, 0x01, 0x02, 0x00, 0x00, 0x00, 0x01, 0xCE, 0xAC]);
        assert_eq!(build_file_crc(0xA8), vec![0xD5, 0x05, 0x01, 0x03, 0x00, 0x00, 0x00, 0x01, 0xA8, 0x87]);
    }

    #[test]
    fn data_packet_has_d6_prefix() {
        assert_eq!(build_packet(&[1, 2, 3]), vec![0xD6, 1, 2, 3]);
    }

    #[test]
    fn decode_real_start_ack() {
        let frame = [0xD5, 0x05, 0x01, 0x81, 0x00, 0x00, 0x00, 0x06, 0x00, 0xB6, 0x00, 0x14, 0x0A, 0x14, 0x4A];
        let ack = decode_ack(&frame).unwrap();
        assert_eq!(ack.operation, 0x81);
        assert_eq!(ack.status, 0);
        assert_eq!(ack.payload, vec![0x00, 0xB6, 0x00, 0x14, 0x0A, 0x14]);
        let params = ack.start_params().unwrap();
        assert_eq!(params.packet_bytes, 182);
        assert_eq!(params.send_interval_ms, 20);
        assert_eq!(params.packets_per_group, 10);
        assert_eq!(params.timeout_units, 20);
        assert_eq!(params.chunk_size(), 181);
        assert_eq!(params.group_timeout_ms(), 100_000);
    }

    #[test]
    fn decode_real_group_and_file_acks() {
        let group = decode_ack(&[0xD5, 0x05, 0x01, 0x82, 0x00, 0x00, 0x00, 0x00, 0x5D]).unwrap();
        assert_eq!(group.operation, 0x82);
        assert_eq!(group.expect_ok(ACK_GROUP_CRC).unwrap(), &[] as &[u8]);
        let file = decode_ack(&[0xD5, 0x05, 0x01, 0x83, 0x00, 0x00, 0x00, 0x00, 0x5E]).unwrap();
        assert_eq!(file.operation, 0x83);
        assert_eq!(file.expect_ok(ACK_FILE_CRC).unwrap(), &[] as &[u8]);
    }

    #[test]
    fn decode_too_large_rejection() {
        // Respuesta real al intentar subir una esfera de 95729 bytes a un reloj de 73728.
        let ack = decode_ack(&[0xD5, 0x05, 0x01, 0x81, 0x00, 0x0D, 0x00, 0x00, 0x69]).unwrap();
        assert_eq!(ack.operation, 0x81);
        assert_eq!(ack.status, STATUS_WATCHFACE_TOO_LARGE);
        let err = ack.start_params().unwrap_err();
        assert_eq!(err, OtaError::DeviceRejected { operation: 0x81, status: 13 });
        assert!(err.to_string().contains("demasiado grande"));
    }

    #[test]
    fn decode_rejects_bad_checksum_and_length() {
        assert_eq!(decode_ack(&[0xD5, 0x05, 0x01, 0x82, 0x00, 0x00, 0x00, 0x00, 0x00]), Err(OtaError::InvalidResponse));
        assert_eq!(decode_ack(&[0xD5, 0x05, 0x01, 0x82, 0x00]), Err(OtaError::InvalidResponse));
        // longitud declarada 1 pero sin payload
        assert_eq!(decode_ack(&[0xD5, 0x05, 0x01, 0x82, 0x00, 0x00, 0x00, 0x01, 0x00]), Err(OtaError::InvalidResponse));
    }

    #[test]
    fn plan_matches_real_17639_byte_upload() {
        // 17639 bytes, packet_bytes=182, 10 paquetes por grupo:
        // 98 paquetes, 10 grupos, primero 1810 bytes, ultimo 1349 bytes (8 paquetes).
        let data: Vec<u8> = (0..17639).map(|i| ((i * 31 + 7) & 0xFF) as u8).collect();
        let params = StartParams {
            packet_bytes: 182,
            send_interval_ms: 20,
            packets_per_group: 10,
            timeout_units: 20,
        };
        let groups = plan_groups(&data, &params).unwrap();
        assert_eq!(groups.len(), 10);
        assert_eq!(groups.iter().map(|g| g.packets.len()).sum::<usize>(), 98);
        assert!(groups[..9].iter().all(|g| g.packets.len() == 10 && g.data_bytes == 1810));
        assert_eq!(groups[9].packets.len(), 8);
        assert_eq!(groups[9].data_bytes, 1349);
        assert!(groups.iter().all(|g| g.packets.iter().all(|p| p[0] == 0xD6 && p.len() <= 182)));
        // El CRC de archivo encadenando grupos coincide con el CRC directo.
        let mut rolling = 0u8;
        for g in &groups {
            for p in &g.packets {
                rolling = crc8(&p[1..], rolling);
            }
        }
        assert_eq!(rolling, file_crc(&data));
    }
}
