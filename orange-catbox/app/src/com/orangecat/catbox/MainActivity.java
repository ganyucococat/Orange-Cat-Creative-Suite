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
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Base64;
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
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Orange Catbox 0.01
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
    private static final int REQ_PERM = 10, REQ_BT = 11, REQ_FILES = 12;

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
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(36, 28, 36, 36);
        root.setBackgroundColor(Color.rgb(255, 248, 240));
        scroll.addView(root);

        TextView title = label("Orange Catbox 0.01", 26, true);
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
        send.setOnClickListener(v -> pickFiles());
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

    private void status(String s) { runOnUiThread(() -> statusText.setText(s)); }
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
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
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
}
