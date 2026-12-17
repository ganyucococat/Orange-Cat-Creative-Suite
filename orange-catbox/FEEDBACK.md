# Orange Catbox — feedback queue / history

Cat spec 2026-12-17 ~11:43–11:46 +08: 2 Android devices, same app, input a
username, scan/search another user via Bluetooth; both confirm via a number
(Google-style), both click the correct number, devices connect; remembered
pairing; device A transfers files to B into Documents > Catbox Files, and B to
A. App name: Orange Catbox. "Build APK" 11:46 +08. Add to Creative Suite repo
when done.

## 0.01 (2026-12-17)
- BLE advertisement discovery: manufacturer data magic OCB1 + L2CAP PSM +
  username (max 18 bytes). Scan lists nearby usernames with RSSI, remembered
  peers marked ★.
- Transport BLE L2CAP CoC insecure socket (API 29+), not RFCOMM (classic
  discovery/bonding needed; BLE address is rotating private, own classic MAC
  unreadable). Research noted in README.
- Number pairing: initiator shows correct number, both tap it from 3 options,
  90 s timeout, wrong number fails. Shared secret stored; remembered reconnect
  via mutual HMAC challenge, no number step; Forget per peer. Auth failure
  falls back to number pairing.
- Send Files multi-picker both ways over one connection; framed protocol,
  16 KB chunks, progress, SHA-256 verify, ACK per file, speed log.
- Receive into Documents/Catbox Files via MediaStore Files collection
  (IS_PENDING until verified, never overwrites — MediaStore renames);
  fallback Download/Catbox Files with log note if Documents insert rejected.
- Busy rejection if already connected; keep-screen-on while connected.
- NOT device-verified: needs Cat's two-device test (advertising support,
  L2CAP connect, pairing, transfer speed, Documents landing).

## Queue
- Awaiting Cat's two-device test of 0.01.
