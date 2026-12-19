# Interactive Screensaver (v8.42)

An in-app screensaver. It never replaces Android's own screensaver (Daydream) and never changes
system settings.

## Where things live

- `screensaver/ScreensaverSettings.kt`: every setting, saved as one JSON string in DataStore
  (`interactive_screensaver`, read through `PreferencesManager`). Unknown or out-of-range values are
  clamped when read.
- `screensaver/IdleRules.kt`: pure rules. `IdleRules` decides when it may start, and `DisplayCare`
  handles burn-in drift, dimming, night mode and the 1-hour keep-awake limit.
- `screensaver/ScreensaverGate.kt`: hooked into `MktvActivity` (input, focus, resume and pause). One
  delayed check, no polling loop.
- `screensaver/ScreensaverLoader.kt`: builds a snapshot from the Room database, sports and scores,
  and weather. Each part fails on its own, and a part with no data is hidden or described honestly.
  The provider description call runs at most once every 40 s.
- `screensaver/ScreensaverWeather.kt`: Open-Meteo (free, no key). It uses only the town the user
  typed and is cached for 30 min. Weather older than 3 h is not shown.
- `screensaver/ScreensaverPhotos.kt`: photos picked with the system photo picker are copied to
  `filesDir/screensaver_photos` (at most 40, longest side 1920 px). They are never uploaded, and
  `allowBackup` is false.
- `ui/screensaver/ScreensaverActivity.kt`: the five modes, interactive controls and actions.
- `ui/screensaver/ScreensaverSettingsActivity.kt`: Settings → Interactive Screensaver.

## It never starts automatically when

- It's turned off (the default).
- MKTV isn't in front.
- The screen says no:
  - Player, Multi-View, Mosaic, login, Family Support, Handoff, cast scan and splash implement
    `ScreensaverGate.Never`.
  - TV Home implements `Guard` and refuses while its mini player is playing.
- Any audio is playing (`AudioManager.isMusicActive`).
- Family Support or Remote Control is busy.
- A dialog or menu has focus (the window has lost focus).
- The device is in car mode (`UI_MODE_TYPE_CAR`). In car mode, Watch/Record also ask "only while
  parked" when started by hand.

## While it shows

- It doesn't open streams: Live TV shows guide data and logos only.
- Recordings run in their own service and aren't touched.
- It keeps the screen awake for at most 1 hour. After that Android's own sleep timer applies.
- Images go through Glide in RGB_565. All loops stop in `onStop` and memory is released on trim.
- BACK closes it and returns to the screen underneath, which was never finished.

## Tests

`app/src/test/java/com/iptvapp/screensaver/`:

- Rules and settings.
- Content picking.
- Robolectric gate and activity tests.
- Screenshots, rendered only when `SCREENSAVER_SHOTS=1` is set; they go to
  `app/build/screensaver-shots`.
