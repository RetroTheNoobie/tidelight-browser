# Tidelight Browser

A light Android browser. It is about as small as an app gets, because it shows pages with the web engine your phone already has.

**Download:** https://github.com/RetroTheNoobie/tidelight-browser/releases/latest/download/tidelight-browser.apk
(Android 7 or newer; private tabs need Android 9)

This is an early test version.

## What it does

- Tabs that come back after a restart. Only the last three used stay in memory; the others sleep.
- One bar for addresses and searches, with six search engines to choose from.
- Blocks well-known ad and tracking hosts, with a switch for all sites and one for each site.
- Private tabs in a process of their own. Their history, cookies and site data are deleted when they close.
- Bookmarks, history, find in page, share, desktop site, downloads, uploads, fullscreen video, light and dark theme.
- Careful by default: a site with a bad certificate never opens, `http` is marked as not secure, and camera, microphone, location
  and other apps are only reached after a question.
- No accounts and no statistics. Google Safe Browsing, part of Android's WebView, warns about dangerous sites; it can be
  turned off in Settings.

## How it is made

| Folder | What is in it |
|---|---|
| `core/` | Rust: tabs, addresses, blocking, history, bookmarks, settings and their files |
| `android/` | A thin Java shell around Android System WebView, without libraries |
| `tests/` | The test that uses the installed app on an emulator |
| `scripts/` | `test.sh` (unit tests), `build.sh` (the APK), `emulator-test.sh` |

`scripts/build.sh` needs the Android SDK, a JDK and Rust. It uses no Gradle. GitHub Actions builds, signs, tests and publishes.

## Credits

Based on ideas and code from [Gunwale](https://github.com/Hansolox80/gunwale) by Hansolox80 and contributors, used under the
MIT License ([full text](licenses/GUNWALE-LICENSE.txt)). Tidelight is an unofficial, separate project. It is not made, checked or
endorsed by Gunwale's authors, so please don't report Tidelight problems to them.

From Gunwale come, both changed: telling addresses from searches (`core/src/address.rs`, from `src/navigation.rs`) and the list of
ad and tracker hosts (`core/src/blocklist.txt`, from `filters/builtin.txt`).

Other software in the app: [`android/assets/licenses.txt`](android/assets/licenses.txt).
