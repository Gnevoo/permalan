# PermaLAN Quick Guide
*Versión en español: [GUIA.md](GUIA.md)*

This guide is for friends who just want to play: it explains step by step how to install the mod, create the shared world, invite everyone else, and fix the most common problems.

## 1. Install the mod

1. Everyone needs the same **Minecraft Java** version: 1.8.9, 1.9.4, 1.10.2, 1.11.2, 1.12.2, 1.13.2, 1.14.4, 1.15.2, 1.16.5, 1.17.1, 1.18.2, 1.19.2, 1.19.4, 1.20.1, 1.20.4 (Fabric), 1.20.6, 1.21.1, 1.21.4, 1.21.5, 1.21.8, 1.21.10, 1.21.11, 26.1.2, 26.2, 26.3, 26.4 or 26.4.1. A shared world is only opened with the version it was saved with.
2. Install the mod loader your group uses:
   - **Fabric**: Fabric Loader, **Fabric API**, **Fabric Language Kotlin** and **Hopline**.
   - **NeoForge** (1.20.6 to 26.4.1): **Kotlin for Forge** and **Hopline**.
   - **Forge** (1.8.9, 1.9.4, 1.10.2, 1.11.2, 1.12.2, 1.13.2, 1.14.4, 1.15.2, 1.16.5, 1.17.1, 1.18.2, 1.19.2, 1.19.4 and 1.20.1): **Hopline**, on 1.20.1 also **Kotlin for Forge**, on 1.14.4 also **MixinBootstrap**, and on 1.12.2 also **MixinBooter** (on 1.8.9 to 1.11.2, version 12.7 exactly).
3. Download **PermaLAN** and **Hopline** for your version and loader, and put the `.jar` files in your Minecraft `mods` folder.

All friends must have PermaLAN and the same mods installed.

## 2. Create the world and connect the cloud

1. Enter a Singleplayer world (new or existing) and run `/permalan enable` (or click the link that PermaLAN leaves in the chat when you enter), or open the world to LAN.
2. The PermaLAN wizard appears. Choose where to store the world:
   - **Google Drive**: the quickest, one minute. Follow [Google Drive step by step](#google-drive-step-by-step).
   - **Dropbox**: follow [Dropbox step by step](#dropbox-step-by-step).
   - **S3 / R2**: if you already have a bucket (Cloudflare R2, Backblaze B2, MinIO…). It is explained in the [wiki](https://github.com/Gnevoo/permalan/wiki/Cloud-Providers).
3. Wait for the first upload of the world to the cloud to finish. You will see a tiny indicator at the top right.

### Google Drive step by step

Only the person who creates the world has to do this.

1. In the wizard, choose **Google Drive** and then **One click (recommended)**.
2. Click **Sign in with Google**. Your browser opens.
3. Pick the Google account where you want to store the world and allow the permission. PermaLAN can only see the files it creates itself, never the rest of your Drive.
4. When the browser tells you to, close the tab and go back to Minecraft. It should say **Connected**.

That is all: there is no script to copy. Your friends join with the invite, without signing in to Google.

> With "One click", the invite gives access to every PermaLAN world you keep in that Drive. Send it only to people you trust.

**If something goes wrong:**
- **The browser does not open, or it stays on "Waiting for the browser…":** cancel and click **Sign in with Google** again.
- **It says the permission was not granted:** try again and allow access on Google's page.
- **It says the sign-in service is not responding:** try later, or use the advanced method, which does not depend on it.

#### Other ways to use Google Drive

- **Each friend's own account (most secure):** the invite carries no key, and you add or remove friends by e-mail. In return, each friend signs in to Google and selects the world files once. It is explained in the [wiki](https://github.com/Gnevoo/permalan/wiki/Google-Drive).
- **Apps Script (advanced):** you create your own script in Google and do not use PermaLAN's sign-in service. It takes about 4 minutes and uploads are slower. The steps are right below.

### Google Drive with Apps Script (advanced)

**You only need this if you do not want to use "One click".** The **Open Apps Script** and **Copy script** buttons only appear if you choose **Google Drive → Apps Script (advanced)** in the wizard.

What you need to click is marked in red in the screenshots.

**1. Open Apps Script.** In the wizard, click **Open Apps Script**. A new empty project (*Untitled project*) opens with the Google account where you want to store the world.

**2. Paste the script and save it.** In the wizard, click **Copy script**. In Apps Script, check that the file **Code.gs** (not appsscript.json) is selected on the left, click the code, select all with **Ctrl+A**, paste with **Ctrl+V** and save with **Ctrl+S** or the floppy icon. While it says *Unsaved changes*, it is not saved. **Check:** at the top, the function dropdown must say **autorizar**. If it says **myFunction**, the script has not been pasted into Code.gs or has not been saved: repeat this step.

![Save the script](img/google/02-guardar.png)

**3. Show the manifest.** Click the gear (**Project Settings**) on the left bar and tick **Show "appsscript.json" manifest file in editor**.

![Show appsscript.json](img/google/03-ajustes.png)

**4. Paste the manifest.** Go back to the editor (the `<>` icon) and open **appsscript.json**. In the wizard, click **Copy settings**. In Apps Script, select all with **Ctrl+A**, paste with **Ctrl+V** and save with **Ctrl+S**. This enables the Drive API automatically. When you save, **Drive** appears in **Services**.

![Paste appsscript.json](img/google/04-manifiesto.png)

**5. Authorize.** Open **Code.gs**. The dropdown at the top must say **autorizar**. Click **Run**.

![Run autorizar](img/google/05-ejecutar.png)

Google asks for permission. Click **Review permissions**.

![Review permissions](img/google/06-revisar-permisos.png)

A separate window opens. If it asks you to choose an account, choose the same one. The red warning *Google hasn't verified this app* will appear. This is normal: the «app» is your own script. Click the small link **Go to Untitled project (unsafe)**, inside the red box. Do not click *Back to safety*.

![Unverified app warning](img/google/07-no-verificada.png)

On the next screen, scroll down and tick **Select all**...

![Select all](img/google/08-acceso.png)

...and click **Continue**.

![Continue](img/google/09-continuar.png)

The window closes. At the bottom, in *Execution log*, it must say **Carpeta PermaLAN lista** and *Execution completed*.

![Execution log](img/google/10-registro.png)

**6. Publish the web app.** At the top right, click **Deploy → New deployment**.

![Deploy, New deployment](img/google/11-implementar.png)

Check that **Who has access** says **Anyone**. If it says anything else, the mod will not be able to connect. Then click **Deploy**.

![New deployment](img/google/12-nueva-implementacion.png)

**7. Copy the URL.** In **Web app → URL**, click **Copy**. That address ends in `/exec`. Paste it into the mod's wizard and click **Connect**.

![Copy the /exec URL](img/google/13-url.png)

> The `/exec` URL is like a key to your PermaLAN folder: share it only inside the world invite, never publicly.

### Dropbox step by step

1. In the game, click **Open Dropbox console** and sign in.
2. In **Create app**, select **Scoped access**, then **App folder**, give it a name and click **Create app**.

   ![Create app](img/dropbox/en/01-crear.png)
3. **Permissions** tab: tick `files.content.write` and `files.content.read` and click **Save changes**.

   ![Permissions](img/dropbox/en/02-permisos.png)
4. **Settings** tab → **OAuth2**: click **Copy URI** in the game, paste it into **Redirect URIs** and click **Add**. Leave **Allow public clients** enabled.

   ![Redirect URI](img/dropbox/en/03-redireccion.png)
5. In **App key**, copy the **App key** (the secret is not needed: do not share it).

   ![App key](img/dropbox/en/04-clave.png)
6. Paste the key into the game and click **Connect**. In the browser, Dropbox warns of an «unknown developer» (that's you): **Continue**.

   ![Warning](img/dropbox/en/05-aviso.png)
7. Click **Allow** and go back to the game.

   ![Allow](img/dropbox/en/06-permitir.png)

## 3. Copy the invite

Once the world is in the cloud, a message appears in chat with a **Copy invite** button (you can also use `/permalan invite` or the **PermaLAN** menu on the pause screen). Click the button and send the copied text to your friends through whatever you like (Discord, WhatsApp…).

The invite works like a password: it is the access to your cloud. **Share it only with trusted friends and do not post it anywhere.**

## 4. How a friend joins

1. Your friend opens Minecraft with PermaLAN installed.
2. They go to **Multiplayer → Join via PermaLAN**.
3. They paste the invite you sent them and click **Connect**.
4. The mod reads the world state:
   - If you are playing and hosting the world, they connect directly to you.
   - If nobody is hosting, they download the world from the cloud, open it and become the host.
   - If another friend is opening it at that moment, they wait a few seconds and connect automatically.

## 5. What happens when the host leaves

The host is whoever has the world open at that moment. When they leave the world or close the game:

1. Their game saves the world to the cloud and disconnects.
2. Everyone else sees the **«The host has disconnected»** screen with the question **Do you want to keep playing?**
3. Anyone who clicks **Yes, keep playing** enters the draw to be the new host:
   - First the **preferred hosts** you set in the world settings are chosen, in that order.
   - If none of them is online, one is chosen at random from those who said yes.
4. The chosen player opens the world automatically (you will see «You are the new host: opening the world…») and everyone else reconnects automatically (you will see «Waiting for … to open the world…»).
5. If nobody clicks **Yes, keep playing**, the world stays saved in the cloud until the next time someone joins with the invite.

## 6. Player passwords

Each world can ask its players for a password so nobody can join using your name. It is on by default.

- **The first time** you join a world, the mod asks you to **create your password** (at least 4 characters, you type it twice).
- You only type it once: it is saved on your computer and on future visits you join without typing anything.
- Your password is never sent to the cloud; only a public key is stored in the world.
- If you join another world, it will ask you to create another password for that world.
- **Forgot your password?** There is no way to recover it in the game: ask the world's host to reset it from the world settings. The next time you join, it will ask you to create a new one.
- Passwords can be turned off in **World settings**, inside the PermaLAN menu.

## 7. Skins

PermaLAN comes with its own skin system, on by default, and it works both with a purchased Minecraft and without one:

- **Automatic**: each player automatically gets the skin of the premium Minecraft account with the same name (if one exists).
- **Manual**: inside the world, anyone can change their skin with these commands:
  - `/skin <name>` — uses the skin of the Minecraft account with that name.
  - `/skin url <address> [slim|classic]` — uses a PNG image from the internet (64x64 or 64x32 pixels).
  - `/skin reset` — goes back to your normal skin.
  - An administrator can give another player a skin with `/skin set <player> <name>`.
- Skins can be disabled or restricted in **World settings**.

## 8. World settings

In the game, press **Esc** and open the **PermaLAN** button (or use `/permalan status`). There you can see the world status: who the host is, when it was last saved, free space in the cloud, addresses and connected players. From there you can open **World settings**:

- **Access**: *Premium only* (online mode: only official Minecraft accounts) or *Premium and non-premium* (offline mode: players without an official account can also join; turn on the whitelist or passwords, because anyone can use any name).
- **Whitelist**: only the names you put on the list can join.
- **Difficulty**, **Starting game mode**, **PvP** and **Commands for everyone**.
- **Cloud backup**: every 5, 10 or 15 minutes (it is always saved on exit).
- **Preferred hosts**: the order in which a new host is chosen when the current one leaves.
- **Player passwords**, **PermaLAN skins**, **Premium account skins** and **/skin for everyone**.

Settings are saved in the cloud and applied by whoever hosts the world.

### Permissions

The menu, its settings and `/permalan` belong to the **world's creator** (whoever made it permanent), hosting or not: when a friend hosts, the creator still has the **PermaLAN** button on the pause screen, and that friend does not. The creator always has the game's commands too.

In **World settings → Permissions → Player permissions** the creator ticks what each player can do:

- **Menu**: PermaLAN's menu and commands.
- **Commands**: the game's commands, as an operator.
- **Skin**: change their own skin with `/skin`, even if it is not allowed for everyone.
- **Mods**: change which mods the world has.

Also in chat: `/permalan perms list`, `/permalan perms grant <player> <menu|commands|skin|mods|all>` and `/permalan perms revoke <player> <…>`.

- Everybody needs this version: whoever hosts with an older one is still in charge of everything while hosting.
- In worlds that already existed, the creator is recorded the first time they enter with this version from the PC where they made the world permanent. Until then, everything stays as it was.
- The creator is recognised by their PC. If you change computers, copy the file `config/permalan/signing-key` and never give it to anybody.
- If you lose that file but still have the PC where you made the world permanent, use `/permalan perms claim`; then each friend types `/permalan perms retrust` once.
- Permissions keep order among friends, they are not a safe: whoever has the invite can reach the world's files in the cloud. Do not publish it.

## 9. The save indicator

While you play, a small cloud with no text appears at the top right:

- **It fills in green**: the world is being uploaded to the cloud; when it is all green, it has been saved.
- **It turns red**: the copy could not be saved. Above the inventory, the notice «Could not save the cloud copy» appears, and the details are in the **PermaLAN** panel (Esc → PermaLAN). It will be tried again on the next backup.

When you leave the world (**Save and Quit**) or close the game, the **«Saving world to cloud…»** screen appears with a progress bar. Wait for it to finish: the mod closes the game when saving is done. If the cloud does not respond, it will close anyway after 3 minutes, and anything missing will be uploaded the next time someone hosts the world.

## 10. Common problems

**It does not connect.**
- Check that the invite is pasted in full and without odd spaces (it starts with `permalan1:`).
- If it says the host is hosting but cannot be reached, it is usually the network: try having the host enable UPnP on the router. The direct connection usually works; if not, the other methods are tried.
- If it says the world does not have any cloud copy yet, the host has not finished the first upload yet.

**I don't see "Open Apps Script" or "Copy script".**
- That is normal: you no longer need them. Choose **Google Drive → One click (recommended)** and sign in. If you prefer the script, choose **Apps Script (advanced)**.

**Google Drive with Apps Script: «Drive API has not been used in project…» (error 403).**
- The bridge's Apps Script project does not have the Drive API enabled. In the Apps Script editor: **Services** (the + on the left) → **Drive API** → **Add**. Save, run `autorizar` again and create a new version of the deployment (Deploy → Manage deployments → edit → New version).

**Different mods.**
- All players must have the same mods and versions. PermaLAN checks this before connecting or opening the world:
  - **You are missing a world mod:** it will not let you join or open the world (opening it without it would delete its blocks). Install the mod at the version it shows.
  - **You have a different version:** it warns you and you can continue anyway, although something might break.
  - **You are going to open the world with new mods:** it warns that from then on everyone will need them. If you cancel, nothing changes.
- Purely visual or optional mods (Sodium, Iris, Mod Menu…) and libraries do not count. If you still get a warning about a mod that does not matter, the host can add it in **World settings → Ignored mods**.

**Another player is the host.**
- This is normal: only one player can host at a time. If there is already a host, you connect to their game automatically. If you want to host it yourself, wait for the current host to leave (or ask them to leave) and join again.

**The cloud world is newer.**
- If your local copy is older than the cloud copy, the mod will not let you upload it over it: first it downloads the new version from the cloud and then you open the world. That way nobody overwrites anyone else's changes.
- If the host loses its connection and another player takes over, the former host will see the notice "You are no longer this world's master". Click **Back to menu** and enter the world again to play the good version.

**More help.**
- **PermaLAN → Debug mode: Yes** shows detailed information about every upload and connection on screen and in chat, useful if you ask for help.
