# Cinematic on a phone (v8.64)

Handoff #19. v8.62 (docs/cinematic-862.md) gave the phone Cinematic's colors and a hero in Classic's frame. This
gives it a frame and layouts of its own. Same switch, same profile setting; Classic, TVs, tablets and car boxes are
not touched.

## What a phone is

`CinePhone.isPhone`: not a large screen (`isLargeScreenDevice`), not switched to car box pairing, and a screen that is
tall by nature (real size and rotation). A car box runs the phone's screens on a screen that is wide by nature, so it
keeps v8.62's layouts. `MktvActivity` then builds the screen with a made-up network code too (`mnc862`), and Android
prefers `res/…-mcc862-mnc862`. Nothing else can pick those folders.

## The frame

- `layout-mcc862-mnc862[-land]/activity_home.xml`: every id Classic's home has. Controls that moved (menu, search box,
  tabs) are in `cineHidden` and still do the work, so HomeActivity's logic is the same. The two files are twins.
- `CinePhoneHome`: the bar (`CineNavBar`), titles, Live TV's stage, the small player, More, Back, and where the viewer
  is (kept in the ViewModel, so turning the phone changes nothing). `isLandscapeMode()` is false here: those columns are
  the car box's.
- `CinePhoneLibrary`: Movies and Series as rows and walls of posters, from the same lists as Classic's tabs.
- `CinePhoneMore`, `CineSheet` (category list), `CineChannelRow` and `CineListRows` (rows the lists have already filled,
  shown the Cinematic way), `CinePlayerTop` (the player's top row when upright).
- `CinePhoneSkin`: screens with no phone layout, or drawn in code: type, panels, accent, title with an arrow back.

## What plays

There is one mini player, HomeActivity's. `miniWanted` is true only once the viewer started a channel (or MKTV is set to
open on Live TV). Until then the last channel is only shown. The picture is moved between the stage, the small player
and the guide's corner with `PlayerView.switchTargetView`; nothing is tuned again. Channels picked outside Live TV open
full screen. If something else was watched full screen meanwhile, the old channel stays off (`PlayerActivity.opened`).

## Adding a screen

1. Give it a layout in `layout-mcc862-mnc862` with every id the base layout has, or let `CinePhoneSkin` do it.
2. Buttons in these layouts are MaterialButtons: use `app:icon`, not `drawableStart`.
3. Add it to `PhoneTour.SCREENS` and look at the pictures.

## Checking it

`CINE_SHOTS=1 CINE_ONLY="home|guide" CINE_SIZE=phone,side,small,large-text CINE_MODE=cinematic,classic ./gradlew :app:testDebugUnitTest --rerun --tests '*PhoneScreenshots'`
opens the real screens on made-up data and writes pictures to app/build/cine-shots. Run `small` on its own: after a
sideways size in the same run Android's test display keeps the sideways layout. `CinePhoneTest` covers what plays, the
bar, Back, turning, Kids and Easy Mode.
