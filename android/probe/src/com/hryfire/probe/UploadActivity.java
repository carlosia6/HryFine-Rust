package com.hryfire.probe;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.WindowManager;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Sonda de subida de esfera (watchface) por el canal OTA FF00 de relojes HryFine.
 *
 * Reconstruye el flujo OTAUtils/OTANotifyWriteUtils de HryFine 3.8.26:
 *  - FF02 escribe tramas D6 (1 byte 0xD6 + trozo del archivo) y D5 (control/CRC)
 *  - FF01 notifica respuestas D5 con tipo 0x81 (inicio), 0x82 (grupo), 0x83 (fin)
 *  - el archivo se envÃ­a en grupos; tras cada grupo se manda su CRC-8 (poly 0x31)
 *  - al final se manda el CRC-8 del archivo completo
 *
 * Solo se usa bajo peticiÃ³n explÃ­cita con una esfera gratuita descargada de la tienda.
 * Antes de subir guarda el cÃ³digo de la esfera activa y lo muestra para poder restaurarla.
 */
public class UploadActivity extends Activity {
    static final String TAG = "HryUpload";
    static final int REQ_PERMS = 43;
    static final int SCAN_MS = 8000;
    static final int CMD_TIMEOUT_MS = 7000;
    static final int START_ACK_TIMEOUT_MS = 12000;
    static final int GROUP_ACK_TIMEOUT_MS = 20000;
    static final int FINISH_ACK_TIMEOUT_MS = 20000;
    static final int OVERALL_TIMEOUT_MS = 180000;

    static final String SVC_MAIN = "6e400001-b5a3-f393-e0a9-e50e24dcca9f";
    static final String CHR_WRITE_MAIN = "6e400002-b5a3-f393-e0a9-e50e24dcca9f";
    static final String CHR_NOTIFY_MAIN = "6e400003-b5a3-f393-e0a9-e50e24dcca9f";
    static final String SVC_OTA = "0000ff00-0000-1000-8000-00805f9b34fb";
    static final String CHR_OTA_NOTIFY = "0000ff01-0000-1000-8000-00805f9b34fb";
    static final String CHR_OTA_WRITE = "0000ff02-0000-1000-8000-00805f9b34fb";
    static final String UUID_CCCD = "00002902-0000-1000-8000-00805f9b34fb";

    static final int STAGE_IDLE = 0;
    static final int STAGE_READ_INITIAL = 1;
    static final int STAGE_WAIT_START_ACK = 2;
    static final int STAGE_WAIT_GROUP_ACK = 3;
    static final int STAGE_WAIT_FINISH_ACK = 4;
    static final int STAGE_READ_AFTER_UPLOAD = 5;
    static final int STAGE_SELECT = 6;
    static final int STAGE_READ_FINAL = 7;

    final Handler handler = new Handler(Looper.getMainLooper());
    TextView ui;
    final StringBuilder uiBuf = new StringBuilder();

    BluetoothManager btManager;
    BluetoothAdapter adapter;
    BluetoothLeScanner scanner;
    boolean scanning = false;
    final Map<String, ScanResult> seen = new LinkedHashMap<String, ScanResult>();
    final Map<String, String> names = new LinkedHashMap<String, String>();

    BluetoothDevice targetDevice;
    BluetoothGatt gatt;
    BluetoothGattCharacteristic mainWriteChar, mainNotifyChar, otaWriteChar, otaNotifyChar;
    boolean finished = false;
    boolean connectedAndReady = false;
    boolean channelsStarted = false;
    int negotiatedMtu = 23;
    boolean mtuCallbackSeen = false;

    final FrameAccumulator nusAccumulator = new FrameAccumulator();
    final ByteArrayOutputStream otaNotifyBuf = new ByteArrayOutputStream();
    final ByteArrayOutputStream otaWriteLog = new ByteArrayOutputStream();

    // Cola GATT Ãºnica (NUS y FF02 comparten el mismo GATT)
    static class WriteItem {
        BluetoothGattCharacteristic chr;
        byte[] data;
        String label;
        boolean isAck;
    }
    final ArrayDeque<WriteItem> writeQueue = new ArrayDeque<WriteItem>();
    WriteItem activeWrite = null;
    final Runnable writeTimeout = new Runnable() {
        @Override public void run() {
            if (activeWrite == null) return;
            log("WRITE_CALLBACK_TIMEOUT " + activeWrite.label + " -> continÃºo");
            activeWrite = null;
            writeNext();
        }
    };

    // Notificaciones: NUS + FF01 (secuencial)
    final List<BluetoothGattCharacteristic> notifyQueue = new ArrayList<BluetoothGattCharacteristic>();
    int notifyIndex = 0;
    final Runnable notifyTimeout = new Runnable() {
        @Override public void run() {
            log("DESCRIPTOR_TIMEOUT Ã­ndice=" + notifyIndex + " -> continÃºo");
            notifyIndex++;
            enableNextNotification();
        }
    };

    // Estado de la esfera
    String code = "00000101000001BD";
    boolean doSelect = true;
    byte[] fileData;
    String activeCode = null;
    final List<String> installed = new ArrayList<String>();
    String selectionReply = null;

    // Estado OTA
    int stage = STAGE_IDLE;
    int chunkSize = 181;
    int groupPacNum = 12;
    int timeoutUnits = 2;
    int totalPackets = 0;
    int totalGroups = 0;
    int packetIndex = 0;
    int groupIndex = 0;
    int groupSize = 0;
    int groupCrc = 0;
    int fileCrc = 0;
    int fileOffset = 0;
    int bytesSent = 0;
    long lastProgressLog = 0;
    final Runnable cmdTimeout = new Runnable() {
        @Override public void run() {
            log("CMD_TIMEOUT stage=" + stage);
            if (stage == STAGE_READ_INITIAL) fail("timeout leyendo esferas antes de subir");
            else if (stage == STAGE_READ_AFTER_UPLOAD) { log("FACES_AFTER_TIMEOUT (la subida ya terminÃ³)"); finishProbe(); }
            else if (stage == STAGE_READ_FINAL) { log("FACES_FINAL_TIMEOUT"); finishProbe(); }
            else if (stage == STAGE_WAIT_START_ACK) fail("timeout esperando 0x81 (inicio OTA)");
            else if (stage == STAGE_WAIT_GROUP_ACK) fail("timeout esperando 0x82 (ACK de grupo)");
            else if (stage == STAGE_WAIT_FINISH_ACK) fail("timeout esperando 0x83 (fin OTA)");
        }
    };
    final Runnable overallTimeout = new Runnable() {
        @Override public void run() {
            if (!finished) fail("timeout global");
        }
    };

    // ------------------------------------------------------------------ UI/log
    void log(final String msg) {
        Log.i(TAG, msg);
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (ui == null) return;
                uiBuf.append(msg).append('\n');
                if (uiBuf.length() > 16000) uiBuf.delete(0, uiBuf.length() - 12000);
                ui.setText(uiBuf);
            }
        });
    }

    static String hex(byte[] b) {
        if (b == null) return "(null)";
        StringBuilder sb = new StringBuilder(b.length * 3);
        for (int i = 0; i < b.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format(Locale.US, "%02X", b[i] & 0xFF));
        }
        return sb.toString();
    }

    static String hexShort(byte[] b, int max) {
        if (b == null) return "(null)";
        if (b.length <= max) return hex(b);
        return hex(Arrays.copyOfRange(b, 0, max)) + " ... (" + b.length + " bytes)";
    }

    static String uuidShort(String u) { return u == null ? "(null)" : u.toLowerCase(Locale.US); }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ScrollView sv = new ScrollView(this);
        ui = new TextView(this);
        ui.setTextSize(11);
        ui.setPadding(24, 24, 24, 24);
        sv.addView(ui);
        setContentView(sv);
        log("HryUpload iniciado");
        ensurePermissions();
    }

    @Override protected void onDestroy() {
        try {
            handler.removeCallbacksAndMessages(null);
            if (scanning && scanner != null) scanner.stopScan(scanCallback);
        } catch (Exception ignored) {}
        try { if (gatt != null) { gatt.disconnect(); gatt.close(); } } catch (Exception ignored) {}
        super.onDestroy();
    }

    void ensurePermissions() {
        List<String> need = new ArrayList<String>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED)
                need.add(Manifest.permission.BLUETOOTH_SCAN);
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                need.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                need.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (!need.isEmpty()) {
            log("Solicitando permisos: " + need);
            requestPermissions(need.toArray(new String[0]), REQ_PERMS);
            return;
        }
        startFlow();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_PERMS) {
            boolean ok = true;
            for (int i = 0; i < permissions.length; i++) {
                boolean g = i < grantResults.length && grantResults[i] == PackageManager.PERMISSION_GRANTED;
                log("PERM " + permissions[i] + "=" + (g ? "granted" : "denied"));
                ok = ok && g;
            }
            if (ok) startFlow();
            else fail("permisos denegados");
        }
    }

    // ------------------------------------------------------------------- flow
    void startFlow() {
        if (btManager != null) return;
        handler.postDelayed(overallTimeout, OVERALL_TIMEOUT_MS);
        String c = getIntent() != null ? getIntent().getStringExtra("code") : null;
        if (c != null && c.matches("[0-9a-fA-F]{16}")) code = c.toLowerCase(Locale.US);
        if (getIntent() != null) doSelect = getIntent().getBooleanExtra("select", true);
        log("CODE=" + code + " select=" + doSelect);
        try {
            InputStream is = getAssets().open("dial.bin");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] tmp = new byte[8192];
            int n;
            while ((n = is.read(tmp)) > 0) bo.write(tmp, 0, n);
            is.close();
            fileData = bo.toByteArray();
            log("DIAL_FILE bytes=" + fileData.length + " head=[" + hexShort(Arrays.copyOfRange(fileData, 0, Math.min(16, fileData.length)), 16) + "]");
        } catch (Exception e) {
            fail("no se pudo leer assets/dial.bin: " + e);
            return;
        }
        String forced = getIntent() != null ? getIntent().getStringExtra("address") : null;
        btManager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = btManager != null ? btManager.getAdapter() : null;
        if (adapter == null) { fail("sin BluetoothAdapter"); return; }
        if (!adapter.isEnabled()) { fail("Bluetooth apagado"); return; }
        if (forced != null && forced.length() > 0) {
            log("Usando direcciÃ³n forzada: " + forced);
            try { connectDevice(adapter.getRemoteDevice(forced)); }
            catch (Exception e) { fail("direcciÃ³n forzada invÃ¡lida: " + e); }
        } else {
            startScan();
        }
    }

    final ScanCallback scanCallback = new ScanCallback() {
        @Override public void onScanResult(int callbackType, ScanResult result) {
            handleScanResult(result);
        }
        @Override public void onBatchScanResults(List<ScanResult> results) {
            for (ScanResult r : results) handleScanResult(r);
        }
        @Override public void onScanFailed(int errorCode) {
            scanning = false;
            log("SCAN_FAILED code=" + errorCode);
        }
    };

    void handleScanResult(ScanResult result) {
        if (result == null || result.getDevice() == null) return;
        String addr = result.getDevice().getAddress();
        if (addr == null) return;
        ScanResult prev = seen.get(addr);
        if (prev == null || result.getRssi() > prev.getRssi()) seen.put(addr, result);
        String name = null;
        try { name = result.getDevice().getName(); } catch (Exception ignored) {}
        if (name == null && result.getScanRecord() != null) name = result.getScanRecord().getDeviceName();
        if (name == null) name = "";
        String oldName = names.get(addr);
        if (oldName == null || (oldName.length() == 0 && name.length() > 0)) names.put(addr, name);
    }

    void startScan() {
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) { fail("BluetoothLeScanner null"); return; }
        seen.clear(); names.clear();
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setReportDelay(0)
                .build();
        log("SCAN_START");
        try {
            scanner.startScan(null, settings, scanCallback);
            scanning = true;
        } catch (Exception e) { fail("startScan: " + e); return; }
        handler.postDelayed(new Runnable() {
            @Override public void run() { if (scanning) finishScan(); }
        }, SCAN_MS);
    }

    int scoreCandidate(ScanResult r, String name) {
        int score = 0;
        String n = name == null ? "" : name.toLowerCase(Locale.US);
        if (n.contains("smartwatch")) score += 100;
        if (n.contains("hry") || n.contains("laxas")) score += 90;
        if (n.contains("watch")) score += 60;
        if (n.contains("band")) score += 40;
        String addr = r.getDevice().getAddress().toUpperCase(Locale.US);
        if (addr.endsWith(":D9:F7")) score += 55;
        return score;
    }

    void finishScan() {
        if (scanning) {
            try { scanner.stopScan(scanCallback); } catch (Exception ignored) {}
            scanning = false;
        }
        String bestAddr = null; int bestScore = 0; int bestRssi = -999;
        for (ScanResult r : seen.values()) {
            String addr = r.getDevice().getAddress();
            String name = names.get(addr); if (name == null) name = "";
            int sc = scoreCandidate(r, name);
            log("SEEN " + addr + " name=\"" + name + "\" rssi=" + r.getRssi() + " score=" + sc);
            if (sc > bestScore || (sc == bestScore && sc > 0 && r.getRssi() > bestRssi)) {
                bestScore = sc; bestAddr = addr; bestRssi = r.getRssi();
            }
        }
        if (bestAddr != null && bestScore > 0) {
            log("CANDIDATO " + bestAddr + " name=\"" + names.get(bestAddr) + "\" score=" + bestScore);
            connectDevice(adapter.getRemoteDevice(bestAddr));
        } else {
            fail("sin candidato; usa --es address <MAC>");
        }
    }

    // -------------------------------------------------------------- connection
    void connectDevice(BluetoothDevice d) {
        targetDevice = d;
        String name; try { name = d.getName(); } catch (Exception e) { name = null; }
        log("CONNECT addr=" + d.getAddress() + " name=\"" + name + "\"");
        try {
            gatt = d.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
        } catch (Exception e) { fail("connectGatt: " + e); return; }
        if (gatt == null) { fail("connectGatt null"); return; }
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (!connectedAndReady && !finished) fail("timeout conectando GATT");
            }
        }, 15000);
    }

    static String stateName(int state) {
        switch (state) {
            case BluetoothProfile.STATE_DISCONNECTED: return "DISCONNECTED";
            case BluetoothProfile.STATE_CONNECTING: return "CONNECTING";
            case BluetoothProfile.STATE_CONNECTED: return "CONNECTED";
            case BluetoothProfile.STATE_DISCONNECTING: return "DISCONNECTING";
            default: return "STATE_" + state;
        }
    }

    final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            log("GATT_STATE new=" + stateName(newState) + " status=" + status);
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                try { log("DISCOVER_SERVICES -> " + g.discoverServices()); }
                catch (Exception e) { fail("discoverServices: " + e); }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                if (!finished) {
                    log("GATT_DISCONNECTED inesperado status=" + status);
                    fail("GATT desconectado");
                }
            }
        }

        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            log("SERVICES_DISCOVERED status=" + status);
            if (status != BluetoothGatt.GATT_SUCCESS) { fail("servicios status=" + status); return; }
            dumpServices(g);
            resolveChannels(g, 0);
        }

        @Override public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            log("MTU_CHANGED mtu=" + mtu + " status=" + status);
            if (status == BluetoothGatt.GATT_SUCCESS) negotiatedMtu = mtu;
            mtuCallbackSeen = true;
        }

        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor descriptor, int status) {
            log("DESCRIPTOR_WRITE " + uuidShort(descriptor.getUuid().toString()) + " status=" + status);
            handler.removeCallbacks(notifyTimeout);
            notifyIndex++;
            if (notifyIndex == 1) {
                log("ESPERA 2000 ms antes de activar notificaciones OTA (como OTAUtils.startOTA)");
                handler.postDelayed(new Runnable() {
                    @Override public void run() { enableNextNotification(); }
                }, 2000);
            } else {
                enableNextNotification();
            }
        }

        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            WriteItem it = activeWrite;
            activeWrite = null;
            handler.removeCallbacks(writeTimeout);
            if (it != null && !it.isAck) {
                String u = uuidShort(c != null ? c.getUuid().toString() : "(null)");
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    log("WRITE_ERROR " + it.label + " uuid=" + u + " status=" + status);
                }
            } else if (status != BluetoothGatt.GATT_SUCCESS) {
                log("ACK_WRITE_ERROR status=" + status);
            }
            writeNext();
        }

        @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            log("READ_DONE " + (c != null ? uuidShort(c.getUuid().toString()) : "?") + " status=" + status);
        }
        @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value, int status) {
            log("READ_DONE " + (c != null ? uuidShort(c.getUuid().toString()) : "?") + " status=" + status);
        }

        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            handleNotification(c, c != null ? c.getValue() : null);
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            handleNotification(c, value);
        }
    };

    void dumpServices(BluetoothGatt g) {
        try {
            List<BluetoothGattService> services = g.getServices();
            log("GATT_TABLE servicios=" + (services == null ? 0 : services.size()));
            if (services == null) return;
            for (BluetoothGattService s : services) {
                StringBuilder sb = new StringBuilder();
                sb.append("SERVICE ").append(uuidShort(s.getUuid().toString())).append(" chars=");
                for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                    sb.append(uuidShort(c.getUuid().toString())).append("(0x")
                            .append(String.format(Locale.US, "%02X", c.getProperties())).append(") ");
                }
                log(sb.toString());
            }
        } catch (Exception e) { log("ERROR dumpServices: " + e); }
    }

    void resolveChannels(final BluetoothGatt g, final int attempt) {
        if (finished || channelsStarted) return;
        mainWriteChar = findChar(g, SVC_MAIN, CHR_WRITE_MAIN);
        mainNotifyChar = findChar(g, SVC_MAIN, CHR_NOTIFY_MAIN);
        otaWriteChar = findChar(g, SVC_OTA, CHR_OTA_WRITE);
        otaNotifyChar = findChar(g, SVC_OTA, CHR_OTA_NOTIFY);
        if (mainWriteChar == null || mainNotifyChar == null || otaWriteChar == null || otaNotifyChar == null) {
            if (attempt < 8) {
                log("CANALES_AUN_NO_DISPONIBLES intento=" + attempt + " -> reintento en 250 ms");
                handler.postDelayed(new Runnable() {
                    @Override public void run() { resolveChannels(g, attempt + 1); }
                }, 250);
            } else {
                fail("faltan canales NUS/OTA (mainW=" + (mainWriteChar != null) + " mainN=" + (mainNotifyChar != null)
                        + " otaW=" + (otaWriteChar != null) + " otaN=" + (otaNotifyChar != null) + ")");
            }
            return;
        }
        channelsStarted = true;
        connectedAndReady = true;
        log("CANAL NUS write=" + uuidShort(mainWriteChar.getUuid().toString())
                + " notify=" + uuidShort(mainNotifyChar.getUuid().toString()));
        log("CANAL OTA write=" + uuidShort(otaWriteChar.getUuid().toString())
                + " notify=" + uuidShort(otaNotifyChar.getUuid().toString()));
        try {
            boolean r = g.requestMtu(185);
            log("REQUEST_MTU 185 -> " + r);
        } catch (Exception e) { log("ERROR requestMtu: " + e); }
        notifyQueue.clear();
        notifyQueue.add(mainNotifyChar);
        notifyQueue.add(otaNotifyChar);
        notifyIndex = 0;
        enableNextNotification();
    }

    BluetoothGattCharacteristic findChar(BluetoothGatt g, String serviceUuid, String charUuid) {
        if (g == null) return null;
        for (BluetoothGattService s : g.getServices()) {
            if (!uuidShort(s.getUuid().toString()).equals(serviceUuid)) continue;
            for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                if (uuidShort(c.getUuid().toString()).equals(charUuid)) return c;
            }
        }
        return null;
    }

    void enableNextNotification() {
        handler.removeCallbacks(notifyTimeout);
        if (finished) return;
        if (notifyIndex >= notifyQueue.size()) {
            log("NOTIFICACIONES_LISTAS mtu=" + negotiatedMtu);
            handler.postDelayed(new Runnable() {
                @Override public void run() {
                    if (!finished && stage == STAGE_IDLE) beginInitialRead();
                }
            }, mtuCallbackSeen ? 250 : 1200);
            return;
        }
        BluetoothGattCharacteristic c = notifyQueue.get(notifyIndex);
        try {
            boolean ok = gatt.setCharacteristicNotification(c, true);
            log("SET_NOTIFICATION " + uuidShort(c.getUuid().toString()) + " -> " + ok);
            BluetoothGattDescriptor cccd = c.getDescriptor(UUID.fromString(UUID_CCCD));
            if (cccd == null) { log("SIN_CCCD " + uuidShort(c.getUuid().toString())); notifyIndex++; enableNextNotification(); return; }
            cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            boolean w = gatt.writeDescriptor(cccd);
            log("WRITE_CCCD " + uuidShort(c.getUuid().toString()) + " -> " + w);
            if (!w) { notifyIndex++; enableNextNotification(); }
            else handler.postDelayed(notifyTimeout, 3000);
        } catch (Exception e) {
            log("ERROR enableNextNotification: " + e);
            notifyIndex++;
            enableNextNotification();
        }
    }

    // --------------------------------------------------------------- GATT write queue
    void enqueueWrite(BluetoothGattCharacteristic chr, byte[] data, String label, boolean ack) {
        if (chr == null || data == null) return;
        WriteItem it = new WriteItem();
        it.chr = chr; it.data = data; it.label = label; it.isAck = ack;
        writeQueue.add(it);
        if (activeWrite == null) writeNext();
    }

    void enqueueAck(byte[] data) {
        // Los ACK de tramas DF del reloj tienen prioridad.
        if (mainWriteChar == null) return;
        WriteItem it = new WriteItem();
        it.chr = mainWriteChar; it.data = data; it.label = "ACK"; it.isAck = true;
        writeQueue.addFirst(it);
        if (activeWrite == null) writeNext();
    }

    void writeNext() {
        handler.removeCallbacks(writeTimeout);
        if (activeWrite != null) return;
        if (gatt == null || finished) return;
        WriteItem it = writeQueue.poll();
        if (it == null) return;
        activeWrite = it;
        boolean ok = false;
        try {
            it.chr.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
            it.chr.setValue(it.data);
            ok = gatt.writeCharacteristic(it.chr);
        } catch (Exception e) {
            log("ERROR writeCharacteristic " + it.label + ": " + e);
        }
        if (!ok) {
            log("WRITE_START_FAIL " + it.label + " len=" + it.data.length);
            activeWrite = null;
            handler.postDelayed(new Runnable() {
                @Override public void run() { writeNext(); }
            }, 60);
        } else {
            handler.postDelayed(writeTimeout, 1500);
        }
    }

    // --------------------------------------------------------------- notifications
    void handleNotification(BluetoothGattCharacteristic c, byte[] value) {
        if (value == null) return;
        String u = c != null ? uuidShort(c.getUuid().toString()) : "(null)";
        if (u.equals(CHR_OTA_NOTIFY)) {
            log("OTA_RX len=" + value.length + " raw=[" + hexShort(value, 40) + "]");
            handleOtaNotify(value);
            return;
        }
        if (!u.equals(CHR_NOTIFY_MAIN)) return;
        List<Packet> packets;
        synchronized (nusAccumulator) { packets = nusAccumulator.push(value); }
        for (Packet p : packets) {
            if (p.isData) {
                log("DF cat=0x" + String.format(Locale.US, "%02X", p.cat)
                        + " sub=0x" + String.format(Locale.US, "%02X", p.sub)
                        + " payload=[" + hexShort(p.payload, 64) + "] len=" + p.payload.length);
                enqueueAck(buildAck(p.cat, p.sub));
                handleData(p.cat, p.sub, p.payload);
            } else {
                log("ACK_RX cat=0x" + String.format(Locale.US, "%02X", p.cat)
                        + " sub=0x" + String.format(Locale.US, "%02X", p.sub)
                        + " aux=" + p.aux + " status=" + p.status);
                if (stage == STAGE_SELECT && p.cat == 0x0F && p.sub == 0x03) {
                    selectionReply = "ACK status=" + p.status;
                }
            }
        }
    }

    void handleData(int cat, int sub, byte[] payload) {
        if (cat == 0x0F && sub == 0x09) {
            handler.removeCallbacks(cmdTimeout);
            parseWatchFaces(payload);
            if (stage == STAGE_READ_INITIAL) {
                handler.postDelayed(new Runnable() {
                    @Override public void run() { if (!finished) startUpload(); }
                }, 500);
            } else if (stage == STAGE_READ_AFTER_UPLOAD) {
                if (doSelect && !code.equalsIgnoreCase(activeCode)) {
                    log("SELECCIÃ“N_AUTOMÃTICA_NO_DETECTADA; activo=" + activeCode + " nuevo=" + code);
                }
                if (doSelect) {
                    stage = STAGE_SELECT;
                    selectionReply = null;
                    log("SELECT_FACE code=" + code);
                    byte[] payloadCode = hexToBytes(code);
                    enqueueWrite(mainWriteChar, buildFrame(0x0F, 0x03, payloadCode), "SELECT 0F/03", false);
                    handler.postDelayed(cmdTimeout, CMD_TIMEOUT_MS);
                    handler.postDelayed(new Runnable() {
                        @Override public void run() {
                            if (stage != STAGE_SELECT) return;
                            handler.removeCallbacks(cmdTimeout);
                            log("SELECT_REPLY=" + (selectionReply != null ? selectionReply : "(sin ACK directo)"));
                            stage = STAGE_READ_FINAL;
                            log("READ_FACES_FINAL 0F/01");
                            enqueueWrite(mainWriteChar, buildFrame(0x0F, 0x01, new byte[0]), "FACES 0F/01 final", false);
                            handler.postDelayed(cmdTimeout, CMD_TIMEOUT_MS);
                        }
                    }, 1500);
                } else {
                    finishProbe();
                }
            } else if (stage == STAGE_READ_FINAL) {
                log("UPLOAD_RESULT code=" + code + " active=" + activeCode + " installed=" + installed);
                finishProbe();
            }
        } else if (stage == STAGE_SELECT) {
            log("SELECT_DATA_RX cat=0x" + String.format(Locale.US, "%02X", cat)
                    + " sub=0x" + String.format(Locale.US, "%02X", sub) + " payload=[" + hexShort(payload, 32) + "]");
        }
    }

    void beginInitialRead() {
        stage = STAGE_READ_INITIAL;
        log("READ_FACES_INITIAL 0F/01");
        enqueueWrite(mainWriteChar, buildFrame(0x0F, 0x01, new byte[0]), "FACES 0F/01 inicial", false);
        handler.postDelayed(cmdTimeout, CMD_TIMEOUT_MS);
    }

    void parseWatchFaces(byte[] p) {
        installed.clear();
        if (p.length == 0) { log("FACES_ERROR vacÃ­o"); return; }
        int count = p[0] & 0xFF;
        int codeLen = 8;
        int codesStart = 1 + codeLen;
        int needed = codesStart + count * codeLen;
        if (p.length < needed) { log("FACES_ERROR truncado needed=" + needed + " len=" + p.length); return; }
        activeCode = hexRange(p, 1, codeLen);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) {
            String s = hexRange(p, codesStart + i * codeLen, codeLen);
            installed.add(s);
            if (i > 0) sb.append(',');
            sb.append(s);
        }
        log("FACES count=" + count + " active=" + activeCode + " codes=[" + sb + "]");
    }

    // ------------------------------------------------------------------ OTA upload
    void startUpload() {
        stage = STAGE_WAIT_START_ACK;
        chunkSize = 181; totalPackets = 0; totalGroups = 0; packetIndex = 0; groupIndex = 0;
        fileCrc = 0; fileOffset = 0; bytesSent = 0;
        int arg = Math.max(20, Math.min(negotiatedMtu, 185) - 3);
        byte[] payload = new byte[6];
        payload[0] = (byte) ((arg >> 8) & 0xFF);
        payload[1] = (byte) (arg & 0xFF);
        payload[2] = (byte) ((fileData.length >> 24) & 0xFF);
        payload[3] = (byte) ((fileData.length >> 16) & 0xFF);
        payload[4] = (byte) ((fileData.length >> 8) & 0xFF);
        payload[5] = (byte) (fileData.length & 0xFF);
        byte[] start = buildD5(5, 1, 1, payload);
        log("OTA_START main=5 second=1 mtuNegociado=" + negotiatedMtu + " arg=" + arg + " size=" + fileData.length + " frame=[" + hex(start) + "]");
        enqueueWrite(otaWriteChar, start, "OTA START", false);
        handler.postDelayed(cmdTimeout, START_ACK_TIMEOUT_MS);
    }

    void handleOtaNotify(byte[] chunk) {
        otaNotifyBuf.write(chunk, 0, chunk.length);
        byte[] b = otaNotifyBuf.toByteArray();
        int pos = 0;
        while (true) {
            while (pos < b.length && (b[pos] & 0xFF) != 0xD5) pos++;
            if (b.length - pos < 8) break;
            int payloadLen = ((b[pos + 6] & 0xFF) << 8) | (b[pos + 7] & 0xFF);
            int total = payloadLen + 9;
            if (b.length - pos < total) break;
            byte[] frame = Arrays.copyOfRange(b, pos, pos + total);
            pos += total;
            handleD5Frame(frame);
        }
        byte[] rem = Arrays.copyOfRange(b, pos, b.length);
        otaNotifyBuf.reset();
        otaNotifyBuf.write(rem, 0, rem.length);
    }

    void handleD5Frame(byte[] f) {
        int type = f[3] & 0xFF;
        int main = f[1] & 0xFF;
        int second = f[2] & 0xFF;
        int status = f[5] & 0xFF;
        int payloadLen = Math.max(0, f.length - 9);
        byte[] payload = Arrays.copyOfRange(f, 8, 8 + payloadLen);
        int sum = 0;
        for (int i = 0; i < f.length - 1; i++) sum += f[i] & 0xFF;
        boolean ckOk = (sum & 0xFF) == (f[f.length - 1] & 0xFF);
        log("D5_RX main=" + main + " second=" + second + " type=0x" + String.format(Locale.US, "%02X", type)
                + " status=" + status + " payloadLen=" + payloadLen + " payload=[" + hexShort(payload, 48) + "] ck=" + (ckOk ? "ok" : "MAL"));
        if (main != 5 || second != 1) { log("D5_IGNORADO (no es main=5 second=1)"); return; }
        if (type == 0x81) {
            if (stage != STAGE_WAIT_START_ACK) { log("D5_81_IGNORADO stage=" + stage); return; }
            if (payload.length < 6) {
                log("D5_81_CORTO status=" + status + " payload=[" + hex(payload) + "] (espero más notificaciones 2 s antes de fallar)");
                handler.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (!finished && stage == STAGE_WAIT_START_ACK) fail("ACK inicio D5 0x81 demasiado corto payloadLen=" + payload.length);
                    }
                }, 2500);
                return;
            }
            int deviceMtu = ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF);
            int sendInterval = ((payload[2] & 0xFF) << 8) | (payload[3] & 0xFF);
            groupPacNum = payload[4] & 0xFF;
            timeoutUnits = payload[5] & 0xFF;
            int gattMax = negotiatedMtu >= 23 ? negotiatedMtu - 3 : 20;
            int frameMax = Math.min(deviceMtu, gattMax);
            if (frameMax < 2) frameMax = 2;
            chunkSize = frameMax - 1;
            totalPackets = (fileData.length + chunkSize - 1) / chunkSize;
            if (groupPacNum <= 0) { fail("groupPacNum invÃ¡lido=" + groupPacNum); return; }
            totalGroups = (totalPackets + groupPacNum - 1) / groupPacNum;
            log("OTA_START_ACK deviceMtu=" + deviceMtu + " sendInterval=" + sendInterval + " groupPacNum=" + groupPacNum
                    + " timeoutUnits=" + timeoutUnits + " gattMax=" + gattMax + " frameMax=" + frameMax
                    + " chunk=" + chunkSize + " packets=" + totalPackets + " groups=" + totalGroups);
            handler.removeCallbacks(cmdTimeout);
            handler.postDelayed(new Runnable() {
                @Override public void run() { if (!finished) sendNextGroup(); }
            }, 200);
        } else if (type == 0x82) {
            if (stage != STAGE_WAIT_GROUP_ACK) { log("D5_82_IGNORADO stage=" + stage); return; }
            if (status != 0) { fail("grupo rechazado status=" + status + " grupo=" + groupIndex); return; }
            handler.removeCallbacks(cmdTimeout);
            log("OTA_GROUP_ACK grupo=" + groupIndex + "/" + totalGroups + " bytes=" + bytesSent + "/" + fileData.length);
            if (packetIndex >= totalPackets) {
                sendFileCrc();
            } else {
                handler.postDelayed(new Runnable() {
                    @Override public void run() { if (!finished) sendNextGroup(); }
                }, 30);
            }
        } else if (type == 0x83) {
            if (stage != STAGE_WAIT_FINISH_ACK) { log("D5_83_IGNORADO stage=" + stage); return; }
            handler.removeCallbacks(cmdTimeout);
            if (status != 0) { fail("CRC final rechazado status=" + status); return; }
            log("OTA_FINISH_OK tamaÃ±o=" + fileData.length + " crcArchivo=" + String.format(Locale.US, "%02X", fileCrc));
            stage = STAGE_READ_AFTER_UPLOAD;
            handler.postDelayed(new Runnable() {
                @Override public void run() {
                    if (finished) return;
                    log("READ_FACES_AFTER_UPLOAD 0F/01");
                    enqueueWrite(mainWriteChar, buildFrame(0x0F, 0x01, new byte[0]), "FACES 0F/01 post", false);
                    handler.postDelayed(cmdTimeout, CMD_TIMEOUT_MS);
                }
            }, 1800);
        } else {
            log("D5_TIPO_DESCONOCIDO 0x" + String.format(Locale.US, "%02X", type));
        }
    }

    void sendNextGroup() {
        if (stage != STAGE_WAIT_START_ACK && stage != STAGE_WAIT_GROUP_ACK) {
            // primera llamada viene de WAIT_START_ACK
        }
        stage = STAGE_WAIT_GROUP_ACK;
        groupIndex++;
        groupSize = Math.min(groupPacNum, totalPackets - packetIndex);
        groupCrc = 0;
        final int currentGroup = groupIndex;
        for (int i = 0; i < groupSize; i++) {
            int len = Math.min(chunkSize, fileData.length - fileOffset);
            byte[] chunk = Arrays.copyOfRange(fileData, fileOffset, fileOffset + len);
            fileOffset += len;
            bytesSent += len;
            groupCrc = crc8(chunk, groupCrc);
            fileCrc = crc8(chunk, fileCrc);
            byte[] frame = new byte[len + 1];
            frame[0] = (byte) 0xD6;
            System.arraycopy(chunk, 0, frame, 1, len);
            enqueueWrite(otaWriteChar, frame, "D6 g" + currentGroup + "/p" + (packetIndex + i + 1), false);
        }
        packetIndex += groupSize;
        byte[] crcFrame = buildD5(5, 1, 2, new byte[] { (byte) groupCrc });
        enqueueWrite(otaWriteChar, crcFrame, "D5 GRUPO_CRC g" + currentGroup, false);
        long now = System.currentTimeMillis();
        if (currentGroup == 1 || currentGroup == totalGroups || now - lastProgressLog > 2000) {
            lastProgressLog = now;
            log("OTA_GRUPO_ENVIADO " + currentGroup + "/" + totalGroups + " paquetes=" + packetIndex + "/" + totalPackets
                    + " bytes=" + bytesSent + "/" + fileData.length + " crcGrupo=" + String.format(Locale.US, "%02X", groupCrc)
                    + " crcArchivo=" + String.format(Locale.US, "%02X", fileCrc));
        }
        handler.postDelayed(cmdTimeout, GROUP_ACK_TIMEOUT_MS);
    }

    void sendFileCrc() {
        stage = STAGE_WAIT_FINISH_ACK;
        byte[] crcFrame = buildD5(5, 1, 3, new byte[] { (byte) fileCrc });
        log("OTA_CRC_FINAL crc=" + String.format(Locale.US, "%02X", fileCrc) + " frame=[" + hex(crcFrame) + "]");
        enqueueWrite(otaWriteChar, crcFrame, "D5 ARCHIVO_CRC", false);
        handler.postDelayed(cmdTimeout, FINISH_ACK_TIMEOUT_MS);
    }

    static int crc8(byte[] data, int init) {
        int c = init & 0xFF;
        for (int i = 0; i < data.length; i++) {
            c ^= data[i] & 0xFF;
            for (int b = 0; b < 8; b++) {
                if ((c & 0x80) != 0) c = ((c << 1) ^ 0x31) & 0xFF;
                else c = (c << 1) & 0xFF;
            }
        }
        return c & 0xFF;
    }

    static byte[] buildD5(int main, int second, int type, byte[] payload) {
        if (payload == null) payload = new byte[0];
        byte[] f = new byte[9 + payload.length];
        f[0] = (byte) 0xD5;
        f[1] = (byte) main;
        f[2] = (byte) second;
        f[3] = (byte) type;
        f[4] = 0;
        f[5] = 0;
        f[6] = (byte) ((payload.length >> 8) & 0xFF);
        f[7] = (byte) (payload.length & 0xFF);
        System.arraycopy(payload, 0, f, 8, payload.length);
        int sum = 0;
        for (int i = 0; i < f.length - 1; i++) sum += f[i] & 0xFF;
        f[f.length - 1] = (byte) (sum & 0xFF);
        return f;
    }

    void fail(String reason) {
        if (finished) return;
        log("UPLOAD_FAIL " + reason);
        finishProbe();
    }

    void finishProbe() {
        if (finished) return;
        finished = true;
        handler.removeCallbacks(overallTimeout);
        handler.removeCallbacks(cmdTimeout);
        handler.removeCallbacks(writeTimeout);
        handler.removeCallbacks(notifyTimeout);
        log("UPLOAD_DONE stage=" + stage + " active=" + activeCode + " code=" + code);
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                try { if (gatt != null) { gatt.disconnect(); gatt.close(); } } catch (Exception ignored) {}
                gatt = null;
                log("GATT_CLOSED");
            }
        }, 1000);
    }

    // ---------------------------------------------------------------- parsers/helpers
    static byte[] hexToBytes(String s) {
        int n = s.length();
        byte[] out = new byte[n / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    static String hexRange(byte[] b, int off, int len) {
        StringBuilder sb = new StringBuilder(len * 2);
        for (int i = 0; i < len; i++) sb.append(String.format(Locale.US, "%02x", b[off + i] & 0xFF));
        return sb.toString();
    }

    static byte[] buildFrame(int cat, int sub, byte[] payload) {
        if (payload == null) payload = new byte[0];
        int len = payload.length + 5;
        byte[] f = new byte[9 + payload.length];
        f[0] = (byte) 0xDF;
        f[1] = (byte) ((len >> 8) & 0xFF);
        f[2] = (byte) (len & 0xFF);
        f[4] = (byte) cat;
        f[5] = 0x01;
        f[6] = (byte) sub;
        f[7] = (byte) ((payload.length >> 8) & 0xFF);
        f[8] = (byte) (payload.length & 0xFF);
        System.arraycopy(payload, 0, f, 9, payload.length);
        int sum = 0;
        for (int i = 0; i < f.length; i++) if (i != 3) sum += f[i] & 0xFF;
        f[3] = (byte) (sum & 0xFF);
        return f;
    }

    static byte[] buildAck(int cat, int sub) {
        byte[] a = new byte[] { (byte) 0xFD, 0x00, 0x05, 0x00, (byte) cat, (byte) sub, 0x00, 0x00, 0x01 };
        int sum = 0;
        for (int i = 0; i < a.length; i++) if (i != 3) sum += a[i] & 0xFF;
        a[3] = (byte) (sum & 0xFF);
        return a;
    }

    static class Packet {
        boolean isData;
        int cat, sub, aux, status;
        byte[] payload = new byte[0];
        byte[] raw = new byte[0];
    }

    static class FrameAccumulator {
        final ByteArrayOutputStream buf = new ByteArrayOutputStream();
        synchronized List<Packet> push(byte[] data) {
            buf.write(data, 0, data.length);
            byte[] b = buf.toByteArray();
            List<Packet> out = new ArrayList<Packet>();
            int pos = 0;
            while (true) {
                while (pos < b.length) {
                    int x = b[pos] & 0xFF;
                    if (x == 0xDF || x == 0xFD) break;
                    pos++;
                }
                if (pos >= b.length) break;
                int first = b[pos] & 0xFF;
                if (first == 0xFD) {
                    if (b.length - pos < 9) break;
                    int sum = 0;
                    for (int i = 0; i < 9; i++) if (i != 3) sum += b[pos + i] & 0xFF;
                    if ((sum & 0xFF) != (b[pos + 3] & 0xFF)) { pos++; continue; }
                    Packet p = new Packet();
                    p.isData = false;
                    p.cat = b[pos + 4] & 0xFF;
                    p.sub = b[pos + 5] & 0xFF;
                    p.aux = ((b[pos + 6] & 0xFF) << 8) | (b[pos + 7] & 0xFF);
                    p.status = b[pos + 8] & 0xFF;
                    p.raw = Arrays.copyOfRange(b, pos, pos + 9);
                    out.add(p);
                    pos += 9;
                } else {
                    if (b.length - pos < 3) break;
                    int declared = ((b[pos + 1] & 0xFF) << 8) | (b[pos + 2] & 0xFF);
                    int total = declared + 4;
                    if (total < 9) { pos++; continue; }
                    if (b.length - pos < total) break;
                    int sum = 0;
                    for (int i = 0; i < total; i++) if (i != 3) sum += b[pos + i] & 0xFF;
                    if ((sum & 0xFF) != (b[pos + 3] & 0xFF)) { pos++; continue; }
                    int payLen = ((b[pos + 7] & 0xFF) << 8) | (b[pos + 8] & 0xFF);
                    if (payLen + 5 != declared || total != 9 + payLen) { pos++; continue; }
                    Packet p = new Packet();
                    p.isData = true;
                    p.cat = b[pos + 4] & 0xFF;
                    p.sub = b[pos + 6] & 0xFF;
                    p.payload = Arrays.copyOfRange(b, pos + 9, pos + 9 + payLen);
                    p.raw = Arrays.copyOfRange(b, pos, pos + total);
                    out.add(p);
                    pos += total;
                }
            }
            byte[] rem = Arrays.copyOfRange(b, pos, b.length);
            buf.reset();
            buf.write(rem, 0, rem.length);
            return out;
        }
    }
}

