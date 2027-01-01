# Scaffold

This project is based on [Scaffold v0.2](https://github.com/Julius-Babies/Scaffold/tree/v0.2).
Files derived from it: `.github/`.

## Parameters

The values the Scaffold components ask the project to fill in.

| Component | Parameter | Value |
| --- | --- | --- |
| `github` | `APP_NAME` | `Overmail` |
| `github` | `DOCKER_IMAGE` | `ghcr.io/overmail/overmail` |
| `github` | Server JDK | `26` |
| `github` | Android JDK | `21` |

## Deviations

Everything else that differs from Scaffold v0.2. *Upstream* marks deviations that
would help every project and should move to Scaffold.

| File | Deviation | Reason | Upstream |
| --- | --- | --- | --- |
| `.github/actions/setup-android-project/action.yaml` | `google_services_file` input, restored to `app/android/google-services.json` | the app uses Firebase Cloud Messaging and the file is not committed | – |
| `.github/workflows/deploy.yaml` | passes the `GOOGLE_SERVICES_FILE` secret to the setup action | same | – |
| `.github/workflows/deploy.yaml` | `build-ios` job: an ad hoc IPA through fastlane (`app/ios/fastlane/`), attached to the release; the release waits for it | the app ships on iOS too, for the phones registered with the Apple team | yes, for every Compose Multiplatform project with an iOS app |
| `.github/workflows/deploy.yaml` | `build-ios` runs on a self-hosted macOS runner (`[self-hosted, macOS]`) | the project has its own Mac to build on instead of GitHub's hosted runners | – |
| `.github/workflows/deploy.yaml` | `build-android` and `build-ios` set up Rust (with `cargo-ndk` on Android) and cache its build; `build-android` points `ANDROID_NDK_HOME` at the runner's newest NDK, `build-ios` names cargo in `CARGO` (rustup is Homebrew's on macOS) | the app renders html mails with a Rust library, `app/html-renderer`, which the Gradle build compiles | – |
