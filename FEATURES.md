# Gunwale's features in Tidelight

One row for each feature in [Gunwale's README](https://github.com/Hansolox80/gunwale) (read at version 1.0-b9, commit ec2c290), and where
Tidelight for Android stands. Names of features describe them; looks, texts and names in the app are Tidelight's own.

| Group | Feature | State | Reason or note |
|---|---|---|---|
| 0 Base | Tabs, back and forward, reload, stop, fullscreen, find in page, share, bookmarks, history | done | Since 0.1.0 |
| 0 Base | Private windows with a profile of their own that is deleted | done | A process of its own, since 0.1.0. Needs Android 9 |
| 0 Base | Questions for camera, microphone and location | done | Since 0.1.0. Asked every time |
| 1 Blocking | Ad and tracker blocking by host, switch, per-site exception | done | Since 0.1.0. The built-in list stays as the base |
| 1 Blocking | Public lists in three sizes (Peter Lowe, EasyList, EasyPrivacy, uBlock filters, EasyList Cookie, Fanboy) | done | Fetched from their own servers, none is in the APK. Rules that need scripts of uBlock Origin are left out |
| 1 Blocking | Cosmetic hiding | done | With plain CSS selectors; procedural rules are left out |
| 1 Blocking | Custom rules | done | Own page; says which lines do nothing |
| 1 Blocking | Weekly updates with ETag for each list | done | While the browser is open |
| 1 Blocking | Which list didn't come, and why; tried again sooner | done | In the settings and in the menu of a page |
| 1 Blocking | Ads inside YouTube videos | done | Tested against a stand-in, not with real YouTube ads, which a test server does not get reliably |
| 1 Blocking | Clean target of ad and tracker redirects on the error page | done | A link that goes straight to the site behind it |
| 2 Time Machine | Off until turned on; smart, watched sites, only when asked | done | Smart saves a page where the person stays for 15 seconds, watched sites after 4 |
| 2 Time Machine | Copies of each site by date, each part kept once, compressed | done | SHA-256, deflate |
| 2 Time Machine | Offline reading without scripts | done | From a web archive, scripts off and network off |
| 2 Time Machine | Text comparison with added and removed lines | done | The comparison needs a second copy; there is no comparison with a page that was not saved |
| 2 Time Machine | Images and links of a copy | done | With keys taken out of the addresses |
| 2 Time Machine | Appearance side by side or under a divider | done | Under a divider |
| 2 Time Machine | Tabs of another day | done | The last 60 days |
| 2 Time Machine | Size limit, delete all, list of sites never saved | done | 100 MB to 2 GB |
| 2 Time Machine | Never private tabs, typed text, sign-in and payment pages | done | A page with typed text is not saved at all |
| 3 Privacy | HTTPS-only with a warning page | done | Typed and tapped http addresses are tried over https first |
| 3 Privacy | Tracking parameters taken out of addresses | done | Not for redirects, which break easily |
| 3 Privacy | Fingerprint resistance (canvas, audio, hardware, WebGL) | done | In the page itself, so a determined site can notice it. Needs a WebView from 2021 or newer |
| 3 Privacy | Switches for WebGL, WebGPU, sensors, beacons, clipboard | done |  |
| 3 Privacy | Standard, strict and custom profiles, per-site exceptions | done | Private tabs have all of strict but HTTPS-only |
| 3 Privacy | GPC, DNT, strict referrer | done | As headers only for pages that Tidelight opens itself: WebView lets no app change the headers of the other requests |
| 3 Privacy | WebRTC without the public IP address | done | Calls only through the relay of the service |
| 3 Privacy | Third-party cookies blocked | done | Since 0.1.0, WebView's default |
| 4 Address bar | Completes addresses in place from history and bookmarks | done | Not while the keyboard still forms a word |
| 4 Address bar | Own search engines with keywords | done | And @bing for the built-in ones |
| 5 Tabs | Pin, duplicate, mute, reorder, reopen closed tab | done | Hold a tab in the list |
| 5 Tabs | Favicons | done | In lists of pages and tabs, kept in the cache |
| 5 Tabs | Zoom for each site | done | Text size, in "This site" |
| 5 Tabs | Tab groups | done | Names, six colors, folding |
| 5 Tabs | Tab search | done |  |
| 5 Tabs | Workspaces | done | The tabs of the closed ones take no memory |
| 5 Tabs | Pictures of tabs | done | Or a plain list. Private ones stay in memory |
| 5 Tabs | Split view | done | Two pages above each other, or side by side when the phone is turned |
| 5 Tabs | Memory saver: sleep after a time, limit of awake tabs, sleep all now | done | Also when Android needs memory |
| 5 Tabs | Typed text keeps a tab awake | done | Unless Android runs out of memory |
| 5 Tabs | Energy saver | done | Follows the phone by default |
| 5 Tabs | Page preloading, off by default | done | Links of the same site, when touched |
| 6 Downloads | Multi-part downloads, pause, resume, retry | done | Up to 8 connections. From private tabs Android downloads, in one part |
| 6 Downloads | Downloads page with search, pause all, clear | done |  |
| 6 Downloads | Open when done | done | While Tidelight is in front; Android allows no more |
| 7 Looks | Themes, one for light and one for dark | done | 12 of its own |
| 7 Looks | Theme maker with contrast check, import and export | done | Shared as one line of text |
| 7 Looks | Accent color, densities | done | The accent is made darker or lighter until it can be read |
| 7 Looks | Start page layouts with clock, notes, photo, pattern, or an own site | done |  |
| 7 Looks | Dark colors on websites | done | Needs Android 10; only while Tidelight is dark |
| 7 Looks | CSS and JS per site | done | Not in private tabs. Scripts run in the page itself |
| 7 Looks | Toolbar with buttons to choose | done | Up to four and the menu, at the top or the bottom |
| 8 Extras | Local statistics | done | Pages, sites, blocked requests and downloads. Never private tabs |
| 8 Extras | Error page with network diagnostics | done | Network, name, server and encryption, one after another. Only the failed site is asked |
| 8 Extras | Profiles | done | As sign-ins of their own for each workspace: cookies and site data are apart, history and bookmarks are shared. Needs a recent WebView; the emulator of the tests has an older one, so this could not be tried there |
| 8 Extras | Sites as apps (home-screen shortcuts) | done | An icon that opens the site in Tidelight, not in a window of its own. Needs Android 8 |
| 8 Extras | Languages | done | English, German and Spanish |
| 8 Extras | Export and import of the customization | done | One file with a fixed list of what may be in it. Scripts for sites and everything personal stay out |
| 8 Extras | Bookmark folders, HTML import and export | done | Folders in folders are written "A / B" |
| 8 Extras | Print | done | Or save as PDF, with Android's own window |
| 8 Extras | Shortcuts of a real keyboard, changeable | done |  |
| 8 Extras | Update check | done | Only when tapped. It opens the download page and installs nothing by itself |
| 8 Extras | Reset settings, delete browsing data by time, factory reset | done | WebView can only delete all cookies and the whole cache, not by time |
| 8 Extras | Welcome page | done | Offered on the start page, never in the way |
| 9 Vault | Encrypted vault for passwords, cards without CVV, addresses, documents | done | AES-256-GCM, the key is held by Android Keystore. Texts instead of files as documents |
| 9 Vault | Save, update and fill in on the exact origin | done | Never on http, in frames, in hidden fields, in private tabs, or into a form that sends to http |
| 9 Vault | CSV import and export | done | Passwords only |
| 9 Vault | Unlock with the screen lock of the phone, closes by itself | done | After 5 minutes without use, or 1 minute after leaving. Turning the screen lock off destroys the key, and the app says so before |
| Not here | Frameless title bar, window controls, Aero Snap, window color sync | does not apply | Phones have no windows with title bars |
| Not here | Tabs moved between windows | does not apply | One window |
| Not here | Hover cards, address of the link under the pointer, middle click, mouse side buttons | does not apply | They need a mouse. Holding a link shows its address |
| Not here | Vertical sidebar, bookmarks bar | does not apply | No room for them on a phone; the tab list and the start page do their work |
| Not here | Extensions of Chrome and Edge | not possible | Android System WebView has no extension system |
| Not here | Uninstaller | does not apply | Android removes apps, and their data with them |
| Not here | Import from other browsers on the computer | not possible | Android keeps the data of each app from the others. Bookmarks come in as an HTML file instead |
| Not here | Updates that install themselves | not possible | Only Android installs apps, after asking |
| Not here | Isolated world for page scripts | not possible | WebView offers it to no app in a stable way, so scripts of the person run in the page itself |
| Not here | Installers, channels, command line, icon styles of the ship | does not apply | Of the desktop program |
