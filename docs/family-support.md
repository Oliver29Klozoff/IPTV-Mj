# Family Support (v8.39) and the Remote Control follow-up

## What shipped in v8.39: Guided Support

- **Get Help** (Settings → Devices → Family Support, or the Quick bar's Family Support button)
  makes a 9-digit code and a QR code. The code works for 10 minutes.
- **Help Someone**: the helper types the code (or scans the QR on a phone) and their name.
- The person being helped sees "Mike would like to help you fix MKTV. [Allow Help] [Decline]",
  plus a 4-digit check number that the helper also sees, so the two can compare on the phone.
- While help is on, every MKTV screen has a bar: "● Mike is helping you". On phones the bar has an
  End Support button. On a TV the bar never takes focus, so you end it on the Family Support screen.
- The helper sees a report: MKTV version, device, Android version, internet, each provider by
  position ("Main provider", "Extra provider 1") and whether it answers, when channels were last
  updated, guide status, the last guide refresh, what the player is doing (no titles), playback
  problems in 24 h, and free storage.
- The helper can **ask** for eight things: refresh the guide, retry playback, reconnect the stream,
  refresh channels, run a connection test, and open Guide Health, provider settings or playback
  settings. The helper can also send a short message. Each request appears on the person's screen
  with Yes / No and runs only after Yes. Only one request can wait at a time.
- Either side can end the session. It ends by itself after 60 minutes, or when the app closes.

## Security design

| Concern | How it's handled |
|---|---|
| Finding a session | The document id is SHA-256 of the code. Sessions can't be listed (`allow list: false`, and no collection-group rule). |
| Guessing a code | 10⁹ codes. A code is only valid for 10 minutes and can be **claimed once**. Claiming still needs the person to tap Allow, and the check number exposes a stranger. Firestore rules can't rate-limit reads, so mass guessing costs the attacker reads but grants nothing without approval. |
| Replay | Codes are claimed once: the rule allows open→asked a single time. Messages carry a per-direction sequence number bound into the GCM additional data; repeats and older numbers are dropped. Every session uses new keys. |
| Encryption | Each side makes a one-time P-256 key pair. ECDH plus HKDF, salted with the code, gives separate keys per direction (AES-256-GCM). The helper's name is sealed too. Firestore only stores hashes, public keys and ciphertext. |
| Who can read or write | Members are named by `sha256(uid)`, never the raw uid. A raw uid would open `users/{uid}`, which any signed-in client can get. Only the two members can read, list or delete messages. Each side can only send as itself ('r' or 'h'). Messages can't be changed. Only the owner can allow help, and only from the "asked" state. Either member can end it. |
| Lifetime | The rules cap the code at 15 min, the wait for an answer at 8 min and a live session at 66 min. The app uses 10, 4 and 60; the extra allows for clock error. No messages are accepted after a session ends or runs out. Anyone may delete an expired session. |
| What's shared | Only the fields in `SupportReport`. Every text goes through `SupportText.clean`, which strips URLs, host names, IPs, e-mail addresses, key=value secrets and long tokens. Provider nicknames are never sent, because a nickname can be the login or the server name. No channel or programme names are sent. |
| What a helper can do | Only the eight `SupportAction`s. None deletes, resets, logs out or changes logins. Each needs a yes on the device. Nothing captures the screen or touches other apps. The LAN remote-control server isn't involved or exposed. |
| Costs | Firestore on the existing project. No new services, and no billing changes. |

The rules are in `firestore.rules` (Family Support section). Tests: 55 in
`firestore-tests/rules.test.js` and 25 unit tests in `app/src/test/java/com/iptvapp/support`.

**Deploying the rules is a separate step that needs the owner's OK.** Until they are deployed,
Get Help fails with "Something went wrong with the connection."

## Remote Control: evaluated, proposed as a follow-up release

The request: the helper sees MKTV's screen and navigates it live, changes channels, adjusts
playback, without approving each step.

### Why it's not in v8.39

1. **Seeing the screen means capturing it.** That needs MediaProjection, and Android shows its own
   consent dialog every session.
   - **Phone:** works on Android 5+. Android 14+ asks again for each capture, and video in a
     secure surface shows black.
   - **NVIDIA Shield (Android TV 11):** the API exists, but the consent dialog needs a remote, and
     Shield builds differ.
   - **Fire TV (Fire OS 7, API 28, and the Fire OS 6 / API 25 sticks):** Amazon limits or removes
     the consent UI on many models. Not reliable.

   The v8.39 brief also said "do not capture the device screen".
2. **Moving pictures across networks needs a relay.** Firestore isn't built for video frames:
   writes are billed and limited to about one per second per document. Real screen sharing would
   need WebRTC with a TURN relay, which is a new, possibly paid service and needs owner approval.

### Proposed design (no screen capture, no new service)

- **"Allow Help and Remote Control"**: a second button on the Allow question, so the person chooses
  the mode. Nothing changes the mode later except a new question on the device.
- **What the helper sees:** a live description of MKTV's screen, not pixels. It shows the screen
  name, the focused item's label, the visible rows of a list, what's playing (only if the person
  opts in), and the playback settings. Each MKTV screen provides it through a small interface, as
  `SupportPlayer.Control` does today. It works the same on phone, Shield and Fire TV.
- **What the helper can do:** a D-pad, OK, Back, Home, channel up/down and number keys, sent as
  locked messages. They are applied with the code path the phone remote already uses
  (`RemoteControlHooks.pressKey`), so they only reach MKTV's own screens. When MKTV isn't in front,
  nothing happens.
- **Protected screens and actions:** keys are refused while any of these is in front:
  - provider login or edit
  - password fields
  - Log out, delete provider, clear favorites, restore backup, reset
  - Settings → Providers' edit rows

  These views get a `supportSensitive` tag. Activating one asks the person on the device.
- **Indicators:** a stronger bar ("Mike is controlling MKTV") with End Support. On TV, a long press
  of BACK ends it.
- **Rules:** a mode field set only by the owner, and a higher message limit for key events. The
  same membership and expiry rules apply.
- Expected size: 2–3 days, plus testing on all three devices. Suggested as v8.40 after v8.39 has
  been tested on devices.
