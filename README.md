<p align="center">
  <img src="assets/icon.png" width="96" alt="Lumo" />
</p>

<h1 align="center">Lumo</h1>

<p align="center">A tiny, fast <b>Nokia Lumia</b> launcher for Android. A separate <b>Lumo AI</b> app lets AI agents use your phone for you.</p>

<p align="center">
  <img src="screenshots/start.png" width="19%" alt="Start" />
  <img src="screenshots/applist.png" width="19%" alt="App list" />
  <img src="screenshots/jumplist.png" width="19%" alt="Jump list" />
  <img src="screenshots/widgets.png" width="19%" alt="Widgets" />
  <img src="screenshots/settings.png" width="19%" alt="Settings" />
</p>

<p align="center">
  <img src="screenshots/ai-chat.png" width="19%" alt="AI chat" />
  <img src="screenshots/ai-action.png" width="19%" alt="An agent adding items to a Blinkit cart" />
  <img src="screenshots/ai-confirm.png" width="19%" alt="Lumo asking before the agent sends a message" />
  <img src="screenshots/ai-result.png" width="19%" alt="The agent's summary" />
</p>

## Install
Download the latest APK from [Releases](https://github.com/galawaydude/lumo/releases/latest):
- **`lumo-*.apk`** — the Lumia launcher.
- **`standalone-lumo-ai-*.apk`** — **Lumo AI**, a separate app for AI mode. It works with any launcher.

Will push to the Play Store once it's a bit more stable.

The installation process is a bit janked, ask some AI to help.

After that, Lumo updates itself: when a new version is out it tells you, and **settings → updates** downloads and installs it.

If Play Protect blocks the install, open the Play Store, tap your profile picture, then **Play Protect** → ⚙️, turn off **Scan apps with Play Protect**, install Lumo, then turn it back on.

## Features
- **Lumia Start screen:** small, medium and wide live tiles with drag-to-reorder, resize, unpin and 4- or 6-column layouts.
- **Built-in live tiles:** analog clock, calendar, screen time, notes (swipe the tile to write), reminders, now playing (wave visualizer, prev / play-pause / next), alarm, torch (with a brightness slider) and **detox** (breathing shield tile that blocks Shorts, Reels & distracting apps while keeping chats open).
- **App list and A–Z jump grid:** alphabetical app list with fuzzy search and quick letter jumps.
- **start+theme:** dark and light modes, 21 Metro accent colours, optional brand-coloured app tiles, rounded or square corners and the Selawik font.
- **Tiny:** about 28 MB RAM on Start (LineageOS's Trebuchet uses about 135 MB), a ~300 KB release APK, pure Android Views and Canvas. The only thing Lumo does online is check GitHub for its own updates.

## Lumo AI
A separate app, not part of the launcher. Nothing runs until you set it up. Lumo AI itself never talks to the model: the agents run in [Termux](https://f-droid.org/packages/com.termux/), and the model runs in the cloud on your own account.

- **Agents:** any command-line agent that runs in Termux can use the phone through Lumo AI's `lumo` command. Its setup screen installs agents and signs them in with your own account, no API key needed.
- **Phone control:** an accessibility service lets the agent read the screen, open apps and links, tap, type, scroll and swipe. Ask for something like "making lasagna tonight, add what I need to my Blinkit cart and send me the recipe on WhatsApp" and it works through the apps itself.
- **You see every step:** a glowing edge and a label like "tapping ADD" show what the agent is doing, and each step is logged in the chat. Runs keep going in the background, and you can stop one at any time.
- **Asks before anything risky:** sending, paying, buying, posting, deleting and calling need your OK in a Lumo AI popup. Once you allow something, Lumo AI doesn't ask again for the same thing in that task.

### Setup
1. Install Termux from F-Droid (the Play Store build can't run commands for other apps).
2. Install **Lumo AI**, open it and follow the setup screen: connect Termux, install and sign in to an agent, and turn on phone control.

## Build
```bash
./gradlew testLauncherDebugUnitTest testAiDebugUnitTest assembleLauncherRelease assembleAiRelease
```
