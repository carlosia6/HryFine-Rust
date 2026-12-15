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
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Sonda BLE de solo lectura para relojes HryFine.
 *
 * No escribe ajustes, no envia datos a ninguna nube y no selecciona esferas.
 * Solo escanea, conecta, enumera GATT, lee bateria/Device Info, envia
 * 19/00 (capacidades), F3/00 (firmware) y 0F/01 (esferas instaladas), y
 * confirma con ACK cada trama DF que envia el reloj.
 */
public class MainActivity extends Activity {
    static final String TAG = "HryProbe";
    static final int REQ_PERMS = 42;
    static final int SCAN_MS = 10000;
    static final int CMD_TIMEOUT_MS = 7000;
    static final int READ_TIMEOUT_MS = 3000;

    static final String SVC_MAIN = "6e400001-b5a3-f393-e0a9-e50e24dcca9f";
    static final String CHR_WRITE_MAIN = "6e400002-b5a3-f393-e0a9-e50e24dcca9f";
    static final String CHR_NOTIFY_MAIN = "6e400003-b5a3-f393-e0a9-e50e24dcca9f";
    static final String SVC_ALT = "6e40ff01-b5a3-f393-e0a9-e50e24dcca9e";
    static final String CHR_WRITE_ALT = "6e40ff02-b5a3-f393-e0a9-e50e24dcca9e";
    static final String CHR_NOTIFY_ALT = "6e40ff03-b5a3-f393-e0a9-e50e24dcca9e";
    static final String UUID_CCCD = "00002902-0000-1000-8000-00805f9b34fb";

    final Handler handler = new Handler(Looper.getMainLooper());
    TextView ui;
    final StringBuilder uiBuf = new StringBuilder();

    BluetoothManager btManager;
    BluetoothAdapter adapter;
    BluetoothLeScanner scanner;
    boolean scanning = false;
    int scanAttempts = 0;
    final Map<String, ScanResult> seen = new LinkedHashMap<String, ScanResult>();
    final Map<String, String> names = new LinkedHashMap<String, String>();
    final Map<String, Boolean> logged = new LinkedHashMap<String, Boolean>();

    BluetoothDevice targetDevice;
    BluetoothGatt gatt;
    BluetoothGattCharacteristic writeChar;
    BluetoothGattCharacteristic notifyChar;
    int connectAttempts = 0;
    boolean gattReady = false;

    final FrameAccumulator accumulator = new FrameAccumulator();
    final List<ReadItem> reads = new ArrayList<ReadItem>();
    int readIndex = 0;
    String currentReadUuid = null;
    String currentReadLabel = null;
    boolean readActive = false;
    final Runnable readTimeout = new Runnable() {
        @Override public void run() {
            if (!readActive) return;
            readActive = false;
            log("READ_TIMEOUT " + currentReadLabel + " " + currentReadUuid);
            readIndex++;
            readNext();
        }
    };

    final ArrayDeque<byte[]> writeQueue = new ArrayDeque<byte[]>();
    boolean writeInProgress = false;
    final Runnable writeTimeout = new Runnable() {
        @Override public void run() {
            if (!writeInProgress) return;
            writeInProgress = false;
            log("WRITE_CALLBACK_TIMEOUT (continúo cola)");
            writeNext();
        }
    };

    static class Cmd {
        String label;
        byte[] frame;
        int cat;
        int sub;
        boolean checkSub;
    }
    final List<Cmd> cmds = new ArrayList<Cmd>();
    int cmdIndex = -1;
    int cmdSeq = 0;
    boolean cmdActive = false;
    final Runnable cmdTimeout = new Runnable() {
        @Override public void run() {
            if (!cmdActive) return;
            cmdActive = false;
            String label = (cmdIndex >= 0 && cmdIndex < cmds.size()) ? cmds.get(cmdIndex).label : "(?)";
            log("CMD_TIMEOUT " + label);
            sendCommandAt(cmdIndex + 1);
        }
    };

    boolean capsParsed = false;
    boolean is8Bytes = false;
    boolean finished = false;

    final Runnable descTimeout = new Runnable() {
        @Override public void run() {
            if (gattReady) return;
            log("DESCRIPTOR_TIMEOUT: continúo aunque el CCCD no haya confirmado");
            gattReady = true;
            startReads();
        }
    };

    final Runnable connectTimeout = new Runnable() {
        @Override public void run() {
            if (gattReady) return;
            log("CONNECT_TIMEOUT");
            try { if (gatt != null) { gatt.disconnect(); gatt.close(); } } catch (Exception ignored) {}
            gatt = null;
        }
    };

    final Runnable overallTimeout = new Runnable() {
        @Override public void run() {
            if (!finished) {
                log("OVERALL_TIMEOUT");
                finishProbe();
            }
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

    static String hexRange(byte[] b, int off, int len) {
        return hex(Arrays.copyOfRange(b, off, off + len));
    }

    static String ascii(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            int c = x & 0xFF;
            sb.append((c >= 32 && c < 127) ? (char) c : '.');
        }
        return sb.toString();
    }

    String uuidShort(String u) {
        return u == null ? "(null)" : u.toLowerCase(Locale.US);
    }

    // -------------------------------------------------------------- lifecycle

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ScrollView sv = new ScrollView(this);
        ui = new TextView(this);
        ui.setTextSize(11);
        ui.setPadding(24, 24, 24, 24);
        sv.addView(ui);
        setContentView(sv);
        log("HryProbe iniciado");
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

    // -------------------------------------------------------------- permissions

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
            else log("ERROR: permisos denegados");
        }
    }

    // ------------------------------------------------------------------- flow

    void startFlow() {
        if (btManager != null) return;
        handler.postDelayed(overallTimeout, 55000);
        String forced = getIntent() != null ? getIntent().getStringExtra("address") : null;
        btManager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = btManager != null ? btManager.getAdapter() : null;
        if (adapter == null) { log("ERROR: sin BluetoothAdapter"); return; }
        if (!adapter.isEnabled()) { log("ERROR: Bluetooth apagado"); return; }
        if (forced != null && forced.length() > 0) {
            log("Usando dirección forzada: " + forced);
            try {
                BluetoothDevice d = adapter.getRemoteDevice(forced);
                connectDevice(d);
            } catch (Exception e) {
                log("ERROR dirección forzada: " + e);
            }
        } else {
            startScan();
        }
    }

    // ------------------------------------------------------------------- scan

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
        if (!logged.containsKey(addr) || (oldName != null && oldName.length() == 0 && name.length() > 0)) {
            logged.put(addr, Boolean.TRUE);
            List<android.os.ParcelUuid> su = result.getScanRecord() != null ? result.getScanRecord().getServiceUuids() : null;
            log("SCAN addr=" + addr + " name=\"" + name + "\" rssi=" + result.getRssi()
                    + " services=" + (su == null ? "[]" : su.toString()));
        }
    }

    void startScan() {
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) { log("ERROR: BluetoothLeScanner null"); return; }
        seen.clear(); names.clear(); logged.clear();
        scanAttempts++;
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setReportDelay(0)
                .build();
        log("SCAN_START intento=" + scanAttempts);
        try {
            scanner.startScan(null, settings, scanCallback);
            scanning = true;
        } catch (Exception e) {
            log("ERROR startScan: " + e);
            return;
        }
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (scanning) finishScan();
            }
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
        // El reloj del usuario termina en :D9:F7 (BLE 41:42:4F:76:D9:F7).
        if (addr.endsWith(":D9:F7")) score += 55;
        if (r.getScanRecord() != null && r.getScanRecord().getServiceUuids() != null) {
            for (android.os.ParcelUuid pu : r.getScanRecord().getServiceUuids()) {
                String s = pu.toString().toLowerCase(Locale.US);
                if (s.startsWith("6e400001") || s.startsWith("6e40ff01") || s.startsWith("0000ff00")) {
                    score += 35;
                    break;
                }
            }
        }
        return score;
    }

    void finishScan() {
        if (scanning) {
            try { scanner.stopScan(scanCallback); } catch (Exception ignored) {}
            scanning = false;
        }
        List<ScanResult> rows = new ArrayList<ScanResult>(seen.values());
        String bestAddr = null; int bestScore = 0; int bestRssi = -999;
        log("SCAN_END dispositivos=" + rows.size());
        for (ScanResult r : rows) {
            String addr = r.getDevice().getAddress();
            String name = names.get(addr);
            if (name == null) name = "";
            int sc = scoreCandidate(r, name);
            log("SEEN " + addr + " name=\"" + name + "\" rssi=" + r.getRssi() + " score=" + sc);
            if (sc > bestScore || (sc == bestScore && sc > 0 && r.getRssi() > bestRssi)) {
                bestScore = sc; bestAddr = addr; bestRssi = r.getRssi();
            }
        }
        if (bestAddr != null && bestScore > 0) {
            log("CANDIDATO " + bestAddr + " name=\"" + names.get(bestAddr) + "\" score=" + bestScore);
            BluetoothDevice d = adapter.getRemoteDevice(bestAddr);
            connectDevice(d);
        } else if (scanAttempts < 2) {
            log("Sin candidato; reintento de escaneo en 2 s");
            handler.postDelayed(new Runnable() {
                @Override public void run() { startScan(); }
            }, 2000);
        } else {
            log("ERROR: sin candidato tras " + scanAttempts + " escaneos. Reinicia con --es address <MAC>");
            finishProbe();
        }
    }

    // -------------------------------------------------------------- connection

    void connectDevice(BluetoothDevice d) {
        targetDevice = d;
        connectAttempts++;
        String name;
        try { name = d.getName(); } catch (Exception e) { name = null; }
        log("CONNECT addr=" + d.getAddress() + " name=\"" + name + "\" intento=" + connectAttempts);
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                gatt = d.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
            } else {
                gatt = d.connectGatt(this, false, gattCallback);
            }
        } catch (Exception e) {
            log("ERROR connectGatt: " + e);
            gatt = null;
            return;
        }
        if (gatt == null) { log("ERROR connectGatt devolvió null"); return; }
        handler.postDelayed(connectTimeout, 15000);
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
                handler.removeCallbacks(connectTimeout);
                try {
                    boolean ok = g.discoverServices();
                    log("DISCOVER_SERVICES -> " + ok);
                } catch (Exception e) {
                    log("ERROR discoverServices: " + e);
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                if (!finished && !gattReady && connectAttempts < 2 && targetDevice != null) {
                    log("Reintentando conexión en 1.5 s");
                    try { g.close(); } catch (Exception ignored) {}
                    gatt = null;
                    handler.postDelayed(new Runnable() {
                        @Override public void run() { connectDevice(targetDevice); }
                    }, 1500);
                } else {
                    log("GATT_DISCONNECTED status=" + status);
                }
            }
        }

        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            log("SERVICES_DISCOVERED status=" + status);
            if (status != BluetoothGatt.GATT_SUCCESS) {
                log("ERROR descubriendo servicios");
                finishProbe();
                return;
            }
            List<BluetoothGattService> services = g.getServices();
            log("GATT_TABLE servicios=" + (services == null ? 0 : services.size()));
            if (services != null) {
                for (BluetoothGattService s : services) {
                    log("SERVICE " + uuidShort(s.getUuid().toString()));
                    for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                        log("  CHAR " + uuidShort(c.getUuid().toString())
                                + " props=0x" + String.format(Locale.US, "%02X", c.getProperties()));
                        for (BluetoothGattDescriptor d : c.getDescriptors()) {
                            log("    DESC " + uuidShort(d.getUuid().toString()));
                        }
                    }
                }
            }
            writeChar = findChar(g, SVC_MAIN, CHR_WRITE_MAIN);
            notifyChar = findChar(g, SVC_MAIN, CHR_NOTIFY_MAIN);
            if (writeChar == null || notifyChar == null) {
                log("Canal principal NUS no encontrado; pruebo variante 6e40ff01");
                writeChar = findChar(g, SVC_ALT, CHR_WRITE_ALT);
                notifyChar = findChar(g, SVC_ALT, CHR_NOTIFY_ALT);
            }
            if (writeChar == null || notifyChar == null) {
                log("ERROR: el reloj no expone un canal escribible/notificable conocido");
                finishProbe();
                return;
            }
            log("CANAL write=" + uuidShort(writeChar.getUuid().toString())
                    + " notify=" + uuidShort(notifyChar.getUuid().toString()));
            enableNotifications(g);
        }

        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor descriptor, int status) {
            log("DESCRIPTOR_WRITE " + uuidShort(descriptor.getUuid().toString()) + " status=" + status);
            if (gattReady) return;
            handler.removeCallbacks(descTimeout);
            gattReady = true;
            startReads();
        }

        // API < 33
        @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            handleReadDone(c, c != null ? c.getValue() : null, status);
        }
        // API >= 33
        @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value, int status) {
            handleReadDone(c, value, status);
        }

        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            log("WRITE_DONE status=" + status);
            handler.removeCallbacks(writeTimeout);
            if (writeInProgress) {
                writeInProgress = false;
                writeNext();
            }
        }

        // API < 33
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            handleNotification(c, c != null ? c.getValue() : null);
        }
        // API >= 33
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            handleNotification(c, value);
        }
    };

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

    void enableNotifications(final BluetoothGatt g) {
        try {
            boolean ok = g.setCharacteristicNotification(notifyChar, true);
            log("SET_NOTIFICATION -> " + ok);
        } catch (Exception e) {
            log("ERROR setCharacteristicNotification: " + e);
        }
        BluetoothGattDescriptor cccd = notifyChar.getDescriptor(UUID.fromString(UUID_CCCD));
        if (cccd == null) {
            log("Sin CCCD en la característica de notificación; continúo");
            gattReady = true;
            startReads();
            return;
        }
        boolean wrote = false;
        try {
            cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            wrote = g.writeDescriptor(cccd);
        } catch (Exception e) {
            log("ERROR writeDescriptor: " + e);
        }
        log("WRITE_CCCD -> " + wrote);
        if (!wrote) {
            gattReady = true;
            startReads();
        } else {
            handler.postDelayed(descTimeout, 4000);
        }
    }

    // ----------------------------------------------------------- GATT reads

    static class ReadItem {
        BluetoothGattCharacteristic ch;
        String label;
    }

    void startReads() {
        reads.clear();
        BluetoothGatt g = gatt;
        if (g == null) return;
        addRead(g, "0000180f-0000-1000-8000-00805f9b34fb", "00002a19-0000-1000-8000-00805f9b34fb", "Battery 2A19");
        addRead(g, "0000180a-0000-1000-8000-00805f9b34fb", "00002a26-0000-1000-8000-00805f9b34fb", "DeviceInfo 2A26 Firmware");
        addRead(g, "0000180a-0000-1000-8000-00805f9b34fb", "00002a27-0000-1000-8000-00805f9b34fb", "DeviceInfo 2A27 Hardware");
        addRead(g, "0000180a-0000-1000-8000-00805f9b34fb", "00002a28-0000-1000-8000-00805f9b34fb", "DeviceInfo 2A28 Software");
        addRead(g, "0000180a-0000-1000-8000-00805f9b34fb", "00002a25-0000-1000-8000-00805f9b34fb", "DeviceInfo 2A25 Serial");
        log("GATT_READS preparadas=" + reads.size());
        readIndex = 0;
        readActive = false;
        readNext();
    }

    void addRead(BluetoothGatt g, String svc, String chr, String label) {
        BluetoothGattCharacteristic c = findChar(g, svc, chr);
        if (c == null) {
            log("READ_SKIP " + label + " (no expuesta)");
            return;
        }
        if ((c.getProperties() & BluetoothGattCharacteristic.PROPERTY_READ) == 0) {
            log("READ_SKIP " + label + " (sin propiedad READ)");
            return;
        }
        ReadItem it = new ReadItem();
        it.ch = c; it.label = label;
        reads.add(it);
    }

    void readNext() {
        if (gatt == null) return;
        if (readIndex >= reads.size()) {
            startCommands();
            return;
        }
        ReadItem it = reads.get(readIndex);
        currentReadUuid = uuidShort(it.ch.getUuid().toString());
        currentReadLabel = it.label;
        readActive = true;
        boolean ok = false;
        try {
            ok = gatt.readCharacteristic(it.ch);
        } catch (Exception e) {
            log("ERROR readCharacteristic: " + e);
        }
        log("READ " + it.label + " " + currentReadUuid + " -> " + ok);
        if (!ok) {
            readActive = false;
            readIndex++;
            handler.postDelayed(new Runnable() {
                @Override public void run() { readNext(); }
            }, 120);
        } else {
            handler.postDelayed(readTimeout, READ_TIMEOUT_MS);
        }
    }

    void handleReadDone(BluetoothGattCharacteristic c, byte[] value, int status) {
        if (!readActive || c == null) {
            log("READ_CALLBACK_IGNORADO status=" + status);
            return;
        }
        String u = uuidShort(c.getUuid().toString());
        if (currentReadUuid == null || !currentReadUuid.equals(u)) {
            log("READ_CALLBACK_OTRO " + u + " status=" + status);
            return;
        }
        readActive = false;
        handler.removeCallbacks(readTimeout);
        byte[] v = value != null ? value : new byte[0];
        log("READ_RESULT " + currentReadLabel + " status=" + status + " hex=[" + hex(v) + "] ascii=\"" + ascii(v) + "\"");
        readIndex++;
        readNext();
    }

    // --------------------------------------------------------------- commands

    void startCommands() {
        cmds.clear();
        Cmd a = new Cmd();
        a.label = "19/00 capacidades"; a.cat = 0x19; a.sub = 0x00; a.checkSub = false;
        a.frame = buildFrame(0x19, 0x00, new byte[0]);
        cmds.add(a);
        Cmd b = new Cmd();
        b.label = "F3/00 firmware"; b.cat = 0xF3; b.sub = 0x00; b.checkSub = false;
        b.frame = buildFrame(0xF3, 0x00, new byte[0]);
        cmds.add(b);
        Cmd c = new Cmd();
        c.label = "0F/01 esferas instaladas"; c.cat = 0x0F; c.sub = 0x09; c.checkSub = true;
        c.frame = buildFrame(0x0F, 0x01, new byte[0]);
        cmds.add(c);
        cmdIndex = -1;
        sendCommandAt(0);
    }

    void sendCommandAt(final int idx) {
        handler.removeCallbacks(cmdTimeout);
        if (idx >= cmds.size()) {
            finishProbe();
            return;
        }
        cmdIndex = idx;
        cmdActive = true;
        final int seq = ++cmdSeq;
        final Cmd c = cmds.get(idx);
        log("CMD_TX " + c.label + " frame=[" + hex(c.frame) + "]");
        enqueueWrite(c.frame);
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (cmdActive && seq == cmdSeq) {
                    cmdActive = false;
                    log("CMD_TIMEOUT " + c.label);
                    sendCommandAt(idx + 1);
                }
            }
        }, CMD_TIMEOUT_MS);
    }

    void finishProbe() {
        if (finished) return;
        finished = true;
        handler.removeCallbacks(overallTimeout);
        handler.removeCallbacks(cmdTimeout);
        log("PROBE_DONE");
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                try {
                    if (gatt != null) { gatt.disconnect(); gatt.close(); }
                } catch (Exception ignored) {}
                gatt = null;
                log("GATT_CLOSED");
            }
        }, 1000);
    }

    // --------------------------------------------------------------- BLE I/O

    void enqueueWrite(byte[] data) {
        if (data == null) return;
        writeQueue.add(data);
        if (!writeInProgress) writeNext();
    }

    void writeNext() {
        if (writeInProgress) return;
        if (writeQueue.isEmpty()) return;
        if (gatt == null || writeChar == null) { writeQueue.clear(); return; }
        byte[] data = writeQueue.poll();
        writeInProgress = true;
        boolean ok = false;
        try {
            writeChar.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
            writeChar.setValue(data);
            ok = gatt.writeCharacteristic(writeChar);
        } catch (Exception e) {
            log("ERROR writeCharacteristic: " + e);
        }
        log("TX [" + hex(data) + "] -> " + ok);
        if (!ok) {
            writeInProgress = false;
            handler.postDelayed(new Runnable() {
                @Override public void run() { writeNext(); }
            }, 150);
        } else {
            handler.postDelayed(writeTimeout, 1200);
        }
    }

    void handleNotification(BluetoothGattCharacteristic c, byte[] value) {
        if (value == null) return;
        String u = c != null ? uuidShort(c.getUuid().toString()) : "(null)";
        log("RX_NOTIFY " + u + " len=" + value.length + " raw=[" + hex(value) + "]");
        List<Packet> packets;
        synchronized (accumulator) {
            packets = accumulator.push(value);
        }
        for (Packet p : packets) {
            if (p.isData) {
                log("DF cat=0x" + String.format(Locale.US, "%02X", p.cat)
                        + " sub=0x" + String.format(Locale.US, "%02X", p.sub)
                        + " payload=[" + hex(p.payload) + "] len=" + p.payload.length);
                enqueueWrite(buildAck(p.cat, p.sub));
                handleData(p.cat, p.sub, p.payload);
            } else {
                log("ACK_RX cat=0x" + String.format(Locale.US, "%02X", p.cat)
                        + " sub=0x" + String.format(Locale.US, "%02X", p.sub)
                        + " aux=" + p.aux + " status=" + p.status);
            }
        }
    }

    void handleData(int cat, int sub, byte[] payload) {
        if (!cmdActive || cmdIndex < 0 || cmdIndex >= cmds.size()) return;
        Cmd c = cmds.get(cmdIndex);
        if (cat != c.cat) return;
        if (c.checkSub && sub != c.sub) return;
        cmdActive = false;
        handler.removeCallbacks(cmdTimeout);
        int doneIndex = cmdIndex;
        try {
            if (cat == 0x19) {
                parseCapabilities(payload);
            } else if (cat == 0xF3) {
                parseDeviceInfo(payload);
            } else if (cat == 0x0F) {
                parseWatchFaces(payload, is8Bytes);
            }
        } catch (Exception e) {
            log("ERROR parseando " + c.label + ": " + e);
        }
        final int next = doneIndex + 1;
        handler.postDelayed(new Runnable() {
            @Override public void run() { sendCommandAt(next); }
        }, 250);
    }

    // ---------------------------------------------------------------- parsers

    void parseCapabilities(byte[] p) {
        log("CAPS_RAW len=" + p.length + " hex=[" + hex(p) + "]");
        if (p.length == 0) { log("CAPS_ERROR vacío"); return; }
        if ((p[0] & 0xFF) != 0xAA) {
            log("CAPS_ERROR marca inesperada 0x" + String.format(Locale.US, "%02X", p[0] & 0xFF));
        }
        int b1 = p.length > 1 ? p[1] & 0xFF : 0;
        int b2 = p.length > 2 ? p[2] & 0xFF : 0;
        int b3 = p.length > 3 ? p[3] & 0xFF : 0;
        int b16 = p.length > 16 ? p[16] & 0xFF : 0;
        int b17 = p.length > 17 ? p[17] & 0xFF : 0;
        int b18 = p.length > 18 ? p[18] & 0xFF : 0;
        int rid = b2 & 0x0F;
        if (p.length >= 17) {
            int ext = b16 & 0x3F;
            if (ext != 0) rid = ext + 15;
        }
        int shape = b3 & 0x0F;
        int codeFormat = p.length >= 18 ? b17 : 0;
        int flags18 = (p.length >= 19 && codeFormat == 8) ? b18 : 0;
        boolean is8 = (flags18 & 0x40) != 0;
        is8Bytes = is8;
        capsParsed = true;
        log("CAPS rid=" + rid + " shape=" + shape + " format_id=" + (is8 ? "8" : "2")
                + " code_format=" + codeFormat + " is8Bytes=" + is8
                + " is565Bmp=" + ((flags18 & 0x80) != 0)
                + " binPreview=" + ((flags18 & 0x20) != 0));
        log("CAPS flags ble3=" + ((b1 & 0x80) != 0)
                + " contactos=" + ((b1 & 0x40) != 0)
                + " temperatura=" + ((b1 & 0x10) != 0)
                + " hora12_24=" + ((b1 & 0x08) != 0)
                + " unidades=" + ((b1 & 0x04) != 0)
                + " idioma=" + ((b1 & 0x02) != 0)
                + " oxigeno=" + ((b1 & 0x01) != 0));
        log("CAPS esferas seleccionar=" + ((b2 & 0x80) != 0)
                + " personalizar=" + ((b2 & 0x40) != 0)
                + " subir=" + ((b2 & 0x20) != 0)
                + " elegirPapel=" + ((b2 & 0x10) != 0)
                + " vibracion=" + ((b3 & 0x40) != 0)
                + " raw[0..3]=" + hexRange(p, 0, Math.min(4, p.length))
                + (p.length > 16 ? " raw[16..]=" + hexRange(p, 16, p.length - 16) : ""));
    }

    void parseDeviceInfo(byte[] p) {
        log("FIRMWARE_RAW len=" + p.length + " hex=[" + hex(p) + "]");
        int pos = 0;
        if (pos >= p.length) { log("FIRMWARE_ERROR vacío"); return; }
        int l1 = p[pos] & 0xFF; pos++;
        if (pos + l1 > p.length) { log("FIRMWARE_ERROR truncado version len=" + l1); return; }
        String version = new String(p, pos, l1, StandardCharsets.UTF_8);
        pos += l1;
        String name = "";
        if (pos < p.length) {
            int l2 = p[pos] & 0xFF; pos++;
            if (pos + l2 <= p.length) {
                name = new String(p, pos, l2, StandardCharsets.UTF_8);
                pos += l2;
            } else {
                log("FIRMWARE_ERROR truncado nombre len=" + l2);
            }
        }
        log("FIRMWARE version=\"" + version + "\" proyecto=\"" + name + "\" trailing=[" + hex(Arrays.copyOfRange(p, pos, p.length)) + "]");
    }

    void parseWatchFaces(byte[] p, boolean is8) {
        log("FACES_RAW len=" + p.length + " hex=[" + hex(p) + "]");
        if (p.length == 0) { log("FACES_ERROR vacío"); return; }
        int count = p[0] & 0xFF;
        int codeLen = is8 ? 8 : 2;
        int codesStart = 1 + codeLen;
        int needed = codesStart + count * codeLen;
        log("FACES_META count=" + count + " codeLen=" + codeLen + " needed=" + needed + " payloadLen=" + p.length + " is8Bytes=" + is8);
        if (p.length < needed) { log("FACES_ERROR truncado"); return; }
        String current = hexRange(p, 1, codeLen);
        StringBuilder codes = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) codes.append(',');
            codes.append(hexRange(p, codesStart + i * codeLen, codeLen));
        }
        log("FACES current=" + current + " count=" + count + " codes=[" + codes + "]");
        if (p.length >= 8) {
            long u64 = 0;
            for (int i = p.length - 8; i < p.length; i++) u64 = (u64 << 8) | (p[i] & 0xFFL);
            log("FACES trailing_u64=" + u64);
        }
        if (p.length >= 4) {
            long u32 = 0;
            for (int i = p.length - 4; i < p.length; i++) u32 = (u32 << 8) | (p[i] & 0xFFL);
            log("FACES trailing_u32=" + u32);
        }
    }

    // ---------------------------------------------------------- frame helpers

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
        int cat;
        int sub;
        int aux;
        int status;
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
