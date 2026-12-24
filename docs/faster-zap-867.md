# v8.67 faster channel changes

Baseline: v8.66 (`8c943e1`), with all of its stability fixes. No new settings, no changed defaults, no provider settings touched.

**Not measured on any real device yet.** Everything below comes from a computer. See "What the owner needs to check".

## How it was measured

The real player screen, the real rewind buffer and the real Media3 player ran against a made-up provider on the same computer (`FakeTv`, `OnFakeTv`, `ZapPicture`): actual MPEG-TS, an answer after 250 ms, a line five times faster than the channel. The decoders are stand-ins that take no time.

- It shows what MKTV and its buffering add. It says nothing about a TV's decoder, a real provider's delay or a real network.
- "Press to picture" is the first picture of the channel that was asked for. Pictures of the old channel don't count.
- "Playing" is when it starts to move. The two differ: the first picture can stand still while the player fills up.
- 30 single presses per kind of channel and version, each at another moment of the provider's pieces, the same ones in both versions. 15 rapid sequences each.
- Sound isn't timed: a computer's audio output never reports what it played. On a device it starts with "playing".

Run it with `ZAP_PICTURE=1 ./gradlew :app:testDebugUnitTest --tests "*Zap*"` (about 45 minutes). `ZAP_N=4` gives a quick look.

## Results

Seconds, median / 95% under. Both versions: 0 failures, 0 wrong channels, never two streams open at once.

### Single presses

| Kind of channel | First picture, v8.66 | First picture, v8.67 | Playing, v8.66 | Playing, v8.67 |
|---|---|---|---|---|
| 6 s pieces (.m3u8), rewind on | 1.6 / 1.7 | **0.6 / 0.6** | 5.7 / 9.7 | **2.8 / 2.8** |
| Endless stream (.ts), rewind on | 4.6 / 4.8 | **0.7 / 1.2** | 12.8 / 13.0 | **6.0 / 6.5** |
| Endless stream that sends nothing ahead, rewind on | 5.5 / 10.1 | **2.3 / 3.3** | 14.7 / 21.5 | **11.1 / 11.3** |
| Six pieces of 10 s (.m3u8), rewind on | 0.6 / 0.6 | 0.4 / 0.4 | 2.5 / 2.5 | 2.3 / 2.3 |
| 6 s pieces, rewind off | 0.5 / 0.5 | 0.4 / 0.4 | 2.5 / 2.5 | 2.4 / 2.4 |
| Endless stream, rewind off | 0.6 / 0.7 | 0.5 / 0.7 | 5.7 / 5.7 | 5.7 / 5.7 |

Rewind on is the default. An endless stream that sends nothing ahead can't start sooner than the 10 seconds MKTV wants in hand: they have to be broadcast first.

### Rapid presses (five)

| | Playing, v8.66 | Playing, v8.67 | Channels opened per five |
|---|---|---|---|
| Tapped, 0.2 s apart, endless stream | 12.8 / 12.9 | **5.6 / 6.3** | 4.8, now 5 |
| Tapped, 0.2 s apart, 6 s pieces | 5.6 / 9.6 | **2.9 / 2.9** | 5, still 5 |
| Held (0.05 s apart), endless stream | 12.8 / 13.0 | **5.6 / 6.3** | 1, now 2 |

A held button now opens the first channel and the last one, one after the other, because the first press no longer waits to see if there is a second.

### MKTV's own part: from the press to asking the provider

| | v8.66 | v8.67 |
|---|---|---|
| Channel up or down | 0.115 / 0.12 | 0.004 / 0.006 |
| Previous channel | 0 / 0.02 | 0 / 0 |
| Recent channel from another list, 12,000 channels | 0.17 / 0.19 | 0.05 / 0.06 |
| Home to full screen, nothing playing | 1.20 | 0 |
| Home to full screen, small player on | 1.20 | 1.20 |

The last two leave out the time the full screen itself takes to open, which a computer can't tell us. It used to come after the 1.2 seconds. Now it runs inside them.

### Does it stall more?

Six channels of 45 seconds each, on a line that stops every 20 seconds.

| | Stalls, v8.66 | Stalls, v8.67 |
|---|---|---|
| Endless stream, stops 4, 6 or 8 s | 0 | 0 |
| Endless stream that sends nothing ahead, stops 6 s | 0 | 0 |
| 6 s pieces, stops 6 s | 4 (33 s) | **0** |
| 6 s pieces, stops 8 s | 5 (45 s) | **0** |

v8.66 held more of an endless stream than it meant to, because it started so late. A line that stops for **more than about 8 seconds** can therefore stall v8.67 where v8.66 would have got through. A model of the buffers says so; the simulation above didn't go that far.

## What was slow, and what changed

1. **The player didn't look.** Media3 reads a live list again after its "target duration". For the rewind buffer's own list, a file on the device, that was 8 seconds: the first piece was seen, and the next look came 8 seconds later. It looks twice a second now (`RewindPlaylist`). An unchanged list isn't worked through again, and how long it takes to call a list stuck is about the same.
2. **It began with one piece.** The provider's list offers several. The buffer took the newest and waited for more to be made. It takes as many as the player wants in hand, 15 seconds or so.
3. **Pieces had to be complete.** They are stored a second or two at a time while they arrive. A piece that breaks off is asked for again and carries on where the storing stopped. A long 4K piece no longer sits in memory whole; over 20 MB it used to be refused.
4. **Endless streams were cut into 4 to 8 second pieces.** One second at first, then two, still beginning with a key picture where there is one.
5. **The same list was asked for twice** when it can be rewound as it is: once by the rewind buffer, once by the player. It is handed over (`SeenPlaylist`).
6. **Every press waited 0.1 s** for another. Only presses less than 0.6 s apart do now (`Surfing`). With the Low bandwidth profile the chosen wait stays before every press.
7. **"Last channel" was saved before the new one was opened.** Now after.
8. **Recent Channels loaded the whole channel list first.** Now the channel, then the list.
9. **Home waited 1.2 s before opening the player**, also with nothing playing. The player opens at once and waits there for what is left since a stream was last closed (`StreamSlot`). Choose another channel meanwhile and that one opens.
10. **Leaving full screen kept the stream open** until the screen was out of sight, while Home's small player was already asking for its own. It closes first.
11. **The 20-second "stuck" timer wasn't started over for a new channel**, so a slow one could make the next reconnect early.

## Kept as it was

- **How much is buffered before playing.** 10 seconds with extra buffering on, and what each setting says otherwise. Sports Mode keeps its own.
- **One stream at a time.** Nothing is tuned ahead beyond what the Performance setting already did, and moving the focus still starts nothing.
- **Going back to a channel you only passed.** Up and then down again within the wait leaves it playing if it is fine. It used to be opened a second time.
- **LAST** still skips a channel you left within 0.1 s, as it did when that channel was never opened.
- Movies, catch-up, Movie Channels, recordings, backup feeds, retries and v8.66's memory limits.

## Tests

- `ChannelSwitchTest` (21): one press without waiting, A to B to C, A to B to A, past a channel and back, a held button and LAST, a late failure, refusals that end, slow channels in a row, offline and back, leaving half way, a recording, a recent channel, a kids profile, Cinematic, pieces, long lists, live and Go Live, Home to full screen in four ways.
- `FastStartTest`, `SurfingTest`, `StreamSlotTest`, `TuneTraceSummaryTest`: the parts on their own.

Every test: 2,103 run, 48 of them only on request (measurements, screenshots, the largest screen tour). One failed: a screen test met the live "What's new" popup, because the newest version online was the one being tested. The tests now keep that check quiet. The largest tour, every screen in every layout and both interfaces, ran on the final code as well.

## What the owner needs to check

Not one of these has been done on a phone, Shield, Fire TV or Crabox.

**How fast it is.** Open a channel full screen, press OK for the controls, turn on **Stats**, and change channel 30 times, letting each one start. The last line counts them: first picture and playing, each with its median and what 95% stayed under, and how many failed. For v8.66 there is no such line. There, All Sources under a channel shows "tunes in", and Provider Health the average; note them before updating.

1. **Phone**: 30 changes with swipe or CH buttons, portrait and landscape.
2. **Shield and Fire TV Stick**: 30 changes with the remote, then hold CH up for a few seconds. It should end on the channel it names.
3. **Home, OK on a channel, Back**: opens at once, no doubled sound on the way back.
4. **A 4K channel** for ten minutes, changing channel now and then.
5. **Rewind 10 seconds, then Go Live**, on two or three channels.
6. **Crabox**: Home to full screen and channel changes on its side.
7. While a **recording** runs, change channel a few times. The recording should be whole.

## Review

Codex, read-only, three times:

1. The whole change: nothing to act on.
2. The same change with a list of places to look hard at: three findings.
   - Fixed: when a chosen channel couldn't be looked up, the one that stayed on kept the other's name, and could miss what goes with starting to play.
   - Fixed: players that were released didn't say that their stream had closed, so the next channel opened from Home could wait 1.2 s for nothing.
   - Not changed: a provider piece that broke off and is no longer offered leaves its stored beginning in the rewind buffer. That beginning is made of whole bits with their own lengths, and what follows is marked as a gap, as after a reconnect. `FastStartTest` covers it.
3. The result: nothing to act on.

Found while re-reading: with long provider pieces, a channel that was only just tuned to could be shown as behind live, which also holds back the switch to a backup feed. Live is now where playing began, until the viewer pauses or jumps (`LiveSpot`).
