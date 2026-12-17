# Orange Catbox

Bluetooth file transfer between two Android devices running Orange Catbox.

- Set a username on each device (max 18 bytes, it rides in the BLE advertisement).
- Keep the app open on both devices. Tap **Scan** on one; the other appears by username.
- Tap the username. Both devices show three numbers; the connecting device shows
  which number is correct, and **both** people tap that number.
- The pairing is remembered (a shared secret is stored; reconnects use an HMAC
  challenge, no number step). **Forget** removes a remembered device.
- **Select Files to Send** opens a Shorts Maker-style file explorer (sidebar:
  Recent / Favourites / Downloads / Documents / Images / Audio files / Videos /
  Internal storage, folder browsing, favourite paths, sort, grid/list) listing
  **any file type**, not just video. Tap to tick many files (or Select all
  shown), then **Send Selected**. Selection is kept if you pick before
  connecting. **Other files…** opens the system picker for files scoped
  storage hides from the explorer (some non-media files from other apps). Received files go to
  **Documents/Catbox Files** (MediaStore; if a device rejects the Documents
  insert, it falls back to Download/Catbox Files and says so in the log).
  Sending works both ways over the same connection. Received files are
  SHA-256 verified before they are published; a failed check deletes the partial.

## How it works

- Discovery: BLE advertisement (manufacturer data: magic `OCB1` + L2CAP PSM + username).
- Transport: BLE L2CAP connection-oriented channel socket
  (`listenUsingInsecureL2capChannel` / `createInsecureL2capChannel`, Android 10+).
  Classic RFCOMM was not used: it needs classic discovery/bonding, a BLE scan
  address is a rotating private address rather than the classic BD_ADDR, and
  apps cannot read their own classic MAC on modern Android.
- Permissions: Android 12+ Nearby devices (scan/advertise/connect, scan is
  `neverForLocation`); Android 10–11 fine location for scanning. Explorer:
  media read permissions (images/video/audio on Android 13+, storage read
  below), asked on first explorer open.

## Honest limits (not device-verified yet)

- Both devices need BLE advertising + L2CAP CoC support; some tablets/phones
  lack advertising. The app logs the failure code if so.
- The L2CAP channel is insecure (no system bonding), so the number step is the
  authentication for first pairing and file contents are not encrypted on the
  Bluetooth link. Fine for nearby personal transfers, not for secrets.
- Remembered identity is the username plus the stored secret; someone reusing
  the username without the secret gets pushed back to number pairing.
- Speed is Bluetooth speed: expect roughly 0.1–1 MB/s depending on devices.
  Large videos will take a while. Keep both apps in the foreground.
- Username is broadcast in plain text to anyone scanning nearby while the app
  is open.

Package `com.orangecat.catbox`, version 0.02 (vc2), min Android 10.
Build: `./build.sh` (needs the shared Orange Cat `toolchain/` beside it —
JDK 17, Android SDK 34, signing keystore; not in this repo).
