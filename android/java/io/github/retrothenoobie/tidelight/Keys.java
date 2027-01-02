package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.app.AlertDialog;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;

/** Shortcuts of a real keyboard, and the page to change them. */
final class Keys {
    /** Identifier, name, and the keys at first. */
    private static final String[] ALL = {
        "new", "New tab", "Ctrl+T", "close", "Close tab", "Ctrl+W", "reopen", "Open the closed tab again", "Ctrl+Shift+T",
        "next", "Next tab", "Ctrl+Tab", "last", "Tab before", "Ctrl+Shift+Tab", "address", "Address bar", "Ctrl+L", "reload", "Reload", "Ctrl+R",
        "find", "Find in page", "Ctrl+F", "mark", "Bookmark", "Ctrl+D", "history", "History", "Ctrl+H", "downloads", "Downloads", "Ctrl+J",
        "back", "Back", "Alt+Left", "forward", "Forward", "Alt+Right", "private", "New private tab", "Ctrl+Shift+N", "print", "Print", "Ctrl+P",
        "tabs", "All tabs", "Ctrl+Shift+A"};

    private final BrowserActivity browser;

    Keys(BrowserActivity browser) {
        this.browser = browser;
    }

    private static String name(KeyEvent event) {
        int code = event.getKeyCode();
        if (KeyEvent.isModifierKey(code)) return "";
        String key;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: key = "Left"; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: key = "Right"; break;
            case KeyEvent.KEYCODE_DPAD_UP: key = "Up"; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: key = "Down"; break;
            case KeyEvent.KEYCODE_TAB: key = "Tab"; break;
            default:
                if (code >= KeyEvent.KEYCODE_F1 && code <= KeyEvent.KEYCODE_F12) {
                    key = "F" + (code - KeyEvent.KEYCODE_F1 + 1);
                } else {
                    int sign = event.getUnicodeChar(0);
                    if (sign <= 32) return "";
                    key = new String(Character.toChars(Character.toUpperCase(sign)));
                }
        }
        boolean alone = key.length() > 1 && key.startsWith("F");
        // Without Ctrl or Alt it would be typing.
        if (!alone && !event.isCtrlPressed() && !event.isAltPressed()) return "";
        return (event.isCtrlPressed() ? "Ctrl+" : "") + (event.isAltPressed() ? "Alt+" : "") + (event.isShiftPressed() ? "Shift+" : "") + key;
    }

    private static String keys(int i) {
        return Core.get("key_" + ALL[i], ALL[i + 2]);
    }

    /** Whether it was a shortcut. */
    boolean pressed(KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        String now = name(event);
        if (now.isEmpty()) return false;
        for (int i = 0; i < ALL.length; i += 3) {
            if (!now.equals(keys(i))) continue;
            if (event.getRepeatCount() == 0) browser.act(ALL[i]);
            return true;
        }
        return false;
    }

    View view(Panels panels) {
        Ui ui = browser.ui;
        LinearLayout page = panels.page(t("Keyboard shortcuts"));
        LinearLayout list = ui.column();
        list.addView(panels.note(t("For a keyboard that is connected to your phone. Tap one to change it.")));
        for (int i = 0; i < ALL.length; i += 3) {
            int at = i;
            String now = keys(i);
            list.addView(ui.row(0, t(ALL[i + 1]), now.equals("none") ? t("Off") : now, () -> change(panels, at)));
        }
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    private void change(Panels panels, int at) {
        AlertDialog dialog = new AlertDialog.Builder(browser).setTitle(t(ALL[at + 1])).setMessage(t("Press the new keys now, with Ctrl or Alt."))
                .setPositiveButton(t("As at first"), (d, which) -> set(panels, at, ALL[at + 2]))
                .setNeutralButton(t("Off"), (d, which) -> set(panels, at, "none")).setNegativeButton(t("Cancel"), null).create();
        dialog.setOnKeyListener((d, code, event) -> {
            String now = event.getAction() == KeyEvent.ACTION_DOWN ? name(event) : "";
            if (now.isEmpty()) return false;
            d.dismiss();
            set(panels, at, now);
            return true;
        });
        dialog.show();
    }

    private void set(Panels panels, int at, String keys) {
        // The same keys can't do two things: the other one loses them.
        for (int i = 0; i < ALL.length; i += 3) {
            if (i != at && !keys.equals("none") && keys(i).equals(keys)) Core.set("key_" + ALL[i], "none");
        }
        Core.set("key_" + ALL[at], keys);
        App.saveSoon();
        browser.replace(view(panels));
    }
}
