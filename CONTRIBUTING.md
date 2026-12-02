# Contributing to RackTrail for NetBox

Thanks for helping improve RackTrail for NetBox. By participating, you agree to follow the [Code of Conduct](CODE_OF_CONDUCT.md).

## Before you start

- Search existing issues and pull requests. For a large change, open an issue first to discuss the approach.
- Create a focused branch from `main`, using a prefix such as `fix/`, `feat/`, `docs/`, or `chore/`.
- Keep pull requests small and describe the problem and the chosen solution.

## Build and tests

Use JDK 17 and Android SDK 36. Set `JAVA_HOME` and `ANDROID_HOME`, then run the checks relevant to your change:

```sh
./gradlew :core:test :netbox:test :app:assembleDebug :app:lintDebug
```

For changes to Android storage, Keystore, or UI behavior that needs a device, also run the relevant instrumented tests on an emulator or device:

```sh
./gradlew :app:connectedDebugAndroidTest
```

Do not claim a device test passed unless it was actually run. Describe any checks you could not run in the pull request.

## Code and documentation style

- Follow the existing Kotlin and Jetpack Compose patterns; use four-space indentation and descriptive names.
- Keep visible strings in Android string resources. The default `values/` strings are English; preserve existing Brazilian Portuguese translations in `values-pt-BR/`.
- Add or update tests for behavior changes. Avoid adding dependencies unless the change needs them and the pull request explains why.
- Update `CHANGELOG.md` under `[Unreleased]` for every user-visible change and every meaningful maintenance change.
- For UI changes, include before/after screenshots when practical, using sample data only.

## Pull requests

1. Rebase or merge the latest `main` into your topic branch before requesting review.
2. Complete the pull request template, link related issues, and list the checks you ran.
3. Keep one topic per pull request and address review feedback with follow-up commits.
4. Do not merge your own pull request unless repository maintainers have explicitly asked you to do so.

## Secrets and private data

Never commit secrets, API tokens, credentials, keystores, signing passwords, `.env` files, or real customer data. Use fictitious data in tests and screenshots. If a secret is exposed, revoke it and notify maintainers through the repository's private security channel.
