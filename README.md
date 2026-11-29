# Terminal4Android

A native, self-contained terminal emulator and Alpine Linux userland environment for modern 64-bit Android devices (Snapdragon / `aarch64` running Android 15–17, API 35+).

## Features

- **Alpine Linux Userland (`aarch64`)**: Runs Alpine Linux via native PRoot with 16KB ELF page size alignment.
- **Zero-Trust Host Sandboxing**: Completely isolated from external host storage. Zero storage permissions required; mathematically bounded within the private app sandbox.
- **Password-Gated Sudo (`t4a-sudo`)**: Everyday commands run in user scope (UID 1000). Administrative commands (`sudo apk add ...`) authenticate against PBKDF2-HMAC-SHA256 (120,000 iterations) with local lockout defense.
- **Dynamic Device Hostname**: Discovers the real device name (`denali`) from Android system settings for authentic `user@denali ~ ❯` prompt formatting.
- **Modern Terminal UX**:
  - High-contrast Carbon Black theme (`#0A0A0C`).
  - zsh-style inline ghost autosuggestions and suggestion chips bar.
  - Extra keys bar (`ESC`, `TAB`, `CTRL`, `ALT`, `^C`, arrow keys).
  - Multi-tab session management backed by an Android Foreground Service.
- **Edge-to-Edge & IME Insets**: Full support for Android 15+ edge-to-edge layouts and dynamic software keyboard resizing.

## Architecture

- **UI**: Jetpack Compose + custom Android `TerminalSurfaceView`.
- **PTY Bridge**: JNI POSIX `openpty`, `TIOCSWINSZ` window resizing, and `SCM_RIGHTS` fd passing over `AF_UNIX` sockets.
- **PRoot**: Bundled 16KB-aligned `libproot.so` and `libproot-loader.so`.

## Building

```bash
export JAVA_HOME="/opt/homebrew/opt/openjdk@17"
export ANDROID_HOME="$HOME/Library/Android/sdk"

# Run tests
./gradlew testDebugUnitTest

# Assemble debug APK
./gradlew assembleDebug
```

## License

MIT
