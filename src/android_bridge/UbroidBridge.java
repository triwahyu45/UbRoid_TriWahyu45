import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.AttributionSource;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.IBinder;
import android.os.Looper;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * UbroidBridge: Direct IBluetoothManager / IBluetooth Binder bridge for Android 16.
 * Allows Ubuntu GTK3 dialog-bluetooth to list, scan, pair, connect, disconnect, and
 * unpair Bluetooth devices silently in Android background with zero Android UI popups.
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

        BroadcastReceiver rx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                if (!BluetoothDevice.ACTION_FOUND.equals(intent.getAction())) return;
                try {
                    BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    short rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, (short) 0);
                    if (d == null) return;
                    String mac = d.getAddress();
                    String nm = remoteName(ib, d, attr);
                    synchronized (names) {
                        if (!names.containsKey(mac) || (names.get(mac).equals(mac) && !nm.equals(mac))) {
                            names.put(mac, nm);
                        }
                        rssis.put(mac, (int) rssi);
                        if (!bonded.containsKey(mac)) bonded.put(mac, false);
                    }
                } catch (Throwable ignored) {}
            }
        };
        boolean reg = false;
        boolean started = false;
        try {
            ctx.registerReceiver(rx, new IntentFilter(BluetoothDevice.ACTION_FOUND));
            reg = true;
            started = Boolean.TRUE.equals(ib.getClass()
                .getMethod("startDiscovery", AttributionSource.class).invoke(ib, attr));
        } catch (Throwable ignored) {}

        // Also run BLE scanner via BluetoothAdapter if available
        android.bluetooth.le.BluetoothLeScanner ble = null;
        android.bluetooth.le.ScanCallback bleCb = null;
        try {
            BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
            if (ad != null) {
                ble = ad.getBluetoothLeScanner();
                if (ble != null) {
                    bleCb = new android.bluetooth.le.ScanCallback() {
                        @Override
                        public void onScanResult(int t, android.bluetooth.le.ScanResult res) {
                            try {
                                BluetoothDevice d = res.getDevice();
                                if (d == null) return;
                                String mac = d.getAddress();
                                String nm = remoteName(ib, d, attr);
                                synchronized (names) {
                                    if (!names.containsKey(mac) || (names.get(mac).equals(mac) && !nm.equals(mac))) {
                                        names.put(mac, nm);
                                    }
                                    rssis.put(mac, res.getRssi());
                                    if (!bonded.containsKey(mac)) bonded.put(mac, false);
                                }
                            } catch (Throwable ignored) {}
                        }
                    };
                    ble.startScan(bleCb);
                }
            }
        } catch (Throwable ignored) {}

        final android.bluetooth.le.BluetoothLeScanner bleFinal = ble;
        final android.bluetooth.le.ScanCallback bleCbFinal = bleCb;
        final boolean regFinal = reg;
        final boolean startedFinal = started;
        Runnable finish = () -> {
            try { if (bleFinal != null && bleCbFinal != null) bleFinal.stopScan(bleCbFinal); } catch (Throwable ignored) {}
            try { ib.getClass().getMethod("cancelDiscovery", AttributionSource.class).invoke(ib, attr); } catch (Throwable ignored) {}
            try { if (regFinal) ctx.unregisterReceiver(rx); } catch (Throwable ignored) {}
            StringBuilder sb = new StringBuilder();
            sb.append("{\"on\":true,\"started\":").append(startedFinal).append(",\"devices\":[");
            boolean first = true;
            synchronized (names) {
                for (Map.Entry<String, String> e : names.entrySet()) {
                    if (!first) sb.append(',');
                    first = false;
                    String mac = e.getKey();
                    sb.append("{\"name\":\"").append(jsonEsc(e.getValue()))
                      .append("\",\"mac\":\"").append(jsonEsc(mac))
                      .append("\",\"rssi\":").append(rssis.getOrDefault(mac, 0))
                      .append(",\"bonded\":").append(Boolean.TRUE.equals(bonded.get(mac))).append('}');
                }
            }
            sb.append("]}");
            System.out.println(sb.toString());
            System.exit(0);
        };
        final Looper looper = Looper.myLooper();
        if (looper != null) {
            new android.os.Handler(looper).postDelayed(finish, secs * 1000L);
            Looper.loop();
        } else {
            Thread.sleep(secs * 1000L);
            finish.run();
        }
    }

    private static BluetoothDevice devFromMac(String mac) {
        return BluetoothAdapter.getDefaultAdapter().getRemoteDevice(mac.toUpperCase());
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
                    int secs = (args.length > 1) ? Integer.parseInt(args[1]) : 5;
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
