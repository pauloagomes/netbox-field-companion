# Releasing Field Companion

## Update the version

1. Set `VERSION_NAME` in `version.properties` to the next `MAJOR.MINOR.PATCH` version. Keep `MINOR` and `PATCH` between 0 and 99.
2. Add a section for the new version to `CHANGELOG.md` and record the changes.
3. Confirm that `versionCode` is higher than every APK already distributed in the same channel. Gradle calculates it as `MAJOR × 10000 + MINOR × 100 + PATCH`; for example, `0.2.0` produces `200` and `0.2.1` produces `201`.

Android requires the same application ID and a compatible signing certificate to install an update. A debug APK updates only an installation signed with the same debug key. Updating an APK signed with another machine's key requires that key.

## GitHub Releases

Field Companion is distributed through GitHub Releases. The workflow builds a signed APK. It attaches the files to an existing release for the tag or creates a draft for the owner to review and publish.

Generate the release key once with the JDK's `keytool`. The PKCS12 keystore and private key use the same strong password.

```sh
umask 077
mkdir -p "$HOME/field-companion-signing"
keytool -genkeypair -v -storetype PKCS12 \
  -keystore "$HOME/field-companion-signing/release.p12" \
  -alias field-companion-release -keyalg RSA -keysize 4096 -validity 11000
```

Keep the key and password outside the repository, with a protected backup and restricted access. Losing the key prevents updates to installations signed with it.

Under **Settings → Secrets and variables → Actions**, add these repository secrets.

- `FC_KEYSTORE_BASE64` — base64 encoding of the entire `release.p12` file
- `FC_KEYSTORE_PASSWORD` and `FC_KEY_PASSWORD` — the same PKCS12 password
- `FC_KEY_ALIAS` — the key alias, `field-companion-release` in the example

Set the repository variable `FC_RELEASE_CERT_SHA256` to the SHA-256 fingerprint of the signing certificate. Read it from the `SHA256` line in the output below. The workflow accepts upper- or lowercase hex, with or without colons.

```sh
keytool -list -v -storetype PKCS12 \
  -keystore "$HOME/field-companion-signing/release.p12" -alias field-companion-release
```

Once the version and changelog section are on `main`, create and push an annotated tag from that commit. Replace `0.2.0` with the version in `version.properties`.

```sh
git switch main
git pull --ff-only
git tag -a v0.2.0 -m "Field Companion 0.2.0"
git push origin refs/tags/v0.2.0
```

To run the workflow manually, use **Actions → Signed Android release → Run workflow** and enter an existing tag. The job builds the tagged commit and checks that the version and changelog agree with the tag and that the APK certificate matches the repository variable. For a new draft, review the version notes, signing fingerprint, APK and `.sha256` file before publishing. If a release already exists, the workflow uploads the files without changing its notes or publication status.

## Local signing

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
