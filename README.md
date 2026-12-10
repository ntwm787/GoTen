# GoTen

GoTen is an independent Android companion app for original goTenna v1 radios. It supports direct chat, GPS pins, short voice clips, and compressed photos between GoTen users. Offline maps can open coordinates from chat.

## Download

Download the Android APK from [GitHub Releases](https://github.com/ntwm787/GoTen/releases/latest). Under **Assets**, choose the `.apk` file.

## Screenshots

<img src="screenshots/chats.png" alt="GoTen Chats screen" width="190"> <img src="screenshots/maps.png" alt="GoTen offline map and location tools" width="190"> <img src="screenshots/people.png" alt="GoTen People screen with contacts and nearby discovery" width="190"> <img src="screenshots/radio.png" alt="GoTen radio setup screen" width="190">

## Build on Windows

Install PowerShell 7, Git, Python 3, and JDK 17 or newer. Use Android SDK Manager to install Android API 36, Build Tools 36.0.0, and NDK 27.1.12297006. Put Git, Python, and the JDK tools on PATH.

```powershell
pwsh -File .\build.ps1 -Sdk C:\path\to\Android\Sdk
```

The script downloads its dependencies and map data, then builds and signs `build/GoTen-1.0.apk` with a local debug key. Android requires the same signing key to install an update over an existing copy. Back up any data you need before replacing an installation signed with a different key.

## Conversation privacy

GoTen 1.0 uses AES-GCM for outgoing direct and group chat messages. It also accepts incoming unencrypted messages from compatible older apps. A new direct peer must be running a compatible GoTen version and reachable by radio to complete automatic key setup. Previously configured shared keys are preserved. First-contact automatic key setup trusts the first key received. For identity verification, exchange public keys in person or through a trusted channel before starting a conversation.

New groups can have up to six people, including the organizer. Organizers send group keys in encrypted invitations. Organizers of existing groups can use **Invite again** to migrate members. To exclude someone who had the old key, create a new group. Nearby Ping, Shout, and Emergency remain public. Encryption covers private payloads on the radio. Routing identifiers and local history are outside that protection.

Source is provided under GPL-3.0. Dependency and data credits are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). GoTen is unaffiliated with goTenna.

## Updates

In GoTen, open **Settings & help → Check for updates** to check [GitHub Releases](https://github.com/ntwm787/GoTen/releases). GoTen checks only when you tap the button. When an update is available, open the release page and download the new APK.

## Credits

- **ntwm787** — Primary author, project creator, and maintainer.
- **[OpenAI Codex](https://github.com/codex)** — AI co-author and development contributor.
