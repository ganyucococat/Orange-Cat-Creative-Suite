package com.orangecat.catbox;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.MimeTypeMap;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Orange Catbox 0.06
 *
 * Discovery: BLE advertisement carrying magic + L2CAP PSM + username.
 * Transport: BLE L2CAP connection-oriented channel (socket stream, API 29+).
 * RFCOMM was not used: it needs classic discovery/bonding, a BLE scan result
 * address is a rotating private address (not the classic BD_ADDR), and an app
 * cannot read its own classic MAC on modern Android.
 * Pairing: both devices tap the correct number out of three; a shared secret
 * is then stored so remembered devices reconnect with an HMAC challenge and
 * no number step. Files land in Documents/Catbox Files via MediaStore.
 * File picking uses the phone's own system explorer (ACTION_OPEN_DOCUMENT,
 * any file type, multi-select) — no inbuilt explorer, no media permissions.
 *
 * 0.04 transfer hardening (Cat's 0.03 test: pairing worked, a 1.6 MB send
 * died mid-transfer with Broken pipe at ~24 KB/s): stop scanning/advertising
 * while connected so the radio is not shared with low-latency discovery,
 * one socket write per frame (tiny header writes waste L2CAP credits),
 * 4 KB chunks, receiver progress ACKs pacing the sender to a 256 KB window,
 * write failures abort instead of spamming Broken pipe, and a dropped
 * transfer auto-reconnects (remembered auth) and resumes from the byte the
 * receiver already has instead of restarting the file.
 *
 * 0.05 Wi-Fi fast path (Cat: verification/linking via Bluetooth, files via
 * Wi-Fi if available): discovery, number pairing and remembered HMAC auth
 * stay on Bluetooth. When sending, the sender asks over that verified
 * Bluetooth link for a one-time Wi-Fi endpoint; the receiver offers its LAN
 * (same Wi-Fi / hotspot) IPv4 address + ephemeral TCP port + one-time token.
 * The sender connects by TCP, proves the shared secret with an HMAC of the
 * token (the token/secret never travel over Wi-Fi), and the same framed
 * file protocol then runs over TCP with every frame AES-GCM encrypted under
 * keys derived from the shared secret + token. Any Wi-Fi failure (no LAN
 * address, different network, timeout, drop mid-file) falls back to the
 * Bluetooth transfer, resuming from the receiver's partial. Wi-Fi Direct
 * was not used: same-network TCP needs no group negotiation, permission
 * dialogs, or dropping the current Wi-Fi connection.
 *
 * 0.06 background + Wi-Fi drop fix (Cat: "Have app work in background";
 * 0.05 test sending a montage mp4 over Wi-Fi died mid-file, "Software
 * caused connection abort", then the Bluetooth link reset too):
 * a foreground service (CatboxService, connectedDevice|dataSync, partial
 * wake lock, persistent notification with Stop) is started when the app
 * opens, so advertising/scanning, the Bluetooth link and transfers keep
 * running with the app backgrounded or the screen off. A low-latency
 * Wi-Fi lock is held while connected so Wi-Fi power saving cannot drop
 * the TCP channel mid-file; TCP keepalive + read timeouts and a Bluetooth
 * heartbeat during Wi-Fi transfers keep both links provably alive. The
 * Wi-Fi -> Bluetooth fallback resume race is fixed (stale-channel frames
 * ignored, partial kept even if the old Wi-Fi reader had not noticed the
 * drop yet, peer told over Bluetooth to close its Wi-Fi side), Wi-Fi is
 * retried for the next file instead of disabled for the whole batch, and
 * the resumable-partial + selected-files state is persisted so even a
 * process kill can resume instead of restarting.
 */
public class MainActivity extends Activity {
    private static final int MFR_ID = 0xFFFF;
    private static final byte[] MAGIC = {'O', 'C', 'B', '1'};
    private static final int REQ_PERM = 10, REQ_BT = 11, REQ_FILES = 12;

    private static final int F_HELLO = 1, F_PAIR_START = 2, F_PAIR_CHOICE = 3,
            F_PAIR_OK = 4, F_PAIR_FAIL = 5, F_AUTH_RESP = 6, F_AUTH_CONFIRM = 7,
            F_AUTH_OK = 8, F_AUTH_FAIL = 9, F_FILE_BEGIN = 10, F_FILE_DATA = 11,
            F_FILE_END = 12, F_FILE_ACK = 13, F_BUSY = 14, F_BYE = 15,
            F_FILE_READY = 16, F_FILE_PROGRESS = 17, F_CAPS = 18,
            F_WIFI_REQUEST = 19, F_WIFI_OFFER = 20, F_WIFI_UNAVAILABLE = 21,
            F_WIFI_OK = 22, F_WIFI_BYE = 23, F_PING = 24, F_PONG = 25;
    private static final int CHUNK = 4096, WINDOW = 256 * 1024, ACK_EVERY = 64 * 1024;
    private static final int WIFI_CHUNK = 65536, WIFI_WINDOW = 4 * 1024 * 1024,
            WIFI_ACK_EVERY = 512 * 1024;

    // 0.06 background engine: the first MainActivity is the engine and is
    // kept alive by CatboxService; if Android destroys it (swipe from
    // recents) while the service runs, a relaunched activity becomes the
    // UI for the same engine instead of starting a second one.
    private static volatile MainActivity engine;
    private static volatile MainActivity ui;
    private boolean isEngine = false;
    private volatile boolean engineStopped = false;
    private volatile boolean backgroundOn = true;
    private Button backgroundButton;
    private String lastStatus = "";
    private long lastNotifUpdate = 0;
    private WifiManager.WifiLock wifiLock;
    private String lastPairPrompt = "";
    private List<Integer> lastPairOptions = new ArrayList<>();
    private volatile boolean pairShowing = false;
    private boolean permAsked = false;
    private volatile boolean serverStopped = false;

    private SharedPreferences prefs;
    private BluetoothAdapter adapter;
    private BluetoothLeAdvertiser advertiser;
    private BluetoothLeScanner scanner;
    private BluetoothServerSocket serverSocket;
    private int psm = -1;
    private boolean scanning = false, advertising = false;

    private final Map<String, Peer> found = new LinkedHashMap<>();
    private long lastNearbyRefresh = 0;

    static class Peer {
        String username; BluetoothDevice device; int psm; int rssi; long seen;
    }

    // connection state
    private BluetoothSocket socket;
    private DataOutputStream out;
    private final Object writeLock = new Object();
    private volatile boolean connected = false;      // paired/authed, can transfer
    private volatile boolean connecting = false;
    private String peerName = "";
    private boolean iAmInitiator = false;
    private int pairCode = -1, myChoice = -1, theirChoice = -1;
    private String authNonce2 = "";
    private volatile CountDownLatch ackLatch;
    private volatile String ackResult = "";
    private volatile CountDownLatch readyLatch;
    private volatile long readyOffset = -1;
    private volatile long progressAcked = 0;
    private final Object progressLock = new Object();
    private final Object connLock = new Object();
    private volatile boolean sending = false, destroyed = false;
    private volatile boolean noAutoReconnect = false; // manual disconnect either side
    private volatile String autoReconnectName = "";
    private String lastPeerName = "";
    private PowerManager.WakeLock wakeLock;

    // Wi-Fi fast path state (0.05). Bluetooth stays the verified link;
    // Wi-Fi is only a faster pipe for file frames, set up over Bluetooth.
    private volatile boolean peerWifiCapable = false;
    private volatile WifiChannel wifiChannel;      // established channel, either role
    private volatile boolean wifiFailedThisFile = false;
    private volatile CountDownLatch wifiOfferLatch;
    private volatile String wifiOffer = "";
    private volatile CountDownLatch wifiOkLatch;
    private volatile boolean receiving = false;
    private volatile boolean recvViaWifi = false;
    private volatile WifiChannel wifiSendChannel;
    // Channel identity guards (0.06): frames from a stale channel (e.g. a
    // Wi-Fi channel that dropped while Bluetooth fallback already resumed
    // the file) must not corrupt the live transfer.
    private volatile FrameChannel activeSendChannel;
    private volatile FrameChannel recvChannel;
    private volatile long lastPingSent = 0;
    private final FrameChannel btChannelInstance = new FrameChannel() {
        @Override public void write(int type, byte[] payload) throws IOException {
            sendFrameOrThrow(type, payload);
        }
        @Override public boolean wifi() { return false; }
    };

    // receiving file state
    private OutputStream recvOut; private Uri recvUri; private String recvName = "";
    private long recvSize = 0, recvGot = 0; private MessageDigest recvDigest;
    private String recvSha = ""; private long lastProgressAckSent = 0;
    private boolean recvAlreadyDone = false;
    private String lastDoneName = "", lastDoneSha = ""; private long lastDoneSize = -1;

    // files picked in the system explorer before connecting; sent on tap
    private final List<Uri> pendingFiles = new ArrayList<>();
    private LinearLayout pendingBox;
    private TextView pendingText;
    private EditText usernameBox;
    private TextView statusText, logText, connectedText, pairPrompt;
    private LinearLayout nearbyBox, rememberedBox, pairBox, pairButtons, connectedBox;
    private Button scanButton;
    private final SecureRandom random = new SecureRandom();

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("catbox", MODE_PRIVATE);
        BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;
        backgroundOn = prefs.getBoolean("background", true);
        MainActivity existing = engine;
        if (existing != null && existing != this && !existing.engineStopped) {
            // Background engine still running (activity was destroyed, e.g.
            // swiped from recents): this activity is just its new UI.
            isEngine = false;
            buildUi();
            usernameBox.setText(prefs.getString("username", ""));
            existing.attachUi(this);
            return;
        }
        engine = this; ui = this; isEngine = true;
        buildUi();
        usernameBox.setText(prefs.getString("username", ""));
        restorePendingFiles();
        restorePartial();
        refreshRemembered();
        refreshPendingUi();
        CatboxService.setStopListener(this::stopBackgroundEngine);
        ensurePermissionsThenStart();
    }

    /** A relaunched activity becomes the UI of the running engine. */
    private void attachUi(MainActivity newUi) {
        ui = newUi;
        statusText = newUi.statusText; logText = newUi.logText;
        usernameBox = newUi.usernameBox;
        pendingBox = newUi.pendingBox; pendingText = newUi.pendingText;
        nearbyBox = newUi.nearbyBox; rememberedBox = newUi.rememberedBox;
        pairBox = newUi.pairBox; pairButtons = newUi.pairButtons;
        pairPrompt = newUi.pairPrompt;
        connectedBox = newUi.connectedBox; connectedText = newUi.connectedText;
        scanButton = newUi.scanButton;
        backgroundButton = newUi.backgroundButton;
        refreshBackgroundButton();
        refreshRemembered(); refreshNearby(); refreshPendingUi();
        if (!lastStatus.isEmpty()) status(lastStatus);
        if (connected) uiThread(() -> {
            connectedBox.setVisibility(View.VISIBLE);
            connectedText.setText("Connected: " + peerName);
        });
        if (pairShowing) showPair(lastPairPrompt, lastPairOptions);
        if (scanning) uiThread(() -> scanButton.setText("Stop Scan"));
    }

    private MainActivity host() {
        MainActivity e = engine;
        return e != null && !e.engineStopped ? e : this;
    }
    private Activity act() {
        MainActivity u = ui;
        return u != null && !u.isDestroyed() ? u : this;
    }
    private void uiThread(Runnable r) {
        MainActivity u = ui;
        if (u != null && !u.isDestroyed()) u.runOnUiThread(r);
        // No live UI: pure view updates are dropped; engine work continues.
    }
    private void uiThreadOrDirect(Runnable r) {
        MainActivity u = ui;
        if (u != null && !u.isDestroyed()) u.runOnUiThread(r);
        else r.run();
    }

    @Override protected void onDestroy() {
        if (ui == this) ui = null;
        if (isEngine && backgroundOn && !engineStopped
                && CatboxService.isRunning()) {
            // Background mode: keep advertising/connected/transferring.
            // The foreground service keeps the process alive; reopening
            // the app reattaches a UI to this engine (attachUi).
            super.onDestroy();
            return;
        }
        if (isEngine) {
            destroyed = true;
            engineStopped = true;
            serverStopped = true;
            if (engine == this) engine = null;
            stopScan(); stopAdvertising(); closeWifi(); closeConnection(false);
            try { if (serverSocket != null) serverSocket.close(); }
            catch (Exception ignored) {}
            CatboxService.stop(this);
        }
        super.onDestroy();
    }

    /** Notification Stop: full engine teardown for this session.
     *  Not persisted — reopening the app starts background mode again. */
    private void stopBackgroundEngine() {
        backgroundOn = false;
        noAutoReconnect = true;
        serverStopped = true;
        stopScan(); stopAdvertising(); closeWifi(); closeConnection(true);
        try { if (serverSocket != null) serverSocket.close(); }
        catch (Exception ignored) {}
        serverSocket = null; psm = -1;
        engineStopped = true;
        if (engine == this) engine = null;
        CatboxService.stop(act());
        refreshBackgroundButton();
        status("Background off");
    }

    private void toggleBackground() {
        if (backgroundOn) {
            // Setting off: stop the foreground service; the app keeps
            // working while it is open, like 0.05.
            backgroundOn = false;
            prefs.edit().putBoolean("background", false).apply();
            CatboxService.stop(act());
            refreshBackgroundButton();
            status("Background off");
        } else {
            backgroundOn = true;
            prefs.edit().putBoolean("background", true).apply();
            if (engineStopped) {   // revive after notification Stop
                engineStopped = false; destroyed = false;
                engine = this;
                if (ui == null) ui = this;
                CatboxService.setStopListener(this::stopBackgroundEngine);
            }
            refreshBackgroundButton();
            ensurePermissionsThenStart();   // restarts server/service if stopped
            status("Background on");
        }
    }

    private void refreshBackgroundButton() {
        uiThread(() -> {
            if (backgroundButton != null)
                backgroundButton.setText(backgroundOn
                        ? "Background: On" : "Background: Off");
        });
    }

    private void startBackgroundService() {
        if (!backgroundOn) return;
        CatboxService.start(act(), lastStatus.isEmpty()
                ? (username().isEmpty() ? "Set a username, then Scan"
                   : "Visible as " + username())
                : lastStatus);
        refreshBackgroundButton();
    }

    // ---------------- UI ----------------
    private TextView label(String s, int sp, boolean bold) {
        TextView t = new TextView(act());
        t.setText(s); t.setTextSize(sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(Color.rgb(30, 30, 60));
        t.setPadding(0, 14, 0, 4);
        return t;
    }
    private Button button(String s) {
        Button btn = new Button(act());
        btn.setText(s); btn.setAllCaps(false);
        btn.setBackgroundColor(Color.rgb(255, 121, 0));
        btn.setTextColor(Color.WHITE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 6, 0, 6); btn.setLayoutParams(lp);
        return btn;
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(36, 28, 36, 36);
        root.setBackgroundColor(Color.rgb(255, 248, 240));
        scroll.addView(root);

        TextView title = label("Orange Catbox 0.06Stable", 26, true);
        title.setTextColor(Color.rgb(255, 121, 0));
        root.addView(title);
        statusText = label("", 15, false); root.addView(statusText);

        root.addView(label("Username", 17, true));
        usernameBox = new EditText(this);
        usernameBox.setHint("Username");
        usernameBox.setSingleLine(true);
        root.addView(usernameBox);
        Button save = button("Save Username");
        save.setOnClickListener(v -> host().saveUsername());
        root.addView(save);

        scanButton = button("Scan");
        scanButton.setOnClickListener(v -> {
            MainActivity h = host();
            if (h.scanning) h.stopScan(); else h.startScan();
        });
        root.addView(scanButton);

        Button selectFiles = button("Select Files to Send");
        selectFiles.setOnClickListener(v -> host().pickFiles());
        root.addView(selectFiles);

        backgroundButton = button(backgroundOn ? "Background: On" : "Background: Off");
        backgroundButton.setOnClickListener(v -> host().toggleBackground());
        root.addView(backgroundButton);

        pendingBox = new LinearLayout(this);
        pendingBox.setOrientation(LinearLayout.VERTICAL);
        pendingBox.setVisibility(View.GONE);
        pendingText = label("", 15, false);
        pendingBox.addView(pendingText);
        Button sendPending = button("Send Selected Files");
        sendPending.setOnClickListener(v -> host().sendPending());
        pendingBox.addView(sendPending);
        Button clearPending = button("Clear Selected");
        clearPending.setOnClickListener(v -> {
            MainActivity h = host();
            h.pendingFiles.clear(); h.persistPendingFiles();
            h.refreshPendingUi(); h.status("Selection cleared");
        });
        pendingBox.addView(clearPending);
        root.addView(pendingBox);

        root.addView(label("Nearby", 17, true));
        nearbyBox = new LinearLayout(this); nearbyBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(nearbyBox);

        pairBox = new LinearLayout(this); pairBox.setOrientation(LinearLayout.VERTICAL);
        pairBox.setVisibility(View.GONE);
        pairPrompt = label("", 18, true); pairPrompt.setGravity(Gravity.CENTER);
        pairBox.addView(pairPrompt);
        pairButtons = new LinearLayout(this); pairButtons.setOrientation(LinearLayout.HORIZONTAL);
        pairBox.addView(pairButtons);
        Button cancelPair = button("Cancel");
        cancelPair.setOnClickListener(v -> {
            MainActivity h = host();
            h.sendFrame(F_PAIR_FAIL, "cancel"); h.closeConnection(true); h.hidePair();
        });
        pairBox.addView(cancelPair);
        root.addView(pairBox);

        connectedBox = new LinearLayout(this); connectedBox.setOrientation(LinearLayout.VERTICAL);
        connectedBox.setVisibility(View.GONE);
        connectedText = label("", 18, true); connectedBox.addView(connectedText);
        Button send = button("Send Files");
        send.setOnClickListener(v -> host().pickFiles());
        connectedBox.addView(send);
        Button disconnect = button("Disconnect");
        disconnect.setOnClickListener(v -> {
            MainActivity h = host();
            h.noAutoReconnect = true; h.sendFrame(F_BYE, ""); h.closeConnection(true);
        });
        connectedBox.addView(disconnect);
        root.addView(connectedBox);

        root.addView(label("Remembered", 17, true));
        rememberedBox = new LinearLayout(this); rememberedBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(rememberedBox);

        logText = label("", 14, false); root.addView(logText);
        setContentView(scroll);
    }


    private void status(String s) {
        lastStatus = s;
        uiThread(() -> { if (statusText != null) statusText.setText(s); });
        long now = System.currentTimeMillis();
        if (CatboxService.isRunning() && now - lastNotifUpdate > 1000) {
            lastNotifUpdate = now;
            CatboxService.updateText(act(), s);
        }
    }
    private void log(String s) {
        uiThread(() -> {
            if (logText != null) logText.setText(s + "\n" + logText.getText());
        });
    }
    private void toast(String s) { uiThread(() ->
            Toast.makeText(act(), s, Toast.LENGTH_LONG).show()); }

    private String username() { return prefs.getString("username", "").trim(); }

    private void saveUsername() {
        String u = usernameBox.getText().toString().trim();
        if (u.isEmpty() || u.contains("\n") || u.getBytes(StandardCharsets.UTF_8).length > 18) {
            toast("Username: 1-18 bytes, no line breaks");
            return;
        }
        prefs.edit().putString("username", u).apply();
        toast("Saved: " + u);
        restartAdvertising();
    }

    // ---------------- permissions / bluetooth ----------------
    private void ensurePermissionsThenStart() {
        if (adapter == null) { status("Bluetooth not available on this device"); return; }
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            for (String p : new String[]{Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT})
                if (act().checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
        } else if (act().checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= 33
                && act().checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!need.isEmpty()) {
            boolean btMissing = false;
            for (String p : need)
                if (!p.equals(Manifest.permission.POST_NOTIFICATIONS)) btMissing = true;
            if (permAsked) {
                if (btMissing) {
                    status("Allow Nearby devices permission in Settings");
                    return;
                }
                // Only notifications denied: Bluetooth/background still
                // work, the service notification just may not show.
                startBluetooth();
                return;
            }
            permAsked = true;
            act().requestPermissions(need.toArray(new String[0]), REQ_PERM);
            status(btMissing ? "Allow Nearby devices permission"
                    : "Allow notifications for background mode");
            return;
        }
        startBluetooth();
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (!isEngine) { host().onRequestPermissionsResult(req, perms, grants); return; }
        if (req == REQ_PERM) ensurePermissionsThenStart();
    }

    private void startBluetooth() {
        try {
            if (!adapter.isEnabled()) {
                status("Turn Bluetooth on");
                act().startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_BT);
                return;
            }
        } catch (SecurityException e) { status("Bluetooth permission missing"); return; }
        startServer();
        restartAdvertising();
        startBackgroundService();
        status(username().isEmpty() ? "Set a username, then Scan"
                : "Visible as " + username() + ". Tap Scan to find the other device.");
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (!isEngine) { host().onActivityResult(req, res, data); return; }
        if (req == REQ_BT) startBluetooth();
        if (req == REQ_FILES && res == RESULT_OK && data != null) {
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null)
                for (int i = 0; i < data.getClipData().getItemCount(); i++)
                    uris.add(data.getClipData().getItemAt(i).getUri());
            else if (data.getData() != null) uris.add(data.getData());
            if (uris.isEmpty()) return;
            for (Uri u : uris) {
                try {
                    act().getContentResolver().takePersistableUriPermission(u,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {}
            }
            if (connected && !sending) {
                status("Sending " + uris.size() + " file(s) to " + peerName + "…");
                new Thread(() -> sendFiles(uris)).start();
            } else {
                for (Uri u : uris)
                    if (!pendingFiles.contains(u)) pendingFiles.add(u);
                persistPendingFiles();
                refreshPendingUi();
                status(pendingFiles.size() + " file(s) selected. Connect to the "
                        + "other device, then tap Send Selected Files.");
            }
        }
    }

    // ---------------- server + advertising ----------------
    private void startServer() {
        if (serverSocket != null) return;
        serverStopped = false;
        new Thread(() -> {
            try {
                serverSocket = adapter.listenUsingInsecureL2capChannel();
                psm = serverSocket.getPsm();
                uiThreadOrDirect(this::restartAdvertising);
                while (true) {
                    BluetoothSocket s = serverSocket.accept();
                    if (connected || connecting) {
                        try {
                            DataOutputStream o = new DataOutputStream(s.getOutputStream());
                            writeFrame(o, F_BUSY, "busy".getBytes(StandardCharsets.UTF_8));
                            s.close();
                        } catch (Exception ignored) {}
                        continue;
                    }
                    iAmInitiator = false; connecting = true;
                    socket = s;
                    // One connection only: stop discovery so low-latency
                    // advertising/scanning does not share the radio with
                    // the transfer. Resumed on disconnect.
                    stopScan(); stopAdvertising(); refreshNearby();
                    new Thread(() -> runConnection(s)).start();
                }
            } catch (Exception e) {
                if (!serverStopped)
                    log("Listen failed: " + e.getMessage()
                            + " (device may not support BLE L2CAP)");
            }
        }).start();
    }

    private final AdvertiseCallback advCallback = new AdvertiseCallback() {
        @Override public void onStartSuccess(AdvertiseSettings s) { advertising = true; }
        @Override public void onStartFailure(int error) {
            advertising = false;
            log("Advertising failed, code " + error
                    + " (this device may not support BLE advertising)");
        }
    };

    private void restartAdvertising() {
        if (destroyed || connected || connecting) return;
        stopAdvertising();
        String u = username();
        if (adapter == null || !adapter.isEnabled() || u.isEmpty() || psm < 0) return;
        advertiser = adapter.getBluetoothLeAdvertiser();
        if (advertiser == null) { log("BLE advertising not supported on this device"); return; }
        byte[] name = u.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        payload.write(MAGIC, 0, MAGIC.length);
        payload.write((psm >> 8) & 0xFF); payload.write(psm & 0xFF);
        payload.write(name, 0, Math.min(name.length, 18));
        AdvertiseData data = new AdvertiseData.Builder()
                .setIncludeDeviceName(false).setIncludeTxPowerLevel(false)
                .addManufacturerData(MFR_ID, payload.toByteArray()).build();
        AdvertiseSettings settings = new AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setConnectable(true).setTimeout(0)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH).build();
        try { advertiser.startAdvertising(settings, data, advCallback); }
        catch (SecurityException e) { log("Advertise permission missing"); }
    }

    private void stopAdvertising() {
        try { if (advertiser != null && advertising) advertiser.stopAdvertising(advCallback); }
        catch (Exception ignored) {}
        advertising = false;
    }

    // ---------------- scanning ----------------
    private final ScanCallback scanCallback = new ScanCallback() {
        @Override public void onScanResult(int type, ScanResult r) { handleResult(r); }
        @Override public void onBatchScanResults(List<ScanResult> rs) {
            for (ScanResult r : rs) handleResult(r);
        }
        @Override public void onScanFailed(int error) {
            scanning = false;
            uiThread(() -> scanButton.setText("Scan"));
            log("Scan failed, code " + error);
        }
    };

    private void handleResult(ScanResult r) {
        if (r.getScanRecord() == null) return;
        byte[] m = r.getScanRecord().getManufacturerSpecificData(MFR_ID);
        if (m == null || m.length < 7) return;
        for (int i = 0; i < 4; i++) if (m[i] != MAGIC[i]) return;
        int peerPsm = ((m[4] & 0xFF) << 8) | (m[5] & 0xFF);
        String name = new String(m, 6, m.length - 6, StandardCharsets.UTF_8).trim();
        if (name.isEmpty() || name.equals(username())) return;
        Peer p = new Peer();
        p.username = name; p.device = r.getDevice(); p.psm = peerPsm;
        p.rssi = r.getRssi(); p.seen = System.currentTimeMillis();
        boolean isNew;
        synchronized (found) { isNew = !found.containsKey(name); found.put(name, p); }
        long now = System.currentTimeMillis();
        if (isNew || now - lastNearbyRefresh > 1500) {
            lastNearbyRefresh = now;
            refreshNearby();
        }
        if (!autoReconnectName.isEmpty() && autoReconnectName.equals(name)
                && !connected && !connecting) {
            log("Found " + name + " again, reconnecting to resume…");
            connectTo(p);
        }
    }

    private void startScan() {
        if (username().isEmpty()) { toast("Set a username first"); return; }
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) { toast("BLE scanner not available"); return; }
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        try {
            scanner.startScan(null, settings, scanCallback);
            scanning = true;
            uiThread(() -> scanButton.setText("Stop Scan"));
            status("Scanning…");
        } catch (SecurityException e) { toast("Scan permission missing"); }
    }

    private void stopScan() {
        try { if (scanner != null && scanning) scanner.stopScan(scanCallback); }
        catch (Exception ignored) {}
        scanning = false;
        uiThread(() -> scanButton.setText("Scan"));
    }

    private void refreshNearby() {
        uiThread(() -> {
            nearbyBox.removeAllViews();
            List<Peer> peers;
            synchronized (found) { peers = new ArrayList<>(found.values()); }
            if (peers.isEmpty()) {
                nearbyBox.addView(label("No one found yet", 15, false));
                return;
            }
            if (connected || connecting) {
                nearbyBox.addView(label("Discovery paused while connected", 15, false));
                return;
            }
            for (Peer p : peers) {
                boolean remembered = secretFor(p.username) != null;
                Button b = button(p.username + (remembered ? "  ★ Remembered" : "")
                        + "   (" + p.rssi + " dBm)");
                b.setOnClickListener(v -> connectTo(p));
                nearbyBox.addView(b);
            }
        });
    }

    private void refreshRemembered() {
        uiThread(() -> {
            rememberedBox.removeAllViews();
            Set<String> names = prefs.getStringSet("peers", new HashSet<>());
            if (names.isEmpty()) {
                rememberedBox.addView(label("None yet", 15, false));
                return;
            }
            for (String n : names) {
                Button b = button("Forget " + n);
                b.setOnClickListener(v -> {
                    Set<String> s = new HashSet<>(prefs.getStringSet("peers", new HashSet<>()));
                    s.remove(n);
                    prefs.edit().putStringSet("peers", s).remove("secret." + n).apply();
                    refreshRemembered(); refreshNearby();
                });
                rememberedBox.addView(b);
            }
        });
    }

    private String secretFor(String peer) { return prefs.getString("secret." + peer, null); }

    private void remember(String peer, String secretB64) {
        Set<String> s = new HashSet<>(prefs.getStringSet("peers", new HashSet<>()));
        s.add(peer);
        prefs.edit().putStringSet("peers", s).putString("secret." + peer, secretB64).apply();
        refreshRemembered(); refreshNearby();
    }

    // ---------------- connection ----------------
    private void connectTo(Peer p) {
        if (connected || connecting) { toast("Already connected/connecting"); return; }
        if (username().isEmpty()) { toast("Set a username first"); return; }
        if (autoReconnectName.isEmpty()) noAutoReconnect = false;
        stopScan(); stopAdvertising();
        connecting = true; iAmInitiator = true; peerName = p.username;
        lastPeerName = p.username;
        refreshNearby();
        status("Connecting to " + p.username + "…");
        new Thread(() -> {
            try {
                BluetoothSocket s = p.device.createInsecureL2capChannel(p.psm);
                socket = s;
                s.connect();
                runConnection(s);
            } catch (Exception e) {
                connecting = false;
                log("Connect failed: " + e.getMessage());
                status("Connect failed. Try again.");
                restartAdvertising(); refreshNearby();
                synchronized (connLock) { connLock.notifyAll(); }
            }
        }).start();
    }

    private void runConnection(BluetoothSocket s) {
        try {
            out = new DataOutputStream(s.getOutputStream());
            DataInputStream in = new DataInputStream(
                    new BufferedInputStream(s.getInputStream(), 65536));
            // 0.01 bug: this ran on the connection thread and threw
            // CalledFromWrongThreadException, killing every connection
            // before pairing. Window/view touches must be on the UI thread.
            uiThread(() -> act().getWindow().addFlags(
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
            if (iAmInitiator) {
                String secret = secretFor(peerName);
                if (secret != null) {
                    authNonce2 = randomB64(16);
                    sendFrame(F_HELLO, username() + "\nauth\n" + authNonce2);
                } else {
                    sendFrame(F_HELLO, username() + "\npair");
                    startPairingAsInitiator();
                }
            }
            while (true) {
                int type = in.readByte();
                int len = in.readInt();
                if (len < 0 || len > 1_000_000) throw new IOException("Bad frame");
                byte[] payload = new byte[len];
                in.readFully(payload);
                handleFrame(type, payload, btChannel());
            }
        } catch (Exception e) {
            if ((connected || connecting) && socket == s)
                log("Disconnected: " + (e.getMessage() != null ? e.getMessage()
                        : e.getClass().getSimpleName() + " (peer closed the connection)"));
        } finally {
            // Only close if this thread's socket is still the current one;
            // a stale thread must not kill a newer connection.
            closeConnection(true, s);
        }
    }

    private void handleFrame(int type, byte[] payload, FrameChannel reply) throws Exception {
        // Ignore send-side replies from a stale channel (dropped Wi-Fi
        // while Bluetooth fallback is already carrying the file, or v.v.).
        if ((type == F_FILE_ACK || type == F_FILE_READY || type == F_FILE_PROGRESS)
                && activeSendChannel != null && reply != activeSendChannel) return;
        if (type == F_WIFI_OK && wifiSendChannel != null
                && reply != wifiSendChannel) return;
        String text = type == F_FILE_DATA ? "" : new String(payload, StandardCharsets.UTF_8);
        switch (type) {
            case F_HELLO: {
                String[] parts = text.split("\n", -1);
                peerName = parts[0];
                status("Incoming from " + peerName + "…");
                if (parts.length > 1 && parts[1].equals("auth")) {
                    String secret = secretFor(peerName);
                    if (secret == null) { sendFrame(F_AUTH_FAIL, "unknown"); break; }
                    String theirNonce = parts.length > 2 ? parts[2] : "";
                    authNonce2 = randomB64(16);
                    sendFrame(F_AUTH_RESP, hmac(secret, theirNonce + "|" + peerName + "|" + username())
                            + "\n" + authNonce2);
                }
                break;
            }
            case F_AUTH_RESP: {
                String[] parts = text.split("\n", -1);
                String secret = secretFor(peerName);
                String expect = secret == null ? "" :
                        hmac(secret, authNonce2 + "|" + username() + "|" + peerName);
                if (secret != null && expect.equals(parts[0])) {
                    sendFrame(F_AUTH_CONFIRM,
                            hmac(secret, parts[1] + "|" + peerName + "|" + username()));
                    status("Remembered check with " + peerName + "…");
                } else {
                    log("Remembered check failed, pairing again");
                    startPairingAsInitiator();
                }
                break;
            }
            case F_AUTH_CONFIRM: {
                String secret = secretFor(peerName);
                String expect = secret == null ? "" :
                        hmac(secret, authNonce2 + "|" + username() + "|" + peerName);
                if (secret != null && expect.equals(text)) {
                    sendFrame(F_AUTH_OK, "");
                    onConnected();
                } else sendFrame(F_AUTH_FAIL, "bad");
                break;
            }
            case F_AUTH_OK: onConnected(); break;
            case F_AUTH_FAIL:
                if (iAmInitiator && !connected) startPairingAsInitiator();
                break;
            case F_PAIR_START: {
                String[] parts = text.split("\n", -1);
                peerName = parts[0];
                List<Integer> options = parseOptions(parts[1]);
                myChoice = -1;
                showPair("Pair with " + peerName + "\nTap the number shown on their device",
                        options);
                break;
            }
            case F_PAIR_CHOICE:
                theirChoice = Integer.parseInt(text.trim());
                checkPairComplete();
                break;
            case F_PAIR_OK:
                remember(peerName, text.trim());
                hidePair(); onConnected();
                break;
            case F_PAIR_FAIL:
                toast("Pairing cancelled/failed");
                hidePair(); closeConnection(true);
                break;
            case F_BUSY:
                toast(peerName + " is busy");
                closeConnection(true);
                break;
            case F_BYE:
                noAutoReconnect = true;
                log(peerName + " disconnected");
                closeConnection(true);
                break;
            case F_CAPS:
                peerWifiCapable = text.contains("wifi1");
                break;
            case F_WIFI_REQUEST: handleWifiRequest(); break;
            case F_WIFI_OFFER:
            case F_WIFI_UNAVAILABLE:
                wifiOffer = type == F_WIFI_OFFER ? text : "";
                CountDownLatch wl = wifiOfferLatch;
                if (wl != null) wl.countDown();
                break;
            case F_WIFI_OK: {
                CountDownLatch ol = wifiOkLatch;
                if (ol != null) ol.countDown();
                break;
            }
            case F_WIFI_BYE: closeWifi(); break;
            case F_PING:
                try { reply.write(F_PONG, new byte[0]); } catch (Exception ignored) {}
                break;
            case F_PONG: break;
            case F_FILE_BEGIN: beginReceive(text, reply); break;
            case F_FILE_DATA: receiveData(payload, reply); break;
            case F_FILE_END: finishReceive(text.trim(), reply); break;
            case F_FILE_ACK:
                ackResult = text;
                CountDownLatch l = ackLatch;
                if (l != null) l.countDown();
                break;
            case F_FILE_READY:
                try { readyOffset = Long.parseLong(text.trim()); }
                catch (Exception ignored) { readyOffset = 0; }
                CountDownLatch rl = readyLatch;
                if (rl != null) rl.countDown();
                break;
            case F_FILE_PROGRESS:
                try { progressAcked = Long.parseLong(text.trim()); }
                catch (Exception ignored) {}
                synchronized (progressLock) { progressLock.notifyAll(); }
                break;
            default: break;
        }
    }

    // ---------------- pairing ----------------
    private void startPairingAsInitiator() {
        pairCode = 10 + random.nextInt(90);
        myChoice = -1; theirChoice = -1;
        Set<Integer> opts = new HashSet<>();
        opts.add(pairCode);
        while (opts.size() < 3) opts.add(10 + random.nextInt(90));
        List<Integer> options = new ArrayList<>(opts);
        Collections.shuffle(options);
        StringBuilder sb = new StringBuilder();
        for (int o : options) { if (sb.length() > 0) sb.append(','); sb.append(o); }
        sendFrame(F_PAIR_START, username() + "\n" + sb);
        showPair("Pair with " + peerName + "\nYour number is " + pairCode
                + "\nTap " + pairCode, options);
        // pairing timeout (only for this connection, not a later one)
        final BluetoothSocket pairSocket = socket;
        new Thread(() -> {
            try { Thread.sleep(90_000); } catch (InterruptedException ignored) {}
            if (!connected && connecting && socket == pairSocket) {
                log("Pairing timed out");
                sendFrame(F_PAIR_FAIL, "timeout");
                closeConnection(true); hidePair();
            }
        }).start();
    }

    private List<Integer> parseOptions(String s) {
        List<Integer> out = new ArrayList<>();
        for (String p : s.split(",")) out.add(Integer.parseInt(p.trim()));
        return out;
    }

    private void showPair(String prompt, List<Integer> options) {
        lastPairPrompt = prompt;
        lastPairOptions = new ArrayList<>(options);
        pairShowing = true;
        uiThread(() -> {
            pairBox.setVisibility(View.VISIBLE);
            pairPrompt.setText(prompt);
            pairButtons.removeAllViews();
            for (int o : options) {
                Button b = button(String.valueOf(o));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
                lp.setMargins(6, 6, 6, 6); b.setLayoutParams(lp);
                b.setTextSize(24);
                b.setOnClickListener(v -> {
                    myChoice = o;
                    pairPrompt.setText("Waiting for " + peerName + "…");
                    pairButtons.removeAllViews();
                    if (iAmInitiator) checkPairComplete();
                    else sendFrame(F_PAIR_CHOICE, String.valueOf(o));
                });
                pairButtons.addView(b);
            }
        });
    }

    private void hidePair() {
        pairShowing = false;
        uiThread(() -> { if (pairBox != null) pairBox.setVisibility(View.GONE); });
    }

    private synchronized void checkPairComplete() {
        if (!iAmInitiator || connected) return;
        if (myChoice < 0 || theirChoice < 0) return;
        if (myChoice == pairCode && theirChoice == pairCode) {
            String secret = randomB64(32);
            remember(peerName, secret);
            sendFrame(F_PAIR_OK, secret);
            hidePair(); onConnected();
        } else {
            sendFrame(F_PAIR_FAIL, "wrong number");
            toast("Wrong number, pairing failed");
            hidePair(); closeConnection(true);
        }
    }

    private void onConnected() {
        connected = true; connecting = false;
        lastPeerName = peerName;
        noAutoReconnect = false;
        stopScan(); stopAdvertising();
        try {
            PowerManager pm = (PowerManager) act().getSystemService(POWER_SERVICE);
            if (pm != null) {
                if (wakeLock == null) wakeLock = pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK, "OrangeCatbox:transfer");
                if (!wakeLock.isHeld()) wakeLock.acquire();
            }
        } catch (Exception ignored) {}
        acquireWifiLock();
        refreshNearby();
        synchronized (connLock) { connLock.notifyAll(); }
        uiThread(() -> {
            connectedBox.setVisibility(View.VISIBLE);
            connectedText.setText("Connected: " + peerName);
            status("Connected to " + peerName + ". Files go to Documents/Catbox Files");
            refreshPendingUi();
        });
        log("Connected to " + peerName);
        // Tell the peer (over verified Bluetooth) that we can take files
        // over Wi-Fi. Older Catbox ignores the unknown frame.
        sendFrame(F_CAPS, "wifi1");
    }

    private void closeConnection(boolean updateUi) { closeConnection(updateUi, null); }

    private synchronized void closeConnection(boolean updateUi, BluetoothSocket onlyIf) {
        if (onlyIf != null && socket != onlyIf) return; // stale thread
        boolean was = connected || connecting;
        connected = false; connecting = false;
        peerWifiCapable = false;
        activeSendChannel = null; recvChannel = null;
        closeWifi();
        pairCode = -1; myChoice = -1; theirChoice = -1;
        receiving = false;
        try { if (recvOut != null) recvOut.close(); } catch (Exception ignored) {}
        recvOut = null;
        if (recvUri != null && recvGot > 0 && recvGot < recvSize) {
            // Keep the partial file (still pending/invisible in MediaStore)
            // so a reconnect + resend of the same file resumes from recvGot.
            log("Kept partial " + recvName + " at " + (recvGot * 100 / Math.max(1, recvSize))
                    + "% — resend the same file to resume");
            persistPartial();
        } else if (recvUri != null) {
            try { act().getContentResolver().delete(recvUri, null, null); } catch (Exception ignored) {}
            recvUri = null; recvGot = 0; recvDigest = null;
            persistPartial();
        }
        try { if (socket != null) socket.close(); } catch (Exception ignored) {}
        socket = null; out = null;
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); }
        catch (Exception ignored) {}
        releaseWifiLock();
        synchronized (connLock) { connLock.notifyAll(); }
        synchronized (progressLock) { progressLock.notifyAll(); }
        if (updateUi && was) uiThread(() -> {
            connectedBox.setVisibility(View.GONE);
            pairBox.setVisibility(View.GONE);
            status("Not connected");
            refreshPendingUi();
            act().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
        if (was) { restartAdvertising(); refreshNearby(); }
    }

    // Low-latency Wi-Fi lock while connected: Wi-Fi power saving (screen
    // off / app backgrounded) must not drop the TCP channel mid-file.
    private void acquireWifiLock() {
        try {
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) act().getApplicationContext()
                        .getSystemService(Context.WIFI_SERVICE);
                if (wm == null) return;
                wifiLock = wm.createWifiLock(
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "OrangeCatbox:wifi");
                wifiLock.setReferenceCounted(false);
            }
            if (!wifiLock.isHeld()) wifiLock.acquire();
        } catch (Exception ignored) {}
    }
    private void releaseWifiLock() {
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); }
        catch (Exception ignored) {}
    }

    // Persist selected files + resumable partial so a process kill (or
    // reboot) does not lose the selection / restart a large file.
    private void persistPendingFiles() {
        StringBuilder sb = new StringBuilder();
        for (Uri u : pendingFiles) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(u.toString());
        }
        prefs.edit().putString("pendingFiles", sb.toString()).apply();
    }
    private void restorePendingFiles() {
        String saved = prefs.getString("pendingFiles", "");
        if (saved == null || saved.isEmpty()) return;
        for (String line : saved.split("\n")) {
            if (line.trim().isEmpty()) continue;
            try {
                Uri u = Uri.parse(line.trim());
                if (!pendingFiles.contains(u)) pendingFiles.add(u);
            } catch (Exception ignored) {}
        }
    }
    private void persistPartial() {
        if (recvUri == null || recvSize <= 0) {
            prefs.edit().remove("partial.uri").remove("partial.name")
                    .remove("partial.size").remove("partial.sha")
                    .remove("partial.got").apply();
            return;
        }
        prefs.edit().putString("partial.uri", recvUri.toString())
                .putString("partial.name", recvName)
                .putLong("partial.size", recvSize)
                .putString("partial.sha", recvSha)
                .putLong("partial.got", recvGot).apply();
    }
    private void restorePartial() {
        lastDoneName = prefs.getString("done.name", "");
        lastDoneSha = prefs.getString("done.sha", "");
        lastDoneSize = prefs.getLong("done.size", -1);
        String uri = prefs.getString("partial.uri", null);
        if (uri == null) return;
        try {
            recvUri = Uri.parse(uri);
            recvName = prefs.getString("partial.name", "file");
            recvSize = prefs.getLong("partial.size", 0);
            recvSha = prefs.getString("partial.sha", "");
            long actual = -1;
            try (android.os.ParcelFileDescriptor fd =
                         act().getContentResolver().openFileDescriptor(recvUri, "r")) {
                if (fd != null) actual = fd.getStatSize();
            } catch (Exception ignored) {}
            if (actual < 0 || recvSize <= 0 || actual >= recvSize) {
                // Partial gone or already complete-sized: do not trust it.
                try { act().getContentResolver().delete(recvUri, null, null); }
                catch (Exception ignored) {}
                recvUri = null; recvGot = 0; recvDigest = null;
                persistPartial();
                return;
            }
            recvGot = actual;   // bytes really on disk, not the last ACK
            recvOut = null; recvDigest = null;  // rehashed on resume
            if (recvGot > 0) log("Kept partial " + recvName + " at "
                    + (recvGot * 100 / recvSize)
                    + "% — resend the same file to resume");
        } catch (Exception e) {
            recvUri = null; recvGot = 0; recvDigest = null;
        }
    }
    private void persistLastDone() {
        prefs.edit().putString("done.name", lastDoneName)
                .putString("done.sha", lastDoneSha)
                .putLong("done.size", lastDoneSize).apply();
    }

    // ---------------- files: send ----------------
    // The phone's own file explorer: any file type, select many at once.
    private void pickFiles() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { act().startActivityForResult(i, REQ_FILES); }
        catch (Exception e) { toast("No file explorer found on this device"); }
    }

    private void refreshPendingUi() {
        uiThread(() -> {
            if (pendingBox == null) return;
            pendingBox.setVisibility(pendingFiles.isEmpty() ? View.GONE : View.VISIBLE);
            if (pendingFiles.isEmpty()) return;
            StringBuilder sb = new StringBuilder();
            sb.append(pendingFiles.size()).append(" file(s) selected");
            if (connected) sb.append(" — tap Send Selected Files to send to ")
                    .append(peerName);
            for (Uri u : pendingFiles) sb.append("\n• ").append(displayName(u));
            pendingText.setText(sb.toString());
        });
    }

    private void sendPending() {
        if (sending) { toast("Already sending — wait for it to finish"); return; }
        if (pendingFiles.isEmpty()) { toast("Select some files first"); return; }
        if (!connected) {
            toast("Connect to the other device first — selection kept");
            return;
        }
        List<Uri> uris = new ArrayList<>(pendingFiles);
        pendingFiles.clear(); persistPendingFiles(); refreshPendingUi();
        status("Sending " + uris.size() + " file(s) to " + peerName + "…");
        new Thread(() -> sendFiles(uris)).start();
    }

    private String displayName(Uri uri) {
        try (Cursor c = act().getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null)
                return c.getString(0);
        } catch (Exception ignored) {}
        return "file";
    }

    private void sendFiles(List<Uri> uris) {
        if (sending) { log("Already sending, extra send ignored"); return; }
        sending = true;
        try {
            for (Uri uri : uris) sendOneFile(uri);
        } finally {
            sending = false;
            WifiChannel wc = wifiChannel;
            if (wc != null) {
                try { wc.write(F_WIFI_BYE, new byte[0]); } catch (Exception ignored) {}
            }
            closeWifi();
            activeSendChannel = null;
            autoReconnectName = "";
            refreshPendingUi();
        }
    }

    private void sendOneFile(Uri uri) {
        wifiFailedThisFile = false;  // retry Wi-Fi for each file
        String name = "file";
        try (Cursor c = act().getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) {}
        name = sanitize(name);
        String mime = act().getContentResolver().getType(uri);
        if (mime == null) mime = mimeFor(name);
        // Hash first (local read): the receiver uses name+size+SHA to tell a
        // resumable partial of this exact file from anything else.
        long size = 0; String sha;
        try (InputStream in = new BufferedInputStream(
                act().getContentResolver().openInputStream(uri), 65536)) {
            if (in == null) throw new IOException("Cannot open file");
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) { d.update(buf, 0, n); size += n; }
            sha = hex(d.digest());
        } catch (Exception e) {
            log("Send failed " + name + ": " + e.getMessage());
            return;
        }
        String target = !peerName.isEmpty() ? peerName : lastPeerName;
        for (int attempt = 1; attempt <= 6; attempt++) {
            if (!connected) {
                if (attempt == 1) { log("Not connected, send stopped"); return; }
                if (!waitForReconnect(target)) {
                    log("Send failed " + name + ": could not reconnect to " + target
                            + ". Reconnect manually and resend — it will resume.");
                    status("Send failed: " + name);
                    return;
                }
            }
            FrameChannel channel = null;
            try {
                channel = chooseChannel();
                if (sendAttempt(uri, name, size, mime, sha, channel)) return; // ACK ok
                log("Send not confirmed " + name + " (receiver rejected it)");
                status("Send failed: " + name);
                return;
            } catch (Exception e) {
                boolean wifiAttempt = channel != null && channel.wifi();
                if (wifiAttempt) {
                    // Wi-Fi failed: keep the verified Bluetooth link and
                    // fall back to it (resuming) instead of reconnecting.
                    // Tell the peer over Bluetooth to close its Wi-Fi side
                    // now, so its reader releases the partial for resume
                    // instead of noticing the drop late (half-open TCP).
                    if (connected) sendFrame(F_WIFI_BYE, "");
                    closeWifi();
                    wifiFailedThisFile = true;
                    if (connected && !noAutoReconnect) {
                        log("Wi-Fi transfer dropped during " + name + " ("
                                + (e.getMessage() != null ? e.getMessage()
                                   : e.getClass().getSimpleName())
                                + ") — falling back to Bluetooth to resume…");
                        status("Wi-Fi dropped — resuming " + name + " over Bluetooth…");
                        continue;
                    }
                }
                if (noAutoReconnect) {
                    log("Send stopped " + name + ": disconnected manually. "
                            + "Resend later — it will resume.");
                    status("Send stopped: " + name);
                    return;
                }
                // One clear log line, then reconnect + resume. 0.03 kept
                // writing every remaining chunk, spamming Broken pipe.
                log("Connection dropped during " + name + " ("
                        + (e.getMessage() != null ? e.getMessage()
                           : e.getClass().getSimpleName())
                        + "), attempt " + attempt + "/6 — reconnecting to resume…");
                status("Connection dropped — reconnecting to resume " + name + "…");
                closeConnection(true);
            }
        }
        log("Send failed " + name + " after 6 attempts. Resend later — it will resume.");
        status("Send failed: " + name);
    }

    private boolean waitForReconnect(String target) {
        autoReconnectName = target;
        status("Reconnecting to " + target + " to resume…");
        // The other side resumes advertising on disconnect; scan for it.
        // (If it connects to us first, onConnected wakes us the same way.)
        uiThreadOrDirect(this::startScan);
        long deadline = System.currentTimeMillis() + 45_000;
        synchronized (connLock) {
            while (System.currentTimeMillis() < deadline) {
                if (connected && target.equals(peerName)) {
                    autoReconnectName = "";
                    return true;
                }
                try { connLock.wait(1000); } catch (InterruptedException ignored) {}
            }
        }
        autoReconnectName = "";
        stopScan();
        return connected && target.equals(peerName);
    }

    /** One connected attempt. Returns true only on receiver ACK ok. */
    private boolean sendAttempt(Uri uri, String name, long size, String mime,
                                String sha, FrameChannel channel) throws Exception {
        activeSendChannel = channel;
        lastPingSent = 0;
        boolean wifi = channel.wifi();
        int chunk = wifi ? WIFI_CHUNK : CHUNK;
        int window = wifi ? WIFI_WINDOW : WINDOW;
        readyLatch = new CountDownLatch(1); readyOffset = -1;
        ackLatch = new CountDownLatch(1); ackResult = "";
        channel.write(F_FILE_BEGIN,
                (name + "\n" + size + "\n" + mime + "\n" + sha)
                        .getBytes(StandardCharsets.UTF_8));
        long offset = 0;
        boolean ready = false;
        long readyDeadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < readyDeadline) {
            maybePing(wifi);
            if (readyLatch.await(500, TimeUnit.MILLISECONDS)) { ready = true; break; }
            if (wifi && !((WifiChannel) channel).open)
                throw new IOException("Wi-Fi dropped before transfer started");
        }
        if (ready && readyOffset >= 0 && readyOffset <= size) {
            offset = readyOffset;
        } else {
            log("No resume reply from " + peerName
                    + " (older Catbox?) — sending from the start");
        }
        if (offset > 0) log("Resuming " + name + " at "
                + (size > 0 ? offset * 100 / size : 100) + "%");
        progressAcked = offset;
        long filePos = 0, sentBytes = 0, t0 = System.currentTimeMillis();
        long lastAckValue = offset, lastAckTime = System.currentTimeMillis();
        try (InputStream in = new BufferedInputStream(
                act().getContentResolver().openInputStream(uri), 65536)) {
            if (in == null) throw new IOException("Cannot open file");
            byte[] buf = new byte[chunk]; int n;
            while ((n = in.read(buf)) > 0) {
                if (filePos + n > offset) {
                    int from = (int) Math.max(0, offset - filePos);
                    int len = n - from;
                    // Pace to the receiver: never run more than WINDOW
                    // ahead of its progress ACKs (MediaStore write speed
                    // and L2CAP credits become the limit, not our buffer).
                    while (filePos + n - progressAcked > window) {
                        maybePing(wifi);
                        if (!wifi && !connected) throw new IOException("Disconnected");
                        if (wifi && !((WifiChannel) channel).open)
                            throw new IOException("Wi-Fi dropped mid-transfer");
                        synchronized (progressLock) { progressLock.wait(1000); }
                        if (progressAcked != lastAckValue) {
                            lastAckValue = progressAcked;
                            lastAckTime = System.currentTimeMillis();
                        } else if (System.currentTimeMillis() - lastAckTime > 30_000) {
                            throw new IOException("No progress from receiver for 30s");
                        }
                    }
                    channel.write(F_FILE_DATA,
                            from == 0 && len == n ? Arrays.copyOf(buf, n)
                                                  : Arrays.copyOfRange(buf, from, n));
                    sentBytes += len;
                }
                filePos += n;
                maybePing(wifi);
                progress("Sending", name, Math.max(filePos, offset), size);
            }
        }
        channel.write(F_FILE_END, sha.getBytes(StandardCharsets.UTF_8));
        boolean acked = false;
        long ackDeadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < ackDeadline) {
            maybePing(wifi);
            if (ackLatch.await(500, TimeUnit.MILLISECONDS)) { acked = true; break; }
            if (wifi && !((WifiChannel) channel).open)
                throw new IOException("Wi-Fi dropped before confirmation");
        }
        boolean ok = acked && ackResult.startsWith("ok");
        if (!ok && !wifi && !connected)
            throw new IOException("Disconnected before confirmation");
        if (!ok && wifi && ackResult.isEmpty())
            throw new IOException("Wi-Fi confirmation timed out");
        long secs = Math.max(1, (System.currentTimeMillis() - t0) / 1000);
        if (ok) {
            log("Sent " + name + " via " + (wifi ? "Wi-Fi" : "Bluetooth")
                    + " (" + human(size)
                    + (offset > 0 ? ", resumed at " + (size > 0 ? offset * 100 / size : 100) + "%" : "")
                    + ", ~" + human(sentBytes / secs) + "/s)");
            status("Sent " + name);
        }
        return ok;
    }

    /** Bluetooth heartbeat while file frames run over Wi-Fi, so the
     *  verified link is never idle long enough for power saving to drop it. */
    private void maybePing(boolean wifi) {
        if (!wifi || !connected) return;
        long now = System.currentTimeMillis();
        if (now - lastPingSent < 10_000) return;
        lastPingSent = now;
        try { sendFrameOrThrow(F_PING, ""); } catch (Exception ignored) {}
    }

    private void progress(String verb, String name, long done, long total) {
        if (total > 0 && (done == total || done % (256 * 1024) < CHUNK))
            status(verb + " " + name + "  " + (done * 100 / total) + "%");
    }

    // ---------------- files: receive ----------------
    private synchronized void beginReceive(String text, FrameChannel reply) throws Exception {
        String[] parts = text.split("\n", -1);
        String name = sanitize(parts[0]);
        long size = Long.parseLong(parts[1]);
        String mime = parts.length > 2 ? parts[2] : "application/octet-stream";
        String sha = parts.length > 3 ? parts[3].trim() : "";
        recvAlreadyDone = false;
        recvViaWifi = reply.wifi();
        // A BEGIN on a different channel supersedes any stale Wi-Fi side.
        if (wifiChannel != null && reply != wifiChannel) closeWifi();
        // Same file already received and published (final ACK was lost):
        // tell the sender it is done instead of taking a duplicate copy.
        if (name.equals(lastDoneName) && size == lastDoneSize
                && !sha.isEmpty() && sha.equalsIgnoreCase(lastDoneSha)) {
            recvName = name; recvSize = size; recvSha = sha; recvGot = size;
            recvAlreadyDone = true;
            recvChannel = reply;
            log("Already have " + name + " — telling sender it is complete");
            reply.write(F_FILE_READY, String.valueOf(size).getBytes(StandardCharsets.UTF_8));
            return;
        }
        // Resumable partial of this exact file? recvOut may still be open
        // if the previous channel (Wi-Fi) dropped half-open and its reader
        // has not noticed yet — that was the 0.05 fallback losing the
        // partial and restarting. This method is synchronized with
        // receiveData, so closing/flushing here cannot interleave.
        if (recvUri != null && name.equals(recvName)
                && size == recvSize && recvGot > 0 && recvGot < recvSize
                && (sha.isEmpty() || sha.equalsIgnoreCase(recvSha))) {
            if (recvOut != null) {
                try { recvOut.flush(); recvOut.close(); } catch (Exception ignored) {}
                recvOut = null;
            }
            if (recvDigest == null) { // process restarted: rehash the partial
                recvDigest = MessageDigest.getInstance("SHA-256");
                try (InputStream in = new BufferedInputStream(
                        act().getContentResolver().openInputStream(recvUri), 65536)) {
                    byte[] buf = new byte[65536]; int n;
                    while (in != null && (n = in.read(buf)) > 0)
                        recvDigest.update(buf, 0, n);
                }
            }
            OutputStream raw = act().getContentResolver().openOutputStream(recvUri, "wa");
            if (raw == null) throw new IOException("Cannot reopen partial file");
            recvOut = new BufferedOutputStream(raw, 65536);
            recvSha = sha;
            recvChannel = reply;
            lastProgressAckSent = recvGot;
            persistPartial();
            log("Resuming receive of " + name + " at "
                    + (size > 0 ? recvGot * 100 / size : 0) + "%");
            status("Receiving " + name + " from " + peerName
                    + (reply.wifi() ? " over Wi-Fi…" : "…"));
            receiving = true;
            reply.write(F_FILE_READY, String.valueOf(recvGot).getBytes(StandardCharsets.UTF_8));
            return;
        }
        // Fresh file: drop any stale partial from a different file.
        try { if (recvOut != null) recvOut.close(); } catch (Exception ignored) {}
        recvOut = null;
        if (recvUri != null) {
            try { act().getContentResolver().delete(recvUri, null, null); }
            catch (Exception ignored) {}
            recvUri = null;
        }
        recvName = name; recvSize = size; recvSha = sha; recvGot = 0;
        lastProgressAckSent = 0;
        recvDigest = MessageDigest.getInstance("SHA-256");
        recvUri = insertCatboxFile(recvName, mime);
        if (recvUri == null) throw new IOException("Cannot create file in Documents/Catbox Files");
        OutputStream raw = act().getContentResolver().openOutputStream(recvUri);
        if (raw == null) throw new IOException("Cannot open output file");
        recvOut = new BufferedOutputStream(raw, 65536);
        recvChannel = reply;
        persistPartial();
        status("Receiving " + recvName + " from " + peerName
                + (reply.wifi() ? " over Wi-Fi…" : "…"));
        receiving = true;
        reply.write(F_FILE_READY, "0".getBytes(StandardCharsets.UTF_8));
    }

    private Uri insertCatboxFile(String name, String mime) {
        // Primary: Documents/Catbox Files through the Files collection
        // (allowed primary directories for it are Download and Documents).
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOCUMENTS + "/Catbox Files");
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        try {
            Uri u = act().getContentResolver().insert(
                    MediaStore.Files.getContentUri("external"), v);
            if (u != null) return u;
        } catch (Exception e) { log("Documents insert failed: " + e.getMessage()); }
        // Fallback: Download/Catbox Files, still visible in the file manager.
        v.put(MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/Catbox Files");
        try {
            Uri u = act().getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (u != null) log("Saved to Download/Catbox Files (Documents was rejected)");
            return u;
        } catch (Exception e) {
            log("Download insert failed: " + e.getMessage());
            return null;
        }
    }

    private synchronized void receiveData(byte[] payload, FrameChannel reply) throws Exception {
        if (reply != recvChannel) return;  // stale channel frame
        if (recvOut == null) return;
        recvOut.write(payload);
        recvDigest.update(payload);
        recvGot += payload.length;
        progress("Receiving", recvName, recvGot, recvSize);
        if (recvGot - lastProgressAckSent
                >= (reply.wifi() ? WIFI_ACK_EVERY : ACK_EVERY)) {
            lastProgressAckSent = recvGot;
            // Flush before ACKing progress, so ACKed bytes are really on
            // disk if the process dies and the partial is resumed later.
            try { recvOut.flush(); } catch (Exception ignored) {}
            persistPartial();
            reply.write(F_FILE_PROGRESS,
                    String.valueOf(recvGot).getBytes(StandardCharsets.UTF_8));
        }
    }

    private synchronized void finishReceive(String expectedSha, FrameChannel reply) throws Exception {
        if (reply != recvChannel) return;  // stale channel frame
        recvChannel = null;
        receiving = false;
        if (recvAlreadyDone) {
            recvAlreadyDone = false;
            reply.write(F_FILE_ACK, "ok".getBytes(StandardCharsets.UTF_8));
            return;
        }
        boolean ok = recvOut != null && recvGot == recvSize
                && hex(recvDigest.digest()).equalsIgnoreCase(expectedSha);
        if (recvOut != null) { recvOut.flush(); recvOut.close(); recvOut = null; }
        if (recvUri != null) {
            if (ok) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.IS_PENDING, 0);
                try { act().getContentResolver().update(recvUri, v, null, null); }
                catch (Exception ignored) {}
                lastDoneName = recvName; lastDoneSize = recvSize;
                lastDoneSha = expectedSha;
                persistLastDone();
                log("Received " + recvName + " (" + human(recvSize)
                        + ") → Documents/Catbox Files");
                status("Received " + recvName);
            } else {
                try { act().getContentResolver().delete(recvUri, null, null); }
                catch (Exception ignored) {}
                log("Receive failed check: " + recvName
                        + " (got " + human(recvGot) + " of " + human(recvSize) + ")");
            }
            recvUri = null; recvGot = 0; recvDigest = null;
            persistPartial();
        }
        reply.write(F_FILE_PROGRESS,
                String.valueOf(recvSize).getBytes(StandardCharsets.UTF_8));
        reply.write(F_FILE_ACK, (ok ? "ok" : "fail").getBytes(StandardCharsets.UTF_8));
    }


    // ---------------- Wi-Fi fast path (0.05) ----------------
    // Bluetooth does discovery + number pairing + remembered auth. Only
    // after that verified link exists may a sender ask (over Bluetooth) for
    // a one-time Wi-Fi endpoint; file frames then run over TCP on the same
    // Wi-Fi/hotspot LAN, AES-GCM encrypted under keys derived from the
    // pairing secret + one-time token. Any failure falls back to Bluetooth.

    interface FrameChannel {
        void write(int type, byte[] payload) throws IOException;
        boolean wifi();
    }

    private FrameChannel btChannel() { return btChannelInstance; }

    /** Pick Wi-Fi if it can be set up over the verified Bluetooth link. */
    private FrameChannel chooseChannel() {
        WifiChannel wc = wifiChannel;
        if (wc != null && wc.open && wc.senderRole) return wc;
        if (wc != null && (!wc.open || !wc.senderRole)) closeWifi();
        if (wifiFailedThisFile || !connected) return btChannel();
        if (!peerWifiCapable) {
            wifiFailedThisFile = true;
            log("Peer Catbox has no Wi-Fi transfer — sending over Bluetooth");
            return btChannel();
        }
        if (lanAddresses().isEmpty()) {
            wifiFailedThisFile = true;
            log("No Wi-Fi network address — sending over Bluetooth");
            return btChannel();
        }
        try {
            return establishWifi();
        } catch (Exception e) {
            wifiFailedThisFile = true;
            closeWifi();
            log("Wi-Fi unavailable (" + (e.getMessage() != null ? e.getMessage()
                    : e.getClass().getSimpleName())
                    + ") — sending over Bluetooth");
            return btChannel();
        }
    }

    private WifiChannel establishWifi() throws Exception {
        String secret = secretFor(peerName);
        if (secret == null) throw new IOException("no pairing secret");
        wifiOfferLatch = new CountDownLatch(1);
        wifiOffer = "";
        sendFrameOrThrow(F_WIFI_REQUEST, username());
        if (!wifiOfferLatch.await(4, TimeUnit.SECONDS) || wifiOffer.isEmpty())
            throw new IOException("peer did not offer Wi-Fi");
        String[] lines = wifiOffer.split("\n", -1);
        int port = Integer.parseInt(lines[0].trim());
        String token = lines[1].trim();
        Exception last = null;
        for (int i = 2; i < lines.length; i++) {
            String ip = lines[i].trim();
            if (ip.isEmpty()) continue;
            Socket sock = new Socket();
            try {
                sock.connect(new InetSocketAddress(ip, port), 3000);
                sock.setTcpNoDelay(true);
                sock.setKeepAlive(true);
                try {
                    sock.setReceiveBufferSize(262144);
                    sock.setSendBufferSize(262144);
                } catch (Exception ignored) {}
                // Read timeout so a half-open Wi-Fi channel is detected
                // and released instead of blocking the reader forever.
                sock.setSoTimeout(120_000);
                // Prove the pairing secret; token/secret never go over Wi-Fi.
                OutputStream raw = sock.getOutputStream();
                raw.write((hmac(secret, "wifi-hello|" + token + "|"
                        + username() + "|" + peerName) + "\n")
                        .getBytes(StandardCharsets.UTF_8));
                raw.flush();
                WifiChannel channel = new WifiChannel(sock, secret, token, true);
                wifiOkLatch = new CountDownLatch(1);
                wifiSendChannel = channel;
                new Thread(() -> wifiReader(channel), "catbox-wifi").start();
                if (!wifiOkLatch.await(5, TimeUnit.SECONDS))
                    throw new IOException("Wi-Fi handshake timed out");
                if (!connected) throw new IOException("Bluetooth link dropped");
                wifiChannel = channel;
                log("Wi-Fi transfer ready via " + ip + " (verified over Bluetooth)");
                status("Sending to " + peerName + " over Wi-Fi…");
                return channel;
            } catch (Exception e) {
                last = e;
                try { sock.close(); } catch (Exception ignored) {}
            }
        }
        throw last != null ? last : new IOException("no Wi-Fi address worked");
    }

    /** Receiver side: offer a one-time TCP endpoint over Bluetooth. */
    private void handleWifiRequest() {
        try {
            if (wifiChannel != null && !wifiChannel.open) closeWifi();
            if (!connected || sending || receiving || wifiChannel != null) {
                sendFrame(F_WIFI_UNAVAILABLE, "busy");
                return;
            }
            acquireWifiLock();
            List<String> ips = lanAddresses();
            String secret = secretFor(peerName);
            if (ips.isEmpty() || secret == null) {
                log("Wi-Fi requested but no Wi-Fi address here — peer will use Bluetooth");
                sendFrame(F_WIFI_UNAVAILABLE, "no wifi");
                return;
            }
            String token = randomB64(18);
            ServerSocket server = new ServerSocket(0);
            server.setSoTimeout(15_000);
            StringBuilder offer = new StringBuilder();
            offer.append(server.getLocalPort()).append('\n').append(token);
            for (String ip : ips) offer.append('\n').append(ip);
            sendFrame(F_WIFI_OFFER, offer.toString());
            new Thread(() -> acceptWifi(server, secret, token), "catbox-wifi-accept").start();
        } catch (Exception e) {
            log("Wi-Fi offer failed: " + e.getMessage());
            sendFrame(F_WIFI_UNAVAILABLE, "error");
        }
    }

    private void acceptWifi(ServerSocket server, String secret, String token) {
        Socket sock = null;
        try {
            sock = server.accept();
            sock.setTcpNoDelay(true);
            sock.setKeepAlive(true);
            try {
                sock.setReceiveBufferSize(262144);
                sock.setSendBufferSize(262144);
            } catch (Exception ignored) {}
            sock.setSoTimeout(10_000);
            String hello = readLine(sock.getInputStream());
            String expect = hmac(secret, "wifi-hello|" + token + "|"
                    + peerName + "|" + username());
            if (!connected || !expect.equals(hello)) {
                log("Wi-Fi connection rejected (not the Bluetooth-verified peer)");
                sock.close();
                return;
            }
            sock.setSoTimeout(120_000);
            WifiChannel channel = new WifiChannel(sock, secret, token, false);
            wifiChannel = channel;
            channel.write(F_WIFI_OK, new byte[0]);
            log("Wi-Fi transfer connected from " + peerName
                    + " (verified over Bluetooth)");
            wifiReader(channel);
        } catch (Exception e) {
            log("Wi-Fi offer expired/unused: "
                    + (e.getMessage() != null ? e.getMessage()
                       : e.getClass().getSimpleName()));
            try { if (sock != null) sock.close(); } catch (Exception ignored) {}
        } finally {
            try { server.close(); } catch (Exception ignored) {}
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0 && c != '\n') {
            if (o.size() > 512) throw new IOException("hello too long");
            if (c != '\r') o.write(c);
        }
        return o.toString("UTF-8").trim();
    }

    private void wifiReader(WifiChannel channel) {
        try {
            while (channel.open) {
                WifiChannel.Frame f = channel.readFrame();
                handleFrame(f.type, f.payload, channel);
                if (f.type == F_WIFI_BYE) break;
            }
        } catch (Exception e) {
            if (!channel.expectedClose)
                log("Wi-Fi channel closed: " + (e.getMessage() != null
                        ? e.getMessage() : e.getClass().getSimpleName()));
        } finally {
            if (wifiChannel == channel) wifiChannel = null;
            if (wifiSendChannel == channel) {
                wifiSendChannel = null;
                CountDownLatch ol = wifiOkLatch;
                if (ol != null) ol.countDown();
            }
            channel.close();
            synchronized (this) {
                // Only touch receive state if this channel is still the
                // live receive channel; Bluetooth fallback may already
                // have taken over the same file (stale reader must not
                // close the Bluetooth receive stream).
                if (recvChannel == channel) {
                    recvChannel = null;
                    receiving = false;
                    try { if (recvOut != null) recvOut.close(); }
                    catch (Exception ignored) {}
                    recvOut = null;
                    if (recvUri != null && recvGot > 0 && recvGot < recvSize) {
                        log("Kept partial " + recvName + " at "
                                + (recvGot * 100 / Math.max(1, recvSize))
                                + "% — Bluetooth fallback will resume it");
                        persistPartial();
                    }
                }
            }
            synchronized (progressLock) { progressLock.notifyAll(); }
        }
    }

    private void closeWifi() {
        WifiChannel wc = wifiChannel;
        wifiChannel = null;
        if (wifiSendChannel == wc) wifiSendChannel = null;
        if (wc != null) { wc.expectedClose = true; wc.close(); }
    }

    /** Private IPv4 addresses on Wi-Fi/hotspot/ethernet interfaces. */
    private List<String> lanAddresses() {
        List<String> wlan = new ArrayList<>(), other = new ArrayList<>();
        try {
            java.util.Enumeration<NetworkInterface> ifs =
                    NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() != null
                        ? ni.getName().toLowerCase(Locale.US) : "";
                boolean wifiIface = name.startsWith("wlan") || name.startsWith("ap");
                if (!wifiIface && !name.startsWith("eth")
                        && !name.startsWith("rndis")) continue;
                java.util.Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && a.isSiteLocalAddress())
                        (wifiIface ? wlan : other).add(a.getHostAddress());
                }
            }
        } catch (Exception ignored) {}
        wlan.addAll(other);
        return wlan;
    }

    /** Encrypted framed channel over a TCP (Wi-Fi) socket. */
    static class WifiChannel implements FrameChannel {
        static class Frame { int type; byte[] payload; }
        final Socket socket;
        final DataInputStream in;
        final DataOutputStream out;
        final byte[] sendKey, recvKey;
        final Object lock = new Object();
        long sendCtr = 0, recvCtr = 0;
        volatile boolean open = true, expectedClose = false;
        final boolean senderRole;

        WifiChannel(Socket socket, String secretB64, String token,
                    boolean iAmSender) throws Exception {
            this.socket = socket;
            this.senderRole = iAmSender;
            this.in = new DataInputStream(
                    new BufferedInputStream(socket.getInputStream(), 262144));
            this.out = new DataOutputStream(
                    new BufferedOutputStream(socket.getOutputStream(), 262144));
            sendKey = derive(secretB64, (iAmSender ? "wifi-send|" : "wifi-recv|") + token);
            recvKey = derive(secretB64, (iAmSender ? "wifi-recv|" : "wifi-send|") + token);
        }

        private static byte[] derive(String secretB64, String label) throws Exception {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(
                    Base64.decode(secretB64, Base64.NO_WRAP), "HmacSHA256"));
            return mac.doFinal(label.getBytes(StandardCharsets.UTF_8));
        }

        private static byte[] crypt(int mode, byte[] key, long ctr, byte[] data)
                throws Exception {
            byte[] iv = new byte[12];
            for (int i = 0; i < 8; i++) iv[11 - i] = (byte) (ctr >>> (8 * i));
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, iv));
            return c.doFinal(data);
        }

        @Override public void write(int type, byte[] payload) throws IOException {
            synchronized (lock) {
                if (!open) throw new IOException("Wi-Fi channel closed");
                try {
                    byte[] enc = crypt(Cipher.ENCRYPT_MODE, sendKey, sendCtr++, payload);
                    byte[] frame = new byte[5 + enc.length];
                    frame[0] = (byte) type;
                    frame[1] = (byte) (enc.length >>> 24);
                    frame[2] = (byte) (enc.length >>> 16);
                    frame[3] = (byte) (enc.length >>> 8);
                    frame[4] = (byte) enc.length;
                    System.arraycopy(enc, 0, frame, 5, enc.length);
                    out.write(frame);
                    out.flush();
                } catch (IOException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IOException("Wi-Fi encrypt failed: " + e.getMessage());
                }
            }
        }

        @Override public boolean wifi() { return true; }

        Frame readFrame() throws Exception {
            Frame f = new Frame();
            f.type = in.readByte();
            int len = in.readInt();
            if (len < 16 || len > 2_000_000) throw new IOException("Bad Wi-Fi frame");
            byte[] enc = new byte[len];
            in.readFully(enc);
            f.payload = crypt(Cipher.DECRYPT_MODE, recvKey, recvCtr++, enc);
            return f;
        }

        void close() {
            open = false;
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    // ---------------- framing / crypto helpers ----------------
    private void sendFrame(int type, String text) {
        sendFrame(type, text.getBytes(StandardCharsets.UTF_8));
    }
    private void sendFrame(int type, byte[] payload) {
        try { sendFrameOrThrow(type, payload); }
        catch (Exception e) { log("Send error: " + e.getMessage()); }
    }
    private void sendFrameOrThrow(int type, String text) throws IOException {
        sendFrameOrThrow(type, text.getBytes(StandardCharsets.UTF_8));
    }
    private void sendFrameOrThrow(int type, byte[] payload) throws IOException {
        DataOutputStream o = out;
        if (o == null) throw new IOException("Not connected");
        synchronized (writeLock) { writeFrame(o, type, payload); }
    }
    private static void writeFrame(DataOutputStream o, int type, byte[] payload)
            throws IOException {
        // One socket write per frame: separate 1-byte/4-byte header writes
        // each become their own L2CAP SDU and waste credits/connection
        // events, which is part of why 0.03 crawled at ~24 KB/s.
        byte[] frame = new byte[5 + payload.length];
        frame[0] = (byte) type;
        frame[1] = (byte) (payload.length >>> 24);
        frame[2] = (byte) (payload.length >>> 16);
        frame[3] = (byte) (payload.length >>> 8);
        frame[4] = (byte) payload.length;
        System.arraycopy(payload, 0, frame, 5, payload.length);
        o.write(frame);
        o.flush();
    }

    private String randomB64(int bytes) {
        byte[] b = new byte[bytes]; random.nextBytes(b);
        return Base64.encodeToString(b, Base64.NO_WRAP);
    }
    private String hmac(String secretB64, String msg) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(Base64.decode(secretB64, Base64.NO_WRAP), "HmacSHA256"));
        return Base64.encodeToString(
                mac.doFinal(msg.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }
    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x));
        return sb.toString();
    }
    private static String sanitize(String name) {
        if (name == null || name.trim().isEmpty()) return "file";
        String n = name.replaceAll("[/\\\\]", "_").trim();
        return n.isEmpty() || n.equals(".") || n.equals("..") ? "file" : n;
    }
    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[16384]; int n;
        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        return o.toByteArray();
    }
    private static String human(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
    }
    // kept for mime-by-extension fallback if a provider reports none
    @SuppressWarnings("unused")
    private String mimeFor(String name) {
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                    name.substring(dot + 1).toLowerCase(Locale.US));
            if (m != null) return m;
        }
        return "application/octet-stream";
    }
}
