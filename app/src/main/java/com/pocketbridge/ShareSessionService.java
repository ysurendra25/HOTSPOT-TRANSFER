package com.pocketbridge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.LinkProperties;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.content.pm.ServiceInfo;

import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

public final class ShareSessionService extends Service {
    public static final String ACTION_START = "com.pocketbridge.START";
    public static final String ACTION_START_WIFI = "com.pocketbridge.START_WIFI";
    public static final String ACTION_START_HOTSPOT = "com.pocketbridge.START_HOTSPOT";
    public static final String ACTION_STOP = "com.pocketbridge.STOP";
    public static final String ACTION_QUERY = "com.pocketbridge.QUERY";
    public static final String ACTION_STATUS = "com.pocketbridge.STATUS";
    public static final String EXTRA_STATUS = "status";
    public static final String EXTRA_SSID = "ssid";
    public static final String EXTRA_PASSWORD = "password";
    public static final String EXTRA_URL = "url";
    public static final String EXTRA_CODE = "code";
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_ALT = "alternates";
    public static final String EXTRA_DIAG = "diagnostics";
    private static final String CHANNEL_ID = "pocketbridge_share";
    private static final int NOTIFICATION_ID = 1201;
    private static final String MODE_WIFI = "Wi-Fi network";
    private static final String MODE_HOTSPOT = "Phone hotspot";
    private static final String WIFI_PASSWORD_HINT = "Use your usual Wi-Fi password on the laptop, if asked";
    private static final String HOTSPOT_PASSWORD_HINT = "Keep the laptop on that same Wi-Fi";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private WifiManager.LocalOnlyHotspotReservation reservation;
    private MediaHttpServer server;
    private MdnsResponder mdns;
    private WifiManager.MulticastLock multicastLock;
    private String currentSsid;
    private String currentPassword;
    private String currentUrl;
    private String currentCode;
    private String currentMode;
    private String currentAlt = "";
    private String currentDiag = "";
    private boolean starting;
    /** True when we serve without owning a local-only hotspot. */
    private boolean usingFallback;

    /** One IPv4 address on this phone, with the interface it came from. */
    private static final class Addr {
        final String ip;
        final String name;
        Addr(String ip, String name) { this.ip = ip; this.name = name; }
    }

    @Override public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    private boolean sessionActive() {
        return reservation != null || usingFallback;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_QUERY : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopSession();
            return START_NOT_STICKY;
        }
        if (ACTION_QUERY.equals(action)) {
            String status = sessionActive()
                    ? "Sharing over " + (currentMode == null ? "the local network" : currentMode.toLowerCase(Locale.ROOT))
                    : starting ? "Starting…" : "No share is active. Pick a mode to begin.";
            publish(status, currentSsid, currentPassword, currentUrl, currentCode, currentMode, currentAlt, currentDiag);
            // stopSelf(startId) only stops if no newer command arrived, so a status
            // query can never kill a share that started a moment later.
            if (!sessionActive() && !starting) stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (ACTION_START_WIFI.equals(action)) {
            if (!sessionActive() && !starting) startWifiSession();
            return START_STICKY;
        }
        if (ACTION_START_HOTSPOT.equals(action) || ACTION_START.equals(action)) {
            if (!sessionActive() && !starting) startHotspotSession();
            return START_STICKY;
        }
        return START_STICKY;
    }

    /**
     * Mode 1: both devices are already on the same Wi-Fi network. No hotspot is
     * created, so this works even on phones that refuse to start one.
     */
    private void startWifiSession() {
        starting = true;
        startForegroundCompat("Starting Wi-Fi sharing…");
        publish("Starting the file server…", null, null, null, null, MODE_WIFI, "", "");
        if (!startServer()) { starting = false; failServer(); return; }
        starting = false;
        usingFallback = true;
        resolveAndPublish(MODE_WIFI, describeWifiNetwork(), WIFI_PASSWORD_HINT,
                "Ready. Keep the laptop on the same Wi-Fi as this phone, open the link, then enter the code.");
    }

    /**
     * Mode 2: create a private local-only hotspot. If Android refuses because the
     * phone's own hotspot is already running, share over that one instead.
     */
    private void startHotspotSession() {
        starting = true;
        startForegroundCompat("Starting private hotspot…");
        publish("Starting the file server…", null, null, null, null, MODE_HOTSPOT, "", "");
        // Bring the server up first so a hotspot problem can never leave us with
        // nothing to show.
        if (!startServer()) { starting = false; failServer(); return; }
        usingFallback = true;
        publish("Starting a local-only hotspot…", null, null, null, null, MODE_HOTSPOT, "", "");
        WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        try {
            wifi.startLocalOnlyHotspot(new WifiManager.LocalOnlyHotspotCallback() {
                @Override public void onStarted(WifiManager.LocalOnlyHotspotReservation value) {
                    reservation = value;
                    starting = false;
                    String ssid = null;
                    String password = null;
                    if (Build.VERSION.SDK_INT >= 30) {
                        android.net.wifi.SoftApConfiguration config = value.getSoftApConfiguration();
                        if (config != null) {
                            ssid = config.getSsid();
                            password = config.getPassphrase();
                        }
                    } else {
                        android.net.wifi.WifiConfiguration config = value.getWifiConfiguration();
                        if (config != null) {
                            ssid = config.SSID;
                            password = config.preSharedKey;
                        }
                    }
                    currentSsid = ssid == null || ssid.isEmpty() ? "PocketBridge" : ssid;
                    currentPassword = password == null || password.isEmpty() ? "See Android Wi-Fi settings" : password;
                    publish("Hotspot ready. Looking up the browser link…", currentSsid, currentPassword, null, null, MODE_HOTSPOT, "", "");
                    findHotspotAddressThenPublish(0);
                }

                @Override public void onStopped() {
                    closeServer();
                    reservation = null;
                    starting = false;
                    currentUrl = null;
                    currentCode = null;
                    publish("The hotspot stopped. Start a new share when ready.", null, null, null, null, null, "", "");
                    stopSelf();
                }

                @Override public void onFailed(int reason) {
                    starting = false;
                    // The server is already running, so share over whatever network
                    // this phone still has instead of showing nothing.
                    String note = reason == WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL
                            ? "Android had no free Wi-Fi channel for a hotspot, so PocketBridge is using the network this phone is already on."
                            : "Android could not create a hotspot (error " + reason + "), so PocketBridge is using the network this phone is already on.";
                    resolveAndPublish(MODE_WIFI, describeWifiNetwork(), WIFI_PASSWORD_HINT,
                            note + " Keep the laptop on the same Wi-Fi, open the link, then enter the code.");
                }
            }, handler);
        } catch (SecurityException | IllegalStateException error) {
            starting = false;
            resolveAndPublish(MODE_WIFI, describeWifiNetwork(), WIFI_PASSWORD_HINT,
                    "Android blocked the hotspot (" + error.getMessage() + "), so PocketBridge is using the network this phone is already on. Keep the laptop on the same Wi-Fi, open the link, then enter the code.");
        }
    }

    /** Starts the HTTP server on every interface. Returns false only on a bind error. */
    private boolean startServer() {
        try {
            closeServer();
            String code = newCode();
            String token = UUID.randomUUID().toString().replace("-", "");
            server = new MediaHttpServer(this, code, token);
            server.start();
            startMdns();
            currentCode = code;
            return true;
        } catch (Exception error) {
            closeServer();
            currentDiag = "bind error: " + error.getMessage();
            return false;
        }
    }

    private void failServer() {
        publish("Could not start the file server on this phone: " + valueOr(currentDiag, "unknown error"), null, null, null, null, null, "", currentDiag);
        stopForegroundCompat();
        stopSelf();
    }

    private void findHotspotAddressThenPublish(int attempt) {
        if (reservation == null) return;
        List<Addr> addresses = allAddresses();
        String accessPoint = pickAccessPoint(addresses);
        if (accessPoint == null && attempt < 18) {
            handler.postDelayed(() -> findHotspotAddressThenPublish(attempt + 1), 700);
            return;
        }
        if (accessPoint == null) {
            // Fall back to any usable address rather than showing no link at all.
            resolveAndPublish(MODE_HOTSPOT, currentSsid, currentPassword,
                    "The hotspot is on, but its address could not be read. Try the links below, or use Wi-Fi mode.");
            return;
        }
        resolveAndPublish(MODE_HOTSPOT, currentSsid, currentPassword,
                "Ready. Connect the laptop to this hotspot, open the link, then enter the code.");
    }

    /**
     * Builds the link, the alternates and a short diagnostics line, then publishes
     * everything so the phone screen is never blank.
     */
    private void resolveAndPublish(String mode, String ssid, String password, String lead) {
        List<Addr> addresses = allAddresses();
        String primary = MODE_HOTSPOT.equals(mode) ? pickAccessPoint(addresses) : pickWifiClient(addresses);
        if (primary == null) primary = pickAny(addresses);
        if (primary == null) {
            currentUrl = null;
            currentSsid = ssid;
            currentPassword = password;
            currentMode = mode;
            currentAlt = "";
            currentDiag = diagnostics(addresses, null);
            publish("No network address found. Connect this phone to Wi-Fi (not mobile data) and try again — the details below show what the phone sees.",
                    ssid, password, null, currentCode, mode, "", currentDiag);
            return;
        }
        List<String> others = new ArrayList<>();
        for (Addr address : addresses) {
            if (!address.ip.equals(primary)) others.add("http://" + address.ip + ":" + MediaHttpServer.PORT);
        }
        currentSsid = ssid;
        currentPassword = password;
        currentMode = mode;
        currentUrl = "http://" + primary + ":" + MediaHttpServer.PORT;
        currentAlt = String.join("\n", others);
        currentDiag = diagnostics(addresses, primary);
        publish(lead, ssid, password, currentUrl, currentCode, mode, currentAlt, currentDiag);
        updateNotification("Link " + primary + ":" + MediaHttpServer.PORT + " · code " + currentCode);
        verifyServer();
    }

    /** Confirms the HTTP server really answers on this phone. */
    private void verifyServer() {
        final String url = currentUrl;
        final String code = currentCode;
        final String mode = currentMode;
        final String ssid = currentSsid;
        final String password = currentPassword;
        final String alt = currentAlt;
        final String diag = currentDiag;
        new Thread(() -> {
            boolean healthy = false;
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL("http://127.0.0.1:" + MediaHttpServer.PORT + "/health").openConnection();
                connection.setConnectTimeout(2500);
                connection.setReadTimeout(2500);
                healthy = connection.getResponseCode() == 200;
            } catch (Exception ignored) {
            } finally {
                if (connection != null) connection.disconnect();
            }
            final boolean ok = healthy;
            handler.post(() -> {
                if (!sessionActive() || currentUrl == null || !currentUrl.equals(url)) return;
                String text = ok
                        ? (MODE_WIFI.equals(mode)
                            ? "Server is running on this phone. If the laptop cannot open the link, the router is probably blocking device-to-device traffic — use Hotspot mode."
                            : "Server is running on this phone. Open the link on the laptop and enter the code.")
                        : "The phone's own server did not answer. Stop the share and start it again.";
                publish(text, ssid, password, url, code, mode, alt, diag);
            });
        }, "PocketBridge-selftest").start();
    }

    private static String newCode() {
        SecureRandom random = new SecureRandom();
        return String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
    }

    /** Real Wi-Fi name when Android allows reading it, else a clear description. */
    private String describeWifiNetwork() {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ConnectivityManager connectivity = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
                for (Network network : connectivity.getAllNetworks()) {
                    android.net.NetworkCapabilities capabilities = connectivity.getNetworkCapabilities(network);
                    if (capabilities == null || !capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) continue;
                    Object info = capabilities.getTransportInfo();
                    if (info instanceof WifiInfo) {
                        String ssid = cleanSsid(((WifiInfo) info).getSSID());
                        if (ssid != null) return ssid;
                    }
                }
            }
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            WifiInfo info = wifi == null ? null : wifi.getConnectionInfo();
            String ssid = cleanSsid(info == null ? null : info.getSSID());
            if (ssid != null) return ssid;
        } catch (Exception ignored) { }
        return Build.VERSION.SDK_INT >= 33
                ? "Allow Nearby Wi-Fi access to show this network name"
                : "Allow location access to show this network name";
    }

    private static String cleanSsid(String value) {
        if (value == null) return null;
        String ssid = value.trim();
        if (ssid.length() > 1 && ssid.startsWith("\"") && ssid.endsWith("\"")) {
            ssid = ssid.substring(1, ssid.length() - 1);
        }
        String lower = ssid.toLowerCase(Locale.ROOT);
        return !ssid.isEmpty() && !lower.contains("unknown") && !"0x".equals(ssid) ? ssid : null;
    }

    /**
     * Every IPv4 address this phone has, gathered three independent ways so a
     * vendor-specific interface name can never leave the list empty.
     */
    private List<Addr> allAddresses() {
        Set<String> seen = new LinkedHashSet<>();
        List<Addr> addresses = new ArrayList<>();

        // 1. Directly from the Wi-Fi service. Works without interface names and
        //    without location permission.
        try {
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            WifiInfo info = wifi == null ? null : wifi.getConnectionInfo();
            int raw = info == null ? 0 : info.getIpAddress();
            if (raw != 0) {
                String ip = String.format(Locale.ROOT, "%d.%d.%d.%d",
                        (raw & 0xff), (raw >> 8) & 0xff, (raw >> 16) & 0xff, (raw >> 24) & 0xff);
                if (!"0.0.0.0".equals(ip) && seen.add(ip)) addresses.add(new Addr(ip, "wifi"));
            }
        } catch (Exception ignored) { }

        // 2. Link properties of every network Android knows about.
        try {
            ConnectivityManager connectivity = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            for (Network network : connectivity.getAllNetworks()) {
                LinkProperties properties = connectivity.getLinkProperties(network);
                if (properties == null) continue;
                String name = properties.getInterfaceName();
                String lowerName = name == null ? "" : name.toLowerCase(Locale.ROOT);
                for (android.net.LinkAddress link : properties.getLinkAddresses()) {
                    if (!(link.getAddress() instanceof Inet4Address)) continue;
                    String ip = link.getAddress().getHostAddress();
                    if (ip.startsWith("127.") || !seen.add(ip)) continue;
                    addresses.add(new Addr(ip, lowerName));
                }
            }
        } catch (Exception ignored) { }

        // 3. Raw interface scan.
        try {
            for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!network.isUp() || network.isLoopback()) continue;
                String name = network.getName() == null ? "" : network.getName().toLowerCase(Locale.ROOT);
                for (InetAddress address : Collections.list(network.getInetAddresses())) {
                    if (!(address instanceof Inet4Address)) continue;
                    String ip = address.getHostAddress();
                    if (ip.startsWith("127.") || !seen.add(ip)) continue;
                    addresses.add(new Addr(ip, name));
                }
            }
        } catch (Exception ignored) { }

        return addresses;
    }

    private String pickAccessPoint(List<Addr> addresses) {
        String byName = null;
        String bySuffix = null;
        for (Addr address : addresses) {
            if (isCellularInterface(address.name) || isVpnInterface(address.name)) continue;
            if (address.ip.endsWith(".1")) {
                if (isAccessPointInterface(address.name)) return address.ip;
                if (bySuffix == null) bySuffix = address.ip;
            }
            if (isAccessPointInterface(address.name) && byName == null) byName = address.ip;
        }
        return byName != null ? byName : bySuffix;
    }

    private String pickWifiClient(List<Addr> addresses) {
        String byName = null;
        for (Addr address : addresses) {
            if (isCellularInterface(address.name) || isVpnInterface(address.name)) continue;
            if (isAccessPointInterface(address.name)) continue;
            if (address.name.startsWith("wlan") || address.name.startsWith("wifi") || "wifi".equals(address.name)) {
                if (byName == null) byName = address.ip;
            }
        }
        if (byName != null) return byName;
        // No Wi-Fi client address: the phone's own hotspot may already be on, so the
        // laptop reaches this phone through the hotspot address instead.
        String accessPoint = pickAccessPoint(addresses);
        return accessPoint != null ? accessPoint : pickAny(addresses);
    }

    private String pickAny(List<Addr> addresses) {
        for (Addr address : addresses) {
            if (!isCellularInterface(address.name) && !isVpnInterface(address.name)) return address.ip;
        }
        return addresses.isEmpty() ? null : addresses.get(0).ip;
    }

    private String diagnostics(List<Addr> addresses, String primary) {
        StringBuilder builder = new StringBuilder();
        builder.append("server: ").append(server != null ? "listening on 0.0.0.0:" + MediaHttpServer.PORT : "not running");
        builder.append("\nname: http://").append(MdnsResponder.HOSTNAME).append(":").append(MediaHttpServer.PORT);
        builder.append(" · chosen: ").append(primary == null ? "none" : primary);
        if (addresses.isEmpty()) {
            builder.append(" · no IPv4 address found");
        } else {
            builder.append(" · found: ");
            for (int i = 0; i < addresses.size(); i++) {
                if (i > 0) builder.append(", ");
                builder.append(addresses.get(i).name.isEmpty() ? "?" : addresses.get(i).name)
                        .append('=').append(addresses.get(i).ip);
            }
        }
        return builder.toString();
    }

    private static boolean isAccessPointInterface(String name) {
        if (name.isEmpty()) return false;
        if (name.startsWith("ap") || name.contains("softap") || name.startsWith("swlan")) return true;
        if (name.startsWith("wlan") && name.length() > 4) {
            try { return Integer.parseInt(name.substring(4)) > 0; } catch (NumberFormatException ignored) { return false; }
        }
        return name.startsWith("eth") || name.startsWith("rndis");
    }

    private static boolean isCellularInterface(String name) {
        return name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("pdp")
                || name.startsWith("clat") || name.startsWith("seth") || name.startsWith("v4-");
    }

    private static boolean isVpnInterface(String name) {
        return name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("ipsec")
                || name.startsWith("wg") || name.startsWith("utun");
    }

    private static String valueOr(String value, String fallback) {
        return value == null || value.isEmpty() ? fallback : value;
    }

    private void publish(String status, String ssid, String password, String url, String code,
                         String mode, String alternates, String diagnostics) {
        Intent intent = new Intent(ACTION_STATUS).setPackage(getPackageName());
        intent.putExtra(EXTRA_STATUS, status);
        intent.putExtra(EXTRA_SSID, ssid);
        intent.putExtra(EXTRA_PASSWORD, password);
        intent.putExtra(EXTRA_URL, url);
        intent.putExtra(EXTRA_CODE, code);
        intent.putExtra(EXTRA_MODE, mode);
        intent.putExtra(EXTRA_ALT, alternates);
        intent.putExtra(EXTRA_DIAG, diagnostics);
        sendBroadcast(intent);
        if (sessionActive()) updateNotification(status);
    }

    private void stopSession() {
        // Screen capture belongs to the share: do not leave the screen streaming
        // (and the capture notification showing) after the share has stopped.
        stopService(new Intent(this, ScreenCaptureService.class));
        closeServer();
        if (reservation != null) {
            try { reservation.close(); } catch (Exception ignored) { }
            reservation = null;
        }
        usingFallback = false;
        currentSsid = null;
        currentPassword = null;
        currentUrl = null;
        currentCode = null;
        currentMode = null;
        currentAlt = "";
        currentDiag = "";
        starting = false;
        publish("Share stopped. Your files are no longer available.", null, null, null, null, null, "", "");
        stopForegroundCompat();
        stopSelf();
    }

    /** Answers pocketbridge.local for this phone while the server runs (TwinDesk Web pattern). */
    private void startMdns() {
        try {
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wifi != null && multicastLock == null) {
                multicastLock = wifi.createMulticastLock("pocketbridge-mdns");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (Exception ignored) {
            // Discovery by name is a convenience; the numeric link still works.
        }
        if (mdns == null) {
            mdns = new MdnsResponder(() -> {
                if (currentUrl != null) {
                    String host = android.net.Uri.parse(currentUrl).getHost();
                    if (host != null) return host;
                }
                Addr any = pickAny(allAddresses());
                return any == null ? null : any.ip;
            });
        }
        mdns.start();
    }

    private void stopMdns() {
        if (mdns != null) {
            mdns.stop();
            mdns = null;
        }
        try {
            if (multicastLock != null && multicastLock.isHeld()) multicastLock.release();
        } catch (Exception ignored) { }
    }

    private void closeServer() {
        stopMdns();
        if (server != null) {
            server.stop();
            server = null;
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "PocketBridge share session", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Shows while the private sharing hotspot is active.");
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pending = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL_ID) : new Notification.Builder(this);
        return builder.setSmallIcon(android.R.drawable.stat_sys_upload_done).setContentTitle("PocketBridge is sharing locally").setContentText(text).setContentIntent(pending).setOngoing(true).build();
    }

    private void startForegroundCompat(String text) {
        Notification notification = buildNotification(text);
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(NOTIFICATION_ID, notification);
    }

    private void updateNotification(String text) {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        manager.notify(NOTIFICATION_ID, buildNotification(text));
    }

    private void stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
        else stopForeground(true);
    }

    @Override public void onDestroy() {
        closeServer();
        if (reservation != null) {
            try { reservation.close(); } catch (Exception ignored) { }
            reservation = null;
        }
        usingFallback = false;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
