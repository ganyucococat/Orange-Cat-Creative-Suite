package com.orangecat.catbox;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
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
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.CancellationSignal;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.MimeTypeMap;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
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
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Orange Catbox 0.02
 *
 * Discovery: BLE advertisement carrying magic + L2CAP PSM + username.
 * Transport: BLE L2CAP connection-oriented channel (socket stream, API 29+).
 * RFCOMM was not used: it needs classic discovery/bonding, a BLE scan result
 * address is a rotating private address (not the classic BD_ADDR), and an app
 * cannot read its own classic MAC on modern Android.
 * Pairing: both devices tap the correct number out of three; a shared secret
 * is then stored so remembered devices reconnect with an HMAC challenge and
 * no number step. Files land in Documents/Catbox Files via MediaStore.
 */
public class MainActivity extends Activity {
    private static final int MFR_ID = 0xFFFF;
    private static final byte[] MAGIC = {'O', 'C', 'B', '1'};
    private static final int REQ_PERM = 10, REQ_BT = 11, REQ_FILES = 12, REQ_MEDIA = 13;

    private static final int F_HELLO = 1, F_PAIR_START = 2, F_PAIR_CHOICE = 3,
            F_PAIR_OK = 4, F_PAIR_FAIL = 5, F_AUTH_RESP = 6, F_AUTH_CONFIRM = 7,
            F_AUTH_OK = 8, F_AUTH_FAIL = 9, F_FILE_BEGIN = 10, F_FILE_DATA = 11,
            F_FILE_END = 12, F_FILE_ACK = 13, F_BUSY = 14, F_BYE = 15;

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

    // receiving file state
    private OutputStream recvOut; private Uri recvUri; private String recvName = "";
    private long recvSize = 0, recvGot = 0; private MessageDigest recvDigest;

    private ScrollView mainScroll;
    private String screen = "main";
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
        buildUi();
        usernameBox.setText(prefs.getString("username", ""));
        refreshRemembered();
        ensurePermissionsThenStart();
    }

    @Override protected void onDestroy() {
        stopScan(); stopAdvertising(); closeConnection(false);
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        super.onDestroy();
    }

    // ---------------- UI ----------------
    private TextView label(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(Color.rgb(30, 30, 60));
        t.setPadding(0, 14, 0, 4);
        return t;
    }
    private Button button(String s) {
        Button btn = new Button(this);
        btn.setText(s); btn.setAllCaps(false);
        btn.setBackgroundColor(Color.rgb(255, 121, 0));
        btn.setTextColor(Color.WHITE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 6, 0, 6); btn.setLayoutParams(lp);
        return btn;
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        mainScroll = scroll;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(36, 28, 36, 36);
        root.setBackgroundColor(Color.rgb(255, 248, 240));
        scroll.addView(root);

        TextView title = label("Orange Catbox 0.02", 26, true);
        title.setTextColor(Color.rgb(255, 121, 0));
        root.addView(title);
        statusText = label("", 15, false); root.addView(statusText);

        root.addView(label("Username", 17, true));
        usernameBox = new EditText(this);
        usernameBox.setHint("Username");
        usernameBox.setSingleLine(true);
        root.addView(usernameBox);
        Button save = button("Save Username");
        save.setOnClickListener(v -> saveUsername());
        root.addView(save);

        scanButton = button("Scan");
        scanButton.setOnClickListener(v -> { if (scanning) stopScan(); else startScan(); });
        root.addView(scanButton);

        Button selectFiles = button("Select Files to Send");
        selectFiles.setOnClickListener(v -> showExplorer());
        root.addView(selectFiles);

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
        cancelPair.setOnClickListener(v -> { sendFrame(F_PAIR_FAIL, "cancel"); closeConnection(true); hidePair(); });
        pairBox.addView(cancelPair);
        root.addView(pairBox);

        connectedBox = new LinearLayout(this); connectedBox.setOrientation(LinearLayout.VERTICAL);
        connectedBox.setVisibility(View.GONE);
        connectedText = label("", 18, true); connectedBox.addView(connectedText);
        Button send = button("Send Files");
        send.setOnClickListener(v -> showExplorer());
        connectedBox.addView(send);
        Button disconnect = button("Disconnect");
        disconnect.setOnClickListener(v -> { sendFrame(F_BYE, ""); closeConnection(true); });
        connectedBox.addView(disconnect);
        root.addView(connectedBox);

        root.addView(label("Remembered", 17, true));
        rememberedBox = new LinearLayout(this); rememberedBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(rememberedBox);

        logText = label("", 14, false); root.addView(logText);
        setContentView(scroll);
    }

    private void showMain() {
        screen = "main";
        setContentView(mainScroll);
        connectedBox.setVisibility(connected ? View.VISIBLE : View.GONE);
        if (connected) connectedText.setText("Connected: " + peerName);
        refreshNearby(); refreshRemembered();
    }

    @Override public void onBackPressed() {
        if (screen.equals("explorer")) {
            if (!ePath.isEmpty()) { // up one folder first, like Shorts
                String p = ePath.endsWith("/") ? ePath.substring(0, ePath.length() - 1) : ePath;
                int sl = p.lastIndexOf('/');
                ePath = sl >= 0 ? p.substring(0, sl + 1) : "";
                eShowLimit = 240; refreshExplorer();
            } else showMain();
            return;
        }
        super.onBackPressed();
    }

    private void status(String s) { runOnUiThread(() -> {
        statusText.setText(s);
        if (screen.equals("explorer") && eStatus != null) eStatus.setText(s);
    }); }
    private void log(String s) {
        runOnUiThread(() -> logText.setText(s + "\n" + logText.getText()));
    }
    private void toast(String s) { runOnUiThread(() ->
            Toast.makeText(this, s, Toast.LENGTH_LONG).show()); }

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
                if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
        } else if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), REQ_PERM);
            status("Allow Nearby devices permission");
            return;
        }
        startBluetooth();
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req == REQ_PERM) ensurePermissionsThenStart();
        if (req == REQ_MEDIA) {
            if (hasMediaPerm()) loadAllFiles();
            else { toast("File access needed to show your files"); refreshExplorer(); }
        }
    }

    private void startBluetooth() {
        try {
            if (!adapter.isEnabled()) {
                status("Turn Bluetooth on");
                startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_BT);
                return;
            }
        } catch (SecurityException e) { status("Bluetooth permission missing"); return; }
        startServer();
        restartAdvertising();
        status(username().isEmpty() ? "Set a username, then Scan"
                : "Visible as " + username() + ". Tap Scan to find the other device.");
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_BT) startBluetooth();
        if (req == REQ_FILES && res == RESULT_OK && data != null) {
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null)
                for (int i = 0; i < data.getClipData().getItemCount(); i++)
                    uris.add(data.getClipData().getItemAt(i).getUri());
            else if (data.getData() != null) uris.add(data.getData());
            if (!uris.isEmpty()) new Thread(() -> sendFiles(uris)).start();
        }
    }

    // ---------------- server + advertising ----------------
    private void startServer() {
        if (serverSocket != null) return;
        new Thread(() -> {
            try {
                serverSocket = adapter.listenUsingInsecureL2capChannel();
                psm = serverSocket.getPsm();
                runOnUiThread(this::restartAdvertising);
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
                    new Thread(() -> runConnection(s)).start();
                }
            } catch (Exception e) {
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
            runOnUiThread(() -> scanButton.setText("Scan"));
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
    }

    private void startScan() {
        if (username().isEmpty()) { toast("Set a username first"); return; }
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) { toast("BLE scanner not available"); return; }
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        try {
            scanner.startScan(null, settings, scanCallback);
            scanning = true; scanButton.setText("Stop Scan");
            status("Scanning… keep Orange Catbox open on both devices");
        } catch (SecurityException e) { toast("Scan permission missing"); }
    }

    private void stopScan() {
        try { if (scanner != null && scanning) scanner.stopScan(scanCallback); }
        catch (Exception ignored) {}
        scanning = false;
        runOnUiThread(() -> scanButton.setText("Scan"));
    }

    private void refreshNearby() {
        runOnUiThread(() -> {
            nearbyBox.removeAllViews();
            List<Peer> peers;
            synchronized (found) { peers = new ArrayList<>(found.values()); }
            if (peers.isEmpty()) {
                nearbyBox.addView(label("No one found yet", 15, false));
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
        runOnUiThread(() -> {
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
        stopScan();
        connecting = true; iAmInitiator = true; peerName = p.username;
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
                status("Connect failed. Keep both apps open and try again.");
            }
        }).start();
    }

    private void runConnection(BluetoothSocket s) {
        try {
            out = new DataOutputStream(s.getOutputStream());
            DataInputStream in = new DataInputStream(s.getInputStream());
            // 0.01 bug: this ran on the connection thread and threw
            // CalledFromWrongThreadException, killing every connection
            // before pairing. Window/view touches must be on the UI thread.
            runOnUiThread(() -> getWindow().addFlags(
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
                handleFrame(type, payload);
            }
        } catch (Exception e) {
            if (connected || connecting) log("Disconnected: " + e.getMessage());
        } finally {
            closeConnection(true);
        }
    }

    private void handleFrame(int type, byte[] payload) throws Exception {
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
                log(peerName + " disconnected");
                closeConnection(true);
                break;
            case F_FILE_BEGIN: beginReceive(text); break;
            case F_FILE_DATA: receiveData(payload); break;
            case F_FILE_END: finishReceive(text.trim()); break;
            case F_FILE_ACK:
                ackResult = text;
                CountDownLatch l = ackLatch;
                if (l != null) l.countDown();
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
        // pairing timeout
        new Thread(() -> {
            try { Thread.sleep(90_000); } catch (InterruptedException ignored) {}
            if (!connected && connecting) {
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
        runOnUiThread(() -> {
            if (screen.equals("explorer")) showMain();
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

    private void hidePair() { runOnUiThread(() -> pairBox.setVisibility(View.GONE)); }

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
        runOnUiThread(() -> {
            connectedBox.setVisibility(View.VISIBLE);
            connectedText.setText("Connected: " + peerName);
            status("Connected to " + peerName + ". Files go to Documents/Catbox Files");
            if (eSendBtn != null) eSendBtn.setText("Send Selected to " + peerName);
        });
        log("Connected to " + peerName);
    }

    private synchronized void closeConnection(boolean updateUi) {
        boolean was = connected || connecting;
        connected = false; connecting = false;
        pairCode = -1; myChoice = -1; theirChoice = -1;
        try { if (recvOut != null) recvOut.close(); } catch (Exception ignored) {}
        recvOut = null;
        if (recvUri != null) {
            try { getContentResolver().delete(recvUri, null, null); } catch (Exception ignored) {}
            recvUri = null;
        }
        try { if (socket != null) socket.close(); } catch (Exception ignored) {}
        socket = null; out = null;
        if (updateUi && was) runOnUiThread(() -> {
            connectedBox.setVisibility(View.GONE);
            pairBox.setVisibility(View.GONE);
            status("Not connected");
            if (eSendBtn != null) eSendBtn.setText("Send Selected");
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
    }

    // ---------------- files: send ----------------
    private void pickFiles() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(i, REQ_FILES);
    }

    private void sendFiles(List<Uri> uris) {
        for (Uri uri : uris) {
            if (!connected) { log("Not connected, send stopped"); return; }
            String name = "file"; long size = -1;
            try (Cursor c = getContentResolver().query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                    null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    name = c.getString(0);
                    if (!c.isNull(1)) size = c.getLong(1);
                }
            } catch (Exception ignored) {}
            String mime = getContentResolver().getType(uri);
            if (mime == null) mime = "application/octet-stream";
            name = sanitize(name);
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("Cannot open file");
                // size unknown: read all (picker files normally report size)
                byte[] all = null;
                if (size < 0) { all = readAll(in); size = all.length; }
                sendFrame(F_FILE_BEGIN, name + "\n" + size + "\n" + mime);
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                long sent = 0; long t0 = System.currentTimeMillis();
                if (all != null) {
                    for (int off = 0; off < all.length; off += 16384) {
                        int n = Math.min(16384, all.length - off);
                        digest.update(all, off, n);
                        sendFrame(F_FILE_DATA, Arrays.copyOfRange(all, off, off + n));
                        sent += n; progress("Sending", name, sent, size);
                    }
                } else {
                    byte[] buf = new byte[16384]; int n;
                    while ((n = in.read(buf)) > 0) {
                        digest.update(buf, 0, n);
                        sendFrame(F_FILE_DATA, Arrays.copyOf(buf, n));
                        sent += n; progress("Sending", name, sent, size);
                    }
                }
                ackLatch = new CountDownLatch(1); ackResult = "";
                sendFrame(F_FILE_END, hex(digest.digest()));
                boolean ok = ackLatch.await(60, TimeUnit.SECONDS)
                        && ackResult.startsWith("ok");
                long secs = Math.max(1, (System.currentTimeMillis() - t0) / 1000);
                log((ok ? "Sent " : "Send not confirmed ") + name + " ("
                        + human(size) + ", ~" + human(size / secs) + "/s)");
            } catch (Exception e) {
                log("Send failed " + name + ": " + e.getMessage());
                return;
            }
        }
    }

    private void progress(String verb, String name, long done, long total) {
        if (total > 0 && (done == total || done % (512 * 1024) < 16384))
            status(verb + " " + name + "  " + (done * 100 / total) + "%");
    }

    // ---------------- files: receive ----------------
    private void beginReceive(String text) throws Exception {
        String[] parts = text.split("\n", -1);
        recvName = sanitize(parts[0]);
        recvSize = Long.parseLong(parts[1]);
        String mime = parts.length > 2 ? parts[2] : "application/octet-stream";
        recvGot = 0;
        recvDigest = MessageDigest.getInstance("SHA-256");
        recvUri = insertCatboxFile(recvName, mime);
        if (recvUri == null) throw new IOException("Cannot create file in Documents/Catbox Files");
        recvOut = getContentResolver().openOutputStream(recvUri);
        if (recvOut == null) throw new IOException("Cannot open output file");
        status("Receiving " + recvName + " from " + peerName + "…");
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
            Uri u = getContentResolver().insert(
                    MediaStore.Files.getContentUri("external"), v);
            if (u != null) return u;
        } catch (Exception e) { log("Documents insert failed: " + e.getMessage()); }
        // Fallback: Download/Catbox Files, still visible in the file manager.
        v.put(MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/Catbox Files");
        try {
            Uri u = getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (u != null) log("Saved to Download/Catbox Files (Documents was rejected)");
            return u;
        } catch (Exception e) {
            log("Download insert failed: " + e.getMessage());
            return null;
        }
    }

    private void receiveData(byte[] payload) throws Exception {
        if (recvOut == null) return;
        recvOut.write(payload);
        recvDigest.update(payload);
        recvGot += payload.length;
        progress("Receiving", recvName, recvGot, recvSize);
    }

    private void finishReceive(String expectedSha) throws Exception {
        boolean ok = recvOut != null && recvGot == recvSize
                && hex(recvDigest.digest()).equalsIgnoreCase(expectedSha);
        if (recvOut != null) { recvOut.flush(); recvOut.close(); recvOut = null; }
        if (recvUri != null) {
            if (ok) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.IS_PENDING, 0);
                try { getContentResolver().update(recvUri, v, null, null); }
                catch (Exception ignored) {}
                log("Received " + recvName + " (" + human(recvSize)
                        + ") → Documents/Catbox Files");
                status("Received " + recvName);
            } else {
                try { getContentResolver().delete(recvUri, null, null); }
                catch (Exception ignored) {}
                log("Receive failed check: " + recvName);
            }
            recvUri = null;
        }
        sendFrame(F_FILE_ACK, ok ? "ok" : "fail");
    }

    // ---------------- framing / crypto helpers ----------------
    private void sendFrame(int type, String text) {
        sendFrame(type, text.getBytes(StandardCharsets.UTF_8));
    }
    private void sendFrame(int type, byte[] payload) {
        DataOutputStream o = out;
        if (o == null) return;
        synchronized (writeLock) {
            try { writeFrame(o, type, payload); }
            catch (Exception e) { log("Send error: " + e.getMessage()); }
        }
    }
    private static void writeFrame(DataOutputStream o, int type, byte[] payload)
            throws IOException {
        o.writeByte(type); o.writeInt(payload.length); o.write(payload); o.flush();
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

    // ---------------- file explorer (Shorts-style, any file type) ----------------
    // Mirrors Orange Cat Shorts' Select Files explorer (sidebar locations,
    // favourites, sort, grid/list, tap to tick many, mass select), but lists
    // every file type MediaStore can see, not just video. Non-media files
    // owned by other apps may be hidden by scoped storage; "Other files…"
    // opens the system picker for those.
    static class EFile {
        Uri uri; String name = "", path = "", mime = "";
        long size = 0, date = 0, added = 0;
    }
    private final ArrayList<EFile> eAll = new ArrayList<>();
    private boolean eLoaded = false, eLoading = false, eGrid = true, eSortAsc = false;
    private String eLoc = "Recent", ePath = "", eSort = "Date";
    private int eShowLimit = 240;
    private final LinkedHashSet<String> eSel = new LinkedHashSet<>();
    private LinearLayout eContent, eSide;
    private TextView eCrumb, eSelCount, eStatus;
    private ScrollView eContentScroll;
    private Button eSortBtn, eViewBtn, eSendBtn;
    private final java.util.concurrent.ExecutorService eThumbPool =
            java.util.concurrent.Executors.newFixedThreadPool(4);
    private final LruCache<String, Bitmap> eThumbCache =
            new LruCache<String, Bitmap>(24 * 1024 * 1024) {
                protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
            };

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
    private LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }
    private LinearLayout col() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL); return l;
    }
    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL); return l;
    }
    private TextView etv(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    private GradientDrawable roundBg(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color); g.setCornerRadius(dp(radiusDp)); return g;
    }
    private GradientDrawable roundStroke(int fill, int stroke, int strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill); g.setCornerRadius(dp(14));
        g.setStroke(dp(strokeDp), stroke); return g;
    }
    private Button smallBtn(String s, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(s); b.setAllCaps(false); b.setTextSize(15);
        b.setTextColor(Color.rgb(30, 30, 40));
        b.setBackground(roundBg(Color.rgb(235, 235, 240), 12));
        b.setOnClickListener(click);
        return b;
    }

    private String[] mediaPerms() {
        if (Build.VERSION.SDK_INT >= 33) return new String[]{
                "android.permission.READ_MEDIA_IMAGES",
                "android.permission.READ_MEDIA_VIDEO",
                "android.permission.READ_MEDIA_AUDIO"};
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }
    private boolean hasMediaPerm() {
        for (String p : mediaPerms())
            if (checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) return true;
        return false;
    }

    private void showExplorer() {
        screen = "explorer";
        LinearLayout main = row();
        main.setBackgroundColor(Color.WHITE);
        ScrollView sideScroll = new ScrollView(this);
        sideScroll.setBackgroundColor(Color.rgb(247, 247, 250));
        eSide = col(); eSide.setPadding(dp(10), dp(14), dp(10), dp(14));
        sideScroll.addView(eSide);
        main.addView(sideScroll, lp(dp(250), -1, 0));

        LinearLayout right = col(); right.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout top = row(); top.setGravity(Gravity.CENTER_VERTICAL);
        Button back = smallBtn("← Back", v -> showMain());
        top.addView(back, lp(dp(110), dp(48), 0));
        eCrumb = etv("", 17, Color.rgb(30, 30, 40), true);
        LinearLayout.LayoutParams crumbP = lp(0, -2, 1); crumbP.leftMargin = dp(12);
        top.addView(eCrumb, crumbP);
        eSelCount = etv("", 15, Color.rgb(90, 90, 100), false);
        top.addView(eSelCount, lp(-2, -2, 0));
        Button dots = smallBtn("⋮", v -> explorerDots());
        LinearLayout.LayoutParams dotsP = lp(dp(52), dp(48), 0); dotsP.leftMargin = dp(8);
        top.addView(dots, dotsP);
        right.addView(top, lp(-1, -2, 0));

        LinearLayout bar = row(); bar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams barP = lp(-1, -2, 0);
        barP.topMargin = dp(10); barP.bottomMargin = dp(6);
        eSendBtn = button(connected ? "Send Selected to " + peerName : "Send Selected");
        eSendBtn.setOnClickListener(v -> sendSelected());
        bar.addView(eSendBtn, lp(dp(300), dp(56), 0));
        Button other = smallBtn("Other files…", v -> pickFiles());
        LinearLayout.LayoutParams otherP = lp(-2, dp(48), 0); otherP.leftMargin = dp(10);
        bar.addView(other, otherP);
        View spacer = new View(this); bar.addView(spacer, lp(0, 1, 1));
        eSortBtn = smallBtn("Sort: " + eSort + (eSortAsc ? " ↑" : " ↓"), v -> sortDialog());
        bar.addView(eSortBtn, lp(-2, dp(48), 0));
        eViewBtn = smallBtn(eGrid ? "☰ List" : "▦ Grid", v -> {
            eGrid = !eGrid; eViewBtn.setText(eGrid ? "☰ List" : "▦ Grid");
            refreshExplorer();
        });
        LinearLayout.LayoutParams viewP = lp(-2, dp(48), 0); viewP.leftMargin = dp(8);
        bar.addView(eViewBtn, viewP);
        right.addView(bar, barP);

        LinearLayout bar2 = row(); bar2.setGravity(Gravity.CENTER_VERTICAL);
        Button selAll = smallBtn("Select all shown", v -> selectAllShown());
        bar2.addView(selAll, lp(-2, dp(44), 0));
        Button clear = smallBtn("Clear", v -> { eSel.clear(); refreshSelectionUI(); });
        LinearLayout.LayoutParams clearP = lp(-2, dp(44), 0); clearP.leftMargin = dp(8);
        bar2.addView(clear, clearP);
        eStatus = etv(connected ? "Connected to " + peerName
                        : "Tap files to tick them. Connect first, then Send.",
                14, Color.rgb(90, 90, 100), false);
        LinearLayout.LayoutParams stP = lp(0, -2, 1); stP.leftMargin = dp(14);
        bar2.addView(eStatus, stP);
        LinearLayout.LayoutParams bar2P = lp(-1, -2, 0); bar2P.bottomMargin = dp(8);
        right.addView(bar2, bar2P);

        eContentScroll = new ScrollView(this);
        eContent = col(); eContentScroll.addView(eContent);
        right.addView(eContentScroll, lp(-1, 0, 1));
        main.addView(right, lp(0, -1, 1));
        setContentView(main);

        buildSidebar(); refreshExplorer();
        if (!hasMediaPerm()) {
            List<String> need = new ArrayList<>();
            for (String p : mediaPerms())
                if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
            requestPermissions(need.toArray(new String[0]), REQ_MEDIA);
        } else if (!eLoaded && !eLoading) loadAllFiles();
    }

    private void loadAllFiles() {
        eLoading = true; refreshExplorer();
        new Thread(() -> {
            ArrayList<EFile> out = new ArrayList<>();
            try {
                String[] cols = {MediaStore.Files.FileColumns._ID,
                        MediaStore.Files.FileColumns.DISPLAY_NAME,
                        MediaStore.Files.FileColumns.SIZE,
                        MediaStore.Files.FileColumns.DATE_MODIFIED,
                        MediaStore.Files.FileColumns.DATE_ADDED,
                        MediaStore.Files.FileColumns.RELATIVE_PATH,
                        MediaStore.Files.FileColumns.MIME_TYPE};
                Uri base = MediaStore.Files.getContentUri("external");
                String sel = Build.VERSION.SDK_INT >= 30 ? "is_trashed=0" : null;
                Cursor c = null;
                try {
                    c = getContentResolver().query(base, cols, sel, null,
                            MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC");
                } catch (Exception e) {
                    c = getContentResolver().query(base, cols, null, null,
                            MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC");
                }
                if (c != null) {
                    while (c.moveToNext()) {
                        EFile f = new EFile();
                        f.uri = ContentUris.withAppendedId(base, c.getLong(0));
                        f.name = c.getString(1) == null ? "file" : c.getString(1);
                        f.size = c.getLong(2); f.date = c.getLong(3); f.added = c.getLong(4);
                        f.path = c.getString(5) == null ? "" : c.getString(5);
                        if (!f.path.isEmpty() && !f.path.endsWith("/")) f.path += "/";
                        f.mime = c.getString(6) == null ? "" : c.getString(6);
                        out.add(f);
                    }
                    c.close();
                }
            } catch (Exception e) { log("File list failed: " + e.getMessage()); }
            runOnUiThread(() -> {
                eAll.clear(); eAll.addAll(out);
                eLoaded = true; eLoading = false;
                if (screen.equals("explorer")) refreshExplorer();
            });
        }).start();
    }

    private String[] sideItems() {
        return new String[]{"Recent", "Favourites", "Downloads", "Documents",
                "Images", "Audio files", "Videos", "Internal storage"};
    }
    private void buildSidebar() {
        if (eSide == null) return;
        eSide.removeAllViews();
        String[] icons = {"🕘", "⭐", "⬇", "📄", "🖼", "🎵", "🎬", "📱"};
        String[] items = sideItems();
        for (int i = 0; i < items.length; i++) {
            final String loc = items[i];
            Button b = new Button(this);
            b.setText(icons[i] + "  " + loc); b.setAllCaps(false); b.setTextSize(17);
            b.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
            b.setTextColor(Color.rgb(25, 25, 35));
            b.setBackground(roundBg(loc.equals(eLoc)
                    ? Color.rgb(225, 228, 238) : Color.TRANSPARENT, 14));
            b.setPadding(dp(14), dp(12), dp(10), dp(12));
            b.setOnClickListener(v -> {
                eLoc = loc; ePath = ""; eShowLimit = 240;
                buildSidebar(); refreshExplorer();
            });
            LinearLayout.LayoutParams p = lp(-1, -2, 0); p.bottomMargin = dp(4);
            eSide.addView(b, p);
            if (loc.equals("Recent") || loc.equals("Videos")) {
                View div = new View(this);
                div.setBackgroundColor(Color.rgb(215, 215, 222));
                LinearLayout.LayoutParams dv = lp(-1, dp(1), 0);
                dv.topMargin = dp(6); dv.bottomMargin = dp(10);
                eSide.addView(div, dv);
            }
        }
    }

    private ArrayList<String> favourites() {
        ArrayList<String> out = new ArrayList<>(
                prefs.getStringSet("favpaths", new HashSet<>()));
        Collections.sort(out);
        return out;
    }
    private void saveFavourites(ArrayList<String> favs) {
        prefs.edit().putStringSet("favpaths", new HashSet<>(favs)).apply();
    }
    private void explorerDots() {
        boolean fav = favourites().contains(ePath) && !ePath.isEmpty();
        String[] opts = ePath.isEmpty()
                ? new String[]{"Add current path to Favourites (open a folder first)"}
                : new String[]{fav ? "Remove this path from Favourites"
                        : "Add this path to Favourites", "Sort by…", "Grid / detail list"};
        new AlertDialog.Builder(this)
                .setTitle(ePath.isEmpty() ? "Internal storage" : ePath)
                .setItems(opts, (d, w) -> {
                    if (ePath.isEmpty()) {
                        toast("Open a folder first, then add it to Favourites"); return;
                    }
                    if (w == 0) {
                        ArrayList<String> favs = favourites();
                        if (fav) { favs.remove(ePath); toast("Removed from Favourites"); }
                        else if (!favs.contains(ePath)) {
                            favs.add(ePath); toast("Added to Favourites: " + ePath);
                        }
                        saveFavourites(favs); refreshExplorer();
                    } else if (w == 1) sortDialog();
                    else {
                        eGrid = !eGrid;
                        if (eViewBtn != null) eViewBtn.setText(eGrid ? "☰ List" : "▦ Grid");
                        refreshExplorer();
                    }
                }).show();
    }
    private void sortDialog() {
        String[] opts = {"Date edited / created", "Name", "Size",
                eSortAsc ? "Descending" : "Ascending"};
        new AlertDialog.Builder(this).setTitle("Sort by").setItems(opts, (d, w) -> {
            if (w == 0) eSort = "Date";
            else if (w == 1) eSort = "Name";
            else if (w == 2) eSort = "Size";
            else eSortAsc = !eSortAsc;
            if (eSortBtn != null)
                eSortBtn.setText("Sort: " + eSort + (eSortAsc ? " ↑" : " ↓"));
            refreshExplorer();
        }).show();
    }
    private Comparator<EFile> eComparator() {
        Comparator<EFile> c;
        if (eSort.equals("Name")) c = Comparator.comparing(f -> f.name.toLowerCase(Locale.US));
        else if (eSort.equals("Size")) c = Comparator.comparingLong(f -> f.size);
        else c = Comparator.comparingLong(f -> Math.max(f.date, f.added));
        return eSortAsc ? c : c.reversed();
    }

    private boolean inLocation(EFile f) {
        switch (eLoc) {
            case "Images": return f.mime.startsWith("image/");
            case "Audio files": return f.mime.startsWith("audio/");
            case "Videos": return f.mime.startsWith("video/");
            case "Downloads":
                return f.path.startsWith("Download/") || f.path.startsWith("Downloads/");
            case "Documents": return f.path.startsWith("Documents/");
            default: return true; // Recent, Favourites, Internal storage
        }
    }
    private boolean flatLocation() {
        return eLoc.equals("Recent") || eLoc.equals("Images")
                || eLoc.equals("Audio files") || eLoc.equals("Videos");
    }
    // files visible in current location/path + subfolder names
    private ArrayList<EFile> visibleFiles(ArrayList<String> foldersOut) {
        ArrayList<EFile> out = new ArrayList<>();
        if (flatLocation()) {
            for (EFile f : eAll) if (inLocation(f)) out.add(f);
        } else if (eLoc.equals("Favourites")) {
            if (!ePath.isEmpty()) {
                LinkedHashSet<String> folders = new LinkedHashSet<>();
                for (EFile f : eAll) if (f.path.startsWith(ePath)) {
                    String rest = f.path.substring(ePath.length());
                    int sl = rest.indexOf('/');
                    if (sl > 0) folders.add(ePath + rest.substring(0, sl + 1));
                    else out.add(f);
                }
                foldersOut.addAll(folders);
            }
        } else {
            String[] prefixes;
            switch (eLoc) {
                case "Downloads": prefixes = new String[]{"Download/", "Downloads/"}; break;
                case "Documents": prefixes = new String[]{"Documents/"}; break;
                default: prefixes = new String[]{""}; break; // Internal storage
            }
            String base = ePath;
            if (base.isEmpty() && prefixes.length == 1) base = prefixes[0];
            LinkedHashSet<String> folders = new LinkedHashSet<>();
            for (EFile f : eAll) {
                boolean inLoc = false;
                for (String p : prefixes) if (f.path.startsWith(p)) inLoc = true;
                if (!inLoc) continue;
                if (base.isEmpty()) {
                    String rest = f.path;
                    int sl = rest.indexOf('/');
                    if (sl > 0) folders.add(rest.substring(0, sl + 1));
                    else if (rest.isEmpty()) out.add(f);
                } else if (f.path.startsWith(base)) {
                    String rest = f.path.substring(base.length());
                    int sl = rest.indexOf('/');
                    if (sl > 0) folders.add(base + rest.substring(0, sl + 1));
                    else out.add(f);
                }
            }
            foldersOut.addAll(folders);
        }
        out.sort(eComparator());
        return out;
    }
    private String crumbText() {
        if (eLoc.equals("Favourites") && ePath.isEmpty()) return "Favourites";
        if (!ePath.isEmpty())
            return "Internal storage  ›  "
                    + ePath.replace("/", "  ›  ").replaceAll("  ›  $", "");
        return eLoc;
    }

    private void refreshExplorer() {
        if (eContent == null || !screen.equals("explorer")) return;
        final int keepScroll = eContentScroll == null ? 0 : eContentScroll.getScrollY();
        eCrumb.setText(crumbText());
        eSelCount.setText(eSel.isEmpty() ? "" : eSel.size() + " selected");
        eContent.removeAllViews();
        if (!hasMediaPerm()) {
            eContent.addView(etv("Allow file access to show your files here.",
                    17, Color.DKGRAY, false));
            Button b = button("Allow access");
            b.setOnClickListener(v -> showExplorer());
            LinearLayout.LayoutParams p = lp(dp(260), -2, 0); p.topMargin = dp(16);
            eContent.addView(b, p);
            return;
        }
        if (eLoading && eAll.isEmpty()) {
            eContent.addView(etv("Loading files…", 17, Color.DKGRAY, false)); return;
        }
        if (eLoc.equals("Favourites") && ePath.isEmpty()) { refreshFavourites(); return; }
        ArrayList<String> folders = new ArrayList<>();
        ArrayList<EFile> files = visibleFiles(folders);
        folders.sort((a, b) -> {
            if (eSort.equals("Name")) return (eSortAsc ? 1 : -1) * a.compareToIgnoreCase(b);
            long av = 0, bv = 0;
            for (EFile f : eAll) {
                if (f.path.startsWith(a))
                    av = eSort.equals("Size") ? av + f.size
                            : Math.max(av, Math.max(f.date, f.added));
                if (f.path.startsWith(b))
                    bv = eSort.equals("Size") ? bv + f.size
                            : Math.max(bv, Math.max(f.date, f.added));
            }
            return (eSortAsc ? 1 : -1) * Long.compare(av, bv);
        });
        if (folders.isEmpty() && files.isEmpty()) {
            eContent.addView(etv("No files here. Use Other files… for anything "
                    + "not shown.", 17, Color.DKGRAY, false));
            return;
        }
        boolean more = files.size() > eShowLimit;
        if (more) files = new ArrayList<>(files.subList(0, eShowLimit));
        if (eGrid) {
            int cols = Math.max(3,
                    getResources().getDisplayMetrics().widthPixels / dp(190));
            LinearLayout gridRow = null; int col = 0;
            ArrayList<View> cells = new ArrayList<>();
            for (String fo : folders) cells.add(folderCell(fo));
            for (EFile f : files) cells.add(fileCell(f));
            for (View cell : cells) {
                if (col == 0) { gridRow = row(); eContent.addView(gridRow, lp(-1, -2, 0)); }
                LinearLayout.LayoutParams p = lp(0, -2, 1);
                p.rightMargin = dp(8); p.bottomMargin = dp(8);
                gridRow.addView(cell, p);
                col = (col + 1) % cols;
            }
            while (col != 0 && gridRow != null) {
                gridRow.addView(new View(this), lp(0, 1, 1)); col = (col + 1) % cols;
            }
        } else {
            for (String fo : folders) eContent.addView(folderRow(fo));
            for (EFile f : files) eContent.addView(fileRow(f));
        }
        if (more) {
            Button moreBtn = button("Show more files");
            moreBtn.setOnClickListener(v -> { eShowLimit += 240; refreshExplorer(); });
            LinearLayout.LayoutParams mp = lp(dp(320), -2, 0);
            mp.topMargin = dp(12); mp.bottomMargin = dp(16);
            eContent.addView(moreBtn, mp);
        }
        if (eContentScroll != null && keepScroll > 0)
            eContentScroll.post(() -> eContentScroll.scrollTo(0, keepScroll));
    }

    private String folderLabel(String path) {
        String p = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        int sl = p.lastIndexOf('/');
        return sl >= 0 ? p.substring(sl + 1) : p;
    }
    private int countIn(String path) {
        int n = 0;
        for (EFile f : eAll) if (f.path.startsWith(path)) n++;
        return n;
    }
    private View folderCell(String path) {
        LinearLayout c = col(); c.setPadding(dp(10), dp(14), dp(10), dp(10));
        c.setBackground(roundStroke(Color.rgb(255, 243, 214), Color.rgb(230, 190, 90), 1));
        TextView ic = etv("📁", 40, Color.rgb(200, 150, 30), false);
        ic.setGravity(Gravity.CENTER);
        c.addView(ic, lp(-1, -2, 0));
        TextView nm = etv(folderLabel(path), 15, Color.rgb(30, 30, 40), true);
        nm.setGravity(Gravity.CENTER); nm.setSingleLine(true);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        c.addView(nm, lp(-1, -2, 0));
        int n = countIn(path);
        TextView sub = etv(n + " file" + (n == 1 ? "" : "s"), 13, Color.GRAY, false);
        sub.setGravity(Gravity.CENTER); c.addView(sub, lp(-1, -2, 0));
        c.setOnClickListener(v -> { ePath = path; eShowLimit = 240; refreshExplorer(); });
        c.setOnLongClickListener(v -> { favouriteMenu(path); return true; });
        return c;
    }
    private View folderRow(String path) {
        LinearLayout r = row(); r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(10), dp(10), dp(10), dp(10));
        r.addView(etv("📁", 30, Color.rgb(200, 150, 30), false), lp(dp(56), -2, 0));
        LinearLayout mid = col();
        mid.addView(etv(folderLabel(path), 17, Color.rgb(30, 30, 40), true));
        mid.addView(etv(path + " · " + countIn(path) + " files", 13, Color.GRAY, false));
        r.addView(mid, lp(0, -2, 1));
        r.setOnClickListener(v -> { ePath = path; eShowLimit = 240; refreshExplorer(); });
        r.setOnLongClickListener(v -> { favouriteMenu(path); return true; });
        return r;
    }
    private void favouriteMenu(String path) {
        boolean fav = favourites().contains(path);
        new AlertDialog.Builder(this).setTitle(path)
                .setItems(new String[]{fav ? "Remove from Favourites"
                        : "Add to Favourites", "Open"}, (d, w) -> {
                    if (w == 1) { ePath = path; refreshExplorer(); return; }
                    ArrayList<String> favs = favourites();
                    if (fav) favs.remove(path);
                    else if (!favs.contains(path)) favs.add(path);
                    saveFavourites(favs);
                    toast(fav ? "Removed from Favourites" : "Added to Favourites");
                    refreshExplorer();
                }).show();
    }
    private void refreshFavourites() {
        ArrayList<String> favs = favourites();
        if (favs.isEmpty()) {
            eContent.addView(etv("No favourite paths yet. Open a folder and "
                    + "tap ⋮ to add it.", 17, Color.DKGRAY, false));
            return;
        }
        int cols = Math.max(3, getResources().getDisplayMetrics().widthPixels / dp(210));
        LinearLayout gridRow = null; int col = 0;
        for (String path : favs) {
            if (col == 0) { gridRow = row(); eContent.addView(gridRow, lp(-1, -2, 0)); }
            LinearLayout c = col(); c.setPadding(dp(10), dp(10), dp(10), dp(10));
            c.setBackground(roundStroke(Color.WHITE, Color.rgb(220, 220, 228), 1));
            TextView nm = etv("⭐ " + folderLabel(path), 15, Color.rgb(30, 30, 40), true);
            nm.setSingleLine(true);
            nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
            c.addView(nm, lp(-1, -2, 0));
            TextView sub = etv(path + " · " + countIn(path) + " files",
                    12, Color.GRAY, false);
            sub.setSingleLine(true);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            c.addView(sub, lp(-1, -2, 0));
            c.setOnClickListener(v -> { ePath = path; eShowLimit = 240; refreshExplorer(); });
            c.setOnLongClickListener(v -> { favouriteMenu(path); return true; });
            LinearLayout.LayoutParams p = lp(0, -2, 1);
            p.rightMargin = dp(8); p.bottomMargin = dp(8);
            gridRow.addView(c, p);
            col = (col + 1) % cols;
        }
        while (col != 0 && gridRow != null) {
            gridRow.addView(new View(this), lp(0, 1, 1)); col = (col + 1) % cols;
        }
    }

    private String fileIcon(EFile f) {
        String m = f.mime;
        if (m.startsWith("image/")) return "🖼";
        if (m.startsWith("video/")) return "🎬";
        if (m.startsWith("audio/")) return "🎵";
        if (m.equals("application/pdf")) return "📕";
        if (m.contains("zip") || m.contains("compressed") || m.contains("archive"))
            return "🗜";
        if (m.contains("android.package")) return "📦";
        if (m.startsWith("text/")) return "📄";
        return "📄";
    }
    private void loadThumb(ImageView iv, EFile f, int px) {
        iv.setTag(f.uri.toString());
        if (!f.mime.startsWith("image/") && !f.mime.startsWith("video/")) return;
        Bitmap cached = eThumbCache.get(f.uri.toString());
        if (cached != null) { iv.setImageBitmap(cached); return; }
        eThumbPool.execute(() -> {
            try {
                Bitmap b = getContentResolver().loadThumbnail(
                        f.uri, new Size(px, px), new CancellationSignal());
                if (b != null) {
                    eThumbCache.put(f.uri.toString(), b);
                    runOnUiThread(() -> {
                        if (f.uri.toString().equals(iv.getTag())) iv.setImageBitmap(b);
                    });
                }
            } catch (Exception ignored) {}
        });
    }
    private String fmtDate(long sec) {
        if (sec <= 0) return "";
        return new java.text.SimpleDateFormat("d MMM yyyy", Locale.US)
                .format(new java.util.Date(sec * 1000));
    }

    private View fileCell(EFile f) {
        boolean sel = eSel.contains(f.uri.toString());
        FrameLayout c = new FrameLayout(this);
        c.setBackground(roundStroke(Color.WHITE,
                sel ? Color.rgb(255, 121, 0) : Color.rgb(220, 220, 228), sel ? 3 : 1));
        LinearLayout inner = col(); inner.setPadding(dp(6), dp(6), dp(6), dp(8));
        FrameLayout thumbBox = new FrameLayout(this);
        thumbBox.setBackgroundColor(Color.rgb(240, 240, 244));
        TextView ic = etv(fileIcon(f), 44, Color.GRAY, false);
        ic.setGravity(Gravity.CENTER);
        thumbBox.addView(ic, new FrameLayout.LayoutParams(-1, -1));
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        loadThumb(iv, f, 320);
        thumbBox.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        inner.addView(thumbBox, lp(-1, dp(110), 0));
        TextView nm = etv(f.name, 14, Color.rgb(30, 30, 40), false);
        nm.setSingleLine(true);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nmp = lp(-1, -2, 0); nmp.topMargin = dp(6);
        inner.addView(nm, nmp);
        inner.addView(etv(human(f.size) + " · "
                + fmtDate(Math.max(f.date, f.added)), 12, Color.GRAY, false), lp(-1, -2, 0));
        c.addView(inner, new FrameLayout.LayoutParams(-1, -2));
        TextView tick = etv(sel ? "✓" : "○", 20, Color.WHITE, true);
        tick.setGravity(Gravity.CENTER);
        tick.setBackground(roundBg(sel ? Color.rgb(255, 121, 0)
                : Color.argb(140, 60, 60, 70), 20));
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(dp(40), dp(40));
        tp.gravity = Gravity.TOP | Gravity.LEFT;
        tp.leftMargin = dp(10); tp.topMargin = dp(10);
        tick.setTag("tick");
        c.addView(tick, tp);
        c.setTag("file:" + f.uri.toString());
        c.setOnClickListener(v -> toggleSelect(f));
        c.setOnLongClickListener(v -> { previewFile(f); return true; });
        return c;
    }
    private View fileRow(EFile f) {
        boolean sel = eSel.contains(f.uri.toString());
        LinearLayout r = row(); r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(8), dp(8), dp(8), dp(8));
        r.setBackground(roundStroke(sel ? Color.rgb(255, 240, 225) : Color.WHITE,
                sel ? Color.rgb(255, 121, 0) : Color.rgb(230, 230, 236), sel ? 2 : 1));
        TextView tick = etv(sel ? "✓" : "○", 20,
                sel ? Color.rgb(255, 121, 0) : Color.GRAY, true);
        tick.setGravity(Gravity.CENTER); tick.setTag("tick");
        r.addView(tick, lp(dp(44), dp(44), 0));
        FrameLayout thumbBox = new FrameLayout(this);
        thumbBox.setBackgroundColor(Color.rgb(240, 240, 244));
        TextView ic = etv(fileIcon(f), 28, Color.GRAY, false);
        ic.setGravity(Gravity.CENTER);
        thumbBox.addView(ic, new FrameLayout.LayoutParams(-1, -1));
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        loadThumb(iv, f, 240);
        thumbBox.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        r.addView(thumbBox, lp(dp(96), dp(64), 0));
        LinearLayout mid = col(); mid.setPadding(dp(12), 0, 0, 0);
        TextView nm = etv(f.name, 17, Color.rgb(30, 30, 40), false);
        nm.setSingleLine(true);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mid.addView(nm);
        mid.addView(etv(f.path + fmtDate(Math.max(f.date, f.added)),
                13, Color.GRAY, false));
        r.addView(mid, lp(0, -2, 1));
        r.addView(etv(human(f.size), 14, Color.GRAY, false), lp(-2, -2, 0));
        r.setTag("file:" + f.uri.toString());
        r.setOnClickListener(v -> toggleSelect(f));
        r.setOnLongClickListener(v -> { previewFile(f); return true; });
        return r;
    }
    private void previewFile(EFile f) {
        if (f.mime.startsWith("image/")) {
            ImageView iv = new ImageView(this);
            iv.setAdjustViewBounds(true);
            loadThumb(iv, f, 1024);
            new AlertDialog.Builder(this).setTitle(f.name).setView(iv)
                    .setPositiveButton("OK", null).show();
        } else {
            toast(f.name + " · " + human(f.size)
                    + (f.mime.isEmpty() ? "" : " · " + f.mime));
        }
    }

    private void toggleSelect(EFile f) {
        String k = f.uri.toString();
        if (eSel.contains(k)) eSel.remove(k); else eSel.add(k);
        refreshSelectionUI();
    }
    private void selectAllShown() {
        if (eLoc.equals("Favourites") && ePath.isEmpty()) {
            toast("Open a favourite folder first"); return;
        }
        ArrayList<String> folders = new ArrayList<>();
        ArrayList<EFile> files = visibleFiles(folders);
        int n = Math.min(files.size(), eShowLimit);
        for (int i = 0; i < n; i++) eSel.add(files.get(i).uri.toString());
        refreshSelectionUI();
        toast(eSel.size() + " selected");
    }
    // update ticks/borders/count in place (rebuilding blanks thumbnails)
    private void refreshSelectionUI() {
        if (eSelCount != null)
            eSelCount.setText(eSel.isEmpty() ? "" : eSel.size() + " selected");
        if (eContent != null) updateSelectionIn(eContent);
    }
    private void updateSelectionIn(View v) {
        Object tag = v.getTag();
        if (tag instanceof String && ((String) tag).startsWith("file:")) {
            boolean sel = eSel.contains(((String) tag).substring(5));
            View tick = v.findViewWithTag("tick");
            if (tick instanceof TextView) {
                TextView tv = (TextView) tick;
                tv.setText(sel ? "✓" : "○");
                if (eGrid) {
                    tv.setTextColor(Color.WHITE);
                    tv.setBackground(roundBg(sel ? Color.rgb(255, 121, 0)
                            : Color.argb(140, 60, 60, 70), 20));
                } else tv.setTextColor(sel ? Color.rgb(255, 121, 0) : Color.GRAY);
            }
            if (eGrid) v.setBackground(roundStroke(Color.WHITE,
                    sel ? Color.rgb(255, 121, 0) : Color.rgb(220, 220, 228), sel ? 3 : 1));
            else v.setBackground(roundStroke(sel ? Color.rgb(255, 240, 225) : Color.WHITE,
                    sel ? Color.rgb(255, 121, 0) : Color.rgb(230, 230, 236), sel ? 2 : 1));
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) updateSelectionIn(g.getChildAt(i));
        }
    }

    private void sendSelected() {
        if (eSel.isEmpty()) { toast("Tick some files first"); return; }
        if (!connected) {
            toast("Connect to the other device first — selection kept");
            showMain();
            return;
        }
        List<Uri> uris = new ArrayList<>();
        for (String u : eSel) uris.add(Uri.parse(u));
        eSel.clear(); refreshSelectionUI();
        status("Sending " + uris.size() + " file(s) to " + peerName + "…");
        new Thread(() -> sendFiles(uris)).start();
    }
}
