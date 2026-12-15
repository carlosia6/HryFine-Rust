package com.hryfire.app

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import app.tauri.annotation.Command
import app.tauri.plugin.Invoke
import app.tauri.plugin.JSArray
import app.tauri.plugin.JSObject
import app.tauri.plugin.Plugin
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import org.json.JSONArray

/**
 * Plugin BLE propio de HryFire (sin SDKs de terceros).
 *
 * Implementa el protocolo verificado contra el reloj real:
 *  - canal NUS 6E400001 (escritura 6E400002, notificaciones 6E400003): tramas DF/FD
 *  - canal OTA 0000FF00 (notificaciones FF01, escritura FF02): D5/D6, CRC-8 poly 0x31
 *  - comandos 19/00, F3/00, 0F/01, 0F/03, 02/01 (hora) y 02/0B (buscar reloj)
 */
class BlePlugin(private val host: Activity) : Plugin(host) {
  companion object {
    private const val TAG = "HryFireBle"
    private const val REQ_PERMISSIONS = 9107

    private const val SVC_MAIN = "6e400001-b5a3-f393-e0a9-e50e24dcca9f"
    private const val CHR_WRITE_MAIN = "6e400002-b5a3-f393-e0a9-e50e24dcca9f"
    private const val CHR_NOTIFY_MAIN = "6e400003-b5a3-f393-e0a9-e50e24dcca9f"
    private const val SVC_BATTERY = "0000180f-0000-1000-8000-00805f9b34fb"
    private const val CHR_BATTERY = "00002a19-0000-1000-8000-00805f9b34fb"
    private const val SVC_OTA = "0000ff00-0000-1000-8000-00805f9b34fb"
    private const val CHR_OTA_NOTIFY = "0000ff01-0000-1000-8000-00805f9b34fb"
    private const val CHR_OTA_WRITE = "0000ff02-0000-1000-8000-00805f9b34fb"
    private const val UUID_CCCD = "00002902-0000-1000-8000-00805f9b34fb"

    private const val STATE_DISCONNECTED = "disconnected"
    private const val STATE_CONNECTING = "connecting"
    private const val STATE_CONNECTED = "connected"

    private const val Q_IDLE = 0
    private const val Q_BATTERY = 1
    private const val Q_CAPS = 2
    private const val Q_FIRMWARE = 3
    private const val Q_FACES = 4
  }

  private val handler = Handler(Looper.getMainLooper())
  private val btManager = host.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
  private val adapter: BluetoothAdapter? get() = btManager?.adapter

  // ------------------------------------------------------------------ scan
  private var scanner: BluetoothLeScanner? = null
  private var scanning = false
  private var scanInvoke: Invoke? = null
  private var scanCallback: ScanCallback? = null
  private val seen = LinkedHashMap<String, JSObject>()

  // ------------------------------------------------------------------ GATT
  private var gatt: BluetoothGatt? = null
  private var connState = STATE_DISCONNECTED
  private var deviceName = ""
  private var deviceAddress = ""
  private var mainWrite: BluetoothGattCharacteristic? = null
  private var mainNotify: BluetoothGattCharacteristic? = null
  private var otaWrite: BluetoothGattCharacteristic? = null
  private var otaNotify: BluetoothGattCharacteristic? = null
  private var batteryChar: BluetoothGattCharacteristic? = null
  private var negotiatedMtu = 23

  // perfil/estado del reloj
  private var battery: Int? = null
  private var firmware = ""
  private var project = ""
  private var rid = 10
  private var shape = 1
  private var formatId = "8"
  private var feature = "1F"
  private var maxDialBytes = 73728L
  private var faces = ArrayList<String>()
  private var activeFace = ""
  private var capsParsed = false

  // cola de notificaciones CCCD: mainNotify -> otaNotify
  private val notifyQueue = ArrayList<BluetoothGattCharacteristic>()
  private var notifyIndex = 0
  private var descriptorRetries = 0
  private var descriptorTimeout: Runnable? = null

  // cola de escrituras GATT
  private class WriteOp(
    val chr: BluetoothGattCharacteristic,
    val data: ByteArray,
    val label: String,
    val ack: Boolean
  ) {
    var retries: Int = 0
  }
  private val writeQueue = ArrayDeque<WriteOp>()
  private var activeWrite: WriteOp? = null
  private var writeTimeout: Runnable? = null

  // consultas de informacin
  private var queryInvoke: Invoke? = null
  private var queryStage = Q_IDLE
  private var queryTimeout: Runnable? = null
  private var connectInvoke: Invoke? = null
  private var connectTimeout: Runnable? = null
  private var refreshing = false

  private var permissionCallback: ((Boolean) -> Unit)? = null

  // ------------------------------------------------------------------ OTA
  private var uploadActive = false
  private var uploadDone = false
  private var uploadSuccess = false
  private var uploadError: String? = null
  private var uploadPhase = ""
  private var uploadCode = ""
  private var uploadData: ByteArray? = null
  private var uploadProgress = 0
  private var uploadBytesSent = 0
  private var uploadPacketsTotal = 0
  private var uploadPacketsDone = 0
  private var uploadGroupsTotal = 0
  private var uploadGroupsDone = 0
  private var uploadFrameMax = 181
  private var uploadChunkSize = 180
  private var uploadGroupSize = 10
  private var uploadTimeoutUnits = 4
  private var uploadGroupCrc = 0
  private var uploadFileCrc = 0
  private var uploadOffset = 0
  private var otaBuffer = ByteArrayOutputStream()
  private var otaTimeout: Runnable? = null

  // ------------------------------------------------------------------ salud (cat 05)
  private var healthInvoke: Invoke? = null
  private var healthTimeout: Runnable? = null
  private var healthFrames = 0
  private var healthGotEnd = false
  private var healthToday: JSObject? = null
  private var healthHourly = JSArray()
  private var healthHeart = JSArray()
  private var healthBlood = JSArray()
  private var healthSleep = JSArray()
  private val healthOther = ArrayList<Int>()

  // ================================================================== lifecycle

  override fun onDestroy() {
    destroy()
  }

  private fun destroy() {
    try { stopScanInternal() } catch (_: Exception) {}
    try { closeGatt() } catch (_: Exception) {}
    handler.removeCallbacksAndMessages(null)
  }

  // ================================================================== permissions

  private fun hasBlePermissions(): Boolean {
    return if (Build.VERSION.SDK_INT >= 31) {
      host.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
        host.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    } else {
      host.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
  }

  private fun ensurePermissions(callback: (Boolean) -> Unit) {
    if (Build.VERSION.SDK_INT < 31 && adapter?.isEnabled != true) {
      callback(false); return
    }
    if (hasBlePermissions()) { callback(true); return }
    permissionCallback = callback
    val need = if (Build.VERSION.SDK_INT >= 31) {
      arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
      arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    host.requestPermissions(need, REQ_PERMISSIONS)
  }

  fun onRequestPermissionsResult(requestCode: Int, grantResults: IntArray): Boolean {
    if (requestCode != REQ_PERMISSIONS) return false
    val ok = hasBlePermissions() && (grantResults.isEmpty() || grantResults.all { it == PackageManager.PERMISSION_GRANTED })
    val cb = permissionCallback
    permissionCallback = null
    handler.post { cb?.invoke(ok) }
    return true
  }

  // ================================================================== commands

  @Command
  fun bleStatus(invoke: Invoke) {
    handler.post {
      val out = JSObject()
      out.put("state", connState)
      out.put("name", deviceName)
      out.put("address", deviceAddress)
      out.put("transfer", uploadStatusObject())
      invoke.resolve(out)
    }
  }

  @Command
  fun bleScan(invoke: Invoke) {
    handler.post { handleScan(invoke) }
  }

  private fun handleScan(invoke: Invoke) {
    val duration = invoke.getArgs().getInteger("durationMs", 7000).coerceIn(2500, 15000).toLong()
    if (scanning) { invoke.reject("Ya hay un escaneo en curso."); return }
    if (!hasBlePermissions()) {
      ensurePermissions { ok ->
        if (ok) handleScan(invoke) else invoke.reject("Sin permiso de Bluetooth para escanear.")
      }
      return
    }
    val ad = adapter
    if (ad == null) { invoke.reject("Este telefono no tiene Bluetooth."); return }
    if (!ad.isEnabled) { invoke.reject("Activa el Bluetooth del telefono e intentalo de nuevo."); return }
    val sc = ad.bluetoothLeScanner
    if (sc == null) { invoke.reject("El escaner Bluetooth no esta disponible."); return }
    seen.clear()
    scanning = true
    scanInvoke = invoke
    scanner = sc
    val cb = object : ScanCallback() {
      override fun onScanResult(callbackType: Int, result: ScanResult) { handleScanResult(result) }
      override fun onBatchScanResults(results: MutableList<ScanResult>) { results.forEach { handleScanResult(it) } }
      override fun onScanFailed(errorCode: Int) {
        handler.post {
          if (!scanning) return@post
          scanning = false
          val inv = scanInvoke; scanInvoke = null
          try { scanner?.stopScan(this) } catch (_: Exception) {}
          inv?.reject("El escaneo Bluetooth fallo (codigo $errorCode).")
        }
      }
    }
    scanCallback = cb
    val settings = ScanSettings.Builder()
      .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
      .setReportDelay(0)
      .build()
    try {
      sc.startScan(null, settings, cb)
    } catch (e: Exception) {
      scanning = false; scanInvoke = null; scanCallback = null
      invoke.reject("No se pudo iniciar el escaneo: ${e.message}")
      return
    }
    handler.postDelayed({
      if (scanning) finishScan()
    }, duration)
  }

  private fun handleScanResult(result: ScanResult?) {
    if (result == null) return
    handler.post {
      if (!scanning) return@post
      val dev = result.device ?: return@post
      val addr = try { dev.address } catch (_: Exception) { null } ?: return@post
      var name = ""
      try { name = dev.name ?: "" } catch (_: Exception) {}
      if (name.isEmpty()) {
        try { name = result.scanRecord?.deviceName ?: "" } catch (_: Exception) {}
      }
      name = name.trim()
      // El reloj puede anunciarse sin nombre en el primer paquete (el nombre llega
      // en el scan response) o delatar el servicio NUS/OTA en su advertisement.
      // No descartamos dispositivos sin nombre: la UI prioriza los compatibles y
      // deja los demas al final en una seccion plegable.
      var compatible = false
      try {
        result.scanRecord?.serviceUuids?.forEach { uuid ->
          val u = uuid.toString().lowercase(Locale.US)
          if (u.startsWith("6e400001") || u.startsWith("0000ff00") || u.startsWith("6e40ff01")) compatible = true
        }
      } catch (_: Exception) {}
      val rssi = result.rssi
      val prev = seen[addr]
      var bestName = name
      var bestRssi = rssi
      var bestCompat = compatible
      if (prev != null) {
        val oldRssi = prev.getInteger("rssi", -999)
        val oldName = try { prev.getString("name", "") ?: "" } catch (_: Exception) { "" }
        val oldCompat = try { prev.getBoolean("compatible", false) } catch (_: Exception) { false }
        if (oldRssi > bestRssi) bestRssi = oldRssi
        if (bestName.isEmpty()) bestName = oldName
        if (oldCompat) bestCompat = true
        if (bestRssi == oldRssi && bestName == oldName && bestCompat == oldCompat) return@post
      }
      val o = JSObject()
      o.put("name", bestName)
      o.put("address", addr)
      o.put("rssi", bestRssi)
      o.put("compatible", bestCompat)
      seen[addr] = o
      Log.d(TAG, "scan $addr name=${bestName.ifEmpty { "(sin nombre)" }} rssi=$bestRssi compatible=$bestCompat")
    }
  }

  private fun finishScan() {
    if (!scanning) return
    scanning = false
    try { scanner?.stopScan(scanCallback) } catch (_: Exception) {}
    scanCallback = null
    scanner = null
    val inv = scanInvoke
    scanInvoke = null
    val arr = JSArray()
    for (o in seen.values) arr.put(o)
    Log.d(TAG, "scan finished devices=${seen.size}")
    val out = JSObject()
    out.put("devices", arr)
    inv?.resolve(out)
  }

  private fun stopScanInternal() {
    if (!scanning) return
    scanning = false
    try { scanner?.stopScan(scanCallback) } catch (_: Exception) {}
    scanCallback = null; scanner = null
    val inv = scanInvoke; scanInvoke = null
    inv?.reject("Escaneo cancelado.")
  }

  @Command
  fun bleConnect(invoke: Invoke) {
    handler.post {
      val addr = invoke.getArgs().getString("address", "")?.trim()?.uppercase(Locale.US) ?: ""
      if (!addr.matches(Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$"))) {
        invoke.reject("Direccion Bluetooth invalida."); return@post
      }
      if (uploadActive) { invoke.reject("Hay una transferencia en curso."); return@post }
      if (connState == STATE_CONNECTING || queryStage != Q_IDLE) {
        invoke.reject("Ya hay una conexion o consulta en curso."); return@post
      }
      ensurePermissions { ok ->
        if (!ok) { invoke.reject("Sin permiso de Bluetooth para conectar."); return@ensurePermissions }
        startConnect(addr, invoke)
      }
    }
  }

  private fun startConnect(addr: String, invoke: Invoke) {
    val ad = adapter
    if (ad == null) { invoke.reject("Este telefono no tiene Bluetooth."); return }
    if (!ad.isEnabled) { invoke.reject("Activa el Bluetooth del telefono e intentalo de nuevo."); return }
    closeGatt()
    resetDeviceState()
    val dev: BluetoothDevice = try { ad.getRemoteDevice(addr) } catch (e: Exception) {
      invoke.reject("No se pudo abrir el dispositivo $addr."); return
    }
    deviceAddress = addr
    try { deviceName = dev.name ?: "Smartwatch" } catch (_: Exception) { deviceName = "Smartwatch" }
    connState = STATE_CONNECTING
    connectInvoke = invoke
    val g = try {
      dev.connectGatt(host, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    } catch (e: Exception) {
      connState = STATE_DISCONNECTED; connectInvoke = null
      invoke.reject("No se pudo iniciar la conexion: ${e.message}"); return
    }
    if (g == null) {
      connState = STATE_DISCONNECTED; connectInvoke = null
      invoke.reject("El telefono no pudo crear la conexion GATT."); return
    }
    gatt = g
    scheduleConnectTimeout()
  }

  private fun resetDeviceState() {
    deviceAddress = ""
    deviceName = "Smartwatch"
    mainWrite = null; mainNotify = null; otaWrite = null; otaNotify = null; batteryChar = null
    negotiatedMtu = 23
    battery = null; firmware = ""; project = ""
    rid = 10; shape = 1; formatId = "8"; feature = "1F"; maxDialBytes = 73728L
    faces = ArrayList(); activeFace = ""; capsParsed = false
    notifyQueue.clear(); notifyIndex = 0
    writeQueue.clear(); activeWrite = null
    queryInvoke = null; queryStage = Q_IDLE; refreshing = false
    uploadActive = false; uploadDone = false; uploadSuccess = false; uploadError = null
    uploadPhase = ""; uploadCode = ""; uploadData = null; uploadProgress = 0
    uploadTimeoutUnits = 4
    otaBuffer = ByteArrayOutputStream()
    cancelHealthTimeout()
    healthInvoke = null; healthFrames = 0; healthGotEnd = false
    healthToday = null; healthHourly = JSArray(); healthHeart = JSArray(); healthBlood = JSArray(); healthSleep = JSArray()
    healthOther.clear()
  }

  private fun scheduleConnectTimeout() {
    cancelConnectTimeout()
    val r = Runnable {
      if (connectInvoke != null) {
        failConnect("Tiempo de espera agotado conectando con el reloj. Acercalo y cierra HryFine.")
      }
    }
    connectTimeout = r
    handler.postDelayed(r, 25000)
  }

  private fun cancelConnectTimeout() {
    connectTimeout?.let { handler.removeCallbacks(it) }
    connectTimeout = null
  }

  private fun failConnect(message: String) {
    if (connectInvoke == null) return
    val inv = connectInvoke
    connectInvoke = null
    cancelConnectTimeout()
    cancelQueryTimeout()
    queryInvoke = null; queryStage = Q_IDLE
    inv?.reject(message)
    closeGatt()
    connState = STATE_DISCONNECTED
  }

  private fun closeGatt() {
    cancelConnectTimeout()
    cancelQueryTimeout()
    cancelOtaTimeout()
    rejectHealth("La conexion con el reloj se cerro durante la sincronizacion.")
    writeTimeout?.let { handler.removeCallbacks(it) }; writeTimeout = null
    descriptorTimeout?.let { handler.removeCallbacks(it) }; descriptorTimeout = null
    writeQueue.clear(); activeWrite = null
    notifyQueue.clear(); notifyIndex = 0
    try { gatt?.disconnect() } catch (_: Exception) {}
    try { gatt?.close() } catch (_: Exception) {}
    gatt = null
    mainWrite = null; mainNotify = null; otaWrite = null; otaNotify = null; batteryChar = null
    connState = if (uploadActive) connState else STATE_DISCONNECTED
  }

  @Command
  fun bleDisconnect(invoke: Invoke) {
    handler.post {
      if (uploadActive) { invoke.reject("Espera a que termine la transferencia de la esfera."); return@post }
      val okObj = JSObject(); okObj.put("ok", true)
      if (gatt == null && connState == STATE_DISCONNECTED) { invoke.resolve(okObj); return@post }
      val inv = connectInvoke; connectInvoke = null
      inv?.reject("Conexion cancelada.")
      val q = queryInvoke; queryInvoke = null
      q?.reject("Conexion cancelada.")
      closeGatt()
      connState = STATE_DISCONNECTED
      queryStage = Q_IDLE
      invoke.resolve(okObj)
    }
  }

  @Command
  fun bleRefresh(invoke: Invoke) {
    handler.post {
      if (connState != STATE_CONNECTED || gatt == null) { invoke.reject("No hay reloj conectado."); return@post }
      if (uploadActive) { invoke.reject("Espera a que termine la transferencia."); return@post }
      if (queryStage != Q_IDLE || queryInvoke != null) { invoke.reject("Ya hay una consulta en curso."); return@post }
      if (healthInvoke != null) { invoke.reject("Espera a que termine la sincronizacion de salud."); return@post }
      startQueries(invoke, false)
    }
  }

  @Command
  fun bleSetTime(invoke: Invoke) {
    handler.post {
      val g = gatt
      if (connState != STATE_CONNECTED || g == null || mainWrite == null) { invoke.reject("No hay reloj conectado."); return@post }
      if (uploadActive) { invoke.reject("Espera a que termine la transferencia."); return@post }
      val cal = Calendar.getInstance()
      val year = (cal.get(Calendar.YEAR) - 2000) and 0x3F
      val month = cal.get(Calendar.MONTH) + 1
      val day = cal.get(Calendar.DAY_OF_MONTH)
      val hour = cal.get(Calendar.HOUR_OF_DAY)
      val minute = cal.get(Calendar.MINUTE)
      val second = cal.get(Calendar.SECOND)
      val packed = ((year.toLong() shl 26) or (month.toLong() shl 22) or (day.toLong() shl 17) or
        (hour.toLong() shl 12) or (minute.toLong() shl 6) or second.toLong()).toInt()
      val payload = byteArrayOf(
        ((packed ushr 24) and 0xFF).toByte(),
        ((packed ushr 16) and 0xFF).toByte(),
        ((packed ushr 8) and 0xFF).toByte(),
        (packed and 0xFF).toByte()
      )
      enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x02, 0x01, payload), "SET_TIME 02/01", false), false)
      val out = JSObject(); out.put("ok", true)
      handler.postDelayed({ invoke.resolve(out) }, 120)
    }
  }

  @Command
  fun bleFindWatch(invoke: Invoke) {
    handler.post {
      if (connState != STATE_CONNECTED || gatt == null || mainWrite == null) { invoke.reject("No hay reloj conectado."); return@post }
      if (uploadActive) { invoke.reject("Espera a que termine la transferencia."); return@post }
      enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x02, 0x0B, byteArrayOf(0x01)), "FIND_WATCH 02/0B", false), false)
      val out = JSObject(); out.put("ok", true)
      handler.postDelayed({ invoke.resolve(out) }, 120)
    }
  }

  // ================================================================== ajustes del reloj
  // Comandos reconstruidos de SettingIssuedUtils (APK 3.8.26):
  //   0F/03  seleccionar esfera instalada (payload = codigo de 8 bytes)
  //   02/15  idioma del reloj (04 = espanol; tabla de DeviceLanguageUtils.getLanguage)
  //   02/0D  monitorizacion cardiaca automatica (switchHeart)
  //   02/0C  foto remota (switchPhoto)
  //   02/19  temperatura (switchTemperature)
  //   02/1C  oxigeno en sangre (switchBloodOxygen)
  //   02/1A  formato de hora (settingHourUnit; 0 = 24 h)
  //   02/1B  unidades (settingUnit; 0 = metrico)
  //   02/14  no molestar: [activo, inicioHi, inicioLo, finHi, finLo] (minutos desde medianoche)

  private fun requireReady(invoke: Invoke): Boolean {
    if (connState != STATE_CONNECTED || gatt == null || mainWrite == null) {
      invoke.reject("No hay reloj conectado.")
      return false
    }
    if (uploadActive) {
      invoke.reject("Espera a que termine la transferencia.")
      return false
    }
    return true
  }

  @Command
  fun bleSelectFace(invoke: Invoke) {
    handler.post {
      if (!requireReady(invoke)) return@post
      if (queryStage != Q_IDLE || queryInvoke != null) { invoke.reject("El reloj esta ocupado. Espera un segundo."); return@post }
      val code = (invoke.getArgs().getString("code", "") ?: "").trim().lowercase(Locale.US)
      if (!code.matches(Regex("^[0-9a-f]{16}$"))) { invoke.reject("Codigo de esfera invalido."); return@post }
      val payload = ByteArray(8) { i -> code.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
      enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x0F, 0x03, payload), "SELECT_FACE 0F/03", false), false)
      activeFace = code
      Log.i(TAG, "select face code=$code")
      val out = JSObject(); out.put("ok", true)
      handler.postDelayed({ invoke.resolve(out) }, 150)
    }
  }

  @Command
  fun bleSetLanguage(invoke: Invoke) {
    handler.post {
      if (!requireReady(invoke)) return@post
      val lang = invoke.getArgs().getInteger("language", 4).coerceIn(0, 255)
      enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x02, 0x15, byteArrayOf(lang.toByte())), "SET_LANGUAGE 02/15", false), false)
      Log.i(TAG, "set language code=$lang")
      val out = JSObject(); out.put("ok", true)
      handler.postDelayed({ invoke.resolve(out) }, 120)
    }
  }

  @Command
  fun bleSetToggle(invoke: Invoke) {
    handler.post {
      if (!requireReady(invoke)) return@post
      val kind = invoke.getArgs().getString("kind", "") ?: ""
      val value = invoke.getArgs().getInteger("value", 0) != 0
      val sub: Int
      val payload: ByteArray
      when (kind) {
        "heart" -> { sub = 0x0D; payload = byteArrayOf(if (value) 1 else 0) }
        "photo" -> { sub = 0x0C; payload = byteArrayOf(if (value) 1 else 0) }
        "temperature" -> { sub = 0x19; payload = byteArrayOf(if (value) 1 else 0) }
        "bloodOxygen" -> { sub = 0x1C; payload = byteArrayOf(if (value) 1 else 0) }
        "hour24" -> { sub = 0x1A; payload = byteArrayOf(if (value) 0 else 1) }
        "unitMetric" -> { sub = 0x1B; payload = byteArrayOf(if (value) 0 else 1) }
        else -> { invoke.reject("Ajuste desconocido."); return@post }
      }
      enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x02, sub, payload), "SET_TOGGLE 02/" + String.format(Locale.US, "%02X", sub), false), false)
      Log.i(TAG, "set toggle kind=$kind value=$value sub=0x${String.format(Locale.US, "%02X", sub)}")
      val out = JSObject(); out.put("ok", true)
      handler.postDelayed({ invoke.resolve(out) }, 120)
    }
  }

  @Command
  fun bleSetDisturb(invoke: Invoke) {
    handler.post {
      if (!requireReady(invoke)) return@post
      val enabled = invoke.getArgs().getInteger("enabled", 0) != 0
      val start = invoke.getArgs().getInteger("startMin", 1320).coerceIn(0, 1439)
      val end = invoke.getArgs().getInteger("endMin", 420).coerceIn(0, 1439)
      val payload = byteArrayOf(
        (if (enabled) 1 else 0).toByte(),
        ((start shr 8) and 0xFF).toByte(), (start and 0xFF).toByte(),
        ((end shr 8) and 0xFF).toByte(), (end and 0xFF).toByte()
      )
      enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x02, 0x14, payload), "DISTURB 02/14", false), false)
      Log.i(TAG, "set disturb enabled=$enabled start=$start end=$end")
      val out = JSObject(); out.put("ok", true)
      handler.postDelayed({ invoke.resolve(out) }, 120)
    }
  }

  // ================================================================== ajustes adicionales
  // Reconstruidos de SettingIssuedUtils (APK 3.8.26):
  //   02/09  levantar la muneca (wrist): [activo, inicioMin:u16 BE, finMin:u16 BE]
  //   02/0F  monitorizacion de sueno (sleep): mismo formato
  //   02/14  no molestar (dnd): mismo formato
  //   02/06  metodo de uso: [1 = mano izquierda, 2 = mano derecha]
  //   02/21  recordatorio de beber agua: [lunchBreak, activo, intervalo/15, horaInicio, horaFin, repeat]
  //   02/05  recordatorio de sedentarismo: [lunchBreak, activo, umbralHi, umbralLo, (min-30)/15, horaInicio, horaFin, repeat]
  //   02/02  recordatorio de alarma: N * 5 bytes (fecha/hora + serial + mascara de dias)
  //   1A/09  modo de ahorro de energia: [activo]

  @Command
  fun bleSetRange(invoke: Invoke) {
    handler.post {
      if (!requireReady(invoke)) return@post
      val args = invoke.getArgs()
      val kind = args.getString("kind", "") ?: ""
      val sub = when (kind) {
        "wrist" -> 0x09
        "sleep" -> 0x0F
        "dnd" -> 0x14
        else -> { invoke.reject("Tipo de horario desconocido."); return@post }
      }
      val enabled = args.getInteger("enabled", 0) != 0
      val start = args.getInteger("startMin", 0).coerceIn(0, 1439)
      val end = args.getInteger("endMin", 0).coerceIn(0, 1439)
      val payload = byteArrayOf(
        (if (enabled) 1 else 0).toByte(),
        ((start shr 8) and 0xFF).toByte(), (start and 0xFF).toByte(),
        ((end shr 8) and 0xFF).toByte(), (end and 0xFF).toByte()
      )
      enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x02, sub, payload), "RANGE 02/" + String.format(Locale.US, "%02X", sub), false), false)
      Log.i(TAG, "set range kind=$kind enabled=$enabled start=$start end=$end")
      val out = JSObject(); out.put("ok", true)
      handler.postDelayed({ invoke.resolve(out) }, 120)
    }
  }

  @Command
  fun bleSetPowerSave(invoke: Invoke) {
    handler.post {
      if (!requireReady(invoke)) return@post
      val enabled = invoke.getArgs().getInteger("enabled", 0) != 0
      val payload = byteArrayOf((if (enabled) 1 else 0).toByte())
      enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x1A, 0x09, payload), "POWER_SAVE 1A/09", false), false)
      Log.i(TAG, "set power save enabled=$enabled")
      val out = JSObject(); out.put("ok", true)
      handler.postDelayed({ invoke.resolve(out) }, 120)
    }
  }

  @Command
  fun bleSetWearing(invoke: Invoke) {
    handler.post {
      if (!requireReady(invoke)) return@post
      val left = invoke.getArgs().getBoolean("left", true)
      val payload = byteArrayOf((if (left) 1 else 2).toByte())
      enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x02, 0x06, payload), "WEARING 02/06", false), false)
      Log.i(TAG, "set wearing left=$left")
      val out = JSObject(); out.put("ok", true)
      handler.postDelayed({ invoke.resolve(out) }, 120)
    }
  }

  @Command
  fun bleSetDrink(invoke: Invoke) {
    handler.post {
      if (!requireReady(invoke)) return@post
      val args = invoke.getArgs()
      val enabled = args.getInteger("enabled", 0) != 0
      val startHour = args.getInteger("startHour", 8).coerceIn(0, 23)
      val endHour = args.getInteger("endHour", 22).coerceIn(0, 23)
      val interval = args.getInteger("intervalMin", 45).coerceIn(15, 480)
      val lunch = args.getInteger("lunchBreak", 1) != 0
      val repeat = args.getInteger("repeat", 0x7F).coerceIn(1, 0x7F)
      val payload = byteArrayOf(
        (if (lunch) 1 else 0).toByte(),
        (if (enabled) 1 else 0).toByte(),
        ((interval / 15) and 0xFF).toByte(),
        startHour.toByte(),
        endHour.toByte(),
        (repeat and 0x7F).toByte()
      )
      enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x02, 0x21, payload), "DRINK 02/21", false), false)
      Log.i(TAG, "set drink enabled=$enabled start=$startHour end=$endHour interval=$interval")
      val out = JSObject(); out.put("ok", true)
      handler.postDelayed({ invoke.resolve(out) }, 120)
    }
  }

  @Command
  fun bleSetSedentary(invoke: Invoke) {
    handler.post {
      if (!requireReady(invoke)) return@post
      val args = invoke.getArgs()
      val enabled = args.getInteger("enabled", 0) != 0
      val startHour = args.getInteger("startHour", 9).coerceIn(0, 23)
      val endHour = args.getInteger("endHour", 18).coerceIn(0, 23)
      val interval = args.getInteger("intervalMin", 45).coerceIn(30, 120)
      val lunch = args.getInteger("lunchBreak", 1) != 0
      val repeat = args.getInteger("repeat", 0x7F).coerceIn(1, 0x7F)
      val threshold = 15
      val payload = byteArrayOf(
        (if (lunch) 1 else 0).toByte(),
        (if (enabled) 1 else 0).toByte(),
        ((threshold shr 8) and 0xFF).toByte(),
        (threshold and 0xFF).toByte(),
        (((interval - 30) / 15) and 0xFF).toByte(),
        startHour.toByte(),
        endHour.toByte(),
        (repeat and 0x7F).toByte()
      )
      enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x02, 0x05, payload), "SEDENTARY 02/05", false), false)
      Log.i(TAG, "set sedentary enabled=$enabled start=$startHour end=$endHour interval=$interval")
      val out = JSObject(); out.put("ok", true)
      handler.postDelayed({ invoke.resolve(out) }, 120)
    }
  }

  @Command
  fun bleSetAlarms(invoke: Invoke) {
    handler.post {
      if (!requireReady(invoke)) return@post
      if (queryStage != Q_IDLE || queryInvoke != null) { invoke.reject("El reloj esta ocupado. Espera un segundo."); return@post }
      val raw = invoke.getArgs().getString("alarmsJson", "[]") ?: "[]"
      val arr = try { JSONArray(raw) } catch (e: Exception) { invoke.reject("Lista de alarmas invalida."); return@post }
      if (arr.length() > 7) { invoke.reject("El reloj admite como maximo 7 alarmas."); return@post }
      val cal = Calendar.getInstance()
      val year = (cal.get(Calendar.YEAR) - 2000) and 0x3F
      val month = cal.get(Calendar.MONTH) + 1
      val day = cal.get(Calendar.DAY_OF_MONTH)
      val payload = ByteArray(arr.length() * 5)
      var enabledCount = 0
      for (i in 0 until arr.length()) {
        val a = arr.optJSONObject(i) ?: continue
        val hour = a.optInt("hour", 7).coerceIn(0, 23)
        val minute = a.optInt("minute", 0).coerceIn(0, 59)
        var report = a.optInt("report", 0x7F) and 0x7F
        if (report == 0) report = 0x7F
        val serial = i + 1
        val off = i * 5
        payload[off] = (((year shl 2) + ((month and 0x0F) shr 2)) and 0xFF).toByte()
        payload[off + 1] = ((((month and 3) shl 6) + (day shl 1) + (hour shr 4)) and 0xFF).toByte()
        payload[off + 2] = ((((hour and 0x0F) shl 4) + (minute shr 2)) and 0xFF).toByte()
        payload[off + 3] = ((((minute and 3) shl 6) + (serial shl 3)) and 0xFF).toByte()
        payload[off + 4] = report.toByte()
        enabledCount++
      }
      enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x02, 0x02, payload), "ALARMS 02/02", false), false)
      Log.i(TAG, "set alarms count=$enabledCount bytes=${payload.size}")
      val out = JSObject(); out.put("ok", true); out.put("count", enabledCount)
      handler.postDelayed({ invoke.resolve(out) }, 180)
    }
  }

  // ================================================================== salud (historial cat 05)

  @Command
  fun bleSyncHealth(invoke: Invoke) {
    handler.post {
      if (connState != STATE_CONNECTED || gatt == null || mainWrite == null) { invoke.reject("No hay reloj conectado."); return@post }
      if (uploadActive) { invoke.reject("Espera a que termine la transferencia de la esfera."); return@post }
      if (queryStage != Q_IDLE || queryInvoke != null) { invoke.reject("El reloj esta ocupado leyendo datos. Espera un segundo."); return@post }
      if (healthInvoke != null) { invoke.reject("Ya hay una sincronizacion de salud en curso."); return@post }
      healthInvoke = invoke
      healthFrames = 0
      healthGotEnd = false
      healthToday = null
      healthHourly = JSArray(); healthHeart = JSArray(); healthBlood = JSArray(); healthSleep = JSArray()
      healthOther.clear()
      enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x05, 0x01, ByteArray(0)), "HEALTH 05/01", false), false)
      scheduleHealthTimeout(15000, "salud (esperando respuesta del reloj)")
      Log.i(TAG, "health sync request 05/01")
    }
  }

  private fun scheduleHealthTimeout(ms: Long, label: String) {
    cancelHealthTimeout()
    val r = Runnable {
      healthTimeout = null
      Log.w(TAG, "health timeout: $label")
      finishHealth("timeout")
    }
    healthTimeout = r
    handler.postDelayed(r, ms)
  }

  private fun cancelHealthTimeout() {
    healthTimeout?.let { handler.removeCallbacks(it) }
    healthTimeout = null
  }

  private fun rejectHealth(message: String) {
    cancelHealthTimeout()
    val inv = healthInvoke
    healthInvoke = null
    healthFrames = 0
    inv?.reject(message)
  }

  private fun finishHealth(reason: String) {
    val inv = healthInvoke ?: return
    healthInvoke = null
    cancelHealthTimeout()
    if (connState == STATE_CONNECTED && gatt != null && mainWrite != null) {
      enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x05, 0x06, byteArrayOf(0x00)), "HEALTH 05/06", false), false)
    }
    val out = JSObject()
    healthToday?.let { out.put("today", it) }
    out.put("hourly", healthHourly)
    out.put("heart", healthHeart)
    out.put("bloodPressure", healthBlood)
    out.put("sleep", healthSleep)
    val others = JSArray()
    healthOther.forEach { others.put(it) }
    out.put("otherSubs", others)
    out.put("frames", healthFrames)
    out.put("ended", healthGotEnd)
    out.put("reason", reason)
    Log.i(TAG, "health sync finished reason=$reason frames=$healthFrames hourly=${healthHourly.length()} heart=${healthHeart.length()} bp=${healthBlood.length()} sleep=${healthSleep.length()} ended=$healthGotEnd")
    inv.resolve(out)
  }

  private fun handleHealthDf(sub: Int, payload: ByteArray) {
    healthFrames++
    // Cada trama de salud reinicia el temporizador de silencio (5 s como la app oficial).
    scheduleHealthTimeout(5000, "silencio tras 05/${String.format(Locale.US, "%02X", sub)}")
    when (sub) {
      0x0C -> parseHealthTotal(payload)
      0x02 -> parseHealthHourly(payload)
      0x04 -> parseHealthHeart(payload)
      0x05 -> parseHealthBloodPressure(payload)
      0x09 -> parseHealthSleep(payload)
      0x08 -> {
        healthGotEnd = true
        finishHealth("fin")
      }
      else -> {
        if (!healthOther.contains(sub)) healthOther.add(sub)
      }
    }
    Log.d(TAG, "health frame sub=0x${String.format(Locale.US, "%02X", sub)} len=${payload.size}")
  }

  // El reloj envia los enteros en BIG-ENDIAN (HexUtil.byte2IntLR de HryFine).
  private fun be16(b: ByteArray, off: Int): Int =
    ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

  private fun be32(b: ByteArray, off: Int): Long =
    ((b[off].toLong() and 0xFF) shl 24) or
      ((b[off + 1].toLong() and 0xFF) shl 16) or
      ((b[off + 2].toLong() and 0xFF) shl 8) or
      (b[off + 3].toLong() and 0xFF)

  private fun healthDate(b0: Int, b1: Int): String {
    val year = 2000 + ((b0 and 0x7F) shr 1)
    val month = ((b0 and 0x01) shl 3) or ((b1 and 0xE0) shr 5)
    val day = b1 and 0x1F
    return String.format(Locale.US, "%04d-%02d-%02d", year, month, day)
  }

  private fun formatHealthTime(seconds: Long): String {
    val s = ((seconds % 86400L) + 86400L) % 86400L
    return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
  }

  private fun parseHealthTotal(p: ByteArray) {
    if (p.size < 12) return
    var steps = be32(p, 0)
    var distance = be32(p, 4)
    var calories = be32(p, 8)
    // Mismos limites de cordura que StepUtils.getTotalStepData.
    if (steps > 240000L || distance > 192000L || calories > 4464000L) {
      steps = 0; distance = 0; calories = 0
    }
    val o = JSObject()
    o.put("steps", steps)
    o.put("distance", distance)
    o.put("calories", calories)
    o.put("date", String.format(Locale.US, "%04d-%02d-%02d", Calendar.getInstance().get(Calendar.YEAR), Calendar.getInstance().get(Calendar.MONTH) + 1, Calendar.getInstance().get(Calendar.DAY_OF_MONTH)))
    healthToday = o
  }

  private fun parseHealthHourly(p: ByteArray) {
    if (p.size < 2) return
    val date = healthDate(p[0].toInt() and 0xFF, p[1].toInt() and 0xFF)
    for (i in 0 until 24) {
      val off = 2 + i * 8
      if (off + 8 > p.size) break
      val rawSteps = be16(p, off)
      val valid = rawSteps != 0xFFFF
      val o = JSObject()
      o.put("date", date)
      o.put("hour", i)
      o.put("steps", if (valid) rawSteps else 0)
      o.put("distance", if (valid) be16(p, off + 2) else 0)
      o.put("calories", if (valid) be32(p, off + 4) else 0L)
      o.put("valid", valid)
      healthHourly.put(o)
    }
  }

  private fun parseHealthHeart(p: ByteArray) {
    if (p.size < 4) return
    val date = healthDate(p[0].toInt() and 0xFF, p[1].toInt() and 0xFF)
    val count = p[3].toInt() and 0xFF
    for (i in 0 until count) {
      val off = 4 + i * 8
      if (off + 8 > p.size) break
      val bpm = p[off + 7].toInt() and 0xFF
      if (bpm < 40 || bpm > 160) continue
      val o = JSObject()
      o.put("date", date)
      o.put("time", formatHealthTime(be32(p, off)))
      o.put("kind", p[off + 4].toInt() and 0xFF)
      o.put("bpm", bpm)
      healthHeart.put(o)
    }
  }

  private fun parseHealthBloodPressure(p: ByteArray) {
    if (p.size < 4) return
    val date = healthDate(p[0].toInt() and 0xFF, p[1].toInt() and 0xFF)
    val count = p[3].toInt() and 0xFF
    for (i in 0 until count) {
      val off = 4 + i * 8
      if (off + 8 > p.size) break
      val sys = p[off + 6].toInt() and 0xFF
      val dia = p[off + 7].toInt() and 0xFF
      if (sys <= 50 || dia <= 30 || dia > 200) continue
      val o = JSObject()
      o.put("date", date)
      o.put("time", formatHealthTime(be32(p, off)))
      o.put("systolic", sys)
      o.put("diastolic", dia)
      healthBlood.put(o)
    }
  }

  private fun parseHealthSleep(p: ByteArray) {
    if (p.size < 12) return
    val date = healthDate(p[0].toInt() and 0xFF, p[1].toInt() and 0xFF)
    val start = be16(p, 2)
    var light = be16(p, 4)
    var deep = be16(p, 6)
    val end = be16(p, 8)
    var awake = be16(p, 10)
    if (light > 1439 || deep > 1439 || awake > 1439) { light = 0; deep = 0; awake = 0 }
    val o = JSObject()
    o.put("date", date)
    o.put("startMin", start)
    o.put("endMin", end)
    o.put("lightMin", light)
    o.put("deepMin", deep)
    o.put("awakeMin", awake)
    healthSleep.put(o)
  }

  // ================================================================== GATT callback

  private val gattCallback = object : BluetoothGattCallback() {
    override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
      handler.post {
        if (g !== gatt) return@post
        if (newState == BluetoothProfile.STATE_CONNECTED) {
          val ok = try { g.discoverServices() } catch (_: Exception) { false }
          if (!ok) failConnect("No se pudieron descubrir los servicios Bluetooth del reloj.")
        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
          val wasUploading = uploadActive
          if (connectInvoke != null) {
            failConnect(if (status == 8) "El reloj cancelo la conexion (HryFine sigue conectado?)." else "No se pudo conectar con el reloj (estado $status).")
          } else {
            if (wasUploading) failUpload("El reloj se desconecto durante la transferencia.")
            val q = queryInvoke; queryInvoke = null; queryStage = Q_IDLE
            q?.reject("El reloj se desconecto.")
            if (g === gatt) {
              closeGatt()
              connState = STATE_DISCONNECTED
            }
          }
        }
      }
    }

    override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
      handler.post {
        if (g !== gatt) return@post
        if (status != BluetoothGatt.GATT_SUCCESS) { failConnect("Error descubriendo servicios (codigo $status)."); return@post }
        val services = g.services ?: emptyList()
        mainWrite = findChar(services, SVC_MAIN, CHR_WRITE_MAIN)
        mainNotify = findChar(services, SVC_MAIN, CHR_NOTIFY_MAIN)
        otaWrite = findChar(services, SVC_OTA, CHR_OTA_WRITE)
        otaNotify = findChar(services, SVC_OTA, CHR_OTA_NOTIFY)
        batteryChar = findChar(services, SVC_BATTERY, CHR_BATTERY)
        if (mainWrite == null || mainNotify == null || otaWrite == null || otaNotify == null) {
          failConnect("Este dispositivo no parece un reloj HryFine compatible (faltan canales NUS u OTA).")
          return@post
        }
        try { g.requestMtu(185) } catch (_: Exception) {}
        notifyQueue.clear()
        notifyQueue.add(mainNotify!!)
        notifyQueue.add(otaNotify!!)
        notifyIndex = 0
        enableNextNotification()
      }
    }

    override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
      handler.post {
        if (g === gatt && status == BluetoothGatt.GATT_SUCCESS) negotiatedMtu = mtu
      }
    }

    override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
      handler.post {
        if (g !== gatt) return@post
        descriptorTimeout?.let { handler.removeCallbacks(it) }; descriptorTimeout = null
        descriptorRetries = 0
        notifyIndex++
        if (notifyIndex == 1) {
          // Pequea pausa entre el CCCD principal y el OTA (como OTAUtils.startOTA).
          handler.postDelayed({ enableNextNotification() }, 120)
        } else {
          enableNextNotification()
        }
      }
    }

    override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
      handler.post {
        if (g !== gatt) return@post
        writeTimeout?.let { handler.removeCallbacks(it) }; writeTimeout = null
        val op = activeWrite
        activeWrite = null
        if (status != BluetoothGatt.GATT_SUCCESS) {
          Log.w(TAG, "write failed: ${op?.label} status=$status")
          if (uploadActive && !op?.ack.orFalse()) {
            failUpload("El reloj rechazo un paquete de la esfera (error GATT $status).")
            return@post
          }
        }
        writeNext()
      }
    }

    // API < 33
    override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
      handler.post { handleBatteryRead(g, c, c?.value, status) }
    }

    // API >= 33
    override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
      handler.post { handleBatteryRead(g, c, value, status) }
    }

    override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
      handler.post { handleNotification(g, c, c?.value) }
    }

    override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
      handler.post { handleNotification(g, c, value) }
    }
  }

  private fun Boolean?.orFalse(): Boolean = this == true

  private fun findChar(services: List<BluetoothGattService>, serviceUuid: String, charUuid: String): BluetoothGattCharacteristic? {
    for (s in services) {
      if (s.uuid.toString().lowercase(Locale.US) != serviceUuid) continue
      for (c in s.characteristics) {
        if (c.uuid.toString().lowercase(Locale.US) == charUuid) return c
      }
    }
    return null
  }

  // ================================================================== notifications / CCCD

  private fun enableNextNotification() {
    if (gatt == null) return
    descriptorTimeout?.let { handler.removeCallbacks(it) }; descriptorTimeout = null
    if (notifyIndex >= notifyQueue.size) {
      startQueriesAfterSetup()
      return
    }
    val c = notifyQueue[notifyIndex]
    try {
      gatt?.setCharacteristicNotification(c, true)
      val cccd = c.getDescriptor(UUID.fromString(UUID_CCCD))
      if (cccd == null) {
        notifyIndex++
        enableNextNotification()
        return
      }
      cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
      val ok = gatt?.writeDescriptor(cccd) ?: false
      if (!ok) {
        if (descriptorRetries < 25) {
          descriptorRetries++
          handler.postDelayed({ enableNextNotification() }, 70)
        } else {
          descriptorRetries = 0
          notifyIndex++
          enableNextNotification()
        }
      } else {
        descriptorRetries = 0
        val r = Runnable {
          descriptorTimeout = null
          descriptorRetries = 0
          notifyIndex++
          enableNextNotification()
        }
        descriptorTimeout = r
        handler.postDelayed(r, 2500)
      }
    } catch (e: Exception) {
      Log.w(TAG, "enable notification error: ${e.message}")
      if (descriptorRetries < 25) {
        descriptorRetries++
        handler.postDelayed({ enableNextNotification() }, 70)
      } else {
        descriptorRetries = 0
        notifyIndex++
        enableNextNotification()
      }
    }
  }

  private fun startQueriesAfterSetup() {
    val inv = connectInvoke
    if (inv == null) return
    connectInvoke = null
    connState = STATE_CONNECTED
    startQueries(inv, true)
  }

  private fun handleNotification(g: BluetoothGatt, c: BluetoothGattCharacteristic?, value: ByteArray?) {
    if (g !== gatt || c == null || value == null) return
    when (c.uuid.toString().lowercase(Locale.US)) {
      CHR_NOTIFY_MAIN -> {
        for (p in nusAccumulatorPush(value)) {
          if (p.isData) {
            enqueueWrite(WriteOp(mainWrite!!, buildAck(p.cat, p.sub), "ACK", true), true)
            handleDf(p.cat, p.sub, p.payload)
          }
        }
      }
      CHR_OTA_NOTIFY -> handleOtaChunk(value)
    }
  }

  // ================================================================== queries (battery / caps / firmware / faces)

  private fun startQueries(invoke: Invoke, fromConnect: Boolean) {
    queryInvoke = invoke
    refreshing = !fromConnect
    queryStage = Q_BATTERY
    val bc = batteryChar
    var started = false
    if (bc != null) {
      try { started = gatt?.readCharacteristic(bc) ?: false } catch (_: Exception) { started = false }
    }
    if (started) {
      scheduleQueryTimeout(3000, "lectura de bateria")
    } else {
      goCaps()
    }
  }

  private fun handleBatteryRead(g: BluetoothGatt, c: BluetoothGattCharacteristic?, value: ByteArray?, status: Int) {
    if (g !== gatt) return
    if (queryStage != Q_BATTERY) return
    if (c == null || c.uuid.toString().lowercase(Locale.US) != CHR_BATTERY) { goCaps(); return }
    if (status == BluetoothGatt.GATT_SUCCESS && value != null && value.isNotEmpty()) battery = value[0].toInt() and 0xFF
    goCaps()
  }

  private fun goCaps() {
    if (gatt == null || queryInvoke == null) return
    queryStage = Q_CAPS
    capsParsed = false
    enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x19, 0x00, ByteArray(0)), "CAPS 19/00", false), false)
    scheduleQueryTimeout(3500, "capacidades (19/00)")
  }

  private fun handleDf(cat: Int, sub: Int, payload: ByteArray) {
    if (cat == 0x05 && healthInvoke != null) {
      handleHealthDf(sub, payload)
      return
    }
    if (queryStage == Q_CAPS && cat == 0x19 && sub == 0x00) {
      parseCapabilities(payload)
      cancelQueryTimeout()
      queryStage = Q_FIRMWARE
      enqueueWrite(WriteOp(mainWrite!!, buildFrame(0xF3, 0x00, ByteArray(0)), "FIRMWARE F3/00", false), false)
      scheduleQueryTimeout(3000, "firmware (F3/00)")
    } else if (queryStage == Q_FIRMWARE && cat == 0xF3) {
      parseFirmware(payload)
      cancelQueryTimeout()
      queryStage = Q_FACES
      enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x0F, 0x01, ByteArray(0)), "FACES 0F/01", false), false)
      scheduleQueryTimeout(3000, "esferas instaladas (0F/01)")
    } else if (queryStage == Q_FACES && cat == 0x0F && sub == 0x09) {
      parseFaces(payload)
      completeQueries()
    }
  }

  private fun scheduleQueryTimeout(ms: Long, label: String) {
    cancelQueryTimeout()
    val stageAt = queryStage
    val r = Runnable {
      queryTimeout = null
      if (queryStage != stageAt || queryInvoke == null) return@Runnable
      when (queryStage) {
        Q_BATTERY -> goCaps()
        Q_CAPS -> failQuery("El reloj no respondio a la lectura de capacidades (19/00).")
        Q_FIRMWARE -> {
          queryStage = Q_FACES
          enqueueWrite(WriteOp(mainWrite!!, buildFrame(0x0F, 0x01, ByteArray(0)), "FACES 0F/01", false), false)
          scheduleQueryTimeout(3000, "esferas instaladas")
        }
        Q_FACES -> completeQueries()
      }
    }
    queryTimeout = r
    handler.postDelayed(r, ms)
  }

  private fun cancelQueryTimeout() {
    queryTimeout?.let { handler.removeCallbacks(it) }
    queryTimeout = null
  }

  private fun failQuery(message: String) {
    cancelQueryTimeout()
    val inv = queryInvoke
    val wasConnect = !refreshing
    queryInvoke = null
    queryStage = Q_IDLE
    refreshing = false
    inv?.reject(message)
    if (wasConnect) {
      closeGatt()
      connState = STATE_DISCONNECTED
    }
  }

  private fun completeQueries() {
    cancelQueryTimeout()
    queryStage = Q_IDLE
    refreshing = false
    val inv = queryInvoke
    queryInvoke = null
    inv?.resolve(buildSnapshot())
  }

  private fun parseCapabilities(p: ByteArray) {
    if (p.isEmpty() || (p[0].toInt() and 0xFF) != 0xAA) return
    val b1 = if (p.size > 1) p[1].toInt() and 0xFF else 0
    val b2 = if (p.size > 2) p[2].toInt() and 0xFF else 0
    val b3 = if (p.size > 3) p[3].toInt() and 0xFF else 0
    val b16 = if (p.size > 16) p[16].toInt() and 0xFF else 0
    val b17 = if (p.size > 17) p[17].toInt() and 0xFF else 0
    val b18 = if (p.size > 18) p[18].toInt() and 0xFF else 0
    var r = b2 and 0x0F
    if (p.size >= 17) {
      val ext = b16 and 0x3F
      if (ext != 0) r = ext + 15
    }
    val s = b3 and 0x0F
    val codeFormat = if (p.size >= 18) b17 else 0
    val flags = if (p.size >= 19 && codeFormat == 8) b18 else 0
    val is8 = (flags and 0x40) != 0
    rid = r
    shape = s
    formatId = if (is8) "8" else "2"
    feature = if ((b1 and 0x10) != 0) "3F" else "1F"
    capsParsed = true
    Log.i(TAG, "caps rid=$rid shape=$shape format=$formatId feature=$feature is8=$is8 codeFormat=$codeFormat")
  }

  private fun parseFirmware(p: ByteArray) {
    if (p.isEmpty()) return
    var pos = 0
    val l1 = p[pos].toInt() and 0xFF; pos++
    if (pos + l1 > p.size) return
    firmware = String(p, pos, l1, StandardCharsets.UTF_8); pos += l1
    if (pos < p.size) {
      val l2 = p[pos].toInt() and 0xFF; pos++
      if (pos + l2 <= p.size) project = String(p, pos, l2, StandardCharsets.UTF_8)
    }
    Log.i(TAG, "firmware=$firmware project=$project")
  }

  private fun parseFaces(p: ByteArray) {
    if (p.isEmpty()) return
    val count = p[0].toInt() and 0xFF
    val codeLen = if (formatId == "8") 8 else 2
    val codesStart = 1 + codeLen
    val needed = codesStart + count * codeLen
    if (p.size < needed) return
    activeFace = hexRange(p, 1, codeLen)
    val list = ArrayList<String>()
    for (i in 0 until count) list.add(hexRange(p, codesStart + i * codeLen, codeLen))
    faces = list
    // Los ltimos 4 bytes del payload son el tamano maximo de esfera (p. ej. 0x12000 = 73728).
    if (p.size >= 8) {
      val trailing = ((p[p.size - 8].toLong() and 0xFF) shl 24) or
        ((p[p.size - 7].toLong() and 0xFF) shl 16) or
        ((p[p.size - 6].toLong() and 0xFF) shl 8) or
        (p[p.size - 5].toLong() and 0xFF)
      val maxDial = ((p[p.size - 4].toLong() and 0xFF) shl 24) or
        ((p[p.size - 3].toLong() and 0xFF) shl 16) or
        ((p[p.size - 2].toLong() and 0xFF) shl 8) or
        (p[p.size - 1].toLong() and 0xFF)
      if (maxDial in 4096..4194304) maxDialBytes = maxDial
      if (trailing == 0L) { /* sin datos extra */ }
    }
    Log.i(TAG, "faces=$count active=$activeFace maxDial=$maxDialBytes")
  }

  private fun buildSnapshot(): JSObject {
    val o = JSObject()
    o.put("name", deviceName.ifEmpty { "Smartwatch" })
    o.put("address", deviceAddress)
    battery?.let { o.put("battery", it) }
    o.put("firmware", firmware)
    o.put("project", project)
    o.put("rid", rid)
    o.put("shape", shape)
    o.put("formatId", formatId)
    o.put("feature", feature)
    o.put("maxDialBytes", maxDialBytes)
    o.put("mtu", negotiatedMtu)
    val arr = JSArray()
    faces.forEach { arr.put(it) }
    o.put("faces", arr)
    o.put("activeFace", activeFace)
    return o
  }

  // ================================================================== GATT write queue

  private fun enqueueWrite(op: WriteOp, priority: Boolean) {
    if (priority) writeQueue.addFirst(op) else writeQueue.addLast(op)
    if (activeWrite == null) writeNext()
  }

  private fun writeNext() {
    writeTimeout?.let { handler.removeCallbacks(it) }; writeTimeout = null
    if (activeWrite != null) return
    val g = gatt ?: return
    val op = writeQueue.poll() ?: return
    activeWrite = op
    var ok = false
    try {
      op.chr.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
      op.chr.value = op.data
      ok = g.writeCharacteristic(op.chr)
    } catch (e: Exception) {
      Log.w(TAG, "write error ${op.label}: ${e.message}")
    }
    if (!ok) {
      // El stack GATT de Android solo admite una operacion a la vez (p. ej. sigue
      // terminando el CCCD o el intercambio de MTU). Reintentamos la misma operacion.
      activeWrite = null
      if (op.retries < 40) {
        op.retries++
        writeQueue.addFirst(op)
        handler.postDelayed({ writeNext() }, 60)
      } else {
        Log.w(TAG, "write start failed ${op.label} tras ${op.retries} reintentos")
        if (uploadActive && !op.ack) {
          failUpload("No se pudo enviar un paquete al reloj. Intentalo de nuevo.")
        }
      }
      return
    }
    val r = Runnable {
      writeTimeout = null
      activeWrite = null
      writeNext()
    }
    writeTimeout = r
    handler.postDelayed(r, 1500)
  }

  // ================================================================== NUS frames

  private class DfPacket {
    var isData = false
    var cat = 0; var sub = 0; var aux = 0; var status = 0
    var payload: ByteArray = ByteArray(0)
  }

  private val nusBuf = ByteArrayOutputStream()

  private fun nusAccumulatorPush(data: ByteArray): List<DfPacket> {
    nusBuf.write(data)
    val b = nusBuf.toByteArray()
    val out = ArrayList<DfPacket>()
    var pos = 0
    while (true) {
      while (pos < b.size && (b[pos].toInt() and 0xFF) != 0xDF && (b[pos].toInt() and 0xFF) != 0xFD) pos++
      if (pos >= b.size) break
      val first = b[pos].toInt() and 0xFF
      if (first == 0xFD) {
        if (b.size - pos < 9) break
        var sum = 0
        for (i in 0 until 9) if (i != 3) sum += b[pos + i].toInt() and 0xFF
        if ((sum and 0xFF) != (b[pos + 3].toInt() and 0xFF)) { pos++; continue }
        val p = DfPacket()
        p.isData = false
        p.cat = b[pos + 4].toInt() and 0xFF
        p.sub = b[pos + 5].toInt() and 0xFF
        p.aux = ((b[pos + 6].toInt() and 0xFF) shl 8) or (b[pos + 7].toInt() and 0xFF)
        p.status = b[pos + 8].toInt() and 0xFF
        out.add(p)
        pos += 9
      } else {
        if (b.size - pos < 3) break
        val declared = ((b[pos + 1].toInt() and 0xFF) shl 8) or (b[pos + 2].toInt() and 0xFF)
        val total = declared + 4
        if (total < 9) { pos++; continue }
        if (b.size - pos < total) break
        var sum = 0
        for (i in 0 until total) if (i != 3) sum += b[pos + i].toInt() and 0xFF
        if ((sum and 0xFF) != (b[pos + 3].toInt() and 0xFF)) { pos++; continue }
        val payLen = ((b[pos + 7].toInt() and 0xFF) shl 8) or (b[pos + 8].toInt() and 0xFF)
        if (payLen + 5 != declared || total != 9 + payLen) { pos++; continue }
        val p = DfPacket()
        p.isData = true
        p.cat = b[pos + 4].toInt() and 0xFF
        p.sub = b[pos + 6].toInt() and 0xFF
        p.payload = b.copyOfRange(pos + 9, pos + 9 + payLen)
        out.add(p)
        pos += total
      }
    }
    val rem = b.copyOfRange(pos, b.size)
    nusBuf.reset(); nusBuf.write(rem)
    return out
  }

  private fun buildFrame(cat: Int, sub: Int, payload: ByteArray): ByteArray {
    val len = payload.size + 5
    val f = ByteArray(9 + payload.size)
    f[0] = 0xDF.toByte()
    f[1] = ((len shr 8) and 0xFF).toByte()
    f[2] = (len and 0xFF).toByte()
    f[4] = cat.toByte()
    f[5] = 0x01
    f[6] = sub.toByte()
    f[7] = ((payload.size shr 8) and 0xFF).toByte()
    f[8] = (payload.size and 0xFF).toByte()
    System.arraycopy(payload, 0, f, 9, payload.size)
    var sum = 0
    for (i in f.indices) if (i != 3) sum += f[i].toInt() and 0xFF
    f[3] = (sum and 0xFF).toByte()
    return f
  }

  private fun buildAck(cat: Int, sub: Int): ByteArray {
    val a = byteArrayOf(0xFD.toByte(), 0x00, 0x05, 0x00, cat.toByte(), sub.toByte(), 0x00, 0x00, 0x01)
    var sum = 0
    for (i in a.indices) if (i != 3) sum += a[i].toInt() and 0xFF
    a[3] = (sum and 0xFF).toByte()
    return a
  }

  // ================================================================== OTA watchface upload

  @Command
  fun bleUploadFace(invoke: Invoke) {
    handler.post {
      val args = invoke.getArgs()
      val code = (args.getString("code", "") ?: "").trim().lowercase(Locale.US)
      val dataB64 = args.getString("dataBase64", "") ?: ""
      if (connState != STATE_CONNECTED || gatt == null || otaWrite == null) { invoke.reject("No hay reloj conectado."); return@post }
      if (uploadActive) { invoke.reject("Ya hay una transferencia en curso."); return@post }
      if (queryStage != Q_IDLE || queryInvoke != null) { invoke.reject("El reloj esta ocupado leyendo datos. Espera un segundo."); return@post }
      if (healthInvoke != null) { invoke.reject("El reloj esta sincronizando salud. Espera un segundo."); return@post }
      if (!code.matches(Regex("^[0-9a-f]{16}$"))) { invoke.reject("Codigo de esfera invalido."); return@post }
      val bytes = try { Base64.decode(dataB64, Base64.DEFAULT) } catch (e: Exception) {
        invoke.reject("Los datos de la esfera estan danados."); return@post
      }
      if (bytes.isEmpty()) { invoke.reject("La esfera esta vacia."); return@post }
      val limit = if (maxDialBytes > 0) maxDialBytes else 73728L
      if (bytes.size > limit) {
        invoke.reject("La esfera ocupa ${bytes.size / 1024} KB y tu reloj admite como maximo ${limit / 1024} KB.")
        return@post
      }
      uploadCode = code
      uploadData = bytes
      uploadActive = true
      uploadDone = false
      uploadSuccess = false
      uploadError = null
      uploadPhase = "Iniciando transferencia"
      uploadProgress = 0
      uploadBytesSent = 0
      uploadPacketsTotal = 0
      uploadPacketsDone = 0
      uploadGroupsTotal = 0
      uploadGroupsDone = 0
      uploadOffset = 0
      uploadFileCrc = 0
      otaBuffer = ByteArrayOutputStream()
      val arg = Math.max(20, Math.min(negotiatedMtu, 185) - 3)
      val payload = ByteArray(6)
      payload[0] = ((arg shr 8) and 0xFF).toByte()
      payload[1] = (arg and 0xFF).toByte()
      payload[2] = ((bytes.size shr 24) and 0xFF).toByte()
      payload[3] = ((bytes.size shr 16) and 0xFF).toByte()
      payload[4] = ((bytes.size shr 8) and 0xFF).toByte()
      payload[5] = (bytes.size and 0xFF).toByte()
      enqueueWrite(WriteOp(otaWrite!!, buildD5(5, 1, 1, payload), "OTA START", false), false)
      scheduleOtaTimeout(12000, "El reloj no respondio al inicio de la transferencia.")
      Log.i(TAG, "upload start code=$code size=${bytes.size} arg=$arg mtu=$negotiatedMtu")
      val out = JSObject(); out.put("started", true)
      invoke.resolve(out)
    }
  }

  @Command
  fun bleUploadStatus(invoke: Invoke) {
    handler.post { invoke.resolve(uploadStatusObject()) }
  }

  private fun uploadStatusObject(): JSObject {
    val o = JSObject()
    o.put("active", uploadActive)
    o.put("done", uploadDone)
    o.put("success", uploadSuccess)
    o.put("progress", uploadProgress)
    o.put("phase", if (uploadError != null) uploadPhase else uploadPhase.ifEmpty { if (uploadDone && uploadSuccess) "Activada en tu reloj" else "Preparando" })
    o.put("error", uploadError ?: "")
    o.put("code", uploadCode)
    o.put("bytesSent", uploadBytesSent)
    o.put("totalBytes", uploadData?.size ?: 0)
    o.put("packetsDone", uploadPacketsDone)
    o.put("packetsTotal", uploadPacketsTotal)
    o.put("groupsDone", uploadGroupsDone)
    o.put("groupsTotal", uploadGroupsTotal)
    return o
  }

  private fun failUpload(message: String) {
    cancelOtaTimeout()
    uploadError = message
    uploadPhase = message
    uploadSuccess = false
    uploadActive = false
    uploadDone = true
    Log.w(TAG, "upload failed: $message")
  }

  private fun scheduleOtaTimeout(ms: Long, message: String) {
    cancelOtaTimeout()
    val r = Runnable {
      otaTimeout = null
      if (uploadActive) failUpload(message)
    }
    otaTimeout = r
    handler.postDelayed(r, ms)
  }

  private fun cancelOtaTimeout() {
    otaTimeout?.let { handler.removeCallbacks(it) }
    otaTimeout = null
  }

  private fun handleOtaChunk(chunk: ByteArray) {
    otaBuffer.write(chunk)
    val b = otaBuffer.toByteArray()
    var pos = 0
    while (true) {
      while (pos < b.size && (b[pos].toInt() and 0xFF) != 0xD5) pos++
      if (b.size - pos < 8) break
      val payloadLen = ((b[pos + 6].toInt() and 0xFF) shl 8) or (b[pos + 7].toInt() and 0xFF)
      val total = payloadLen + 9
      if (b.size - pos < total) break
      val frame = b.copyOfRange(pos, pos + total)
      pos += total
      handleD5Frame(frame)
    }
    val rem = b.copyOfRange(pos, b.size)
    otaBuffer.reset(); otaBuffer.write(rem)
  }

  private fun handleD5Frame(f: ByteArray) {
    if (f.size < 9) return
    val main = f[1].toInt() and 0xFF
    val second = f[2].toInt() and 0xFF
    val type = f[3].toInt() and 0xFF
    val status = f[5].toInt() and 0xFF
    val payloadLen = Math.max(0, f.size - 9)
    val payload = f.copyOfRange(8, 8 + payloadLen)
    if (main != 5 || second != 1) return
    when (type) {
      0x81 -> {
        if (!uploadActive) return
        if (status != 0) {
          val msg = if (status == 13) "El reloj rechazo la esfera por tamano (max. ${maxDialBytes / 1024} KB)." else "El reloj rechazo el inicio de la transferencia (codigo $status)."
          failUpload(msg); return
        }
        if (payload.size < 6) { failUpload("Respuesta de inicio OTA incompleta."); return }
        val deviceMtu = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
        val interval = ((payload[2].toInt() and 0xFF) shl 8) or (payload[3].toInt() and 0xFF)
        uploadGroupSize = payload[4].toInt() and 0xFF
        uploadTimeoutUnits = payload[5].toInt() and 0xFF
        val gattMax = if (negotiatedMtu >= 23) negotiatedMtu - 3 else 20
        val frameMax = Math.max(2, Math.min(deviceMtu, gattMax))
        uploadChunkSize = frameMax - 1
        uploadFrameMax = frameMax
        if (uploadGroupSize <= 0) uploadGroupSize = 1
        val data = uploadData ?: ByteArray(0)
        uploadPacketsTotal = (data.size + uploadChunkSize - 1) / uploadChunkSize
        uploadGroupsTotal = (uploadPacketsTotal + uploadGroupSize - 1) / uploadGroupSize
        Log.i(TAG, "ota ack deviceMtu=$deviceMtu interval=$interval group=$uploadGroupSize timeout=$uploadTimeoutUnits chunk=$uploadChunkSize packets=$uploadPacketsTotal groups=$uploadGroupsTotal")
        cancelOtaTimeout()
        uploadPhase = "Enviando esfera al reloj"
        handler.postDelayed({ if (uploadActive) sendUploadGroup() }, 200)
      }
      0x82 -> {
        if (!uploadActive) return
        if (status != 0) { failUpload("El reloj rechazo un grupo de datos (codigo $status)."); return }
        cancelOtaTimeout()
        uploadGroupsDone++
        uploadPhase = "Enviando esfera al reloj"
        if (uploadPacketsDone >= uploadPacketsTotal) {
          sendUploadFileCrc()
        } else {
          handler.postDelayed({ if (uploadActive) sendUploadGroup() }, 30)
        }
      }
      0x83 -> {
        if (!uploadActive) return
        if (status != 0) { failUpload("El reloj rechazo la verificacion final de la esfera (codigo $status)."); return }
        cancelOtaTimeout()
        uploadSuccess = true
        uploadActive = false
        uploadDone = true
        uploadProgress = 100
        uploadPhase = "Activada en tu reloj"
        uploadError = null
        Log.i(TAG, "ota finish ok code=$uploadCode size=${uploadData?.size ?: 0} crc=${String.format(Locale.US, "%02X", uploadFileCrc)}")
      }
    }
  }

  private fun sendUploadGroup() {
    val data = uploadData ?: return
    val g = gatt ?: return
    val ow = otaWrite ?: return
    if (g !== gatt) return
    val count = Math.min(uploadGroupSize, uploadPacketsTotal - uploadPacketsDone)
    uploadGroupCrc = 0
    var sent = 0
    for (i in 0 until count) {
      val len = Math.min(uploadChunkSize, data.size - uploadOffset)
      if (len <= 0) break
      val chunk = data.copyOfRange(uploadOffset, uploadOffset + len)
      uploadOffset += len
      uploadBytesSent += len
      uploadGroupCrc = crc8(chunk, uploadGroupCrc)
      uploadFileCrc = crc8(chunk, uploadFileCrc)
      sent++
      val frame = ByteArray(len + 1)
      frame[0] = 0xD6.toByte()
      System.arraycopy(chunk, 0, frame, 1, len)
      enqueueWrite(WriteOp(ow, frame, "D6", false), false)
    }
    uploadPacketsDone += sent
    uploadProgress = if (uploadPacketsTotal > 0) Math.min(99, (uploadPacketsDone * 100) / uploadPacketsTotal) else 0
    uploadPhase = "Enviando esfera al reloj"
    enqueueWrite(WriteOp(ow, buildD5(5, 1, 2, byteArrayOf(uploadGroupCrc.toByte())), "D5 GROUP_CRC", false), false)
    val timeoutMs = Math.max(20000L, (if (uploadTimeoutUnits > 0) uploadTimeoutUnits else 4) * 5000L)
    scheduleOtaTimeout(timeoutMs, "El reloj no confirmo un grupo de la esfera (tiempo agotado).")
    Log.i(TAG, "group queued packets=${uploadPacketsDone}/${uploadPacketsTotal} bytes=${uploadBytesSent}/${data.size}")
  }

  private fun sendUploadFileCrc() {
    val ow = otaWrite ?: return
    uploadGroupsDone = uploadGroupsTotal
    uploadProgress = 99
    uploadPhase = "Verificando esfera"
    enqueueWrite(WriteOp(ow, buildD5(5, 1, 3, byteArrayOf(uploadFileCrc.toByte())), "D5 FILE_CRC", false), false)
    scheduleOtaTimeout(20000, "El reloj no confirmo la verificacion final de la esfera.")
  }

  private fun buildD5(main: Int, second: Int, type: Int, payload: ByteArray): ByteArray {
    val f = ByteArray(9 + payload.size)
    f[0] = 0xD5.toByte()
    f[1] = main.toByte()
    f[2] = second.toByte()
    f[3] = type.toByte()
    f[4] = 0
    f[5] = 0
    f[6] = ((payload.size shr 8) and 0xFF).toByte()
    f[7] = (payload.size and 0xFF).toByte()
    System.arraycopy(payload, 0, f, 8, payload.size)
    var sum = 0
    for (i in 0 until f.size - 1) sum += f[i].toInt() and 0xFF
    f[f.size - 1] = (sum and 0xFF).toByte()
    return f
  }

  private fun crc8(data: ByteArray, initial: Int): Int {
    var c = initial and 0xFF
    for (byte in data) {
      c = c xor (byte.toInt() and 0xFF)
      for (b in 0 until 8) {
        c = if ((c and 0x80) != 0) ((c shl 1) xor 0x31) and 0xFF else (c shl 1) and 0xFF
      }
    }
    return c and 0xFF
  }

  private fun hexRange(b: ByteArray, off: Int, len: Int): String {
    val sb = StringBuilder(len * 2)
    for (i in 0 until len) sb.append(String.format(Locale.US, "%02x", b[off + i].toInt() and 0xFF))
    return sb.toString()
  }

  // Cierra la app solo cuando el usuario confirma la salida en el diálogo de la UI.
  @Command
  fun bleExitApp(invoke: Invoke) {
    handler.post {
      val ok = JSObject()
      ok.put("ok", true)
      invoke.resolve(ok)
      host.finish()
    }
  }
}
