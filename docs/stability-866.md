# v8.66 stability audit

Baseline: v8.65 (`3359153`), which has the Cinematic startup fix. No new features and no changed defaults.

## How it was done

1. **Real crash reports first.** Every crash, freeze and non-fatal error of the last 90 days (26 September to 23 December 2026): 16 crash issues, 4 freezes, 2 non-fatal. Each was checked against today's code.
2. **Reading**, area by area, helped by small scans over all of the code: work that carries on after its screen has closed, cloud and network calls nobody catches, listeners started again on each visit, database reads of whole tables, and queries that take a list.
3. **Every screen, driven.** `EveryScreenTest` opens every screen in the manifest in both interfaces as a phone, a phone on its side, a car box and a TV: attached the way Android attaches it, put away and brought back, killed and rebuilt from its saved state, and closed at five moments of its loading.
4. **`ClosedScreensTest`** closes every screen and looks for anything of MKTV's that still holds one.
5. **A failing test for each defect**, then the fix, then the same test again. Those for 1, 8, 12 and 18 also have tests of the new parts on their own, and Media3's own player plays a real file through the memory guard.
6. **Checked the other way round:** `Stability866Test` was run against v8.65's code. 24 of its 25 tests fail there. The other is a safeguard for the fix to number 12 and passes on both.

## What was found and fixed

Severity: **high** closes MKTV, loses something, or a feature silently doesn't work. **Medium** is wrong behavior the person sees. **Low** is rare or invisible.

| # | Severity | What happened | Cause | Evidence before the fix |
|---|---|---|---|---|
| 1 | High | Out of memory in full screen (2 reports, Fire TV Stick 4K) | The player holds 90 s ahead and 2 min behind whatever that weighs. Media3's own guard leaves only 4% | A 25 Mbps stream needs 717 MB of the 512 MB there is |
| 2 | High | The automatic guide refresh never ran on Android 12+ while MKTV wasn't open | Android refuses a foreground service then; the refusal wasn't caught and ended the job | The job fails with `ForegroundServiceStartNotAllowedException` |
| 3 | High | Choosing a file closed MKTV on Fire TV (3 reports) | Fire TV has no file app; the error wasn't caught (login, restore, backup, playlist file) | `ActivityNotFoundException`, as reported |
| 4 | High | Leaving Movie Channels while it loads closed MKTV (4 reports: car box and phone) | A cancelled lookup was taken for "nothing on", and its picture was cleared on a closed screen | `You cannot start a load for a destroyed activity`, as reported |
| 5 | High | Casting to a scanned code, or joining a Watch Party from Settings, without internet closed MKTV | The cloud lookup wasn't caught | The sign-in error reaches the top |
| 6 | High | A movie watched full screen started over in Home's small player on Back, as if it were a live channel (Classic phones, all TVs) | The player hands back only an address, and Home took it for a channel | Position 0, marked as live |
| 7 | High | A scheduled recording could be saved without its alarm and never start | Closing the screen between saving it and setting the alarm cut it off | Row saved, no alarm |
| 8 | High | Reading the guide or a long list during a refresh could still close MKTV (part of 3 older reports) | Only one of the two ways Android reports a row that has gone was recognised, and lists read once weren't covered | The Android 17 form was not retried |
| 9 | Medium | Dragging a favorite could close MKTV (1 report, with sequential numbers on) | Rows were renumbered in the middle of a layout | `Cannot call this method while RecyclerView is computing a layout`, as reported |
| 10 | Medium | Dialogs could open over a screen that had just been closed, which ends MKTV on a real device | Same cause as 4, in 14 places | Reproduced on Home (phone and TV) and Settings; the others are the same code |
| 11 | Medium | A paused movie started by itself after a network change, a retry or another app | Every kind of recovery pressed play | `playWhenReady=true` with nobody pressing it |
| 12 | Medium | A stream that opens and breaks straight away was reopened for ever | Attempts started over as soon as it opened | 41 reconnects in a row; the TV's small player 20 of 20 |
| 13 | Medium | The phone's small player gave up on a channel after five brief problems spread over an evening | Its attempts never started over | 5 of 8 |
| 14 | Medium | The small player started a movie over after a brief error or another screen, and a live channel that the provider closed stayed as a still picture | It loaded from the beginning, and an end without an error wasn't handled | Position 0; never reopened |
| 15 | Medium | On phones, a movie in the small player gave way to the last live channel whenever another screen had been open | The return to Home compared the movie's number with the last channel's | The channel is loaded over it |
| 16 | Medium | Switching a failed movie to another provider's copy started it over | The place wasn't carried across | Position 0 |
| 17 | Medium | Every visit to a provider's folders left a listener behind for as long as Home was open. On phones one of them could empty the list of providers | Each tap started a new one, and none was ever stopped | 10 where there should be 2; 5 for 1 on the TV |
| 18 | Medium | Guide refreshes that overlap each downloaded the whole guide | The automatic one, one started by hand and Home's own didn't know of each other | 3 downloads for 3 askers |
| 19 | Medium | MKTV's first screen could freeze while Google Cast loaded (2 reports, emulator) | Cast's module was loaded on the main thread | Reported stack |
| 20 | Low | Start Over, left while it was looking the show up, opened a player nobody could see | The lookup wasn't stopped | A player exists with the screen put away |
| 21 | Low | Opening the guide list with many favorites held the screen up | Every channel went through every programme on the main thread | Read in the code, not timed on a device |
| 22 | Low | The last guide, and on a phone in Cinematic the last screen, stayed in memory after it was closed (one at a time, it didn't build up) | A shared object still pointed at it | `ClosedScreensTest` found both |

Numbers 19 and 21 have no regression test: a test computer has no Google Cast module to be slow, and the second is about time, not a result.

### Crash reports that were already fixed

Database triggers (61 reports, v6.64 to v6.77), too many items in one query (7, v7.15), Concierge opening (3, v8.52), `java.time` on Fire Stick (2, v8.21), Cinematic startup (6, v8.64), and the emulator-only memory and database reports of v7.05 and v7.25. The two Shield freezes (v7.41 and v7.49, three minutes apart) were slow storage while a screen opened, and nothing in MKTV explains them.

## Areas looked at with nothing to fix

- **Upgrades:** the database never falls back to wiping itself, and each step since version 43 has a test. This version changes no stored data. A damaged settings file is replaced rather than crashing at every start.
- **Queries that take a list:** all split below Android 11's limit.
- **Recordings:** one capture per recording, partial recordings kept, alarms set again after a restart or update.
- **Receivers, callbacks and static references:** paired, or weak.
- **Failed guide downloads:** the stored guide stays (existing tests for every way it can go wrong).
- **Skip Intro, credits and next episode:** unchanged, and their tests pass.

## Known and left alone

- A crash report's own error text is sent as Android gives it. The log MKTV writes itself has logins removed; an address inside a system error's text would not be. No report so far contains one.
- `MultiViewActivity` is no longer opened from anywhere (Mosaic replaced it).

## What a computer can't tell

Automated tests ran on a computer's Android (Robolectric). No emulator, phone, TV or car box was used. They don't show real decoding, real memory limits, Android 17's own behavior, or a remote in the hand. Still to check on devices:

1. **Phone, Cinematic (needed before this is offered as an update):** install over the old version, open it, close it from recent apps, open it again. Turn the phone.
2. **Phone:** pause a movie, go to another app and back: still paused. Watch a movie full screen, press Back: the small player carries on from there.
3. **Phone:** leave MKTV closed overnight with automatic guide refresh on. The "Guide updated" time in the morning should be from the night.
4. **Fire TV Stick 4K:** a 4K channel or movie for 30 minutes, going back a minute now and then. This is the one that ran out of memory.
5. **Fire TV:** Settings, Backup: a message about no app for choosing files, not a crash.
6. **Shield:** a movie in the small player, full screen, Back. Then unplug the network for a minute while a channel plays.
7. **Car box:** open Movie Channels and leave at once, a few times.
