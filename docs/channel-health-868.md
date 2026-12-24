# v8.68 channel health and automatic recovery

Baseline: v8.67 (`4b70865`). No new screens, no settings, no extra streams, no background checks, nothing sent anywhere.

**Not tried on any real device yet.** The figures come from a computer. See the last section.

## What v8.67 already had, and kept

- A record per source (`feed_stats`): last ten starts, stalls per hour, minutes watched, last failure.
- Three stalls in two minutes move to the best other copy, twice at most, three minutes apart.
- Reconnecting with growing waits, then another provider's copy.
- A picture that stands still while the sound goes on is noticed after 5 seconds.
- Outages of the device's own connection cost no retry, no score and no switch.
- Recordings and connection limits are checked before every switch.

## What was missing or wrong, and what changed

| v8.67 | v8.68 |
|---|---|
| A dead source was tried five times by the rewind buffer and five more by the player, before anything else was thought of | The tries count together (`SourceTrouble`). A copy with a good record takes over after three, one nobody has watched after six, and only once there is nothing left to show |
| Connected but silent: over a minute | Looked at after ten silent seconds |
| Two dead copies took turns for ever: ten switches and 188 requests in a simulated half hour | A copy that was left isn't gone back to for ten minutes. When nothing is left it says so and stops |
| Freeze recovery switched off was ignored once the tries ran out, also by Home's small player | Respected |
| A copy picked in All Sources was treated like any other | It stays through stalls and gets all its tries. So does one you go straight back to |
| Records never faded. A channel swapped for "a more reliable copy" was swapped for good | Half of what was seen is gone after three days. A swapped channel is tried again after six hours, and kept if it works. A source known only for failing never ranks above an unknown one |
| Only the first channel of each viewing counted toward that swap | Every start counts |
| A freeze was reconnected but not remembered | It counts as a stall |
| Stalls on every channel at once were held against each | Another provider's channel stalling too: the line. Two others of the same provider: the provider. Neither goes into the source's record |
| One record for the whole household | One for each profile (database version 53; what there was is the first profile's). A removed profile's is deleted |
| No limit | 30 days, 1,000 sources per profile |
| After a failure the new copy had no rewind buffer | It has one |
| A notice for every switch and a countdown for every reconnect | The spinner for the first two reconnects; the reason for a switch in the player's info bar |

## Figures: simulated failures

The real player on a made-up provider (see docs/faster-zap-867.md). The channel is on two providers. Seconds without a picture, and how often the dead source was asked. v8.67: three tries each. v8.68: one, because v8.67's differed by a second or two in all but one case.

| What happens | v8.67 | v8.68 |
|---|---|---|
| Goes off the air, good backup | 64 s, 22 times | **5.5 s, 3** |
| The same in pieces (.m3u8) | 54 s, 23 | **6.3 s, 6** |
| The same with the rewind buffer off | 54 s, 15 | **19 s, 6** |
| Goes off the air, backup never watched | 65 s, 22 | **15 s, 7** |
| Off the air when it is chosen (press to picture) | 70 s, 22 | **7.7 s, 2** |
| Stays connected but silent, good backup | over 115 s, 4 | **13.5 s, 0** |
| Off for 12 seconds | 12 s, stays | 6.3 s, moves |
| Off for 6 seconds | none, stays | none, stays |

- **False switches: none** in the cases that aren't the source's fault: offline for 14 seconds and back, paused, a 5 or 6 second break, a recording on the other account, going to another channel meanwhile, a frozen picture without a surface.
- **Normal channel changes are as fast as in v8.67** (10 presses each): first picture 0.6 and 0.7 s, playing 2.8 and 6.0 s, the provider asked 5 ms after the press.
- Never two streams at once in v8.68. v8.67 had two for a moment in the silent case.

## Limits

- **A frozen picture** is only noticed once the channel has moved at a normal rate, so a radio channel with a still picture is left alone, and so is a channel that never shows a first picture at all. A dark or still scene keeps drawing pictures and isn't taken for a freeze. Pictures that this device dropped are not held against the source.
- **"The line"** is a judgement: only one source plays at a time, so it goes by what stalled in the last three minutes.
- **A short outage can end in a switch.** Off for 12 seconds, MKTV moves to the good copy when the buffer runs dry, a few seconds before the source would have been back.
- **Home's small player** has its old five tries, three seconds apart, and no freeze check. On TVs its starts aren't recorded.
- Movies, catch-up, Movie Channels, Multi View and Mosaic work as before.

## Review

Codex, read-only, three rounds, six findings.

- **Fixed:** a switch after the last try could start playing for someone who had paused, or while casting. Records were tidied for one profile a day only. Silence was looked at once and could be missed. One single stall on another provider was enough to blame the line.
- **Not possible:** a switch after the player has closed. The lookup is cancelled on the same thread it would have to resume on.
- **Not changed:** two stalls of one source on another provider within three minutes count as the line, not two different sources. Stricter would mean moving on again right after a switch, which is the flapping to avoid. After those three minutes the source is judged on its own.

Measuring found two mistakes no review had: a channel opened again within ten minutes was treated as the viewer insisting on it, and the buffer's failed tries were forgotten when it gave up.

## Tests

2,148 run, 57 of them only on request. In the full run two guide-refresh tests from v8.66 ran out of time while the computer was nearly out of memory. They pass on the same code with memory free. New: `ChannelRecoveryTest` (16, the real player on simulated failures), `SourceHealthTest`, `SourceRecordTest`, and the database upgrade.

## What the owner needs to check

None of this has been done on a phone, Shield, Fire TV or Crabox.

1. **Every device:** watch as usual for an evening. Nothing should switch while a channel plays well.
2. **A real failure:** on a channel you have from two providers, turn one provider's copy off if you can, or wait for one to fail. The other copy should play within seconds, and the info bar should say why.
3. **Wi-Fi off for 15 seconds, then on:** the same channel comes back, no switch.
4. **Pause for a few minutes, rewind, Go Live:** no switch.
5. **Settings > Freeze recovery off:** a failing channel stays and says it is unavailable.
6. **A recording running** while the channel you watch fails: the recording is whole.
7. **A radio channel** for ten minutes: no reconnects.
8. **Two profiles:** both still see the same channels and favorites as before the update.
