# Skip intro and credits (v8.63)

For on-demand series episodes watched alone. Live TV, movies, recordings, replays, Movie Channels, casting
and Watch Party are left as they were.

## Where a marker comes from

1. **The file's own chapters** (Matroska and MP4, read by Media3): `EpisodeMarkers.fromChapters`. Names such as
   "Intro", "OP", "End Credits". Anything outside the file, of an odd length or place, or named twice is ignored.
2. **The season's sound**, when there are no such chapters.
   - `SoundTapSink` sits in front of the player's own sound output and copies the decoded sound. Only episodes get it.
   - `SoundPrinter` turns it into 32 bits per 64 ms (`SoundPrint`). `EpisodeSoundSession` listens to the first
     12 minutes and the last 7, on one background worker, and skips sound when it can't keep up.
   - After an episode, `SeasonSound.learn` compares it with the last few of that season. A stretch of 15 s to
     2.5 min that two *different* episodes share is the opening (up to 5 min for the ending).
   - In a later episode `ThemeListener` says so after about 5 s that match one place in it clearly better than
     any other. It takes it back if the episode then goes its own way.
   - Kept in `noBackupFilesDir/season_sound`: one small file per season, named by a hash of account, series and
     season. No titles, addresses or logins. At most 60 files, 8 MB.

So the first two episodes of a season teach it and the third is the first that can be skipped. No extra
connection, download or wait.

## What is offered (`EpisodeOffers`, shown by `EpisodeSkip`)

- **Skip intro** only inside the opening. One press, one jump; Undo (8 s) goes back exactly.
- **At the credits:** Next episode and Keep watching. The 10 s countdown runs early only with Autoplay Next
  Episode on, credits that a chapter puts at the very end, and some of the episode watched before them.
  Credits known only by sound never count down early: a scene can play over the music.
- **At the natural end,** the countdown as before; **in the last minute,** the button as before. One card is
  never on top of another, and an episode is left once (`takeAdvance`).
- Keep watching ends every automatic step for that episode.
- Going on from the credits saves the episode as watched (`ViewingSession.finishedAtCredits`).
- The remote gets the button only while no controls or panel are open. Back puts the offer away.

## Limits

- Sound passed through to a receiver (Dolby, DTS) isn't decoded here, so there is nothing to hear.
- Openings that loop the same bars, or change from episode to episode, are left alone. If a cut is too
  different, the season is marked unsure and nothing is offered for it.
- A shorter cut can't be known in the first seconds: skipping then lands too far. Undo is there, and the season
  is corrected from that.
- Themes under 15 s, and shows whose first two episodes weren't watched on this device.

## Numbers (made-up shows, `SeasonSoundTest`; not real shows or devices)

Light noise, heavy noise, talk quietly over it: 90 of 90 each recognized, no wrong offers, 5.2 to 5.9 s after
the opening began, the end within 0.5 s. Loud talk over it, or a loop: silent. Listening took under 0.1% of a
desktop core at 48 kHz, comparing two full episodes about 0.2 s, one season about 170 KB.
