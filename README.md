<p align="center"><img src="docs/logo.png" width="128" alt="PermaLAN logo"></p>

# PermaLAN

[![Minecraft 1.12.2 – 26.4.1](https://img.shields.io/badge/Minecraft-1.12.2%20%E2%80%93%2026.4.1-62B47A)](https://github.com/Gnevoo/permalan/releases) [![Fabric | NeoForge | Forge](https://img.shields.io/badge/loader-Fabric%20%7C%20NeoForge%20%7C%20Forge-DBD0B4)](https://github.com/Gnevoo/permalan/releases) [![License: MIT](https://img.shields.io/badge/license-MIT-blue)](LICENSE) [![Ko-fi](https://img.shields.io/badge/Ko--fi-support-FF5E5B?logo=ko-fi&logoColor=white)](https://ko-fi.com/lxgnzlz05) [![Discord](https://img.shields.io/badge/Discord-lex05-5865F2?logo=discord&logoColor=white)](https://discord.com/users/461604931489628164)

> A singleplayer world that stays online with your friends: hosted by whoever is playing, saved in your own cloud.

**Español:** [README.es.md](README.es.md)

### 🎬 Video tutorial (in Spanish, by Keizerr)

<p align="center"><a href="https://youtu.be/aA5oSoUKj8o"><img src="https://img.youtube.com/vi/aA5oSoUKj8o/maxresdefault.jpg" width="560" alt="PermaLAN video tutorial"></a></p>

## Why

Running a Minecraft server for a few friends usually means renting a host, forwarding ports, or at least swapping IP addresses whenever someone's connection changes. PermaLAN turns a normal singleplayer/LAN world into a **permanent world** stored in your own cloud storage. Whoever is playing hosts it; when the host leaves, another online player takes over. There is no server to rent and no IP to exchange: friends join with a single invite code.

## PermaLAN and Hopline

Since 1.3.0, the networking part of PermaLAN lives in its own mod: [Hopline](https://github.com/Gnevoo/hopline) (LGPL-3.0 © Gnevoo). Hopline is one-click play with friends while the host is online, with no accounts and no cloud: LAN, UPnP, P2P hole punching (KCP + encrypted SecureChannel), an iroh-compatible relay fallback, join requests via relay and ntfy, Simple Voice Chat over P2P, live `/ping`, conflicting-mod warnings, and `hop1:` invites handled in Direct Connection and the server list. Use **PermaLAN** when you want a world that stays online in your own cloud; use **Hopline** alone when you just want one-click play with friends. Hopline comes inside PermaLAN's jar, so you don't install it yourself. The exception is Forge 1.17.1 and older, which cannot load a mod from inside another one: there, install Hopline next to PermaLAN, or the loader shows its missing-dependency screen.

**Upgrading:** since 1.3.13 Hopline comes inside the jar (except on Forge 1.17.1 and older). If you already have Hopline in `mods`, delete it: on Forge and NeoForge the game uses that copy even if it is older, and then says PermaLAN needs a newer Hopline. Everything 1.2.x saved is kept and read in place: accounts, worlds and their bindings, backups, cloud data, and `permalan1:` invites already in the server list. Guest passwords are copied to `hopline/keys` on first launch, so keep the old `permalan/` folder. Everyone in the group should update to 1.3.0 or newer: older versions can't use the new US relay.

## Screenshots

<table>
<tr>
<td align="center" width="50%"><img src="docs/screenshots/01-two-players.jpg" alt="Two players in the same permanent world"><br><sub>Two players in the same permanent world</sub></td>
<td align="center" width="50%"><img src="docs/screenshots/02-permalan-panel.jpg" alt="The host's PermaLAN panel, with a friend connected"><br><sub>The host's PermaLAN panel, with a friend connected</sub></td>
</tr>
<tr>
<td align="center" width="50%"><img src="docs/screenshots/07-downloading.jpg" alt="Joining with nobody online: the world is downloaded from your cloud"><br><sub>Joining with nobody online: the world is downloaded from your cloud</sub></td>
<td align="center" width="50%"><img src="docs/screenshots/08-uploading.jpg" alt="The host leaves: the world is saved to the cloud"><br><sub>The host leaves: the world is saved to the cloud</sub></td>
</tr>
<tr>
<td align="center" width="50%"><img src="docs/screenshots/09-host-leaves.jpg" alt="The host leaves while a friend is still playing"><br><sub>The host leaves while a friend is still playing</sub></td>
<td align="center" width="50%"><img src="docs/screenshots/10-new-host.jpg" alt="The friend takes over as the new host"><br><sub>The friend takes over as the new host</sub></td>
</tr>
<tr>
<td align="center" width="50%"><img src="docs/screenshots/05-server-list.jpg" alt="The world in the server list, with its own message and icon"><br><sub>The world in the server list, with its own message and icon</sub></td>
<td align="center" width="50%"><img src="docs/screenshots/04-world-settings-appearance.jpg" alt="World settings: custom message and icon"><br><sub>World settings: custom message and icon</sub></td>
</tr>
</table>

## Features

- ☁️ **Your cloud, not ours.** The world lives in your own Google Drive, Dropbox or any S3-compatible bucket such as Cloudflare R2, and its files travel straight between your PC and that cloud. No central server holds your world.
- 🔁 **Automatic handoff.** When the host leaves, the world is uploaded and another online player is offered "keep playing?" and becomes the new host.
- 🔗 **Invite codes instead of IPs.** The host shares a code starting with `permalan1:`. Friends paste it in **Multiplayer → Direct Connection** or **Add Server**. Permanent worlds leave the Singleplayer list and appear in the server list.
- 📦 **Incremental uploads.** Only changed chunks are uploaded, periodically (every 5, 10 or 15 minutes, a world setting) and on exit. The LOD files of Distant Horizons and Voxy are not uploaded.
- 🧮 **Several clouds per world.** Add more cloud accounts to a world to add up their free space, or move the whole world to another cloud; old invites follow it.
- 🛰️ **Connections that get through.** Direct first (LAN or UPnP), then P2P hole punching, and an end-to-end encrypted relay when no direct path opens (it keeps trying to switch back to direct).
- 🪪 **Stable player identities.** Each player keeps one identity per world: the host's own data is never given to the next host, and offline/cracked accounts keep their inventory.
- 🔐 **Optional player passwords.** Per world, off by default and recommended when the world allows non-premium accounts.
- 🎨 **Skins and player heads.** Skins are synced between players, and the Tab list shows player heads.
- 🧩 **Mod check.** Before joining or opening the world, your mods are compared with the world's; libraries and client-side mods don't count, and you can choose others to ignore.
- 🖼️ **Server appearance.** Give your world a custom two-line MOTD with colors and its own server-list icon.
- 🔑 **Permissions.** The world's creator is in charge even while a friend hosts, and decides who else gets the menu, commands, `/skin` or the mods.
- ⚙️ **World settings.** Stored with the world in the cloud and managed by its creator and whoever they allow: online/offline mode, whitelist, difficulty, default game mode, PvP, commands for players, upload interval and preferred hosts.
- ⚠️ **Mod warnings on the title screen.** See [Compatibility notes](#compatibility-notes).
- 🗂️ **Local backups, managed.** When a download replaces your local copy (or PermaLAN saves unsynced progress or removes mods), the old copy goes to **PermaLAN backups** (Singleplayer, or the in-game PermaLAN menu): recover it as a Singleplayer world, keep it, delete it, or let it auto-delete after 15 days (7–90 or never).

## How it works

```mermaid
flowchart LR
    A["Host plays"] --> B["World uploads to the cloud"]
    B --> C["Host leaves"]
    C --> D["Another online player is offered<br/>'keep playing?' and takes over"]
    D --> A
    E["Friends join with the invite code"] --> A
```

Whoever is playing hosts the world. While playing, the world is uploaded incrementally to the cloud folder (periodically and on exit). When the host leaves and the final upload is done, the players still online are offered to keep playing and one of them becomes the new host. Friends join at any time by pasting the invite code in the game.

A world can spread its data over several clouds, and players connect to the host directly whenever the network allows it, or through a relay otherwise. The [wiki](https://github.com/Gnevoo/permalan/wiki/How-It-Works) explains the architecture.

## Compared with similar mods

There are other mods that keep a world in the cloud or let friends take turns hosting. In short:

| | **PermaLAN** | SharedWorld | HostHop | Share World / World Sync | Cloud-save mods ¹ |
|---|---|---|---|---|---|
| Needs a server run by the mod author | **No** | Yes | Yes | No | No |
| World stored in your own cloud | **Yes** (Dropbox, Google Drive, S3/R2) | Google Drive or S3 | Google Drive | Google Drive, WebDAV | Yes |
| Stops two players hosting at once | **Yes**, atomic lease in your own storage | Yes, via their server | Yes, via their server | No | No |
| Google Drive permission | **Only the files it creates** | App data folder | Only the files it creates | Whole Drive | Varies |
| Works with non-premium accounts | **Yes** (optional passwords) | No | — | — | — |

¹ Game Sync, Google Drive Resync, Recrive, Mat's Cloud Saves: they sync a save between your own PCs but do not host or coordinate players. “—” means not documented. See the [wiki](https://github.com/Gnevoo/permalan/wiki/Comparison) for details.

## Documentation

The [wiki](https://github.com/Gnevoo/permalan/wiki) explains how PermaLAN works in depth: cloud providers, connection paths, the host lease and handoff, the storage format and backups.

## Requirements

- **Minecraft Java Edition** 1.12.2, 1.13.2 (Forge), 1.14.4, 1.15.2, 1.16.5, 1.17.1, 1.18.2, 1.19.2, 1.19.4 or 1.20.1 (Fabric, Forge), 1.20.4 (Fabric), 1.20.6, 1.21.1, 1.21.4, 1.21.5, 1.21.8, 1.21.10, 1.21.11, 26.1.2, 26.2, 26.3, 26.4 or 26.4.1
- **Fabric** (Fabric API, Fabric Language Kotlin, Fabric Loader 0.16 or newer), **NeoForge** (with Kotlin for Forge) or **Forge** (on 1.20.1 with Kotlin for Forge 4.13 or newer; on 1.14.4 with [MixinBootstrap](https://modrinth.com/mod/mixinbootstrap); on 1.12.2 with [MixinBooter](https://modrinth.com/mod/mixinbooter) 10.7 or newer)
- **Java 8** for 1.12.2 to 1.16.5, **Java 16** for 1.17.1, **Java 17** for 1.18.2 to 1.20.4, **Java 21** for 1.20.6 and 1.21.x, **Java 25** for 26.x (the launcher usually provides it)
- Hopline 1.3.0 or newer, only on Forge 1.17.1 and older: everywhere else it comes inside PermaLAN
- Every player needs the mod and the same Minecraft version: a world is only opened with the version it was saved with
- A Google Drive account (one click; an Apps Script bridge is also available), a Dropbox account or an S3-compatible bucket (Cloudflare R2, Backblaze B2, MinIO…)

## Getting started

1. **Install PermaLAN** on every player's game: download the jars for your loader from [Modrinth](https://modrinth.com/mod/permalan), [CurseForge](https://www.curseforge.com/minecraft/mc-mods/permalan) or [Releases](https://github.com/Gnevoo/permalan/releases) (on Forge 1.17.1 and older, also [Hopline](https://github.com/Gnevoo/hopline)) and put them in the `mods` folder.
2. **Open a singleplayer world to LAN** (Singleplayer → Open to LAN).
3. **Accept "Make permanent"** when asked.
4. **Pick your cloud** — Dropbox, Google Drive or S3/R2 — and connect your account.
5. **Share the invite** once the first upload is done: the invite code starts with `permalan1:`. Friends paste it in **Multiplayer → Direct Connection** or **Add Server**.
   The invite carries the access to the world's cloud folder, so whoever has it can host and change the world: share it only with friends you trust. It is used only for that world on their side (never offered for their own worlds). To revoke every invite, remove PermaLAN's access in your cloud account (Google account → Security → third-party access, or Dropbox → Connected apps) and connect the cloud again in PermaLAN.

Step-by-step setup with screenshots: [docs/GUIDE.md](docs/GUIDE.md).

## Connection paths

A guest tries these paths in order and uses the first one that works:

| # | Path | What it tries |
|---|---|---|
| 1 | **Direct** | Same local network (LAN) or an open port on the host's router (UPnP); both tried at once |
| 2 | **P2P** | UDP hole punching; the encrypted join request goes through the host's relay, ntfy, or the cloud folder. If no direct path opens, the game runs through a relay (end-to-end encrypted, slower) and keeps trying to switch to a direct path |

## Compatibility notes

- **Mod check.** Before someone joins or opens the world, their mods are compared with the world's. Libraries (Fabric API, Kotlin, Architectury…), mods bundled inside others and client-side mods (minimaps, shaders, HUD…) never have to match. A difference you accept with **Continue anyway** is not asked again.
- **Ignored mods.** In **World settings → Game → Ignored mods**, whoever runs the world chooses which other mods are not checked. The ones marked **⚠ Changes the world** add blocks, items, creatures or terrain: if someone opens the world without them, those things are deleted forever, so PermaLAN asks you to confirm.
- **Getting missing mods.** When you lack mods of a world, or have other versions, PermaLAN offers to download the same files its creator uses. They come from Modrinth, or from the world's cloud if the creator uploaded them in **World settings → Game → Mods for friends**. You see the list before anything is downloaded, and Hopline can undo the change.
- **Mods you do not need.** It also warns about other mods that open the world to players — **Custom LAN**, **LAN World Plug-n-Play**, **World Host** and **Essential** — because they are unnecessary with PermaLAN.
- **Simple Voice Chat and Plasmo Voice.** Supported on every connection path (Hopline 1.1.2 or newer). When the host has one of them, voice travels inside the encrypted P2P session (direct or relay), and over UPnP its UDP port is opened too. Install it on the host and on every guest who wants voice.
- **Distant Horizons and Voxy.** LODs are not uploaded to the cloud. Each player keeps their own for a permanent world, whether they join it or host it, in `permalan-cache/<world>/lod` (Distant Horizons 2.3 or newer).
- **Menu mods** that replace the Singleplayer/Multiplayer screens (e.g. **Dreams Menu**) work: permanent worlds stay out of Singleplayer, invites stay masked, and joining goes through PermaLAN.

## JVM system properties

For testing and unusual networks, PermaLAN reads these Java system properties (add them to the instance's JVM arguments):

| Property (example) | Effect |
|---|---|
| `-Dhopline.transports=upnp,p2p` | A joining guest only tries these transport types. |
| `-Dhopline.host.transports=p2p` | A host only publishes these transport types. |
| `-Dpermalan.uploadIntervalSeconds=60` | Periodic upload every N seconds (minimum 30). |
| `-Dhopline.ntfy.base=https://ntfy.example.org` | Use your own ntfy server for P2P signaling. |
| `-Dhopline.relays=https://relay.example.org` | Use your own [iroh relays](https://github.com/n0-computer/iroh/tree/main/iroh-relay) (comma-separated) instead of the built-in ones; `off` turns the relay off. |
| `-Dhopline.relay.token=...` | Access token for a relay that requires one. |
| `-Dhopline.p2p.relayOnly=true` | A joining player skips every direct path and plays through the relay (for testing). |

## Building from source

Building PermaLAN needs Hopline in Maven (its version is pinned in `gradle/libs.versions.toml`). Clone Hopline next to PermaLAN and publish it to your local Maven with JDK 25:

```sh
git clone https://github.com/Gnevoo/hopline.git
cd hopline
./gradlew publishToMavenLocal
```

Then build PermaLAN:

```sh
git clone https://github.com/Gnevoo/permalan.git
cd permalan
./gradlew build
```

For Forge 1.18.2, 1.19.2 and 1.19.4, publish Hopline with `bash ../permalan/.github/gradle/hopline.sh 1.18.2-forge 1.19.2-forge 1.19.4-forge` from its folder: PermaLAN also needs the jar players download there.

Alternatively, pass `-Phopline.repo=<maven url or path>` to PermaLAN's build instead of publishing Hopline to Maven Local. The jars for every supported Minecraft version end up in `build/libs/<version>/`.

## Security notes

- **An invite is a key.** It gives read, write and delete access to the world's folder in the cloud — not to other files, but to the whole world. Share it only with trusted people.
- **Consider a dedicated cloud account.** Ideally, use a cloud account made just for this.
- **Your world never passes through a server of ours in the clear, and there is no telemetry.** PermaLAN talks to your cloud, to public STUN servers, to relays (n0's public ones and the project's own in Europe and the US, which only see encrypted traffic), optionally to ntfy.sh (with an encrypted payload) and to GitHub to look for updates. With one-click Google Drive, a small sign-in service of the project completes the sign-in and renews the access; world files never go through it ([privacy policy](https://permalan.gnevoo.es/privacy)). Details in the [wiki](https://github.com/Gnevoo/permalan/wiki/Security-and-Privacy).
- **Update check.** Once a day, PermaLAN (through Hopline's update checker) asks GitHub Releases whether a newer PermaLAN or Hopline exists, and shows a notice with a What's new, Modrinth page and Ignore this version button if so. Only that request is sent: no account, world, invite or usage data. Turn it off in World Settings (Cloud tab, applies to all worlds) or launch with `-Dhopline.updateCheck=false`.

## How PermaLAN was made

About 90% of PermaLAN's code was written with AI. Without it, this project would never have been released: I simply don't have enough free time. I designed the mod's architecture from scratch, and the AI was my implementer. Thanks to that, a problem thousands of us have always run into — wanting to play with a few friends without the budget to pay for hosting — now has a solution.

The mod has been heavily tested by me, my group of friends and automated AI-driven tests. It is safe to use.

## Support the project

PermaLAN is free and open source. If it saves you a server bill, you can buy me a coffee on [Ko-fi](https://ko-fi.com/lxgnzlz05). Thank you!

Questions, bugs or ideas: open an [issue](https://github.com/Gnevoo/permalan/issues) or join the [Discord server](https://discord.gg/bYCJXYBxtj) for help, news and beta builds.

## Acknowledgements

- **[iroh](https://github.com/n0-computer/iroh)** by n0 (MIT/Apache-2.0, now in Hopline): PermaLAN's relay client is a Kotlin reimplementation of the iroh relay protocol, and by default it uses n0's free public relays along with the project's own. n0's relays are meant for hobby use and are rate-limited (around 1 Mbit/s per player), so PermaLAN only uses them when no direct path works. If you play a lot through them, consider [hosting your own relay](https://github.com/n0-computer/iroh/tree/main/iroh-relay).
- **[BLAKE3](https://github.com/BLAKE3-team/BLAKE3)** (CC0/Apache-2.0, now in Hopline): the relay handshake uses a small BLAKE3 implementation based on the reference one.
- **[P2PClient](https://github.com/Tyuanfang/P2PClient)** (MIT, now in Hopline): inspired the relay fallback design; no code was copied.

See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for the full licenses.

## License

PermaLAN is released under the [GNU LGPL, version 3](LICENSE) © 2026 **Gnevoo**. You may use, modify and redistribute it (also in modpacks). If you publish a modified version, credit Gnevoo as [NOTICE.md](NOTICE.md) says, state your changes and share its source code under the same license. Please also link the [Discord server](https://discord.gg/bYCJXYBxtj). Versions up to 1.3.11 were released under the MIT License.

