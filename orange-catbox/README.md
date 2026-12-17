# Orange Catbox

File transfer between two Android devices running Orange Catbox. Bluetooth does
the finding, number pairing and remembered verification; when both devices are
on the same Wi-Fi (or one is the other's hotspot), the files themselves travel
over Wi-Fi for speed, falling back to Bluetooth automatically if Wi-Fi is not
available or drops.

- Set a username on each device (max 18 bytes, it rides in the BLE advertisement).
- Open the app on both devices (allow notifications). It keeps working in the
  background — advertising, connection and transfers continue app-switched or
  screen-off, with a persistent notification showing status/progress and a
  **Stop** action. **Background: On/Off** on the main screen toggles this.
  Tap **Scan** on one; the other appears by username.
- Tap the username. Both devices show three numbers; the connecting device shows
  which number is correct, and **both** people tap that number.
- The pairing is remembered (a shared secret is stored; reconnects use an HMAC
  challenge, no number step). **Forget** removes a remembered device.
- **Select Files to Send** (and **Send Files** when connected) opens the
  phone's own system file explorer — **any file type**, select multiple files
  at once (long-press in the system picker if needed). Picked while connected,
  files send straight away; picked before connecting, the selection is kept
  (listed on the main screen, **Clear Selected** to undo) and
  **Send Selected Files** sends it once connected. Received files go to
  **Documents/Catbox Files** (MediaStore; if a device rejects the Documents
  insert, it falls back to Download/Catbox Files and says so in the log).
  Sending works both ways over the same connection. Received files are
  SHA-256 verified before they are published; a failed check deletes the partial.
  If the connection drops mid-transfer, the sender reconnects by itself
  (remembered pairing) and resumes from where the receiver got to, instead
  of restarting the file. Install the same version on both devices.

## How it works

- Discovery: BLE advertisement (manufacturer data: magic `OCB1` + L2CAP PSM + username).
- Wi-Fi fast path (0.05): after Bluetooth pairing/auth, the sender asks over
  Bluetooth for a one-time Wi-Fi endpoint; the receiver offers its LAN IPv4 +
  ephemeral TCP port + one-time token, the sender proves the pairing secret by
  HMAC (secret/token never travel over Wi-Fi), and file frames run over TCP
  AES-GCM encrypted with keys derived from the secret + token (64 KB chunks).
  No same-network Wi-Fi, AP/client isolation, a timeout or a mid-file drop all
  fall back to Bluetooth, resuming from the receiver's partial. Wi-Fi Direct is
  not used, so no group negotiation or dropping the current Wi-Fi connection.
- Transport: BLE L2CAP connection-oriented channel socket
  (`listenUsingInsecureL2capChannel` / `createInsecureL2capChannel`, Android 10+).
  Classic RFCOMM was not used: it needs classic discovery/bonding, a BLE scan
  address is a rotating private address rather than the classic BD_ADDR, and
  apps cannot read their own classic MAC on modern Android.
- Background (0.06): foreground service (`connectedDevice|dataSync`) with a
  partial wake lock and a low-latency Wi-Fi lock while connected; Bluetooth
  heartbeat during Wi-Fi transfers; selected files and resumable partials
  persist across process death.
- Permissions: Android 12+ Nearby devices (scan/advertise/connect, scan is
  `neverForLocation`); Android 10–11 fine location for scanning; notifications
  for the background-service notification (denying it does not block
  Bluetooth). The system file picker needs no storage/media permissions.

## Honest limits (not device-verified yet)

- Both devices need BLE advertising + L2CAP CoC support; some tablets/phones
  lack advertising. The app logs the failure code if so.
- The L2CAP channel is insecure (no system bonding), so the number step is the
  authentication for first pairing and file contents are not encrypted on the
  Bluetooth link. The Wi-Fi path is token-authenticated and AES-GCM encrypted.
  Fine for nearby personal transfers, not for secrets.
- Remembered identity is the username plus the stored secret; someone reusing
  the username without the secret gets pushed back to number pairing.
- Speed: Wi-Fi when both are on the same network (much faster); otherwise
  Bluetooth speed, roughly 0.1–1 MB/s depending on devices. Large videos over
  Bluetooth will take a while. Guest/hotel Wi-Fi with client isolation will
  silently fall back to Bluetooth. Background mode uses a foreground service
  + wake/Wi-Fi locks, so it uses some battery while on; force-stop or an OEM
  battery killer stopping the service will still interrupt a transfer
  (it then resumes from the partial on resend).
- Username is broadcast in plain text to anyone scanning nearby while the app
  is open.

Package `com.orangecat.catbox`, version 0.07Stable (vc7), min Android 10.
Build: `./build.sh` (needs the shared Orange Cat `toolchain/` beside it —
JDK 17, Android SDK 34, signing keystore; not in this repo).
