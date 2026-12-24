# Kubus

[![justforfunnoreally.dev badge](https://img.shields.io/badge/justforfunnoreally-dev-9ff)](https://justforfunnoreally.dev)

<img alt="Kubus" src="fastlane/metadata/android/en-US/images/icon.png" width="160" height="160" />

Kubus is a note-taking app for Android and iOS.

Use Kubus with a self-hosted [Memos](https://github.com/usememos/memos) server or locally on your device.

Kubus supports Memos 0.21.0, 0.27.0 through 0.31.0, and 26.10 through 26.11.2. Newer releases can break compatibility. [Mortis](https://github.com/mudkipme/mortis) can translate newer APIs to the Memos 0.21.0 API.

## Installation

Kubus for **Android** requires Android 15 (API 35) or later. Download the APK from [Kubus releases](https://github.com/SlopCommunistCooperative/Kubus/releases). Stable releases are also available through the [F-Droid repository](https://slopcommunistcooperative.github.io/Kubus-Android-Release/fdroid/repo/).

The **iOS preview** supports iPhone and iPad on iOS or iPadOS 26.1 and later. The [BariStore preview source](https://github.com/yeyebbc/Kubus/releases/download/ios-journal/apps.json) provides an unsigned IPA. Sign it before installation. It syncs in the background when iOS allows it: not in Low Data Mode or Low Power Mode, never downloading attachments, and uploading them only on an unmetered network while the device is unlocked.

## Android features

- Back up and restore local notes.
- Write offline and sync when you're back online.
- Choose a Space in the Memos feed to see notes you can read from all members of that Space.
- On servers that support Spaces, use the menu next to Post to choose a space you belong to. Kubus remembers that choice for new notes on the same account. Until you choose a space, new notes have no space. Selecting a space defaults the note's visibility to its members.
- On supported Memos servers, read comments below a note, or preview them and reply directly from the memo feed. Posting requires a connection. The editor starts with the note's audience or a compatible audience you last selected on that account.
- Kubus uses Material 3 Expressive and supports themed app icons. To use the Kubus palette instead of system colors, turn off **Material You colors** under Preferences in Settings.
- Write and preview Markdown, add images and files, and check off tasks.
- Find notes with search and tags. Pin notes you want to keep at the top.
- Open notes from the home screen widget. Share text, images, and web links to Kubus from other apps.
- See your note activity in a graph.
- Kubus does not collect your data.

Kubus is an independent fork of [Moe Memos Android](https://github.com/mudkipme/MoeMemosAndroid) and is not affiliated with the Memos server project.

## Development

Android uses Jetpack Compose and iOS uses SwiftUI. Both apps use the Kotlin Multiplatform core in `:shared`.

### iOS checks

Run `bash iosApp/lint.sh` on macOS to check the app and its tests with the same SwiftLint rules as CircleCI. The script uses SwiftLint 0.65.1 or downloads and verifies that release for the current run.

CircleCI selects Xcode 27.1.0 in [its macOS image](.circleci/config.yml). The [XcodeGen project](iosApp/project.yml) tracks the same major and minor version for project and scheme upgrade metadata. The minimum supported iOS and iPadOS version remains 26.1.

### Signing GitHub releases

In GitHub, open **Settings → Environments → release-signing**. Keep required reviewers enabled and restrict deployments to `main`. Add these as environment secrets, not repository secrets:

- `ANDROID_KEYSTORE_BASE64`: the original release keystore, base64-encoded.
- `ANDROID_SIGNING_STORE_PASSWORD`: the keystore password.
- `ANDROID_SIGNING_KEY_ALIAS`: the key alias.
- `ANDROID_SIGNING_KEY_PASSWORD`: the private key password.

Run **Build Signed Release APK** from `main` and enter an existing tag such as `v2.3.0`. The workflow builds the tagged commit without signing credentials. Review the source commit and approve the `release-signing` job. That job signs without running the project's build scripts. The publish job attaches the signed APK without replacing existing assets.

Pushes to `main` use the same approval gate before updating the rolling pre-release. You can also run the workflow manually with no tag to update it.

## License

Kubus is licensed under [GPLv3](LICENSE).
