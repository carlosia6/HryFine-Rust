fn main() {
    // El plugin BLE vive en Kotlin (gen/android/.../BlePlugin.kt) y se registra
    // desde MainActivity. Declaramos aqui sus comandos para que el ACL de Tauri
    // permita invocarlos como `plugin:ble|ble_scan`, etc.
    let ble = tauri_build::InlinedPlugin::new()
        .commands(&[
            "ble_scan",
            "ble_connect",
            "ble_disconnect",
            "ble_refresh",
            "ble_set_time",
            "ble_find_watch",
            "ble_upload_face",
            "ble_upload_status",
            "ble_sync_health",
            "ble_select_face",
            "ble_set_language",
            "ble_set_toggle",
            "ble_set_disturb",
            "ble_set_range",
            "ble_set_power_save",
            "ble_set_wearing",
            "ble_set_drink",
            "ble_set_sedentary",
            "ble_set_alarms",
            "ble_exit_app",
        ])
        .default_permission(tauri_build::DefaultPermissionRule::AllowAllCommands);
    tauri_build::try_build(tauri_build::Attributes::new().plugin("ble", ble))
        .expect("error en tauri-build");
}
