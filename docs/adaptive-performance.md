# Adaptive Performance (Smart Performance Engine), v8.58

MKTV turns optional work down when a device is short of memory, running hot or keeps
rebuffering, and turns it back up, one step at a time, when things settle. Playback,
recordings, alarms, user actions and saved settings are never changed.

Code: `app/src/main/java/com/iptvapp/perf/`, which holds the `PerformancePolicy` decision logic, the
`AdaptivePerformance` Android wiring and the `OptionalWork` preview capacity and background deferral.
Tests: `app/src/test/java/com/iptvapp/perf/`.

## What existed before (mapped first)

| Control | What it already does | Gap this release fills |
|---|---|---|
| `ChannelZap` | Picks at most two neighbors to preload; unknown provider capacity means none; low-RAM or a memory warning means none. | The player's memory flag (`zapMemoryPressure`) is set once and never clears for that player. The engine adds a second, recovering check. |
| `TurboTune` | Only Performance mode preloads; quick start buffer (500 ms) except for protected profiles. | No reaction to a device that keeps rebuffering. |
| `TuningProfile` | Standard/Turbo/Low bandwidth set the four tuning knobs. | Unchanged; the engine only adds limits on top. |
| `MultiViewPolicy` / `MultiViewConnections` | Tile ceiling from RAM and decoder instances; per-provider admission; drops tiles on a memory warning. | Already covered; left as it is. |
| `ProviderHealth`, `FeedTracker`/`StallMonitor` | Feed scores, stall counting with seek exclusion, backup switching with a budget. | Stalls fed only the backup switch, not device-wide decisions. The engine reuses the same seek exclusion. |
| `TileHealer` | Pauses/retries Multi-View feeds. | Unchanged. |
| Screensaver | Static backdrop on low-RAM devices or after a memory warning. | Did not follow pressure seen before it opened. |
| Home live/VOD previews | Settle delay, one connection at a time, bandwidth budget. | **Never checked provider connection limits**, and did not count the full player/PiP or recordings. |
| Background work | WorkManager periodic jobs. | No deferral under pressure. |

## Levels and signals

- **Normal:** everything as before. A healthy session never leaves Normal, so it behaves exactly as v8.57.
- **Reduced:** no previews, no neighbor preloading, a smaller artwork memory cache, static screensaver, and automatic refreshes wait.
- **Constrained:** Reduced, plus no guide text prefetch (stored guide data still shows) and the artwork memory cache is cleared once. A player built at this level uses its buffer profile's own start buffer instead of the 500 ms quick start.

The signals that move the level:

| Signal | Reduced | Constrained | Leaves when |
|---|---|---|---|
| Memory warning (foreground) | RUNNING_LOW | RUNNING_CRITICAL, COMPLETE | Two minutes after the last warning (Android sends no all-clear) |
| Thermal status (Android 10+, where reported) | MODERATE | SEVERE and above | One step cooler than entry (LIGHT or less to leave Constrained, NONE to leave Reduced) |
| Genuine rebuffers in two minutes | 3 (low-RAM devices: 2) | 6 (low-RAM: 4) | Below 2 (low-RAM: 1) for Reduced, below 4 (low-RAM: 3) for Constrained |

- A rebuffer within 10 s of a tune, backup switch, reconnect or seek is not counted; nor is timeshift seeking.
- Entry is immediate. Recovery needs 60 s of calm and 30 s since the last change, and goes down one level at a time.
- There is no polling: one delayed re-check is scheduled only while a recovery is pending. Thermal status is event-driven.

## Connection accounting for previews

A live or VOD preview now needs both of these:

- the Normal level;
- a known spare connection on that provider account: `max − max(panel active, streams this device holds) ≥ 1`.

"Streams this device holds" are the full player or PiP on that provider, plus each running recording on it. The account check uses the panel answer MKTV already caches for a minute, never a probe stream. Unknown capacity means no preview. Obsolete previews are still released when their screen stops (v8.57).

## Background deferral

The automatic guide refresh and the new-episode check wait while the level is not Normal.

- The wait is bounded at 4 minutes, after which the job runs anyway.
- A duplicate of the same job is dropped while one waits.
- A guide refresh started by the person runs at once.
- Recordings, series recording, reminders, game and show alerts, backups and clean-ups are never deferred.

## Debug counters

The debug report has one line such as "Performance: normal · changes 0 · stalls 0 …". It contains counts only: level changes, counted and ignored stalls, memory warnings, skipped previews, preloads and prefetches, deferred and merged jobs, and whether thermal status is reported. It never includes channels, titles or URLs, and nothing leaves the device.

## Trade-offs and unsupported signals

- **Previews and provider panels:**
  - Previews are skipped on providers whose panel doesn't report connection limits. Before this release they ran there regardless.
  - A preview that just stopped may still be counted by the panel for up to a minute, which can skip the next preview on a one-connection account.
  - The Home mini player is counted only once the panel sees it.
- **Thermal status:** it isn't available below Android 10 (Fire TV Stick 4K is Android 7.1) or on boxes without a thermal HAL. There, memory warnings and stalls drive the level alone.
- **Stalls:** only the full player (including PiP) reports them. Multi-View keeps its own memory handling, and Home mini players don't feed the engine.
- **Buffering:** the start buffer change applies only when a player is built. A healthy player is never rebuilt to apply it.
