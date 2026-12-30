import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.AttributionSource;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.WorkSource;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * UbroidBridge: Direct IBluetoothManager / IBluetooth / IBluetoothScan Binder bridge for Android 16.
 * Allows Ubuntu GTK3 dialog-bluetooth to list, scan (Classic + BLE), pair, connect, disconnect,
 * and unpair Bluetooth devices silently in Android background with zero Android UI popups.
 */
public class UbroidBridge {
    private static String jsonEsc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '"') sb.append("\\\"");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c < 0x20) sb.append(' ');
            else sb.append(c);
        }
        return sb.toString();
    }

    private static Context getSystemContext() throws Exception {
        if (Looper.myLooper() == null) Looper.prepareMainLooper();
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object thread = at.getMethod("systemMain").invoke(null);
        return (Context) at.getMethod("getSystemContext").invoke(thread);
    }

    private static Object makeAttr() throws Exception {
        int uid = android.os.Process.myUid();
        String pkg = (uid == 0) ? "android" : "com.android.shell";
        Class<?> bCls = Class.forName("android.content.AttributionSource$Builder");
        Object builder = bCls.getConstructor(int.class).newInstance(uid);
        bCls.getMethod("setPackageName", String.class).invoke(builder, pkg);
        return bCls.getMethod("build").invoke(builder);
    }

    private static Object[] getBinderHandles() throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder b = (IBinder) sm.getMethod("getService", String.class).invoke(null, "bluetooth_manager");
        if (b == null) return new Object[]{null, null};
        Object ibm = Class.forName("android.bluetooth.IBluetoothManager$Stub")
            .getMethod("asInterface", IBinder.class).invoke(null, b);
        Class<?> cbCls = Class.forName("android.bluetooth.IBluetoothManagerCallback");
        Object dummyCb = Proxy.newProxyInstance(
            cbCls.getClassLoader(), new Class<?>[]{cbCls},
            (p, m, a) -> "asBinder".equals(m.getName()) ? b : null
        );
        IBinder ibBinder = (IBinder) ibm.getClass().getMethod("registerAdapter", cbCls).invoke(ibm, dummyCb);
        Object ib = (ibBinder == null) ? null :
            Class.forName("android.bluetooth.IBluetooth$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, ibBinder);
        return new Object[]{ibm, ib};
    }

    private static BluetoothDevice devFromMac(String mac) throws Exception {
        String upper = mac.trim().toUpperCase();
        try {
            BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
            if (ad != null) return ad.getRemoteDevice(upper);
        } catch (Throwable ignored) {}
        Constructor<BluetoothDevice> ctor = BluetoothDevice.class.getDeclaredConstructor(String.class);
        ctor.setAccessible(true);
        return ctor.newInstance(upper);
    }

    private static String remoteName(Object ib, BluetoothDevice dev, Object attr) {
        try {
            Object n = ib.getClass().getMethod("getRemoteName", BluetoothDevice.class, AttributionSource.class)
                .invoke(ib, dev, attr);
            if (n != null && !n.toString().trim().isEmpty()) return n.toString().trim();
        } catch (Throwable ignored) {}
        return dev.getAddress();
    }

    private static boolean isConnected(Object ib, BluetoothDevice dev, Object attr) {
        try {
            Object st = ib.getClass().getMethod("getConnectionState", BluetoothDevice.class, AttributionSource.class)
                .invoke(ib, dev, attr);
            return (st instanceof Integer) && ((Integer) st) > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void recordDevice(
        Map<String, String> names,
        Map<String, Integer> rssis,
        Map<String, Boolean> bonded,
        String mac,
        String name,
        int rssi
    ) {
        if (mac == null || mac.isEmpty() || "00:00:00:00:00:00".equals(mac)) return;
        String cleanName = (name != null && !name.trim().isEmpty()) ? name.trim() : mac;
        synchronized (names) {
            String prev = names.get(mac);
            if (prev == null || (prev.equals(mac) && !cleanName.equals(mac))) {
                names.put(mac, cleanName);
            }
            if (rssi != 0) rssis.put(mac, rssi);
            else if (!rssis.containsKey(mac)) rssis.put(mac, 0);
            if (!bonded.containsKey(mac)) bonded.put(mac, false);
        }
    }

    @SuppressWarnings("unchecked")
    private static void printStatus(Object ibm, Object ib, Object attr) {
        boolean on = false;
        String name = "";
        String addr = "";
        StringBuilder sb = new StringBuilder();
        try {
            if (ibm != null) {
                Object st = ibm.getClass().getMethod("getState").invoke(ibm);
                on = (st instanceof Integer) && ((Integer) st) == 12;
                Object n = ibm.getClass().getMethod("getName", AttributionSource.class).invoke(ibm, attr);
                if (n != null) name = n.toString();
                Object a = ibm.getClass().getMethod("getAddress", AttributionSource.class).invoke(ibm, attr);
                if (a != null) addr = a.toString();
            }
        } catch (Throwable t) {
            System.out.println("{\"on\":false,\"error\":\"" + jsonEsc(t.toString()) + "\",\"bonded\":[]}");
            return;
        }
        sb.append("{\"on\":").append(on)
          .append(",\"name\":\"").append(jsonEsc(name)).append("\"")
          .append(",\"address\":\"").append(jsonEsc(addr)).append("\"")
          .append(",\"bonded\":[");
        if (on && ib != null) {
            try {
                List<BluetoothDevice> devs = (List<BluetoothDevice>) ib.getClass()
                    .getMethod("getBondedDevices", AttributionSource.class).invoke(ib, attr);
                boolean first = true;
                if (devs != null) {
                    for (BluetoothDevice d : devs) {
                        if (!first) sb.append(',');
                        first = false;
                        sb.append("{\"name\":\"").append(jsonEsc(remoteName(ib, d, attr)))
                          .append("\",\"mac\":\"").append(jsonEsc(d.getAddress()))
                          .append("\",\"connected\":").append(isConnected(ib, d, attr)).append('}');
                    }
                }
            } catch (Throwable t) {
                sb.append("],\"error\":\"").append(jsonEsc(t.toString())).append("\"}");
                System.out.println(sb.toString());
                return;
            }
        }
        sb.append("]}");
        System.out.println(sb.toString());
    }

    @SuppressWarnings("unchecked")
    private static void doScan(Context ctx, Object ibm, Object ib, Object attr, int secs) throws Exception {
        final Map<String, String> names = new LinkedHashMap<>();
        final Map<String, Integer> rssis = new LinkedHashMap<>();
        final Map<String, Boolean> bonded = new LinkedHashMap<>();

        if (ib == null) {
            System.out.println("{\"on\":false,\"devices\":[]}");
            return;
        }
        try {
            List<BluetoothDevice> bdevs = (List<BluetoothDevice>) ib.getClass()
                .getMethod("getBondedDevices", AttributionSource.class).invoke(ib, attr);
            if (bdevs != null) {
                for (BluetoothDevice d : bdevs) {
                    names.put(d.getAddress(), remoteName(ib, d, attr));
                    rssis.put(d.getAddress(), 0);
                    bonded.put(d.getAddress(), true);
                }
            }
        } catch (Throwable ignored) {}

        // 1. Classic BT discovery receiver (uses RECEIVER_EXPORTED=2 on Android 14+)
        BroadcastReceiver rx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                if (!BluetoothDevice.ACTION_FOUND.equals(intent.getAction())) return;
                try {
                    BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    short rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, (short) 0);
                    String extraName = intent.getStringExtra(BluetoothDevice.EXTRA_NAME);
                    if (d == null) return;
                    String nm = (extraName != null && !extraName.trim().isEmpty())
                        ? extraName.trim() : remoteName(ib, d, attr);
                    recordDevice(names, rssis, bonded, d.getAddress(), nm, (int) rssi);
                } catch (Throwable ignored) {}
            }
        };
        boolean reg = false;
        boolean started = false;
        try {
            IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_FOUND);
            try {
                ctx.registerReceiver(rx, filter, 2 /* Context.RECEIVER_EXPORTED */);
            } catch (Throwable t) {
                ctx.registerReceiver(rx, filter);
            }
            reg = true;
            started = Boolean.TRUE.equals(ib.getClass()
                .getMethod("startDiscovery", AttributionSource.class).invoke(ib, attr));
        } catch (Throwable ignored) {}

        // 2. Direct Android 16 IBluetoothScan Binder callback (bypasses null getDefaultAdapter())
        Object scanI = null;
        final int[] scannerId = {-1};
        try {
            IBinder scanB = (IBinder) ib.getClass().getMethod("getBluetoothScan").invoke(ib);
            if (scanB != null) {
                final Object scanObj = Class.forName("android.bluetooth.IBluetoothScan$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, scanB);
                scanI = scanObj;
                Class<?> iscCls = Class.forName("android.bluetooth.le.IScannerCallback");
                Class<?> iscStub = Class.forName("android.bluetooth.le.IScannerCallback$Stub");
                int txReg = 1, txRes = 2, txBatch = 3;
                for (Field f : iscStub.getDeclaredFields()) {
                    f.setAccessible(true);
                    String fn = f.getName();
                    if (fn.contains("onScannerRegistered")) txReg = f.getInt(null);
                    else if (fn.contains("onScanResult")) txRes = f.getInt(null);
                    else if (fn.contains("onBatchScanResults")) txBatch = f.getInt(null);
                }
                final int cReg = txReg, cRes = txRes, cBatch = txBatch;
                Binder rawCb = new Binder() {
                    @Override
                    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                        try {
                            if (code == INTERFACE_TRANSACTION) {
                                reply.writeString("android.bluetooth.le.IScannerCallback");
                                return true;
                            }
                            data.enforceInterface("android.bluetooth.le.IScannerCallback");
                            if (code == cReg) {
                                int status = data.readInt();
                                int sid = data.readInt();
                                scannerId[0] = sid;
                                if (status == 0 && sid > 0) {
                                    ScanSettings ss = new ScanSettings.Builder()
                                        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
                                    scanObj.getClass().getMethod(
                                        "startScan", int.class, ScanSettings.class, List.class, AttributionSource.class
                                    ).invoke(scanObj, sid, ss, Collections.emptyList(), attr);
                                }
                            } else if (code == cRes) {
                                if (data.readInt() != 0) {
                                    ScanResult sr = ScanResult.CREATOR.createFromParcel(data);
                                    if (sr != null && sr.getDevice() != null) {
                                        String rn = (sr.getScanRecord() != null) ? sr.getScanRecord().getDeviceName() : null;
                                        String nm = (rn != null && !rn.trim().isEmpty())
                                            ? rn.trim() : remoteName(ib, sr.getDevice(), attr);
                                        recordDevice(names, rssis, bonded, sr.getDevice().getAddress(), nm, sr.getRssi());
                                    }
                                }
                            } else if (code == cBatch) {
                                List<ScanResult> list = data.createTypedArrayList(ScanResult.CREATOR);
                                if (list != null) {
                                    for (ScanResult sr : list) {
                                        if (sr != null && sr.getDevice() != null) {
                                            String rn = (sr.getScanRecord() != null) ? sr.getScanRecord().getDeviceName() : null;
                                            String nm = (rn != null && !rn.trim().isEmpty())
                                                ? rn.trim() : remoteName(ib, sr.getDevice(), attr);
                                            recordDevice(names, rssis, bonded, sr.getDevice().getAddress(), nm, sr.getRssi());
                                        }
                                    }
                                }
                            }
                        } catch (Throwable ignored) {}
                        return true;
                    }
                };
                Object iscProxy = iscStub.getMethod("asInterface", IBinder.class).invoke(null, rawCb);
                scanObj.getClass().getMethod("registerScanner", iscCls, WorkSource.class, AttributionSource.class)
                    .invoke(scanObj, iscProxy, null, attr);
            }
        } catch (Throwable ignored) {}

        final Object scanIFinal = scanI;
        final boolean regFinal = reg;
        final boolean startedFinal = started;
        Runnable finish = () -> {
            try {
                if (scanIFinal != null && scannerId[0] > 0) {
                    scanIFinal.getClass().getMethod("stopScan", int.class, AttributionSource.class)
                        .invoke(scanIFinal, scannerId[0], attr);
                    scanIFinal.getClass().getMethod("unregisterScanner", int.class, AttributionSource.class)
                        .invoke(scanIFinal, scannerId[0], attr);
                }
            } catch (Throwable ignored) {}
            try { ib.getClass().getMethod("cancelDiscovery", AttributionSource.class).invoke(ib, attr); } catch (Throwable ignored) {}
            try { if (regFinal) ctx.unregisterReceiver(rx); } catch (Throwable ignored) {}

            List<Map.Entry<String, String>> entries;
            synchronized (names) {
                entries = new ArrayList<>(names.entrySet());
            }
            // Sort: bonded first, then named devices before raw MACs, then strongest RSSI
            entries.sort((a, b) -> {
                boolean ba = Boolean.TRUE.equals(bonded.get(a.getKey()));
                boolean bb = Boolean.TRUE.equals(bonded.get(b.getKey()));
                if (ba != bb) return ba ? -1 : 1;
                boolean na = !a.getValue().equalsIgnoreCase(a.getKey());
                boolean nb = !b.getValue().equalsIgnoreCase(b.getKey());
                if (na != nb) return na ? -1 : 1;
                int ra = rssis.getOrDefault(a.getKey(), -127);
                int rb = rssis.getOrDefault(b.getKey(), -127);
                return Integer.compare(rb, ra);
            });

            StringBuilder sb = new StringBuilder();
            sb.append("{\"on\":true,\"started\":").append(startedFinal).append(",\"devices\":[");
            boolean first = true;
            for (Map.Entry<String, String> e : entries) {
                if (!first) sb.append(',');
                first = false;
                String mac = e.getKey();
                sb.append("{\"name\":\"").append(jsonEsc(e.getValue()))
                  .append("\",\"mac\":\"").append(jsonEsc(mac))
                  .append("\",\"rssi\":").append(rssis.getOrDefault(mac, 0))
                  .append(",\"bonded\":").append(Boolean.TRUE.equals(bonded.get(mac))).append('}');
            }
            sb.append("]}");
            System.out.println(sb.toString());
            System.exit(0);
        };
        final Looper looper = Looper.myLooper();
        if (looper != null) {
            new Handler(looper).postDelayed(finish, secs * 1000L);
            Looper.loop();
        } else {
            Thread.sleep(secs * 1000L);
            finish.run();
        }
    }

    public static void main(String[] args) {
        try {
            String cmd = (args.length > 0) ? args[0] : "bt_status";
            Context ctx = getSystemContext();
            Object attr = makeAttr();
            Object[] h = getBinderHandles();
            Object ibm = h[0];
            Object ib = h[1];
            switch (cmd) {
                case "bt_status":
                    printStatus(ibm, ib, attr);
                    break;
                case "bt_scan":
                    int secs = (args.length > 1) ? Integer.parseInt(args[1]) : 6;
                    doScan(ctx, ibm, ib, attr, Math.max(2, Math.min(12, secs)));
                    break;
                case "bt_connect":
                    if (args.length < 2 || ib == null) { System.out.println("{\"ok\":false}"); return; }
                    Object cr = ib.getClass().getMethod("connectAllEnabledProfiles", BluetoothDevice.class, AttributionSource.class)
                        .invoke(ib, devFromMac(args[1]), attr);
                    System.out.println("{\"ok\":true,\"code\":" + cr + "}");
                    break;
                case "bt_disconnect":
                    if (args.length < 2 || ib == null) { System.out.println("{\"ok\":false}"); return; }
                    Object dr = ib.getClass().getMethod("disconnectAllEnabledProfiles", BluetoothDevice.class, AttributionSource.class)
                        .invoke(ib, devFromMac(args[1]), attr);
                    System.out.println("{\"ok\":true,\"code\":" + dr + "}");
                    break;
                case "bt_pair":
                    if (args.length < 2 || ib == null) { System.out.println("{\"ok\":false}"); return; }
                    Class<?> oob = Class.forName("android.bluetooth.OobData");
                    Object pr = ib.getClass().getMethod("createBond", BluetoothDevice.class, int.class, oob, oob, AttributionSource.class)
                        .invoke(ib, devFromMac(args[1]), 0 /* TRANSPORT_AUTO */, null, null, attr);
                    System.out.println("{\"ok\":" + Boolean.TRUE.equals(pr) + "}");
                    break;
                case "bt_unpair":
                    if (args.length < 2 || ib == null) { System.out.println("{\"ok\":false}"); return; }
                    Object ur = ib.getClass().getMethod("removeBond", BluetoothDevice.class, AttributionSource.class)
                        .invoke(ib, devFromMac(args[1]), attr);
                    System.out.println("{\"ok\":" + Boolean.TRUE.equals(ur) + "}");
                    break;
                default:
                    System.out.println("{\"error\":\"unknown command\"}");
            }
        } catch (Throwable t) {
            System.out.println("{\"error\":\"" + jsonEsc(t.toString()) + "\"}");
        }
        System.exit(0);
    }
}
