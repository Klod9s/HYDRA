# Companion signing

ONYX and HYDRA retain their independent signing keys. Same-certificate installations continue to work. Different certificates require Android 12 (API 31) or newer and mutual explicit trust.

Set the public SHA-256 signing certificate digest of the other app in your Gradle user home `gradle.properties` (normally `%USERPROFILE%\.gradle\gradle.properties` on Windows), or supply it as a Gradle project property or environment variable:

```properties
ONYX_CERT_SHA256=<64 hexadecimal digits from the actual ONYX APK certificate>
HYDRA_CERT_SHA256=<64 hexadecimal digits from the actual HYDRA APK certificate>
```

Use `apksigner verify --print-certs` on each actual APK to obtain the signer certificate SHA-256 digest. Do not use the APK file hash or a keystore password. Both properties may be placed in the same user-home file; each project consumes only its peer's digest.

ONYX defaults to the verified HYDRA release signing certificate. HYDRA defaults to the verified ONYX release signing certificate. Neither project needs a certificate override for these release keys. An empty pin preserves same-signature-only operation. For a local test with a debug-signed ONYX APK, pass its certificate digest explicitly using `-PONYX_CERT_SHA256=...` when building HYDRA; do not distribute that test build. An invalid pin fails the build. The provider still requires the exact HYDRA package, its exclusive UID, Android's signature permission, and the trusted certificate. A mismatched or unavailable companion does not prevent standalone use. Use the actual distribution signing certificate (including Play App Signing if applicable), not an upload certificate. If a signing certificate changes, update the corresponding pin and rebuild the peer. Never pin a shared/public debug key in a distributed release.

Rebuild and install both applications with their original respective keys. Update ONYX first so its permission declaration is current; update HYDRA afterward. Verify session access and denial from an unrelated app. No user data migration is needed.
