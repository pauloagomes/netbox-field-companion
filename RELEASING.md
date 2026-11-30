# Releasing Field Companion

## Update the version

1. Set `VERSION_NAME` in `version.properties` to the next `MAJOR.MINOR.PATCH` version. Keep `MINOR` and `PATCH` between 0 and 99.
2. Add a section for the new version to `CHANGELOG.md` and record the changes.
3. Confirm that `versionCode` is higher than every APK already distributed in the same channel. Gradle calculates it as `MAJOR × 10000 + MINOR × 100 + PATCH`; for example, `0.2.0` produces `200` and `0.2.1` produces `201`.

Android requires the same application ID and a compatible signing certificate to install an update. A debug APK updates only an installation signed with the same debug key. Updating an APK signed with another machine's key requires that key.

## Release signing key

Generate the release key once with the JDK's `keytool`. Choose strong passwords when prompted.

```sh
umask 077
mkdir -p "$HOME/field-companion-signing"
keytool -genkeypair -v -storetype JKS \
  -keystore "$HOME/field-companion-signing/release.jks" \
  -alias field-companion-release -keyalg RSA -keysize 3072 -validity 10000
```

Keep the key and passwords outside the repository, with a protected backup and restricted access. **Losing the key prevents updates to installations signed with it.** Store the keystore contents and passwords as CI secrets. Materialize the keystore in a temporary directory and set `FC_KEYSTORE_FILE` for the build. Delete the file in a cleanup step at the end of the job, using `if: always()` in GitHub Actions so cleanup also runs when the build fails.

Provide these four environment variables, or the same entries in a Git-ignored `keystore.properties` file at the project root. Environment variables take precedence. Use an absolute keystore path.

- `FC_KEYSTORE_FILE` — keystore file path
- `FC_KEYSTORE_PASSWORD` — keystore password
- `FC_KEY_ALIAS` — key alias
- `FC_KEY_PASSWORD` — key password

Run `./gradlew :app:assembleRelease`. If signing configuration is incomplete, Gradle warns and creates `app-release-unsigned.apk`, which must be signed before installation. To use the standard local Android debug keystore for a debug build, run:

```sh
FC_DEBUG_KEYSTORE="$HOME/.android/debug.keystore" ./gradlew :app:assembleDebug
```

The selected debug keystore must use the Android SDK's standard debug credentials. Without the variable, Gradle uses the local debug key. If the configured file does not exist, Gradle warns and falls back to the local key. When Git is available, the debug version name includes a short commit SHA.

Before distribution, check the package name and version code with `aapt2 dump badging <apk>`. Run `apksigner verify --print-certs <apk>` on the signed APK and compare its SHA-256 certificate fingerprint with the release fingerprint recorded by the release owner when the key was created. Distribute only if verification succeeds and the fingerprints match.

Version-calculation tests run with `./gradlew :buildSrc:test`.

In-app update notices are planned for a future version.
