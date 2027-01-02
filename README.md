# Tidelight Browser

A light Android browser. It is about as small as an app gets, because it shows pages with the web engine your phone already has.

**Download:** https://github.com/RetroTheNoobie/tidelight-browser/releases/latest/download/tidelight-browser.apk
(Android 7 or newer; private tabs need Android 9)

This is an early test version. [FEATURES.md](FEATURES.md) lists every feature and its limits.

## What it does

- **Blocking:** a built-in list, public lists fetched from their own servers, hiding of what is left, your own rules, exceptions for each site.
- **Time Machine:** copies of pages to read without internet and to compare. Off until you turn it on.
- **Privacy:** https first with a warning page, links without tracking parts, a phone that is harder to recognize, switches for single web features.
- **Tabs:** groups, search, pictures, workspaces (also with sign-ins of their own), split view, sleeping tabs. Private tabs in a process of their own.
- **Downloads** in parts, with pause and resume.
- **Looks:** themes and a theme maker, start page with clock, notes and photo, dark websites, styles and scripts for sites, buttons of your choice.
- **Vault** for passwords, cards, addresses and texts: encrypted, behind the screen lock of the phone.
- Bookmark folders, statistics that stay on the phone, checks of a failed connection, print, keyboard shortcuts, files for bookmarks and customization.
- English, German and Spanish.

Careful by default: a site with a bad certificate never opens, `http` is marked as not secure, and camera, microphone, location and other apps are
only reached after a question. No accounts, and nothing is reported to anyone. Google Safe Browsing, part of Android's WebView, warns about
dangerous sites; it can be turned off in Settings.

## How it is made

| Folder | What is in it |
|---|---|
| `core/` | Rust: everything that is not Android itself, such as tabs, blocking, comparing, themes, the rules of the vault, and all files |
| `android/` | A thin Java shell around Android System WebView, without libraries |
| `tests/` | The test that uses the installed app on an emulator |
| `scripts/` | `test.sh` (unit tests), `build.sh` (the APK), `emulator-test.sh` |

`scripts/build.sh` needs the Android SDK, a JDK and Rust. It uses no Gradle. GitHub Actions builds, signs, tests and publishes.

## Credits

Based on ideas and code from [Gunwale](https://github.com/Hansolox80/gunwale) by Hansolox80 and contributors, used under the
MIT License ([full text](licenses/GUNWALE-LICENSE.txt)). Tidelight is an unofficial, separate project. It is not made, checked or
endorsed by Gunwale's authors, so please don't report Tidelight problems to them.

From Gunwale come, all changed:

- telling addresses from searches (`core/src/address.rs`)
- the built-in list of ad and tracker hosts (`core/src/blocklist.txt`)
- the choice of public lists and their three sizes (`core/src/lists.rs`)
- the script against ads in YouTube videos
- the rules for what the Time Machine never keeps
- the tracking parts of links and the choice of web features to protect (`core/src/privacy.rs`)

The features follow Gunwale's list; looks, names and texts are Tidelight's own.

The public block lists are not part of the app. It fetches them from their authors when they are turned on: Peter Lowe's list, EasyList,
EasyPrivacy, EasyList Cookie and Fanboy's lists (GPL 3 or CC BY-SA 3.0), and the uBlock filters (GPL 3). The app shows each with its license and page.

Other software in the app: [`android/assets/licenses.txt`](android/assets/licenses.txt).
