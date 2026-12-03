# Releasing RackTrail for NetBox

## Update the version

1. Set `VERSION_NAME` in `version.properties` to the next `MAJOR.MINOR.PATCH` version. Keep `MINOR` and `PATCH` between 0 and 99.
2. Add a section for the new version to `CHANGELOG.md` and record the changes.
3. Confirm that `versionCode` is higher than every build already distributed in the same channel. Gradle calculates it as `MAJOR × 10000 + MINOR × 100 + PATCH`; for example, `0.2.0` produces `200` and `0.2.1` produces `201`.

Android requires the same application ID and a compatible signing certificate to install an update. A debug APK updates only an installation signed with the same debug key. Updating an APK signed with another machine's key requires that key.

## GitHub Releases

GitHub Releases provides the installable signed APK. From 0.3.0 onward the workflow also builds a signed Android App Bundle (AAB) for Google Play. It attaches both files and their SHA-256 checksums to an existing release for the tag or creates a draft for the owner to review and publish. Tags before 0.3.0 still use the APK and its checksum only.

Generate the release key once with the JDK's `keytool`. The PKCS12 keystore and private key use the same strong password.

```sh
umask 077
mkdir -p "$HOME/field-companion-signing"
keytool -genkeypair -v -storetype PKCS12 \
  -keystore "$HOME/field-companion-signing/release.p12" \
  -alias field-companion-release -keyalg RSA -keysize 4096 -validity 11000
```

Keep the key and password outside the repository, with a protected backup and restricted access. Losing the key prevents updates to installations signed with it.

Under **Settings → Environments**, create the `release` environment. Set the repository owner as the required reviewer and disable bypass of the protection rules. If the owner also starts the workflow, leave **Prevent self-review** off so they can approve it.

Under **Deployment branches and tags**, select **Selected branches and tags** and add a tag rule `v*.*.*` and a branch rule `main`. GitHub applies those rules to the workflow run's ref. The branch rule allows a manual run from `main` to build a tag created before the workflow existed. The signing job still uses only the verified commit for the input tag.

Move all four signing secrets into the `release` environment and remove the repository-level copies.

- `FC_KEYSTORE_BASE64` — base64 encoding of the entire `release.p12` file
- `FC_KEYSTORE_PASSWORD` and `FC_KEY_PASSWORD` — the same PKCS12 password
- `FC_KEY_ALIAS` — the key alias, `field-companion-release` in the example

Set the repository or `release` environment variable `FC_RELEASE_CERT_SHA256` to the SHA-256 fingerprint of the signing certificate. Read it from the `SHA256` line in the output below. The workflow accepts upper- or lowercase hex, with or without colons.

```sh
keytool -list -v -storetype PKCS12 \
  -keystore "$HOME/field-companion-signing/release.p12" -alias field-companion-release
```

Create an active tag ruleset targeting `v*`. Restrict creation, updates, and deletions. Use a bypass role held only by the repository owner (Repository admin for this personal repository).

Once the version and changelog section are on `main`, create and push an annotated tag from that commit. Use the version in `version.properties`, for example `0.3.0`.

```sh
git switch main
git pull --ff-only
git tag -a v0.3.0 -m "RackTrail 0.3.0"
git push origin refs/tags/v0.3.0
```

To run the workflow manually, use **Actions → Signed Android release → Run workflow**, select `main`, and enter the existing tag. The verify job checks the tag against the version in the tagged commit, requires that commit to be in the history of `main`, and runs the JVM tests. The owner then approves the signing job. It builds that exact commit with the same release keystore for both formats. The signing job checks the APK's single signer and the signature on every AAB payload entry against `FC_RELEASE_CERT_SHA256`. It removes the temporary keystore before handing the verified files to the publish job.

For a new draft, review the version notes and signing fingerprint and check the APK and AAB against their respective `.sha256` files before publishing. For an existing release, the job checks completed assets by SHA-256, keeps matching files, and uploads missing files. It retries zero-byte uploads in GitHub’s `starter` state after checking the other files. A completed file with a different digest causes the job to fail. The release notes and publication status stay as they are.

The signing job retains its artifact for seven days. After it expires, run the entire workflow again for the same tag. This repeats verification and requires fresh approval for signing before publication. The publish job reuses any assets whose SHA-256 matches.

## Google Play

The release build requests `SYMBOL_TABLE` native debug symbols so Android Gradle Plugin can add symbol data supplied by native dependencies to the App Bundle. This is the smaller symbol level; `FULL` would include debug information when available. On the v0.3.2 dependency set, the five native libraries from AndroidX Graphics, CameraX, ML Kit, and SQLCipher were already stripped: they contained no `.symtab` or `.debug_*` sections. Gradle also reports that it cannot strip these prebuilt libraries. As a result, the built AAB has no `BUNDLE-METADATA/com.android.tools.build.debugsymbols/` entries, so this setting alone may not clear Play Console's warning. Do not add fabricated symbols or modify vendor binaries; recheck the warning after uploading the AAB.

For the v0.3.2 baseline and the symbol-configured build, the unsigned AAB was 26,898,322 and 26,898,321 bytes, respectively; the signed universal APK generated with Bundletool 1.18.1 was 47,934,401 bytes in both cases. These local measurements show no increase in either artifact; Play's delivered split APK sizes can differ.

Enable [Play App Signing](https://developer.android.com/studio/publish/app-signing#app-signing-google-play) for the app and register the public certificate of the current release key as the upload certificate, if that is the key you choose for uploads. Download `field-companion-<version>.aab` and `field-companion-<version>.aab.sha256` from GitHub Releases. Verify the checksum (for example, `sha256sum -c field-companion-0.3.0.aab.sha256`), then upload the AAB to a Play Console testing track before promoting it. The workflow publishes only to GitHub.

Google Play verifies the upload signature and signs the APKs it distributes with the Play app signing key. If that certificate differs from the one that signs the GitHub APKs, Android treats installations from the two channels as signed by different keys and will reject an in-place update across channels.

## Local signing

Provide these four environment variables, or the same entries in a Git-ignored `keystore.properties` file at the project root. Environment variables take precedence. Use an absolute keystore path.

- `FC_KEYSTORE_FILE` — keystore file path
- `FC_KEYSTORE_PASSWORD` — keystore password
- `FC_KEY_ALIAS` — key alias
- `FC_KEY_PASSWORD` — key password

Run `./gradlew :app:assembleRelease :app:bundleRelease`. If signing configuration is incomplete, Gradle warns and creates an unsigned APK (`app-release-unsigned.apk`) and an unsigned AAB (`app-release.aab`). To use the standard local Android debug keystore for a debug build, run:

```sh
FC_DEBUG_KEYSTORE="$HOME/.android/debug.keystore" ./gradlew :app:assembleDebug
```

The selected debug keystore must use the Android SDK's standard debug credentials. Without the variable, Gradle uses the local debug key. If the configured file does not exist, Gradle warns and falls back to the local key. When Git is available, the debug version name includes a short commit SHA.

Before distribution, check the package name and version code with `aapt2 dump badging <apk>`. Run `apksigner verify --print-certs <apk>` on the signed APK and compare its SHA-256 certificate fingerprint with the release fingerprint recorded by the release owner when the key was created. Distribute only if verification succeeds and the fingerprints match.

Version-calculation tests run with `./gradlew :buildSrc:test`.

In-app update notices are planned for a future version.
