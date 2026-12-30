import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.ScanRecord;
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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * UbroidBridge: Direct IBluetoothManager / IBluetooth / IBluetoothScan Binder bridge for Android 16.
 * Scans Classic BT + BLE with full AD Local Name parsing, device alias, class/kind labeling,
 * and silent Pair/Connect/Disconnect/Unpair with zero Android UI popups.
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
        String pkg = (uid == 0 || uid == 1000) ? "android" : "com.android.shell";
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

    private static String parseAdName(byte[] raw) {
        if (raw == null || raw.length < 2) return null;
        int i = 0;
        String shortName = null;
        while (i < raw.length) {
            int len = raw[i] & 0xFF;
            if (len == 0 || i + len >= raw.length) break;
            int type = raw[i + 1] & 0xFF;
            if (type == 0x09 && len > 1) { // Complete Local Name
                String s = new String(raw, i + 2, len - 1, StandardCharsets.UTF_8).trim();
                if (!s.isEmpty()) return s;
            } else if (type == 0x08 && len > 1 && shortName == null) { // Shortened Local Name
                String s = new String(raw, i + 2, len - 1, StandardCharsets.UTF_8).trim();
                if (!s.isEmpty()) shortName = s;
            }
            i += len + 1;
        }
        return shortName;
    }

    private static String remoteName(Object ib, BluetoothDevice dev, Object attr) {
        try {
            Object alias = ib.getClass().getMethod("getRemoteAlias", BluetoothDevice.class, AttributionSource.class)
                .invoke(ib, dev, attr);
            if (alias != null && !alias.toString().trim().isEmpty()) return alias.toString().trim();
        } catch (Throwable ignored) {}
        try {
            Object n = ib.getClass().getMethod("getRemoteName", BluetoothDevice.class, AttributionSource.class)
                .invoke(ib, dev, attr);
            if (n != null && !n.toString().trim().isEmpty()) return n.toString().trim();
        } catch (Throwable ignored) {}
        return "";
    }

    private static String deviceKind(Object ib, BluetoothDevice dev, Object attr, BluetoothClass bc, String fallback) {
        try {
            if (bc == null) {
                Object c = ib.getClass().getMethod("getRemoteClass", BluetoothDevice.class, AttributionSource.class)
                    .invoke(ib, dev, attr);
                if (c instanceof Integer && (Integer) c != 0) {
                    bc = null;
                    int major = ((Integer) c) & 0x1F00;
                    if (major == 0x0400) return "audio";
                    if (major == 0x0200) return "phone";
                    if (major == 0x0100) return "computer";
                    if (major == 0x0500) return "peripheral";
                    if (major == 0x0700) return "wearable";
                }
            }
            if (bc != null) {
                int major = bc.getMajorDeviceClass();
                if (major == BluetoothClass.Device.Major.AUDIO_VIDEO) return "audio";
                if (major == BluetoothClass.Device.Major.PHONE) return "phone";
                if (major == BluetoothClass.Device.Major.COMPUTER) return "computer";
                if (major == BluetoothClass.Device.Major.PERIPHERAL) return "peripheral";
                if (major == BluetoothClass.Device.Major.WEARABLE) return "wearable";
            }
        } catch (Throwable ignored) {}
        return fallback;
    }

    /**
     * MIUI/HyperOS logs the full unredacted MAC of every remote device. Earbuds advertise on BLE with a
     * different (random) address than their Classic BR/EDR one, and the Classic address never reaches
     * our callbacks, so pull it from the stack log for this scan window only.
     */
    private static void addClassicFromLog(String sinceTs, Map<String, String> names, Map<String, Integer> rssis,
                                          Map<String, Boolean> bonded, Map<String, String> kinds) {
        try {
            Process p = new ProcessBuilder("logcat", "-d", "-v", "brief", "-T", sinceTs,
                "HyperRemoteDevicesAdapter:D", "*:S").redirectErrorStream(true).start();
            java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
            java.util.regex.Pattern pat = java.util.regex.Pattern.compile(
                "Remote device name is: (.+?) type = (\\d+) ([0-9A-Fa-f:]{17})");
            Map<String, String> logNames = new LinkedHashMap<>();
            String line;
            while ((line = br.readLine()) != null) {
                java.util.regex.Matcher m = pat.matcher(line);
                if (m.find()) logNames.put(m.group(3).toUpperCase(), m.group(1).trim());
            }
            p.destroy();
            synchronized (names) {
                java.util.Set<String> classicNames = new java.util.HashSet<>();
                for (Map.Entry<String, String> e : logNames.entrySet()) {
                    if (!names.containsKey(e.getKey())) {
                        names.put(e.getKey(), e.getValue());
                        kinds.put(e.getKey(), "audio");
                        if (!rssis.containsKey(e.getKey())) rssis.put(e.getKey(), 0);
                        bonded.put(e.getKey(), false);
                        classicNames.add(e.getValue());
                    }
                }
                // A name that has a Classic address is the same physical device: hide its BLE twin.
                java.util.Iterator<Map.Entry<String, String>> it = names.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, String> e = it.next();
                    if (classicNames.contains(e.getValue()) && "ble".equals(kinds.get(e.getKey()))) {
                        it.remove();
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    /** Create the bond, then answer the PIN / numeric-comparison request ourselves (no Android dialog). */
    private static String pairAndConfirm(Object ib, BluetoothDevice dev, Object attr) throws Exception {
        Class<?> oob = Class.forName("android.bluetooth.OobData");
        Object started = ib.getClass().getMethod("createBond", BluetoothDevice.class, int.class, oob, oob, AttributionSource.class)
            .invoke(ib, dev, 0, null, null, attr);
        if (!Boolean.TRUE.equals(started)) return "{\"ok\":false,\"state\":\"rejected\"}";
        byte[] pin = "0000".getBytes(StandardCharsets.UTF_8);
        int state = 11;
        for (int i = 0; i < 40; i++) { // up to ~20 s
            try { Thread.sleep(500); } catch (InterruptedException ignored) {}
            try {
                Object s = ib.getClass().getMethod("getBondState", BluetoothDevice.class, AttributionSource.class).invoke(ib, dev, attr);
                if (s instanceof Integer) state = (Integer) s;
            } catch (Throwable ignored) {}
            if (state == 12) break;
            if (state == 10 && i > 2) break;
            try {
                ib.getClass().getMethod("setPairingConfirmation", BluetoothDevice.class, boolean.class, AttributionSource.class)
                    .invoke(ib, dev, true, attr);
            } catch (Throwable ignored) {}
            try {
                ib.getClass().getMethod("setPin", BluetoothDevice.class, boolean.class, int.class, byte[].class, AttributionSource.class)
                    .invoke(ib, dev, true, pin.length, pin, attr);
            } catch (Throwable ignored) {}
        }
        if (state == 12) {
            try {
                ib.getClass().getMethod("connectAllEnabledProfiles", BluetoothDevice.class, AttributionSource.class).invoke(ib, dev, attr);
            } catch (Throwable ignored) {}
        }
        return "{\"ok\":" + (state == 12) + ",\"state\":\"" + (state == 12 ? "bonded" : state == 11 ? "bonding" : "failed") + "\"}";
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
        Map<String, String> kinds,
        String mac,
        String name,
        int rssi,
        String kind
    ) {
        if (mac == null || mac.isEmpty() || "00:00:00:00:00:00".equals(mac)) return;
        String cleanName = (name != null) ? name.trim() : "";
        boolean hasRealName = !cleanName.isEmpty() && !cleanName.equalsIgnoreCase(mac);
        synchronized (names) {
            String prev = names.get(mac);
            if (prev == null || (prev.equalsIgnoreCase(mac) && hasRealName)) {
                names.put(mac, hasRealName ? cleanName : mac);
            }
            if (rssi != 0) rssis.put(mac, rssi);
            else if (!rssis.containsKey(mac)) rssis.put(mac, 0);
            if (!bonded.containsKey(mac)) bonded.put(mac, false);
            String pk = kinds.get(mac);
            if (pk == null || ("ble".equals(pk) && !"ble".equals(kind)) || ("unknown".equals(pk) && !"unknown".equals(kind))) {
                kinds.put(mac, kind);
            }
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
                        String rn = remoteName(ib, d, attr);
                        String kind = deviceKind(ib, d, attr, null, "classic");
                        sb.append("{\"name\":\"").append(jsonEsc(rn.isEmpty() ? d.getAddress() : rn))
                          .append("\",\"mac\":\"").append(jsonEsc(d.getAddress()))
                          .append("\",\"kind\":\"").append(jsonEsc(kind))
                          .append("\",\"named\":").append(!rn.isEmpty())
                          .append(",\"connected\":").append(isConnected(ib, d, attr)).append('}');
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
        final Map<String, String> kinds = new LinkedHashMap<>();

        if (ib == null) {
            System.out.println("{\"on\":false,\"devices\":[]}");
            return;
        }
        try {
            List<BluetoothDevice> bdevs = (List<BluetoothDevice>) ib.getClass()
                .getMethod("getBondedDevices", AttributionSource.class).invoke(ib, attr);
            if (bdevs != null) {
                for (BluetoothDevice d : bdevs) {
                    String rn = remoteName(ib, d, attr);
                    names.put(d.getAddress(), rn.isEmpty() ? d.getAddress() : rn);
                    rssis.put(d.getAddress(), 0);
                    bonded.put(d.getAddress(), true);
                    kinds.put(d.getAddress(), deviceKind(ib, d, attr, null, "classic"));
                }
            }
        } catch (Throwable ignored) {}

        // 1. Classic BT discovery receiver (catches TWS/headphones/speakers/phones in pairing mode)
        BroadcastReceiver rx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                if (!BluetoothDevice.ACTION_FOUND.equals(intent.getAction())) return;
                try {
                    BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    BluetoothClass bc = intent.getParcelableExtra(BluetoothDevice.EXTRA_CLASS);
                    short rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, (short) 0);
                    String extraName = intent.getStringExtra(BluetoothDevice.EXTRA_NAME);
                    if (d == null) return;
                    String nm = (extraName != null && !extraName.trim().isEmpty())
                        ? extraName.trim() : remoteName(ib, d, attr);
                    String kind = deviceKind(ib, d, attr, bc, "classic");
                    recordDevice(names, rssis, bonded, kinds, d.getAddress(), nm, (int) rssi, kind);
                } catch (Throwable ignored) {}
            }
        };
        boolean reg = false;
        boolean started = false;
        try {
            IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_FOUND);
            try {
                ctx.registerReceiver(rx, filter, 2 /* RECEIVER_EXPORTED */);
            } catch (Throwable t) {
                ctx.registerReceiver(rx, filter);
            }
            reg = true;
            started = Boolean.TRUE.equals(ib.getClass()
                .getMethod("startDiscovery", AttributionSource.class).invoke(ib, attr));
        } catch (Throwable ignored) {}

        // 2. Direct Android 16 IBluetoothScan Binder callback (BLE + AD Local Name parsing)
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
                final Runnable[] handleSr = new Runnable[1];
                Binder rawCb = new Binder() {
                    private void addResult(ScanResult sr) {
                        if (sr == null || sr.getDevice() == null) return;
                        BluetoothDevice d = sr.getDevice();
                        ScanRecord rec = sr.getScanRecord();
                        String nm = (rec != null) ? rec.getDeviceName() : null;
                        if ((nm == null || nm.trim().isEmpty()) && rec != null) {
                            nm = parseAdName(rec.getBytes());
                        }
                        if (nm == null || nm.trim().isEmpty()) {
                            nm = remoteName(ib, d, attr);
                        }
                        String kind = deviceKind(ib, d, attr, null, "ble");
                        recordDevice(names, rssis, bonded, kinds, d.getAddress(), nm, sr.getRssi(), kind);
                    }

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
                                if (data.readInt() != 0) addResult(ScanResult.CREATOR.createFromParcel(data));
                            } else if (code == cBatch) {
                                List<ScanResult> list = data.createTypedArrayList(ScanResult.CREATOR);
                                if (list != null) for (ScanResult sr : list) addResult(sr);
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

        final String sinceTs = new java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(new java.util.Date());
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

            addClassicFromLog(sinceTs, names, rssis, bonded, kinds);
            List<Map.Entry<String, String>> entries;
            synchronized (names) {
                entries = new ArrayList<>(names.entrySet());
            }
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
                String nm = e.getValue();
                boolean named = !nm.equalsIgnoreCase(mac);
                sb.append("{\"name\":\"").append(jsonEsc(nm))
                  .append("\",\"mac\":\"").append(jsonEsc(mac))
                  .append("\",\"kind\":\"").append(jsonEsc(kinds.getOrDefault(mac, "ble")))
                  .append("\",\"named\":").append(named)
                  .append(",\"rssi\":").append(rssis.getOrDefault(mac, 0))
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
                    int secs = (args.length > 1) ? Integer.parseInt(args[1]) : 8;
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
                    System.out.println(pairAndConfirm(ib, devFromMac(args[1]), attr));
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
            Throwable cause = (t.getCause() != null) ? t.getCause() : t;
            System.out.println("{\"error\":\"" + jsonEsc(cause.toString()) + "\"}");
        }
        System.exit(0);
    }
}
