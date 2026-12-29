**Early test version.** Expect rough edges, and keep another browser for important things.

## How to install

1. On your Android phone (Android 7 or newer), tap **tidelight-browser.apk** under *Assets* below.
2. Open the file when the download is done.
3. If your phone says that it doesn't allow installing from this source, tap **Settings**, turn on **Allow from this source**, and go back.
4. Tap **Install**. Google Play Protect may warn because it doesn't know the app: it is new and not in the Play Store.

There are no automatic updates. To get a newer version, download and install it the same way; your tabs and bookmarks stay.

## What works

- Tabs that come back after a restart, and that sleep when not used to save memory
- One bar for addresses and searches, with six search engines (DuckDuckGo at first, change it in Settings)
- Back, forward, reload, stop, find in page, share, desktop site
- Bookmarks, history with search and clearing
- Downloads, sending files to websites, fullscreen video
- Blocking of well-known ad and tracking hosts, with an off switch for everything or for one site
- Private tabs whose history, cookies and site data are deleted when they close (Android 9 or newer)
- Light and dark theme
- Sites with a bad certificate never open, `http` sites are marked as not secure, and camera, microphone, location and other apps are only reached after a question

No accounts and no statistics.

## Known gaps

- The blocking list is small. Some ads still show, also inside YouTube videos.
- After a restart each tab opens its last page, without the pages before it.
- Files that a page makes by itself (`blob:` and `data:` links) can't be saved yet.
- No saved passwords of its own, no extensions, no sync, English only.
- Some sites may not let you sign in, because cookies of other sites are blocked.
- Tested on emulators with Android 14 and, more briefly, Android 7. Not yet on a real phone.

## Credit

Based on ideas and code from [Gunwale](https://github.com/Hansolox80/gunwale) by Hansolox80 and contributors, used under the MIT License. Tidelight is an **unofficial**, separate project. It is not made, checked or endorsed by Gunwale's authors, so please don't report Tidelight problems to them. All licenses are in the app under Settings > About & licenses.
