# Settings simplification and cleanup, v8.59

This release (handoff #13) reorganizes Settings into eight destinations.

**What stays the same:** every view id except one, every preference key and every saved value. Settings writes nothing just because it is opened.

**Removed controls:** none. The Extra buffering switch is replaced by an Auto / On / Off choice that reads the old saved value.

Paths:
- Layout: `app/src/main/res/layout/activity_settings.xml`.
- Code: `ui/settings/SettingsActivity.kt`, `SettingsSearch.kt`, `SettingsSupport.kt`, `data/local/ExtraBuffering.kt`.
- Tests: `app/src/test/java/com/iptvapp/settings/`.

## Destinations

| # | Tab | Panel id | Notes |
|---|---|---|---|
| 0 | Personalization (was Personalize) | sectionPersonalize | Unchanged contents; Easy Mode and High-Visibility Mode now each say how they differ. |
| 1 | Playback & Performance (was Playback & Audio) | sectionPlayback | New Performance group first. |
| 2 | Channels & Guide (was Providers & Guide) | sectionProviders | New "Duplicate channels & backup streams" group. |
| – | Recordings | (own screen) | Unchanged. |
| 3 | Devices & Family (was Devices & Sync) | sectionDevices | "Move & sync between devices" is the single entry point. |
| 4 | Backup & Updates | sectionBackup | Diagnostics moved out. |
| 5 | Help & Diagnostics (new) | sectionHelpDiag | |
| 6 | Advanced (new) | sectionAdvanced | |

Panel indexes 0–4 are unchanged, so `EXTRA_OPEN_PANEL` callers (Family Support opens 1 and 2) still land on the same pages. The tab row still scrolls sideways on a narrow screen, and a sideways swipe moves between tabs. The two new tabs sit at the end of the row.

## Inventory

Each control is listed with the panel it was in before, the panel it is in now, what happened to it and why. Ids are the layout ids used by code and search.

**Personalization (0).** These controls are kept where they were:
- Personalize MKTV card (studio and its four jump buttons)
- Switch profile
- Easy Mode (helper text clarified)
- Channels & tabs filters (USA, English, Movie Channel preferences, Show Movies/Series/Watching/Providers)
- Customize sidebar (TV only, as before)
- Auto-clear Continue Watching
- Interactive Screensaver and Start screensaver
- Appearance (theme, accent)
- Force TV Mode
- Accessibility: High-Visibility (text clarified), text size, banner time, high-contrast focus
- Channel numbers (numbering, tune by number, auto-number favorites)
- Multi-view
- Quick actions: TV Home integration and Feature tour

**Playback & Performance (1).** These rows are all kept on this tab.

| Control | Before | Now | Action | Reason |
|---|---|---|---|---|
| Channel tuning engine `rowTuningEngine` | 1 (Network group, near the end) | 1, Performance (first) | moved | The issue groups Extra Buffering with the Tuning Engine. |
| Extra buffering `switchExtraBuffering` | 1 | 1, Performance, `rowExtraBuffering` / `rgExtraBuffering` | **replaced** by Auto / On / Off | Explicit Off must survive stalls. The switch id has no other user (searched: player, backups, setup and tests use the preference, not the view). |
| Data saver | 1 | 1, Performance | moved | Performance setting. |
| Autoplay next episode, Audio & subtitles disclosure | 1, Playback | same | kept | |
| Timeshift, Picture, Sports mode, Match frame rate, Seek preview pictures, Score overlay, Favorite teams, Game alerts, Live scores | 1, Network | 1, "Live TV, picture & sports" (the same group, renamed) | kept | These were never network settings. |
| Picture-in-picture, Live preview | 1 | same | kept | PiP is hidden on TVs and large screens and below Android 8, where the player never enters it. |
| Movie auto-preview, Monthly data cap, New episode notifications | 1 | same | kept | |

**Channels & Guide (2).**

| Control | Before | Now | Action | Reason |
|---|---|---|---|---|
| Providers, Share login, Guide (EPG) group, Catalog, Hidden channels | 2 | same | kept | |
| Combine duplicate channels | 1 | 2, Duplicate channels & backup streams | moved | Brought together with Smart Channels. |
| Smart Channels, Preferred source, Manage Smart Channels | 1 | 2, same group | moved | Same. A note shows while Combine is off, and the dependent rows dim. No value changes; choosing Smart Channels still turns Combine on, as before. |
| Switch to a backup stream on freeze `switchAutoBackupStream` | 1 | 2, same group, as "Freeze recovery: switch to a backup copy" | moved and relabelled | One backup-policy area. The label says it applies to any live channel. Both saved halves (reliable copy, backup feed) are untouched. |
| Automatic backup `rowSmartBackup` | 1 | 2, same group, as "Verified-group backup" | moved and relabelled | Distinguished from freeze recovery. Pinned sources still wait for permission. |

A note in the group says these switch the stream being watched, and are not recording or settings backups.

**Devices & Family (3).**

| Control | Before | Now | Action | Reason |
|---|---|---|---|---|
| Fix My MKTV | 3, Family Support | 5, Get help | moved | Self-help belongs with diagnostics. |
| Get help or help someone (Family Support) | 3 | same | kept | |
| "Which one do I need?" `rowDeviceTransferGuide` | – | 3, first row of "Move & sync between devices" | **new** | Single entry point. It explains Easy Transfer, Wi-Fi sync and cloud sync and which way each goes, then opens the chosen one (its own confirmations unchanged). |
| Paired MKTV devices, Easy Transfer, car box pairing, cloud sync, Push/Pull, pairing code, saved codes, watch party | 3 | same group (renamed from "Cross-device sync") | kept | |
| Sync with TV (Wi-Fi) `btnSyncTvSettings` | 4, Backup & restore | 3, `rowSyncTv` with an explanation | moved | It is a device-to-device sync, not a file backup. |
| Receive a cast | 4, Diagnostics | 3 | moved | Device feature, not a diagnostic. |
| Trakt | 3 | same | kept | |

**Backup & Updates (4).**
- Back up / Restore, Auto backup, Manage backups, Clear favorite channels, Check for updates and What's new are kept where they were.
- Silent self-update moved to Advanced (6).
- The Diagnostics group moved to Help & Diagnostics (5), and the empty group was removed.

**Help & Diagnostics (5), new.** These controls moved here from Backup & Updates:
- Provider health report and Provider health weather map, together in one "Provider health" group with an explanation.
- Crash reporting, anonymous stream health sharing, Send debug report, Watch stats and Data usage.

Two more joined them from other tabs:
- Fix My MKTV, from Devices & Family (3).
- Provider speed test, from Playback (1).

**Advanced (6), new.** These controls moved here:

| Control | Moved from |
|---|---|
| Stream format (TS/M3U8) | Playback (1) |
| Video player (built-in, VLC, MX Player, Ask) | Playback (1) |
| DNS over HTTPS with its provider choice | Playback (1) |
| Tunneled playback | Playback (1) |
| Dolby Vision fallback | Playback (1) |
| Audio passthrough fallback | Playback (1) |
| Pictures on one-stream accounts (experimental), with its report line | Playback (1) |
| LAN export | Backup & Updates (4), Diagnostics |
| Silent self-update | Backup & Updates (4) |

Silent self-update is hidden below Android 12, where UpdateChecker never installs silently.

**Quick bar** (Refresh EPG, Check update, Family Support, Log out): unchanged.

## Uncertain cases (kept, reported)

| Control | Why it was kept |
|---|---|
| Receive a cast | Still wired (`showReceiveCastDialog`) and its usage could not be measured. Kept, moved to Devices. |
| Join watch party | Still wired. Kept. |
| Force TV Mode | Needed for car boxes. Kept in Personalization. |
| Sync with TV (Wi-Fi) vs Easy Transfer | They overlap (both send settings to a TV), but differ in what they carry: Sync pushes favorites and settings and can pull favorites, while Easy Transfer copies a chosen setup once with a preview and undo. Both kept; the new guide explains the difference. |
| Customize sidebar | TV only, so hidden on phones, as before. Search hides it there too. |

## Search

- Every entry is one destination. Older names are kept as aliases: all 117 v8.58 search terms still find something (tested).
- Results show each place once, with the tab it is on ("DNS over HTTPS · Advanced").
- Results skip controls hidden on this device, using the same visibility the tabs use. This covers TV-only rows on a phone, car box pairing on a TV, silent self-update below Android 12, and PiP on a TV.
- A jump opens the tab, expands a closed disclosure row, scrolls to the control, focuses it with a remote and highlights it.

## Extra buffering: Auto / On / Off

| Saved before | Reads as |
|---|---|
| nothing (default) | On, as before |
| true | On |
| false | Off |

- The new key `extra_buffering_mode` wins when present. The old boolean is still written to match: Off is false, and On or Auto is true. That way older MKTV, older backup readers and setup files read a sensible value.
- On and Off are never written by anything but the person.
- Before v8.59, `PlayerActivity.noteStallEvent` wrote the boolean back to on after three stalls in two minutes. Now Auto uses the bigger buffer for the rest of the session only (in memory), and On and Off ignore stalls.
- The boost applies to the next player build; a playing stream is never restarted for it.
- Backups write both the mode and the boolean. Restore takes the mode, else the boolean, else leaves the setting alone.
- A setup from MKTV before v8.59 carries only the boolean, which then decides.
- Adaptive Performance (v8.58) and the tuning profiles are unchanged.

## Also fixed

Opening Settings wrote `seek_preview_pictures` (its switch had no loading guard). The test "openingSettingsChangesNoSetting" found it. Settings now writes nothing until something is changed.

## Updated references

- **Tips and messages** that named the old tabs now use the new names: Sports, the hidden-channel toasts, Customize Home, the channel load error, the accent tip, Easy Transfer and Family Support.
- **Feature Tour cards** now name the tab each feature lives on.
- **Each tab's "What do these do?" help** was rewritten for the new layout.
