# GoTen

GoTen is an independent Android companion app for original goTenna v1 radios. It supports direct chat, GPS pins, short voice clips, and compressed photos between GoTen users. Offline maps can open coordinates from chat.

## Build on Windows

Install PowerShell 7, Git, Python 3, and JDK 17 or newer. Use Android SDK Manager to install Android API 36, Build Tools 36.0.0, and NDK 27.1.12297006. Put Git, Python, and the JDK tools on PATH.

```powershell
pwsh -File .\build.ps1 -Sdk C:\path\to\Android\Sdk
```

The script downloads its dependencies and map data, then builds and signs `build/GoTen-1.0.apk` with a local debug key. Android requires the same signing key to install an update over an existing copy. Back up any data you need before replacing an installation signed with a different key.

Version 1.0 includes notification links to conversations, retry for unconfirmed direct texts, and manual update checks under Settings & help. Over-the-air retry still needs a two-radio test.

Source is provided under GPL-3.0. Dependency and data credits are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). GoTen is unaffiliated with goTenna.
