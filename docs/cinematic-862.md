# Cinematic interface (v8.62)

Personalize MKTV > Look & Feel > Interface: **Classic** (default) or **Cinematic**. One setting,
`interface_mode` (InterfaceMode), kept with the profile (ProfileSwitcher), in backups and in Easy Transfer.

## How a screen becomes Cinematic

- `MktvActivity.attachBaseContext` builds the screen with the made-up country code `mcc862`
  (AccessibilityContextWrapper). Android then prefers `res/*-mcc862` folders: colours, drawables,
  fonts, sizes and a few layouts. **Classic's resources are never changed**; a screen with no Cinematic
  version of something uses Classic's.
- A switch rebuilds open screens when they next show (`PreferencesManager.screenSignature`), the way a new
  text size does. Screens that are playing wait until they are opened again.
- `CineSkin`: Classic's spaced capitals shown as ordinary words (display only, the text is the same).
- Focus: Cinematic drawables have no outline. `AccessibilityEngine` draws one ring in the profile's
  accent around whatever has the remote. Views that draw their own are tagged `cine_own_focus`.
- Graphite and mint are used only when the profile never chose a theme or accent.
- New layouts under `layout-mcc862` must keep every id Classic's version has; ids only Cinematic has are
  nullable in the binding.

## TV Home and sections

`CineBar` (the bar), `CineHome` + `CineRows` (Home), `CineSections` (Live TV and the lists), `CineBrowse`
(Movies, Series). They are laid over TvHomeActivity's own views, so every button does what it does in
Classic. Home's rows come from SmartHome, so hidden rows, Smart Rows and Kids limits apply. Home has no
player (as Classic's "Off"). Phones keep their live picture and list `CineRows` in the Home tab.

## The guide over a channel

`EpgTimelineOverActivity` is see-through. The screen playing (PlayerActivity, or TV Home in a section)
stays started under it and moves its own picture into the space the guide leaves
(`GuidePreview.Host.placePreview`). Same player, same connection, nothing handed over.

## Pictures

The lists only have posters. A wide picture is asked for once per title, after the remote rests on it
(`CineArt`), and kept while MKTV runs. A guide program is matched by exact name in the library; else the
channel's logo; else a plain tint.

## Checking it

`CINE_SHOTS=1 ./gradlew :app:testDebugUnitTest --tests '*ui.cinematic*'` opens the real screens on made-up data in
both interfaces and saves pictures to app/build/cine-shots.

Run once on an emulator (Android TV, Android 7.1, made-up provider with real video, 2026-12-22): switching
from Personalize MKTV, Home, Live TV, the guide over a section and over the full-screen player, Movies,
a movie page, playing, and Resume afterwards. No crashes. The provider's log showed the channel's segments
in order through every guide visit, so nothing was tuned again and nothing opened a second stream.
What it showed (a lost ring after switching, a second ring under the guide, "Watch live" missing, the
remote left on the picture after picking a category, clipped signs in the Movies tools) is fixed and
covered in CineNavigationTest, except the signs, which were checked by picture.

Not run on real devices yet: Shield, Fire TV Stick, phone, car box.
