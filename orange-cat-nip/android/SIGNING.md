# Android signing — updateable forever (from V0.13Stable)

Cat's rule (2026-12-13): V0.13Stable is installed fresh; **every upgrade
from V0.13 onwards must install as an update** over the previous version.

For Android to accept an APK as an update, ALL of these must stay the same
and the versionCode must go up:

1. **Package name:** `com.cat.videotrimmer` (in `AndroidManifest.xml`) — never change.
2. **Signing key:** `signing/video-trimmer.keystore` in this folder
   (alias `androiddebugkey`). This is the *same key* that signed
   V0.09–V0.12 (it was `debug.keystore`; copied byte-for-byte to
   `signing/video-trimmer.keystore` at V0.13Stable, md5
   `1ed115967334c761c79000dab851d99e`). **Never regenerate, replace, or
   delete it.** `build_apk.sh` now refuses to build if it is missing
   instead of silently generating a new key.
3. **versionCode increments every release:** V0.12 = 12, V0.13Stable = 13,
   next release = 14, and so on. Bump both `versionCode` and
   `versionName` in `AndroidManifest.xml` each build.

## Certificate fingerprint (verify after every build)

Signer certificate SHA-256 digest (must match on every APK):

```
29d677b692f50c9a8476bea48cb55c9d5aa3b5a9b57a2a4205c2cc65db9b9f12
```

DN: `CN=Android Debug, O=Video Trimmer, C=SG`, RSA 2048.
Check with `apksigner verify --print-certs <apk>` (build_apk.sh does this).

## Keeping the key safe

- The keystore lives in the workspace at
  `~/workspace/video-trimmer/android/signing/video-trimmer.keystore`
  (permissions 600), with the original `debug.keystore` beside it as a
  second copy. It is **not** included in any delivery zip/APK.
- If both copies are ever lost, no future build can update-install over
  V0.13Stable — users would have to uninstall/reinstall. Back it up
  with the workspace.
- It is a debug-style self-signed key (sideload only, not Play Store).
  That is fine for update installs as long as it never changes.
