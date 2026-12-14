# Android signing — updateable forever (from V0.13)

Cat's rule: V0.13 is installed fresh; **every upgrade from V0.13 onwards
must install as an update** over the previous version.

For Android to accept an APK as an update, ALL of these must stay the
same and the versionCode must go up:

1. **Package name:** `com.cat.episodetomontage` (in
   `AndroidManifest.xml`) — never change.
2. **Signing key:** `signing/episode-to-montage.keystore` in this folder
   (alias `androiddebugkey`, created for V0.13, permissions 600).
   **Never regenerate, replace, or delete it.** `build_apk.sh` refuses
   to build if it is missing instead of silently generating a new key.
3. **versionCode increments every release:** V0.13 = 13, next = 14, …
   Bump both `versionCode` and `versionName` in `AndroidManifest.xml`
   each build (and the APK/zip filenames).

## Certificate fingerprint (verify after every build)

Signer certificate SHA-256 digest (must match on every APK):

```
dc0ac43da4bb3d9c7cef993992dbb3c5007aaf387ef799e66ee9f43426bd649f
```

DN: `CN=Android Debug, O=Episode to Montage, C=SG`, RSA 2048.
Check with `apksigner verify --print-certs <apk>` (build_apk.sh does this).

## Keeping the key safe

- The keystore lives in the workspace at
  `~/workspace/episode-to-montage/android/signing/episode-to-montage.keystore`
  (permissions 600). It is **not** included in any delivery zip/APK.
- If it is ever lost, no future build can update-install over V0.13 —
  users would have to uninstall/reinstall. Back it up with the workspace.
- It is a debug-style self-signed key (sideload only, not Play Store).
  That is fine for update installs as long as it never changes.
