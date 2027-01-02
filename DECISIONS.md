# PermaLAN decisions

Build conventions are shared with Hopline; see Hopline's DECISIONS.md.

PermaLAN-specific points:

- **Hopline is a separate repo and Maven artifact**, a separate required dependency, not bundled (user decision: installed like Fabric Language Kotlin / Kotlin for Forge): `hopline >=1.0.0` on Fabric, `[1.0.0,2)` on NeoForge. Locally: `./gradlew publishToMavenLocal` in a Hopline checkout (JDK 25), or pass `-Phopline.repo=<maven url or path>` to PermaLAN's build; the Hopline version is pinned in `gradle/libs.versions.toml`. For a released Hopline, `bash .github/gradle/hopline.sh` downloads its Maven files from its GitHub release instead of compiling it, and so does the Release workflow (the only one: GitHub compiles nothing on commits, branches or pull requests). A composite build was rejected: Loom remapping of included builds is fragile.
- **Stores:** the Hopline projects must exist on Modrinth and CurseForge (slug `hopline`) before PermaLAN 1.3.0 is published, because PermaLAN's release declares `requires("hopline")` next to the Kotlin dependency.
- **No data format change:** lease JSON `Transport` is now a typealias of Hopline's class with the same field names; cloud signaling goes through `StorageSignalStore` with the same paths `worlds/<cloudId>/p2p/`, keys and ntfy topics (room id = cloud id).
- **Invite schemes:** `permalan1:` is registered as a Hopline invite scheme; Hopline's "Invite friends" button is hidden on permanent worlds, and PermaLAN skips its "make permanent?" prompt when Hopline opened the world to LAN for an invite.
- **No cross-repo churn:** PermaLAN keeps its own Compat.kt and utils.
- **Mod check:** `hopline` is ignored by the host/guest mod check (required by PermaLAN on every side).
- **Loom stays on 1.19:** 1.20 changes mixin remapping and needs in-game testing first.
- **Kotlin:** unchanged (user decision).

## Permissions belong to the world's creator

- **Who rules.** The creator, whoever hosts. Hosting gives nothing by itself: `HostAccess` applies the permissions
  to everyone, the host included, and the menu and commands ask `LocalAccess`, never "is this the host?".
  `/permalan` is one tree (`PermaLanCommands`) for every loader.
- **Identity is a key, not a name.** Without premium accounts a UUID only says which name somebody typed. Each PC
  has an ECDSA P-256 key (`config/permalan/signing-key`; Java 8 has no Ed25519). `permissions.json` is signed by
  the creator, and a guest signs a challenge of the host's (`/permalan-link proof`) before its permissions count.
  A member without a known key counts by UUID until the creator's PC sees the one it left in `player-keys.json`.
- **First seen is trusted.** The creator's key comes in the invite or in the first file seen, and is then fixed
  (`trusted-creators.json`). Another key, an older revision or a missing file leave the last good permissions, and
  the creator's PC puts its file back.
- **Its own file.** Older versions rewrite `settings.json` without the fields they do not know.
- **Worlds from before.** Until a creator signs, everything works as it did. The PC that made the world permanent
  signs by itself on its next entry, as host or as guest.
- **A command as the way back.** The guest talks to the host with `/permalan-link`: the same code on every loader
  and version, and an older host just does not know it.
- **Limits.** Whoever hosts runs the world on their PC and can change their own game, and whoever has the invite can
  write in the world's cloud. Permissions keep order among friends; they do not protect from a hostile host.
- **Requirements and suggestions of `/permalan` go through `compat/ClientCommands.kt`**, never as plain lambdas: from Minecraft 26.4 on, NeoForge copies the client commands when a world opens and throws at any that is not one of the game's own kinds, so no world could be entered (1.3.11 and before too). `PermaLanCommandsTest` checks it on that variant. Fabric replaces the requirement and accepts any.

## World rules and players that stay coherent

- **First settings.** A world with no `settings.json` in its cloud gets one made from the rules it is played with
  (difficulty, default game mode, PvP) and from what the host chose in Hopline (`WorldSettingsStore.readOrCreate`,
  `WorldSettingsApplier.rulesOf`). The defaults used to turn a hard or creative world into normal and survival.
- **Sent away is not disconnected.** A guest who is kicked, not on the whitelist, banned or replaced by another
  login stays on Minecraft's screen with the reason (`LeaveReason`). They used to rejoin by themselves. A reason in
  plain text also counts, because the game's own reasons for a lost connection are always translated.
- **Players move with the world.** `HoplineWorldFiles` copies identities, skins and join settings from
  `<world>/hopline/` to the cloud when a world becomes permanent, and back when it stops being permanent. Passwords
  are tied to the world's id: they are left out on the way up (each player sets one again) and kept on the way back,
  where the cloud id becomes Hopline's room id.
- **Upload interval.** It applies at once, also for a new host, whose cached settings were from before.

## Guests keep their copy of the world up to date

- **What was wrong.** A download already brought only the packs this PC did not have, but the cache of packs only moved on when this PC hosted. Somebody who had played ten evenings as a guest downloaded ten evenings of changes.
- **From the cloud, not from the host.** While it plays, a guest brings the packs of the newest copy to its cache (`GuestWorldUpdates`, `WorldPrefetch`): one minute after entering, every 10 minutes, and once more on leaving. The host uploads nothing extra and no relay carries it. Sending every change from the host would cost its upload once per guest.
- **Slowly.** 1 MB/s, one pack at a time, on a thread of low priority; it needs 1 GB of disk to spare. Only the packs change: the world folder is still put together when this PC hosts, after stopping this.
- **Not on every upload.** Google's daily limit counts for all PermaLAN users together.
- **It gives nobody new access.** Only a guest with the invite can read the cloud, and it could download the world before. Still, the copy has the seed, the chests and the inventories, so the creator can switch it off for the world (`guestCopies` in `settings.json`; versions that do not know it drop it when they save the settings, which switches it on again) and each player for its PC.
- **Chunks that were only stored again stay in the cloud as they were** (`SameChunk`, from 1.4): Minecraft writes the time into every chunk it saves, and those were most of every upload. Nothing changes in the format of the copies.
- **Known cost.** When the host rewrites half-empty packs, the others download that data again, now while they play.

## Google Drive (one click), 1.3.0

**What it is.** A `gdrive` backend that talks to the Drive v3 REST API directly with the `drive.file`
scope. Tokens come from PermaLAN's sign-in broker (`permalan-drive`, Heroku): the mod does PKCE, receives
the handoff on a `127.0.0.1` port (random high port, retried: Windows reserves ranges) and claims the
tokens with the verifier; refreshes go through the broker too. The OAuth client id/secret live only in the
broker. `-Dpermalan.drive.broker=<url>` overrides the broker (tests, outages). The refresh token is stored
like the other backends' secrets (local config) and never logged.

**Account and invite.** Account = (`gdrive`, appKey = Drive id of the `PermaLAN` root folder, refresh
token). The `permalan1:` invite format is unchanged; it carries that folder id and the token. Clients older
than 1.3.0 reject `gdrive` invites (unknown provider), which is the right outcome.

**Friends and `drive.file`.** Google's docs say `drive.file` covers files the app created and files the
user opens/selects with the app (Picker); they do not say a plain Drive share grants another user's app
instance access, nor whether picking a folder covers its children. PermaLAN does not need either: like
Dropbox and the Apps Script bridge today, the invite carries the host's own grant, so every friend acts as
the host's PermaLAN app and sees exactly the files it created. No Picker step, no re-sharing. Trade-off (same
as the other backends): revoking a friend means revoking PermaLAN's access in the host's Google account
and inviting the others again. Per-friend grants (Picker served by the broker) are a follow-up if wanted.

**Compare-and-set without conditional writes.** Drive v3 has no ETags/If-Match (v2's are undocumented).
`writeIfMatch` checks the file `version`, writes with a random nonce in `appProperties`, waits a settle
delay (2 s) and re-reads: of two writers that read the same version, only one still sees its nonce.
Create-if-absent creates, waits and keeps the oldest same-name file. This narrows the race to writes whose
latency exceeds the settle delay; the lease heartbeat already detects a lost lease (LeaseLostScreen), which
covers that residual case. Cost: ~2 s per lease write. Follow-up if Google adds preconditions: use them.

**Broker down.** Broker failures are classified: `invalid_grant` / expired handoff → "sign in again";
DNS/refused/timeout/5xx/403 unknown_client/bad `/health` → "service down"; 429 → "rate limited". When a
world cannot be opened or joined because the service is down, PermaLAN logs it and shows a screen with
Retry and a migration guide (and the server list shows it in the MOTD).

**Migration to the Apps Script bridge.** The bridge runs as the user with full Drive access, so it sees the
files PermaLAN's app created (`drive.file` limits the app's token, not the files). Both use the same layout
(`PermaLAN` folder in My Drive root, path segments as folders) and the bridge starts its own version
counters at "0" for existing files, so migrating is: deploy the script with the same Google account, then
PermaLAN re-binds the world to the script account keeping its cloud id. Nothing is copied. Caveat: if the
Drive also holds an older `PermaLAN` folder made by a script, rename it first (the guide says so). Old
invites stop working (they name the `gdrive` backend and need the broker): the host shares the new invite;
nobody re-shares folders.

**Not verified here.** No real Google calls were made (CI uses fake servers). The in-game test plan lists the
live checks: sign-in, hosting, a friend joining, concurrent lease takeover, broker down, migration.

## Players move to Hopline

**What moved.** Identities (`identities.json`), player passwords (`AuthCore`, `AuthHost`, `AuthClient`,
`KeyStore`, `PasswordScreen`) and skins (`/skin`, `SkinService`, `SkinStore`, `SkinFetcher`, `SkinValidator`,
`SkinPayload`, `SkinCache`, `PlayerInfoSkinMixin`, `ServerLoginRemapMixin`) now live in Hopline, which PermaLAN
already depends on. PermaLAN drops its copies and keeps only its own UI (password reset screen, skins settings).

**Same data and wire.** Hopline reads and writes the same cloud files (`worlds/<cloudId>/identities.json`,
`worlds/<cloudId>/skins.json`, `worlds/<cloudId>/skins/<sha256>.png`) and keeps the `permalan:` payload ids and
`AuthCore` crypto for 1.2.1 compatibility. PermaLAN connects Hopline to its cloud with `CloudPlayerDataStore`,
which maps every relative path to `worlds/<cloudId>/<path>` in the world's backends. Password keys move to
`hopline/keys/<worldKey>.json`; Hopline's `KeyStore` migrates `permalan/keys` on first use.

**Hooks.** `PermaLan.init` registers three Hopline hooks and keeps the returned `HookRegistration` handles
for the game's lifetime: `registerAuthContext` (cloud id + cached `passwordsEnabled` of the permanent
world, the same lookups the old `AuthHost` did; null for any other world, so Hopline's own provider answers),
`registerPlayerJoined` (`GuestLink.onPlayerJoined`) and `registerInviteHandledElsewhere`
(`PermaLanClient.isPermanentWorld`). `WorldSettingsApplier` applies online mode
via `JoinPolicy.applyOnlineMode`; `HostController` and `SettingsSync` start and update Hopline's `SkinService`
with `WorldSettings.toSkinSettings()`. `/skin` and the skin and password payloads are registered by Hopline's
loaders only; PermaLAN keeps its `WorldInfoPayload`.

## Hopline public API

`hopline-api.txt` mirrors Hopline's PUBLIC_API.md: these are the only Hopline names PermaLAN may compile
against or call, under Hopline's semantic versioning. `HoplineApiUsageTest` walks `src/main` and `src/test`
and fails when PermaLAN mentions any other Hopline type, so an internal name that disappears in a Hopline
release breaks the build here instead of at runtime. Hooks are registered, not assigned: `PermaLan.init`
calls `HoplineHooks.registerInviteHandledElsewhere`, `PlayerHooks.registerAuthContext` and
`PlayerHooks.registerPlayerJoined`, keeps the returned `HookRegistration` handles, and its auth provider
returns null for worlds it does not handle so Hopline's own provider answers. PermaLAN also uses Hopline's
`Blake3`, `Hashing`, `Json`, field readers `str`/`obj`/`arr`, `DevFlags.typeList` and version compat helpers
instead of keeping copies; only PermaLAN's extra field readers (`long`, `bool`, lenient family), its
`permalan.*` dev flags and its screen wrapper for Java mixins remain in `dev.permalan`.

Shared vanilla targets were checked: `IntegratedServer.<init>` TAIL (both: PermaLAN activates its cloud identities; Hopline returns
early when `inviteHandledElsewhere` says the world is PermaLAN's, and that check reads PermaLAN's binding store, not state set by
PermaLAN's own hook, so order does not matter); `PauseScreen.init` TAIL (both add a button at the same place, but Hopline's
"Invite friends" is hidden through `inviteHandledElsewhere` exactly when PermaLAN adds its status button); `PlayerList`
(Hopline `placeNewPlayer` TAIL vs PermaLAN `loadPlayerData`/`load` ModifyExpressionValue: different points); `Minecraft`
(`tick` TAIL in both, independent; PermaLAN `stop` HEAD, Hopline `disconnect`/`setScreen` HEAD: different methods);
`MinecraftServer` (accessors only, with distinct names, plus PermaLAN's stop/save hooks). No behaviour depends on injection
order, so no mixin `priority` is set; PermaLAN changes Hopline's behaviour only through Hopline hooks.

## Update check

**Why reuse Hopline's checker.** PermaLAN registers `permalan` → `Gnevoo/permalan` (Modrinth slug `permalan`) with
`dev.hopline.update.UpdateChecker` in `PermaLan.init`; Hopline registers itself. Both notices, the 24 h cache in
`<gameDir>/hopline/update-check.json`, the ignored versions, the single opt-out (`-Dhopline.updateCheck=false` or
the "Check for updates" toggle) and the users' privacy expectations then come from one implementation in Hopline, and
PermaLAN needs no HTTP code or extra privacy surface of its own. One launch makes at most one batch of requests
(`GET https://api.github.com/repos/<owner>/name/releases/latest`, `User-Agent: Hopline/<version>`, 5 s timeout);
disabled, cached or offline launches make none and log one INFO line.

**Where the notice lives.** StatusScreen shows the full notice at the top of its panel (one line per update,
PermaLAN first, then Hopline) with What's new (release page), Modrinth page and Ignore this version (dismissed in the
checker, so it stays hidden after a restart). WorldSettingsScreen is already full at 854x480 (GUI scale 2), so there
the notice is one line per update in the footer (replaced while a transient status message is shown), and the
persistent toggle sits at the bottom of the Cloud tab with a note that it applies to all worlds. Both screens and
Hopline's invite screen rebuild from an `UpdateChecker` listener while open and close it in `removed()`.

## Mod check: what is compared, and "Ignored mods" (1.3.5)

Only mods that can matter are compared: `ModCheck.comparable` drops the platform and our own mods, `PermaLan.TECHNICAL_MODS`
(libraries and fixes checked to have no blocks, items or worldgen), client-side mods and mods bundled inside others (all
loaders). The loader already refuses to start a mod whose library is missing, so a library never needs a check of ours. A
Fabric "library" badge counts only when `ModContent` finds no content in the mod: some content mods carry the badge too.
"Continue anyway" is remembered per world, per difference and separately for joining and hosting (`AcceptedMods`).

"Ignored mods" lives in `settings.json` (`ignoredMods`), not in `mods.json`, because every host rewrites `mods.json`. The
host still copies the ids into `mods.json`'s `client` list, which 1.3.0-1.3.4 skip, and into `ignored`, so newer versions
can tell them apart. `ModContent` marks what touches the world; anything it cannot look into, or that is not installed, is
marked as well, because ignoring a content mod can delete its blocks for good.

## Getting the world's mods

Hopline downloads, checks and swaps the files; PermaLAN decides which list to trust and offers it when the mod check fails.

- **`modsync.json` is signed.** Everybody who can join has the key to the cloud and can write any file there, so a list
  only counts if somebody with the creator's mods permission signed it (`ModPermissions`). It is a file of its own because
  PermaLAN up to 1.3.11 rewrites `mods.json` with the mods of whoever hosts. When there is a signed list, the mod check
  uses it instead of `mods.json`.
- **Old lists are refused**: each PC remembers the newest revision it has seen of each world (`permalan/mod-lists.json`).
- **A host without the permission** does not rewrite `mods.json`, cannot take mods out of the world and cannot open it with
  a mod it lacks that changes the world. A world without a known creator works as before, and offers no downloads.
  This is checked on the host's own PC: it keeps honest players from adding mods, not a modified PermaLAN.
- **Mods that are not on Modrinth** go to the cloud only if somebody with the permission presses the button. They are joined
  into as few files as possible (`modfiles/`), because Google Drive scripts hold 96 files per world. The cleanup of old
  copies does not know them, so publishing a list deletes the ones it no longer uses.

Hopline is a separate required mod again: it was bundled in 1.3.3 and 1.3.4 only while CurseForge had not approved it.

## A world is only opened with its Minecraft version (1.3.9)

A cloud world is never opened with another Minecraft version, newer or older, and there is no "continue anyway": a newer
one converts it for good and leaves the friends on the old version out, an older one damages it. `JoinFlow` compares the
`level.dat` in the cloud with the running game (`WorldVersion`) before the local copy is touched. Releases that play
together and write the same worlds count as the same (1.20 and 1.20.1, 1.21 and 1.21.1).

## Minecraft 1.18.2 and 1.19.2 (1.3.9)

The same sources as the other versions. What the old game lacks has a stand-in with the same name and methods in
`dev.permalan.compat.legacy` (or Hopline's `dev.hopline.compat.legacy`), and the replacements in `stonecutter.gradle.kts`
swap the imports, so the screens are written once. The legacy package is left out of the jars for 1.20 and newer.

On Forge there is no Kotlin for Forge to depend on: Hopline carries Kotlin relocated to `dev.hopline.shadow.kotlin`
and our jar is relocated to use that copy.

Forge up to 1.20.1 draws the HUD with a class of its own that never calls `Gui.render`, so the cloud icon is drawn from
its HUD event there (it was missing on Forge 1.20.1 before 1.3.9).

## Versions in between: 1.17.1, 1.19.4, 1.20.4, 1.20.6, 1.21.4, 1.21.5, 1.21.8 and 1.21.10

Same sources, new thresholds. They need Hopline 1.3.0, the first one with these versions. 1.20.4 is Fabric only and 1.17.1
is compiled for Java 16; the reasons are in Hopline's DECISIONS.md.

- **Leaving a world from the pause menu** goes through the static `PauseScreen.disconnectFromWorld` on 1.21.6-1.21.8, so
  `PauseScreenDisconnectMixin` has a static handler for those versions.
- **Forge 1.17 has no client commands**: `/permalan` is read from the chat, as on 1.16.5.

## Minecraft 1.13.2 (2026-12-27)

Only Forge exists for it. The names, and the Mixin Hopline carries, are explained in Hopline's DECISIONS.md;
`mappings-1.13.2.gradle.kts` and `names-1.13.2.txt` are copies of Hopline's and must stay the same.

- **A text box is no widget in 1.13**, so `compat/legacy/EditBox` wraps it in one, and the screens stay as they are. Tab goes
  from one box to the next because Hopline does it; buttons cannot be reached with the keyboard, as in the whole game there.
- **Chunks are written by one slow thread**, as on 1.12.2: a copy of the world waits for it (`finishChunkWrites`), and closing
  the world first queues the chunks that thread left behind (`ServerLevelMixin`).
- **The list of worlds is read by the subclass** of the class that looks like the one to change (`LevelStorageSourceMixin`).

## Minecraft 1.14.4 and 1.15.2 (2026-12-27)

The same screens, on the stand-ins Hopline has for what Minecraft 1.16 brought (its DECISIONS.md explains them).

- **`/permalan` is read from the chat box** and added to its completions, because the Fabric API has no client commands there.
- **Dropping an image for the icon** uses the window's own callback; vanilla screens hear of it from 1.16 on. 1.14.4 has no
  library for the "open file" dialog, so its button says to drop the image.
- **Forge uses the nested build of 1.16.5**, and 1.14.4 needs MixinBootstrap, which Hopline asks for at startup. The rule
  about mixins that extend `Screen` on 1.14.4 is in Hopline's DECISIONS.md; `MenuButtons` exists because of it.
- **`>=1.13` belongs in every condition for these two**: 1.12.2 shares the sources and is also "before 1.16".

## Minecraft 1.16.5 (1.3.10)

The same sources again, on Java 8 this time. Mods can be built on the Hopline jars of 1.16.5 since 1.2.3.

- **HTTP** comes from `dev.hopline.compat.java8`, Hopline's stand-in for `java.net.http`: the storage backends only change
  their imports. It also trusts the root certificates old Java 8 runtimes lack.
- **Forge 1.16.5 is a nested build** (`forge-1.16/`), for the same reasons as Hopline's: ModDevGradle starts at 1.17 and
  Architectury Loom cannot share a build with Fabric Loom. `:1.16.5-forge` generates the sources and runs it. The jar uses
  the Kotlin inside Hopline, as on 1.18.2.
- **Saves**: 1.16.5 has no `saveEverything`; vanilla saves the players and then calls `saveAllChunks`, so the hook that
  follows its saves is there, except for the one of `stopServer`. The region files are the same, with the chunk's
  position inside `Level` and its entities in the same file.
- **Game mode**: opening to LAN sets one for every player in the player list instead of asking the world, so
  `PlayerListMixin` clears it for permanent worlds.
- **Forge 1.16 has no client commands**: `/permalan` is read from what the player sends.

On every Forge version up to 1.20.1 the password is asked inside the world, so a wrong one looked like a lost connection:
the guest was sent back in and asked again without a word. The disconnect screen now stays, with its reason.

## Preparing the P2P host before the world opens (Hopline 1.3.0)

Whoever took over a permanent world started its P2P side (router, public address, relay) only once the world was open, so
the first routes in the lease lacked P2P and the waiting players had to try again. `JoinFlow.host` now starts it right
after claiming the world, while it downloads and loads (`HostPreparation`), and `HostController` opens it with the game
port.

- **Invisible to the others**: the lease still gets its routes only when the world is open and its settings are applied.
- **No extra cloud requests**: the preparation has no access to the cloud; its signaling starts with the opening.
- **It ends with the claim.** The thread that keeps the claim drops the preparation when the start is cancelled or fails.
- If the preparation failed, the host starts the old way.
- **Routes that change while the session starts** are written to the lease as soon as it has started. They used to wait for
  the next heartbeat (30 s), which a prepared route hit easily: it is ready before the session is.

## Minecraft 1.12.2 (1.3.11)

Forge only, with the same cloud format and the same invites. MixinBooter is required, as for Hopline.

- **Nested build** (`forge-1.12/`) with RetroFuturaGradle, like Hopline's: `:1.12.2-forge` generates the sources,
  `mapNames` puts the old names in them (`names.txt`) and they compile next to `forge-1.12/src`. What the game lacks comes
  from `dev.hopline.mc` (Hopline's 1.12.2 names, now part of its public API) and from `dev.permalan.mc`, which has the
  widgets, lists and tooltips the screens are written with. The language files become `.lang` files, with the few game
  texts 1.12.2 does not have.
- **Chunks are written late**: the game hands them to its file thread, which rests between one and the next. Reading the
  region files right after a save would miss some, so an upload waits for that thread (`finishChunkWrites`). The last save
  of a closing world also queues the chunks the game had left for later.
- **Chunks over 1 MB** stay in the region file, with 255 in the size byte and the real length in the chunk (a Forge
  extension). `RegionCodec` reads and writes them that way; newer versions move them to `.mcc` files.
- **Players**: `level.dat` holds a copy of the host's player and the game prefers it over `playerdata`. It is ignored in
  permanent worlds, or the next host would become the previous one.
- **Closing a world blocks the screen** until it is saved, so the notice about a slow save cannot be drawn there.
- **No file dialog library**: the world icon is chosen with Java's own dialog.
- **Worlds are never opened or left inside a scheduled task** (`OutsideTaskQueue`): the game keeps the queue locked while it
  runs them, and both wait for the server thread. A mod that schedules a client task from that thread meanwhile (Thermal
  Expansion, on every world load) hung the game for good. They run at the end of the tick instead. Later versions do not
  lock the queue.

## Minecraft 1.8.9, 1.9.4, 1.10.2 and 1.11.2 (2027-01-02)

Forge only, with the same functions, cloud format and invites as 1.12.2. Built like Hopline's (its DECISIONS.md explains
the nested build `forge-1.8/`, the layers of sources, the names files, MixinBooter 12.7 and the mixins without lambdas).

- **Same readable names as 1.12.2.** The internal numbers of methods and fields do not change between versions, so the
  game is renamed with 1.12.2's list first. `names-<version>.txt` only has what really differs.
- **Their own Hopline version** (`old-forge-hopline`): they exist since 1.3.6, and the other variants keep the older one
  they ask for. `.github/gradle/hopline.sh` downloads both.
- **A chunk saved twice in a row was lost** (also on 1.12.2). The game drops a newer save of a chunk while the previous one
  is being written. Harmless while playing, but in the last save it loses what was done since. `AnvilChunkLoaderMixin`
  lets it wait its turn.
- **1.8.9 does not save when closing if saving was paused**, and it is paused during each copy. Later versions resume it in
  `stopServer`; here `MinecraftServerMixin` does, so leaving in the middle of an upload loses nothing.
- **"Save and Quit" could freeze for good.** The server stops by itself when its owner leaves, and the game waited for a task
  that it was never going to run. `IntegratedServerMixin` stops waiting once the server has stopped (also on 1.12.2).
- **Worlds of 1.8.9 and 1.7.10 do not say their version.** `WorldVersion` recognises them by what `level.dat` has (border,
  name) and gives them the numbers 8 and 7. An unknown version passes for a good one, and a newer game would convert the
  world for everyone.
- **Kick reasons are plain text before 1.12**, so the one of a host who leaves is recognised by its English words; otherwise
  the guests would not be asked whether to go on.
- **Mod lists**: before 1.11 mod ids have capitals, and Forge lists itself as a mod. Both are ignored when comparing.
- **Chunks over 1 MB do not exist there**: Forge keeps them in the region file only from 1.12 to 1.14.4.

## Every variant of Spanish (2026-12-27)

Minecraft shows English when a mod lacks the exact language chosen, so `es_ar` or `es_mx` did not get the texts of
`es_es`. The build copies `es_es` to every variant the game has (`gradle/spanish.gradle.kts`). Only `es_es` is edited.

## Far terrain of Distant Horizons and Voxy

Both keep it in one folder for a server and inside the world for a world of this computer, and the world's folder is
replaced whenever a newer copy arrives: every new host started without any. `LodFolders` gives them one folder for each
permanent world, `permalan-cache/<cloud id>/lod`, whatever the player is. What there was is moved there the first time.

- **Distant Horizons** is told through its API (`IDhApiSaveStructure`, since 2.3) by reflection, with the lowest
  priority: another mod that chooses the folder wins. **Voxy** has no API, so `SameVoxyMixin` changes the result of
  `getBasePath`; if that method goes away, Voxy works as it does without PermaLAN.
- The folder the mod would take says whether the player is the host. Distant Horizons asks while the server starts,
  before the game knows it has one.
- A newer copy replaces the world before the mods ask for their folder, so `WorldDownloader` takes the terrain out of the
  old one (`LodHome.gather`), and so does the first visit as a guest. Of two for the same dimension the larger one stays.
- What Voxy has under `127.0.0.1` is not moved: any world reached through a tunnel had that address.
- Voxy's folder is left out of the upload and of the staging copy: it can be many MB, and its files are locked meanwhile.

## Two players with the same Minecraft UUID (1.3.12)

The lease knew its holder only by UUID, and offline launchers derive it from the name. A friend with the host's name (or
account) was taken for the host coming back after a crash: they got the lease and the real host was sent to the menu.

- `Holder.pc` tells the PCs apart (`PcId`). A live lease is ours only if both match. After a crash, the same PC and game
  folder still get it back at once; another PC waits for it to expire (2 minutes).
- The friend is stopped with an explanation instead of joining: the game itself drops the first of two equal players.
- Leases from older versions have no `pc` and count as another PC, so updating only the friend already protects the host.
  A friend who has not updated still takes the world over.
- While the other PC uploads the world to close it, this one waits as before: that is how one person changes PC.

## Notice on entering a world that is not permanent

`EnableNotice` writes one line in the chat of the player's own worlds, each time they enter: the command, and a link that
runs it. Guests never see it.

- **The link runs `/permalan enable`**, so it opens what the command opens, with the same checks.
- **Forge 1.19 to 1.20.1 and NeoForge up to 1.21.1** run the client commands the player types, but send the clicked ones to
  the server, which does not know them. `TypedCommandsMixin` runs PermaLAN's own there.
- **The chat is closed for the wizard**: clicking a message leaves the chat open, and Hopline's `openNextTick` waits for it
  to close. It is done on the next tick because newer versions put the chat back after running a clicked command.
