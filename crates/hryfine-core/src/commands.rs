//! Constructores de los comandos de solo lectura usados por la CLI.
//!
//! Categorías y subcomandos extraídos de `GeneralUtils`, `SettingIssuedUtils`
//! y `NotifyWriteUtils` del APK 3.8.26.

use crate::frame::build_frame;

/// `SettingIssuedUtils.getDeviceFeatures()` -> `getSendByte(0x19, 0x00, [])`.
pub const CAT_DEVICE_FEATURES: u8 = 0x19;
pub const SUB_DEVICE_FEATURES: u8 = 0x00;

/// `GeneralUtils.requestDeviceInfo()` -> `getSendByte(0xF3, 0x00)`.
/// La respuesta trae versión de firmware y nombre del proyecto.
pub const CAT_DEVICE_INFO: u8 = 0xF3;
pub const SUB_DEVICE_INFO: u8 = 0x00;

/// `NotifyWriteUtils.syncProcess()` -> `getSendByte(0x0F, 0x01)`.
/// El reloj responde con `0F/09` (lista de esferas instaladas, ver
/// `BleDataUtils.handleWatchFaceInfo`).
pub const CAT_WATCH_FACE: u8 = 0x0F;
pub const SUB_WATCH_FACE_LIST_REQUEST: u8 = 0x01;
pub const SUB_WATCH_FACE_LIST_RESPONSE: u8 = 0x09;

/// `GeneralUtils.requestProductIdentification()` -> `getSendByte(0x20, 0x00)`.
pub const CAT_PRODUCT_ID: u8 = 0x20;
pub const SUB_PRODUCT_ID: u8 = 0x00;

/// Lee la respuesta de capacidades (`19/00`). Su payload empieza por `0xAA`.
pub fn get_device_features() -> Vec<u8> {
    build_frame(CAT_DEVICE_FEATURES, SUB_DEVICE_FEATURES, &[])
}

/// Lee versión de firmware y nombre de proyecto (`F3/00`).
pub fn get_device_info() -> Vec<u8> {
    build_frame(CAT_DEVICE_INFO, SUB_DEVICE_INFO, &[])
}

/// Pide la lista de esferas instaladas (`0F/01`).
pub fn get_installed_watch_faces() -> Vec<u8> {
    build_frame(CAT_WATCH_FACE, SUB_WATCH_FACE_LIST_REQUEST, &[])
}

/// Pide el identificador de producto (`20/00`).
pub fn get_product_id() -> Vec<u8> {
    build_frame(CAT_PRODUCT_ID, SUB_PRODUCT_ID, &[])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn comandos_de_lectura() {
        assert_eq!(
            get_device_features(),
            vec![0xDF, 0x00, 0x05, 0xFE, 0x19, 0x01, 0x00, 0x00, 0x00]
        );
        // F3/00: suma = DF + 00 + 05 + F3 + 01 + 00 + 00 + 00 = 0x1D8 -> 0xD8
        assert_eq!(
            get_device_info(),
            vec![0xDF, 0x00, 0x05, 0xD8, 0xF3, 0x01, 0x00, 0x00, 0x00]
        );
        // 0F/01: suma = DF + 00 + 05 + 0F + 01 + 01 + 00 + 00 = 0xF5
        assert_eq!(
            get_installed_watch_faces(),
            vec![0xDF, 0x00, 0x05, 0xF5, 0x0F, 0x01, 0x01, 0x00, 0x00]
        );
    }
}
