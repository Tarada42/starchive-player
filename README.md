<div align="center">

# STArchive Player

**Stream DJ sets from ST Archive — on your phone and in the car.**

_Android app · Kotlin · Jetpack Compose · Media3/ExoPlayer · Android Auto_

</div>

STArchive Player is a native Android music player for the [ST Archive](https://starchive.streambox.space) — a community of Twitch DJs (team Stellar Transmissions). Browse every DJ, stream their sets, tune into who's live right now, download sets for offline listening, and control it all from the car.

> Full overview: **[ABOUT.md](ABOUT.md)** · Upcoming work: **[FEATURES-ROADMAP.md](FEATURES-ROADMAP.md)**

## What's new in 1.6.10

- **The artist grid fits the screen** — two columns on a phone, three in tablet portrait, six in
  landscape, instead of the fixed two that left a tablet with enormous tiles.
- **Every grid tile has the (i) button**, so the DJ profile is one tap away in grid as well as list.
- Tile names stay on one line with an ellipsis — no more `teknokat2 / 22` mid-word breaks.

## What's new in 1.6.9

- **DJ profile sheet** — the (i) button now opens a real profile: artwork header, **LIVE** badge
  with the stream title and viewer count, sets and followers, the newest set with its size and age,
  the bio, and working social links.
- **Fixed "Could not load your selection"** in Android Auto — a live item was resolved by looking
  the DJ up in the current live roster, so it failed as soon as they stopped streaming or the head
  unit reconnected. Live items now resolve from their own id, and cached sets survive a restart.

## What's new in 1.6.8

- **The DJ list no longer re-sorts under your finger** when the archive refreshes mid-scroll.

## What's new in 1.6.7

- Fixed "Latest" reading `M11` instead of `Nov` on the DJ profile (root-locale month names).

## Testing builds

Closed testing (this is the one that leads to production — Google needs **12 testers opted in for
14 consecutive days** before a personal account can publish):

**https://play.google.com/apps/testing/com.starchive.player**

Sign in with the Google account that was added to the track, tap *Become a tester*, then *Install*.
Updates arrive automatically afterwards. That link serves the newest **approved** release; a build
that is still in review is only available through internal app sharing, which is per-upload and
expires.

## What's new in 1.6.5

- **Android Auto search** finds DJs, live ones first. Danish letters are folded, so typing
  `aase` finds `Åse` and `ae` finds `Ærø`.
- **Downloads tab** in the car: every set saved for offline listening, played from storage.
- **Artist grid or list** — the car follows the List/Grid toggle on the phone's Artists screen.
- **DJ sub-folders** — Live (when streaming), Latest, All sets and Downloads.
- **Fixed:** opening a DJ stalled ~2.5 s whenever nobody was live; downloaded sets streamed from
  the network instead of the saved file; a failed voice match stopped playback.
- Voice search works where Google supports media commands; in Danish it is unavailable, which
  is a Google limitation, not an app one.

## What's new in 1.6.4

- **Live now stops showing DJs who went offline** — a successful check that finds nobody streaming now clears the list instead of falling back to the previous roster. Refresh, and opening Live now in the car, both re-ask the server; a DJ no longer appears as "live" at the top of their folder once they stop.
- **The Refresh button shows it is working** — it reads "…" while the request is in flight instead of looking inert.

## What's new in 1.6.3

- **Fixes an instant crash on Android 15 and 16** — the app could close itself right after the splash screen, before the first list appeared. The media session asked the player which commands it supported, that question looped back into itself until the stack ran out, and the playback service died with it. Reproduced and fixed on an emulated Pixel 6 running both Android 15 and Android 16.
- **Everything else behaves as before** — browse, archive playback, live streams, the notification and the car are untouched.

## What's new in 1.6.2

- **The player is locked to this app** — the media service was exported and accepted any controller, so another installed app could browse your library and push its own tracks into playback. Now only the app itself, the media notification and the car may connect; everyone else gets no library and no queue.
- **Links are checked before they open** — DJ socials and Twitch links go to your default browser only when they are plain http(s); `tel:`, `intent:` and rogue hosts are dropped.
- **Release builds are signed properly** — a clean checkout can no longer silently produce a "release" APK signed with the public debug key.
- **Cloud backup is off** — reinstalling no longer restores favourites, history or downloads; heart your DJs again on a fresh install.

## What's new in 1.6.1

- **Android Auto rebuilt on Media3** — the car now draws the browse list and the player itself: play/pause, −30 s / +30 s on archive sets, Stop on live streams, favourite DJs, newest-first ordering, and a Live row inside each DJ folder.
- **Live streams lost their dead buttons** — no more seek or skip on something that cannot be seeked. The live queue is genuinely one item now.
- **Playback survives a swipe, then returns** — pulling the app out of Recents stops playback and casting, and the last archive set resumes at its position when you reconnect to the car.
- **Toolchain moved up** — Media3 1.11.1, Kotlin 2.2, cast-framework 22.3.1.

## What's new in 1.6.0

- **Android Auto gets real controls** — the app moved to Media3 1.11.1, whose button preferences Android Auto actually honours. The car player now shows −30 s / +30 s on archive sets alongside Stop, instead of the single button the old library allowed.
- **Kotlin 2.2 / cast-framework 22.3.1** — toolchain and Cast library brought level with the new Media3 release.

## What's new in 1.5.9

- **Resume in the car** — playback started in Android Auto now remembers its position, and when the car connects the app can pick up your last set exactly where you left off. Off by default: the app asks once, and the switch lives in Settings.
- **Car heart reflects favourites** — the heart in the car player now starts filled for a DJ you already follow.
- **Newest first, always** — the artist list is date-ordered from the first screen after connecting, not just after the dates have been fetched.

## What's new in 1.5.8

- **Swipe the app away and it actually closes.** Pulling the card out of the Recents screen now stops playback, removes the notification and ends any cast session, instead of leaving a silent background service running.
- **One menu instead of two.** The three-dot overflow in the top bar is gone; Settings and About live in the hamburger drawer only.

## What's new in 1.5.7

- **The release that goes to Google Play.** Same features as 1.5.6 — the rebuilt Android Auto player, the Stop button, car favourites, newest-first ordering and the live row inside a DJ's folder — verified in a real car before submission.

## What's new in 1.5.6

- **Android Auto, rebuilt** — the car now uses Android Auto's own media player instead of a list of menu rows: DJ artwork, a seekable progress bar, **±30 s** skip, previous/next, and a combined play/pause. Live streams show artwork and transport controls only — no scrubbing a live stream.
- **Stop in the car** — a Stop button that ends playback, including on live streams, and takes you back to the list.
- **Favorite DJs from the car** — the heart in the car player favourites the **DJ** (never a single set); they appear in the car's Favorites folder and in the phone's Favorite Artists.
- **Newest first** — artists in the car are ordered by most recently updated, and each DJ's sets newest first.
- **Live at the top of a DJ** — if a DJ is streaming right now, their live stream is the first entry inside their folder in the car, exactly like on the phone.
- **Smaller download** — release builds are now optimised and obfuscated with R8.

---

## What's new in 1.5.5

- Release builds now run R8 (code optimisation, resource shrinking, obfuscation) as required by Google Play; `mapping.txt` is archived per release for crash deobfuscation.

---

## What's new in 1.5.4

- **App-only volume** — a volume slider on the player that only affects STArchive (never the system volume); it's remembered between sessions.

---

## What's new in 1.5.3

- **Home-screen widget** — a mini-player for your launcher: shows the current track + artwork, with **Play/Pause** and **Skip** straight from the home screen (Skip auto-plays the next track; hidden on live) and tap-to-open the app. Stays in sync live with playback.
- **Shuffle** — on/off toggle on the player.
- **Live row on an artist page** — when a DJ is live, their newest (in-progress) recording is replaced by a **LIVE** card that plays their stream in one tap (High/Low quality). It's excluded from the queue and from "Continue", so playback never tries the unwritten file.
- **Up-Next queue** — pull up the queue from the player: reorder (↑/↓), remove, jump to a track, or Clear all.
- **Track count** — each artist page shows how many tracks are in the list.
- **Live tab** — your favourite DJs are pinned to the top (♥), and the tab is now list-only for a cleaner layout.

---

## What's new in 1.5.2

- **Browse (thumbnail grid)** — two artists per row for bigger, cleaner cards; the About-DJ "i" icon moved off the grid cards (still available in list view). Favorite heart stays on every card.

---

## What's new in 1.5.1

- **Cast button fixed** — now a proper Compose button that's visible on all devices, including tablets.
- **Tablet & landscape layout pass** — artist thumbnails are half the size in grid views (Browse, Live, Favorites); player artwork is smaller in landscape so the controls always fit on screen; a **Stop** button sits beside play/pause.
- **Grid ↔ list view** — Browse, Live Now, and Favorites now toggle between a dense thumbnail grid and a compact list.
- **Continue listening** — smaller cards, and long-press any card to **Remove** just that track or **Clear all**.
- **Rotation fix** — rotating the device no longer jumps back to a previously-played track; playback and resume point stay where you left them.
- **Playback stability** across the board.

---

## On a tablet

Captured on a Galaxy Tab S7 (1600 × 2560, Android 13), 1.6.9:

<div align="center">

<img src="docs/screenshots/tablet/tablet-01-profile-live.jpg" width="400" alt="DJ profile on a tablet while the DJ is live" />
<img src="docs/screenshots/tablet/tablet-02-profile.jpg" width="400" alt="DJ profile on a tablet at rest" />

<img src="docs/screenshots/tablet/tablet-03-grid.jpg" width="400" alt="Artist grid on a tablet: six adaptive columns, each with an (i) button" />
<img src="docs/screenshots/tablet/tablet-06-player.jpg" width="400" alt="Now playing on a tablet" />

</div>

All six were captured on a Galaxy Tab S7 (Android 13, 1600 × 2560) running 1.6.10, landscape.
The grid adapts to the window — six columns here, three in portrait, two on a phone — and every
tile carries the (i) profile button, so the DJ sheet above is one tap away from the grid as well
as from the list.

---

## Screenshots

<div align="center">

<img src="docs/screenshots/screenshot-01.jpg" width="220" alt="DJ profile while live: LIVE badge, viewers, sets, followers, latest set, bio and links" />
<img src="docs/screenshots/screenshot-02.jpg" width="220" alt="DJ profile at rest: sets, followers, latest set, bio and Twitch link" />
<img src="docs/screenshots/screenshot-03.jpg" width="220" alt="Browse: artist grid" />
<img src="docs/screenshots/screenshot-04.jpg" width="220" alt="Browse: artist list with Continue listening" />
<img src="docs/screenshots/screenshot-05.jpg" width="220" alt="Artist: live banner, continue, set list" />
<img src="docs/screenshots/screenshot-06.jpg" width="220" alt="Live now: who is streaming on Twitch" />
<img src="docs/screenshots/screenshot-07.jpg" width="220" alt="Search across artists and sets" />
<img src="docs/screenshots/screenshot-08.jpg" width="220" alt="Now playing with skip, sleep timer and Up next" />

</div>

---

## Download

Grab the latest Android app. The links below always point to the most recent build — no need to hunt for a version.

- **Latest debug APK:** [STArchivePlayer-debug.apk](https://github.com/Tarada42/starchive-player/releases/latest/download/STArchivePlayer-debug.apk) — a **test build**: debuggable and not obfuscated. Fine for trying the app out, not what you want on a phone you use every day; build the signed release APK from source for that (`gradlew.bat assembleRelease` with a `keystore.properties` present).
- **All releases / release notes:** [Releases](https://github.com/Tarada42/starchive-player/releases)

> Sideloading must be enabled on your device (Settings → Security → Install unknown apps). Allow the install from wherever you opened the file.

---

## Features

- **Browse & stream** every DJ's recorded sets (audio-only MP4) — grid or list view with date/name sorting
- **Live now** — see who's broadcasting right now and tune in instantly, with High (MP3) / Low (Ogg) quality choice where available
- **Favourites** for artists and individual sets
- **Resume playback** — picks up your last track + position, per DJ
- **Single Artist mode** — pin a DJ and focus the whole app on them
- **Offline downloads** — save sets (multi-select) and play with zero data
- **Cast** — stream live (MP3 & Ogg) and archive sets to Chromecast/Google Cast devices from the phone app; track switches follow the device, and stopping a cast resumes the last track locally
- **Search** with persistent recent searches
- **Hamburger drawer & overflow menu** — Settings and About (app version, Twitch/Discord/web links) from the phone app
- **Android Auto** — built on a Media3 `MediaLibraryService`, so the car draws its own media player: DJ artwork, a seekable progress bar, ±30 s skip, previous/next, a Stop button, and an artist-only favourite heart. Browse **Live now**, **Artists** (newest first) and **Favorites**; a DJ who is streaming today shows their live stream at the top of their folder.
- **Background playback** with notification + lock-screen controls

---

## Tech Stack

Kotlin · Jetpack Compose (Material 3) · Media3/ExoPlayer + `MediaLibraryService` · Google Cast · OkHttp · jsoup · Coil · Jetpack DataStore

- **Min SDK:** 26 · **Target SDK:** 36
- JDK 21 required to build

---

## Getting Started

```bash
git clone <this-repo-url>
./gradlew assembleDebug
```

Install on a connected device:

```bash
adb install -r app/build/outputs/apk/debug/STArchivePlayer-1.5.8-debug.apk
```

The APK is auto-named `STArchivePlayer-<version>-<buildType>.apk` (e.g. `STArchivePlayer-1.5.8-debug.apk`). To share a build with the public, attach it to a GitHub Release using the **stable filename** `STArchivePlayer-debug.apk` — the Download link above stays correct automatically.

---

## Android Auto: setup & testing

1. Build and install the app on a phone (see above).
2. Install the **Android Auto** app from the Play Store, or use the **Desktop Head Unit (DHU)** from the Android SDK's `extras/google/auto` package to test without a car. Note: DHU has no real audio sink — silence there is normal.
3. Enable developer settings in Android Auto (tap the version number ~10×) and turn on **Unknown sources** so a non-Published build is allowed to appear.
4. Connect the phone (USB, or the DHU via `adb forward`) and open Android Auto — STArchive appears in the **media** app list, with **Live now**, **Artists** (newest first) and **Favorites** folders. Playback uses Android Auto's native media player.

The car experience is built on a Media3 `MediaLibraryService` + `MediaSession`: Android Auto renders the browsing lists and the player itself from the session's metadata and capabilities, so the car UI stays consistent with the platform. The phone UI, casting and downloads are untouched by it.

---

## Design

The look is matched to the STArchive web app palette:

- Background `#0A0A0F`, surface `#11111C`, card `#1A1A24`
- Primary violet `#7C3AED`, secondary `#A855F7`, green `#22C55E`, red `#EF4444`
- 2-column grid of square artist cards with Twitch avatar / gradient placeholder, name, favourite toggle, and date/name sort
- Bottom navigation: Browse, Live now, Search, Offline, Favourites
- Hamburger drawer (top-left) and 3-dot overflow menu (top-right) both expose Settings and About

---

## Community

Android player for the music archive for members of Twitch team **Stellar Transmissions**.

- **Discord:** https://discord.gg/xg9yEAv
- **Web app:** https://webapp.streambox.space/

---

## License

Released under the [MIT License](LICENSE).

<div align="center">

**Built for the ST Archive community**

_Vibecoded using Birgitte The Bot, under direction of NickTheD_

</div>