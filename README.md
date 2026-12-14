# KS StreamFlix

[हिन्दी में पढ़ें](README.hi.md)

> Part of the [KS-Suite](https://github.com/kumasumit/ks-suite).

## 1. What it does

KS StreamFlix is a free home media server with its own apps. You keep your movies, TV shows, songs and photos on one computer (the **server**, a Mac or a Windows PC), and watch them on your phone, Google TV, Mac or Windows PC (the **clients**). Everything stays on your home network: no account, no cloud, no subscription.

*Screenshot: the client's home screen, with a row for each library.* (`docs/screenshot-home.png`)

## 2. Platforms

| | Platform | Status |
|---|---|---|
| **Server** (KS StreamFlix Server) | macOS (Apple silicon), Windows 11 | released |
| **Client** | Android phone, Google TV | released |
| **Client** | macOS, Windows 11 | released (new in 1.8.0) |


## 3. Download and install

Every file is on the [Releases page](https://github.com/kumasumit/ks-streamflix/releases). Next to the files is `SHA256SUMS`; to check a download, compare its checksum with the line for that file (`shasum -a 256 <file>` on a Mac, `Get-FileHash <file>` in Windows PowerShell).

| For | File |
|---|---|
| Server on a Mac | `ks-streamflix-vX.Y.Z-server-macos-arm64.dmg` |
| Server on Windows | `ks-streamflix-vX.Y.Z-server-windows-x64.msi` |
| Client on a Mac | `ks-streamflix-vX.Y.Z-macos-arm64.dmg` |
| Client on Windows | `ks-streamflix-vX.Y.Z-windows-x64.msi` |
| Android phone, Google TV | `ks-streamflix-vX.Y.Z.apk` |

- **Mac:** open the disk image and drag the app to Applications. The app is not signed by Apple, so macOS says it cannot check it. Close that message, open **System Settings → Privacy & Security**, scroll down and choose **Open Anyway** next to KS StreamFlix.
- **Windows:** double-click the `.msi`. If SmartScreen says "Windows protected your PC", choose **More info**, then **Run anyway**. The client installs for your user only and does not ask for an administrator password; the server asks for one.
- **Android and Google TV:** open the `.apk`. Android asks once to allow installs from the app you used (for example your browser or files app). On Google TV, copy the file to the TV or use a file manager app.

## 4. First-time setup

There are two kinds of app. Set up the **server** once, then connect each **client** to it.

**Step 1: the server.** Install KS StreamFlix Server on the computer that holds your media and open it. In its window choose **Open dashboard** (also in the menu bar on a Mac, or the notification area on Windows). Create the owner account, then add a library: choose a folder and say what it holds (movies, TV shows, songs or photos). Name files the usual way (`Movie Name (2020).mkv`, `Show/Season 1/…`).

**Step 2 (Windows only): the Windows Firewall.** So that phones and TVs can reach the server, Windows must allow it on your **private** network. The first time the server starts, Windows asks; choose **Allow** for private networks. The server can also add the rule for you (it asks for administrator permission and opens private networks only). If a client cannot find the server, see *Troubleshooting*.

**Step 3: connect a client.** Open the client on the phone, TV, Mac or Windows PC. It looks for servers on your network and lists them, or you can type the server's address. Then pair it:

- **PIN:** on the server computer open the dashboard, choose **Pair a device**, and enter the 4-digit PIN in the client. This works on every client.
- **QR code:** where this is turned on, the dashboard shows a QR code. Scan it with the phone, or paste its pairing link in a Mac or Windows client. The code names your server, so the client only ever trusts that server.

**Step 4: several servers.** A client remembers every server it has paired with (for example one at home and one at a relative's). Choose **Servers** in **Settings** to add one, rename it, switch (the **Use** button) or remove it; the other stays saved. If a server is switched off, the client shows it as offline and you can switch to another; it connects again when the server is back.

**Step 5: profiles.** A profile is one person's own place in the app (their own watch history and "Continue watching"). After pairing, choose which profile this device uses. The owner can protect a profile with a PIN and limit which libraries and which devices a profile may use.

## 5. Using it

- **Home:** one row per library, and **Continue watching**. Choose **See all** for a whole library.
- **Movies and TV shows:** pick a title and play it. Choose audio and subtitles in the player; video the device cannot play directly is converted by the server. On Mac and Windows press **F11** for full screen.
- **Songs:** play a song or a whole album; music keeps playing while you browse.
- **Photos:** browse by date, folder or album, view a photo full size, or start a slideshow.
- **Search:** type a title to find it in every library.

## 6. Settings

Open **Settings** in the client. Each choice is a list that shows its current value: select it (OK on a TV remote), pick another value, and it applies at once. Back closes the list without a change.

- **Appearance:** **Language** (the system language, English or Hindi; your choice is remembered), **Theme** (System default, Light or Dark) and **Layout** (Grid or List).
- **Server and profile:** **Profile** lists the profiles this device may use, with their pictures; a lock means it asks for its PIN first, and **Kids** marks a profile with an age limit of 12 or less. The owner sees **Manage profiles**, which says where profiles are changed: on the server computer, in the dashboard under **Profiles**, where a profile can also get a **Hindi name** that shows when the app is in Hindi. **Servers** adds, renames, switches and removes servers (see step 4); **Sign out**.
- **Playback:** skip intros automatically, play the next episode automatically, and on a phone the screen rotation.
- **App updates:** the app checks GitHub once a day for a new version and asks before installing. You can turn the check off or choose **Check now**. A DEV (test) build never looks for new versions.

## 7. Privacy

KS StreamFlix is local first. Your media and watch history stay on your server; nothing goes to a cloud. There is no analytics, advertising or crash reporting. The connection between a client and its server is encrypted with the server's own key, and a new device must be paired with the server's PIN before it can see anything. The only outside contact is the update check, which asks GitHub for the newest release and sends no account or media information. The owner can remove a paired device at any time.

## 8. Troubleshooting

- **The client finds no servers.** The phone, TV and server must be on the same Wi-Fi or network. On Android 17 and later, allow **Nearby devices** when asked (choose **Find servers** if you said no). Or type the server's address (shown in the server window) by hand.
- **"Can't reach <server> at <address>."** The client tried three times (about 15 seconds). Check that the server is on and on the same network, then choose **Servers** to try another one or pair again. The same message appears for a wrong address; a wrong or incomplete address or PIN always gives a message, never an endless wait.
- **On Windows the client cannot reach the server.** On the server PC open **Windows Security → Firewall & network protection → Allow an app through firewall** and make sure KS StreamFlix Server is ticked for **Private**. Make sure the network is set to Private, not Public.
- **"This server speaks only to this computer."** You are in the server app. Use the client app to connect to another computer's server.
- **The PIN is refused.** The PIN is shown in the dashboard under **Pair a device** and may change after use; read the current one.
- **A photo or poster looks wrong or slow.** The first time, the server prepares the picture; it is faster afterwards.
- **macOS says the app is damaged or cannot be checked.** Use **Open Anyway** as in the install steps.

## 9. Uninstall

- **Mac:** quit the app and drag it from Applications to the Bin.
- **Windows:** open **Settings → Apps → Installed apps**, choose KS StreamFlix (or KS StreamFlix Server) and **Uninstall**.
- **Android and Google TV:** press and hold the app, then choose **Uninstall**.

Your media files are never touched. The app's own data (settings, the server's database and the saved pairing) stays in your user account's application data folder (`~/Library/Application Support/KS StreamFlix` on a Mac, `%APPDATA%\KS StreamFlix` on Windows) and can be deleted by hand for a clean start.

---

# For developers

## Getting started

```bash
git clone --recurse-submodules <repo-url> ks-streamflix
cd ks-streamflix
./gradlew check
./gradlew :desktop:mac:run
```

`./gradlew check` needs JDK 17 and Node 23.6 or later. Building the Android apps also needs `ANDROID_HOME`, NDK 27.3.13750724 and CMake 3.22.1 ([Playback engine](specs/playback-engine.md#how-it-is-added)). The specs start at [specs/index.md](specs/index.md).

## Release

Releases are cut by platform version tags after the owner's approval; see [App updates](specs/app-updates.md) and the suite release cycle.

## License

MIT. See [LICENSE](LICENSE).
