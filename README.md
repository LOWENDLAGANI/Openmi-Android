# Openmi Android

**The open-source mobile coding agent for Android — part of the [Openmi](https://www.openmi.space) coding agent suite.**

Openmi Android brings a full AI coding assistant and an embedded Linux/Termux development environment directly to your phone. Edit real repositories, run `git`, `node`, `python`, or `cargo`, and ship code from anywhere using your own API keys (BYOK) or Openmi Cloud credits.

---

## Download

- **Latest APK (Direct):** [openmi-android.apk](https://github.com/LOWENDLAGANI/Openmi-Android/releases/latest/download/openmi-android.apk)
- **Checksums:** [SHA256SUMS.txt](https://github.com/LOWENDLAGANI/Openmi-Android/releases/latest/download/SHA256SUMS.txt)
- **All Releases:** [GitHub Releases](https://github.com/LOWENDLAGANI/Openmi-Android/releases)
- **All Openmi Surfaces (Terminal, Android, Web):** [openmi.space/download](https://www.openmi.space/download)

---

## Key Features

- **Native Kotlin & Material 3 UI:** Fast, responsive mobile interface built specifically for reading diffs, reviewing code, and chatting with repositories on a phone screen.
- **Embedded Linux / Termux Shell:** Bundled terminal emulator with PRoot/Termux runtime so you can install packages, run builds/tests, and manage Git repositories locally on-device.
- **Bring Your Own Key (BYOK) or Managed Credits:** Connect OpenAI, Anthropic, Google Gemini, OpenRouter, Groq, DeepSeek, or custom OpenAI-compatible endpoints, or sign in with Openmi Cloud (1M free starter tokens).
- **Shared Project Rules:** Automatically reads `OPENMI.md` and `AGENTS.md` in your repositories — the same project guides used by [Openmi CLI](https://github.com/LOWENDLAGANI/Openmi-cli).

---

## The Openmi Ecosystem

Openmi is an open-source alternative to Claude Code and OpenAI Codex across three shipped surfaces:

| Surface | Repository / Link | Description |
|---|---|---|
| **Android App** *(this repo)* | [`LOWENDLAGANI/Openmi-Android`](https://github.com/LOWENDLAGANI/Openmi-Android) | Native Kotlin Android coding assistant with embedded Linux/Termux shell. |
| **Terminal CLI / TUI** | [`LOWENDLAGANI/Openmi-cli`](https://github.com/LOWENDLAGANI/Openmi-cli) | Fast Rust (`ratatui`) TUI & headless CI agent for macOS, Linux, Windows, and Termux. |
| **Web Studio** | [openmi.space/build](https://www.openmi.space/build) & [openmi.space/try](https://www.openmi.space/try) | Zero-install Prompt-to-Live-App Builder and GitHub Repo Chat. |

---

## Building from Source

```bash
./gradlew :app:assembleDebug
```

Requires JDK 21 and Android SDK 37 / NDK 28.2. See [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml) for the full CI build and signing setup.

## License

Licensed under the terms in [LICENSE](LICENSE).