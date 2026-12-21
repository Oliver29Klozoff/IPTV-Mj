# Easy Transfer & Setup Profiles

Copy your MKTV setup to another device, or give someone a ready-made setup, without copying
your TV provider login. Every import shows a preview first and can be undone.

## Where to find it

- **Settings → Devices → Easy Transfer & Setup Profiles** (search Settings for "Easy Transfer"
  or "Setup Profiles").
- **On a new device:** the login screen has **Copy my MKTV setup from another device**. You
  still enter your TV provider login yourself; the setup brings everything else.

## The three choices

1. **Copy my MKTV to another device.** Your own phone, TV or car box gets the same favorites,
   look, layout, channel numbers, Movie Channels and guide settings. Pick what to include.
   - **Paired device on the same Wi-Fi:** choose it and press Send. The setup travels locked
     with the pairing's key (Settings → Devices → Paired MKTV Devices). The other device shows
     it and nothing changes there until someone says yes.
   - **A car box or tablet with the phone layout** can be paired too (v8.55): on it, turn on
     Settings → Devices → **Let my phone pair with this device** and keep MKTV open there; on
     the phone, Remote › PICK TV (or "Type the TV's address" with the address the setting shows,
     which a phone's own hotspot often needs). With the switch on, that device takes the TV's
     side of pairing, Play on TV and sending; its screens stay the phone layout. Off by default.
   - **Anywhere else:** save a setup file and open it on the other device (Easy Transfer → Open
     a setup file). There is no internet relay.
   - **Watch progress / Continue Watching** is off unless you tick it, and only lands on the same
     provider account.
2. **Setup Profiles for someone else.** Reusable setups such as **Simple TV**, **Movie Lover**
   and **Sports Fan**, or one made from this device. A Setup Profile never contains a login,
   viewing history or watch progress. Rename, duplicate, trim sections, send, save as a file or
   delete.
3. **Restore points & undo.** A restore point is made before every import. Undo puts back what
   the import changed. If something was changed again after the import, MKTV asks before
   undoing that too. If you've logged in to a different TV provider since, favorites, channel
   numbers, progress and My Channels are left alone (the new provider's channels can share the
   same ids); settings are still put back. The last 10 restore points are kept (up to 90 days); delete them at any
   time.

## The preview

Before anything changes you see, section by section:

- how many items it brings, what's already the same, what conflicts, and what can't be used
  here (for example a channel your provider doesn't have, or a setting for hardware this
  device doesn't have);
- **Merge** (the default: adds, never removes), **Replace** (asks you to confirm) or **Skip**.

Favorites and channel numbers are matched to your providers by the provider account, never by
assuming the same channel number means the same channel on another provider. A Kids profile
can't bring in a setup (switch to a grown-up profile), and channel numbers belong to the
household, so only the Primary profile brings them in.

## Never copied

Provider addresses, usernames, passwords, keys, tokens, Trakt or OpenSubtitles accounts,
backups, crash reporting, Family Support helpers and pairings. Settings are read from a fixed
list of known-safe settings; anything else in a file is ignored. Files are size-limited and
checked before they're read.

## If an import is cut short

If MKTV closes during an import, Easy Transfer says so next time and offers **Finish it** or
**Put back what it changed**.

## Remote Control

While a Family Support helper has Remote Control, a setup can't be brought in. End the help
session, then accept it yourself.
