# Family Support (v8.39) and the Remote Control follow-up

## What shipped in v8.39: Guided Support

- **Get Help** (Settings → Devices → Family Support, or the Quick bar's Family Support button)
  makes a 9-digit code and a QR code. The code works for 10 minutes.
- **Help Someone**: the helper types the code (or scans the QR on a phone). Since v8.41 there's no name box: every helper shows as "MKTV rep".
- The person being helped sees "MKTV rep would like to help you fix MKTV. [Allow Help] [Decline]",
  plus a 4-digit check number that the helper also sees, so the two can compare on the phone.
- While help is on, every MKTV screen has a bar: "● MKTV rep is helping you". On phones the bar has an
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

## Remote Control (v8.40)

The person chooses **Allow Help and Remote Control** on the Allow question, or turns it on later.
They can also say yes when the helper uses **Ask for remote control**, or press **Let them control
MKTV** on the Family Support screen. Either side can turn it off, and only the person can turn it
on. The helper's "on" message is ignored.

- **What the helper sees:** MKTV's front screen as text, not pixels. That's the screen name and the
  items that can be selected, in reading order, with the focused one marked. It updates when the
  screen changes, checked every 0.7 s. Labels go through `SupportText.clean`, and each configured
  provider's login name, password, server address and host are replaced with "[hidden]"
  (`XtreamRepository.privateWords`). Text in fields is never read out.
- **What the helper can do:** press D-pad, OK, Back, Menu/Guide, Channel +/−, Play/Pause and
  0–9. On phones they can also select an item from the list. Keys go to the MKTV screen in front
  (`Activity.dispatchKeyEvent`), never to a dialog or another app, at most 8 a second.
- **Blocked or asked first:**
  - No keys or screen text on the login screen, the Family Support screen, any screen showing a
    password field, or while a pop-up is open. Pop-ups include our own questions and every
    confirmation dialog, so the person always answers those with their own remote.
  - Typing is refused.
  - Back can't close MKTV's last screen.
  - Selecting anything labelled or named like log out, delete, remove, clear, reset, restore,
    forget, login or password shows the person "MKTV rep wants to select 'Log out'. Yes / No".
- **Indicators and stopping:** the bar says "MKTV rep is controlling MKTV". On a TV, holding BACK
  ends help at once on screens that pass keys up to the base screen. The Family Support screen
  always has Turn off remote control and End Support.
- **Why no screen pictures:** MediaProjection needs the system's consent dialog every session,
  isn't reliable on Fire TV and varies on Shield. Sending frames across networks would need a relay
  service such as WebRTC/TURN, which is new and possibly paid. The text view works the same on
  phone, Shield and Fire TV.
- **Rules:** unchanged. Keys and screens are ordinary locked messages, and the person's device
  enforces the mode. A busy session writes about one message a second, well within the free
  Firestore quota.

## v8.43: a picture of the screen in Remote Control

- While Remote Control is on, the person's MKTV takes a picture of its own window (PixelCopy on
  Android 8+, the views drawing themselves on 7.1) at most once a second. It's at most 720 px on the
  long side, sent only when it looks different or after a press. Locked screens (login, password,
  Family Support, a dialog, words to hide not loaded) send none.
- Covered on the picture: every EditText, any TextView whose text or hint has a private word or
  something SupportText.clean would remove (addresses, e-mails, keys, logins), and views tagged
  `support_private`. Video surfaces (SurfaceView, TextureView) are covered too. Dialogs are separate windows and never captured.
- Stored at support_sessions/{sid}/p/r: one document, written over by the owner only while live,
  AES-GCM under the r>h key with AAD binding the session, picture number and send time (bytes
  `c` ≤ 300,000). Members read it, nobody lists it, and the owner deletes it when help ends.
- Each screen item carries its box on the picture (ten-thousandths). A tap on the picture becomes
  the usual Tap(screenId, index), so every Remote Control check still applies. A picture older
  than the text screen selects nothing ("Their screen is changing").

## Trusted helpers (v8.47)

No server and no paid Firebase features: everything runs on Firestore (Spark plan).

- **Saving.** During a session the helper can send "Save as trusted device". It always asks the
  person, even with Remote Control on. On yes, the person's MKTV makes a 32-byte secret and sends
  it over the session's locked messages (`SupportMessage.Pair`, accepted only from the person).
  Both devices keep it in private preferences (`support_trusted`); the person's list shows
  "MKTV rep", and the helper's list shows the person's device model.
- **Calling.** "Get help from MKTV rep" starts an ordinary session and leaves its code, AES-GCM
  locked, at `support_rings/{inbox}/r/{id}`. Both the inbox name and the key come from the secret
  through HKDF (`TrustedHelp`). A call expires with its code (10 minutes). The person still taps
  Allow Help every time.
- **Hearing calls (helper's phone).** It hears a call within seconds while MKTV is open. The
  optional foreground service (type remoteMessaging, "Instant alerts when MKTV is closed" in Family
  Support) hears it when MKTV is closed. Since v8.50 it is **off by default**, because Android
  requires its "Listening for help requests" notification the whole time it runs. The v8.47 setting
  (key `listen`, default on) is no longer read, so an upgraded phone stops the listener. A sticky
  restart after the update stops before any notification is shown. A WorkManager check about every 15 minutes is the backstop. It can come after the 10-minute
  code has run out, so a call found that late shows as "Missed help request" instead. Calls stay in
  the mailbox until this device may show notifications. A newer call from the same device
  replaces an older one, because a device has only one session at a time. Each call
  becomes a "<device> needs help" notification; tapping it joins with the code. Calls are
  deleted once read.
- **Removing.** Remove a saved device from either list in Family Support. The other side's entry
  then does nothing, because its calls go to a mailbox nobody reads.

## Quiet by default and no push (v8.50)

- **Why there's no instant push.** Firebase Cloud Messaging is free to receive, but a message has
  to be sent by a trusted server holding the project's credentials. On Firebase that means Cloud
  Functions, which need the paid Blaze plan. MKTV stays on the free Spark plan, and a sender key
  can't be put in the app, so there's no push.
- **What happens instead.** While MKTV is open on the helper's phone, a request shows within
  seconds. When it's closed, the quiet WorkManager check runs about every 15 minutes (Android
  can delay it longer, for example in Doze), so a request can arrive after its 10-minute code ended. It then
  shows as "Missed help request from <device>", and tapping it opens that device in Device Center,
  where Request Support Session asks the person to connect again. The person's "Get help" screen
  says the request may take 15 minutes or more and to phone the helper with the code if needed.
- **Limits.** Without Google services, if MKTV is force-stopped, or with notifications turned off,
  nothing can show until MKTV is opened. Instant alerts (the opt-in listener) remain for helpers
  who want them, with Android's required notification.

## Fix My MKTV (v8.50)

In Settings → Devices and on the Family Support home screen. It works with touch and the D-pad.

- **One check.** It uses the same report Family Support sends (`AndroidSupportExecutor`): the
  internet, a reachability check of each TV service (only when Check is pressed), channels, the
  guide's end time and last refresh, the player on screen (`SupportPlayer`), playback stalls in
  the last 24 hours (`ProviderHealth`), free space (the smaller of app storage and the shared
  Movies storage), and EPG Health's safe matches (a local scan). A service that couldn't be checked
  shows "Couldn't check", never "Not working". Without internet, nothing is blamed on the service.
- **Safe repairs.** Reconnect the channel on screen (only when it has failed; paused or finished
  video is left alone), download the channel list, download the guide (the existing unique
  `EpgRefreshWorker`), and apply EPG Health's exact matches (undo in Guide Health). One repair runs
  at a time. Each is judged on a fresh check afterwards: Fixed, Didn't fix it, Still working (a
  guide download that continues by itself) or Couldn't tell. Failed downloads keep the old data.
- **Still not working?** Plain next steps (router, TV service, another channel, space, restart),
  then "Get help from MKTV rep".
- **Automatic fixes** (off until turned on). A while after MKTV opens, then hourly while it stays open, it
  checks without asking the TV service anything. If the guide or channel list is clearly broken,
  it downloads that one again. It never runs while recording, offline, or while the service is
  known to be failing, and never touches playback. A repair rests 6 hours after a try, doubling
  after each one that didn't help, up to 48 hours. The last ten are listed on the screen and kept
  on the device only.
- **Not covered.** A player behind the Fix My MKTV screen is stopped (MKTV releases it), so
  Reconnect only applies to a player still on screen (picture-in-picture, or run by MKTV rep in a
  Family Support session). The player already reconnects by itself when a channel stops.

## Device Center (v8.48)

Family Support → **Device Center** (shown once this phone has saved a trusted device; Settings
search finds it too). Built on trusted helpers, with no new pairing system, server or Firestore rules.

### What it shows
- Summary tiles: total devices, healthy, needs attention, updates available, help requests.
- A card or list row for each device with: nickname, type and model, MKTV version and update
  status, the report's age, health level (green, amber, red or grey, each shown with a word as
  well as a colour), "asked for help", and "in a support session".
- Details: Android version, internet, provider (judged only from playback on the device), guide
  refresh and end time, channel list, playback stalls and retries, free storage, and any waiting
  help request. This is the same sanitized `SupportReport` Family Support already shows.
- Organizing: rename, household group, favorite, search, sorting (name, health, version, last
  report), filters (needs attention, favorites, a group), remove. These labels stay on the helper's
  phone and are never sent.

### Honest status
- A report is judged at the time it was sent, so a sleeping TV doesn't get "worse".
- Grey means one of: no report, sharing off, or a report more than 3 days old. A grey card shows
  its age ("Offline or asleep: last report 5 days ago") and never alerts.
- Every report shows its age. Details say "This is what the device saw then."

### Health sharing (the person's device)
- It is **off** for each trusted helper until the person turns on "Share device health with MKTV
  rep" in Family Support. Trusting a helper does not turn it on.
- The summary is built by `AndroidSupportExecutor.healthReport()`, which runs **no provider
  test**: providers are judged only from feed scores that playback already recorded.
- When it's sent: as soon as sharing is turned on. After that, when something significant
  changes (at most every 30 minutes): a problem appears, clears or changes level, the version
  changes, or a number crosses a coarse step (stalls or retries 10/20/40/80, whole GB free under
  4 GB, channels, internet, provider). Otherwise every 12 hours. Small changes wait, so the
  summary can be up to 12 hours behind on details; the card always shows its age. While MKTV is
  open the device checks every 30 minutes (locally; it sends only if something significant
  changed), and at every start. A WorkManager job runs every 12 hours while sharing is on. After
  a failure it backs off (30 minutes, doubling up to a day). A full Firestore quota backs it off an
  hour.
- Only the latest summary is kept: `mailboxes/{box}/items/{id}`, with a fixed id per pairing.
  Updating means deleting the old summary and adding the new one, because the rules don't allow
  changing an item. Items expire after 8 days at most.
- Turning sharing off replaces the summary with a bare "sharing off" note. Removing the helper
  deletes the summary and stops publishing.

### Locks
- Each kind of mail has its own HKDF box name and AES-GCM key from the pairing secret
  (`TrustedHelp.Purpose`): `HEALTH`, `TO_PERSON` (requests, tips, update suggestions) and
  `TO_HELPER` (answers to requests). These are separate from the call inbox.
- The additional data binds purpose, box, item id and send time, so a summary can't be read as a
  request or moved to another box or time.
- The helper rejects a summary older than one it already accepted (no replay), older than 8 days,
  or more than 10 minutes in the future.
- A device's identity is the pairing secret, not a name it reports: model and type come only from
  sealed summaries.
- Messages are typed by direction: the person accepts only help, tip and update messages; the
  helper accepts only accepted and declined answers.

### Requests and suggestions
- **Request Support Session**: the person's MKTV shows "Your MKTV rep would like to help you." with
  [Allow Help] [Not Now] the next time it's open. Allow calls the helper (trusted helper call), and
  the helper's Device Center connects as soon as the call arrives. The person still approves the
  session itself (check number, Allow), and every Remote Control limit still applies. Not Now
  sends back "declined". Requests last 15 minutes.
- **Troubleshooting suggestion**: a preset or the helper's own words (up to 240 characters),
  shown as a message. **Update suggestion**: offers MKTV's normal update check; Android still asks
  before installing.
- On a car device nothing pops up: messages wait in Family Support under "Messages from MKTV rep".
  Device Center itself isn't available on car devices.

### Alerts (helper's phone)
- Choices: help requests, playback, provider, guide, storage and older version. Severity: problems
  only, or problems and warnings. Optional quiet hours. Help requests are not held by quiet hours.
- Health is read for alerts at most every 2 hours by the existing 15-minute check (no new
  background service).
- Each problem is told once. It is told again only if it clears and comes back, or gets worse
  (amber to red). Problems held by quiet hours are told when quiet hours end. Stale reports never
  alert.

### Support history (helper's phone only)
At most 100 entries: device, date, problem category, fixes the person approved, outcome and an
optional note. It holds no pictures, logs, logins or viewing. Entries can be deleted one at a time
or all at once.

### Firestore use (Spark plan, per day, estimates)
| Trusted devices | Helper reads | Person writes + deletes (all devices) | Stored |
|---|---|---|---|
| 10 | about 1,200 | about 80 | about 40 KB |
| 25 | about 3,000 | about 200 | about 100 KB |
| 50 | about 6,000 | about 400 | about 200 KB |

- Helper reads are mostly the v8.47 call check (one read per device every 15 minutes, about 96 a
  day each). Health adds 12 reads a day per device, plus one per device each time Device Center is
  refreshed (at most every 5 minutes).
- Each sharing device sends 2 to 4 summaries a day, at a delete plus a write each.
- Spark limits are 50,000 reads, 20,000 writes and 20,000 deletes a day, and 1 GiB stored.
- When the quota runs out, Device Center shows "The service is busy. Showing saved reports." and
  waits an hour.
