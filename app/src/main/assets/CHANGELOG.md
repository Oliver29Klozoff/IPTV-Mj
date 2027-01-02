# IPTV App - Changelog

## v8.87

- **Groups tagged [EN] count as English.** With US ONLY on, or English movies and series only, groups such as "[EN] DOCUMENTARY" were hidden. They now show, and load for Movie Channels.
- **The same group loads once.** When two of Roost's providers have the same group, Movie Channels loads one of them, which leaves room for different movies. The other can still be opened by hand.
- **Movies and Series say what they list.** With Roost, All only holds movies and shows from groups already loaded on the device. A line now says so, and the Groups button is called Choose a group.
- On a phone in Cinematic, an empty Movies or Series screen with Roost now lets you choose a group.

## v8.86

- **Movie Channels from Roost.** Movie Channels now play from all of Roost's movies and series, not only the groups you have opened. The groups load by themselves, one after another, once you open Movie Channels, and a line on the screen shows how far it is. After that they are brought up to date once a day.
- It also works when Roost isn't your main provider. Your main provider's channels stay until Roost's are ready. To go back, turn off Movie Channels from Roost in Settings, Roost.
- US ONLY still applies: only groups tagged US or English load while it is on.
- A very large library is loaded up to 60,000 movies and 15,000 series. Genre groups come first.

## v8.85

- **Christmas channels are last in Movie Channels.** Christmas Classics and Christmas now come after every other channel, and the Christmas tab is the last tab. They still go away after January 6 and come back on November 1.
- The other built-in channels keep the same numbers all year, whether the Christmas channels are there or not.

## v8.84

- **See how a refresh is going.** Refresh channels and groups in the Roost tab now shows a bar and what it is doing: how many channels have come in so far, how many of them are saved, and then the movie and series groups.
- Refresh Channels on each provider, and Refresh for Live channels, show the same counts.

## v8.83

- **Favorites no longer checks every channel each time you open it.** That check opened a stream for every favorite at once. Most providers allow only a few, so good channels turned red, and the channel you picked could have to wait.
- **The dots now show what really happened when you watched.** Green: it has been playing well. Red: it failed the last few times you tried it. No dot: not enough recent history to say.
- Failures the old check made up no longer affect the Most Reliable sort or which copy of a channel MKTV opens.

## v8.82

- **Roost on your other devices without typing.** In Settings, Roost, tap Share Roost with another device. It shows a code with both of your Roost's addresses and your login.
- On the other device open Connect to Roost and tap Scan a code. On a TV or car box choose Use your phone, and paste the login you copied.
- Find my Roost looks for Roost on your home network and fills in its address.
- Share login now passes on the away address too, so a new device also works away from home.

## v8.81

- **See how your Roost is doing.** The Roost tab in Settings now says whether you're connected at home or away, and at home how many streams your login has open.
- What your Roost can do lists the things MKTV can use, like searching its whole library, and what needs a newer Roost.
- The Roost tab tells you when your Roost needs an update for any of them.

## v8.80

- **Search your whole Roost library.** Search now finds movies and shows on your Roost server that this device never downloaded. It works in the main search, on the Movies and Series screens, and in the Concierge.
- Big groups from Roost show their first titles right away while the rest load.
- Roost's movie and series groups say how many titles they hold before you open them.
- These need a Roost newer than build 476. With an older one everything works as before.
- Fixed: a newer Roost could make MKTV take the shorter lists from your away address for complete ones.

## v8.79

- **A Roost tab in Settings.** Everything for a Roost server is now in one place, next to Channels & Guide: its addresses, connecting or changing them, checking the connection, and refreshing its channels and groups.
- Connect to Roost moved there from Channels & Guide, and "Load movies and series one group at a time" moved there from the Connect to Roost screen. Your choices are kept.
- Headings for Roost's providers and Move favorites to Roost are there too. The headings switch is the same one as Groups in provider order in Personalization.

## v8.78

- **Movies and series from Roost load one group at a time.** Roost joins all your providers, which can be over a million titles: too many for a TV box. MKTV now lists the groups and loads a group's titles when you open it. In Movies and Series, choose Groups to pick one. Favorites and your place in a title are kept.
- Search, Movie Channels, Recently added and the genre buttons only know titles in groups you have opened on that device.
- To download everything as before, turn off "Load movies and series one group at a time" in Connect to Roost. Other providers work as they did.
- **Refresh Channels and Test on every provider.** In Settings, Channels & Guide, your main provider now has both buttons, and the other providers have Test on the card too, without opening Edit.

## v8.77

- **Frozen channels recover faster with Roost.** When the picture freezes, MKTV now tells your Roost server. If the channel is a virtual channel with another source, Roost moves to it and MKTV opens it again at once, instead of trying the frozen one several times. It works in the full-screen player, Multi-View and Mosaic.
- MKTV also tells Roost which video and sound formats each device can play, so Roost tries a source the device can't play last, and how long a channel takes to show its picture.
- This works on your home network. Away from home, and with every other provider, nothing changes.

## v8.76

- **Connect to Roost.** Set up your own Roost server once, with an address at home and one for when you're away. MKTV uses the home address when Roost answers there and the away address everywhere else, and switches by itself when you leave or come back. It's in **Settings**, under **Channels & Guide**, and on the login screen under **Other setup options**.
- If Roost is already in MKTV, the screen fills in what it knows, so you only add the away address. Your favorites, folders and history stay. The away address is optional.
- Away from home, Roost can leave out some channels, such as an antenna's. MKTV then keeps the lists it has, so those channels don't lose their place in Favorites, and refreshes them when you're home again.
- **Hidden channels stay hidden.** Channels you hid on an extra provider came back each time its channels were refreshed.

## v8.75

- **Move favorites to another provider.** New in **Settings**, under **Channels & Guide**. MKTV looks up your favorite channels on the provider you choose, such as a Roost server that joins your old ones, and moves them there with their folders and order. It asks about any it isn't sure of, and you can search for one yourself.
- **Move** takes the old channels out of Favorites, **Keep both** leaves them in, and **Undo** puts everything back as long as you stay on the screen. Add the new provider next to the old one first. Movies and series aren't moved.
- Favorites on an extra provider now keep the order you gave them when its channels are refreshed.

## v8.74

- **A heading for each provider of a Roost server.** Roost joins several providers into one. With **Groups in provider order** on (**Settings**, **Channels & tabs**), each of them now gets its own heading in Live, Movies and Providers, in the order of Roost's Providers page. The headings need Roost build 277 or newer.
- They show the providers' names if you turn on provider names in Roost, and "Provider 1", "Provider 2" if you don't. After a change in Roost, refresh the provider in MKTV.
- Your favorite groups still come first in Live. Without a Roost server, nothing changes.

## v8.73

- **Groups in provider order.** A new switch in **Settings**, under **Channels & tabs**, keeps the groups of Live, Movies and Providers in the order your provider sends them. Off, they are A to Z as before. It's for a server that joins several providers, such as Roost: each provider's groups now stay together instead of being mixed. Roost sends its providers by name, so number their names there (1 …, 2 …) to choose which comes first, then refresh.
- Your favorite groups still come first in Live.

## v8.72

You can now sign in a car box from your phone, even though the box has no camera. MKTV also no longer crashes when a provider's list is too big for the device.

- **No more crash on huge lists.** A server that joins several providers can list over a million movies. MKTV tried to load them all, ran out of memory and closed, again at every start. Now it stops when a list is too big for the device, tells you so, and keeps what you already had. It doesn't download that list again on its own for a week; **Refresh** still tries straight away. To fix it for good, pick fewer countries or categories with your provider.
- **Set up with your phone works on car boxes.** On a device without a camera, the login screen now offers **Set up with your phone**, as it does on a TV. The box shows a code, you scan it with your phone, and the login goes across. On a phone or tablet it's under **Other setup options**.
- **Copy login.** On the phone that's already signed in, open **Settings → Channels & Guide → Share login (QR)** and tap **Copy login**. Paste it on the page that opens after the scan, so there's nothing to type. It's your login, so paste it only on your own device's setup page.
- Your phone must be on the same Wi-Fi as the other device, or be the hotspot it uses.

## v8.71

- **Settings, Playback & Performance fits together again.** The Extra buffering setting left several screens of empty space under it, so you had to scroll a long way to reach everything below. Its text and its Auto / On / Off buttons now take a normal amount of room.

## v8.70

When your provider says your account is already in use, MKTV can now take over from the device that has it. Nothing to set up.

- **Watch here instead.** MKTV shows which device is watching, such as "Living Room TV", and asks if you want to watch here instead. Pick it and your channel starts by itself once the other device has stopped.
- **The other device gets a say.** It shows who wants to watch, and counts down 10 seconds. **Keep watching** keeps it. If nobody answers, it stops there and says who is watching now.
- **At home or away.** It works between any MKTV devices that use the same provider login, and they don't need to be paired. Both need this version.
- **Recordings are safe.** If the other device is only recording, MKTV tells you and leaves it alone.
- **Private.** Your devices find each other with a scrambled code worked out from the login. This never sends the login itself or what you're watching.
- **If no MKTV answers,** the login is probably in use by another app or an older MKTV, and the player says so.

## v8.69

MKTV opens sooner, and so does the guide. Slower devices like Fire Sticks should gain the most. Nothing to set up, and none of your settings change.

- **No more waiting on the logo.** It used to stay up for at least 0.6 seconds, even when MKTV was ready.
- **Home gets the device to itself while it opens.** On a TV, MKTV used to read your whole guide at every start. Now that and other background jobs wait until Home is up.
- **The guide opens on today.** It used to read every stored day before showing anything. Now it reads about a day, and the rest only when you pick another day or search.
- **Your first guide fills in as it arrives,** instead of staying empty until the last channel is done.
- **Lists of channels** read much less of the guide to show what's on now and next.
- **Your place is kept.** New listings no longer pull the guide back to now while you're looking around.
- **Android can prepare MKTV's screens ahead of time,** usually overnight after an update, so later starts are quicker too.

## v8.68

When a live channel fails, MKTV gets you back sooner. Nothing to set up, and none of your settings change.

- **Back in seconds, not a minute.** When a channel goes off the air and you have another copy of it that has been working well, MKTV moves to that one as soon as there is nothing left to show. In our tests, on a computer, the picture was gone for about a minute before. Now it is 5 to 20 seconds. A copy you have never watched gets its turn later.
- **It learns from what you watch.** MKTV remembers which copies start and play well, for each profile on its own, on this device only. A bad week fades, and a channel that failed gets another chance.
- **Quieter.** The first reconnects show only the spinner, and a switch no longer pops up a message. The player's info bar still says which copy you're on and why.
- **No more going back and forth** between two copies that are both down. MKTV says the channel is unavailable and stops trying.
- **A picture that keeps freezing** while the sound goes on now counts like any other stall.
- **When everything stalls at once,** that's your connection. No channel is blamed for it, and MKTV doesn't switch.
- **Your choice counts:** a copy you pick yourself isn't changed behind your back, and with Freeze recovery off MKTV stays on the channel's own copy.

## v8.67

Live TV starts sooner when you change channel. Nothing to set up, and none of your settings change.

- **Channels start sooner.** With the rewind buffer on (it is, unless you turned it off), MKTV had the new channel's first seconds and didn't notice for up to 8 seconds. Now it does. In our tests, on a computer, a channel that took 6 to 13 seconds to play takes 3 to 6. Your provider and your TV still add their own time.
- **One press, no waiting.** A single press starts the channel at once. Go through several quickly and MKTV still opens the one you stop on.
- **Home to full screen** opens right away, under the channel's name, instead of standing still for a second first.
- **Recent Channels** plays your pick first and loads the rest of the list after.
- **Going back from full screen** closes the channel at once, so its sound no longer runs into the small player's.
- **Channels that send long pieces** stall less, and 4K ones need less memory.
- **Fixed:** a channel that was slow to start could make the next one reconnect for no reason.
- **Want to see for yourself?** Turn on Stats in the player and change channel. It shows how long each one took.

## v8.66

Stability: 22 problems found and fixed. Nothing new to learn, and none of your settings change.

- **4K on TV sticks and boxes:** a high-quality channel or movie could use up all of MKTV's memory and close it. It now keeps to what the device has.
- **Your guide refreshes by itself again:** on Android 12 and newer, the automatic refresh was refused whenever MKTV wasn't open. Refreshes that overlap also download the guide once, not two or three times.
- **Movies keep their place:** after Back from full screen, a short connection problem, or a switch to another provider's copy, a movie carries on where it was. It used to start over.
- **Paused stays paused:** a paused movie no longer starts by itself after a network change or another app.
- **Fewer endless reconnects:** a stream that opens and breaks right away gives up, or tries another provider, instead of reconnecting forever. The small player also reopens a channel that the provider cut off.
- **Recordings:** one you schedule always gets its alarm, even if you leave the screen straight away.
- **No more closing by itself when:**
  - you choose a file on Fire TV, which has no file app (it now says so)
  - you leave Movie Channels while it loads
  - you drag a favorite with sequential channel numbers on
  - you cast to a scanned code or join a Watch Party without internet
  - a list is read while your channels or guide are refreshing
- **Providers on phones:** going back to the list of providers no longer leaves it empty.

## v8.65

- **Fixed:** with Cinematic turned on, v8.64 closed as soon as it opened on phones and car boxes. Nothing you saved was lost.

## v8.64

Cinematic, made for phones.

On a phone, Cinematic used to be new colors around the old screen. Now every screen is laid out for it. Classic, TVs and car boxes stay as they are. Turn it on in Personalize MKTV > Look & Feel > Interface.

- **One bar along the bottom:** Home, Live TV, Guide, Movies and More. Everything else MKTV has is under More. On its side, the phone has the bar down the left.
- **Home** opens on what you were watching, with its picture across the top and one tap to resume. Your favorite channels are right under it. Nothing plays by itself.
- **Live TV** has a large picture on top with what's on, what's next and Watch live, and your channels under it. Tap one to watch it there, twice for full screen. Look around MKTV and it follows you in a small player; the X stops it.
- **Guide** shows the program's picture and details above the channels, and they move out of the way as you scroll. A channel you have on keeps playing on top.
- **Movies and Series** start with a featured title and rows of posters. Tap a row's name or All categories to see everything in it. Movie and series pages open with their picture, and every button is in sight.
- **Favorites, Recordings, Movie Channels, My Channels and Search** show channel logos, posters and how far along things are.
- **Settings, help, login, dialogs and the player** match. Held upright, the player has its buttons on a line of their own.
- **Fixed, in Classic too:** Providers > Movies and Series list your other providers at the first tap, and Easy Mode's buttons no longer cut off their words.

## v8.63

Skip the intro, and go on when the credits start.

- **Skip intro** on series episodes. One press jumps past the opening, and Undo takes you back to exactly where you were. On a remote, OK skips and Back hides the button. It never skips by itself.
- **How it knows:** some video files say where their intro is. For the rest, MKTV learns a season's opening from the sound while you watch, so it usually starts working from the third episode. That stays on your device, and nothing extra is downloaded.
- **Next episode when the credits begin,** with Keep watching beside it. It counts down only when the file itself shows that nothing comes after the credits and Autoplay Next Episode is on. Otherwise it still waits for the real end, so a scene after the credits isn't cut off. Keep watching stops it for that episode.
- **Where it can't help:** sound sent straight to a receiver (Dolby or DTS), and openings that change length a lot or loop the same few bars. Those episodes play as before.
- **Fixed:** the next episode of a series from an extra provider was opened from your main provider. The button also no longer shows when there is no next episode, and works again after you leave the app and come back.
- **Fixed:** going on to an episode you had already finished starts it from the beginning.
- **Fixed:** switching profiles in the middle of a sync could leave an old place in Continue Watching.

## v8.62

A second look for MKTV: Cinematic. Classic stays exactly as it was, and stays the default.

- **Turn it on in Personalize MKTV > Look & Feel > Interface.** It's saved for each profile, and you can switch back any time. Your rows, favorites, theme, hidden items and start screen are the same in both.
- **A new TV Home.** Big artwork with what you were watching, and Resume already selected: one press carries on where you left off. Your favorite channels and what's on them are right below. Nothing plays by itself. Everything from the menu is along the top, or under More.
- **The guide keeps your channel on.** Open the full guide while watching live TV and the channel keeps playing in the corner. Back returns to it full screen, without tuning it again. Opened from Home, the guide shows artwork for the show you're on when your provider has some.
- **Movies and Series** show the title you're on across the top, with its story and artwork. Their pages have a Resume button, and episodes show pictures and how far you got.
- **The same look everywhere:** Live TV, recordings, search, settings, menus and player controls, on TVs, phones and car boxes.
- **Fixed:** on Android 11 and newer, the player could close as it opened when a larger text size (High-Visibility) was on.

## v8.61

Continue Watching now remembers what you chose, on every linked device.

- **A restart stays a restart.** Start a movie over on one device, sync, and the others offer the new place too. Before, whichever device was further along always won. An old tablet coming back online can't undo it either.
- **Removed titles stay removed.** Taking something out of Continue Watching now reaches your other devices, and a list refresh no longer brings it back. Watch it again and it returns.
- **Start Over works.** The button in the "Resume from" question left the movie playing where it was. Now it starts from the beginning.
- **Leaving a movie and coming back carries on where you were.** It used to start again from 0:00.
- **Your place is safer:** a stream that fails, a quick look or a stray jump no longer replaces it.
- **Providers in a different order** on two devices still line up, and other profiles' history stays on its own device.

Update all your devices to get this everywhere. A device still on an older version can't undo your choices, but it keeps its own old place until it's updated.

## v8.60

Steadier live TV when your internet drops, and recordings that backups can't interrupt.

- **A dropped connection is no longer blamed on the channel.** When your own internet goes out, MKTV waits instead of marking channels as failing or jumping to another provider. It says it's waiting, then carries on with the same channel once you're back. Press OK or tap to retry at once. The Home mini player and picture-in-picture wait the same way.
- **Recordings come first.** An automatic switch to a backup never uses a provider that needs its connection for a recording. If MKTV can't confirm there's a free stream, it leaves that provider alone and tries the next one. Movies and Multi-View follow the same rule.
- **Why it switched:** after an automatic switch, a short reason stays with the player's controls until you pick something else.
- **Fairer channel scores:** a channel that stops mid-show is now counted once on every backup path, and a brief rebuffer just after tuning no longer counts against it.

## v8.59

Settings, simplified: the same settings, in clearer places. Nothing to set up again, and nothing changes just by opening Settings.

- **Eight clear sections:** Personalization, Playback & Performance, Channels & Guide, Recordings, Devices & Family, Backup & Updates, Help & Diagnostics and Advanced. Things most people never need (stream format, external players, DNS over HTTPS, tunneling and the Dolby Vision and sound fallbacks, LAN export, silent updates) are now in Advanced.
- **Extra buffering: Auto, On or Off.** On and Off now stay exactly as you set them, even after a run of stalls or a restart (before, repeated stalls quietly switched it back on). Auto buffers more only while channels keep stalling, for that session. Your current choice carries over.
- **Duplicate channels in one place:** Combine duplicate channels, Smart Channels, Preferred source and Manage Smart Channels sit together in Channels & Guide, with a note when Smart Channels need Combine turned on. "Freeze recovery" (any channel) and "Verified-group backup" (Smart Channels only) are explained side by side.
- **Moving between devices, explained:** in Devices & Family, "Which one do I need?" explains Easy Transfer, Wi-Fi sync with a TV and cloud sync, including which way each one copies.
- **Help & Diagnostics:** Fix My MKTV, the provider health report and weather map together, crash reporting, debug reports, the speed test, watch stats and data usage.
- **Find in Settings** still knows every old name, lists each place once with the section it's in, and never shows something this device can't use.
- **Fixed:** opening Settings could save the "Seek preview pictures" switch without you touching it.

## v8.58

Adaptive Performance: MKTV now eases off extras on its own when a device is struggling, and brings them back once it settles. Nothing to set up, and your settings are never changed.

- **Smoother when a device is busy:** when the device is short of memory, running hot or the picture keeps rebuffering, MKTV pauses the extras: channel and movie previews, getting the next channel ready ahead, guide prefetch for the rows on screen, the moving screensaver background and automatic guide and new-episode checks. They come back one step at a time once things stay calm (a minute or more per step), never all at once.
- **What you're watching is left alone:** the channel or movie playing, recordings, reminders and anything you press are never paused or restarted. Channel changes and seeking don't count as trouble.
- **Previews respect your connection limit:** a preview now only starts when your provider account has a free stream after what this device is already using (the player, picture-in-picture, recordings). If the provider doesn't say how many streams you have, previews stay off so they can't knock off a channel you're watching.
- **Background refreshes wait their turn:** an automatic guide refresh waits up to four minutes for a calmer moment, then runs anyway. A refresh you start runs at once.

## v8.57

Stability & Reliability: fixes only, nothing new to learn.

- **Fixed: a hidden second stream.** With channel or movie previews turned on, a preview that was playing (or about to start) kept streaming silently after you opened the channel full screen, pressed Home or the device went to sleep. On a one-stream account that could make the channel you picked fail with "account in use". Previews now stop with their screen.
- **Fixed: a movie starting over after sleep.** If Wi-Fi reconnected while the device was asleep, the movie or episode could restart from the beginning when you came back. It now carries on where you left it.
- **Fixed: a false "Live Channel Playing" warning.** After MKTV was closed by Android, force-stopped or crashed while showing live TV, scheduling a recording on that provider kept warning about a live channel nobody was watching.
- **No crash loops at start:** on a TV set to start on the last channel full screen, if MKTV closed unexpectedly, the next start opens on the home screen instead of trying that channel full screen again. Normal starts return after a minute without trouble.

## v8.56

- **Easy Mode:** an optional, simpler MKTV with one home screen of big buttons: Live TV, Movies, Series, Favorites, Continue Watching and Get Help. Choose it when setup finishes ("Use Easy Mode"), or any time in Settings → Personalize → Easy Mode. Off by default, so nothing changes unless you pick it.
- **Back always comes home:** Back from any screen returns to the Easy home with the same button selected, and the phone remote's Home button does too. On the Easy home, Back twice closes MKTV.
- **A calmer player:** advanced buttons (stats, sports tools, lock, resize, audio only and similar) are hidden in Easy Mode; play, guide, audio and subtitles, cast and start over stay.
- **Get Help** opens Fix My MKTV or Family Support, each with its usual steps. Easy Mode's Settings has Bigger text and buttons, All settings and Switch to Full MKTV.
- **Nothing is lost:** your profiles, Kids profiles, favorites, channels and settings work the same in both modes. Easy Mode belongs to each device: Easy Transfer and Setup Profiles don't turn it on or off.

## v8.55

- **Pair your phone with a car box:** a car box or tablet that shows MKTV's phone layout can now be paired, so your phone can send it a setup (Easy Transfer), Play on TV, and use it as a remote. On the car box, turn on Settings → Devices → **Let my phone pair with this device**, keep MKTV open there, then on your phone tap the remote icon › PICK TV. If the car box isn't listed (common on a phone's hotspot), choose "Type the TV's address" and enter the address the setting shows. Confirm the same number on both screens. Off by default; leave it off on your own phone.

## v8.54

- **Easy Transfer & Setup Profiles** (Settings → Devices): copy your MKTV to another of your devices, or give someone a ready-made setup. Your TV provider login, passwords and keys are never copied.
- **Copy my MKTV:** favorites, look and layout, channel numbers, Movie Channels, movie preferences, guide and playback settings. Send it to a paired device on the same Wi-Fi (locked with the pairing's key), or save a setup file for anywhere else. Watch progress only goes if you tick it, and only to the same provider account.
- **On a new device:** the login screen has "Copy my MKTV setup from another device".
- **Setup Profiles:** reusable setups with no logins or viewing history: Simple TV, Movie Lover, Sports Fan, or one made from this device. Rename, duplicate, choose what it includes, send, save as a file or delete.
- **Nothing changes until you say yes:** a preview shows what each part adds, what's already there, conflicts and anything that can't be used here. Merge is the default; Replace asks first. Favorites are matched by provider account, never by assuming the same number is the same channel.
- **Restore points:** made before every import, with Undo (it asks before undoing anything you changed later). If MKTV closes mid-import, you can finish it or put things back.
- **Fixed:** Settings → Feature Tour went back to Home without starting the tour. It now starts every time, with Back, Next, Skip and Done, and a topic list that includes the newer features (Smart Channels, Concierge, Family Support, Device Center, Fix My MKTV, Interactive Screensaver and Easy Transfer).

## v8.53

- **Fixed:** opening the MKTV Concierge (the new chat button on the phone's Home screen, the TV sidebar entry, or ✦ ASK in Search) closed the app. It now opens.

## v8.52

- **MKTV Concierge:** ask for something to watch in everyday words, typed or spoken: "funny movies from the 90s under two hours", "what's on my favorite channels tonight", "remind me when the Yankees play", "make a channel of 80s action movies". It's on the phone's Home screen, in the TV sidebar under Search, and beside the mic in Search (✦ ASK). Ordinary Search is unchanged.
- What it understood shows as chips you can remove, and follow-ups refine it ("only from the 90s", "make it shorter", "show comedies instead", "don't show things I've watched", "start over"). A request that doesn't add up gets a question instead of a guess, and an empty answer says so rather than widening the search.
- Every result says why it matched. Watch now, View in Guide, add to favorites or set a reminder from any card. Nothing happens until you pick it; a channel you make opens in the Smart Channel builder and is saved only when you press Create.
- Works on the device, with no AI service or account. Kids profiles, hidden channels, Not Interested, US ONLY and your providers all apply. The mic uses Android's speech service, which may use the network.

## v8.51

- **Fixed:** Fix My MKTV and Family Support's connection test said "Main provider isn't answering" when your TV service was fine but all of the account's connections were in use (for example a channel playing at the same time). That now shows as answering, with all connections in use.
- An expired or disabled account now says so ("Answering, but the account is expired") instead of "not answering", and other failures say why in plain words (timed out, couldn't connect, server address not found).

## v8.50

- **Fix My MKTV** (Settings → Devices, and Family Support): one button checks the internet, your TV service, the channel list, the TV guide, playback and storage, and says what it found in plain words. Each safe fix (reconnect a failed channel, download the channel list or guide again, apply exact guide matches) is checked afterwards: Fixed, Didn't fix it, Still working or Couldn't tell. Nothing is deleted, no settings change, you stay logged in, and a paused or healthy channel is left alone. Still stuck? It lists next steps and Get help from MKTV rep.
- **Fix problems automatically** (off until you turn it on): MKTV quietly re-downloads a clearly broken guide or channel list, at most once an hour, never while recording, and waits longer each time a fix didn't help.
- **Quieter Family Support for helpers:** no more permanent "Listening for help requests" notification. Requests show within seconds while MKTV is open; when it's closed, MKTV checks about every 15 minutes, so a request may arrive as missed: tap it to ask them to connect again. Want instant alerts with MKTV closed? Turn on "Instant alerts when MKTV is closed" in Family Support (Android then shows its notification).

## v8.49

- **Fixed:** during Family Support, Retry playback and Reconnect stream said "Nothing is playing" while a channel was playing in the Home screen's mini player (phone and TV) or in picture-in-picture. They now restart what's playing there.
- **Clearer Allow Help question:** it now explains both choices. Allow Help: nothing changes unless you say yes. Allow Help and Remote Control: your helper can move around MKTV and run fixes without asking, and sees MKTV's screen with logins and passwords covered.

## v8.48

- **Device Center** (Family Support, for MKTV reps): every trusted device at a glance. Totals for healthy, needs attention, updates and help requests; cards or a compact list; search, sort, filters, household groups and favorites. Each device shows its MKTV version and update status, how old its last report is, and whether it's asking for help or in a session. Nothing old is ever shown as live.
- **Device health sharing** (off until you turn it on, per helper, in Family Support): MKTV now and then sends your helper a short, locked summary: version, guide, channels, playback problems, storage. Never your channels, viewing, provider address, logins or passwords. Turn it off or remove the helper at any time.
- **From a device card:** Request Support Session (they see "Your MKTV rep would like to help you" and choose Allow Help or Not Now), send a troubleshooting tip, suggest an update (Android still asks before installing), and see support history.
- **Optional alerts** for help requests, repeated playback problems, guide problems, low storage or an older version. Choose which ones, set quiet hours, and pick problems only or warnings too. Each problem is told once, and a sleeping TV is never reported as a fault.

## v8.47

- **Get help from MKTV rep with one press.** During a help session, MKTV rep can ask to save your device as trusted (you're always asked). After that, Family Support shows **Get help from MKTV rep**: it calls them straight away, with no number to read out. You still choose Allow Help every time.
- **For the helper:** your phone shows "<device> needs help". Tap it to connect. **Background listening** (on by default, switch in Family Support) hears requests even when MKTV is closed; it keeps a small "Listening for help requests" notification. A request found too late shows as missed.
- Remove a saved helper or device in Family Support at any time.

## v8.46 - 2026-12-19
- **Changed**: With Remote Control on, every fix the MKTV rep picks runs straight away, opening your
  TV service settings included. The rep's list is called "Fixes" while Remote Control is on.
- Logins and passwords stay hidden, and logging out, deleting and MKTV's own pop-up questions
  still ask you first.

## v8.45 - 2026-12-19
- **Changed**: With Remote Control on, the MKTV rep's simple fixes happen without asking you:
  refreshing the guide or channels, retrying or reconnecting playback, the connection test, and
  opening Guide Health or playback settings.
- Anything bigger still asks you first: opening your TV service settings, logging out, deleting,
  resetting, logins, and MKTV's own pop-up questions. Logins and passwords stay hidden.

## v8.44 - 2026-12-19
- **Fixed**: On some car boxes and TV boxes, pressing Back while being helped ended Family Support.
  Back now just goes back; holding it down still ends help on a TV remote.
- **New**: A "Back to MKTV (help stays on)" button on the Family Support screen, for devices with
  no Back key on screen.
- **Fixed**: The helper saw "Guide runs until Jan 21, 1970" for some providers, and the Family
  Support page could slide under the phone's status bar.

## v8.43 - 2026-12-19
- **New**: Remote Control now shows a picture. When you help someone with Remote Control, you see a
  picture of their MKTV screen, about once a second, and can tap a button or row on it to select
  it. The keys and the list still work too.
- Only MKTV is shown, never their other apps, and the video itself is covered. Text boxes, logins,
  passwords and server addresses are covered, and nothing is shown while a login screen or a
  question is open on their screen. Both devices need MKTV 8.43 to see the picture.

## v8.42 - 2026-12-19
- **New**: Interactive Screensaver. When MKTV sits idle it can show a living screen instead of a
  frozen menu: a Smart Dashboard (clock, weather, what's on your favorites, picks for you, Continue
  Watching, sports and scores), a Movie Showcase, Live TV, a photo slideshow or a simple clock.
  Pick one or let them take turns.
- Press any button (or tap) to browse it: Watch Now, Add to Watchlist, Set Reminder or Record. BACK
  takes you straight back to where you were.
- Turn it on in Settings → Interactive Screensaver. It's off until you turn it on, never starts
  while something is playing or while you're being helped, dims itself over time and moves things
  around to protect OLED screens. Weather uses only the town you type in, and your own photos stay
  on this device.

## v8.41 - 2026-12-19
- **Changed**: Family Support now always calls the person helping "MKTV rep", so you'll see "MKTV
  rep would like to help you fix MKTV" and "MKTV rep is helping you". The helper no longer types a
  name.

## v8.40 - 2026-12-19
- **New**: Remote Control in Family Support. When someone helps you, you can choose Allow Help and
  Remote Control, or turn it on later. They see MKTV's screens as text on their device and can move
  around MKTV for you: menus, settings, channels and playback.
- Login screens and passwords stay hidden, and anything like logging out or deleting still asks you
  first. Turn it off at any time on the Family Support screen. On a TV, hold BACK to end help at
  once. Both devices need MKTV 8.40.

## v8.39 - 2026-12-19
- **New**: Family Support. Get help with MKTV from someone you trust, even if they are in another
  house. In Settings, choose Family Support → Get Help, and read the 9-number code to your helper.
  They choose Help Someone and type it in. MKTV asks you first: "Mike would like to help you fix
  MKTV." Allow Help or Decline. You both see the same check number.
- **New**: your helper sees how MKTV is doing (internet, TV service, guide, playback problems) and
  can ask to refresh the guide, retry or reconnect the channel, refresh channels, test the
  connection or open the right settings. Nothing happens unless you say yes on your screen. They
  never see your passwords, your TV service address or what you watch.
- A bar at the top shows while someone is helping you. Either of you can end it at any time, and it
  ends by itself after an hour. Both devices need MKTV 8.39.

## v8.38 - 2026-12-17
- **New**: SELECT ALL and DESELECT ALL in the Smart Channel preview. DESELECT ALL unticks every
  movie so you can tick just the ones you want; then only those play, and new matching movies wait
  for you to tick them. SELECT ALL goes back to playing every match. Ticked and unticked movies
  stay together in the order you sorted them.
- A Smart Channel with ticked-by-hand movies needs MKTV 8.38 on the TV you send it to (an older
  MKTV shows it but plays nothing).

## v8.37 - 2026-12-16
- **Changed**: when you make a Smart Channel, the preview has a tick box on every movie instead of
  a LEAVE OUT button. Select a movie to untick it and keep it off that channel, or select it again
  to tick it. It stays where it is in the list.
- **Changed**: on Movie Channels, ＋ CREATE CHANNEL now sits right next to the ALL tab.

## v8.36 - 2026-12-16
- **New**: Smart Channels. Make one of My Channels from rules instead of picking movies: actors,
  directors, genres, decades or exact years, a minimum rating and words in the title, with any one
  choice in a group enough and every group required. Advanced Filters leave out actors, genres or
  title words and choose which providers to play from. Start from a preset (Actor Spotlight,
  Decade Favorites, Horror Marathon and more) or describe it in your own words; MKTV shows how it
  read your words before using them. The preview shows what matches, sorted your way, and you can
  leave single movies out of that channel.
- **New**: Smart Channels keep themselves up to date. New matching movies join from the next day's
  schedule, so what's on now never changes under you. Actors and directors are learned a limited
  number of movies a day, so actor channels grow over the first days. Nothing is guessed.
- **New**: a channel nothing matches yet is saved switched off, and MKTV tells you when movies
  match. SAVE & SEND TO TV sends the rules; the TV finds its own matches (a TV needs v8.36 to play it).
- **New**: COPY on My Channels makes a copy of any channel to change.

## v8.35 - 2026-12-16
- **New**: Send to TV and SAVE & SEND TO TV work when your phone isn't on the TV's Wi-Fi. The
  channel waits online, locked with your phone and TV's pairing, and appears on the TV the next
  time MKTV is open there. The TV checks every few minutes while MKTV is open. On the same Wi-Fi
  it still goes straight to the TV.

## v8.34 - 2026-12-16
- **Fixed**: an extra provider's movies and series (Settings > Providers) now download on their
  own, so My Channels can use them. Before, they only downloaded after a manual refresh on the
  Providers tab. They download shortly after the app starts, or when you open Movie Channels or
  My Channels, if they're missing or a day old.
- Movie Channels' Refresh button refreshes the extra providers' movies and series too, and says
  for each provider what downloaded or why it didn't.

## v8.33 - 2026-12-16
- **New**: My Channels can play from your extra providers too (Settings > Providers). When you
  pick movies, series or categories, the extra providers' titles are listed too, with the
  provider's name. Title words ("Star Wars") and favorites reach them as well. When both
  providers have the same film, your main provider's copy plays.
- **New**: SAVE & SEND TO TV on the last step of making a channel, when a TV is paired.
- My Channels sent between a phone and a TV with different main providers now arrive: title-word
  and favorites channels as they are, picked titles matched by name. A provider the two share
  (for example the phone's main provider being an extra one on the TV) keeps its exact titles.
- A TV that has forgotten the pairing offers Re-pair TV instead of an error.

## v8.32 - 2026-12-15
- **New**: Play now on Movie Channels. Pick a movie coming up in the guide and press PLAY NOW: it
  starts from the beginning right away and the rest of the channel's schedule moves to follow. The
  movies it skipped aren't lost: they come round again later in the channel's rotation.
- **New**: Start from beginning. The movie on now plays again from its start, and the channel's
  later movies move to follow (in the guide, Quick Peek and search). WATCH LIVE still joins where
  the channel is.
- **New**: In Quick Peek, hold OK (or press and hold) on a channel to start its movie from the
  beginning or play the next one now.
- A schedule change is kept for that channel only (and for your profile), carries on through the
  night and after restarting MKTV, and is only made once the movie really starts. Back to
  schedule in the player puts the channel back on its own times.

## v8.31 - 2026-12-15
- **New**: Send to TV for My Channels. Make a channel on your phone, then press SEND TO TV on its row
  in My Channels: it appears in My Channels on your paired TV straight away, and the TV says so. With
  two or more paired TVs you pick which one.
- **New**: Push to TV and Pull from TV (Paired devices) now carry My Channels too. Channels on only
  one device are kept, and for the same channel the newer edit wins.
- My Channels only travel between devices on the same main provider, because they point at that
  provider's movies. Only the channel's rules travel: never your login or stream addresses.

## v8.30 - 2026-12-15
- **New**: Movie Channel Preferences (⚙ PREFERENCES on Movie Channels, or Settings). Regular Movie
  Channels now play movies from 1980 and newer by default. Pick All years, 1990+, 2000+, 2010+, 2020+
  or your own range, favour decades you like, prefer popular, well-rated or newer movies, set a
  minimum rating, and choose whether movies with no known year or rating may play. Fewer repeats:
  a movie doesn't come back for several days when the channel has enough, and HD/4K copies count
  as one film. Changes start with tomorrow's schedule; Save & apply now changes today's too.
- **New**: Hold a channel in the Movie Channels list to give it its own preferences.
- **New**: Not interested. From the guide, Quick Peek (hold OK), the player or search, leave a movie
  out of your Movie Channels from tomorrow, with Undo. Bring movies back one by one or all at once
  in Movie Channel Preferences. Each profile and provider has its own list.
- **New**: Decade channels (80s, 90s, 2000s, 2010s, 2020s Movies) you can switch on in Movie
  Channel Preferences, under their own Decades tab.
- Christmas, Christmas Classics, the sister channels and your hand-picked My Channels titles stay
  exactly as they were. A My Channel can follow the preferences for its categories, favorites and
  title words (Use Movie Channel Preferences in its Order step).
- **New**: Search finds Movie Channels: the channels by name, and movies on air now or coming up
  today and tomorrow on their real schedules. Pick one to Watch now, Start over, View in Guide or
  mark Not interested. There is a Movie Channels filter, and search never says nothing was found
  while channel schedules are still loading.

## v8.29 - 2026-12-15
- **New**: Start over on every Movie Channel (yours and the built-in ones). Press ⟲ Start over in the
  player and the movie or episode on now plays from its beginning. The rest of that channel moves
  later to match, so the next title starts when this one ends, in the list, the guide and Quick Peek too.
- **New**: Back to schedule puts a started-over channel back on its normal times (it shows once you
  used Start over). Each profile keeps its own.

## v8.28 - 2026-12-15
- **Improved**: Create Channel now lists only US and English movies, series and categories while
  US ONLY is on in Movie Channels (it is on unless you switched it off). Favorites and title words
  on your channels bring in only US and English films too. Titles you picked by hand stay.
- **Improved**: My Channels now sit near the top of the Movie Channels list, right after the holiday
  channels (first when it is not the holiday season). Their numbers stay 1001 and up.

## v8.27 - 2026-12-15
- **New**: My Channels. Make your own Movie Channels from what your provider already has: pick
  movies or series one by one, tick whole categories, use your favorite movies, or match title words
  ("Star Wars", "Harry Potter"). Name it, pick an icon and colour, shuffle it every day or play it
  in your order (series always play their episodes in order), preview what's coming up, and create.
  It plays around the clock like the other Movie Channels.
- **New**: Your channels show in the Movie Channels list, the programme guide, Quick Peek and CH+/-,
  under their own My Channels tab, numbered from 1001 so the built-in channels keep their numbers.
- **New**: Manage them in My Channels: edit, move up or down, turn off or on, or delete. Everything
  works with a remote (no dragging) or by touch. Hold a channel in the list to edit it.
- Each profile and provider has its own channels. Kids profiles never get restricted titles, even
  on a channel made before.

## v8.26 - 2026-12-15
- **Fixed**: Set up with your phone: if the phone lost its connection just as you tapped Send, every
  later try said the TV was already working on it until you scanned the code again. You can now just
  send again.
- **Fixed**: Pressing Connect a second time with the same field left empty or wrong cleared the
  message saying what to fix. It now stays.
- **Fixed**: After first-time setup, if loading movies or series failed, MKTV tries again the next
  time it opens, but gives up after 3 tries instead of asking a provider without movies forever.

## v8.25 - 2026-12-14
- **New**: Easier first-time setup. A welcome screen explains what MKTV needs (the login your TV
  provider sent you) and offers the easy ways in: on a TV, Set up with your phone (scan a code,
  then type or paste the details on your phone); on a phone, Enter or paste login details. Other
  ways (playlist link or file, backup file, receive a cast) fold under Other setup options.
- **New**: Smart Paste. Paste your provider's whole message (or a playlist link with your login in
  it) and MKTV fills in the server, username and password for you to check before connecting.
  It never guesses: anything missing or given twice is left for you to type.
- **New**: The login form only asks for server, username and password, with an example, a
  show-password button and clear messages: wrong password, account expired, server not found, no
  internet and more. The server address works without http://, and what you typed stays put if
  something goes wrong.
- **New**: Setup shows its real steps (connecting, checking your account, loading channels) and
  you can watch as soon as the live channels are in; the guide, movies and series keep loading in
  the background. Watch Live TV, Go to Home or take the tour: the tour no longer pops up by itself,
  and there's no restore-backup question after signing in.
- **Safer**: the phone setup page now expires after 15 minutes, is used up once you're signed in,
  limits tries, and shows on the phone whether the TV signed in.

## v8.24 - 2026-12-13
- **New**: Movie Channels guide. A TV-style programme grid of every Movie Channel, today and
  tomorrow (schedule days run 5 AM to 5 AM), with titles, times, a now-line and genre and US ONLY
  filters. Pick what's on to see it and Watch Now (it joins where the channel is); a later film
  shows when it starts. GUIDE / LIST at the top switches between the guide and the channel list,
  and Movie Channels remembers which you used last. On a remote, Up/Down keep the time and
  Left/Right step through the films, on into tomorrow.

## v8.23 - 2026-12-10
- **New**: Quick Peek on Movie Channels. While a Movie Channel plays, press GUIDE or MENU (or the
  Guide button on screen) to browse every Movie Channel by genre, with what's on now, how long is
  left and what's next, without stopping the movie. OK or a tap changes channel; CH+/- then stays
  in that genre. CHANNELS opens the full Movie Channels list.

## v8.22 - 2026-12-07
- **Fixed**: opening Movie Channels on a Fire Stick closed MKTV and went back to the home screen.
  Fire Sticks run an older Android that was missing a date library Movie Channels needs; MKTV now
  brings its own.

## v8.21 - 2026-12-04
- **Fixed**: a channel whose picture froze while the sound and stream stats looked fine now
  reconnects by itself after about 5 seconds. Some provider streams jump in time, and the picture
  then waited (up to 25 seconds) for the sound to catch up.

## v8.20 - 2026-12-02
- **Added**: a Refresh button at the top of Movie Channels. It downloads your provider's movies and
  series again and rebuilds the channels, so new films (and Christmas Classics) show up straight away.

## v8.19 - 2026-12-02
- **Changed**: Movie Channels no longer ask about subtitles when a film has none. With subtitles
  on and an OpenSubtitles key saved (Settings, Audio & subtitles), the best match loads by itself.
- **Changed**: eight Christmas Classics channels:
  - Classics 1-4: Home Alone 1 & 2, Elf, The Santa Clause 1-3, Christmas Vacation, each on its own rotation.
  - Classics 5-6: Gremlins, Die Hard, Bad Santa, Rudolph, Frosty, A Charlie Brown Christmas.
  - Classics 7: The Grinch, every version.
  - Classics 8: A Christmas Story, Scrooge, The Muppet Christmas Carol, Christmas with the Kranks,
    Santa Claus: The Movie.

## v8.18 - 2026-12-02
- **Changed**: six Christmas Classics channels, each with its own films:
  - Classics 1 and 2: Home Alone 1 & 2, Elf, The Santa Clause 1-3, Christmas Vacation.
  - Classics 3 and 4: Gremlins, Die Hard, Bad Santa, Rudolph, Frosty, A Charlie Brown Christmas.
  - Classics 5: The Grinch, every version.
  - Classics 6: A Christmas Story, Scrooge, The Muppet Christmas Carol, Christmas with the Kranks,
    Santa Claus: The Movie.
  Paired channels play the same films on different rotations.

## v8.17 - 2026-12-01
- **Changed**: Christmas Classics now plays Die Hard and Bad Santa. The Polar Express, Miracle on
  34th Street, It's a Wonderful Life, White Christmas, Holiday Inn, The Nightmare Before Christmas,
  Jingle All the Way, Love Actually, The Holiday, Four Christmases, Fred Claus, Arthur Christmas and
  Klaus moved off it, and so did Scrooged and A Christmas Carol; they still play on the Christmas channel.

## v8.16 - 2026-12-01
- **New**: up to **three Christmas Classics channels** (Christmas Classics, 2 and 3). Same films,
  different rotations: each starts further along the day's line-up, so flipping between them
  lands on a different movie. Fewer channels when your provider has only a few classics.

## v8.15 - 2026-12-01
- **New**: **Christmas Classics** channel in Movie Channels (Nov 1 - Jan 6). It plays only the
  well-known Christmas films your provider has: Home Alone 1 & 2, Elf, The Santa Clause, A
  Christmas Story, Christmas Vacation, The Grinch, The Polar Express, It's a Wonderful Life and more.
  It sits first, in the Christmas tab, next to the Christmas channel that plays everything.
- The Christmas channel now also finds classics whose titles don't say Christmas
  (It's a Wonderful Life, Miracle on 34th Street, Gremlins, Love Actually).

## v8.14 - 2026-12-01
- **New**: **genre tabs** in Movie Channels. A row along the top (All, Christmas, Action,
  Thriller, Horror and the rest your provider has) shows just that genre: its genre channel and
  the movie and series categories with that genre in their name. Channel numbers stay the same.
- Up/Down and CH+/- in the player stay inside the tab you picked from. The tab is remembered.

## v8.13 - 2026-12-01
- **New**: **Genre channels** in Movie Channels: Action, Thriller, Horror, Comedy, Drama, Sci-Fi,
  Crime, Romance, Family & Kids, Animation, Documentary, Western, War, Classics and more. Each one
  plays every film from the matching categories, and a film that's in two of them (an HD and a
  4K copy) plays once. They're listed first.
- **New**: a **Christmas** channel from November 1 to January 6, with holiday films picked out of
  every category by their titles.
- **New**: **US ONLY** at the top of Movie Channels. It's on to start with and keeps just the
  categories your provider tags US or EN. Select it to show every category; Up/Down in the
  player follows the same list.

## v8.12 - 2026-12-01
- **New**: **Movie Channels**. Every movie and series category from your provider becomes a
  channel that's always playing something, like cable movie channels. Pick one and you join the
  film already on, part-way through. Each row shows what's on now, how long is left and what's
  next. Up/Down and CH+/- change channel (on a phone, tap the left or right edge of the screen),
  and the next title starts by itself when one ends. Series channels run marathons of up to six
  episodes in order. Find it in the TV sidebar, or on a phone in the Guide's top row.
- Movie Channels use your main provider's films and their real running times. What you watch
  this way stays out of Continue Watching and Trakt.

## v8.11 - 2026-11-30
- **New**: Sign in without typing. The login screen has **Log in from your phone (no typing)**:
  scan the code with your phone's camera, fill in the server, username and password your
  provider sent you, and tap Send to TV. The TV signs in by itself. Your phone must be on the
  same Wi-Fi.
- **New**: Settings → Providers → **Share login (QR)** shows your login as a code. On a new
  phone or tablet, tap **Scan a login QR from another device** on the login screen and it signs
  straight in. Only show this code to your own devices: it is your login.
- **Changed**: The login screen's scan button only shows on devices with a camera.

## v8.10 - 2026-11-29
- **Fixed**: Adding a provider in Settings → Providers now downloads its channels right away.
  Before, it only saved the login, and the new provider stayed empty until you tapped Refresh
  Channels on its card. A message says when the channels are ready, or why they couldn’t be
  downloaded. It finishes even if you leave Settings.

## v8.09 - 2026-11-28
- **Fixed**: Moving up and down the TV Guide with the remote no longer throws you up to the
  Back button, and stays on the same time. Going down a column of channels keeps you on the
  show airing at that time (say 11:00 PM), and after moving to 8:30 PM it keeps you on 8:30 PM,
  whatever the shows’ lengths. New rows also no longer open at the start of the day.
- **Changed**: Channels with no guide, and holes in a channel’s guide, show a **No listing**
  block you can land on. Press OK on it to watch the channel.

## v8.08 - 2026-11-28
- **New**: No more typing a guide link on the remote. Settings → Providers & Guide → EPG URL →
  **Send a link from your phone** shows a QR code. Scan it with your phone's camera, paste the
  link your provider sent you, and tap Send to TV: MKTV saves it and downloads the guide. Your
  phone must be on the same Wi-Fi. The page only works while the code is on screen.
- **Changed**: The EPG URL section now says that your provider's own guide already loads from
  your login, so most people don't need to add a link at all.

## v8.07 - 2026-11-28
- **Changed**: The What's New popup after an update closes itself after 15 seconds. Its Close
  button counts down (Close 15, 14 …). Press a key on the remote or scroll the notes and it
  stays open until you close it.

## v8.06 - 2026-11-28
- **Fixed**: Casting to a Chromecast no longer freezes and jumps back when the phone's screen
  locks or MKTV goes to the background. The phone passes the video on to the Chromecast, so
  while a cast runs MKTV now keeps the phone's Wi-Fi and processor awake and shows a
  **Casting** notification with a Stop casting button. It lets the phone sleep again when the
  cast ends, fails, or stays paused for 30 minutes, and wakes it up again if you press Play.
- **Fixed**: Ending a cast while you were in another app now brings the picture back on the
  phone when you return to the player.

## v8.05 - 2026-11-25
- **Changed**: Settings is shorter. **Channel tuning engine** replaces four tuning rows with one
  choice: Turbo (fastest, may use a spare provider connection), Standard (recommended, what
  you had before) or Low bandwidth. A mix you set by hand shows as Custom.
- **Changed**: One **Switch to a backup stream on freeze** switch replaces the two backup toggles.
- **Changed**: **Subtitle appearance** is one row that opens a live preview of size, position,
  color, background, bold and outline.
- **Changed**: The automatic guide refresh only fetches favorites whose guide runs out before the
  next refresh; a refresh you start is always full. The "missing only" checkbox is gone.
- **Changed**: Choosing Smart Channels grouping also turns on Combine duplicates.
- **Moved**: Sort channels is now **Channel order** in Personalize MKTV → Remote & Navigation,
  and the open list re-sorts straight away. MultiView left Settings; the Blue button and the
  player menu still open it.
- **Changed**: Clear favorite channels is in a new Reset group under Backup & Updates and asks
  twice before removing anything.

## v8.04 - 2026-11-24
- **Changed**: What's New is easier to read. Each version gets its own section with its date
  and an Installed tag on the one you have. The notes are bigger and lighter, each on its own
  line. After an update, that version's notes show with an All versions button.
  On a remote, Down moves through the notes one at a time.

## v8.03 - 2026-11-23
- **Changed**: The profile avatar on Home and "Who's watching" in Personalize MKTV only show
  once a second profile has been added. Add one from Settings → Personalize → Add profile;
  after that, the same button reads Switch profile.

## v8.02 - 2026-11-23
- **New**: Customize Home is now **Personalize MKTV**, with four tabs. **Layout & Personas**:
  viewing styles, Home's rows, what MKTV opens on, and on TV the mini player, Home tab and
  sidebar. **Look & Feel**: base theme, accent and card size, with a sample card that changes as
  you pick. **Remote & Navigation**: channel numbers, typing a number to tune, and numbering
  your favorites 1, 2, 3. **Accessibility & Profiles**: Senior Mode, text size, banner time,
  the bold focus ring, and switching or editing profiles. Everything is saved as you choose it.
  On a remote, Down goes into a tab and Back returns to the tabs.
- **Changed**: Settings has five sections: Personalize, Playback & Audio, Providers & Guide,
  Devices & Sync, and Backup & Updates (Recordings still opens its own screen). Personalize
  starts with a Personalize MKTV card: open it, jump straight to one of its tabs, or switch
  profile. Guide refresh, hidden channels and the catalog refresh buttons are now under
  Providers & Guide; diagnostics and updates are under Backup & Updates. Settings search finds
  everything in its new place.
- **Fixed**: Switching profile from Settings no longer leaves Settings as the only screen open.

## v8.01 - 2026-11-23
- **New**: Search by channel number. Type digits ("206") in the magnifying-glass search, the
  Live, Categories and Favorites search boxes, or TV search to find channels by the number
  their row shows. The channel with exactly that number comes first, and typing "2" already
  lists 2, 20, 206 and so on. Search results show the number as "CH 206 • ESPN". This follows
  Settings → Channel Numbers: custom numbers first, or the provider's; with 1, 2, 3 numbering
  or numbers off, digits search names only. Other providers' channels are found by name.

## v8.00 - 2026-11-23
- **New**: Search results have a favorite star. Tap it to add a channel, movie or series to
  your favorites (or take it out) without leaving search; a guide programme stars its
  channel. Press and hold a result for Add/Remove from Favorites, Add to Top Favorites
  (channels) and Play or Open. On a TV remote, press Right to reach the star.

## v7.99 - 2026-11-23
- **Fixed**: Switching channels quickly no longer leaves a stream check from the channel you
  left running on and marking that channel as failing.
- **Changed**: Stream checks reuse the app's existing connections (and follow the DNS over HTTPS
  setting) instead of opening a fresh network setup every time.

## v7.98 - 2026-11-22
- **New**: Viewing profiles. Up to 6 people (or rooms) each get their own favorites, watch history
  and progress, recent channels, Home layout and viewing style, sidebar, card size, theme and Top
  Favorites. Switch from the avatar at the top of the TV sidebar or next to the phone's menu
  button. With two or more profiles, MKTV asks "Who's watching?" when it opens (can be turned
  off). Primary keeps everything you had before.
- **New**: Kids profiles hide adult categories, channels, movies and series everywhere (lists,
  search and Home rows), and hide Settings. There are no PINs: anyone can switch profiles.
- **Changed**: Cloud sync and automatic backups use the Primary profile only.

## v7.97 - 2026-11-22
- **New**: Settings → Channel Numbers. Numbering shows your own channel numbers first, then the
  provider's (Custom first, the default), 1, 2, 3… down each list (Sequential), only the
  provider's numbers (Provider), or no numbers (Hidden). Channel lists, Quick Peek and the guide
  show them.
- **New**: Type a channel number on the remote while watching live TV. A "CH 206 _" card shows
  the channel's name as you type; it tunes 1.4 s after the last digit, or at once with OK. Back
  cancels and Delete takes off a digit. Can be turned off in Settings → Channel Numbers.
- **New**: Edit Channel Number in a channel's long-press menu, for any channel on TV and phone
  (Save or Reset to Provider). Giving a number that another channel had moves it.
- **New**: Auto-Number Favorites numbers your favorites 1, 2, 3… in their Favorites order.
- **Fixed**: Your own channel numbers were wiped every time the channel list refreshed. They now
  stay, and backups include them and the numbering settings.

## v7.96 - 2026-11-22
- **New**: Settings → Accessibility → High-Visibility / Senior Mode. One switch makes text 30%
  bigger on every screen, keeps the channel banner up 6.5 s (was 2.5 s) and the player controls
  12 s (was 5 s), puts a bold white focus outline around whatever the remote is on, makes Home's
  cards Expanded and makes buttons easier to tap on phones and car boxes. Switching it off puts it
  all back, including your previous card size.
- **New**: Text size (Standard, Large +15%, Extra Large +30%), Banner time and Bold focus outline
  can also be set on their own. Screens change right away; a playing video keeps playing and picks
  up a new text size the next time it opens.
- **Fixed**: Backups now include the Home card size.

## v7.95 - 2026-11-22
- **New**: Base themes in Settings → Appearance: OLED Pure Black (true black, pixels off on OLED
  screens), Midnight Navy or Charcoal Dark. Every screen switches right away, no restart, and video
  stays black. This replaces the AMOLED black checkbox; OLED Pure Black is the default.
- **New**: Curated accents (Cyber Cyan, Emerald Sport, Neon Amber, Crimson Red, Royal Purple,
  Electric Magenta, Sunset Horizon, Ocean Wave) above the existing colors, and a live preview card
  that shows the theme and accent before you leave Settings.
- **New**: Customize Home → THEME… picks the base theme and a curated accent from Home.

## v7.94 - 2026-11-21
- **New**: Customize Home → SMART ROWS… sets rules for Home's automatic rows. Show or hide all the
  Live TV rows or all the movie and series rows at once, pick 10, 20 or 30 cards per row, hide
  empty rows (on by default, so rows with nothing in them stay off Home), and leave movies and
  episodes watched 90% or more out of Continue Watching (on by default). Reset Home puts these back
  to their defaults.

## v7.93 - 2026-11-21
- **New**: Card size in Customize Home → Card Density & Size. Compact fits more cards on screen,
  Expanded makes cards, text and touch targets bigger (good for car screens and far-away TVs), and
  Standard keeps MKTV's usual look. On a TV, the Movies and Series grids show 6, 5 or 4 posters
  across to match. Reset Home puts it back to Standard.

## v7.92 - 2026-11-20
- **New**: Customize Sidebar (TV). Reorder the TV sidebar and hide entries you don't use, from
  Customize Home → SIDEBAR… or Settings → Display → Customize Sidebar Sections. Settings stays at
  the bottom, and one of Home, Favorites, Guide or Live always stays shown.
- **New**: Viewing styles in Customize Home. One press sets the start screen, Home's rows and, on a
  TV, the sidebar and mini player: Classic Cable Box, Cinema Hub or Sports Bar. Changing anything
  by hand afterwards switches to Custom. Rows you made and your favorites are never touched.

## v7.91 - 2026-11-20
- **New**: TV start screen. Customize Home → START ON can now open MKTV straight into the TV Guide,
  or the last channel full screen (Live TV if nothing was watched yet).
- **New**: Customize Home → HOME TAB hides Home from the TV sidebar; Favorites takes its place.
  Customize Home is also in Settings → Display, so Home can be turned back on.

## v7.90 - 2026-11-20
- **New**: TV Home mini player display. Customize Home → PLAYER picks Hero (the large picture with
  one row under it, as before), Compact (picture and rows half and half) or Off (no picture on Home:
  nothing plays there, the rows fill the screen, and a channel picked on Home opens full screen).

## v7.89 - 2026-11-15
- **Fixed**: Giving a provider a new URL or password in Settings → Providers deleted its favorites and
  recently watched channels, and the favorites of every other provider too. Only a different username
  now counts as a new account, and only that provider's lists are cleared. Editing an extra provider
  also keeps whether it is switched on.

## v7.88 - 2026-11-15
- **Fixed**: After changing a provider in Settings → Providers, Live, categories, Providers and the
  home screen could stay empty for hours (search still worked). Saving a provider now downloads
  its lists again straight away, and MKTV repairs missing channel lists the next time it opens.

## v7.87 - 2026-11-15
- **Fixed**: Changing the main provider's URL in Settings → Providers could seem to do nothing when
  the old server had stalled while sending the channel list: the save waited for that download.
  Saving now stops the old download straight away, and "Saving the new provider…" shows at once.

## v7.86 - 2026-11-11
- **Fixed**: TV / Fire Stick search. The keyboard's Search key now closes the keyboard and puts the
  remote on the first result, so you can pick a movie straight away. This works in Search, and in the
  Movies and Series search boxes. After closing the keyboard with Back, Down goes to the first result.

## v7.85 - 2026-11-09
- **Fixed**: On a phone held upright, tabs switched off in Settings (Providers, Movies, Series, Watching)
  still showed in the tab strip. They are hidden now, as they already were in landscape.

## v7.84 - 2026-11-09
- **Changed**: TV home. Movie and series posters are bigger again. Their title no longer sits under
  them; the poster you're on shows its title next to the row's name instead. The live picture keeps its size.
- **New**: Settings → Display → Show Providers tab. The Providers tab (all your providers in one place) is
  now hidden unless you turn this on. Turn it on if you use more than one provider.

## v7.83 - 2026-11-08
- **Changed**: TV home. The live picture is bigger again, with much less empty space under the row of cards.
  Movie and series posters on the TV home are smaller so every row fits. The phone is unchanged.

## v7.82 - 2026-11-08
- **Changed**: TV home. The live picture is bigger, with one row of cards under it. Press Down or Up to
  move to the next row; it slides into place. Press Up from the first row to go to the live picture.
  Cards on the TV home are a little smaller. The phone is unchanged.

## v7.81 - 2026-11-08
- **New**: Recent Channels. During live TV, tap the new Recents button (the clock with an arrow) or hold
  OK on the remote. A strip slides up with the last 5 channels you watched, with what's on now. Pick
  one to jump straight to it. Pressing LAST twice quickly opens it too.
- **Changed**: On live TV, a quick press of OK now shows the controls when you let go of the button.

## v7.80 - 2026-11-08
- **Fixed**: On live TV with replay on, tapping Left now opens the mini guide instead of going back
  10 seconds. Hold Left to go back 30 seconds. Right still goes forward 10 seconds.

## v7.79 - 2026-11-08
- **New**: Quick Bar. On live TV, press Left on the remote to open the mini guide. You no longer need a
  GUIDE or MENU key. On a phone, swipe right from near the left edge. With replay controls on, Left still
  goes back 10 seconds.
- **New**: Voice search. Search has a mic button: say a channel, show, movie or series, and it searches
  right away. The remote's search key works there too. The button is hidden on devices without voice input.

## v7.78 - 2026-11-08
- **Fixed**: The login screen on a TV or Fire Stick. The whole form now scrolls, so the remote can reach
  every field and button, including the ones below Connect. The item you're on has a bold blue highlight.
- **Fixed**: Field labels such as Server URL and Password are now easy to read on the login screen.

## v7.77 - 2026-11-07
- **New**: Play on TV. On a phone, a movie or episode page has a Play on TV button, and a channel's
  long-press menu has Play on TV. It starts playing on your paired MKTV TV. With more than one TV
  paired, you pick which one.
- **New**: Sync favorites over Wi-Fi. Settings can push your favorites and settings to a paired TV, or pull
  them from it, without the cloud. No provider logins are sent. If the TV uses a different provider,
  channels are matched by exact name.
- **New**: Cast picker. Cast to a Device now lists your paired TVs, with a small remote for the TV that's
  playing.

## v7.76 - 2026-10-29
- **New**: Top Favorites, a row of channels you pick, first on Home. Hold OK on a channel (long-press on a
  phone) and choose Add to Top Favorites. Each card shows what's on now and what's next. It's separate from
  your regular Favorites, works across all your providers, and stays hidden until you add a channel.
- **New**: Reorder Top Favorites with Move left/right on the row, or in Edit Top Favorites (drag on a phone).
  Choose Order > Most watched to rank them by how long you've watched each over 30 days; quick flicks past a
  channel don't count, and Manual brings your own order back.
- **New**: Customize Home can move or hide the Top Favorites row, change its order, and pick its channels.

## v7.75 - 2026-10-28
- **New**: Live scores. The Sports screen shows the score of each game that has started, with close games
  first. In the player, the score of the game you're watching sits in the bottom-left corner, and a heads-up
  appears when another game is close late. Turn both off in Settings > Live scores. Scores come from ESPN's
  public scoreboards; nothing of yours is sent.
- **New**: Sports Now search: type a team, league or channel to filter the games.
- **New**: Picking a game in Sports Now plays it in a mini player and keeps you on the list, so you can try
  another if it's the wrong one. Pick it again (or the picture, or Full screen) for full screen; Back keeps it
  playing on Home.
- **Improved**: Sports Now marks likely replays, says when the guide is too old to show today's games, and
  finds midweek college games.
- **New**: Watch stats (Settings > Watch stats): hours of live TV this week and over 30 days, a 14-day chart,
  your most-watched channels, and channels that keep dropping or stalling.
- **Improved**: The Sports screen finds games it used to miss: Monday, Sunday and Thursday Night Football,
  the World Series and postseason, Champions League, boxing, IndyCar, LPGA, tennis, and titles that only
  name the teams. College baseball and hockey get their own sections.
- **Fixed**: Series Recording: a booked episode the guide drops waits for your OK instead of recording
  whatever replaced it; changing a series' channel rebooks its upcoming episodes; back-to-back recordings
  no longer count as a conflict; retrying a cancelled episode works.
- **Fixed**: TV home screen: cards you removed stay removed after the 7.72 update, and older shows you're
  partway through can appear in Continue Watching again.

## v7.74 - 2026-10-27
- **New**: Android TV home-screen cards now show posters and channel logos. MKTV fetches them itself, so
  your provider links never leave the app.
- **Fixed**: On the Shield, leaving Customize Home returns focus to its button instead of losing it.
- **Improved**: Customize Home on TV starts with DONE selected.

## v7.73 - 2026-10-26
- **New**: Customize Home (button at the bottom of Home). Reorder, hide or show sections, add your own rows,
  and choose which screen MKTV opens on. Phone/tablet and TV keep separate layouts. Works with touch and the remote.
- **Fixed**: Build checks for the Android TV home-screen rows.

## v7.72 - 2026-10-24
- **New**: Android TV Home Integration (Settings): unfinished movies and episodes, the next episode of a
  series you are watching, favorite channels and recent recordings can appear on the Android TV home screen and
  open straight to the right spot. Google TV may not show Watch Next cards for apps it has not approved.

## v7.71 - 2026-10-23
- **New**: Series Recording. In the TV Guide, Record Options can record this episode, all episodes, or new
  episodes only, with start/end padding, keep-last-3/5/10, a priority, and a stop-when-storage-is-low option.
  Episodes are scheduled automatically as the guide updates, without duplicates after a refresh or restart.
- **New**: Series Recording Manager (Recordings > Series): series, upcoming, completed and failed episodes,
  free space, pause/resume/edit/cancel. Cancelling a series keeps the recordings you already have.
- **New**: Recording Conflicts: overlaps beyond your provider's connection count are shown for you to decide;
  existing recordings are never dropped automatically. A recording that needs a decision at start time is
  held with a notification.
- **New**: Protect any recording from automatic cleanup.
- **Note**: Episodes the guide cannot identify (no episode numbers) or whose new/rerun status is unknown
  ask for confirmation instead of being guessed.

## v7.70 - 2026-10-23
- **New**: Multi-View opens in a standard 1×2 layout, with two equal side-by-side channels. Four tiles remain available on capable devices.
- **New**: Choose a primary-provider channel in one tile and a secondary-provider channel in another. Saved layouts retain provider/channel pairs, tile arrangement, selection, and mute state.
- **Improved**: Independent tile recovery with bounded retries, approved Smart Channel backups, cancellation of stale requests, and exclusive audio.
- **Improved**: Provider connection checks, conservative decoder/memory limits, and lifecycle cleanup. Swap or enlarge tiles using touch or remote controls.
- **Validation**: 719 unit tests and debug/release builds passed for the core implementation; the 1×2 follow-up passed a debug build. Physical-device playback and resource measurements remain pending. The automated Codex reviewer was unavailable because its configured model was rejected by CLI authentication.

## v7.69 - 2026-10-23
- **New**: Turbo Tune in Settings: Off, Automatic (recommended), and Performance.
- **Improved**: Immediate channel feedback and safer rapid channel surfing, with late channel and Recall requests cancelled before they can reopen an old stream.
- **Improved**: Reduced initial buffering for ordinary direct Live TV. Extra Buffering, Sports Mode, Timeshift, and rebuffer recovery retain their existing buffer profiles.
- **New**: Performance mode can prepare one nearby HLS/TS channel when memory and known provider connection capacity allow it. Automatic opens no speculative feeds.
- **Validation**: Debug and release builds and 709 unit tests passed before version packaging. Live device speed and resource improvements have not been measured; automated review was unavailable.

## v7.68 - 2026-10-23
- **New**: Smart Channels (Settings > Stream & EPG). The same channel from several providers can show as
  one entry when their guide ids prove it is the same feed. Copies that only share a name (HD/FHD, East,
  local stations) are only suggested; you approve them in Manage Smart Channels. Ungroup any time;
  your channels, favorites, guide and recordings stay as they are.
- **New**: Automatic backup for grouped channels: when a source fails past the usual reconnects, MKTV
  switches to another approved source and says so. No loops, and not while you are rewound in Timeshift.
- **New**: Preferred source per channel, and All Sources shows each source's real health and start time.

## v7.67 - 2026-10-22
- **New**: Commercials on a finished recording. The seek bar shades them, Skip Commercial jumps to the end of a confirmed break, and Undo puts you back.
- **New**: Recordings > Commercials can look for breaks, or you can mark, edit, confirm, or reject them yourself. A suggestion is not skipped until you confirm it. Automatic skip stays off until you turn it on, and it only uses confirmed markers.
- **Note**: The recording file is left as it is. Detection can miss or mislabel a break.

## v7.66 - 2026-10-22
- **Fixed**: Send to TV / phone: the device you sent from stays paused even if Android rebuilds its player
  at that moment (and an Up Next countdown there is stopped), so the two devices never both play.

## v7.65 - 2026-10-21
- **Fixed**: Send to TV / phone after pairing a phone with the same TV again.
- **Fixed**: The device you sent from no longer starts playing again by itself (live channels with
  timeshift, Up Next, coming back to the app, the screen being recreated).
- **Fixed**: Cancelling just as the other device starts now ends with one device playing, not two; a
  player you put away before the transfer finished no longer leaves the sender paused.
- **Fixed**: Titles with accents, channels from another provider, and the main provider's movies opened
  from All Providers are found and can be sent. A chosen provider stays chosen if you reorder providers.

## v7.64 - 2026-10-21
- **New**: Send to TV / Send to phone (player). Carry on watching a movie, episode or live channel on
  your other MKTV device on the home network. The other device plays it with its own provider, from
  about the same spot (live channels start at the live picture), after you accept there. This device
  keeps playing until the other one really plays, then pauses; if anything fails it just carries on.
- **New**: Settings > Sync > Paired MKTV devices: see which TVs and phones are paired and which answer
  now, and forget one (it also stops working as the remote). Pair from the phone: Remote > pick your TV.
- **Note**: The phone receives while MKTV is open on it. Recordings and replays stay on their device.

## v7.63 - 2026-10-21
- **New**: Audio & subtitle sync (player > Audio · CC > Audio & subtitle sync). Move the sound or
  the subtitles up to 10 seconds either way, in 50, 100 or 500 ms steps, and see the change as it
  plays. Subtitles can go earlier as well as later, whatever their format, captions included.
- **New**: Sound timing now works for movies, episodes and recordings too, not just live channels.
  It is unavailable only while the picture is really tunneled, and the panel says why.
- **New**: Save for this channel / movie / episode / recording. Unsaved changes last until you close
  the app; Use saved and Reset both undo them. Your existing channel Sound timing carries over.
- **New**: The panel sits at the top so subtitles stay in view; Move down puts it at the bottom
  for captions shown at the top. Remote: Up/Down picks, Left/Right adjusts, OK changes the step.

## v7.62 - 2026-10-21
- **New**: EPG Health (Settings > Guide > EPG Health — fix my guide). Checks the guide already on
  the device and shows its coverage, channels without listings (and whether any guide has them),
  stale listings, channels that seem to get another feed's listings (East/West, local stations,
  ESPN vs ESPN2), and times that look off compared with the provider's own guide.
- **New**: Fix a channel's guide: choose its guide channel from suggestions or a search of every
  guide channel your guides list, with the next programs shown so feeds can be told apart, or move
  its times. Corrections stay through refreshes and show in the TV guide, Quick Peek and the
  player; "Restore automatic matching" undoes them.
- **New**: Apply safe matches: only exact guide-ID or single same-name matches are applied for
  you; possible and ambiguous ones wait for you to choose.

## v7.61 - 2026-10-20
- **Improved**: Sound timing for a live channel now goes to 10 seconds (it stopped at 2).
  Half-second steps sit beside the 50 ms steps. A delay already saved for that channel stays.

## v7.60 - 2026-10-20
- **Improved**: Seek preview pictures match where the movie starts. Pictures are now at most
  10 seconds apart (60 before), and a jump with a picture showing lands exactly on that
  picture's frame. Starting there is usually quicker, too.

## v7.59 - 2026-10-19
- **Fixed**: Seek preview pictures for provider movies in MKV files. Android's built-in frame
  grabber can't jump around inside many provider MKVs, so pictures now come from the same
  Media3 reader the player uses. Downloads are still read in bounded pieces with a per-movie
  limit, and stop on a jump.

## v7.58 - 2026-10-19
- **Fixed**: Seek preview pictures from slow providers. Opening a provider movie for pictures
  (reading its index) now carries on past a jump, so it happens once per movie rather than
  starting over at every press.
- **New**: Settings shows a "Last try" line under Pictures on one-stream accounts, saying how
  the last provider picture went (timing, size, and why it failed), to help track down problems.

## v7.57 - 2026-10-19
- **Fixed**: Seek preview pictures from slow providers. After the last Left/Right press, the
  jump now waits for a picture that is still loading (up to 6 seconds), shows it for a moment,
  then jumps. Before, the jump came at 2 seconds and cancelled the picture. Provider movies also
  get more time before pictures are given up on.

## v7.56 - 2026-10-19
- **Fixed**: Seek preview pictures on phones. Provider movies are read in small bounded pieces,
  so a picture arrives in about a second instead of timing out, and films saved on the device
  always get pictures.
- **New (experimental)**: Settings > Pictures on one-stream accounts. Provider movies get
  pictures even when your account allows one stream, over a brief second connection. If the
  movie errors or stalls soon after a picture, pictures stop for that video and a message says so.

## v7.55 - 2026-10-19
- **New**: Seek preview. In a movie, episode or recording, Left and Right (or dragging the
  bar) choose where to jump, shown with its time over the bar, and a picture for recordings
  and downloaded films. OK, Play/Pause or a two-second pause jumps there; Back stays put.
  Presses speed up the longer you keep going. Settings > Seek preview pictures turns the
  pictures off.

## v7.54 - 2026-10-18
- **Improved**: Mosaic's channel picker searches every provider. It still opens on your
  favorites; type two or more letters to search all channels on your main provider and
  every provider that's switched on, with matching favorites listed first.

## v7.53 - 2026-10-18
- **New**: Quick Peek, a mini guide over live TV. Press MENU on the remote (or the guide
  button in the player's controls) while a channel plays. It lists what's on now with time
  left, what's next, and the highlighted show's details, while the picture keeps playing.
  Up and Down browse, Left and Right change list (Favorites, this channel's category, All
  channels, the rest), OK watches, Back closes. GUIDE in the panel opens the full guide.
  It replaces the Quick Zap strip.

## v7.52 - 2026-10-18
- **Fixed**: A channel's sound timing stays with that channel when you add or remove a
  provider, including a pasted playlist. It is cleared when a different account takes
  over a provider's slot. The Sound timing choices now show in the Audio · CC menu.

## v7.51 - 2026-10-17
- **New**: Sound timing for a live channel. While it is playing, open Audio · CC and
  choose Sound timing, then Earlier, Later, or Reset. MKTV remembers it for that
  channel, including a replay. Another provider's copy of the channel is separate.
  Movies, episodes, and recordings stay as they are. Tunneled playback ignores it.

## v7.50 - 2026-10-17
- **New**: Subtitles for a movie or episode that has none. MKTV offers to search
  OpenSubtitles or open a subtitle file on this device. Add a free OpenSubtitles key
  in Settings, under Audio & subtitles. The key stays on this device.

## v7.49 - 2026-10-17
- **New**: Catch-up on every provider. Replays, Start Over and "catch up from the start" now
  work on your other providers' channels too, wherever that provider keeps an archive, in the
  guide, the player and search. Each other provider's archive is learned on its next channel
  refresh (Settings > Providers > refresh, or the automatic refresh).

## v7.48 - 2026-10-17
- **New**: Game alerts. When a game with one of your favorite teams starts, MKTV sends a
  notification; tap Watch to open it on the best feed (your preferred network first). Pick your
  teams in Settings > Favorite teams; turn alerts off with Settings > Game alerts.

## v7.47 - 2026-10-17
- **New**: Sports Hub. On the Sports screen, each game now opens on the feed that plays best
  for you. Hold a game for Game View: every channel and provider carrying it with its quality
  and rating, so you can pick any one; "Prefer a network" so, say, NBA games always open on
  ESPN; and "Watch live games in Mosaic" to put the games on now side by side.

## v7.46 - 2026-10-17
- **Improved**: Dolby Vision on a TV or screen that cannot show Dolby Vision now plays the
  ordinary HDR10 (or HLG/SDR) picture underneath it automatically, instead of failing or
  looking wrong. Dolby Vision TVs keep Dolby Vision.
- **Fixed**: the Dolby Vision fallback setting (was "DV7 to HEVC fallback") no longer turns
  Dolby Vision profile 5 purple and green; that profile always plays as Dolby Vision.

## v7.45 - 2026-10-17
- **New**: On Android TV and Google TV, movies and episodes you have started now appear in the
  home screen's Watch Next row with how far you got. Pick one to open it in MKTV and carry on.
  Cards only work for the account you are signed in to, and logging out removes them.

## v7.44 - 2026-10-17
- **New**: One row per channel. When a category has the same channel more than once ("ESPN",
  "ESPN HD", "ESPN FHD"), MKTV shows it once, plays the copy that has worked best for you,
  and marks the row "+2" for the other copies. Long-press and pick All Sources to see or play
  any copy. Turn it off in Settings > Network > Combine duplicate channels.
- **Fixed**: channels named in non-Latin scripts, and channels whose names differ only by a "+"
  (ESPN and ESPN+, or a channel and its "+1" version), are no longer treated as the same
  channel when MKTV picks a backup or a failover.

## v7.43 - 2026-10-17
- **New**: Faster channel changes. When your account has a spare connection, MKTV quietly
  prepares the next and previous channel while you watch, so CH+ and CH- start almost
  instantly. It never uses a connection your account needs, and a prepared channel older than
  30 seconds is thrown away rather than shown late.
- **New**: Picture setting (Settings): Auto, Sports, Movie or Standard. On TVs that support it,
  Auto picks the sports picture for a live game and the movie picture for a film.
- **Improved**: Search puts the copy of a channel that plays best first and shows its quality
  and rating, like All Sources.

## v7.42 - 2026-10-16
- **New**: Match frame rate. Movies, series, replays and recordings now switch your TV to the
  video's own rate (24 Hz for films, 50 Hz for European TV) for smoother motion, where the TV
  supports it, and switch back when you leave. Choose Off, Movies & series (the default), or
  Everything, which includes live TV, in Settings next to Sports mode. Some TVs go black for a
  moment while they switch.

## v7.41 - 2026-10-16
- **New**: Provider Health (Settings) now covers every provider, not just the main one: whether
  it is answering and how fast, how often its channels start, how quickly they tune and how
  often they stall, failures in the last 24 hours, when its channel list was last refreshed,
  and how far ahead its guide runs.
- **New**: All Sources. Long-press a channel and pick All Sources to see every copy of it on all
  your providers, best first, with the provider, quality (HD, FHD, 4K) and a rating (Excellent,
  Good, Fair, Poor, or New for a copy you have not watched). Pick one to play that copy.
- **Fixed**: channels you hid on an added provider are no longer chosen as a backup feed, and
  channels named in non-Latin scripts now find their own copies on other providers.

## v7.40 - 2026-10-16
- **New**: Multi-View and Mosaic tiles fix themselves. A tile that errors, stays stuck
  buffering for 12 seconds, or whose picture freezes is reloaded on its own, without
  disturbing the other tiles, and shows "Reconnecting" while it does. If it keeps failing, it
  moves to the best backup copy of that channel (unless Automatic backup feed is off).
- **New**: Saved Mosaic layouts. Tap Layouts to save the current grid and its channels under a
  name like "NFL Sunday", open it again later, or delete it. Mosaic opens on the layout you
  used last.
- **Fixed**: changing a Mosaic tile's channel several times no longer reports each error once
  for every channel it ever showed.

## v7.39 - 2026-10-16
- **New**: Automatic backup feed. When a live channel stalls three times in two minutes,
  MKTV switches to the best other copy of that channel, on any of your providers, and shows
  "Switched to backup feed". It will not switch while you are paused or rewound, in a watch
  party, or while casting. Turn it off in Settings > Network > Automatic backup feed.
- **Improved**: MKTV now remembers how well each provider's copy of a channel plays (how often
  it starts, how fast, and how often it stalls) and uses that to pick the best copy whenever it
  has to switch, including when a channel fails outright.
- **Fixed**: after switching to another provider's copy of a channel, channel up/down keeps
  working, and channels from added providers find their backups by name.

## v7.38 - 2026-10-15
- **Fixed**: the v7.35 Chromecast lip-sync fix now applies only to channels known to use the
  stream format it describes, including your main provider. Channels from added providers
  are left for the Chromecast to detect, since they may be packaged differently.

## v7.37 - 2026-10-15
- **Fixed**: live TV buffered more often since v7.34. With Pause and rewind live TV on, playback
  started and resumed with only about a second and a half in hand, so any network hiccup
  froze the picture. It now keeps 10 seconds (15 with Extra buffering) like before. Sports
  Mode still stays close to live.

## v7.36 - 2026-10-15
- **Improved**: Playback uses a newer engine. A live stream that offers a backup address can
  switch to it when the first one fails to load.

## v7.35 - 2026-10-14
- **Fixed**: when casting a live channel to a Chromecast or Google TV, voices could be slightly
  out of step with mouths for the whole cast. MKTV now tells the Chromecast how the stream is
  packaged, so it no longer has to guess.

## v7.34 - 2026-10-14
- **New**: Pause and rewind live TV. The buffer shortens itself when storage is low. The
  default is 30 minutes. Off leaves live playback as it was.
- **New**: Sports Mode uses a shorter buffer for games, or for every live channel. Off
  leaves playback as it is. Go Live, instant replay, a score only when the guide title
  already has one, favorite-team shortcuts, and frame-rate matching.
- **New**: When the guide says a show started 35 minutes ago and the provider supports
  catch-up, the player offers Watch Live or Start From Beginning.

## v7.33 - 2026-10-14
- **New**: Home keeps your live channel playing at the top, with rows under it: Continue
  Watching, On Now, Favorite Channels, Recently Watched, Starting Soon, New Episodes,
  Recordings, and Recommended. A row only appears when it has something to show.
- On a phone, open the HOME tab. On Android TV and the car box, open HOME in the side menu.

## v7.32 - 2026-10-14
- **New**: one search for everything, on all your providers at once — live channels, the guide
  (on now, upcoming, and catch-up you can still replay), movies, series, episodes and your
  recordings, closest match first, with filters for each kind. Find an episode by adding it to
  the series name: "breaking bad s5e14", or words from its title. Open it from the search
  button on phones and tablets, SEARCH ALL in the landscape menu, or SEARCH in the Android TV
  menu.
- Picking a channel or a show that's on plays it; a replay opens in the player; an upcoming
  show offers Remind me, Record or Watch the channel now.

## v7.31 - 2026-10-13
- **Fixed**: casting a channel to a Chromecast or Google TV could stay on the loading screen and
  never play, when the phone also had mobile data on. MKTV now sends the Chromecast to the
  phone's address on the same Wi-Fi network.
- **Improved**: when a cast doesn't start, the phone now says why — the TV couldn't reach the
  phone, your provider refused or didn't answer, or the TV couldn't play the channel — instead
  of leaving the TV loading.

## v7.30 - 2026-10-13
- **Improved**: Movies search on Android TV (Shield) now searches every provider at once —
  results from your other providers show the provider's name under the title — and puts the
  closest title first instead of A–Z.
- **Fixed**: Movies search on Android TV found little or nothing while a large catalog was still
  loading, and could take minutes to update after the full catalog arrived. Results now appear
  within about a second, and titles typed with their words joined ("spiderman", "antman") are
  found too.

## v7.29 - 2026-10-13
- **New**: **Guide** on the phone remote opens MKTV's guide on the TV, from whatever MKTV screen
  is showing (the player or Settings close first). Update MKTV on the Shield for this.

## v7.28 - 2026-10-12
- **Fixed**: the phone remote's **Power** button kept asking for a new code on the TV instead of
  turning the Shield off. The phone now talks to the Shield directly. Update MKTV on both the
  phone and the Shield, then press Power: the Shield shows a code one last time — type it on the
  phone, and from then on Power just turns the Shield off.
- **New**: Power on the phone remote also turns the Shield back on when it is asleep (and the TV
  with it when the Shield's HDMI power control is on). The Shield needs to be asleep, not
  unplugged, and on the same network as the phone.

## v7.27 - 2026-10-12
- **New**: the phone remote has a **Power** button that turns the Shield off, the same as its own
  power button (the TV goes off with it when the Shield's HDMI power control is on). The first
  time, the Shield shows a 6-character code — type it on the phone once and it's remembered.
- **New**: **Full screen** on the phone remote hides MKTV's menus on the TV so the video fills it.
- **Changed**: on the phone remote, favorites start closed so the buttons have the whole screen;
  tap Favorites to show them.

## v7.26 - 2026-10-12
- **Fixed**: refreshing Movies or Series on a very large catalog (100,000+ titles) could crash
  MKTV when your provider had removed titles, and could use so much memory that the app was
  closed. It now refreshes without crashing and uses a fraction of the memory.
- **Fixed**: if your provider briefly sends an empty movie or series list (during an outage or
  maintenance), MKTV keeps your current list instead of emptying it, and tells you so.
- **Fixed**: on Android TV boxes, logging in now opens the TV home screen straight away instead
  of the phone layout, and the feature tour can be closed with the remote (Skip, Next, or Back).
- **Changed**: debug reports from Settings now go through MKTV's own server. Reports sent from
  older versions will no longer arrive.
- **Improved**: steadier everyday use — MKTV opens faster (no fixed 4-second splash), the home
  screen widget no longer leaks memory, background guide refresh and clean-ups are scheduled
  once instead of from several screens (and the automatic guide refresh now follows your "Only
  refresh channels missing guide data" setting), a damaged settings file is reset instead of crashing,
  the mini player stops streaming when you leave the app, and screen readers now name every
  icon button.

## v7.25 - 2026-10-11
- **Fixed**: cloud sync. Pushing your library now replaces the saved copy instead of
  merging into it. A field left behind by an older sync could make every later sync
  fail, and that leftover is no longer kept. Favorites, folders, and watch progress
  still sync as before.

## v7.24 - 2026-10-10
- **Fixed**: MKTV favorites on the Android TV home screen now play. Tapping one used to open MKTV
  and play nothing for most providers. Each card is now tied to the provider account it was made
  for, so after switching provider it can never play a different channel that happens to share
  its number — it tells you instead, and the row is rebuilt. Cards made by older versions ask you
  to pick the channel once more. The row now holds every favorite (not just the category you were
  in), clears when you remove your last favorite, and tapping a card while a channel is playing
  no longer stacks a second home screen. Devices without a TV home screen skip it.
- **Fixed**: refreshing movies and series is safer. Only one refresh of each runs at a time; a
  newer one or a provider switch replaces an older one instead of the two overwriting each other,
  and a replaced refresh no longer shows "Failed". Titles your provider no longer lists are now
  removed — except ones you favorited, started, hid, or have watched episodes of, which are kept
  in case they come back.

## v7.23 - 2026-10-10
- **Fixed**: scheduled recordings and guide reminders now survive a restart. Restarting the
  device used to silently cancel every scheduled recording and reminder. MKTV now sets them again
  after a restart or an update. If the device was off when a recording should have started, it
  records what is left of the show; if the show is over by then, it is marked "Missed" and you
  get a notification.
- **Fixed**: on newer Android phones, a scheduled recording could crash the app or never start
  if MKTV wasn't allowed to set alarms. Now, if Android won't let the recording start on its own,
  you get a "Recording not started" notification: tap it and MKTV records the rest. For the
  most reliable recordings, allow MKTV under Settings → Apps → MKTV → Alarms & reminders.
- **Fixed**: Android 15 only allows about 6 hours of background recording a day. When that runs
  out, the recording now stops and keeps what it recorded (with a notification) instead of the
  app crashing and the recording being lost. Opening MKTV resets the limit.
- **Fixed**: if the stream drops partway through, the part already recorded is now kept instead
  of the whole recording being thrown away. A recording interrupted by Android closing the app
  carries on into the same file.
- **Fixed**: two recordings at the same time — when the shorter one finished, it could stop
  the longer one too.
- **Fixed**: a reminder could go off twice.

## v7.22 - 2026-10-09
- **Fixed**: a failed guide download no longer wipes your guide. MKTV used to delete the whole
  guide before downloading the new one, so if your provider's guide was down, timed out, sent an
  error page or a broken file, you were left with no guide at all. Now the new guide is downloaded
  and checked first, and only swapped in once it's complete; if anything goes wrong — including
  closing the app or switching provider part-way — you keep the guide you had. If only one of
  several guide sources fails, the channels the others covered still update.
- **Faster**: the guide is quicker to read. What's on now and next, a channel's schedule, your
  favorites' guide lines and other providers' guides are looked up directly instead of searching
  the whole guide (much faster on large guides). The first time MKTV opens after this update it
  builds that lookup once, which can take a few seconds on a very large guide.

## v7.21 - 2026-10-09
- **Faster**: refreshing big channel, movie and series lists no longer freezes the screen. MKTV
  used to sort through the whole list on the screen's own thread after downloading it — tens of
  thousands of channels or 100,000+ movies at a time — which could make the app stutter or stop
  responding while a refresh ran (on login, at startup, from Settings, and for every provider).
  That work now happens in the background, and the app stays responsive. M3U playlists load the
  same way.
- **Fixed**: leaving a screen or stopping a refresh part-way no longer counts as a failed
  download. A stopped refresh used to carry on as if the provider had failed — it could show an
  error, try again, or save half-finished results. Now it simply stops. Real problems (no internet,
  the server timing out, a wrong login) are reported exactly as before.

## v7.20 - 2026-10-09
- **Security**: casting to a Chromecast is locked down. While you cast, the phone serves the
  stream to the Chromecast over your Wi-Fi — and until now anything else on that Wi-Fi could ask
  it for other files too (including the one holding your provider login) or use it to reach other
  devices on your network. Now each cast gets its own secret key, the phone serves only what you're
  casting, and it refuses everything else. Casting works as before.
- **Security**: MKTV no longer writes your provider login into the device's system log. Every
  request to your provider — and every piece of a stream — used to be logged with your username
  and password in it, where other tools with log access could read them.

## v7.19 - 2026-10-09
- **Changed**: the **phone remote** now looks like the Shield remote: a round arrow pad with OK in
  the middle, round Back, Home and Play / Pause buttons, and CH and VOL rockers on either side of
  Guide, Last and Mute. Your channels are at the top and the buttons at the bottom (side by side
  when the phone is turned sideways).
- **New**: **volume** from the phone remote. VOL + / − and Mute change the Shield's volume, and the
  phone shows the new level. If the Shield is set to a fixed volume (some setups leave volume to the
  TV over HDMI), apps can't change it, and the phone says so — use the TV's remote for volume then.
- **New**: **Home** on the phone remote goes back to MKTV's home screen from anywhere in the app.
- **New**: the phone remote's channel list shows the **guide**: what's on now with the minutes
  left and a progress bar, and what's on next. It updates every minute.
- **Fixed**: the TV and phone home screens asked your provider for guide data far too often — up to
  50 requests every 30 seconds on the Shield, every minute on the phone (even in the background),
  and again for every list change, with old requests never stopped. Guide times and progress now
  update from the guide already stored; your provider is only asked for channels whose guide has
  run out, at most every 30 minutes each, and nothing is fetched while MKTV is in the background.
  This should help with provider rate limits and the Shield freezing.

## v7.18 - 2026-10-08
- **New**: **Phone remote**. Your phone can now control MKTV on the Shield over your home Wi-Fi.
  On the phone, tap the new remote button at the top of the Home screen. It finds the Shield by
  itself, as long as MKTV is open on it. The first time, the phone and the Shield each show a
  6-digit number. If they match, choose **Pair** on the Shield with its remote. After that the
  phone has the Shield remote's buttons: arrows, OK, Back,
  CH + / CH −, Last, Guide and Play / Pause. They work on every MKTV screen, menus and pop-ups
  included. Below the buttons are your favorites and a search box. Tap a channel and the Shield
  puts it on full screen, playing from the Shield's own provider. If the Wi-Fi network hides the
  Shield, choose **Type the TV's address…** and enter the Shield's IP address.
- **New**: the TV player's dedicated **CH + / CH −** keys now change channels even while the
  controls are open.

## v7.17 - 2026-10-08
- **Changed**: with **Show USA channels only** on, MKTV now downloads and keeps only the US
  channels, for your main provider and your other providers. Before, it loaded every channel
  worldwide (about 57,000) and just hid the rest. Startup, the guide, search, Sports Now and voice
  tune all work on far fewer channels, which makes the biggest difference on the Shield. Channels
  you've favorited, hidden or watched are kept whatever their category, so nothing you set up is
  lost. The first
  start after updating reloads the lists once. Turning the setting off downloads the full lists
  again.

## v7.16 - 2026-10-07
- **Fixed**: opening the guide could crash the app on the Shield (Android 11) when lots of "guide
  changes" were waiting to be shown.
- **Fixed**: "Guide Changes — Favorites" counted every show that had already aired as "pulled
  from the schedule", and a change of guide source as hundreds of changes. Only shows still to
  come count now, and a wholesale guide switch isn't reported. The old pile of bogus changes is
  cleared the next time you open the guide.

## v7.15 - 2026-10-07
- **New**: Skip break in recordings. After a recording finishes, MKTV listens through it for
  commercial breaks: the short silences between ads, spaced at ad lengths. When you play the
  recording, a **Skip break** button appears while you're in one. Tap it, or press OK on a remote,
  to jump to the end of the break. Recordings you already have are checked the first time you play
  them. It's a best guess: channels that don't leave silences between ads won't get the button.

## v7.14 - 2026-10-07
- **New**: Voice tune. Tap the **mic** in the search box (phone and car box), or **VOICE** in the
  TV sidebar (or the remote's search button, where the box passes it on), and say:
  - a channel ("ESPN", "Fox News"),
  - a channel number ("205"), or
  - something that's on ("Yankees game").

  MKTV tunes the match in the mini player, preferring your favorites.

## v7.13 - 2026-10-07
- **New**: Sports Now. Every game on now and in the next 18 hours, across all your providers, in
  one list: what's live first, then upcoming games by league (NFL, college football, NBA, MLB,
  NHL, soccer, fighting, racing, golf, tennis). Tap a game to tune it. Studio shows like
  SportsCenter are left out, and a game on several channels is listed once, on your favorite.
  Open it with **Sports** next to Grid on the Guide tab, or **SPORTS** in the TV sidebar.

## v7.12 - 2026-10-07
- **New**: Start Over. Tuned in late? On channels with catch-up, the full-screen player shows
  **⟲ Start over** beside the live show's progress bar. Tap it to watch the show from the
  beginning, with the seek bar, pause and skip buttons. **● LIVE** takes you back to the broadcast,
  and so does reaching the end of the replay.

## v7.11 - 2026-10-07
- **Changed**: the Quick Zap strip under the mini player in portrait is gone. It repeated the
  favorites listed right below it, so the list gets that space back. The full-screen player's
  Quick Zap is unchanged.

## v7.10 - 2026-10-07
- **New**: Listen from the mini player. The star next to REC is now a headphones button: tap it and
  the picture stops while the channel's sound keeps playing, with the screen off or in other apps,
  and controls in your notifications and on the lock screen. Tap it again for video. Picking
  another channel ends listening. Favorites are still a long-press on any channel.

## v7.09 - 2026-10-06
- **Fixed**: replays started at the wrong time, so the show playing didn't match the one you picked
  in the guide. The replay start was sent in UTC, but providers read it in their server's own time
  zone. MKTV now asks your provider for its time zone and uses it.

## v7.08 - 2026-10-06
- **Fixed**: show alerts missed titles with accented or non-English letters when the capitals
  differed from your word (for example "Fútbol" and "FÚTBOL").

## v7.07 - 2026-10-06
- **Fixed**: tapping a show that already aired in the guide went to the channel live instead of
  replaying it. Listings from the full guide file never say which shows are replayable, so most
  past shows looked unavailable. Now any past show on a channel with catch-up is replayable if it's
  within the days that channel keeps (as reported by your provider; 3 days if it doesn't say).
- **Changed**: if a past show can't be replayed, the guide now tells you why (the channel has no
  replays, or the show is too old) instead of silently switching to live. **Watch live** is still
  in the show's details.

## v7.06 - 2026-10-06
- **New**: show alerts. In Settings → Stream & EPG → **Show alerts**, add words or show names
  ("Yankees", "Chicago P.D."). When a show with that in its title turns up in the guide within the
  next two days, you get a notification with **Watch** and **Record**. The same game on several
  channels is one alert, naming your favorite channel first. You won't get the same airing twice.
  Alerts are checked whenever the guide refreshes, and right away when you add a word.

## v7.05 - 2026-10-06
- **New**: if you tune a channel that has been failing lately and another copy of the same channel
  (another quality or feed of it) has been playing reliably, MKTV plays that copy instead and
  tells you. It only does this with real evidence: the channel you picked failed most of its last
  few plays and the other copy worked in at least 8 of 10. Turn it off in Settings with **Use the
  most reliable copy**.

## v7.04 - 2026-10-06
- **New**: audio-only listening for live channels. Tap **Listen** at the top of the full-screen
  player: the picture goes away, the sound keeps playing with the screen off or while you use
  other apps, and play/pause sits in your notifications, on the lock screen and on Bluetooth
  controls. Where a channel offers lower-quality versions, the smallest one is used to save data.
  Tap **Show picture** (or go back to the app's home screen) to return to video.

## v7.03 - 2026-10-06
- **New**: catch-up replays now play properly. Picking a past show from the guide opens it full
  screen with a seek bar for the whole programme, pause, and skip buttons. Seeking, pausing, or
  leaving the app and coming back picks up where you were instead of restarting the show. When you
  close it, the channel continues live in the mini player.
- **New**: skip buttons for movies, episodes, recordings and replays: **−10**, **+30** and
  **+2 MIN** beside play/pause.
- **New**: chapter marks for recordings. Tap **Marks** at the top of the player to mark the spot
  you're at, then jump back to any mark later (the start of the game, after the ads). Marks are
  saved per recording.

## v7.02 - 2026-10-06
- **New**: when a channel won't play because your provider's one stream is already in use on
  another device, the player now says so ("Account in use on another device") instead of a generic
  "Reconnecting…" or "Stream unavailable". The phone and TV mini players show the same message
  once per channel. These failures no longer count against the channel's reliability score.
- **New**: backup guide. If a provider's own guide is down or empty, MKTV now fills the guide from
  a free public US listing (about 770 networks, around 4 days ahead) instead of leaving it blank.
- **Fixed**: the "Use the default US guide" option in EPG settings loaded nothing. Its feed had
  grown to over 500 MB and timed out; it now uses a 6.5 MB feed. If you had it on, it switches over
  by itself.
- **Fixed**: a guide feed that lists the same network twice (for example "Bravo" and "Bravo HD")
  could show two overlapping schedules on one channel.

## v7.01 - 2026-10-04
- **New**: recordings are about half the size. After a recording finishes it's now re-encoded as
  H.265, so a 45-minute 1080p show comes out around 450-500 MB instead of about 1 GB, with about
  the same picture. Devices that can't encode H.265 keep using the previous format.
- **New**: Recordings → storage settings → **Recording size**: Compact (the new default), Standard
  (the previous size) or Original (kept exactly as recorded, largest). Recordings you already have
  are not changed.

## v7.00 - 2026-10-04
- **New**: the mini player's REC button flashes while the channel you're watching is being
  recorded, the same way the full-screen player's record dot does. It stops when the recording
  ends or you switch channels.

## v6.99 - 2026-10-04
- **Changed**: on the full-screen player, back / play-pause / LIVE now sit near the bottom of the
  screen instead of over the middle of the picture. They move up above the seek bar and the Quick
  Zap strip when those are showing.
- **New**: live channels with guide data show the show's progress on the full-screen player: its
  start time, a progress bar in your accent color, and its end time, just above the play controls.

## v6.98 - 2026-10-04
- **Fixed**: on the Shield, tapping a reminder while the app was still reopening your last channel
  could end up back on that last channel. The reminder's channel now wins.
- **Fixed**: only the reminder notification itself can open the reminder screen; other apps on the
  device can no longer use it to switch MKTV's channel.

## v6.97 - 2026-10-03
- **Fixed**: Tapping a reminder notification now switches to that channel. The previous try
  opened the app and left whatever was already playing. This includes a channel from your
  other provider. Update, then tap the reminder again (or set it once more if it already
  disappeared).


## v6.96 - 2026-10-03
- **Fixed**: Tapping a reminder notification tunes the channel the reminder is for. It used to
  open the app and leave you on whatever was already playing.


## v6.95 - 2026-10-03
- **Changed**: Quick Zap and now/next take less of the screen. The favorite cards are a short
  row, and the home screen no longer puts a heading above them. On the full-screen player, what's
  on now and what's next share one line, and the Quick Zap bar is shorter. "Later on this channel"
  is one row of smaller chips.


## v6.94 - 2026-10-03
- **New**: the home screen's mini player has more under the video:
  - **REC and ★** next to the channel name. REC records from now to the end of the show (an hour
    if the guide has none); ★ adds or removes the channel from your favorites. They show for your
    main provider's live channels.
  - **Later on this channel**: the next three shows. Tap one to set or cancel a reminder (a bell
    marks the ones that are set); long-press for Remind / Record.
  - **Quick Zap** (portrait): your favorite channels as cards with what's on and its progress. Tap
    one to switch; the playing channel is outlined.
  - In landscape and on the car box you get REC, ★ and Later; your favorites list is already beside
    the player there.

## v6.93 - 2026-10-03
- **Changed**: the full-screen player has a new look (phone, car box and Shield):
  - **Top bar**: the channel name with its quality tag and LIVE, and the show on now (with time
    left) and next under it. Along the right sit the record, signal and HDR badges, Cast, then
    Audio · CC, Screen fit, Stats, Sleep, Party, Notes, Lock and Quick Zap.
  - **Centre**: back, a big play / pause button in your accent color, and LIVE.
  - **Bottom**: the seek bar for movies and episodes.
  - The video darkens a little at the top and bottom while the controls show, and every control
    gets the white outline when the remote is on it.
- **New**: **Quick Zap**, a strip of your favorite channels along the bottom with what's on and
  its progress. The playing channel is outlined; tap a card (or press OK on it) to switch.
- **New**: **Lock** (phones and the car box). It ignores touches so the screen can't be bumped;
  tap anywhere and press "Locked · tap to unlock" to get the controls back.

## v6.92 - 2026-10-03
- **Changed**: on the Shield, Guide now opens the new guide grid (the same one as the phone, sized
  for TV). Focus starts on the show that's on now. Move with the remote and the panel at the
  bottom follows; press OK to watch the show on now, set a reminder for a later one, or replay a
  past one. Hold OK for reminder / record options.

## v6.91 - 2026-10-03
- **New**: redesigned TV guide grid (phone and car box):
  - Day chips: Yesterday, Today, Tomorrow and the next few days.
  - Genre pills: All, Favorites, Sports, News, Movies and Kids, guessed from each channel's
    category and name.
  - A red line, with a NOW pill on the timeline, marks the current time and moves as time passes.
  - Each channel shows its number and quality (HD, FHD, 4K).
  - Program blocks show "● LIVE NOW" with minutes left and a progress bar, start and end times, a
    bell when you've set a reminder, and REPLAY for shows you can catch up on.
  - Tap a show to see it in the panel at the bottom, with Watch, Remind me / Remind next, Record or
    Replay; tap it again to act on it right away. Long-press still opens the reminder / record menu.
- **Fixed**: shows in the guide grid now sit at their real times. A show that started before the
  visible window, or a gap in the schedule, used to push everything after it out of line.
- **Fixed**: opening the guide no longer pops up the keyboard.

## v6.90 - 2026-10-03
- **Fixed**: Settings → Providers no longer looks empty while it counts each provider's channels,
  movies and series, which takes a few seconds with a big catalog (especially on the Shield). It
  shows "Loading providers…" the first time, and keeps the cards on screen while they refresh.

## v6.89 - 2026-10-02
- **New**: Settings → Display → Hidden channels lists every channel you've hidden, on any provider.
  Tick the ones to bring back and tap Unhide selected, or Unhide all. The "hidden" message has
  always pointed there, but until now there was nothing in Settings to unhide them with.

## v6.88 - 2026-10-02
- **Fixed**: disabling a provider in Settings now takes its channels out of Live, Favorites, the
  Providers list and the recordings channel picker straight away. They used to stay until the
  app was restarted.
- **Fixed**: switching providers left the new provider's cached channels and guide filed under
  the old provider's name, so they showed up as the old provider in Live and Providers. The
  switch now clears them, and the old provider reloads its own channels.
- **Fixed**: switching providers now brings the new provider's own guide (XMLTV) address with it,
  and the old provider keeps its own. The old provider's guide used to keep feeding the new one.
- **New**: if a provider's server refuses to send its channel list (for example, it answers
  "403 Forbidden"), the home screen now says so instead of quietly showing an empty list.

## v6.87 - 2026-10-01
- **Changed**: the Shield (Android TV) now has the same look as the phone and car box: Barlow type,
  black and grey backgrounds, condensed capital section names with the active one in your accent
  color (gradients included) and an accent bar beside it, and the same white outline around
  whatever the remote is on.
- **Changed**: on the Shield, the channel lists, guide, What's on now, movie and series posters,
  movie / series pages, episode list and Recordings all use that look.
- **Changed**: the Shield now uses the same Settings screen as the phone — tabs across the top, a
  status strip, two columns, and every setting the phone has. Channel change speed and Pre-warm
  streams on focus, which only the old TV Settings had, are now in Stream & EPG on every device.
- **Removed**: the experimental "Compose UI preview" in Settings → Backup. Its look already lives in
  the real screens; removing it makes the app about 10 MB smaller.
- The player's "Ask each time" option is now just "Ask", so it fits on one line.

## v6.86 - 2026-10-01
- **Fixed**: playing a channel from another provider (for example from Favorites) left the mini
  player's readout strip without the show on now, or still showing the previous channel's show.
  It now shows that provider's guide — the show, what's next, the time left and the progress bar
  — and keeps it current every minute.

## v6.85 - 2026-10-01
- **Changed**: the mini player on the home screen is now a clean video box with a readout strip
  underneath — channel, the show on now and how much of it is left — instead of text laid over
  the picture. It says "Nothing playing" until you start a channel.
- **Changed**: the TV guide (grid) picks up the Settings look: Barlow type, black and grey
  backgrounds, and the show on now drawn in your accent color (gradients included), with replay
  shows tinted green. The top bar is tidier, so the search box has room on phones.
- **Changed**: movie and series screens — the poster cards, detail pages, season tabs and episode
  list — use the same look; the Play button and watch-progress bar follow your accent.
- The Shield's TV screens are unchanged.

## v6.84 - 2026-10-01
- **Changed**: the home screen (phone and car box) picks up the Settings look: the Barlow
  typeface, black and grey backgrounds instead of the old dark greys, condensed capital tab names
  (top tabs and the landscape sidebar) with the active one in your accent color, a square search
  box, and outlined Live / Movies / Series, What's on, Grid and Select all buttons.
- **New**: a status strip under the top bar shows your active provider, its channel count and when
  the guide last refreshed — plus what's playing on wide screens and in landscape.
- **Changed**: channel rows have a thin divider, the playing channel's row is lit, and the "how far
  into the show" bar under each row follows your accent (including gradients).
- **Changed**: with a remote or the car box D-pad, rows, tabs and buttons on the home screen now
  show the same white outline as Settings.
- The Shield's TV home screen is unchanged.

## v6.83 - 2026-10-01
- **Changed**: Settings → Providers lists the active provider first, then your other providers,
  with disabled ones at the very bottom. Each card's buttons work exactly as before.

## v6.82 - 2026-10-01
- **New**: a "Neon" gradient accent — cyan to purple — first in Display → Accent color →
  Gradients.
- **New**: swipe left or right anywhere on a Settings tab to move to the next or previous tab
  (Recordings is skipped, since it opens its own screen). A swipe never taps the toggle or button
  it starts on; scrolling up and down works as before.

## v6.81 - 2026-09-30
- **Changed**: the gradient accents (Sunset, Ocean, Berry, Aurora in Display → Accent color) now
  actually look like gradients. Before, picking one only used its first color, so Sunset looked
  exactly like the orange swatch, Ocean like the blue one, and so on. In Settings, the main
  buttons, "on" toggles, chosen options, the active tab, values and the provider dot are now drawn
  as a two-color sweep, and the chosen gradient chip gets a gradient ring.
- **Changed**: on the home screen, a gradient accent also sweeps across the active landscape
  sidebar tab, the mini player's now-playing line, the Timeline view button and the selected genre
  chips (the tab underline already showed it).

## v6.80 - 2026-09-30
- **Changed**: Settings has the new "Studio Rack" look you picked (design A): pure black, the
  Barlow typeface, tabs across the top instead of the left rail, and a status strip under the
  header showing when the guide last refreshed, your active provider and the app version (plus
  channel count and stream format on wide screens). Settings are now grouped rows — a label and a
  short explanation on the left, the control on the right — with square toggles and segmented
  choices. A Quick bar at the bottom keeps Refresh EPG, Check update and Log out one tap away.
- **Changed**: sideways on a phone and on the car box, the groups sit in two columns and provider
  cards go two across, instead of one long column.
- **Changed**: every highlight — the active tab, toggles, choices, main buttons, values — is your
  accent color. Amber, the color in the mockup, is a new swatch next to cyan, if you want the
  exact look.
- **Changed**: tapping anywhere on a toggle's row flips it, not just the toggle itself; with a
  remote, the whole row lights up. The collapsible cards are gone, so every setting is visible
  straight away; only Guide URL and Audio & subtitles still open and close.
- **Fixed**: Settings search now scrolls to the setting itself and highlights it (before, it
  stopped at roughly the top of the tab), opens Guide URL or Audio & subtitles first if the
  setting is inside, and with a remote puts focus on it. "Show USA channels only", "Show English
  movies & series only" and the Quick Actions results used to open the wrong tab. More settings
  can be found by search too.
- **Fixed**: with a remote, moving from the tabs into Stream & EPG could do nothing, because the
  first control it tried was inside a closed card. It now always lands on the first setting.
- **Changed**: shortened in-row descriptions keep their full explanation in "What do these do?".

## v6.79 - 2026-09-30
- **Changed**: Settings has the new Stitch "Cinematic Cyber-Stream" layout from the approved
  mockup — outlined rail tabs, stroked cards with cyan section headers, solid-cyan main buttons,
  chip-style choices (Auto Refresh Schedule, Stream Format, Video Player, DNS provider), line icons
  instead of emoji, and provider cards with LIVE / MOVIES / SERIES count blocks. Every setting is
  still there, in the same tab, doing exactly what it did — only the look changed.
- **Changed**: the loose Stream & EPG toggles are grouped into titled cards (Playback, Network &
  Buffering, Picture-in-Picture & Preview), Backup's non-backup items got their own card, and
  Logout moved to the bottom of the rail.
- **Changed**: the active rail tab still follows your accent color — now with an outline in it too.
- **Fixed**: cyan, the default accent since v6.77, wasn't a swatch — once you picked another color
  the only way back was the custom color wheel. It's now the first swatch.
- **Fixed**: on a TV remote or the car box's D-pad, the accent swatches couldn't be reached at all,
  and focus on the rail tabs was hard to see. Every Settings control now shows a clear focus
  outline, and buttons dim while they're busy (e.g. Refresh EPG mid-refresh).

## v6.78 - 2026-09-30
- **Fixed**: found and fixed the actual cause of the `SQLiteException("SQL logic error")` crash
  reported since v6.71, which v6.72-v6.76's fixes (a Mutex, `NonCancellable`, the enabled-provider
  refresh gate) narrowed how often it could fire but never actually explained or fixed at the
  source — it crashed again on v6.77 with nothing secondary even configured. The real cause:
  `merged_channels`/`merged_vod`/`merged_series` had **two separate, uncoordinated sets** of
  search-index sync triggers left over from an old migration, both firing on every write. On
  delete, one of them was reliably trying to remove a search-index entry the other had already
  removed a moment earlier — undefined behavior by the search engine's own documentation, and
  reliably enough at 55k+ channels to reproduce on a real device. This only ever affected accounts
  that had been updating since before multi-provider search was fully wired into the app's search
  engine (a fresh install never had the leftover set); it did not affect your primary channel/
  movie/series catalog's own data or your favorites — search only. Fixed by removing the leftover
  duplicate triggers and rebuilding all three search indexes from scratch. No visible changes.

## v6.77 - 2026-09-30
- **Changed**: restyled the whole Settings screen (phone) in the OLED/cyan look, finishing what
  v6.69/v6.70/v6.76 started — the nav rail, top bar, all cards, checkboxes/radio buttons, section
  action buttons, and the EPG URL input field. The active nav tab now follows whatever accent
  color you've actually picked (default swatch, a named gradient like "Ocean," or your own custom
  color) instead of being hardcoded — its background is a subtle tint of your real accent, not a
  fixed cyan that would clash with anything you've customized away from the default. Also changed
  the app's default accent (for anyone who's never touched that setting) from the old blue to
  cyan, matching everywhere else already reskinned; anyone with a custom pick keeps it untouched.
  No functional changes — every toggle, button, and input works exactly as before.

## v6.76 - 2026-09-29
- **Changed**: restyled Settings > Providers in the OLED/cyan look (continuing the reskin from
  v6.69/v6.70) — rounded cards instead of flat boxes, and each provider now shows its own real
  live/movie/series counts and last-synced status, not just a nickname and URL. M3U sources show
  only their real channel count (they never have movies/series) and an honest "not auto-refreshed"
  label instead of borrowing a timestamp that isn't theirs. No functional changes — the M3U toggle
  feature (v6.71) and everything else here works exactly as before.
- **Fixed**: the automatic "All Providers" refresh on app launch (Live TV screen, phone and TV)
  fired whenever any extra provider existed in Settings, even a *disabled* one — disabling a
  provider doesn't remove it from that list. Confirmed on a real device this was firing on every
  single cold start with nothing actually enabled to merge, and crashing every time (the still-
  unresolved `SQLiteException` reported across v6.71–v6.74, now confirmed via testing to be on the
  *primary* provider's own catalog, not anything secondary-specific — it goes through this same
  code path regardless of secondary provider count or state). Now correctly requires at least one
  *enabled* extra provider before auto-refreshing, which stops the crash loop entirely for any
  account with zero enabled secondaries.
- **Changed**: also added diagnostic logging around that same crash in case it's still reachable
  for accounts that do have an enabled secondary provider — not another attempted fix for the
  underlying cause, which is still unknown, just visibility if it happens again.

## v6.74 - 2026-09-29
- **Fixed**: the "Send Debug Report" crash log was silently truncated mid-word. It kept only the
  last 3000 characters of the log file regardless of where that fell, which on a report sent
  after this exact crash sliced through the middle of "SQLiteException" three separate times
  (arriving as "QLiteException") and discarded that entry's own timestamp and thread name along
  with it — every debug report sent was a fragment missing its own start, not the full picture.
  Now keeps whole crash entries only, most recent first, up to a larger budget.
  Not attempting a third fix for the underlying SQL crash itself this round — two reasoned-from-
  the-trace attempts (v6.72, v6.73) already failed to stop it recurring, and continuing to guess
  from the same incomplete trace isn't likely to do better a third time. This at least means the
  next report (or Firebase Crashlytics, which already has the complete, untruncated exception for
  all three occurrences) can actually show what's going on.

## v6.73 - 2026-09-29
- **Fixed**: the v6.72 fix for the merged-provider crash was wrong — the exact same crash was
  reported again on v6.72. The real cause, per the crash's own suppressed context this time
  (a "Cancelling" coroutine, missed on the first pass): navigating away, backgrounding the app, or
  rotating the screen while a merged-channel/movie/series refresh is mid-write cancels that write
  partway through, which is what actually threw the SQL error, not two refreshes overlapping.
  Wrapped the clear-then-rewrite sequence in all three refreshes (and in Settings' "Remove"
  provider action, which has the identical shape) so it finishes once started instead of being
  interruptible mid-way. v6.72's fix (serializing overlapping refreshes) is left in place — it's
  real and worth keeping — but wasn't the actual cause here.
  Same caveat as before: reasoned from the crash report, not reproduced on a device. If this
  exact crash happens a third time, both explanations were wrong and it needs actual device logs.

## v6.72 - 2026-09-29
- **Fixed**: a crash report from v6.71 pointed at a real, pre-existing gap — refreshing merged/
  secondary-provider channels, movies, or series is now serialized (a Mutex per table) so two
  overlapping refreshes can no longer race their own clear-and-rewrite of the same rows. The old
  protection against this only covered refreshes started from the Live TV screen; Settings'
  per-provider "Refresh Channels" button called the same underlying function directly and could
  still collide with one already in flight, which is the confirmed cause of merged-provider
  favorites occasionally reverting in the past — this closes the same gap for good, everywhere.
  This is the most likely explanation for the reported crash but wasn't reproduced on a device
  before this fix, so if it recurs, that still matters — let us know.

## v6.71 - 2026-09-29
- **Added**: M3U playlists as a toggleable secondary source (phone; Settings > Providers > Add
  Source > M3U Playlist). Previously, importing an M3U playlist replaced your primary Xtream
  login entirely — now you can add one alongside it (by URL or by picking a local file), give it
  a nickname, and it behaves exactly like an additional Xtream provider: its own on/off switch,
  its channels merge into Live TV and Favorites, favorites/folders/genre pins carry over, and
  removing it is the same "Remove" action. It doesn't auto-refresh periodically (there's no
  ongoing API to re-check) — re-adding it is currently the way to update it.
  Note: TV Settings doesn't have this yet, phone only for now. This is new functionality
  (including a database change), not a visual pass, and hasn't been exercised on a real device
  this release — flag anything that looks off.

## v6.70 - 2026-09-29
- **Changed**: Restyled the player's on-screen controls in the same OLED/cyan look as v6.69's
  channel list — the accent color on the Guide/CC/Resize buttons, the volume gesture bar, the VOD
  seek bar, and the channel-change/EPG overlays, plus the channel title and guide text colors.
  Note: unlike the channel list, this screen is genuinely shared by Live TV, VOD, and Series
  playback (one PlayerActivity, an `isVod` flag), so this necessarily touches VOD/Series playback
  too — there was no clean way to split it the way the channel list's separate layouts allowed.
  Button focus rings and icon-button label colors are unchanged (still the app-wide `tv_sidebar_
  focus`/gray icon colors), since that drawable is also used throughout TV Settings/VOD/Series and
  wasn't part of this pass.

## v6.69 - 2026-09-29
- **Changed**: Restyled the live-channel list (phone, TV, and merged/secondary-provider rows) in
  the OLED/cyan look from the Compose UI Preview — cyan focus ring and progress bar, rounded
  quality-pill badge, and warmer OLED text tones, in place of the old flat blue-on-gray look.
  Scoped to the channel list only: `HomeActivity`/`TvHomeActivity`'s own layout, Settings, VOD,
  Series, and Login keep their existing look for now, and the shared `focus_selector` drawable
  VOD/Series rows also use was forked rather than retinted, so this doesn't bleed into either.
  The player screen's on-screen controls are a separate, larger piece not done yet.

## v6.68 - 2026-09-29
- **Fixed**: Compose UI Preview (experimental) — Codex review of v6.67 caught four real bugs,
  fixed here. Expanding to full-screen and returning no longer loses the mini-player's channel or
  the selected filter/search; entering Picture-in-Picture now shows just the video instead of the
  whole screen squeezed into the PiP window; typing in search no longer fires a fresh overlapping
  EPG-fetch loop per keystroke (each one racing the last and risking the same provider rate-limit
  this app already paces around elsewhere); and the "synced Xm ago" status bar now reflects a real
  successful channel sync instead of guessing from the loading spinner.

## v6.67 - 2026-09-29
- **Changed**: Compose UI Preview (experimental) is now the full "Main Live TV" scaffold — a
  persistent mini-player pinned above a filterable, searchable channel list, real category chips
  and favorites count, and a real "channels synced Xm ago / RE-SYNC" status bar. Tapping a channel
  switches the mini-player without leaving the list; the mini-player's own PiP and full-screen
  buttons are real (system Picture-in-Picture, and the full player screen from v6.66). Dropped as
  fabricated: a "CH 104"-style channel-number pill, a live sports score/clock overlay, and
  HEVC/H.265, Catch-up, and 5.1 Audio filter chips — none of those are things this app tracks.

## v6.66 - 2026-09-29
- **Added**: Compose UI Preview (Settings > Backup & Restore, phone; experimental). A reworked
  OLED/cyan channel list and player overlay, built with Jetpack Compose, standing alongside the
  existing screens rather than replacing them — the rest of the app is unchanged. Real channel
  logos, EPG, favoriting, and playback; no logical-channel numbers, per-row bitrate, or decoder/
  VPN settings, since this app doesn't track or offer any of those.

## v6.65 - 2026-09-27
- **Added**: Data Saver (Settings > Stream, phone and TV). Caps the video quality the player picks
  at 480p / about 1.2 Mbps, for slow connections like in-flight Wi-Fi. Off by default. It can only
  choose a lower quality when the provider offers the channel in more than one; a single-quality
  channel plays as usual. Takes effect the next time a channel starts.

## v6.64 - 2026-09-24
- **Changed**: A cast's channel list is US categories only. Filling the list out to 200 no
  longer pulls in channels from other countries.

## v6.63 - 2026-09-24
- **Added**: Casting from the portrait mini player now sends the same channel list as the full
  player, up to 200 channels around what is playing, plus a short guide. The TV can change
  channel, and the receiver shows what is on now and what is next.
- **Changed**: Cold start no longer reads the whole movie and series catalogs before the first
  screen. Search on extra providers uses the same index as the primary catalog, and each search
  stops at 200 matches.

## v6.62 - 2026-09-23
- **Added**: A cast icon on the portrait mini player. Tap it to cast whatever the mini player is
  playing: scan the receiver's QR, type its code by hand, or "Cast to same device" if you've
  already cast this session. Portrait only.
- **Changed**: The "Cast to a Device" QR scanner now supports pinch-to-zoom (CameraX + ML Kit
  instead of zxing), so a small or distant QR code on a TV is much easier to read. Backup-restore
  QR scanning on the login screen is unchanged.

## v6.61 - 2026-09-22
- **Added**: Casts now carry a small guide. Where you have EPG for a channel, the next few
  programmes travel with it, so whoever you cast to sees what's on and what's next as they flip
  channels — on a device with no account, which can't fetch a guide of its own. Only programmes
  that haven't finished are sent, and once they run out the other end shows nothing rather than
  something out of date.


## v6.60 - 2026-09-22
- **Fixed**: A cast only carried as many channels as the category you happened to be in — browsing
  a 55-channel category meant the other end got 55 and nothing more, even though there was room
  for 200. It now tops the list up: the category you're in first, then your favourites, then
  whatever else is on the provider, until it reaches 200.


## v6.59 - 2026-09-22
- **Changed**: A cast now carries up to 200 channels instead of 40, centred on whatever you're
  watching, so there's a lot more for the other end to flip through.


## v6.58 - 2026-09-22
- **Fixed**: The channel list still wasn't travelling with casts. The lists it was built from are
  loaded in the background when the player opens, and casting before that finished sent nothing —
  silently. It now asks the database directly rather than trusting a list that may not have
  arrived yet.
- **Fixed**: Casting to another Android device by typing the code (rather than scanning the QR)
  never worked — the receiver only ever tried the QR's key, so a typed cast was quietly ignored.
  It now tries both, the same way the TV app always has.
- **Fixed**: The session code a receiving Android device generates now comes from a secure random
  source. It used to be a plain random number, which was harmless when the code was only an
  identifier but not once typing it derives the encryption key.


## v6.57 - 2026-09-21
- **Changed**: The cast code is back to a short code of letters and numbers (like `K3M9X7QP`)
  instead of a word and a six-digit number. Shorter to read off a TV and type — and, as it
  happens, harder to guess: eight characters from thirty-six is more combinations than the
  longer code it replaces.
- **Fixed**: The channel list often didn't travel with a cast at all, leaving the receiving
  device saying it had no channels to flip through. It was built only from favourites, so a
  sender with nothing favourited sent nothing. It now uses the list you're actually browsing,
  falling back to favourites, and tells you how many channels went with the cast — or says
  plainly when none did.


## v6.56 - 2026-09-21
- **Fixed**: The channel list added in v6.55 only worked when casting to a TV running the MKTV
  TV app — casting to another Android device (a Shield, or another phone) still left the
  receiver stuck on the single channel that was sent, because the Android receiving side never
  read the list at all. It does now: CH+/CH- on the receiving device walks the sender's
  favourites, the same as on a TV.


## v6.55 - 2026-09-21
- **Added**: Whoever you cast to can now change channels themselves, instead of being stuck on
  whatever you sent. Your favourites travel with the cast, so they can flip through them with
  CH+/CH- on their own remote — no account, no app, no messages back to your phone. If your
  account only allows one stream at a time and the cast went out on your other provider, the
  channel list comes from that provider too, so they still can't knock you off your own stream.


## v6.54 - 2026-09-21
- **Fixed**: Casting to a device never worked. It routed the video through a Cloudflare Worker,
  and the provider refuses traffic from Cloudflare's network — so every cast came back as a
  server error while the exact same stream played fine from home. Nothing is proxied any more:
  the receiving device is handed the stream directly, so there is no middleman left to block.
- **Added**: Your stream address is now encrypted end-to-end to the device you're casting to.
  The receiver shows a one-time key in its QR code, so the key travels from its screen to your
  camera and never over the internet. Only that device can read what you send.
- **Added**: "Enter code manually" for casting, for when a camera won't focus on a TV screen.
  The receiver shows a short code like `PICKLE 481926`; type it however you like — spaced, run
  together, or the digits in chunks — and it finds the same device.
- **Added**: Casting a channel no longer stops it playing on your own device. Both IPTV accounts
  allow only one stream at a time, so handing the receiver your own stream used to knock you off.
  The app now asks the provider what it allows, and where the same channel exists on your other
  provider it casts that copy instead, leaving yours untouched.
- **Fixed**: Playback errors used to say "unknown". They now name the cause — an account already
  streaming elsewhere, an expired account, a provider outage, a channel your TV can't decode —
  and stop retrying when retrying cannot possibly help.


## v6.53 - 2026-09-19
- **Fixed**: "Cast to same device" from v6.52 didn't actually stick around — backing out of a cast
  channel and opening a different one lost all memory of who you'd just cast to, since it was
  stored on the player screen itself rather than anywhere that survives switching channels.
  Casting a channel, going back, and casting a different channel now correctly offers "Cast to
  same device" instead of forcing a rescan.

## v6.52 - 2026-09-19
- **Added**: "Receive a Cast" is now also in Settings (Backup & Restore section, both phone and
  TV), not just the pre-login screen — an already-logged-in device (like your own phone or Shield)
  never saw that pre-login screen again, so there was previously no way to actually use or test
  the receiving side without logging out first.
- **Fixed**: Casting to a device was single-use — switching to a different channel meant the
  receiver had to generate a brand new QR code and the sender had to rescan it every single time.
  A cast session now stays open after the first channel arrives, so "Cast to a Device" from the
  player offers "Cast to same device" to send a new channel instantly, no rescanning needed,
  until the receiving device actually stops playback.

## v6.51 - 2026-09-19
- **Added**: Cast to a Device — send whatever's currently playing to someone else's TV or phone
  even if they have no IPTV account and aren't on your network. From the player, Watch Party menu
  now has a "Cast to a Device" option that scans a QR code the other device shows (via a new
  "Receive a Cast" button on the login screen — no account or setup needed there at all). Your
  real Xtream stream URL never leaves this device: it's swapped for an opaque, time-limited link
  through a Cloudflare Worker you deploy yourself first (see cloudflare/cast-proxy-worker.js for
  setup), so the receiving device never sees your actual username/password. Casting shows a clear
  "not set up yet" message until that worker is deployed and configured in local.properties.

## v6.50 - 2026-09-13
- **Fixed**: Live Preview on phone was fundamentally unusable even once it started working — the
  preview rendered directly under the thumbnail you were pressing, so your own finger covered the
  entire video and it vanished the instant you lifted up to look. It now shows in a larger,
  PIP-style floating bubble positioned above the row you're holding, clear of your finger, and
  keeps playing for a few seconds after you release instead of cutting off instantly — confirmed
  working with real video on-device.
- **Fixed**: A related bug found while fixing the above — holding a row for several seconds could
  occasionally cause the wrong channel to start playing on release, if that row happened to get
  refreshed in the background (EPG/health updates) partway through the hold. Release now always
  acts on the channel you actually started holding, never whatever the row was refreshed to
  mid-gesture.
- **Fixed**: Cold app launch on TV always re-fetched and re-parsed every configured provider's
  entire channel/VOD/series list from the network, regardless of how recently it last succeeded —
  the phone side already skipped this when the cache was under 6 hours old, but the TV side never
  had that check at all. This is very likely why loading channels on Shield has "always" felt
  slow: a large multi-provider account (100k+ channels) was being fully re-downloaded and
  re-written to the database on every single launch instead of only every 6 hours.

## v6.49 - 2026-09-10
- **Fixed**: Live Preview still didn't work on the Favorites tab or the combined Live tab, even
  with the toggle on and holding the right spot — it turns out the app renders channel rows with
  three separate, independently-built adapter classes (a plain channel list, the combined Live
  tab, and Favorites), and the preview feature had only ever been wired into the first one. Wired
  it into the Live tab and Favorites tab too, on both phone and TV, so it now works everywhere
  channel rows show up (except the History tab, not yet covered).

## v6.48 - 2026-09-10
- **Fixed**: The "Live Preview on Press-and-Hold" toggle was impossible to find on phone — it had
  been placed inside Settings' Backup & Restore section (alongside Auto Backup) instead of Stream,
  despite the v6.45 changelog claiming it lived there. Moved it into the Stream section, next to
  the other live-playback toggles (Allow Picture-in-Picture, Live Reconnect Speed).

## v6.47 - 2026-09-10
- **Fixed**: Live Preview on phone still didn't actually show up on press-and-hold — v6.46 bound it
  to the same gesture as the existing channel actions menu (Set Reminder/Hide Channel/etc.), and
  that menu's dialog opens at Android's ~500ms long-press threshold, well before the preview's
  1800ms settle delay, cancelling the pending preview every time before it could appear. The
  preview gesture is now scoped to the channel logo thumbnail specifically, separate from the
  row's long-press-for-menu gesture, so the two no longer race each other.

## v6.46 - 2026-09-07
- **Fixed**: Live Preview on Focus didn't actually work on phone — a plain touch tap never grants
  Android focus without an extra flag this row didn't set, so the feature was TV/D-pad-only despite
  shipping as if it worked everywhere. Phone now triggers the preview with a press-and-hold instead.

## v6.45 - 2026-09-07
- **Added**: Live Preview on Focus — an opt-in Settings toggle (Stream section, off by default)
  that plays a small muted preview of the highlighted channel after a brief pause while browsing
  the channel list, before you commit to tuning in. Off by default since each preview opens a real
  connection to your provider, and some providers cap simultaneous streams per account.

## v6.44 - 2026-09-06
- **Added**: "Last Channel" recall during live TV playback — jump straight back to whatever
  channel was playing before the current one, like a cable remote's LAST button. Works via a
  remote's dedicated LAST/RECALL key, or double-tapping the middle of the screen on phone.
  Pressing it again flips right back, same as a real remote.

## v6.43 - 2026-08-29
- **Fixed**: v6.42's phone landscape idle-fullscreen was launching a separate fullscreen player
  screen after 30s idle — instead, the mini player now expands in place (sidebar/categories hidden,
  same as TV's idle-fullscreen), and a single tap just brings the sidebar back.

## v6.42 - 2026-08-29
- **Changed**: Phone landscape's What's On Now strip now highlights the card you tapped and
  auto-scrolls to keep it in view, matching the "now playing" highlight the Favorites list below
  it already had.
- **Added**: Phone landscape mini player now auto-expands to fullscreen after 30 seconds idle on a
  live channel, mirroring TV's own idle-fullscreen behavior.

## v6.41 - 2026-08-28
- **Added**: Provider Speed Test now measures real download speed (Mbps), not just whether a
  stream responds. Previously it only confirmed a stream would play at all — now it also reports
  how fast, so you can tell a slow provider from a broken one.

## v6.40 - 2026-08-28
- **Added**: Cross-device live TV handoff — start watching a live channel on one device, and a
  paired device (same Sync Code you already use for favorites) shows a "Continue Watching?" prompt
  on next launch to pick it up right where you left off. Works phone and TV. No setup beyond the
  sync code you may already have paired.

## v6.39 - 2026-08-27
- **Added**: Movies and TV episodes now fail over to another configured provider when a stream is
  dead, the same way live channels already did — if the exact same title exists elsewhere under a
  different catalog id, it switches automatically instead of just giving up after retrying.

## v6.38 - 2026-08-26
- **Fixed**: audited every other bulk-select action (hide/favorite on Live channels, Series,
  Merged Channels/Movies/Series, and a Guide EPG lookup) for the same SQLite bulk-delete bug
  fixed in v6.37 — "select all" on a large category could have hit the same silent failure.
  All are now chunked the same way, before it ever happens instead of after.

## v6.37 - 2026-08-26
- **Fixed**: found the real cause of "Live Channels" reporting "Failed — server timeout" —
  v6.31's stale-channel cleanup was deleting hundreds of leftover channels in a single database
  statement, which silently hit SQLite's variable limit and threw, even though the actual server
  request had already succeeded. The cleanup now runs in safe batches, so a large leftover count
  from an earlier provider switch can no longer break a normal refresh.

## v6.36 - 2026-08-26
- **Fixed**: "Live Channels" refresh could report "Failed — server timeout" on a brief WiFi/router
  DNS blip, even though the provider itself was fine moments later — a single hiccup was getting
  amplified into a burst of duplicate failures by every in-flight request re-resolving DNS
  independently. DNS lookups now share results across concurrent requests for the same host, and
  the refresh button quietly retries once before reporting failure.

## v6.35 - 2026-08-26
- **Changed**: Live-channel failover (when a channel dies mid-watch) now picks the most reliable
  matching copy on another configured provider, using the same reliability data already shown in
  Settings' provider health view — instead of just switching to whichever provider happened to be
  checked first.

## v6.34 - 2026-08-22
- **Added**: A "Clear All Favorited Channels" button in Settings (phone and TV), for when the
  automatic/manual channel-sync cleanup still leaves stale favorites behind. Un-favorites every
  channel on your primary provider in one tap so you can re-pick them fresh — favorites on other
  providers, folders, and movie/series favorites are untouched.

## v6.33 - 2026-08-22
- **Added**: v6.32 added a "Live Channels" refresh button to TV Settings only — phone Settings now
  has the same one (next to the Movies/Series refresh buttons), so you can force a channel resync
  (and the v6.31 stale-channel cleanup) immediately from either device.

## v6.32 - 2026-08-22
- **Added**: TV Settings now has a "Live Channels" refresh button. v6.31's automatic stale-channel
  cleanup only runs on a live-channel sync, and TV had no way to force one — it only ever
  auto-synced after a 4-hour cache-staleness window, so leftover channels from a provider switch
  could sit around for hours with no way to clear them sooner. Tap Refresh to force it immediately.

## v6.31 - 2026-08-22
- **Fixed**: v6.30 stopped NEW stale channels from being left behind on a primary provider swap,
  but didn't clean up ones already stuck from before. Every live-channel sync now also sweeps out
  any channel the server no longer returns — so all the leftover broken favorites from an earlier
  provider switch (not just one channel) get purged automatically on your next sync, no manual
  unfavoriting needed.

## v6.30 - 2026-08-22
- **Fixed**: Editing your primary provider's login (URL/username) in Settings — instead of using
  "Switch Provider" — never cleared the old provider's cached channels. If the new provider didn't
  have some of those channels, they stuck around as broken favorites that looked fine but wouldn't
  play. Editing the primary provider with a different URL/username now properly clears the old
  provider's channel data first, same as switching does.

## v6.29 - 2026-08-22
- **Changed**: TV's What's On Now strip now shows on every section, not just Favorites — it's
  visible whenever the sidebar is in its normal state, and hides only when the mini player goes
  fullscreen on idle. It always reflects your Favorites channels regardless of which section is
  active. Cards are also a bit smaller.

## v6.28 - 2026-08-22
- **Fixed**: What's On Now was popping back up on its own a while after collapsing with the
  sidebar, then staying stuck visible. A background refresh was re-showing it even after the
  sidebar had already collapsed — it now correctly stays hidden until you're back on Favorites.

## v6.27 - 2026-08-22
- **Fixed**: TV's What's On Now strip used to linger on screen well after the sidebar
  auto-collapsed back to rest. It now disappears at the same moment as the sidebar collapse.

## v6.26 - 2026-08-22
- **Fixed**: selecting a channel from TV's What's On Now strip was yanking focus down into the
  Favorites channel list. Focus now stays right on the card you picked.

## v6.25 - 2026-08-21
- **Changed**: TV's "What's On Now" strip now sits to the right of the sidebar, directly above
  the mini player, instead of inside the channel list panel. Still Favorites-only, still
  collapses during the idle fullscreen mini player mode, D-pad navigation into/out of it
  updated to match its new spot.

## v6.24 - 2026-08-21
- **Changed**: moved TV's "What's On Now" strip back to the top of the left panel (above the
  channel list) — v6.23's bottom placement was harder to reach. Cards are noticeably smaller
  now, and the strip collapses along with everything else during the idle fullscreen mini
  player mode.
- **Fixed**: D-pad left/right on the What's On Now strip was jumping to unrelated buttons
  (fullscreen, channel list, back) instead of moving between cards — it now scrolls properly
  within the strip, and up/down into and out of it goes where you'd expect.

## v6.23 - 2026-08-21
- **Changed**: on TV, the "What's On Now" strip (Favorites tab) moved from the top of the
  channel list to a full-width bar at the very bottom of the screen, below the mini player.
  Still horizontally scrollable, still Favorites-only.

## v6.22 - 2026-08-21
- **Fixed**: the currently-playing channel name was disappearing along with the now-playing
  EPG text after the 20-second landscape auto-collapse. It now stays visible at all times —
  only the what's-on-now description and progress bar collapse.

## v6.21 - 2026-08-21
- **Changed**: reworked phone landscape's 20-second auto-collapse — the sidebar and the
  now-playing EPG bar under the mini player now collapse together on every tab, not just
  Favorites. Tapping the mini player once while collapsed brings both back; tap again to go
  fullscreen, same as before. The right-side genre sort column now only ever appears on the
  Favorites tab, regardless of collapse state.

## v6.20 - 2026-08-21
- **Changed**: the 20-second landscape auto-collapse (categories panel, genre sort column, and
  the mini player's now-playing info) now only happens on the Favorites tab, not every tab.

## v6.19 - 2026-08-21
- **Changed**: on phone landscape, the collapsible categories panel now auto-collapses after
  20 seconds instead of 10, and the mini player's now-playing info (channel name, what's-on
  text/progress) collapses along with it, instead of staying on screen by itself.

## v6.18 - 2026-08-18
- **Added**: Provider Speed Test now actually tests real playback, not just whether the server
  is reachable. Previously a provider could "ping" fine while streams didn't actually work
  (account/subscription issues, blocked streaming endpoint) with no way to tell from this test
  — it now tries a real channel with your credentials and tells you clearly if that fails.

## v6.17 - 2026-08-18
- **Fixed**: v6.16's fix for the idle fullscreen mini player's blue focus border didn't
  actually work — the border is back for real this time. Turns out just clearing focus wasn't
  enough since the system was re-granting it right back; the mini player now stops being
  focusable at all while idle-fullscreen, then goes back to normal once you press a key.

## v6.16 - 2026-08-18
- **Fixed**: on TV, the idle fullscreen mini player (sidebar auto-hidden after a minute idle)
  showed an unwanted blue focus border around the whole screen. It's now cleanly borderless in
  that mode.

## v6.15 - 2026-08-15
- **Added**: fall back to title search when a Watch Party VOD/episode isn't found under the
  host's exact catalog id, not just movies — series episodes now search your own catalog by
  show name and match the season/episode too, instead of failing with "couldn't load party's
  episode."

## v6.14 - 2026-08-15
- **Fixed**: found why the very first update attempt never seemed to do anything (a second try
  always worked) — on a device that hasn't yet granted MKTV permission to install updates, the
  first attempt just quietly redirects to a settings screen with no download happening at all,
  shown before as an easy-to-miss toast. Now shows a clear dialog explaining what's happening
  and that you'll need to come back and press Update again after granting the permission.

## v6.13 - 2026-08-15
- Version bump for OTA update testing — no functional changes.

## v6.12 - 2026-08-15
- **Fixed**: on TV, the cold-boot loading progress bar (channels/movies/series syncing) only
  ever showed while sitting on the Providers screen — it now shows from any section, matching
  how it's always worked on phone.
- **Added**: the loading bar now shows a "Loading channels…" status during the initial channel
  sync too, instead of showing nothing until movies/series start downloading.

## v6.11 - 2026-08-15
- **Added**: Watch Party now starts paused — the host can share the code and wait for everyone
  to join before pressing play, instead of playback running ahead from the moment the party is
  created. Starting a party partway through a movie also now begins everyone at that same
  paused position, instead of resetting to the very start.

## v6.10 - 2026-08-15
- **Fixed**: the Watch Party title-match picker showed "found N close matches" but no actual
  list to choose from — a dialog it was built on can't show a message and a choice list at
  the same time, so the list was silently getting dropped. The picker now shows properly.

## v6.09 - 2026-08-15
- **Fixed**: Watch Party's v6.08 title matching missed titles with rating tags, quality tags,
  or a year in brackets (e.g. "(r) 22 Jump Street (2014) [1080p]") — those extra tags were
  still part of the search, so a plainer listing on your own provider never matched. Now
  strips all of that, not just a leading language prefix, before searching.

## v6.08 - 2026-08-14
- **Added**: Watch Party movie/episode title matching — when a movie or episode isn't found
  under the host's exact catalog listing on your own provider, MKTV now searches your own
  catalog by title instead of giving up (e.g. the host's "EN - Billy Madison (1995)" now
  matches your provider's own listing for the same movie, even under a different name or id).
  If more than one close match is found, you'll get a quick picker to choose the right one.

## v6.07 - 2026-08-14
- **Fixed**: found the real gap behind Watch Party joins silently never playing when a channel/
  movie isn't on your own provider — the "not available on your provider" message existed but
  could never actually trigger, since building a stream URL never fails for a nonexistent
  catalog ID (it just silently sits buffering). Watch Party joins now actively check the
  resolved stream works before playing it, so this message reliably shows up immediately
  instead of a silent hang. Applies to joining via the player and via Settings, on phone and TV.

## v6.06 - 2026-08-14
- **Fixed**: reverted v6.05's stream-URL change, which was based on an incorrect assumption
  and broke merged-provider streaming instead of fixing it. The actual issue: joining a movie
  Watch Party where the host's title isn't in your own provider's catalog (a different account
  than the host) would buffer silently for a while before quietly giving up. Now shows a clear
  "not available on your provider" message right when it gives up, instead of a small
  easy-to-miss status label.

## v6.05 - 2026-08-14
- **Fixed**: the actual root cause of Watch Party getting stuck buffering on a secondary/merged
  provider, for both live channels and movies/episodes — joining a party built the stream URL
  with the wrong internal ID, so it looked connected (member count showed correctly) but never
  loaded real video. Also fixed the same bug in the Settings-based "Join Watch Party" flow.

## v6.04 - 2026-08-14
- **Fixed**: Watch Party for movies/episodes could get stuck buffering forever on a member's
  device — joining (or the host switching titles mid-party) never actually loaded the movie
  on the member's own account, it only tried to seek/play a player with nothing loaded. Now
  it resolves and loads the title on your own provider properly, just like Live TV already did.

## v6.03 - 2026-08-14
- **Fixed**: Auto-preview movie trailers now actually work on phone — since phones have no
  D-pad focus, whichever poster is centered on screen highlights and previews automatically
  as you scroll and settle, matching the same behavior TV already had.

## v6.02 - 2026-08-14
- **Added**: Auto-preview movie trailers — focus a movie or series poster (D-pad or touch) and
  a short muted preview clip plays right on the tile after a moment, like browsing a streaming
  service. Toggle it off in Settings ("Auto-preview movies on focus") if you'd rather not.
- **Added**: EPG schedule change alerts — when a program on one of your favorite channels gets
  rescheduled, replaced, or pulled, you'll see a short summary next time you open the Guide.
- **Added**: Bandwidth Budget Mode — set a monthly data cap per provider in Settings and get a
  one-time warning at 80% and 100% usage. Doesn't change stream quality, just keeps you informed.

## v6.01 - 2026-08-14
- **Added**: Ghost Channel Radar — a small reliability dot now appears next to channels you've
  actually played before, based on your own device's playback history (no probing, no extra
  network calls).
- **Added**: Provider Health Weather Map — Settings now shows a 24-hour reliability strip per
  provider, so you can see at a glance which hours a provider tends to have issues.
- **Added**: Community Stream Health Feed (opt-in, off by default) — turn on "Share Anonymous
  Stream Health Data" in Settings to see "X other users reported issues" banners for channels
  with recent problems, and help others see the same. Never uploads your provider URL,
  username, or password — only a one-way hash of the provider's host.

## v6.00 - 2026-08-13
- **Added**: Group Watch Voting — during a Watch Party, any member can start a live "What
  should we watch next?" poll. Others propose whatever's on their own screen, everyone votes
  in real time, and after 20 seconds the winning option automatically becomes the whole
  party's new content.
- **Added**: Time Capsule Rewatch Notes — leave a timestamped note while watching a movie or
  episode; anyone who watches that same title later can see notes pinned to the moments they
  were left at, and jump straight to them.

## v5.99 - 2026-08-13
- **Fixed**: Watch Party now shows a clear message ("Couldn't follow host's channel — not
  available on your provider") instead of silently freezing when a member's provider doesn't
  carry the live channel the host switched to.
- **Fixed**: Watch Party sync could occasionally use a device's own clock instead of the
  server clock for one drift correction, right as the host's state update was still saving —
  tightens up timing accuracy for members.

## v5.98 - 2026-08-13
- **Added**: Watch Party — start a session on any channel, movie, or episode and share a short
  code, others enter it to join and stay synced with you in near-real-time (same content,
  same play/pause, same position — corrects for drift automatically). Works over the internet,
  not just the same WiFi. Join from the player controls or Settings > Sync.
- **Added**: "Previously on..." recap — opening a series you haven't watched in 30+ days now
  shows a dismissible summary of the last couple episodes you finished, using each episode's
  own plot when your provider includes it.
- **Added**: per-provider data usage tracking in Settings — see how much streaming data each
  configured provider has used this month.

## v5.97 - 2026-08-13
- **Fixed**: Multi-View's Channels button vanished after picking the first channel, with no way
  to bring it back — the controls bar auto-hides after a few seconds and there was no way to
  reveal it again, making the second stream unreachable. Tapping the fullscreen area now brings
  the controls back (tapping the small tile still swaps it to fullscreen, unchanged).

## v5.96 - 2026-08-12
- **Fixed**: Multi-View's channel picker ignored the "USA Only" setting, showing every channel
  from every category regardless of the toggle. Now honors it like every other channel list.

## v5.95 - 2026-08-12
- **Fixed**: Multi-View's channel picker was completely unreachable on phone — it only opened
  via a TV remote's OK button, so every tile got permanently stuck on "Press OK to select
  channel" with no way to actually pick anything. Added a "Channels" button to the controls bar.

## v5.94 - 2026-08-12
- **Fixed**: Multi-View (dual-stream Picture-in-Picture) had no way to open it on phone — the
  screen worked but no button anywhere in the app actually launched it. Added a Multi-View icon
  to the top bar on both portrait and landscape.

## v5.93 - 2026-08-12
- **Added**: dual-stream Picture-in-Picture in Multi-View — watch one channel fullscreen with a
  second playing as a small draggable tile; tap the tile to swap it to fullscreen, audio follows
  whichever stream is fullscreen.
- **Added**: much faster search across Channels, Movies, and Series — switched to an indexed
  search instead of scanning the whole catalog on every keystroke, matters most on large
  55k-100k+ channel catalogs.
- **Added**: LAN Export in Settings > Diagnostics — shows a QR code + local URL so another
  device on the same WiFi can pull a debug bundle in its browser, no cloud, no credentials
  included. Server only runs while the dialog is open.

## v5.92 - 2026-08-12
- **Added**: long-press the Refresh button on Favorites for a quick primary-provider connection
  check (TCP ping + HTTP response time) — same test as Settings > Provider Speed Test, without
  leaving the Favorites tab.

## v5.91 - 2026-08-12
- **Fixed**: offline downloads had no storage-space safety net — a movie could fill a device's
  entire remaining storage with nothing to stop it. Downloads now refuse to start below 1GB
  free, and an active download auto-cancels if free space drops that low mid-download, with a
  toast explaining why.

## v5.90 - 2026-08-12
- **Added**: Offline downloads for Movies and Series — a Download button on every movie's
  detail page and a per-episode download icon on series pages (phone and TV). Shows live
  progress, tap to cancel mid-download, tap again when done to delete. Downloaded titles play
  from the device automatically — no connection needed, same Play/Resume buttons as always.

## v5.89 - 2026-08-11
- **Added**: Sort button (Rating, Year Newest/Oldest, Recently Added) to TV's Movies and Series
  screens — the sort options already existed but had no button to open them on TV, only the
  genre/Favorites/Watched filter chips were reachable.

## v5.88 - 2026-08-11
- **Added**: "Because You Watched" recommendations on Movies (pinned row, next to Favorites and
  Watched) and Series (filter chip) — surfaces unwatched titles similar to what you've actually
  finished, on both phone and TV.
- **Added**: New Episode Notifications — an opt-in Settings toggle (off by default) that checks
  your favorited series daily and sends a real notification when a new episode is available,
  tapping it opens straight to that show.
- **Fixed**: on TV, pressing Right from a Favorites channel row moved focus to the mini player
  but gave no visual indication it was focused — now shows a blue focus ring around the player,
  same as everywhere else in the app.

## v5.87 - 2026-08-11
- **Fixed**: the What's On Now strip on Favorites (phone and TV) didn't populate on a fresh
  app launch — it read the favorites list before it had actually loaded yet, so the strip
  stayed empty until switching to another tab and back. Now waits for real data first.

## v5.86 - 2026-08-11
- **Fixed**: cross-device sync's "Pull from Cloud" could report watch progress as merged even
  when the movie wasn't in this device's local catalog yet (nothing to attach the progress to),
  making the pulled movie silently never show up in Continue Watching/Watched History despite
  the sync reporting success. The result message now says "N movies skipped — not in this
  device's catalog yet" when that happens, instead of claiming a false success.

## v5.85 - 2026-08-11
- **Added**: Watched History — Movies now has a pinned "★ Watched" row (next to "★ Favorites")
  and Series has a "Watched" filter chip, both on phone and TV, showing movies/episodes you've
  actually finished (95%+ watched), independent of Trakt.
- **Added**: Settings > Trakt now shows what was actually last sent to Trakt (title + progress
  %), not just connection status — a scrobble can succeed with no error but still fall short of
  Trakt's own ~80% "watched" threshold, which used to look identical to a broken sync. This
  makes that case visible instead of a silent 0-matches result.

## v5.84 - 2026-08-10
- **Fixed**: on TV, pressing Left/Right on a live channel with the overlay hidden used to pop
  the overlay open. Now only OK/Enter opens the overlay — Left/Right with it hidden do nothing
  on Live TV, and always seek (never open the overlay) on movies/VOD.

## v5.83 - 2026-08-10
- **Added**: on phone landscape, the genre filter chip column (right side) can now be
  collapsed down to just its toggle button, freeing up width for the mini player.

## v5.82 - 2026-08-10
- **Changed**: on phone landscape, the What's On Now strip now sits directly below the mini
  player (under the currently-playing channel) instead of above the categories list.

## v5.81 - 2026-08-10
- **Fixed**: Favorites list rows could show a "NOW playing" program that had already ended or
  hadn't started yet, instead of what's actually airing — the row text picked the earliest EPG
  entry in the database rather than the one currently in progress (the same bug the What's On
  Now strip had, fixed in v5.77, but never applied to the row text itself). Now both agree.

## v5.80 - 2026-08-10
- **Added**: pull down to refresh on the Favorites tab — does a full re-sync from the server
  and reloads EPG/What's On Now, same as tapping Refresh but from a swipe gesture. Other tabs
  are unaffected.
- **Changed**: Settings → Stream & EPG — the EPG Refresh section is now the first card at the
  top, instead of being buried below the Player card.

## v5.79 - 2026-08-10
- **Added**: TV now has the same What's On Now strip as phone — shows below the search/genre
  row only while Favorites is open, tap a card to play that channel directly and jump straight
  to it in the Favorites list below. Auto-refreshes every 60 seconds while on Favorites.
- **Fixed**: TV's older long-press "What's On Now" dialog (Guide sidebar button) now also
  jumps to Favorites and highlights the picked channel after playing it, instead of just
  closing with no indication of where it landed.
- **Changed**: on phone, the 60-second Favorites auto-refresh now also updates each row's own
  "NOW: X • NEXT: Y" text, not just the What's On Now strip above the list — both stay in sync.

## v5.78 - 2026-08-09
- **Added**: tapping a card in What's On Now now scrolls the Favorites list below to that
  channel and highlights it, matching what happens when you tap a channel directly in the
  list.

## v5.77 - 2026-08-09
- **Fixed**: What's On Now cards could show a program that already ended (or hadn't started
  yet) instead of what's actually airing, with a progress bar that didn't match real time
  remaining — it was picking the earliest EPG entry in the database rather than checking which
  program is actually current. Now explicitly matches the currently-airing window.
- **Added**: What's On Now now refreshes automatically every 60 seconds while you're on the
  Favorites tab, so a card updates on its own once a show ends instead of only refreshing when
  you leave and come back to the tab.

## v5.76 - 2026-08-09
- **Fixed**: EPG could still show the wrong channel's schedule after v5.74/v5.75 — name
  matching strips region/country prefixes ("US:", "BR:", "NL:") along with HD/quality tags, so
  two entirely different regional channels (e.g. "US: ESPN HD" and "BR: ESPN HD") could
  normalize to the same key and silently share one channel's schedule. Names that match more
  than one channel are now excluded from matching entirely instead of guessed.

## v5.75 - 2026-08-09
- **Fixed**: refreshing the EPG after v5.74's matching fix didn't actually clear old, wrong
  guide data — the refresh only ever added/updated entries, so a channel that now resolves
  differently (or not at all) kept showing its stale mismatched schedule from before. EPG
  refresh now clears old data first, so a refresh actually reflects the corrected matching.

## v5.74 - 2026-08-09
- **Fixed**: EPG guide data could show a completely different show/movie than what a channel
  was actually playing. A fuzzy substring name-matching fallback (used when a provider's XMLTV
  feed and channel list names weren't byte-identical) could match the wrong channel entirely
  on a large catalog — e.g. "ESPN" matching "ESPN2" or "ESPN Deportes" — silently writing one
  network's schedule under a different channel. Removed; channels without an exact match now
  simply show no guide data instead of confidently wrong data.

## v5.73 - 2026-08-09
- **Fixed**: tapping a channel in Guide's list view opened fullscreen immediately instead of
  playing in the mini player first — it was starting the mini player then opening fullscreen
  right after, in the same tap. Now matches What's On Now and the Grid guide view: tap plays
  in the mini player, a separate tap on the mini player goes fullscreen.

## v5.72 - 2026-08-09
- **Added**: "What's On Now" strip at the top of Favorites — horizontal cards showing your
  favorited channels' currently-airing shows with a progress bar, tap to play instantly.
  Shows automatically whenever at least one favorited channel has live program data.

## v5.71 - 2026-08-09
- **Fixed**: landscape was missing the "Select All" button for Providers' Live/Movies/Series
  bulk-select entirely.
- **Fixed**: Providers' bulk-select (Live/Movies/Series) had no Done/Cancel bar in either
  orientation — the only way to finish was waiting 8 seconds for an idle popup, or manually
  deselecting everything. Now shows the same Done/Cancel bar as every other bulk-select mode.

## v5.70 - 2026-08-08
- **Fixed**: TV screensaver could kick in over the mini player while a channel was actively
  playing on the sidebar/home screen — that screen never told the system to keep the display
  awake during playback, unlike the fullscreen player. Screen now stays on while it's open.

## v5.69 - 2026-08-08
- **Fixed**: in landscape, pressing Back closed the app immediately with a single press. Now
  requires pressing Back twice within 2 seconds to exit, matching the TV app's behavior.

## v5.68 - 2026-08-08
- **Fixed**: Favorites drag-reorder in landscape had no Done/Cancel button at all — the
  landscape layout was missing that bar entirely, so there was no way to confirm or back out
  of a reorder short of leaving the screen.
- **Fixed**: in landscape, reordering Favorites could get interrupted by the channel list
  auto-collapsing back to just the mini player after 10s idle, even mid-selection — the timer
  is now paused for the whole time you're reordering.

## v5.67 - 2026-08-08
- **Fixed**: app could crash while browsing Favorites on memory-constrained devices with very
  large catalogs (55k+ channels) — a "Most Reliable" sort query was loading the entire channel
  reliability table in one go, which could exceed the database cursor's memory limit on
  low-RAM sticks. Now reads in small batches and can no longer crash the app if it fails.

## v5.66 - 2026-08-08
- **Added**: one-time backfill numbers every already-favorited US channel that didn't have one
  yet (including favorites pulled in via Sync) into the same cable-style genre blocks that new
  favorites get automatically. Runs once per device on first launch of this version.

## v5.65 - 2026-08-08
- **Changed**: auto-assigned favorite channel numbers now use cable-style genre blocks instead
  of one running count — Basic TV starts at 2, Movies (HBO/Showtime/etc.) at 100, Sports at
  200, News at 300, Kids at 400. Genre is detected from the channel's own category name.
- **Added**: the mini player now shows a channel's number next to its name (e.g. "5 · CBS
  Miami") whenever it has one assigned, both while playing and while browsing past it.

## v5.64 - 2026-08-08
- **Added**: favoriting a US channel (any network, sports category, or movie channel like
  HBO/Showtime) now automatically assigns it a short cable-style number, starting at 2 — no
  more manually setting numbers one by one. Unfavoriting clears the number so it's free for
  the next channel you favorite.
- **Added**: "Restore from Backup File" on the login screen — pick a backup file and it logs
  in using the credentials saved inside it directly, no typing required.

## v5.63 - 2026-08-08
- **Added**: custom channel numbers for US channels — long-press a US channel on TV to give it
  your own number, overriding the provider's number for both sort order and the remote's
  numeric channel-jump. Some providers number their US block in the tens of thousands
  (34783-46555 on this one), way out of reach of typing digits on a remote; this lets you pick
  memorable numbers of your own instead.
- **Fixed**: the remote's numeric channel-jump only accepted 4 digits (max 9999), which meant it
  could never reach a provider's US channels at all if they're numbered above that. Now accepts
  5 digits.

## v5.62 - 2026-08-07
- **Changed**: Back from TV Movies/Series now lands on the bare sidebar (no section
  auto-selected) instead of re-selecting whatever section was active before. Picking
  Favorites from there still jumps straight to whatever channel is playing in the mini
  player, same as always.
- **Added**: on the TV sidebar/mini-player screen, going 1 minute without any D-pad input
  hides the sidebar and lets the mini player fill the whole screen (video only, no
  controls/overlay). Any key press brings the sidebar back.

## v5.61 - 2026-08-07
- **Changed**: opening TV Movies/Series now pauses the mini player instead of leaving it playing
  silently behind the full-screen browse view.
- **Fixed**: Back from Movies/Series now always returns to whichever sidebar section you were on
  before, instead of jumping to Favorites whenever a channel happened to still be playing in the
  background. Playback resumes automatically when you back out.

## v5.60 - 2026-08-07
- **Fixed**: TV Series genre chips (Comedy/Drama/etc.) could get stuck showing only All and
  Favorites, with no genres ever appearing — happened when the show catalog was still loading
  the moment Series was opened; nothing rebuilt the chip row once the real data arrived.

## v5.59 - 2026-08-07
- **Added**: TV Series now has the same full-screen Netflix-style browse Movies got — search
  bar, genre filter chips, a "★ Favorites" folder, refresh button, and a large poster grid.
  Favoriting moved to the series detail screen (long-press a poster), same as Movies, with
  full D-pad support added there too.
- **Added**: explicit Search button next to the search box on TV Movies/Series — some Fire TV
  remotes don't reliably send the search keyboard's "Next" action, which read as the search box
  being broken.
- **Fixed**: picking a genre or typing a search on TV Movies could take several seconds to
  render on a large catalog — filtering/sorting now runs off the main thread instead of
  blocking the UI on every keystroke and chip tap.

## v5.58 - 2026-08-07
- **Fixed**: searching TV Movies could get stuck frozen on old results — backspacing a query
  down to 1 character left the previous, longer search's filtered grid on screen indefinitely
  instead of clearing back to the full list.
- **Fixed**: Back from TV Movies now returns to Favorites (focused on the actual channel) when
  a live channel is playing in the mini player, instead of landing on whatever section was open
  before Movies regardless of what's currently playing.

## v5.57 - 2026-08-07
- **Added**: refresh button on TV Movies (next to Back) — re-fetches the movie catalog without
  a trip to Settings.
- **Added**: "★ Favorites" folder chip on TV Movies, next to All — filters the grid to your
  favorited movies.
- **Fixed**: favoriting a movie on TV actually works now — long-press a poster to open its
  detail screen, then use the real "Add to Favorites"/"Remove from Favorites" button there. The
  poster grid's star icon is gone as a click target (it was a no-op) and now only shows as a
  small badge on titles you've already favorited.
- **Fixed**: the movie detail screen (opened via long-press) had no D-pad support at all — every
  button (Play/Favorite/Watch Trailer/Clear Progress/Back) is now focusable with a visible
  highlight ring and moves correctly with Up/Down.

## v5.56 - 2026-08-07
- **Changed**: TV navigation is back to the vertical sidebar (Favorites/Providers/Live/
  Categories/Movies/Series/Guide/Recordings/Settings) — reverted the horizontal top-bar/Home-
  screen redesign from v5.55.
- **Added**: sidebar now shows item counts (Favorites, Categories) and a clear "you are here"
  accent marker on the active section that stays visible even when D-pad focus moves elsewhere.
- **Added**: Providers shows a warning badge if any configured provider failed its last refresh.
- **Fixed**: pressing Left on the sidebar (e.g. from Providers) could exit all the way to the
  Home screen instead of doing nothing.
- **Changed**: TV Movies now opens full-screen — search bar, genre filter chips, and a large
  poster grid across every movie at once, instead of the old category-list drilldown. Loads a
  fast first page instantly instead of waiting on the full catalog.
- **Fixed**: TV Movies could show foreign-language titles even with English-only Movies enabled
  in Settings; search now waits for 2+ characters before filtering.
- **Fixed**: VOD seek bar/elapsed-remaining time in the player now auto-hides with the other
  controls instead of staying on screen the whole time.
- **Fixed**: fast-forward/rewind (Left/Right) on a movie no longer opens the on-screen controls
  first — it seeks directly. With controls open, Left/Right moves between buttons instead of
  skipping the movie.
- **Fixed**: player's bottom control buttons had no spacing between them; the seek bar and
  channel title could render on top of the button row instead of stacking above it.

## v5.55 - 2026-08-05
- **Added**: new TV Home screen — a Netflix/Plex-style hero banner + horizontal rows (Continue
  Watching, On Now, Favorites, Recently Added), replacing the old sidebar as the first thing you
  see on TV. The mini player now overlays the hero as a small corner window instead of filling the
  whole right side.
- **Changed**: TV's Live/Providers/Categories/Movies/Series/Favorites navigation is a horizontal
  top bar now instead of a full-height vertical sidebar — every section still works exactly the
  same, just reachable without leaving the screen behind.
- **Fixed**: Back button on TV now returns to the new Home screen from any section, instead of
  requiring a second Back press to exit the app entirely (that behavior no longer made sense once
  Home became a separate screen in front of it).
- **Fixed**: D-pad navigation on TV could get stuck unable to reach the top nav bar, or silently
  snap back to the previous screen after a few seconds, while browsing a category list.
- **Fixed**: pinning a favorite channel to a genre (Pin to Genre) could silently revert back to
  Unsorted after the app's periodic channel refresh — the pin wasn't being carried forward when
  channel data resynced from the provider.
- **Fixed**: Pin to Genre had no visible effect on a channel already filed in a custom chip/folder
  — folder membership always took priority over the pin. Pin to Genre now clears the channel's
  folder assignment too, so picking a genre actually moves it there.

## v5.54 - 2026-08-03
- **Added**: Favorites drag-reorder is back — long-press a favorite, tap "Reorder Favorites,"
  drag the handles to arrange them, then tap Done. Works across primary and other-provider
  favorites mixed together in one list (only available from the unfiltered "All" genre view).
- **Added**: bulk-select now offers a Hide option alongside Favorite, on Live, the combined Live
  tab, and Providers channels — previously only single channels could be hidden one at a time.
  Hiding a Providers/other-provider channel is new; only your main provider's channels could be
  hidden before.
- **Added**: channel rows now show the category a merged/other-provider channel came from, next
  to the provider name (e.g. "LEPTIS · SPORTS"), on Live, Favorites, and Providers.
- **Changed**: TV Favorites goes straight to your full favorites list with genre filter chips at
  the top, matching the phone — no more picking a folder/genre tile first.
- **Fixed**: switching categories for a merged/other-provider channel list could lag noticeably
  for large providers — a missing database index meant every tap re-scanned the whole table.

## v5.53 - 2026-08-01
- **Fixed**: "USA Only Channels" could reduce a provider's entire Live category list to zero —
  the filter only recognized an exact "US" tag (e.g. "US | ESPN"), but some providers tag their
  USA content as "USA" instead (e.g. "AM | USA SPORTS"), so every one of that provider's
  categories was silently filtered out. Confirmed and fixed via live testing after a newly added
  provider's channels refreshed successfully but showed zero categories in the Providers tab.
- **Added**: global search now also matches EPG program titles/descriptions, not just channel/
  movie/show names — a result shows "Airing: <program>" and jumps straight to that channel.
- **Added**: a real HDR/Dolby Vision badge in the player, based on the actual decoded video
  stream rather than guessing from the channel's name (which the existing SD/HD/FHD/4K tag
  already did and still does for list views before playback starts).

## v5.52 - 2026-07-31
- **Fixed**: v5.51 fixed the launch crash on Android 7.1-8.1 devices but missed the same
  `getLongVersionCode()` API-28 crash inside Settings (phone and TV) — tapping Settings on an
  API 25-27 device (e.g. Fire TV Stick 4K) crashed immediately. Every remaining occurrence of the
  unguarded call across the app has been swept and fixed. Confirmed fixed via live install.

## v5.51 - 2026-07-31
- **Fixed**: a real crash on launch on Android 7.1-8.1 devices (API 25-27, including the Fire TV
  Stick 4K v5.50 was meant to fix) — `PackageInfo.getLongVersionCode()` requires API 28 and throws
  `NoSuchMethodError` on older devices, which a plain try/catch didn't catch since it's an Error,
  not an Exception. Confirmed fixed via live install on a Fire TV Stick 4K.

## v5.50 - 2026-07-31
- **Fixed**: lowered minimum Android version from 8.0 to 7.1 (API 26 → 25) — some older Fire TV
  Stick 4K units (Fire OS 6 / Android 7.1) couldn't install the app at all ("problem parsing the
  package"). Every API-26-specific code path was already guarded with a version check, so this
  only expands device support, no behavior changes on newer devices.
- **Fixed**: a favorited channel restored via cloud sync kept showing whatever provider nickname
  was cached at the time it was last refreshed, even after the provider was later renamed or
  swapped between primary/secondary — now resolved live so it always reflects the provider's
  current name.
- **Added**: the primary provider's nickname now shows underneath blue-star favorites in the
  Favorites tab, matching the tag other-provider (merged) favorites already showed.

## v5.49 - 2026-07-31
- **Fixed**: merged/secondary-provider EPG matching silently lost data for any channel that
  shared its network's EPG id with another channel (e.g. "USA Network HD/WEST/EAST" or
  "TNT HD/SD" all use one shared id) — only the last channel processed for that id ever got
  matched, so every other variant showed no program data even on an otherwise-successful guide
  fetch. Confirmed via live testing: raised the match rate from 104/213 to 134/213 favorited
  channels on one account.
- **Added**: a provider label (e.g. "Primary" or the merged provider's nickname) on each row in
  the phone's Grid/Timeline Guide view, so it's clear at a glance which provider's EPG populated
  that row.
- **Added**: a manual refresh button on the Guide tab's "What's On/Grid" row (phone, both
  portrait and landscape) that forces a fresh EPG fetch, matching the Grid/Timeline view's
  existing refresh button.
- **Added**: bulk-select on the Favorites tab — long-press a channel, choose "Select (bulk remove
  from favorites)", then tap more channels before removing them all at once. Known issue: removing
  a mix of primary and other-provider favorites in one batch can leave the other-provider channels
  still showing until the tab is reopened.

## v5.48 - 2026-07-30
- **Fixed**: a real crash (SQLiteException: too many SQL variables) when the Guide tab tried to
  load EPG for an account with a large number of favorited channels/categories — the query
  passed every stream ID into one unbounded database call instead of chunking it, which could
  exceed SQLite's parameter limit and crash the entire app. Confirmed via a real crash log.
- **Added** (TV): the Guide panel now includes favorited merged/secondary-provider channels and
  their program data, matching what the phone's full-screen Guide already did — previously TV's
  Guide only ever showed the primary provider.
- **Fixed**: a merged provider's own custom EPG URL (Settings → Providers → Edit → EPG URL) was
  never actually used when fetching that provider's guide data — it's now tried first, falling
  back to the provider's default guide path.
- **Fixed**: the merged-provider "invalid response" error message now explains that network
  interference or a flaky provider server is a common cause, not just an account problem.
- **Changed**: the merged-provider guide fetch's per-server time budget raised from 15 to 45
  seconds, giving a large catalog on a slower connection a real chance to finish.

## v5.47 - 2026-07-30
- **Fixed**: a real out-of-memory crash from parsing a large XMLTV EPG feed for a merged
  provider — when more than one provider's guide data refreshed at the same time, a shared
  (non-thread-safe) date parser could get corrupted by the concurrent access and spiral into a
  runaway allocation loop until the app ran out of memory. Each fetch now gets its own parser
  instance.
- **Added**: the mini player now respects the Subtitles setting (Settings → Stream) — it was
  never applied there before, so a channel with subtitle tracks played without them in the
  mini player regardless of your subtitle language/on-off preference, even though fullscreen
  playback already honored it.

## v5.46 - 2026-07-30
- **Fixed** (phone, portrait): the search field's clear (X) button was floating outside the
  search box, off to the left near the menu button, instead of inside it — same layout mistake
  just fixed in landscape. It now sits inside the search box, right-aligned, in both
  orientations.

## v5.45 - 2026-07-29
- **Changed** (phone, landscape): the search field's clear (X) button now sits inside the
  search box on the right edge, matching how it's positioned everywhere else — it was
  floating outside the box after being added in the previous release.

## v5.44 - 2026-07-29
- **Fixed** (phone, landscape): the search field's clear (X) button — already present in
  portrait — was a permanently-hidden placeholder in landscape, so there was no way to clear
  the search text and dismiss the keyboard/cursor in one tap. Now a real, working button next
  to the search field, matching portrait's behavior.

## v5.43 - 2026-07-29
- **Fixed**: a crash right after launch if a favorited channel belonged to a currently-disabled
  provider — the background favorites health-check tried to build a stream URL for it and
  crashed the whole app instead of just marking it unhealthy. This became newly reachable after
  v5.41 stopped deleting a disabled provider's favorites (which previously masked it).
- **Added** (Mosaic/Multi-View): a 2-tile (1×2) layout option, in addition to the existing 2×2
  and 2×3 grids — tap the grid-size button to cycle through all three.

## v5.42 - 2026-07-29
- **Fixed**: Backup/Restore (manual and automatic, phone and TV) didn't save whether a provider
  was enabled or disabled — restoring a backup silently re-enabled every previously-disabled
  provider. Backups now correctly preserve and restore that state.

## v5.41 - 2026-07-29
- **Fixed**: enabling/disabling ANY configured provider (Settings → Providers, phone and TV)
  was wiping merged favorites and folder assignments for EVERY configured provider, not just
  the one being toggled — a disabled provider's favorites could never come back even after
  re-enabling it, since the underlying data needed to restore them had already been deleted.
  Disabling a provider no longer touches any saved data at all; it's just hidden from
  Favorites/browsing until re-enabled, exactly as it was before.

## v5.40 - 2026-07-29
- **Fixed**: a merged provider with a large channel catalog could time out fetching channels on
  a slower connection (a VPN, or a weak signal) even though the login itself succeeded — the
  per-provider fetch budget was a fixed 15 seconds, confirmed too tight for this case on a real
  device. Raised to 45 seconds.
- **Changed**: the merged-provider "invalid response" error message now explains that this is
  often caused by network interference (a router/ISP blocking or filtering the connection, or a
  weak/unstable signal corrupting the response) rather than always being a provider account
  problem — confirmed via a real case where the same provider worked fine on cellular and on
  another device's network, but failed only on one specific Wi-Fi.

## v5.39 - 2026-07-29
- **Fixed**: a merged/secondary provider with a large channel catalog could get stuck refreshing
  forever with channels never appearing — the whole catalog was written to the database as one
  giant transaction, and on slower storage that single commit could take minutes, blocking every
  other database read (including the one populating the channel list) the entire time. Now
  written in chunks, same fix already applied to VOD/series sync for the same reason.
- **Fixed**: a merged-provider refresh failure (bad/expired login, provider returning an invalid
  response instead of channel data, a timeout) was silently swallowed everywhere except one
  specific Settings button — every refresh path now shows the real reason instead of leaving
  stale/empty channels with no explanation. A garbled/non-JSON provider response now reports
  clearly as a likely expired or disabled login instead of a raw parser error.

## v5.38 - 2026-07-29
- **Added**: a recording that fails now posts a system notification with the failure reason
  (e.g. provider connection-limit rejection) — previously a failed recording was completely
  silent unless you happened to open the Recordings screen. Tapping the notification opens
  Recordings.

## v5.37 - 2026-07-29
- **Added** (Settings → Display, phone): Auto-Clear Continue Watching — Never / 7 / 30 / 90
  days. An abandoned in-progress movie or show is automatically cleared from Continue Watching
  once it's been untouched that long, the same way recordings already auto-delete. It reappears
  automatically if you actually resume it later.

## v5.36 - 2026-07-28
- **Changed** (phone Settings): Subtitle Style (size, offset, bold, colors, outline) moved out
  of the Display section into Stream & EPG's "Audio, Subtitles & Language" dropdown, alongside
  the existing subtitle language setting — both are subtitle-related, so they now live in one
  place instead of two.

## v5.35 - 2026-07-28
- **Fixed**: Guide "Remind Me" notifications fired at the exact moment a program started —
  by the time you saw it, the show had already begun, giving zero time to actually switch
  over. Now fires ahead of time instead.
- **Added** (Settings → EPG, phone and TV): Remind Me Lead Time — how many minutes before a
  program starts the reminder notification fires (At start time / 1 / 5 / 10 / 15 min before).
  Defaults to 5 minutes.

## v5.34 - 2026-07-28
- **Added** (Settings → Stream, phone and TV): Live Reconnect Speed — Aggressive/Normal/Patient,
  controls how fast a live channel keeps retrying and how long it waits between attempts after a
  dropped or stalled connection. Normal (default) matches the previous fixed behavior exactly;
  Patient is useful for slower or less reliable providers.

## v5.33 - 2026-07-28
- **Added**: recordings can now be cast to Chromecast, same as live channels and movies — the
  local file is served over the phone/TV's own network to the receiver, with seeking support.
- **Added**: a finished recording can now be added to your Trakt collection (marks it "owned",
  separate from watched-history) — only shown once Trakt is connected, using the program title
  captured from the guide at record time.

## v5.32 - 2026-07-28
- **Added**: scheduling a recording now also warns if you're currently watching a live channel
  on the same provider — the same connection-limit collision risk as two overlapping
  recordings, previously only checked against other scheduled recordings.
- **Added**: home screen widget can now show Continue Watching (in-progress movies and shows)
  instead of live channels — pick the mode in the widget's configure screen (long-press it,
  tap Edit). Tapping a movie resumes it directly; tapping a show opens its episode picker.
- **Changed**: tapping Play on a finished recording now plays it in-app (same player used for
  live TV and movies) instead of always opening an external video player — this also means
  recordings can now scrobble to Trakt, using the program title captured from the guide at
  record time. Opening with an external player is still available via Share.

## v5.31 - 2026-07-28
- **Fixed**: a manually-triggered "Quick Backup Now" could get silently deleted by the next
  weekly automatic backup once you had more than 5 backups total — they now use separate
  filenames so each has its own retention and can never prune the other.
- **Added**: "Manage Backups on This Device" now shows each backup's file size, whether it's
  Manual or Auto, and a total count/size in the title. Restoring a backup now shows a summary
  of what's actually in it (favorites, extra providers, in-progress movies/shows) before you
  commit, instead of a blind generic warning.

## v5.30 - 2026-07-28
- **Added**: a FAILED recording now shows why it failed instead of just "FAILED" — including
  specifically identifying when your provider rejected the connection because another stream
  (live viewing or another overlapping recording) was already using your account's connection
  limit.

## v5.29 - 2026-07-28
- **Added**: "Remove Padding" action on finished recordings (phone and TV) — trims the ~20
  seconds of pre-roll/post-roll buffer every recording captures. Re-encodes and replaces the
  file, so it takes roughly as long as the automatic post-recording compression does.

## v5.28 - 2026-07-28
- **Added**: Guide search now also matches airing/upcoming program titles, not just channel
  names — searching "NFL" now finds any channel currently airing something with NFL in the
  title, not just a channel literally named that. Already covered every configured provider.

## v5.27 - 2026-07-27
- **Added** (TV Settings → Stream): Channel Change Speed — Instant (default, unchanged), Fast,
  Medium, or Slow. Adds a short delay after the last D-pad channel-up/down press before actually
  switching, so rapid button-mashing settles on one channel instead of flickering through several.

## v5.26 - 2026-07-27
- **Added**: home screen widget is now configurable — choose up to 10 specific favorite channels
  to show instead of always the 10 most recent favorites. Re-add the widget or long-press it and
  tap "Edit" to configure an existing one.

## v5.25 - 2026-07-27
- **Fixed** (internal): the home screen widget kept its own separate, hand-maintained copy of
  the database migration list, which had already fallen behind the main app's — it hadn't broken
  anything yet, but the next schema change would have crashed the widget outright. Both now share
  a single migration list that can't drift apart again.

## v5.24 - 2026-07-27
- **Fixed**: tapping a channel in the home screen widget didn't actually open that channel — it
  just launched the app generically due to a mismatched intent key. Now jumps straight to the
  tapped channel, same as "Play This Channel" elsewhere in the app.
- **Fixed**: Picture-in-Picture always forced a 16:9 window regardless of the actual video,
  letterboxing 4:3 SD channels and other non-16:9 content. Now matches the real video shape.
- **Fixed**: app launch did a small synchronous disk read (for the AMOLED black setting) before
  drawing the first frame, on every single launch — now reads it without blocking startup.

## v5.23 - 2026-07-27
- **Added**: "Skip to Next Episode" button appears during the last minute of a series episode —
  jump straight to the next episode without waiting through the credits for the end-of-episode
  Up Next prompt.

## v5.22 - 2026-07-27
- **Added** (Settings → Stream & EPG): Autoplay Next Episode toggle — on by default. The Up Next
  prompt (10s countdown, cancelable) that already existed now also works across season
  boundaries, instead of stopping dead at the last episode of a season.

## v5.21 - 2026-07-27
- **Changed**: removed the embedded in-app trailer player, which didn't reliably play trailers.
  "Watch Trailer" on Movie/Series detail screens now opens the trailer directly in the YouTube
  app (or browser) instead.

## v5.20 - 2026-07-27
- **Fixed**: the "Watch on YouTube" fallback from v5.19 only appeared for two specific trailer
  error codes — other error codes (a generic player error, invalid request, etc.) still showed
  just a toast with no way to actually watch it. Now every trailer playback error shows the
  Watch on YouTube fallback.

## v5.19 - 2026-07-27
- **Fixed**: some trailers failed with "Video unavailable" in the embedded player (the uploader
  disabled embedded playback for that specific video — a YouTube-side restriction, not a bug).
  Now shows a clear message with a "Watch on YouTube" button instead of a dead black screen.

## v5.18 - 2026-07-27
- **Added**: "Watch Trailer" button on Movie and Series detail screens — plays the provider's
  YouTube trailer in an embedded player, when one is available for that title.
- **Fixed**: the Guide (EPG) screen silently showed a blank list on a fresh install with no
  network connection yet — now shows a clear "No guide data available" message instead.

## v5.17 - 2026-07-27
- **Added** (TV Settings): Provider Speed Test — tests every configured provider's latency at
  once, same feature the phone app already had. TV previously only had Provider Health, not
  Speed Test.

## v5.16 - 2026-07-27
- **Fixed**: Settings → "Check for Update" showed an empty "What's new" popup — it only tried to
  read the changelog as a JSON array, but it's actually published as a plain string. Now falls
  back correctly, same as the automatic update popup already did.

## v5.15 - 2026-07-27
- **Added**: a quality badge (SD/HD/FHD/4K) on channel tiles across Live, Favorites, Providers,
  Continue Watching, and Search — parsed from the channel name itself, so duplicate channels
  from different providers are easier to tell apart at a glance.

## v5.14 - 2026-07-27
- **Added** (Settings → Stream & EPG): Audio Passthrough Fallback — forces stereo audio instead
  of Dolby/DTS passthrough for TV boxes that produce no sound at all on channels/movies with
  surround audio when no receiver is connected. Off by default.
- **Added**: the player now reconnects immediately when the network changes (e.g. WiFi to
  cellular on phone) instead of waiting for the stream to error out or stall on its own.

## v5.13 - 2026-07-27
- **Fixed**: backups (manual and automatic) were missing several real settings — accent color,
  AMOLED black, external player choice, tunneled playback, DV7 fallback, extra buffering, silent
  self-update, crash reporting toggle, and the recording folder name/auto-delete setting. All are
  now included and restored, so a restore actually gets your setup back exactly as it was.

## v5.12 - 2026-07-26
- **Added** (Settings → Backup): a "what to include" picker before every manual backup — choose
  whether to include Favorites & folders, Watch history & resume progress, Extra providers &
  their favorites, and Subtitle style. Login and core settings are always included.
- **Fixed**: weekly automatic backups were silently missing extra-provider favorites and all
  VOD/series watch progress that manual backups already included — auto-backup now includes
  the same full set of data.

## v5.11 - 2026-07-26
- **Fixed** (Mosaic multi-view): the channel picker's search only ever listed primary-provider
  favorites — a favorite from a secondary/extra provider couldn't be put in a Mosaic tile at all.
  It now searches and plays channels from every configured provider.

## v5.10 - 2026-07-25
- **Changed** (History tab): long-press a Continue Watching movie or series to select it,
  tap/long-press others to add to the selection, then use the bulk-select bar to Select All or
  clear everything selected in one go — replaces the old single "Clear All" confirmation button.

## v5.9 - 2026-07-25
- **Added**: "Clear All Continue Watching" button on the History tab, alongside the existing
  long-press-to-remove.
- **Added** (Recordings): storage folder name is now customizable (Settings icon on the
  Recordings screen), and recordings can be set to auto-delete after 7/14/30/60/90 days.
- **Added**: automatic crash reporting (on by default, toggle in Settings → Sync → Diagnostics)
  so bugs can be found and fixed without needing a manual debug report.
- **Added**: Search All Providers — a new search icon in the top bar searches every configured
  provider (primary + all extra providers) at once across Live/Movies/Series, tagging each
  result with which provider it came from.

## v5.8 - 2026-07-25
- **Added**: long-press a Continue Watching movie or series on the History tab to remove it from
  the list without losing your resume position — it reappears automatically once you actually
  resume watching it.
- **Added** (Settings → Stream & EPG): Preferred Audio Language and Preferred Subtitle Language —
  when a stream offers multiple language tracks, automatically picks the one you chose instead of
  the stream's default. Depends on your provider tagging tracks with language info.

## v5.7 - 2026-07-25
- **Changed** (phone): reordered Settings tabs — Providers now follows Display, Backup and Sync
  moved above Updates, and Updates is now the last tab before Logout.

## v5.6 - 2026-07-25
- **Fixed**: History tab was silently broken — it only ever showed recently-watched channels;
  a dead code path tried to show in-progress movies but never actually rendered them, and
  in-progress series weren't tracked at all. Replaced with a unified tab showing three labeled
  sections: Recently Watched (channels), Continue Watching Movies, and Continue Watching Series,
  each live-updating and tappable to resume.

## v5.5 - 2026-07-25
- **Added** (TV): finished Providers D-pad parity — Movies and Series now have D-pad-reachable
  favorite stars and bulk-select (long-press to start, tap to toggle, second long-press for
  Select All/Deselect All), matching Channels. Movies/Series bulk-select hides selected titles
  (same as the phone app), reachable via the shared bulk-select bar's "Hide Selected" button.

## v5.4 - 2026-07-25
- **Added**: "★ Favorites" section header for Series too (primary and merged/Providers), same
  treatment Movies got in v5.3.
- **Added** (TV, in progress): Providers Channels now has bulk-select — long-press a channel to
  start selecting, D-pad-reachable "Select All" bar, same as primary channels already had.

## v5.3 - 2026-07-24
- **Added**: pinned "★ Favorites" entry at the top of the primary Movies category list, and a
  "★ Favorites" section header above your favorited titles in both primary and merged/Providers
  Movies lists.
- **Added**: merged/Providers Movies now has a Sort button (Rating, Year Newest/Oldest, Recently
  Added), matching the primary Movies tab — previously missing entirely.
- **Added**: "English Movies & Series Only" now also filters merged/Providers Movies and Series
  (categories and titles), not just the primary provider's.
- **Fixed**: tapping the pinned Movies favorites entry (or any category) could silently snap back
  to the first category a moment later — a background re-emission of the category list was
  re-triggering the auto-select-first-category logic on every refresh, not just on first entry.
- **Fixed**: merged Movies/Series refresh was timing out after 15 seconds even while genuinely
  still downloading a large catalog — raised to 60 seconds so it isn't cut off mid-fetch.
- **Fixed**: the Movies/Series sort button was easy to miss (unlabeled, same icon as the main
  menu button, and could render partially behind a phone's front-camera cutout) — now has a
  distinct icon, a "Sort" label, and sits clear of the camera cutout.
- **Changed**: video zoom now cycles through 2 modes (Best Fit, Zoom In) instead of 13 — the
  extra steps were rarely used and made the on-screen cycle tedious; Zoom In always visibly
  crops in regardless of the stream's reported aspect ratio.
- **Fixed**: Trakt "Sync Watched History" now shows matched shows as a tappable list that opens
  straight into that show's detail page, instead of just a summary count.
- Various TV interface improvements to Providers (Channels/Movies/Series mode row, D-pad
  reachability for favorite stars, bulk-select bar, cold-boot resume) — still a work in progress.

## v5.2 - 2026-07-23
- **Fixed**: merged/secondary-provider favorites (channels, movies, shows) could silently
  disappear after an update, even with Cloud Sync — favorites/folders for a provider whose
  channel list hadn't refreshed on this device yet were dropped instead of being retried, so
  only category picks (which don't need that data) survived a Sync Down. They're now queued
  and applied automatically as soon as that provider's channels/movies/shows are cached.
- **Fixed**: two overlapping merged-provider refreshes (e.g. a cold-start auto-refresh
  overlapping a manual refresh tap) could race each other and silently drop favorite state.
  Refreshes now wait for any already-in-progress refresh instead of running concurrently.
- **Added**: Settings' Provider Speed Test now checks every active provider (primary and all
  enabled merged providers), not just the primary, showing TCP ping and HTTP response time
  for each.
- **Added**: accent color picker now includes four named two-color gradient presets (Sunset,
  Ocean, Berry, Aurora) alongside the existing flat colors — shows as a real gradient on the
  tab indicator bar, with the rest of the UI using the gradient's first color same as a plain
  accent pick.

## v5.1 - 2026-07-23
- **Added**: merged/secondary-provider channels now get the same "channel changer" as the
  primary provider in fullscreen — D-pad up/down (or the on-screen prev/next zones on touch)
  zap through that provider's channel list within the same category, wrapping around, with
  the same channel-name/EPG popup.
- **Fixed**: right after installing an update, resuming the last-played channel could
  occasionally revert to a primary-provider channel instead of the merged/secondary-provider
  channel that was actually playing — a cold-start refresh of the merged-channel cache could
  briefly wipe and re-add that provider's rows at the exact moment the resume logic looked
  for it. It now retries for a few seconds instead of giving up on the first miss.

## v5.0 - 2026-07-23
- **Fixed**: casting a raw live .ts channel could leave its background connection/thread
  running after you stopped casting or switched channels, since nothing ever told the
  in-flight network read to actually stop. It now cancels cleanly the moment casting ends.

## v4.99 - 2026-07-23
- **Fixed**: casting a channel (Chromecast) showed the channel name but a black screen, for
  both primary and merged/secondary providers on some channels — any channel served as a raw,
  unsegmented live .ts stream (common on IPTV panels, not just this app) can't be handed to
  the Cast receiver directly; its video pipeline only understands segmented media (HLS/DASH/
  progressive MP4). The proxy now repackages a raw live .ts stream into real, properly
  packet-aligned HLS segments on the fly so casting works for those channels too.
- **Fixed**: a stale background update could force-show the Favorites genre-filter chip row
  ("All/Sports/Entertainment/...") on other tabs, most noticeably Providers, after switching
  tabs a few times.

## v4.98 - 2026-07-22
- **Fixed**: merged/secondary provider favorites (and other app data) could get silently
  reverted after installing an update — the app had Android's whole-device Auto Backup
  enabled with no exclusions, which some phones use to restore a stale snapshot of the
  entire app database right after a reinstall/update. Disabled it; the app already has its
  own dedicated cross-device sync for continuity.
- **Added**: Providers refresh (Live/Movies/Series) now shows a real progress bar with a
  running count ("Loading movies… 2/3 providers, 4,200 movies") instead of a tiny, easy-to-
  miss spinner.
- **Added**: checkbox-based bulk-hide for Providers > Movies (merged VOD) — long-press to
  select, matching the same flow Series already got.
- **Added**: merged/secondary-provider movies now track watch progress and resume where you
  left off. Tapping one opens a new detail screen (poster, rating, category, provider,
  Play/Resume, Favorite, and Clear Progress) instead of playing immediately.

## v4.97 - 2026-07-22
- **Fixed**: exiting fullscreen (or rotating the phone) while watching a merged/secondary
  provider channel always kicked you back to Favorites instead of that channel's own
  Providers folder.
- **Fixed**: on a true cold start (app fully killed, not just backgrounded), the app now
  reopens straight into whichever channel/folder you last had playing — including merged
  providers, which previously always got silently overwritten back to your primary
  provider's last-watched channel by two separate startup code paths.
- **Added**: the currently-playing channel is now highlighted in the combined Live tab
  (portrait, landscape, and after returning from fullscreen), matching Favorites' existing
  highlight.
- **Added**: checkbox-based bulk-select for channels (Live tab, both primary and merged
  providers) and Providers > Movies/Series categories — long-press once to turn on
  checkboxes, tap more to select, then an 8-second idle prompt offers to commit (favorite/
  hide) or unselect everything, instead of a silent auto-commit.
- **Added**: hide individual shows in bulk (Series, both primary and merged providers) via
  the same checkbox flow — permanently removes them from the list.
- **Added**: a "Clear Progress" button on a movie's detail screen, so a partially-watched
  movie you don't want to finish can be dropped out of "Continue Watching" and the
  watched-first sort.
- **Fixed**: Providers > Live's guide text (now/next) used to fetch one network call per
  channel with a pacing delay, making the whole tab feel slow to finish loading — it now
  shows cached guide data instantly and does one bulk request per provider instead.
- **Fixed**: the "Show Hidden Categories" toggle in Providers > Movies/Series appeared at
  the top of the list, ahead of your actual categories — moved to the bottom.
- **Fixed**: the search box's clear (X) button removed the text but left the keyboard/
  cursor active — it now also dismisses the keyboard.

## v4.96 - 2026-07-22
- **Fixed**: on the car-box/head-unit (landscape), the Providers tab's refresh icon shared its
  touch area with the "PROVIDERS" tab button underneath it — on a less-precise touchscreen, a
  tap meant for refresh could easily land on the tab instead (a no-op if already on that tab),
  making refresh look like it did nothing. Both buttons now have clearly separated touch areas,
  and the refresh icon's tappable area is larger.

## v4.95 - 2026-07-22
- **Added**: hide categories in Providers > Movies and Providers > Series — long-press a
  category to select it (and more), then hide the selection with one tap. Hidden categories
  disappear from the list entirely; a "Show Hidden Categories" link appears at the top
  whenever a provider has any, letting you reveal (dimmed) and tap one to unhide it.
  Independent per mode and per provider, and survives Backup/Restore and cross-device Sync
  on both phone and TV.

## v4.94 - 2026-07-22
- **Added**: the floating PiP corner box (drag to move, pinch to resize, tap to restore) now
  works in landscape — it was built portrait-only and was an invisible placeholder in
  landscape (the mode car-box/head-unit devices are always in). Also added landscape's sync
  progress indicator (shown while a large Movies/Series catalog is downloading), which had
  the same gap.
- **Fixed**: on TV, system Picture-in-Picture (triggered by pressing Home while a live channel
  plays) could leave you stuck with no way back, since TV remotes have no swipe/tap gesture to
  exit it like phone does — TV no longer auto-enters PiP at all; phone is unaffected.

## v4.93 - 2026-07-22
- **Fixed**: in landscape (always the case on a car-box/head-unit device), the Providers tab's
  Live/Movies/Series row and the Guide tab's What's On/Grid row were both entirely missing —
  landscape uses its own layout file that never got these rows added when they shipped in
  portrait, so Movies/Series browsing inside Providers was unreachable there. Also fixed
  landscape's provider refresh button always refreshing Live channels regardless of which
  Providers mode was active.

## v4.92 - 2026-07-22
- **Fixed (TV)**: the provider enable/disable toggle added in v4.91 wasn't reachable by D-pad
  as its own row — it's now inline on the provider's own row (tap the row to enable/disable,
  a separate "Options" button on the same row opens Switch/Edit/Update/Remove), with both
  independently focusable.
- **Changed**: Guide's "What's On" and "Grid" buttons moved out of the top search bar into
  their own row under the main tabs (matching the Providers tab's Live/Movies/Series row),
  visible only while the Guide tab is active.

## v4.91 - 2026-07-22
- **Fixed**: the Guide tab's list view could show two "▶ NOW" entries for the same channel
  when a provider's EPG had overlapping or back-to-back program times — now only the program
  whose time window actually contains the current moment is marked NOW.
- **Fixed**: every movie/show star showed as favorited in Movies and Providers > Movies/Series,
  even ones never favorited — a leftover fixed blue tint on the star icon made an unfavorited
  star hard to tell apart from a favorited one against most poster art.
- **Fixed**: long-pressing a category in Providers > Movies/Series incorrectly favorited/pinned
  the whole category, a Live-only concept that Movies/Series were never meant to have.
- **Added**: per-provider enable/disable toggle in Settings (phone and TV) — disabling a
  provider hides it from the Providers tab and skips it in refreshes/health checks, but keeps
  its saved login so you can turn it back on anytime with nothing to re-enter.
- **Added**: a "★ Favorites" entry at the top of each Providers-tab mode's provider list (Live,
  Movies, Series independently) — aggregates that mode's favorited items across every
  configured secondary provider in one place.
- **Changed**: the Providers tab's Live/Movies/Series control is now three separate buttons in
  their own row under the main tabs, instead of one button that cycled through the three modes.

## v4.90 - 2026-07-21
- **Added**: the Providers tab can now browse Movies and Series from every secondary provider,
  not just Live channels — a new Live/Movies/Series toggle switches the whole browse tree.
  Merged movies play directly; merged series open the same season/episode picker as your
  primary provider's shows, fetched from that show's own server.
- **Added (TV)**: bulk-select-to-favorites, Hide Channel, and Channels Like This — previously
  phone-only, now reachable via the same D-pad long-press menu on TV.
- **Added (TV)**: "Move to Folder" for merged/Providers channels — previously TV's long-press
  menu was missing this option that phone already had.
- **Added (TV)**: sort options for Movies and Series (long-press-free — same sort button Live
  already had), and long-press "Guide" for What's On Now/Up Next, long-press "Series" for
  Continue Watching — all previously phone-only.

## v4.89 - 2026-07-21
- **Added**: "Backup to file" now includes VOD/series watch progress and per-episode watched
  state — previously only cross-device Sync carried this over, so restoring a backup file
  reset every movie/show back to the beginning even though favorites came back correctly.

## v4.88 - 2026-07-21
- **Fixed**: "Backup to file" crashed with a database-on-main-thread error before the file was
  ever written, since the system had already created an empty placeholder file at the chosen
  location — leaving a 0-byte file behind with no error shown, and causing v4.87's own
  "verify the write" safeguard to never actually run. The backup data is now built entirely off
  the main thread, so this can no longer crash past the error handling.

## v4.87 - 2026-07-21
- **Fixed**: "Backup to file" could silently write a 0-byte file on some Downloads/file-manager
  storage providers, with no error shown — any backup restored later from that file would fail
  with "End of input". The write now happens in explicit truncate mode and is verified by
  reading the file back before saying "Backup saved"; a bad write now shows "Backup failed"
  immediately instead of only surfacing on a later restore.

## v4.86 - 2026-07-21
- **Added**: the Live tab now merges the primary provider with every configured secondary
  provider into one combined, color-coded list — tapping a category shows that provider's
  channels, same as before but now covering all your providers at once.
- **Added**: the Categories tab now shows pinned/favorite categories from every provider (not
  just the primary), same color-coding as Live.
- **Fixed**: restoring a backup via "Restore from file" could crash the app if the picked file
  couldn't be read or parsed — it now shows a "Restore failed" message instead, matching the
  other restore path's error handling.

## v4.85 - 2026-07-21
- **Fixed**: switching your primary provider used to wipe every OTHER configured provider's
  favorites/folders too — now only clears the old primary's own data.
- **Added**: favorites, folder assignments, and pinned categories for other providers are now
  included in Backup/Restore (previously the backup kept your provider list but dropped all
  their favorites).
- **Fixed**: the Providers tab always reset to the top-level provider picker every time you
  tapped it, even mid-browse in a category. It now steps back one level per tap (channel list →
  category list → provider picker), and jumps straight to whatever's currently playing the
  first time you switch into the tab.
- **Fixed**: the currently-playing channel wasn't highlighted in the Providers tab's channel
  list, unlike Live and Favorites which already did this.

## v4.84 - 2026-07-20
- **Added**: a "Test Connection" button in the Add/Edit Provider dialogs (phone and TV) —
  checks the login right there before saving, instead of finding out later that a provider
  silently never worked.
- **Added**: an "All Providers" live reachability check in Settings > Diagnostics > Provider
  Health, showing Online/Unreachable + response time for every configured provider.
- **Improved**: connection test failures now explain the actual reason (account
  expired/disabled, max connections reached, etc.) instead of just a bare HTTP status code.
- **Fixed**: the app was sending a spoofed Chrome browser User-Agent on every provider request,
  which some providers' firewalls reject as bot traffic (while accepting known player apps like
  VLC) — switched to a VLC-style User-Agent, which is more broadly compatible.
- **Fixed**: the Live tab's "↻ Refresh" button was silently also re-fetching all of Movies and
  Series every time — it now only refreshes live channels, since those have their own dedicated
  refresh buttons.
- **Added**: a per-provider "↻ Refresh Channels" button in Settings > Providers, and a "Force TV
  Mode" toggle in Settings > Display for devices like a car head unit that aren't automatically
  detected as a TV.

## v4.83 - 2026-07-20
- **Fixed**: turning on Force TV Mode had no way back — the toggle only existed in phone
  Settings, which becomes unreachable once the device is routed into the TV interface. Added
  the same toggle to TV Settings > Display so it can be turned back off.

## v4.82 - 2026-07-20
- **Added**: a per-provider "↻ Refresh Channels" button in Settings > Providers — refreshes just
  that provider's live channels/categories, separate from the Movies/Series refresh and from
  Home's "Refresh All Providers".
- **Added**: a "Force TV Mode" toggle in Settings > Display — switches this device to the TV
  interface and D-pad navigation even if it isn't detected as one (for a car head unit/box or
  other non-standard screen).

## v4.81 - 2026-07-20
- **Added**: long-press a category folder on the Providers tab to pin it as a favorite, same as
  Live — pinned categories show a star and sort to the top.
- **Added**: favorites, folder assignments, and pinned categories from other providers now sync
  across devices, matched by provider URL so it still works correctly even if your provider list
  is configured in a different order on each device.
- **Fixed**: the favorite star on Movies and Series rows rendered correctly but did nothing when
  tapped — now actually toggles the favorite.
- **Added**: the Guide tab (both the list and the Grid/Timeline view) now shows channels from
  other configured providers alongside the primary one, color-coded by provider so you can tell
  them apart at a glance.

## v4.80 - 2026-07-19
- **Added**: watched/watching movies and series now automatically float to the top of the
  Movies and Series lists, most-recently-progressed first.
- **Fixed**: resuming a series episode where you left off never actually worked — episode
  progress was silently saving into the wrong table. Now saves and resumes correctly, including
  across devices via Sync.
- **Added**: a real interactive Feature Tour — replaces the old static text carousel with a
  spotlight that highlights the actual tab/button being explained, on both phone and TV.
- **Added**: "Find in Settings" search on both phone and TV — jump straight to any setting
  instead of hunting through sections.
- **Added**: inline "↻ Refresh" buttons next to Show Movies/Series Tab on TV Settings, instead
  of separate rows.
- **Added**: a real "What's On" button on the Guide tab (was previously non-functional) — shows
  what's airing now across your favorites; long-press for a single upcoming-programs feed.
- **Added**: favorited channels from other providers now appear in the Guide tab with full
  program data, not just the primary provider.
- **Fixed**: the Favorites tab's search box (and folder views) used to silently drop favorites
  from other providers — now includes them everywhere primary favorites already do.
- **Added**: a "Continue Watching" feed for series — long-press the Series tab to see the next
  unwatched/in-progress episode across every show you've started, without opening each one.
- **Removed**: an unused, unreachable recording code path left over from earlier work.

## v4.79 - 2026-07-19
- **Fixed**: favorite channel health dots could all turn red at once, even though the channels
  played fine — the health check fired one request per favorite all at once with no pacing,
  which could trip a provider's rate limit and get connections dropped/reset. Now paced the same
  way the EPG-fetch code already was.
- **Fixed**: a single failed refresh of a Providers-tab server (timeout, bad response) used to
  permanently wipe that provider's cached channels and favorites from the merged favorites list.
  Now only servers that actually succeeded get cleared/replaced, so a transient hiccup no longer
  loses favorites for that provider.
- **Fixed**: Favorites' health dots (both primary and other-provider) could stay permanently
  unpopulated on a cold app launch or after returning from the player, since several entry points
  into the tab never triggered the health check.

## v4.78 - 2026-07-19
- **Added**: recording now works for channels from other configured providers, not just the
  primary server — schedule from a favorited channel, or hit Record while watching live.
- **Fixed**: recordings from providers whose CDN redirects the stream URL used to hang and fail
  silently; a dropped connection mid-recording could also corrupt the file, making it play back
  much shorter than the actual recorded length. Both are now handled correctly.
- **Added**: every recording now includes a 20-second buffer before and after the requested time,
  in case a show starts a little early or runs a little late.
- **Added**: a custom duration option when starting a recording from the fullscreen Record button.
- **Added**: a calendar-style Schedule view for recordings — a day grid with hour lines showing
  when each recording is scheduled, with day-paging and a "now" indicator. Toggle it from the
  recordings screen (phone: icon in the top bar; TV: "SCHEDULE VIEW" button).
- **Added**: deleting a recording now asks whether to also remove the file from device storage,
  or just remove it from the list.

## v4.77 - 2026-07-17
- **Fixed**: clicking a favorited channel from another provider in the combined Favorites tab
  didn't highlight/focus it in the list — the "now playing" tracking only ever recognized
  primary-server channels.
- **Added**: favorite stars in the combined Favorites tab are now color-coded by provider —
  primary stays blue, each other configured provider gets its own color (yellow, red, green,
  purple, orange, cyan), so you can tell at a glance where a favorite came from.

## v4.76 - 2026-07-17
- **Fixed**: Favorites' genre tabs could fail to show up on a cold app launch (fixed by
  themselves after switching tabs and back), and tapping a genre chip could silently fail to
  filter the list — both were the same underlying race between the genre-classification data
  and a stale unfiltered re-render.
- **Changed**: favorites from other configured providers (Settings → Providers) now show up
  in the main Favorites tab too, combined with your primary favorites and sorted into the same
  genre tabs, tagged with their provider's name. The Providers tab no longer has its own
  separate "★ Favorites" screen — favoriting and folder assignment per channel still work from
  there, just viewed from the main tab now. Drag-to-reorder in Favorites is gone, since channel
  order isn't meaningful across different providers.
- **Added**: on TV (Live and Favorites), pressing D-pad right on a focused channel now moves
  focus onto its star so OK favorites/unfavorites it directly — previously the only way was a
  held-OK long-press to reach the actions menu.

## v4.75 - 2026-07-17
- **Changed**: Favorites (phone and TV) no longer use manual folders — every favorite is now
  automatically sorted into genre tabs (Sports, News, Movies, Kids, Entertainment, All) based
  on its own provider category, the same keyword classification Live already uses. Nothing
  lands in an "Unsorted" bucket anymore. Providers/merged favorites still use folders, unchanged.

## v4.74 - 2026-07-17
- **Fixed**: backups (manual JSON, QR, auto-backup) never included extra providers (the
  "Providers" merged-browse feature) or subtitle style customization — restoring a backup
  silently dropped every non-primary provider and reset subtitle appearance to defaults.
  Trakt connection is deliberately still excluded from backups since it's a live credential,
  not user data — reconnect Trakt manually after a restore as before.
- **Added**: a search box in Mosaic's channel picker — selecting a channel for a tile was a
  single unfiltered list, unusable with a large favorites list.

## v4.73 - 2026-07-17
- **Added**: Picture-in-Picture now has a Play/Pause button in its floating window chrome —
  previously the only way to control playback in PiP was to exit it first.
- **Added**: the EPG guide can now page to other days (◀/▶ next to the day label) and has a
  search box to filter channels, instead of being stuck on a fixed 12-hour window with no
  way to find a channel by name. Whether another day actually has program data depends on
  your configured EPG sources, same as any guide.
- **Added**: when a movie/episode fails to play after exhausting retries, the player now
  tries one alternate stream format (the .m3u8 wrapper most providers also support) before
  giving up, since a provider's catalog-reported container extension can be wrong or stale.

## v4.72 - 2026-07-17
- **Added**: a one-tap Retry button on failed recordings (phone and TV) — previously the only
  way to try again was rescheduling from scratch. Retry starts a fresh recording right away
  for the same duration on the same channel, since the original scheduled time has already
  passed by the time a failure is noticed.

## v4.71 - 2026-07-17
- **Added**: a clear "can't connect — a recording is using your only connection" message when
  playback fails in a way that looks like your provider rejected a second simultaneous
  stream, instead of an unexplained endless "Reconnecting…" loop.
- **Added**: scheduling a recording that overlaps another already-scheduled one now warns you
  first, since most single-connection provider plans would silently fail one of them.
- **Added**: long-press a movie to see a new detail screen — plot, cast, director, rating,
  and resume progress — matching what Series already had. Tapping a movie still plays it
  immediately, same as before.
- **Changed**: consolidated several places on TV that focused the first item in a list after
  it loaded, using the same reliable retry-based approach already proven for the channel
  list, instead of a fragile one-shot attempt that could occasionally leave focus stuck on
  the wrong control.

## v4.70 - 2026-07-17
- **Fixed**: on TV, the Favorites picker only ever showed "All Favorites" and "+ New Folder"
  — the folders you'd actually created (Movies, Sports, etc.) never appeared. The picker was
  built once from a snapshot taken before your folders had finished loading from the
  database, and nothing ever re-rendered it once they arrived. It now updates live.

## v4.69 - 2026-07-17
- **Fixed**: on TV, returning to a favorite folder (after the panel auto-collapsed, or just
  navigating back to it) always jumped back to the top of the list instead of scrolling to
  whatever channel you were actually watching. It now scrolls/focuses straight to the current
  channel if it's in that folder, matching how the phone's Favorites tab already behaved.

## v4.68 - 2026-07-16
- **Fixed**: VOD and Series refresh (auto-refresh, pull-to-refresh, stale-cache reload) was
  silently un-favoriting every movie/show and resetting all watch progress back to zero on
  every refresh — same bug class already fixed for live and Providers channels, just missed
  in these two spots. Favorites and watch progress now survive a refresh.
- **Added**: TV now has favorite folders — a folder picker (All Favorites / Unsorted / named
  folders / + New Folder) when you open Favorites from the sidebar, with the same
  create/rename/delete options as phone. Previously TV had no folder support at all and
  showed every favorite flattened together, even if you'd organized them into folders on
  another device via Sync.
- **Fixed**: several places (a merged-channel play log, the Cast proxy's request/response
  logging including m3u8 playlist previews) were logging full stream URLs — and therefore
  plaintext account credentials, which Xtream embeds directly in stream URLs — to Logcat
  unredacted, bypassing the credential redaction already used for crash logs.
- **Changed**: refreshing Providers channels no longer lets one slow or dead extra provider
  stall the whole refresh for up to 2 minutes — each server now gets a 15s budget.
- **Fixed**: a rare edge case where the update installer's broadcast receiver could leak for
  the rest of the app's process if the OS ever dropped its callback silently.
- Removed several always-on diagnostic log lines from VOD/live-category/Providers refreshes
  that were left in from recent debugging (now debug-build-only).

## v4.67 - 2026-07-16
- **Fixed**: the player's Record dot is a brighter red.
- **Added**: favorite folders (and which channels are in them) are now included in backups
  (manual JSON export, QR backup, and auto-backup) — previously only Sync carried folder
  organization across devices, so restoring from a backup brought favorites back but dumped
  every one of them into Unsorted.

## v4.66 - 2026-07-16
- **Changed**: the fullscreen player's Record button is now a small red dot next to the
  buffer-health dot (top right), instead of a large camera-icon button in the bottom
  transport row — tap it the same way to start a recording. It blinks while a recording of
  the current channel is actually in progress, and sits dim when idle.

## v4.65 - 2026-07-16
- **Fixed**: no way to refresh Providers channels in landscape on phone — the only mechanism
  was an undiscoverable long-press on the sidebar entry, with no visible button at all (unlike
  portrait, which has a refresh icon next to search). Landscape now has the same visible
  refresh icon next to the Providers sidebar entry; the long-press still works too.

## v4.64 - 2026-07-16
- **Changed**: the player's zoom button now steps +10% per press after the three aspect modes
  (Best Fit / Zoom / Stretch), from 110% up to 200%, then wraps back to Best Fit — replacing
  the old fixed 15%/30% jumps.

## v4.63 - 2026-07-16
- **Added**: Providers channels now show the same extras as the primary channel list — a
  now/next guide line (fetched from each channel's own provider), a health dot on favorited
  Providers channels (grey while checking, then green/red, refreshed when opening the
  ★ Favorites view), double-tap to go straight to fullscreen, and a long-press action menu
  (Play Fullscreen / Add-Remove Favorite / Move to Folder). On TV, long-press (holding OK)
  is how you favorite a Providers channel, since the star icon isn't reachable by D-pad.
- **Changed**: the Providers tab/sidebar entry now sits directly next to Favorites on phone
  (portrait + landscape) and TV.
- **Changed**: moving a Providers favorite into a folder now updates the visible list
  immediately instead of waiting for the next re-entry.
- **Fixed**: the Settings toggles for hiding the Movies/Series/History tabs had drifted after
  an old tab reorder and were hiding the wrong tabs (hiding "Movies" actually hid Guide).

## v4.62 - 2026-07-16
- **Changed**: app updates no longer leave APK files on the device. Both update paths (the
  automatic popup and Settings > Check for Updates) now use the same flow: download to the
  app's private cache with a progress dialog, verify the checksum, install, and delete the
  file — plus a launch-time sweep that also removes the old per-version APKs the previous
  Settings flow had been leaving behind forever.
- **Fixed**: "Download failed" from Settings > Check for Updates — the old flow used Android's
  DownloadManager, which choked on GitHub's redirect chains and put a download notification in
  the system tray. Manual updates now use the same reliable downloader as the automatic popup.
- **Added**: the automatic update popup now verifies the download's SHA-256 checksum before
  installing (previously only the manual Settings flow did).

## v4.61 - 2026-07-16
- **Fixed**: favorite folders could get reset to "Unsorted" after an app update — the channel
  refresh that runs on every launch never preserved which folder a favorite was filed under
  (only isFavorite/watch-history/etc. were preserved), silently un-filing every folder on the
  next refresh.
- **Added**: favorites for Providers (formerly "All Providers") channels — a ★ Favorites entry
  now sits alongside your other providers. On phone, it opens the same folder-picker style
  browsing as your primary Favorites (shared folder list — a folder you create in one place
  shows up in both). On TV, it's a flat favorited-channels list, matching how TV's primary
  Favorites already works. Tap the star on any Providers channel to favorite it; survives
  every provider channel refresh the same way primary favorites do.
- **Changed**: renamed the "All Providers" tab/section to "Providers" (shorter, same meaning).

## v4.60 - 2026-07-16
- **Fixed**: All Providers channels endlessly spinning instead of playing — confirmed against
  a real provider that some Xtream panels ignore the requested stream extension and always
  serve raw MPEG-TS regardless. Requesting the URL as ".m3u8" made ExoPlayer try to parse
  binary video as a text playlist and fail forever; merged channels now request ".ts" instead.
- **Added**: subtitle styling (size, vertical offset, bold, text/background/outline color) is
  now available in phone Settings > Display, matching what TV Settings already had.

## v4.59 - 2026-07-16
- **Changed**: on TV, tapping Live or Categories in the sidebar now always shows the category
  list first, instead of jumping straight into whatever category the currently-playing channel
  belonged to. Picking a category still opens its channel list the same as before.

## v4.58 - 2026-07-16
- **Added**: D-pad Left now jumps straight from deep in a channel/category list to the header
  above it (genre chips if shown, else search, else Back) — no more repeatedly pressing Up to
  climb all the way back.
- **Fixed**: D-pad Up at the top of a channel list now reliably lands on that header instead of
  sometimes doing nothing, by explicitly handing off focus instead of relying on default
  Android focus search.
- **Fixed**: on Movies/Series, D-pad Left/Right while a genre chip (All/Drama/etc.) was focused
  jumped straight to the mini player or was swallowed instead of moving between chips.

## v4.57 - 2026-07-15
- **Fixed**: TV D-pad Up couldn't escape the top row of a channel list to reach the Back
  button, search box, or genre chips above it — it silently swallowed the key press instead.
- **Fixed**: TV's auto-collapse-to-sidebar timer still fired while typing via an on-screen
  keyboard — many TV keyboards commit characters without generating key events, which the
  previous fix relied on. The search box's own text-change events now also reset the timer.
- **Fixed**: switching to the phone's Live or Categories tab could briefly show a stale
  channel list left over from a previously-viewed Favorites folder.
- **Fixed**: the phone's Live tab could get stuck applying an old genre-chip filter (e.g.
  "Movies") indefinitely — once tapped, it silently kept filtering the category list down
  to just that genre on every future visit instead of resetting to the full list.
- **Removed**: the active/primary provider no longer appears in the All Providers list — its
  channels are already fully browsable via the normal Live tab.

## v4.56 - 2026-07-15
- **Added**: TV Settings > Providers now has an "Update Channels" action per provider (and an
  "Update All Provider Channels" action) to manually refresh the merged All Providers cache.
- **Added**: the merged All Providers channel cache now auto-refreshes once on cold app start
  (phone and TV) when at least one extra provider is configured — previously it stayed empty
  until you manually tapped Refresh, even after adding providers.

## v4.55 - 2026-07-15
- **Added**: app update downloads now show a real progress dialog (MB downloaded / total, with
  a progress bar) instead of a single static "Downloading update…" toast with no feedback.
- **Added**: Edit button on the Settings > Providers primary provider row — previously only
  extra providers could be edited after being added.
- **Added**: "Show password" checkbox in the Add/Edit Provider dialogs (phone and TV).
- **Fixed**: TV sidebar (Favorites/Live/Categories/Movies/Series/Guide/All Providers/
  Recordings/Settings) could run off the bottom of the screen on shorter TV panel heights —
  it now scrolls instead of overflowing, with Settings pinned at the bottom.
- **Fixed**: TV sidebar's accent color reverted to the default blue as soon as you selected a
  section — it only stuck at launch. The chosen accent now stays applied through navigation.
- **Fixed**: on the phone, Favorites could show stale/empty folder counts if opened before the
  initial channel sync finished, with no way to refresh short of switching tabs and back. The
  folder picker now updates live as sync data arrives.
- **Fixed**: on TV, D-pad Down from the search box in Movies/Series was hardcoded to jump
  straight into the channel list, skipping the "All/Drama/…" genre filter chips entirely —
  they were effectively unreachable by D-pad.

## v4.54 - 2026-07-15
- **Fixed**: TV Series search wasn't wired up at all — searching while in the Series section
  searched the live channel list instead, showing nothing relevant.
- **Fixed**: TV's 10-second auto-collapse-to-sidebar timer only reset on D-pad navigation
  keys — typing into a search box (letter/number keys) never reset it, so the panel could
  collapse mid-search 10 seconds after your last D-pad press even while you were still typing.
  Now any key activity resets the idle timer.

## v4.53 - 2026-07-15
- **Added**: sync pairing codes are now remembered (up to 10, most recent first) — a "Saved
  Codes" option in Settings > Sync (phone and TV) lets you quickly re-pair with a device
  you've used before instead of re-typing its code every time.

## v4.52 - 2026-07-15
- **Added**: bulk-selected channels (for moving into a favorite folder) now show a visible
  highlight and checkmark — previously there was no indication a tap had registered at all.
- **Changed**: in the "Move to Folder" picker, only the explicit Cancel button clears your
  selection — tapping outside the dialog just dismisses it so you can keep selecting more
  channels.
- **Added**: the Primary Provider row in Settings > Providers now shows its actual URL
  underneath the nickname, matching the other provider rows, so you can verify what's really
  configured as primary.

## v4.51 - 2026-07-15
- **Fixed**: the EPG URL field on Add/Edit Provider was being silently dropped on save — the
  underlying storage function never actually wrote or read that field, so it always came back
  empty when reopening Edit, no matter what you typed.

## v4.49 - 2026-07-15
- **Added**: cloud sync (Settings > Sync > Push/Pull to Cloud) now carries over favorite
  folders and their contents (matched by folder name, created if missing on the other device),
  and your drag-reordered favorite order — previously only which channels were favorited and
  favorite categories synced, silently dropping folders and manual reordering.

## v4.48 - 2026-07-15
- **Fixed**: switching to another saved server (Settings > Servers > Switch) wasn't carrying
  over that server's nickname — it kept showing whatever nickname the previous primary server
  had, making a freshly-edited nickname look like it had reverted/vanished after switching away
  and back.
- **Changed**: bulk-selecting channels to move into a favorite folder no longer requires
  long-pressing every single one — long-press once to start, then just tap additional channels
  to add/remove them from the selection. Stop tapping for 3 seconds and the "Move to Folder"
  picker opens automatically.

## v4.47 - 2026-07-15
- **Added**: multi-select when moving channels into a favorite folder — long-press to select
  multiple channels (same "bulk select" used for adding to favorites), then "Move N selected
  to folder" to assign them all at once. Moving a channel into a folder now also favorites it
  automatically if it wasn't already, so bulk-selected channels from Live/Categories work too.

## v4.46 - 2026-07-15
- **Fixed**: long-pressing a favorite channel to move it into a folder wasn't showing the menu
  at all — the drag-to-reorder gesture (which defaults to starting on a long-press anywhere on
  the row) was swallowing it first. Dragging now only starts from its dedicated handle icon,
  so long-press reliably opens the "Move to Folder" menu.

## v4.45 - 2026-07-15
- **Fixed**: a real bug found while extending EPG — any manually-added EPG source (Settings >
  EPG "Add EPG Source", or the "Default US Guide" toggle) was saved but never actually
  fetched from; the EPG refresh only ever pulled from the primary server's own built-in guide.
  Now every configured EPG source is fetched and merged, matched against your channels the
  same way as before — so multiple/custom EPG sources actually work now, not just display in
  Settings.
- **Added**: an EPG URL field when adding or editing a saved server (Settings > Servers),
  for providers where you have a separate guide URL from the login itself.

## v4.44 - 2026-07-15
- **Added**: custom favorite folders (phone) — organize favorites into named groups (e.g.
  "Sports", "News") instead of one flat list, same drill-down style as Movies. The Favorites
  tab now opens to a picker: "All Favorites", "Unsorted", and any folders you've created.
  Long-press a favorite channel → "Move to Folder" to assign it (create a new folder inline);
  long-press a folder in the picker to rename or delete it. Works identically in landscape.
  TV keeps the existing flat Favorites list for now.

## v4.43 - 2026-07-15
- **Fixed**: landscape mode (used by car-dock/head-unit devices) had no way to refresh
  channels at all for any tab, including the new All Providers view — long-press the "ALL
  PROVIDERS" sidebar entry in landscape to trigger a refresh.

## v4.42 - 2026-07-15
- **Added**: "ALL PROVIDERS" — browse and watch channels from every configured server
  (Settings > Servers) together, not just your primary one. Drill down by server, then by
  category (a single provider can have tens of thousands of channels, so both levels are
  grouped), with its own search box and respecting "USA Only" across every provider's own
  category-naming convention. Tapping a channel plays it in the mini player first, same as
  every other channel list — fullscreen only if you tap through.
- **Fixed**: a real playback bug, not just a merged-providers issue — the mini player (and
  Mosaic) used ExoPlayer's bare default User-Agent instead of a proper browser-style one, which
  some providers' CDNs silently reject on the actual video-stream endpoint (even while their
  API endpoint accepts it fine). This only showed up as broken because a stricter provider was
  added, but it could affect any provider with that CDN behavior — now fixed to match what
  fullscreen playback already does.
- **Fixed**: "USA Only" channel filtering now recognizes both `US|...` and `US | ...`
  (spaced) category-naming conventions, instead of only the first format.
- **Added**: an "Edit" option for saved servers (Settings > Servers) to view/fix the full
  nickname, URL, username, and password — the server list now also shows each server's URL
  directly instead of only its nickname.

## v4.41 - 2026-07-14
- **Changed**: the default US EPG guide option (added in v4.40) is now a checkbox/toggle
  instead of a hint that only appeared when the EPG URL field was empty — it's always visible
  on both phone (Stream tab) and TV (Settings > EPG) so it's easy to find and toggle off again.

## v4.40 - 2026-07-14
- **Fixed**: added a spoofed browser User-Agent to all Xtream API calls — some providers'
  Cloudflare/WAF protection was silently rejecting requests (401/429) that carried OkHttp's
  default library user-agent, even with correct credentials, while any real player app
  connected fine with the same login.
- **Fixed**: the per-channel EPG prefetch (up to 50 channels on every list load) now paces
  each request 150ms apart instead of firing them all back-to-back — the previous unpaced
  burst was, on its own, enough to trip some providers' rate limiting.
- **Added**: a one-tap "Use Default US Guide" option in EPG settings (phone: Stream tab; TV:
  Settings > EPG) for providers that don't supply their own program guide data, pre-filled
  with a public US XMLTV source (iptv-epg.org).

## v4.39 - 2026-07-14
- **Changed**: on phone, the Favorites tab (and sidebar entry in landscape) now sits first,
  matching TV's tab order — Favorites, Live, Categories, Movies, Series, Guide, History.
- **Changed**: the Record button in fullscreen live playback now sits directly next to
  Play/Pause instead of two spots over, on both phone and TV.

## v4.38 - 2026-07-14
- **Changed**: on phone, Trakt is now part of the Sync tab instead of its own separate tab
  (Trakt is itself a form of watch-history sync).
- **Changed**: Mosaic/Multi-View moved from a top-bar button into Settings → Display, under a
  new "Multi-View" card — since it opens several simultaneous streams, it only works on
  provider plans that allow more than one connection at a time.

## v4.37 - 2026-07-13
- **Fixed**: a silent buffering stall (spinner spins forever, no error/reconnect message shown)
  now forces a reconnect after 20 seconds instead of just logging the stall — previously this
  spinner had no error to trigger a retry, so it could spin indefinitely.
- **Added**: Multi-View/Mosaic is now fully reachable — a real button on both phone layouts,
  a "Multi-View" entry in TV Settings, D-pad focus support, a focus-following highlight ring
  on TV, and error logging for playback failures (mirrors the rest of the app's crash log).

## v4.36 - 2026-07-13
- **Added**: a Record button in the fullscreen live player — starts an immediate recording of
  what you're watching (choose 30 min / 1 hour / 2 hours / 4 hours) without leaving the
  player or navigating to the recordings screen first.

## v4.35 - 2026-07-13
- **Added**: recordings can now be renamed (long-press a recording, both platforms) instead
  of being stuck with the auto-generated channel+timestamp name.
- **Added**: Trakt watched-history sync now reports which movies/shows it couldn't match
  against your local library, instead of silently skipping them — tap the sync status
  (phone) or "View Unmatched Titles" (TV) to see the list.
- **Added**: the search box now shows your current server's nickname in its hint text (e.g.
  "Search (Rich)…"), so which account you're on is visible at a glance without opening
  Settings — useful if you've added more than one server.

## v4.34 - 2026-07-13
- **Added**: Trakt watched-history sync-back — previously the app only sent scrobble data
  *to* Trakt, with no way to pull existing watched history back in. A new "Sync Watched
  History from Trakt" button (Settings, both platforms, once connected) fetches your
  watched movies and shows from Trakt and matches them against your local library by title
  (and year, for movies). Matched movies are marked watched; matched shows have their
  watched episodes recorded against a new local table (episodes aren't otherwise stored
  locally at all) and now show a ✓ and dim in a series' episode list.
- Confirmed Multi-View/Mosaic/TV channel-list improvements from the last two releases are
  holding up well in day-to-day use; Cast and the recordings library were reviewed and found
  to already be fully working, no changes needed there.

## v4.33 - 2026-07-13
- **Changed (phone, landscape)**: the inline category/channel list's auto-collapse now
  matches TV's behavior — it arms as soon as the list opens (not only after picking a
  channel to play), and resets on scroll, so actively browsing a long list for more than
  10s no longer gets it yanked away mid-browse. Previously it only ever collapsed after
  playing something, and never while just browsing.

## v4.32 - 2026-07-13
- **Fixed**: long-pressing a channel to open reminder/actions sometimes just didn't register.
  A periodic EPG/progress refresh was rebinding list rows — including whichever one you
  happened to be mid-long-press on — which can disrupt Android's pending long-press callback.
  Rows you're actively pressing (touch or a held D-pad OK/Enter) are no longer rebound until
  released.
- **Fixed**: Multi-View and Mosaic could show a stream as solid white instead of video —
  Multi-View's cause was an unset shutter background falling back to the theme's white
  surface color; Mosaic's was a legacy system "selection ring" drawable that's mostly opaque
  white, not a thin outline, covering the video whenever a tile was tapped (the video was
  actually still playing underneath the whole time).
- **Fixed**: Mosaic played every tile's audio simultaneously on open — nothing was focused by
  default, and the mute logic only ever muted a tile relative to whichever one *was* focused.
  The first tile is now focused (and the rest muted) as soon as Mosaic opens.
- **Fixed (TV)**: the channel-number entry (type digits on the remote to jump to a channel)
  treated the typed number as a position in whatever list happened to be on screen rather
  than the provider's actual channel number, and only worked from specific lists. It now
  works from anywhere and looks up the real channel number, tuning directly to it.
- **Fixed (TV)**: the sidebar's auto-collapse (returns to the sidebar 10s after picking a
  channel) only ever armed once when a panel opened — actively scrolling a long list for
  more than 10s could still get yanked back to the sidebar mid-browse. It now resets on every
  D-pad press, so it only collapses after genuine idle time.
- **Changed (TV)**: re-selecting a sidebar tab (Live, Categories, or Favorites) after its
  panel auto-collapsed now jumps straight back to whatever channel is currently playing,
  scrolled and focused on it, instead of restarting at the top of the list.
- **Added**: the Guide tab's long-press (reminder/record) now works consistently — TV's Guide
  had no long-press at all before; phone's Guide only offered a plain reminder. Both now use
  the same "Remind Me" / "Record This" choice as every other channel list.
- **Added**: Multi-View — tapping a tile now also switches audio to it in one motion, instead
  of needing the separate Audio button.

## v4.31 - 2026-07-12
- **Fixed (major)**: live TV could get stuck reconnecting in fullscreen on some providers,
  while the mini player played the exact same channel fine. Root cause: the disk cache used
  for live-TV rewind assumed segment URLs never change content, but some providers reuse the
  same segment URL while overwriting it server-side — the cache kept serving stale bytes
  instead of refetching, which looked exactly like a stuck/looping stream. The disk cache is
  now removed from live playback entirely; rewind on live TV is limited to the ~2 minute
  in-memory buffer instead of a disk-backed multi-minute window.
- **Fixed**: DNS-over-HTTPS was creating a brand-new resolver (with its own cold connection)
  on every single network request instead of reusing one, and ran two DNS lookups back-to-back
  instead of in parallel, with no caching at all — adding real, avoidable latency to every
  request while DoH was enabled.
- **Fixed**: a corrupted/oversized `plot` field from some providers' series catalog could crash
  the whole Series tab (`SQLiteBlobTooBigException`). Plot text is now capped at insert time.
- **Fixed**: the phone's Favorites tab could fail to scroll/focus to the currently-playing
  channel when returning from Live, Categories, or Guide — a stale-data race in how the list
  was refreshed.
- **Fixed**: hiding Movies/Series from Settings could silently hide Favorites/Guide instead,
  left over from the phone's tab reorder.
- **Fixed**: Android's autofill could silently substitute your saved login into the "Add
  Server" dialog before it was saved, making it look like a new server's credentials reverted
  to your existing one.
- **Changed (phone)**: tab order is now Live, Categories, Favorites, Guide, History, Movies,
  Series. Favorites tab search now works (previously disabled).
- **Added**: genre-folder chips on both the Series and Movies tabs, grouping the often messy
  raw genre/category tags providers send into a handful of broad folders (Comedy, Drama,
  Action & Adventure, Documentary, ...).
- **Added**: a "Most Reliable" channel sort option, ranking channels by their tracked
  success-rate history.
- **Added**: a Provider Health dashboard in Settings — tracked-channel reliability average,
  playback errors/retries in the last 24 hours, and your least-reliable channels, all pulled
  from the on-device log without needing to dig through it manually.
- **Added**: an in-app camera QR scanner on the phone's login screen ("Scan QR from TV") that
  reads the TV's backup QR code directly, instead of relying on the OS to recognize a custom
  app link.
- **Added (TV)**: full file-based Backup/Restore, entirely on the TV — no phone required.
  Both platforms also gained a "Manage Backups on This Device" screen to list, restore,
  delete, or (phone only) share previous backups.
- **Added**: "Auto Sync to Cloud" now actually schedules a recurring background sync instead
  of only running when manually triggered.
- **Added**: "Allow Picture-in-Picture" setting on the phone; the floating PiP corner window
  can now be dragged, pinch-resized, and tapped to restore the normal mini player.
- **Added (TV)**: the channel/category list now auto-collapses back to the sidebar a few
  seconds after picking a channel, matching the phone's landscape behavior. Selecting LIVE
  from the sidebar now jumps straight to whatever channel is currently playing instead of
  always starting at the category list.
- **Added (TV)**: an "English Movies & Series Only" toggle in Settings (the filter already
  applied automatically — the toggle to control it was missing).

## v4.30 - 2026-07-11
- **Changed (Shield/TV)**: the live EPG guide is now its own "GUIDE" section in the sidebar
  instead of a permanent list under the mini player — the mini player now fills the whole
  right side of the screen. The FULL SCREEN button was removed: press Right on the D-pad
  from the sidebar or any list to reach the mini player itself, then OK to go fullscreen.

## v4.29 - 2026-07-11
- No functional change — version bump to test Silent Self-Update logging live.

## v4.28 - 2026-07-10
- **Fixed**: Silent Self-Update was effectively doing nothing for most people. The
  automatic "Update available" popup shown on every app launch used a completely separate,
  older install path that always showed the visible confirmation screen and never checked
  the setting — only the manual "Check for Updates" button in Settings respected it. Both
  paths now behave the same way and log the same diagnostics.

## v4.27 - 2026-07-10
- **Diagnostic**: Silent Self-Update now logs exactly what happened (succeeded, OS still
  required confirmation, or an actual error) to the same log "Send Debug Report" uses — so
  "it isn't working" can be told apart from the expected Android restriction that silent
  installs only take effect once the app is already its own installer of record.

## v4.26 - 2026-07-10
- **Fixed**: a movie could loop/reconnect forever after finishing, found from a debug
  report. A "hero" watch button (separate from the mini player's fullscreen button) still
  opened fullscreen without passing whether the content was VOD, defaulting to live — so a
  finished movie got treated as a disconnected live channel and endlessly retried. Fixed
  the same gap in the external-player-not-installed fallback path too.

## v4.25 - 2026-07-10
- **Updated**: refreshed the first-launch feature tour to cover everything added recently —
  channel reliability, the Up Next ticker, landscape sidebar navigation, Movies/Series sort,
  auto buffering, Trakt, and the new Settings help button. It'll show once more even if
  you already dismissed the old one, since the content genuinely changed.

## v4.24 - 2026-07-10
- **New**: help button ("?") in Settings' top bar — tap it for a plain-language explanation
  of every control in whichever section you're currently viewing (Stream, Display, Updates,
  Backup, Servers, Sync, Trakt), so things like Tunneled Playback, DoH, or Extra Buffering
  aren't a mystery.

## v4.23 - 2026-07-10
- **New**: unified "Up Next" ticker across all favorite channels. Long-press the "What's On"
  button for a single chronological feed of what's airing next on every favorite, instead
  of checking channel-by-channel.

## v4.22 - 2026-07-10
- **New**: bandwidth-aware auto buffering. If a stream stalls or retries 3+ times within
  2 minutes in the same viewing session, Extra Buffering turns on automatically for future
  streams — no need to notice the pattern yourself and go find the setting.

## v4.21 - 2026-07-10
- **New**: channel reliability tracking. Every "Check Favorites Health" ping and every real
  mini-player playback attempt now records a success/fail outcome per channel (last 10
  kept). Long-press a channel to see it in the actions menu title, e.g. "7/10 succeeded
  recently" — a flaky channel now surfaces itself instead of you rediscovering the same
  dead one over and over.

## v4.20 - 2026-07-10
- **Changed (phone landscape)**: startup now lands on the plain sidebar + mini player view
  with the last-playing channel already loaded, instead of immediately opening Favorites'
  channel list on every launch. Tap a sidebar item to open its list as usual.

## v4.19 - 2026-07-10
- **New (phone landscape)**: the inline channel list auto-collapses 10 seconds after
  picking a channel to play, giving the mini player the full row width. Tap the sidebar
  tab again to bring the channel list straight back, scrolled to whatever's currently
  playing (instead of going back to the category list).

## v4.18 - 2026-07-10
- **Tweaked (phone landscape)**: narrowed the inline channel list column so it doesn't take
  space from the mini player, which keeps its full size.

## v4.17 - 2026-07-10
- **Changed (phone landscape)**: removed the "Channels" button and bottom-sheet popup.
  Tapping Live, Categories, or Movies in the sidebar now shows that tab's category list in
  place; picking a category collapses it and shows the channels/movies within it in the
  same spot instead. Tap the sidebar item again to go back to the category list. Series,
  History, Favorites, and Guide (no categories) show their list directly.

## v4.16 - 2026-07-10
- **Changed (phone landscape)**: the middle categories column no longer takes a fixed
  share of the screen regardless of content — it now shrinks to fit the longest visible
  category name, freeing up space for the channel list/mini player.
- **Changed (phone landscape)**: the genre filter chips (e.g. "All Sports") on the Live tab
  moved from a horizontal row above the categories list to a vertical column to the right
  of the channel list.

## v4.15 - 2026-07-10
- **Fixed**: the "Channels" button actually rendered as a solid blue bar, not the intended
  dark background with accent-colored text from v4.14. This app's Material theme
  auto-upgrades plain buttons to MaterialButton, which ignores a plain `android:background`
  color and paints its own `colorPrimary` tint over the entire button instead — now pinned
  to the intended gray via an explicit `backgroundTint`.
- **Fixed**: AMOLED Black only ever painted the outermost screen background pure black,
  leaving nearly every card/panel/sidebar showing its own separate dark-gray color on top
  (since those paint their own background independently). Enabling it now walks the whole
  screen and flattens all of that gray chrome to pure black too.

## v4.14 - 2026-07-10
- **Tweaked**: restyled the "Channels" button under the mini player in landscape to match
  the left sidebar — dark/gray background with accent-colored text (follows your chosen
  accent color in Settings) instead of a plain white-on-dark look.

## v4.13 - 2026-07-10
- **New**: Series now has the same sort options Movies already had — Default, Rating,
  Year (Newest/Oldest First), Recently Added. Tap the sort button while on the Series tab.
- **Cleanup**: removed a leftover debug toast from the Movies sort dialog.

## v4.12 - 2026-07-10
- **Fixed**: the season tabs on the Series episode picker were drawn underneath the status
  bar/notification area on some devices, making them untappable. Targeting Android 15+
  makes edge-to-edge content mandatory, and this screen had no padding to compensate for
  it. The season tab row now grows by the actual system bar inset instead of assuming a
  fixed guessed height.

## v4.11 - 2026-07-10
- **Tweaked**: the experimental English-only filter also matches a US/USA category tag now,
  not just EN/ENG/ENGLISH — matching only EN found nothing on providers whose categories
  are labeled by country instead of language.

## v4.10 - 2026-07-09
- **New**: extended the experimental English-only filter to Series too (toggle renamed to
  "Show English Movies & Series Only"). Series has no category-browsing UI like Movies
  does, so this now also fetches series categories in the background and filters the
  series list directly by looking up each show's own category for an EN/ENG/ENGLISH tag.

## v4.9 - 2026-07-09
- **Fixed**: the "What's new" dialog (shown after updating, and the update-available
  prompt beforehand) always showed a blank message. It parsed `version.json`'s changelog
  field as a JSON array, but every release has always published it as a single string —
  so the actual release notes never displayed, ever, this whole time.

## v4.8 - 2026-07-09
- **New (phone)**: "Show English Movie Categories Only" toggle in Settings → Stream.
  Experimental — Xtream has no real language field for VOD, so this only works if your
  provider tags movie category names with an EN/ENG/ENGLISH label. Off by default.

## v4.7 - 2026-07-09
- **New**: movies/series now auto-retry on a playback error instead of dead-ending with a
  static "Playback error" message. A transient network blip recovers on its own (backoff,
  up to 5 attempts) the same way live TV already did, and resumes from where it left off
  instead of restarting from the beginning.

## v4.6 - 2026-07-09
- **Fixed**: movies gave a "Playback error: Source error" in fullscreen while playing fine
  in the mini player. The fullscreen player's disk cache (built for live TV timeshift/DVR
  rewind) was being applied to VOD content too — its eviction policy is sized for live TV's
  small rolling segment window, not multi-gigabyte progressive movie files, a likely cause
  of the mismatch. VOD no longer goes through that cache at all — it doesn't need it, since
  it already has its own resume-position mechanism.

## v4.5 - 2026-07-09
- **Fixed**: fullscreen going to a black screen with an endless reconnect loop for content
  that plays fine in the mini player. The fullscreen player's HTTP requests had no
  User-Agent set (defaulting to raw OkHttp's own), while the mini player uses ExoPlayer's
  built-in HTTP stack with its own default User-Agent instead — some Cloudflare-fronted
  IPTV CDNs allow the latter but reject the former, which was the only real pipeline
  difference between the two players. The fullscreen player now sends an ExoPlayer-style
  User-Agent too.

## v4.4 - 2026-07-09
- **Changed**: replaced the landscape channel list's broken auto-expand/collapse behavior
  (a hardcoded height that could overflow on some screens and only ever showed ~4 channels)
  with an on-demand "Channels ▾" button below the mini player. Tap it to open the full
  scrollable list in a bottom sheet; picking anything plays it and closes the sheet
  automatically. The mini player now gets the full column height by default instead of
  permanently sharing it with the list.

## v4.3 - 2026-07-09
- **Fixed**: rotating the phone made all channels disappear and the landscape channel-list
  pop-up stop working entirely. Root cause: an earlier fix disabled activity recreation on
  rotation to stop the mini player resetting to a live channel — but Android only switches
  to the landscape-specific layout (the whole 3-column UI including the channel pop-up) by
  recreating the activity. With that disabled, rotating just squished the portrait layout
  into the landscape window instead of loading the real landscape layout. Recreation on
  rotation is restored, and the mini player's state (what's playing, playback position) is
  now preserved across it through the ViewModel instead, so both bugs are fixed together.

## v4.2 - 2026-07-09
- **Fixed**: on the phone in landscape, the expandable channel strip under the mini player
  collapses automatically after picking a live channel, but selecting a movie left it stuck
  open. Now it collapses after picking a movie too, matching live TV.

## v4.1 - 2026-07-09
- **Fixed**: movies/series showed a black screen in fullscreen but played fine in the mini
  player (which never resumes). The saved resume position was applied as a seek after the
  player had already buffered and become ready at position 0 — for progressively-served
  files (.mkv movies), that forces a mid-stream HTTP range renegotiation, and some providers
  hang on that instead of erroring, leaving playback stuck buffering forever with nothing
  visibly wrong. The resume position is now applied as the initial start position at load
  time instead of a follow-up seek.

## v4.0 - 2026-07-09
- **Fixed**: TV mini player had no error recovery — any transient network blip left it
  permanently frozen/black, unlike the phone which retries automatically. TV now retries
  the same way (up to 5 attempts, 3s backoff), and logs the failure for debug reports.
- **Fixed**: TV mini player didn't re-fetch to the live edge when resuming from background
  — it could keep playing a stale buffered position instead of jumping to "now," unlike
  the phone which already did this correctly.
- **Fixed**: a `runBlocking` DataStore read ran on every single network request's DNS
  lookup (EPG polls, VOD/series sync, Trakt, update checks, ...), which under concurrent
  load could exhaust OkHttp's dispatcher thread pool and stall unrelated requests in a way
  that looked like a network problem but wasn't. The relevant prefs are now cached in the
  background instead of read synchronously on every lookup.
- **Fixed**: a blocking, untimed database write during recording-service teardown could
  hang the main thread indefinitely if the database was briefly locked — now bounded to 3
  seconds.
- **Cleanup**: consolidated duplicated play/share-recording logic between phone and TV into
  one shared helper, removing a source of future phone/TV drift bugs.

## v3.99 - 2026-07-09
- **New**: Global Extra Buffering setting (Settings → Stream on phone; Settings → Stream →
  Decoder on TV). On by default. Raises the fullscreen player's buffer targets — trades a
  slightly slower start/seek for fewer mid-playback stalls on slow or inconsistent IPTV
  providers. Applies globally to every server, not per-provider.

## v3.98 - 2026-07-09
- **Fixed**: TV had the same VOD/live-detection bug fixed on phone in v3.95 — the fullscreen
  button, tapping the mini player, and the OK-button shortcut all used a URL regex
  ("movie|vod") that missed series episode URLs, so those opened as live TV instead of VOD
  (no seek bar, no resume). Now tracked explicitly instead of guessed from the URL.

## v3.97 - 2026-07-09
- **Diagnostic**: v3.96's playback logging never actually captured anything on a repro —
  most likely because the OTA install doesn't take effect in an already-running process
  until it's restarted, so the old code kept running. Added: a startup log line recording
  exactly which build/versionCode is running (so a future report can confirm this), logging
  for the mini player's own separate reconnect-retry loop (distinct from the fullscreen
  player's), and a 20-second buffering-stall watchdog log for stalls that never trigger an
  error or STATE_ENDED event at all. Still no user-facing behavior change.

## v3.96 - 2026-07-09
- **Diagnostic**: player errors, reconnect-retry attempts, and give-up events are now logged
  to the same crash log that "Send Debug Report" uploads (error code, cause, stream URL,
  retry count). Previously these were silently handled and left zero trace when a stream
  got stuck in a reconnect loop with a black screen — no user-facing behavior change.

## v3.95 - 2026-07-09
- **Fixed**: live TV on the Shield (and full screen generally) would play a few minutes then
  repeat the same content — caused by the HLS playlist itself being cached alongside media
  segments; live playlists must always be fetched fresh, so they're now routed around the
  disk cache while segments still cache normally for DVR rewind.
- **Fixed**: D-pad up/down on TV stopped changing channels after the first press, since the
  channel-change overlay was popping open and eating the next key press.
- **Fixed**: D-pad Right from the TV sidebar couldn't reach the FULL SCREEN/REFRESH header
  buttons.
- **Fixed**: the focused row in the TV channel list would visibly flicker on every EPG/health
  refresh tick, even when that row's own data hadn't changed.
- **Fixed**: the movie/series timeline (progress bar + elapsed/remaining time) wasn't visible
  during playback — it was nested inside the auto-hiding overlay instead of staying
  persistently on screen like a normal video player's scrub bar.
- **Fixed**: resuming a movie or series episode from the mini player (via the fullscreen
  button, tapping the mini player itself, or the PiP corner) could restart from the
  beginning instead of resuming — a URL-pattern check used to tell VOD from live content
  missed series episode URLs and dropped the saved resume position.
- **Fixed**: the "● LIVE" button (jump to live edge) could land back at the start of the
  buffered window instead of "now," since it relied on live-edge detection some providers'
  playlists don't signal correctly.

## v3.94 - 2026-07-08
- **Fixed**: Movies and Series were never actually loading their content (only categories) —
  the sync logic now fetches the real catalogs automatically on first run.
- **Fixed**: "USA Channels Only" was incorrectly wiping out all Movie/Series categories,
  since that filter only makes sense for live TV. Movies/Series categories are no longer
  affected by it.
- **Fixed**: a real out-of-memory crash on large catalogs (100k+ items) — movie/series sync
  now processes in chunks instead of holding the entire catalog in memory at once, runs
  sequentially instead of concurrently with other fetches, and the app now requests a
  larger heap.
- **Fixed**: rotating the phone during playback could reset the mini-player back to a live
  channel, losing what was playing.
- **Fixed**: a crash when navigating the TV channel list with the D-pad if focus landed on
  a nested element (like the favorite-star button) instead of the row itself.
- **Fixed**: a crash when reordering Favorites (drag-and-drop) if a background update
  touched the shared channel list mid-drag.
- **New**: a progress bar shows real save-progress ("Loading movies… 45000/175327") during
  first-time or manual Movies/Series sync.
- **New**: Movies can now be sorted by rating, year (newest/oldest), or recently added
  (Movies tab, new sort icon in the top bar).
- **New**: while playing a movie/episode, elapsed and remaining time now show next to the
  seek bar.
- **New**: rewind/fast-forward on movies and episodes now accelerates from 10s to 30s per
  tap if you tap more than 10 times in a row — applies to both touch and TV remote D-pad.

## v3.93 - 2026-07-08
- Trakt login/scrobbling is now fully working end-to-end — the secret-holding proxy moved
  from Cloudflare Workers (which Trakt's own anti-bot protection blocks outright) to Deno
  Deploy, which isn't blocked. If you already deployed the Cloudflare version, redeploy
  using cloudflare/trakt-proxy-deno.ts on Deno Deploy instead.

## v3.92 - 2026-07-08
- Trakt is now available on the phone too (Settings > Trakt) — same device-code login and
  scrobbling as TV. Previously it was only wired up in TV Settings.

## v3.91 - 2026-07-08
- Version bump only — v3.90 was tagged but never had a working release published (blocked
  mid-ship while fixing a Trakt credential exposure issue). This is the first real release
  containing v3.90's changes: the Silent Self-Update setting and the Trakt proxy fix below.

## v3.90 - 2026-07-08
- New optional setting (Settings > Updates): "Silent Self-Update" — off by default. When
  enabled on Android 12+, in-app updates install via PackageInstaller.Session instead of
  the classic system installer intent, which can skip the visible scan/confirmation
  screen when the OS recognizes MKTV as its own installer of record. Leave it off to keep
  the standard visible install confirmation for every update.
- **Security**: Trakt's client_secret is no longer compiled into the app at all — token
  exchange/refresh now goes through a small self-hosted Cloudflare Worker proxy
  (cloudflare/trakt-proxy-worker.js) that holds the secret server-side, so nothing
  sensitive can be extracted from the public APK. Requires setting TRAKT_PROXY_URL in
  local.properties after deploying the worker.

## v3.89 - 2026-07-08
- **New**: Trakt.tv scrobbling — connect via device-code login (Settings > Trakt) and your
  watch activity on movies/episodes is automatically tracked. Requires a free Trakt API app;
  see Settings > Trakt for status if not yet configured.
- **New**: AMOLED Black display option — pure black backgrounds for OLED screens (Settings >
  Display).
- **New**: Subtitle customization — size, vertical offset, bold, text/background/outline
  color (Settings > Subtitles).
- **New**: Tunneled Playback and DV7→HEVC Fallback toggles (Settings > Stream) for
  device-specific playback tuning.

## v3.88 - 2026-07-08
- **New**: Live TV DVR — pause and rewind live channels using a local disk buffer (no
  provider support needed). Rewind button jumps back 60s; "● LIVE" button jumps back to
  the live edge and dims once you're caught up.
- Fixed the mini-player preview (name/EPG/progress) staying stuck on the last channel you
  scrolled past instead of resetting to what's actually playing when you back out to the
  sidebar or Categories panel
- TV Settings: EPG and Sync sections now have collapsible sub-groups (Sources/Refresh,
  Pairing/Actions) to keep related settings together
- Phone Settings: Display, Updates, and Sync panels now use the same collapsible card
  style as the Stream panel

## v3.87 - 2026-07-07
- Release APKs are now signed with both the v1 and v2 (and v3) signature schemes instead of
  v2 only, which can reduce Play Protect/antivirus warnings on sideload installs. Same
  signing key — updates still install over previous versions with no reinstall needed.

## v3.86 - 2026-07-07
- Fixed a silent XMLTV parsing failure: gzip detection now sniffs the actual magic bytes
  instead of trusting the server's Content-Encoding header/URL suffix, so a provider that
  serves gzip without setting the header no longer causes EPG refresh to quietly return 0
  programs
- Backup & Restore now includes watch history (last-watched time, view count) alongside
  favorites — restores merge against your current channel list the same safe way favorites
  already do
- **Security**: in-app updates now verify the downloaded APK's SHA-256 checksum before
  installing (when the update manifest provides one) — a corrupted or tampered download is
  discarded instead of silently installed
- Fixed a latent race where a fast download could trigger the update installer twice

## v3.85 - 2026-07-07
- Fixed the in-app "What's New" changelog viewer always showing "not available" — it reads
  CHANGELOG.md from the app's assets folder, but that folder was empty; the changelog was
  only ever being maintained at the project root for GitHub release notes. Build now
  auto-copies it into assets every time, so this can't silently drift out of sync again.

## v3.84 - 2026-07-07
- **Security**: fixed credential exposure through crash reports — Xtream stream URLs embed
  the account's plaintext username/password in their path, and network/player exceptions
  routinely include the failing URL; the crash handler now redacts these before they're
  ever written to disk, with a second redaction pass at the "Send Debug Report" upload
  boundary for defense in depth
- **Security**: `AutoBackupWorker`'s periodic backup no longer writes plaintext credentials
  to a public MediaStore Downloads folder any app with storage/media permissions could
  read — moved to app-private storage
- **Security**: the manual Backup/Restore feature (phone Settings) now uses Android's
  Storage Access Framework instead of auto-writing to public storage — the user explicitly
  picks the save/open location, keeping full portability without the exposure
- TV guide: replaced the scrollable proportional-width timeline grid with a plain NOW/NEXT
  text list — the grid had recurring alignment/navigation bugs from keeping a header ruler,
  N independently-scrolling rows, and live background refreshes all in sync; the simple
  list can't desync because there's no shared timeline to keep in sync in the first place
  (the grid version remains available in git history)
- TV guide: fixed only showing the first ~50 channels of a list (alphabetically) even
  though the rest already had EPG data cached — the fetch-triggering window and the
  displayed-text computation were wrongly capped together; fetching stays bounded (to
  avoid flooding the server for huge categories) but display now covers every channel
- TV: auto-refresh EPG job wasn't being re-asserted on app launch the way the phone always
  has — if Android (or a TV-box "clear background apps" tool) force-stopped the app, which
  silently cancels all its scheduled jobs, auto-refresh would just stop forever until the
  user happened to reopen Settings and re-touch the option. TV now re-asserts it on every
  launch, same as the phone always did
- TV recordings: a recording whose service got killed mid-capture left an orphaned,
  truncated `.pending` file that never showed up in Gallery and just sat there consuming
  storage forever; the stale-recording sweep now deletes it instead of just marking it failed
- TV home: D-pad Right no longer opens sidebar sections/categories (only OK does); Right/
  Left now only move focus, matching how Left already worked
- TV home: fixed the channel list jumping focus to the back button while scrolling —
  Android's default focus search can fail mid-scroll when new items aren't laid out yet
  and escapes the list entirely; now uses the same deterministic position-based focus
  movement already used for the guide
- TV Settings: Back button now steps back one level instead of exiting immediately
- Phone: fixed the Series tab's search silently searching channels instead of series
  (the DAO query existed but was never wired up)

## v3.83 - 2026-07-06
- Recordings now auto-compress after capture: the raw file is recorded exactly as before (no live-transcode risk), then re-encoded in the background at a "medium" bitrate tier (2.8 Mbps 1080p / 1.6 Mbps 720p / 900 Kbps SD) once the capture finishes safely. The raw original is deleted only after the compressed file is verified — a failed compression just leaves the recording at its original size, never loses it
- New "COMPRESSING" status shown in the recordings list (purple) between RECORDING and DONE; stale-recording cleanup now tells a genuinely failed capture apart from one that was safely captured but never finished compressing
- TV recordings list: added file size, a working Play button (the whole row), and a Share button for finished recordings — matching the phone
- Phone recordings list: added file size; fixed Play using a hardcoded .ts mime type, which broke playback for compressed .mp4 recordings
- TV Settings: replaced the single ~30-row scrolling list with a two-level menu — a short list of sections (Stream, Display, EPG, Updates, Backup, Servers, Account, Sync), drill into one to see just its settings
- TV Settings: added an Accent Color picker (Display section) — same 7 colors as the phone
- TV home: applies the chosen accent color to the sidebar, header buttons, progress bars, and focus rings (previously hardcoded blue everywhere)

## v3.82 - 2026-07-06
- TV guide: fixed D-pad LEFT/RIGHT getting stuck deep in a row (Android's default focus search can't find off-screen items) — now uses deterministic position-based focus movement
- TV guide: extended to include ~3 hours of history so the timeline can actually be scrolled back, with cross-row time alignment preserved
- TV guide: added a NOW button (next to FULL SCREEN) to jump back to the current time, and a REFRESH GUIDE button to force-reload EPG data
- TV home: D-pad LEFT no longer drills back a screen (sidebar/categories/channels) — only the Back button does; double-press Back at the top level to exit, with a confirmation toast
- TV home: fixed selecting a channel in Live/Categories/Favorites knocking focus up to the back button — ChannelAdapter was using notifyDataSetChanged() which detaches/reattaches views; switched to targeted notifyItemRangeChanged
- TV home: selecting a channel in Favorites/Live/Categories now scrolls the EPG guide to that channel's row automatically
- TV home: fixed mini player showing a different "now playing" title than the guide — it was fetching EPG independently instead of using the same shared data source
- TV home: fixed double-click-to-fullscreen not working — the double-click timer was being reset on every EPG refresh rebind
- TV recording: fixed recordings stuck showing "RECORDING" forever if the service was killed mid-recording (added the same stale-recording sweep the phone scheduler already had)
- TV recording: fixed two recordings scheduled at the same time corrupting each other's wakelock, which could cut a recording short — now tracked per-recording instead of in shared fields
- TV recording: added a ★ FAVORITES folder pinned to the top of the category list, containing your favorite channels, for quick access when scheduling
- TV recording: fixed duration entry text being invisible — the app's DayNight theme was following the system's light/dark setting for stock dialogs while every custom screen stayed hardcoded dark; now forced dark everywhere
- Player: gesture volume/brightness controls now show a live percentage readout, icons that change with the level (mute/low/high), a small dead-zone so a stray tap doesn't nudge the level, and a haptic tick when you hit 0% or 100%

## v3.81 - 2026-07-06
- TV guide: replaced fixed hourly columns with a proportional-width grid, like the phone's grid feature — each program block's width reflects its actual duration, current program shrinks as it plays, D-pad scrolls smoothly through upcoming shows, all channel rows stay time-aligned

## v3.80 - 2026-07-06
- TV guide: hourly view — each channel row now shows NOW + next 3 full-hour slots (e.g. 8 PM, 9 PM, 10 PM) with time labels in the header

## v3.79 - 2026-07-06
- TV guide: fix channels with no EPG data appearing in guide list (were showing "No guide data" which bypassed the filter)

## v3.78 - 2026-07-06
- TV: dedicated D-pad native recording scheduler — full-screen step-by-step flow: category → channel → date/time (NumberPickers) → duration → schedule; replaces the phone-style dialog on TV

## v3.77 - 2026-07-06
- Recording scheduler: only US| categories and channels shown (phone and TV)

## v3.76 - 2026-07-06
- Fix crash opening recording scheduler on large channel lists (SQLite variable limit exceeded with 55k+ channel IDs)

## v3.75 - 2026-07-06
- TV sidebar: app icon + MKTV wordmark with live clock, properly sized for Shield remote navigation

## v3.74 - 2026-07-06
- TV sidebar: replaced MKTV text with app logo (initial attempt)

## v3.73 - 2026-07-06
- TV player: press Yellow button (or X/F key) on remote to instantly cycle aspect ratio (Best Fit → Zoom → Stretch) without opening the control overlay

## v3.72 - 2026-07-06
- Fix EPG auto-refresh: was silently skipping all channels due to US-only category filter; now refreshes all favorited channels
- Fix recordings channel list: same filter bug — recordings now shows all live channels and categories
- Fix backup QR code: was too large/dense to scan; now encodes only login credentials as a compact URL — always scannable with phone camera
- Scanning the QR with phone camera opens MKTV app and pre-fills the login form
- TV sidebar: replaced "MKTV" text with app logo image

## v3.71 - 2026-07-06
- TV EPG guide: DPad right from channel list moves focus into the EPG guide; DPad left or Back returns to channel list
- TV EPG guide: timeline header above guide shows NOW and NEXT (+2h) times, updated every 30s
- TV home: FULL SCREEN button relocated to header row (was inside mini player info panel)
- TV home: EPG progress bar moved to full-width strip directly under mini player (matches video width)
- TV EPG guide: filter improved to exclude blank and placeholder entries

## v3.70 - 2026-07-06
- TV home: remove icon from RECORDINGS sidebar button

## v3.69 - 2026-07-06
- TV home: added RECORDINGS button to sidebar — opens recording scheduler directly from Shield remote
- TV home: EPG guide only shows channels that have EPG data

## v3.68 - 2026-07-06
- TV home: left panel drill-down nav — sidebar → categories → channels; back button goes up one level
- TV home: DPad up/down stays within sidebar (never drifts right)
- TV home: right panel replaced with live EPG guide (channel + now/next programs)
- TV home: removed Guide button from sidebar

## v3.67 - 2026-07-06
- Settings → Display: accent color picker — choose from 7 colors (Blue, Red, Green, Purple, Orange, Pink, Teal); applies immediately to tab indicator, sidebar buttons, mini player progress, and EPG text; persists across restarts

## v3.66 - 2026-07-05
- Mini player: stop retrying after 5 errors on a bad stream

## v3.65 - 2026-07-05
- Fix home screen mini player: remove stale retained-player logic, add reactive auto-play from recentChannels observer

## v3.64 - 2026-07-05
- Fix home screen mini player: cancel racing load jobs, skip re-prepare when player already active after rotation

## v3.63
- player: live streams now retry indefinitely on connection loss (backoff ramps to 30s then holds) — no more "stream unavailable" dead ends on spotty car/WiFi connections; VOD still stops at 5 attempts since VOD URLs can expire

## v3.62
- player: reverted fullSensor orientation (was breaking playback on phones and car boxes) — back to landscape lock which is stable on all devices; home screen rotation is handled separately by retained mini player

## v3.61
- player: if VLC or MX Player is selected but not installed, automatically switch back to built-in player and save the preference — no more system chooser popup

## v3.60 - 2026-07-05
- Update to v3.60

## v3.59
- recording: fix foreground service type mismatch (was mediaPlayback, now dataSync) — on Android 14 this caused startForeground to fail silently and recordings never started
- recording: acquire wake lock for the duration of the recording so the CPU stays awake and the network connection isn't dropped
- recording: switch to START_REDELIVER_INTENT so the service restarts with the original recording intent if the OS kills it mid-recording

## v3.58
- home: mini player video continues through screen rotation — player instance is retained across activity recreation instead of being destroyed and rebuilt

## v3.57
- player: reverted TextureView (caused blank video on many devices) — back to SurfaceView; rotation handled by lifecycle guard instead

## v3.56
- player: player is no longer released during config changes — video keeps playing seamlessly through rotation
- player: expanded configChanges coverage to handle Samsung/LG OEM rotation edge cases

## v3.55
- player: video now plays through screen rotation — portrait and landscape both work; no more video stopping when you rotate the phone

## v3.54
- player: auto-reconnect capped at 5 attempts instead of 20 — stops retrying sooner on dead streams
- TV: channel number jumping — type digits on the remote (e.g. 5, 12, 100) to jump to that channel position in the list
- EPG: tap a future show to get "Record" or "Remind Me" options — Record opens the scheduler and auto-schedules the recording

## v3.53
- TV: Pre-warm Streams on Focus — starts resolving a stream URL when a channel tile receives focus, before you press play; speeds up channel start on TV remotes
- TV Settings: new toggle for Pre-warm Streams on Focus (default ON); turn OFF to disable background stream checks on metered or slow connections

## v3.52 - 2026-07-05
- TV home: Guide section now shows full channel list instead of opening a separate EPG screen
- TV home: grid view toggle (⊞) appears next to the Guide tab when Guide is selected
- TV home: grid view shows channel logos in a 4-column tile layout; long-press Guide to open the EPG timeline
- player: overlay background tint removed — controls float over video without dimming the screen
- fix: bump script no longer adds duplicate changelog entries when notes are pre-written

## v3.51 - 2026-07-05
- fix: zoom/resize button moved into bottom control bar — now fully reachable via D-pad and reliable on Android TV
- fix: proper changelog notes added to all recent versions

## v3.50 - 2026-07-05
- fix: update no longer requires pressing twice — app auto-resumes download on return after granting install permission
- player: back button while overlay is open dismisses overlay only; double-tap back exits to home

## v3.49 - 2026-07-05
- player: D-pad up = next channel (higher), D-pad down = previous — matches standard TV remote direction
- fix: zoom/resize button click handling improved; requestLayout forces video surface to redraw

## v3.48 - 2026-07-05
- player overlay: all buttons (Guide, Back, Sleep, Play/Pause, CC, Stats, Resize) show blue focus ring on D-pad selection
- TV home: app now opens on Favorites tab by default
- TV home: fix D-pad drifting back to Live section — channel list observer now guards against wrong-section updates
- TV home: exiting fullscreen resumes mini-player on the correct channel (was always reverting to previous)

## v3.47 - 2026-07-05
- TV home: removed mic/voice search button — Google Assistant handles voice at system level
- player: D-pad navigates overlay buttons when overlay is open (up/down/left/right move focus between controls)
- player: overlay auto-hides 5 seconds after last D-pad press, not from when it first opened

## v3.46 - 2026-07-05
- removed voice search mic button from phone and TV home (Google Assistant already built into SHIELD)

## v3.45 - 2026-07-05
- XMLTV EPG: automatically fetches xmltv.php from your provider during every EPG refresh for richer guide data

## v3.43 - 2026-07-04
- fix: recordings stuck as "RECORDING" — service kill now writes FAILED status synchronously in onDestroy
- fix: opening Recordings screen auto-clears any entry still showing RECORDING past its expected end time

## v3.42 - 2026-07-04
- TV guide: pressing Guide now opens the full-screen EPG timeline (same as phone) instead of crashing
- TV fullscreen player: D-pad up/down changes channel immediately without needing overlay open first
- TV focus: hovering a channel row updates the info panel (name + EPG) without loading video; press OK to play
- removed: grid logo toggle and hints bar

## v3.41 - 2026-07-04
- TV home revamp: clock in sidebar, Now & Next EPG row expands on focus, auto-preview info on D-pad hover
- TV remote shortcuts: D-pad left returns to sidebar, Guide key handled, up/down channel nav in player

## v3.40 - 2026-07-04
- fix: SHIELD Guide button no longer backgrounds the app; shows overlay in player

## v3.39 - 2026-07-04
- fix: crash in getEpgForStreams - migrate epg_entries schema to add missing nowPlaying/hasArchive columns

## v3.38 - 2026-07-04
- settings nav: Refresh EPG + Check Update buttons below Logout

## v3.37 - 2026-07-04
- recordings: cloud export via share sheet; TV settings: EPG refresh + update check under Logout

## v3.36 - 2026-07-04
- recording channel picker: category folders + search across all channels

## v3.34 - 2026-07-04
- add EPG now-playing info to recording channel picker

## v3.33 - 2026-07-04
- fix: recording scheduler top bar no longer hidden under status bar

## v3.32 - 2026-07-04
- fix: rebuild with v3.30 rotation and fullscreen-exit Favorites fixes included

## v3.31 - 2026-07-04
- fix: rebuild with v3.30 rotation and fullscreen-exit Favorites fixes included

## v3.22 - 2026-07-03
- fix landscape video not showing - remove hardcoded height override on mini player container

## v3.21 - 2026-07-03
- store last selected tab in ViewModel so rotation always restores correct tab and category

## v3.20 - 2026-07-03
- fix rotation resetting tab/category; playing channel scrolls into view when list collapses

## v3.19 - 2026-07-03
- currently playing channel always highlighted in list (on load, resume, guide tap, and channel select)

## v3.18 - 2026-07-03
- landscape channel list expands to 6 rows on scroll, collapses after 5s idle or channel tap

## v3.17 - 2026-07-03
- v3.16: fix return from fullscreen - instant scroll to channel, preserve tab and category

## v3.16 - 2026-07-03
- v3.15: remove playback speed button from player overlay

## v3.15 - 2026-07-03
- v3.14: returning from fullscreen restores the active tab and scrolls to the playing channel

## v3.14 - 2026-07-03
- v3.13: health badge background transparent; revert accidental EPG bar change

## v3.13 - 2026-07-03
- v3.13: EPG progress bar on channel rows made transparent

## v3.12 - 2026-07-03
- v3.12: landscape expanded channel list fixed to 4 rows (300dp)

## v3.11 - 2026-07-03
- v3.11: landscape expanded channels take 2/3 height (4 rows), mini player shrinks to 1/3

## v3.10 - 2026-07-03
- v3.10: landscape toggle button moves into left black bar of mini player; channel list auto-collapses after 5s idle

## v3.9 - 2026-07-03
- v3.9: landscape mode auto-collapses channel list when playing; tap toggle to expand

## v3.8 - 2026-07-03
- Update to v3.8

## v3.7 - 2026-07-03
- Update to v3.7

## v3.6 - 2026-07-03
- Update to v3.6

## v3.5 - 2026-07-03
- Update to v3.5

## v3.4 - 2026-07-03
- Update to v3.4

## v3.3 - 2026-07-02
- Update to v3.3

## v3.2 - 2026-07-02
- Update to v3.2

## v3.0 - 2026-07-02
- fix sync pairing code resolution via lookup table; short code now correctly maps to full Firebase UID

## v2.100 - 2026-07-02
- replace GitHub Gist sync with Firebase Firestore; pairing code to sync between devices

## v2.98 - 2026-07-02
- debug reports now sent to Discord via Captain Hook; no token required

## v2.96 - 2026-07-02
- sync via public Gist; debug copies to clipboard when no token set

## v2.95 - 2026-07-02
- add GitHub token entry to Sync settings (phone + TV); classic token required for gist sync

## v2.94 - 2026-07-02
- fix genre chips hiding on Favorites/Guide; add genre chips to landscape categories column

## v2.93 - 2026-07-01
- landscape: hide categories column + bigger mini player when no categories shown

## v2.92 - 2026-07-01
- Update to v2.92

## v2.91 - 2026-07-01
- remove fullscreen zoom button from portrait layout; tap mini player to go fullscreen instead

## v2.90 - 2026-07-01
- top bar layout: settings and refresh anchored left, search and mic pinned right

## v2.88 - 2026-07-01
- fix tab/button hiding on both phone and car box (repeatOnLifecycle + width=0); fix fullscreen retry loop with 400ms delay before PlayerActivity launch

## v2.86 - 2026-07-01
- car box: hide Movies/Series sidebar when unchecked in settings; fix full-screen playback retry by stopping mini player before launch

## v2.85 - 2026-07-01
- fix Movies/Series/History tabs not hiding on car box; fix full-screen playback retry loop by releasing mini player stream before launch

## v2.84 - 2026-07-01
- fix channel list on car box: proportional 3-column layout, correct tab mapping, auto-select first category on load

## v2.83 - 2026-07-01
- mini player larger on tablet/landscape; genre filter chips in Live tab; best fit/zoom/stretch resize modes with toast; restore picker opens at storage root; M3U channels now visible on home screen; mini player stays on full-screen channel when returning; token no longer compiled into APK

## v2.81 - 2026-06-30
- **Splash screen**: version label now reads from BuildConfig instead of a hardcoded string, so it never goes stale again

## v2.80 - 2026-06-30
- **Auto Backup**: weekly backups now save to Downloads/MKTV (public storage) instead of the app's hidden Android/data folder, so they're visible in file managers and the in-app Restore picker
- **Release build**: fixed missing dataSync foregroundServiceType causing lint failures

## v2.79 - 2026-06-30

## v2.78 - 2026-06-30
- **Recording Scheduler**: Schedule recordings by channel, start time, and duration Ã¢â‚¬â€ saved as .ts files to Movies/MKTV/ on device
- **Ã¢ÂÂº REC button**: Added to top bar on all screen variants (phone portrait, landscape, TV, tablet)
- **PiP corner**: Mini player collapses to bottom-right corner so you can browse channels while a stream keeps playing
- **Channel change OSD**: D-pad up/down flips channels with a 2.5s overlay showing channel name + current EPG program and progress bar

## v2.77 - 2026-06-29
- **Chromecast**: Removed cast debug toasts; cast is now production-ready

## v2.76 - 2026-06-29
- **Chromecast**: Fetch EPG before casting so program info appears on TV; proxy rewrites subtitle track URIs in m3u8 tags

## v2.75 - 2026-06-29
- **Chromecast**: Send current EPG program title as subtitle track in cast metadata

## v2.74 - 2026-06-29
- **Chromecast**: Switching channels while casting now reloads stream on the Chromecast

## v2.73 - 2026-06-29
- **Chromecast**: Resolve segment URLs from the final redirect URL, not the original m3u8 Ã¢â‚¬â€ fixes streams that redirect before serving

## v2.72 - 2026-06-29
- **Chromecast**: Forward Chromecast user-agent to IPTV server so segments aren't blocked

## v2.71 - 2026-06-28
- **Chromecast**: CORS proxy now forwards Cloudflare session cookies from m3u8 to segment requests

## v2.70 - 2026-06-28
- **Chromecast**: Proxy logs full URL, content-type, and m3u8 preview to logcat; detects playlists by content peek

## v2.68 - 2026-06-28
- **Chromecast**: Proxy adds CORS headers to m3u8 only; segments go direct to IPTV server (native HLS skips CORS)

## v2.66 - 2026-06-28
- **Auto-play next episode**: 10-second countdown card at end of each series episode then auto-advances

## v2.65 - 2026-06-28
- **Notifications**: Request POST_NOTIFICATIONS permission at runtime so EPG reminders actually fire on Android 13+

## v2.64 - 2026-06-28
- **Chromecast**: Live streams now use STREAM_TYPE_LIVE Ã¢â‚¬â€ fixes stall caused by missing EXT-X-ENDLIST on live HLS

## v2.60 - 2026-06-27
- **Chromecast**: Local CORS proxy fixes IDLE_REASON_ERROR; proxy detects device IP via NetworkInterface scan

## v2.58 - 2026-06-27
- **Chromecast**: Cast status check added; buffer health badge hides while casting

## v2.57 - 2026-06-27
- **Chromecast**: Fix cast session missed when media route picker caused onPause

## v2.56 - 2026-06-27
- **TV Settings**: Fix D-pad sidebar navigation Ã¢â‚¬â€ focus chain was broken after Settings redesign

## v2.54 - 2026-06-27
- **Sync**: GitHub token input added to TV Settings sync panel

## v2.53 - 2026-06-27
- **Chromecast**: Fix playback Ã¢â‚¬â€ contentId and session wiring corrected; cast button now hides with player controls

## v2.52 - 2026-06-27
- **Sync**: Auto-discovers existing Gist on a second device Ã¢â‚¬â€ no need to manually enter Gist ID

## v2.51 - 2026-06-27
- **EPG**: Fix wrong program showing in player overlay and mini player info bar

## v2.50 - 2026-06-26
- **Security**: GitHub token removed from compiled APK; stored in DataStore at runtime only

## v2.49 - 2026-06-26
- **UI**: Settings headers use wrap_content; split view renamed; login and mosaic layout cleanup

## v2.48 - 2026-06-26
- **Guide**: Fix grid always opening same channel Ã¢â‚¬â€ onResume was racing the ActivityResult callback; fixed with suppressMiniAutoResume flag

## v2.47 - 2026-06-26
- **Guide**: Tapping a program in the grid now opens it in the mini player instead of full player

## v2.46 - 2026-06-26
- **Guide**: Grid view supports fullscreen tap-to-play for any channel or program slot

## v2.45 - 2026-06-26
- **Guide**: Fix history tab showing stale data and channels jumping position; fix guide EPG not reloading after refresh

## v2.43 - 2026-06-26
- **Guide**: No longer re-fetches EPG on every visit Ã¢â‚¬â€ uses cached data, much faster to open

## v2.42 - 2026-06-26
- **Guide**: Timeline scrolls to current time on open; past programs filtered out

## v2.41 - 2026-06-26
- **Channels**: Instant load from local cache with refresh button; background sync updates silently

## v2.40 - 2026-06-26
- **Guide**: Channels without EPG data are hidden from the guide grid

## v2.39 - 2026-06-26
- **Auto-backup**: Weekly automatic backup runs in background via WorkManager
- **Onboarding**: First-run feature tour dialog highlights key features for new users

## v2.38 - 2026-06-26
- **Performance**: Instant channel load from cache; network sync runs in parallel background thread

## v2.37 - 2026-06-26
- **Bulk favorites**: Long-press to select multiple channels and favorite/hide them at once
- **Channel hide**: Hide channels you never watch Ã¢â‚¬â€ accessible via filter toggle
- **History tab**: New tab showing recently watched channels
- **Similar channels**: Player suggests similar channels when stream ends
- **Buffer health badge**: Live indicator in player shows buffering quality (Good / Weak / Poor)
- **TV home screen**: Favorite channels published to Android TV home screen row

## v2.36 - 2026-06-26
- **TV Settings**: Full redesign Ã¢â‚¬â€ blue left-bar active indicator, D-pad focus chain on all 8 nav items, Enter key jumps to content panel

## v2.35 - 2026-06-25
- **UI**: Top bar flush to screen edge; status bar hidden edge-to-edge

## v2.34 - 2026-06-25
- **Fullscreen**: Status bar and nav bar hidden; swipe down from top to peek at system UI

## v2.33 - 2026-06-25
- **Landscape**: Landscape layout added for phones Ã¢â‚¬â€ vertical sidebar + smaller mini player

## v2.32 - 2026-06-25
- **Speed test**: Built-in speed test in settings
- **Reconnect**: Improved reconnect logic with exponential backoff
- **Reminders**: Set EPG reminder for upcoming programs
- **What's On Now**: Quick-access panel showing what's currently airing across favorites

## v2.31 - 2026-06-25
- **Settings**: Fixed all settings bugs Ã¢â‚¬â€ status messages restored, changelog accessible, backup scrollable

## v2.28 - 2026-06-25
- **Channel Mosaic**: Multi-stream grid view Ã¢â‚¬â€ watch up to 4 channels simultaneously in a 2Ãƒâ€”2 grid

## v2.27 - 2026-06-25
- **EPG Timeline**: Full grid guide showing current + upcoming programs across all channels with horizontal scrolling
- **Channel Timers**: Set a timer to switch to a channel when a specific program starts

## v2.26 - 2026-06-25
- **Hero banner**: Channel logo and full EPG description shown when a channel is selected
- **Stream stats overlay**: Tap info button in player to see bitrate, resolution, dropped frames, buffer level

## v2.25 - 2026-06-25
- **External player**: Option to open streams in VLC or other installed players
- **Voice search**: Tap mic button to search channels by voice
- **Release signing**: Dedicated keystore for consistent signed builds across devices

## v2.24 - 2026-06-25
- **Android TV UI**: Dedicated leanback home screen with D-pad-optimised channel grid
- **Home screen widget**: Current EPG info widget for Android home screen
- **Favorites drag reorder**: Long-press drag to reorder favorite channels
- **Timeshift replay**: Replay last N minutes of a live channel (where provider supports it)
- **Player retry countdown**: Visual countdown before auto-retry on stream failure

## v2.23 - 2026-06-25
- **Stream health checker**: Background monitor detects dead streams and flags them
- **Chromecast**: Cast live TV to any Chromecast on the same network
- **Mini player EPG**: Current program name and progress bar shown below mini player

## v2.22 - 2026-06-25
- **M3U Playlist import**: Load any M3U/M3U8 playlist by URL or local file Ã¢â‚¬â€ works alongside Xtream Codes
- **Player: Audio & subtitle track selection**: Tap CC button to pick audio language or subtitle track
- **Player: Playback speed control**: 0.25Ãƒâ€” to 2Ãƒâ€” speed selector (great for VOD)
- **Player: Sleep timer**: Auto-stops playback after 15/30/60/90/120 minutes
- **Player: Brightness/volume gestures**: Swipe left side vertically to adjust brightness, right side for volume
- **Player: Buffering indicator**: Clear spinner replaces invisible wait state
- **Player: DASH & SmoothStreaming**: Added MPEG-DASH and Smooth Streaming codec support
- **Series detail view**: Tapping a series now opens a full episode browser organized by season
- **WATCHING tab**: New tab showing all in-progress VOD with resume progress bars
- **VOD search**: Search bar now filters movies when on the Movies tab
- **VOD progress bars**: Watch progress visible on every movie card
- **Dependencies**: Media3 1.4.1, Material 1.12.0, Room 2.7.1, Lifecycle 2.8.7

## v2.21 - 2026-06-25 17:49
- Add Multi-view, Smart EPG progress bars, Cross-device sync

## v2.20 - 2026-06-25 16:40
- Redesigned TV settings with full phone feature parity: EPG refresh with live progress, auto-refresh schedule, format toggle, version display, full server management, improved visual layout

## v2.19 - 2026-06-25 15:42
- Search bar moved to top right with X clear button; large screens (600dp+) treated as TV

## v2.18 - 2026-06-25 11:26
- Fix Android TV settings - proper layout, D-pad navigation, QR backup, Updates section

## v2.17 - 2026-06-25 10:13
- Fix server switching - servers now save, display, and switch correctly

## v2.16 - 2026-06-25 09:47
- Fix servers section missing from layout, add sectionServers with rvServers and btnAddServer

## v2.15 - 2026-06-25 09:28
- Fix server switch - clear DB and swap credentials on toggle

## v2.14 - 2026-06-25 09:23
- Add Switch button for server switching, fix crash on server swap

## v2.13 - 2026-06-24 19:56
- Phone backup uses file picker, TV boxes use QR code

## v2.12 - 2026-06-24 19:50
- Fix restore to use file picker on phone instead of hardcoded filename

## v2.11 - 2026-06-24 19:44
- Backup uses file picker on phone, QR code on TV boxes

## v2.10 - 2026-06-24 19:42
- Backup uses file picker on phone, QR code on TV boxes

## v2.9 - 2026-06-24 19:04
- Fix restore file picker, favorites sort to top, global search with US filter, guide hides channels without EPG, dpad and swipe up/down channel switching, version number in settings

## v2.7 - 2026-06-23 17:09
- Disable VOD/Series fetch to prevent OOM crash, fix debug report token, search debounce, restore favorites fix

## v2.6 - 2026-06-23 16:34
- Fix backup/restore with favorites and categories, live search with debounce, channel highlight on home screen

## v2.4 - 2026-06-23 11:53
- Release v2.4

## v2.3 - 2026-06-23 11:49
- Guide shows favorited category channels, currently playing channel highlighted, debug report token fixed

## v2.2 - 2026-06-23 09:38
- Fix update download, debug logging for URL resolution

## v2.1 - 2026-06-23 02:28
- Switched to semantic versioning

## v1.1 (build 37) - 2026-06-23 02:26
- Version 2.0 - MKTV rebrand, portrait UI, mini player, VOD progress, collapsible settings, backup/restore, debug reports, Android TV support

## v1.1 (build 35) - 2026-06-23 02:02
- Collapsible settings sections, crash log in debug report, QR backup with MKTV logo, timestamped backup files

## v1.1 (build 34) - 2026-06-23 01:02
- VOD progress tracking and resume, seek bar, QR backup, backup/restore settings with credentials and favorites, Android TV/Shield support, D-pad focus highlight

## v1.1 (build 33) - 2026-06-22 17:20
- Play/pause button in player, single tap channel switching, no double tap needed

## v1.1 (build 32) - 2026-06-22 17:07
- Movies/Series tab toggles in settings, category long-press restored, mini player keeps playing when going to settings, EPG skips errored channels

## v1.1 (build 29) - 2026-06-22 15:32
- Portrait mode home/login, mini player on home screen, single tap plays in mini player, double tap opens fullscreen

## v1.1 (build 28) - 2026-06-22 14:18
- MKTV rebrand: app name and icon updated

## v1.1 (build 27) - 2026-06-22 13:52
- Port rkinnc fixes: playback retry, ExoPlayer lifecycle, UpdateChecker hardening, EPG retry, response checks, observer dedup

## v1.1 (build 26) - 2026-06-19 17:37
- Long-press or star tap to favorite channels; favorites tab shows flat channel list

## v1.1 (build 25) - 2026-06-19 02:01
- Fix in-app install trigger using progress polling instead of broadcast receiver

## v1.1 (build 24) - 2026-06-19 01:55
- New CRT retro app icon

## v1.1 (build 23) - 2026-06-19 01:22
- Fix GitHub redirect issue for in-app APK download

## v1.1 (build 22) - 2026-06-19 01:14
- Fix OOM crash caused by OkHttp BODY logging on large VOD/series responses

## v1.1 (build 21) - 2026-06-19 01:03
- Fix VOD and series loading; fetch in background to keep live channels fast

## v1.1 (build 20) - 2026-06-19 00:43
- Fix in-app install on Android 15

## v1.1 (build 19) - 2026-06-19 00:38
- USA filter now applies instantly without restarting app

## v1.1 (build 18) - 2026-06-19 00:28
- Fix in-app install permission for Android 15

## v1.1 (build 17) - 2026-06-19 00:23
- Add download progress bar for in-app updates

## v1.1 (build 16) - 2026-06-19 00:15
- Version display fix, in-app updater improvements

## v1.1 (build 15) - 2026-06-19 00:04
- Test in-app update download

## v1.1 (build 14) - 2026-06-18 23:33
- Add check for updates in settings

## v1.1 (build 13) - 2026-06-18 23:04
- Player UI overhaul: touch zones for channel change, resize button in overlay, favorites drawer with close button, buttons show on tap

## v1.1 (build 12) - 2026-06-17 20:04
- Add resize mode button to player; add |US| category filter support

## v1.1 (build 11) - 2026-06-16 00:34
- Confirmed provider has no catch-up archive flags; REPLAY label dormant; updater working end-to-end

## v1.1 (build 10) - 2026-06-16 00:09
- Test update pipeline end to end

## v1.1 (build 9) - 2026-06-15 19:24
- Added What's New changelog viewer in Settings

## v1.1 (build 8) - 2026-06-15 19:17
- Guide tab now shows favorite channels; increased player buffer for car box; restored US filter/favorites after external edits; category favorite stars; app-wide fullscreen

## v1.1 (build 7) - 2026-06-13 10:06
- Reverted EPG refresh to favorited channels only (US| full set too slow)

## v1.1 (build 6) - 2026-06-13 09:54
- Fixed US-only filter (Arabic channels removed), fixed favorites bleeding into Live, EPG now displays NOW/NEXT, home data loads on launch

## v1.1 (build 5) - 2026-06-11 01:37
- EPG refresh now only loads favorited channels; auto-login keeps user signed in

## v1.1 (build 4) - 2026-06-11 01:28
- Added Android TV support

## v1.0 (build 3) - 2026-06-11 01:28
- Fixed channel logo loading

## v1.0 (build 2) - 2026-06-11 01:27
- Scoped EPG refresh to US| categories, fixed Hilt worker crash

## v1.0 (build 1)
- Initial working build
- Xtream Codes login + auth
- Live TV with categories, channels, search, favorites
- VOD movies with playback
- Series list
- ExoPlayer with HLS support
- EPG database + worker
- Background EPG refresh (Hilt worker)
- Scoped EPG refresh to US| categories only
- App icon
