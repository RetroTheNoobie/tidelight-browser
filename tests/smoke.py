"""The short test, for Android versions whose old web engine and screens the long one doesn't fit."""
import sys
import time

import emulator as e


def main(apk):
    e.serve(8765)
    print('Android', e.shell('getprop ro.build.version.release').strip(), e.shell('dumpsys webviewupdate').strip()[:300])
    e.adb('install', apk)
    e.adb('logcat', '-c')
    e.start()
    e.wait('Tap the bar below')
    e.shot('empty-tab')
    e.type_address(e.SITE + '/one')
    e.wait('Not secure')
    for _ in range(30):
        if any(r[1] == '/one' for r in e.requests):
            break
        time.sleep(1)
    else:
        raise AssertionError('the page was not asked for')
    time.sleep(3)
    e.shot('page')
    e.menu('New tab')
    e.wait('Tap the bar below')
    e.wait('2 tabs open')
    e.menu('New private tab')
    time.sleep(3)
    e.shell('am force-stop ' + e.APP)
    e.start()
    e.wait('2 tabs open')
    e.menu('Settings')
    e.wait('Search engine')
    e.shot('settings')
    e.tap('Theme')
    e.tap('Dark')
    e.menu('Settings')
    e.shot('settings-dark')
    assert e.alive()


if __name__ == '__main__':
    try:
        main(sys.argv[1])
    finally:
        found = e.crashes()
        for crash in found:
            print('CRASH:\n' + crash)
    sys.exit(1 if found else 0)
