# Continue Watching across devices (v8.61)

## What was wrong

Every sync kept whichever place was **further along**. Restarting a movie on the Shield and watching 8 minutes lost to the phone's old 90, and the phone then handed the 90 back. Removing a title was never sent, so a device that was further along put it back. "Unwatched" could never be sent at all.

`RestartSurvivesSyncTest` uses only calls that exist in both versions, through the app's own Wi-Fi sync. On v8.60 both tests fail ("the phone offers eight minutes: expected 8 but was 90"; "removed on the phone, gone on the Shield: expected [] but was [100]"). On v8.61 both pass.

Found while tracing, and fixed:

- **Start Over did nothing.** The movie had already opened at the old place behind the question; the button only changed a value nobody read again.
- **Leaving a movie and coming back started it from 0:00**, and leaving again saved that.
- **Playing a recording saved its place onto a movie** whose id happened to equal the recording's number.
- **Every movie or series list refresh forgot removals** and when things were last watched.
- **Trakt import and Easy Transfer** could undo a restart. Trakt import also wiped the place of episodes already in progress.

## The rule

Each title has one `WatchState` (`data/watch/WatchState.kt`), made of parts that are combined separately:

| Part | Combined by |
|---|---|
| Latest viewing or choice: place, length, marked watched | The newest **stamp** wins |
| Removed from Continue Watching | The newest removal; it hides the title while newer than the last viewing |
| Has ever been taken back (restarted, rewound, cleared) | Once known anywhere, known everywhere |
| Progress without a stamp (from before v8.61) | The furthest wins, but only while the title was never taken back |

A stamp is the time of the viewing, raised if needed to be above every stamp the device had already seen for that title. So a choice made after seeing another device's progress is always newer than it, even on a device with a wrong clock.

**Ties:** the same stamp on two devices → the further place wins, then the device id.

Combining is the same in any order and grouping, and repeating it changes nothing (tested over 400 random histories, and 25 random three-device runs with real databases).

## What each action does

| Action | Result |
|---|---|
| Watch on, then leave | New stamp, new place |
| Start Over, and it plays (1 s) | New stamp near 0:00 |
| Start Over, and it never plays | Nothing changes |
| Rewind and watch 10 s there | New stamp, earlier place |
| Jump somewhere and leave within 10 s | The last place that was watched is kept |
| Open and close within 10 s, or the stream fails | Nothing changes |
| The provider starts from 0:00 by itself | Nothing changes until a minute has been watched there |
| Play to the end (10 s or more watched) | Finished, new stamp |
| The stream is cut short | The place where it stopped, not finished |
| The provider plays a short "not available" clip instead (less than half the known length) | Nothing changes |
| Clear Progress (movies) / mark unwatched (store only, see below) | Back to not started, on every device. Other episodes keep theirs |
| Remove from Continue Watching | Hidden on every device. The place is kept |
| Watch a removed title again | Back in the row everywhere |
| Automatic clean-up of old titles | Hides them on that device only, as before |
| A save that arrives after a newer choice | Loses to the choice |
| A save that arrives after a profile switch | Kept for the profile that was watching |

There is no button to mark an episode unwatched today, and this release doesn't add one. The rule and storage support it.

## Which surfaces share progress

| Surface | Shares? | Rule |
|---|---|---|
| Cloud sync (push and pull) | Yes, Primary profile only | This rule |
| Wi-Fi sync / Send to TV | Yes, **only when both sides have Primary in** | This rule. Now also carries episodes and removals |
| Easy Transfer | Yes, when Watch progress is ticked | This rule. Undo puts back exactly what was there |
| Backup and restore | This device | Restore puts the backup's places back. A choice made since on a linked device returns at the next sync |
| Trakt import | Into this device | Counts as unstamped: fills in, never undoes a choice |
| Playback handoff ("Send") | The place travels with the handoff itself | Unchanged. The receiver then saves its own viewing |
| Movie Channels, recordings, catch-up, Watch Party joins | No | They aren't your progress |
| Other profiles | No | Stay on the device |

Changed for privacy: Wi-Fi sync used to copy progress into whichever profile was in on the TV, including a Kids profile. It no longer does.

## Same title, same provider

Progress is matched by provider account and id, never by title alone.

- Each library names its accounts by a keyed hash, so providers can be in a different order, or be the main one on one device and an extra one on another.
- The same user name at a different address (providers move) counts only for titles whose id **and** name both match.
- Anything else is left alone, and the sync message says so.
- Editing a provider's address, or signing in to the same account at a new one, keeps its progress. Logging out clears it, as before.
- A main-provider movie opened from the Providers list now keeps the same place as in Movies. It used to keep none.

Episodes keep progress on the main provider only, as before. Another provider's movies are now carried in the cloud too.

## Older versions and rollback

- **Cloud rules: no change needed or made.** The rules check these three fields' type and size, not what is in an entry. `firestore-tests/rules.test.js` runs the new shape through the rules as deployed.
- Every entry keeps the fields older versions read. The new part is one extra text ("x") they ignore. A malformed one counts as plain progress.
- **Database 51 → 52 only adds a table** (`watch_state`). Existing progress isn't rewritten: a title gets its first stamp when it is next watched.
- **Rolling back:** the rows older code reads are always up to date, and backups and cloud libraries made by v8.61 can be read by v8.60. Android itself won't install an older version over a newer one, so a rollback means a new build; it needs only to accept database version 52.

**The boundary with a device still on an older version:**

- It can't undo a restart, clear or removal on an updated device, whatever it sends.
- It keeps its own old rule for itself: it won't show 8 minutes until it is updated.
- Once a title has been taken back, progress made on the old device is ignored for that title until that device is updated. It can't be told from stale.
- If a title was restarted **before** both devices were updated, nobody recorded that it was a restart, so the further place still wins once. Watching or restarting it again settles it.

## Limits

- **When another device sees a change:** no sooner than before. The daily cloud push (if on), Push and Pull in Settings, and Wi-Fi sync. Nothing listens in the background. Automatic sync only pushes; the other device still has to pull.
- A device whose clock is far ahead can win once against a device that hasn't seen its progress. The next choice anywhere is newer again.
- The cloud document holds 1 MB. Progress takes at most about 700 KB of it, most recent first. Each device remembers 4,000 titles per profile.
- One save per viewing, when the player closes. No periodic saves, so a crash mid-movie loses that viewing's progress, as before.
