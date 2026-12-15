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
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Sonda de SOLO LECTURA del historial de salud (categoria 0x05) de relojes HryFine.
 *
 * Envia 05/01 (syncAllHistory), confirma cada trama DF con su ACK FD, registra todas
 * las tramas 05/xx recibidas y al llegar 05/08 envia 05/06 [00] y termina.
 * No escribe ajustes ni datos en el reloj.
 */
public class HealthActivity extends Activity {
    static final String TAG = "HryProbe";
    static final int REQ_PERMS = 44;
    static final int SCAN_MS = 8000;
    static final int QUIET_MS = 6000;
    static final int OVERALL_MS = 35000;

    static final String SVC_MAIN = "6e400001-b5a3-f393-e0a9-e50e24dcca9f";
    static final String CHR_WRITE_MAIN = "6e400002-b5a3-f393-e0a9-e50e24dcca9f";
    static final String CHR_NOTIFY_MAIN = "6e400003-b5a3-f393-e0a9-e50e24dcca9f";
    static final String UUID_CCCD = "00002902-0000-1000-8000-00805f9b34fb";

    final Handler handler = new Handler(Looper.getMainLooper());
    TextView ui;
    final StringBuilder uiBuf = new StringBuilder();

    BluetoothManager btManager;
    BluetoothAdapter adapter;
    BluetoothLeScanner scanner;
    boolean scanning = false;
    final Map<String, ScanResult> seen = new LinkedHashMap<String, ScanResult>();
    final Map<String, String> names = new LinkedHashMap<String, String>();

    BluetoothGatt gatt;
    BluetoothGattCharacteristic writeChar;
    BluetoothGattCharacteristic notifyChar;
    boolean finished = false;
    boolean notified = false;
    boolean started = false;
    int frames = 0;

    final ByteArrayOutputStream rx = new ByteArrayOutputStream();
    final ArrayDeque<byte[]> writeQueue = new ArrayDeque<byte[]>();
    boolean writeActive = false;

    final Runnable quietTimeout = new Runnable() {
        @Override public void run() {
            if (finished) return;
            log("QUIET_TIMEOUT frames=" + frames);
            finishProbe("quiet");
        }
    };
    final Runnable overallTimeout = new Runnable() {
        @Override public void run() {
            if (finished) return;
            log("OVERALL_TIMEOUT frames=" + frames);
            finishProbe("overall");
        }
    };

    void log(final String msg) {
        Log.i(TAG, msg);
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (ui == null) return;
                uiBuf.append(msg).append('\n');
                if (uiBuf.length() > 14000) uiBuf.delete(0, uiBuf.length() - 11000);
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
        int end = Math.min(b.length, off + len);
        byte[] c = new byte[Math.max(0, end - off)];
        System.arraycopy(b, off, c, 0, c.length);
        return hex(c);
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView sv = new ScrollView(this);
        ui = new TextView(this);
        ui.setTextSize(11);
        ui.setPadding(20, 20, 20, 20);
        ui.setTextIsSelectable(true);
        sv.addView(ui);
        setContentView(sv);
        log("HryHealthProbe iniciado");
        ensurePermissions();
    }

    @Override protected void onDestroy() {
        try { handler.removeCallbacksAndMessages(null); } catch (Exception ignored) {}
        try { if (scanning && scanner != null) scanner.stopScan(scanCallback); } catch (Exception ignored) {}
        try { if (gatt != null) { gatt.disconnect(); gatt.close(); } } catch (Exception ignored) {}
        super.onDestroy();
    }

    void ensurePermissions() {
        String[] need;
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                startFlow();
                return;
            }
            need = new String[] { Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT };
        } else {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                startFlow();
                return;
            }
            need = new String[] { Manifest.permission.ACCESS_FINE_LOCATION };
        }
        requestPermissions(need, REQ_PERMS);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode != REQ_PERMS) return;
        boolean ok = true;
        for (int i = 0; i < permissions.length; i++) {
            boolean g = i < grantResults.length && grantResults[i] == PackageManager.PERMISSION_GRANTED;
            log("PERM " + permissions[i] + "=" + (g ? "granted" : "denied"));
            ok = ok && g;
        }
        if (ok) startFlow();
        else log("ERROR: permisos denegados");
    }

    void startFlow() {
        handler.postDelayed(overallTimeout, OVERALL_MS);
        String forced = getIntent() != null ? getIntent().getStringExtra("address") : null;
        btManager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = btManager != null ? btManager.getAdapter() : null;
        if (adapter == null) { log("ERROR: sin BluetoothAdapter"); return; }
        if (!adapter.isEnabled()) { log("ERROR: Bluetooth apagado"); return; }
        if (forced != null && forced.length() > 0) {
            log("Usando direccion forzada: " + forced);
            connectDevice(adapter.getRemoteDevice(forced));
        } else {
            startScan();
        }
    }

    final ScanCallback scanCallback = new ScanCallback() {
        @Override public void onScanResult(int callbackType, ScanResult result) { handleScanResult(result); }
        @Override public void onBatchScanResults(List<ScanResult> results) { for (ScanResult r : results) handleScanResult(r); }
        @Override public void onScanFailed(int errorCode) { scanning = false; log("SCAN_FAILED code=" + errorCode); }
    };

    void handleScanResult(ScanResult result) {
        if (result == null || result.getDevice() == null) return;
        String addr = result.getDevice().getAddress();
        String name = result.getScanRecord() != null ? result.getScanRecord().getDeviceName() : null;
        if (name == null || name.isEmpty()) {
            try { name = result.getDevice().getName(); } catch (Exception ignored) {}
        }
        if (!seen.containsKey(addr)) seen.put(addr, result);
        if (name != null && !name.isEmpty()) names.put(addr, name);
    }

    void startScan() {
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) { log("ERROR: sin BluetoothLeScanner"); return; }
        ScanSettings settings = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        try { scanner.startScan(null, settings, scanCallback); scanning = true; log("SCAN_START"); }
        catch (Exception e) { log("ERROR startScan: " + e); return; }
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (scanning) { try { scanner.stopScan(scanCallback); } catch (Exception ignored) {} scanning = false; }
                String bestAddr = null; int bestScore = 0;
                for (ScanResult r : seen.values()) {
                    String addr = r.getDevice().getAddress();
                    String name = names.get(addr); if (name == null) name = "";
                    int sc = scoreCandidate(name, addr);
                    log("SEEN " + addr + " name=\"" + name + "\" rssi=" + r.getRssi() + " score=" + sc);
                    if (sc > bestScore) { bestScore = sc; bestAddr = addr; }
                }
                if (bestAddr != null) { log("CANDIDATO " + bestAddr + " name=\"" + names.get(bestAddr) + "\""); connectDevice(adapter.getRemoteDevice(bestAddr)); }
                else log("ERROR: sin candidato");
            }
        }, SCAN_MS);
    }

    int scoreCandidate(String name, String addr) {
        int score = 0;
        String n = name == null ? "" : name.toLowerCase(Locale.US);
        if (n.contains("smartwatch")) score += 100;
        if (n.contains("hry") || n.contains("laxas")) score += 90;
        if (n.contains("watch")) score += 60;
        if (n.contains("band")) score += 40;
        if (addr != null && addr.toUpperCase(Locale.US).endsWith(":D9:F7")) score += 55;
        return score;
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

    void connectDevice(BluetoothDevice d) {
        String name; try { name = d.getName(); } catch (Exception e) { name = null; }
        log("CONNECT addr=" + d.getAddress() + " name=\"" + name + "\"");
        try { gatt = d.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE); }
        catch (Exception e) { log("ERROR connectGatt: " + e); return; }
        if (gatt == null) { log("ERROR connectGatt null"); return; }
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (!notified && !finished) { log("CONNECT_TIMEOUT"); finishProbe("connect-timeout"); }
            }
        }, 15000);
    }

    final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            log("GATT_STATE new=" + stateName(newState) + " status=" + status);
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                try { log("DISCOVER_SERVICES -> " + g.discoverServices()); }
                catch (Exception e) { log("ERROR discoverServices: " + e); }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                if (!finished) finishProbe("disconnected");
            }
        }

        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            log("SERVICES_DISCOVERED status=" + status);
            if (status != BluetoothGatt.GATT_SUCCESS) { finishProbe("services-status-" + status); return; }
            writeChar = findChar(g, SVC_MAIN, CHR_WRITE_MAIN);
            notifyChar = findChar(g, SVC_MAIN, CHR_NOTIFY_MAIN);
            if (writeChar == null || notifyChar == null) { log("ERROR: faltan canales NUS"); finishProbe("no-nus"); return; }
            try { g.requestMtu(185); } catch (Exception ignored) {}
            enableNotify(g, 0);
        }

        @Override public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            log("MTU " + mtu + " status=" + status);
        }

        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor descriptor, int status) {
            log("DESCRIPTOR_WRITE status=" + status);
            if (status != BluetoothGatt.GATT_SUCCESS) { finishProbe("cccd-status-" + status); return; }
            notified = true;
            handler.postDelayed(new Runnable() {
                @Override public void run() { startSync(); }
            }, 350);
        }

        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) log("WRITE_STATUS status=" + status);
            writeActive = false;
            writeNext();
        }

        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            handleNotify(c != null ? c.getValue() : null);
        }

        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            handleNotify(value);
        }
    };

    BluetoothGattCharacteristic findChar(BluetoothGatt g, String serviceUuid, String charUuid) {
        for (BluetoothGattService s : g.getServices()) {
            if (!s.getUuid().toString().toLowerCase(Locale.US).equals(serviceUuid)) continue;
            for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                if (c.getUuid().toString().toLowerCase(Locale.US).equals(charUuid)) return c;
            }
        }
        return null;
    }

    void enableNotify(final BluetoothGatt g, final int attempt) {
        if (finished) return;
        try {
            boolean ok = g.setCharacteristicNotification(notifyChar, true);
            BluetoothGattDescriptor cccd = notifyChar.getDescriptor(UUID.fromString(UUID_CCCD));
            if (cccd == null) { log("ERROR: sin CCCD"); finishProbe("no-cccd"); return; }
            cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            boolean w = g.writeDescriptor(cccd);
            log("ENABLE_NOTIFY set=" + ok + " writeCccd=" + w + " attempt=" + attempt);
            if (!w) {
                if (attempt < 30) handler.postDelayed(new Runnable() {
                    @Override public void run() { enableNotify(g, attempt + 1); }
                }, 120);
                else finishProbe("cccd-rejected");
            }
        } catch (Exception e) {
            log("ERROR enableNotify: " + e);
            if (attempt < 30) handler.postDelayed(new Runnable() {
                @Override public void run() { enableNotify(g, attempt + 1); }
            }, 120);
            else finishProbe("cccd-exception");
        }
    }

    void startSync() {
        if (finished || started) return;
        started = true;
        log("START_SYNC 05/01");
        enqueue(buildFrame(0x05, 0x01, new byte[0]), "05/01");
        handler.removeCallbacks(quietTimeout);
        handler.postDelayed(quietTimeout, QUIET_MS);
    }

    void enqueue(byte[] frame, String label) {
        writeQueue.add(frame);
        log("TX " + label + " [" + hex(frame) + "]");
        if (!writeActive) writeNext();
    }

    void writeNext() {
        if (finished) return;
        if (writeActive) return;
        final byte[] frame = writeQueue.poll();
        if (frame == null) return;
        BluetoothGatt g = gatt;
        if (g == null || writeChar == null) return;
        writeActive = true;
        boolean ok = false;
        try {
            writeChar.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
            writeChar.setValue(frame);
            ok = g.writeCharacteristic(writeChar);
        } catch (Exception e) { log("ERROR write: " + e); }
        if (!ok) {
            writeActive = false;
            writeQueue.addFirst(frame);
            handler.postDelayed(new Runnable() { @Override public void run() { writeNext(); } }, 80);
            return;
        }
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (!writeActive) return;
                writeActive = false;
                writeNext();
            }
        }, 600);
    }

    static String uuidShort(UUID u) { return u == null ? "?" : u.toString().toLowerCase(Locale.US); }

    void handleNotify(byte[] chunk) {
        if (chunk == null || finished) return;
        rx.write(chunk, 0, chunk.length);
        byte[] b = rx.toByteArray();
        log("RX_NOTIFY len=" + chunk.length + " raw=[" + hex(chunk) + "]");
        int pos = 0;
        while (true) {
            while (pos < b.length && (b[pos] & 0xFF) != 0xDF && (b[pos] & 0xFF) != 0xFD) pos++;
            if (pos >= b.length) break;
            int first = b[pos] & 0xFF;
            if (first == 0xFD) {
                if (b.length - pos < 9) break;
                int sum = 0;
                for (int i = 0; i < 9; i++) if (i != 3) sum += b[pos + i] & 0xFF;
                if ((sum & 0xFF) != (b[pos + 3] & 0xFF)) { pos++; continue; }
                log(String.format(Locale.US, "ACK_RX cat=0x%02X key=0x%02X aux=%d status=%d", b[pos + 4] & 0xFF, b[pos + 5] & 0xFF, ((b[pos + 6] & 0xFF) << 8) | (b[pos + 7] & 0xFF), b[pos + 8] & 0xFF));
                pos += 9;
            } else {
                if (b.length - pos < 9) break;
                int declared = ((b[pos + 1] & 0xFF) << 8) | (b[pos + 2] & 0xFF);
                int total = declared + 4;
                if (total < 9) { pos++; continue; }
                if (b.length - pos < total) break;
                int sum = 0;
                for (int i = 0; i < total; i++) if (i != 3) sum += b[pos + i] & 0xFF;
                if ((sum & 0xFF) != (b[pos + 3] & 0xFF)) { log("BAD_CHECKSUM at " + pos); pos++; continue; }
                int payLen = ((b[pos + 7] & 0xFF) << 8) | (b[pos + 8] & 0xFF);
                if (payLen + 5 != declared || total != 9 + payLen) { log("BAD_LEN at " + pos); pos++; continue; }
                byte[] frame = new byte[total];
                System.arraycopy(b, pos, frame, 0, total);
                int cat = frame[4] & 0xFF;
                int sub = frame[6] & 0xFF;
                byte[] payload = new byte[payLen];
                System.arraycopy(frame, 9, payload, 0, payLen);
                frames++;
                log(String.format(Locale.US, "DF cat=0x%02X sub=0x%02X len=%d payload=[%s]", cat, sub, payLen, hex(payload)));
                if (cat == 0x05) {
                    handler.removeCallbacks(quietTimeout);
                    handler.postDelayed(quietTimeout, QUIET_MS);
                }
                // ACK a cada trama DF recibida
                enqueue(buildAck(cat, sub), "ACK");
                pos += total;
                if (cat == 0x05 && sub == 0x08) {
                    log("HISTORY_END recibido -> enviando 05/06 [00]");
                    enqueue(buildFrame(0x05, 0x06, new byte[] { 0x00 }), "05/06");
                    handler.postDelayed(new Runnable() {
                        @Override public void run() { finishProbe("end"); }
                    }, 900);
                    rx.reset();
                    byte[] rem = new byte[b.length - pos];
                    System.arraycopy(b, pos, rem, 0, rem.length);
                    rx.write(rem, 0, rem.length);
                    return;
                }
            }
        }
        byte[] rem = new byte[b.length - pos];
        System.arraycopy(b, pos, rem, 0, rem.length);
        rx.reset();
        rx.write(rem, 0, rem.length);
    }

    static byte[] buildFrame(int cat, int sub, byte[] payload) {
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
        for (int i = 0; i < 9; i++) if (i != 3) sum += a[i] & 0xFF;
        a[3] = (byte) (sum & 0xFF);
        return a;
    }

    void finishProbe(final String reason) {
        if (finished) return;
        finished = true;
        handler.removeCallbacks(quietTimeout);
        handler.removeCallbacks(overallTimeout);
        log("PROBE_DONE reason=" + reason + " frames=" + frames);
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                try { if (gatt != null) { gatt.disconnect(); gatt.close(); gatt = null; } } catch (Exception ignored) {}
                log("GATT cerrado");
            }
        }, 400);
    }
}
