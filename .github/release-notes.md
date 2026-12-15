A tiny Windows Phone style launcher for Android — now also available as a standalone **Lumo AI** app if you just want AI Mode without changing your launcher.

### New in this version
- **3x–5x faster AI Mode:** replaced slow `am broadcast` + file-polling IPC with a local `127.0.0.1` HTTP bridge (~900ms → ~6ms per command + instant streaming replies).
- **Multi-step action batching (`lumo do`) & `lumo tap-text`:** agents can now chain open, search, type, and enter in a single turn with tighter screen-settle timing.
- **Auto-syncing Termux scripts:** existing AI Mode setups upgrade automatically on your next message.

### Which APK to download
- **`lumo-*.apk`** — Full Lumo launcher (Start screen, live tiles, app list, widgets, and built-in AI Mode).
- **`standalone-lumo-ai-*.apk`** — Standalone Lumo AI app only (works with your existing launcher, no launcher permissions).

### Install
1. Download `lumo-*.apk` or `standalone-lumo-ai-*.apk` below and open it. Your phone may ask you to allow installs from your browser or file manager.
2. Open the app and follow the short setup flow.

### What's inside
- Start screen with live tiles you can move, resize and unpin.
- App list with A to Z jump and search.
- Widgets: clock, calendar, notes, reminders, screen time, now playing, alarm, torch and detox.
- Dark and light themes, 21 accent colours and rounded corners.
- Optional AI mode: command-line agents running in Termux can read the screen, tap, type and scroll for you. Set it up from settings.

Needs Android 8.0 or newer. Lumo only goes online to check GitHub for its own updates, and updates itself from settings.
