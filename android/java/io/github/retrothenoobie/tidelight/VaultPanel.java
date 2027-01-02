package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PersistableBundle;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import org.json.JSONArray;
import org.json.JSONException;

/** The pages of the vault, and what it does in websites. Never made for private tabs. */
final class VaultPanel {
    private static final String[] KINDS = {"login", "card", "address", "text"};
    private static final String[] NAMES = {"Passwords", "Cards", "Addresses", "Texts"};
    private static final int[] ICONS = {R.drawable.ic_key, R.drawable.ic_lock, R.drawable.ic_person, R.drawable.ic_words};
    /** The fields in the order of core/src/vault.rs, their names in its answers, and what they are called. */
    private static final String[][] FIELDS = {{"Site address", "User name", "Password", "Note"}, {"Name on the card", "Card number", "Month it ends", "Year it ends", "Note"},
        {"Full name", "Company", "Street and number", "Postcode", "City", "Region", "Country", "Phone", "Email"}, {"Text"}};
    private static final long LOOK = 1500;

    private final BrowserActivity browser;
    private final Panels panels;
    private final Ui ui;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable look = this::look;
    private Runnable unlocked;
    private Runnable refused;
    /** What was typed into the page that is open: address, name, password. Forgotten as soon as it is answered. */
    private String[] typed;
    private String[] filled;
    private long typedOn;
    String found = "";

    VaultPanel(BrowserActivity browser, Panels panels) {
        this.browser = browser;
        this.panels = panels;
        this.ui = browser.ui;
    }

    // Opening

    /** Does something with the open vault, after asking for the screen lock if it is closed. */
    void with(Runnable then) {
        if (!Vault.hasScreenLock()) {
            new AlertDialog.Builder(browser).setTitle(t("A screen lock is needed"))
                    .setMessage(t("The vault is opened with the screen lock of your phone. Set a PIN, pattern or password in the settings of Android first."))
                    .setPositiveButton(t("OK"), null).show();
            return;
        }
        switch (Vault.open()) {
            case YES:
                then.run();
                break;
            case ASK:
                ask(then);
                break;
            case LOST:
                lost(t("The key of your vault is gone. Android deletes it when the screen lock is turned off. Nobody can open this vault any more, also not you."));
                break;
            default:
                lost(t("The file of the vault can't be read."));
        }
    }

    private void lost(String why) {
        new AlertDialog.Builder(browser).setTitle(t("The vault does not open")).setMessage(why)
                .setPositiveButton(t("Close"), null).setNegativeButton(t("Delete the vault"), (d, which) -> askDelete()).show();
    }

    @SuppressWarnings("deprecation")
    private void ask(Runnable then) {
        KeyguardManager guard = (KeyguardManager) browser.getSystemService(Context.KEYGUARD_SERVICE);
        // The newer way needs a library of its own or Android 11; this one works everywhere, with fingerprints too.
        Intent intent = guard.createConfirmDeviceCredentialIntent("Tidelight", t("Open your vault"));
        if (intent == null) return;
        unlocked = then;
        browser.startActivityForResult(intent, BrowserActivity.UNLOCK);
    }

    void answered(boolean yes) {
        Runnable then = unlocked;
        unlocked = null;
        if (!yes || then == null) return;
        switch (Vault.open()) {
            case YES:
                then.run();
                break;
            case ASK:
                // Not again by itself, or it could go on for ever.
                browser.say(t("The vault is still closed"));
                break;
            case LOST:
                lost(t("The key of your vault is gone. Android deletes it when the screen lock is turned off. Nobody can open this vault any more, also not you."));
                break;
            default:
                lost(t("The file of the vault can't be read."));
        }
    }

    private boolean save() {
        try {
            Vault.save();
            Vault.used();
            return true;
        } catch (IOException e) {
            browser.say(t("The vault could not be saved"));
            return false;
        }
    }

    /** Pages of the vault are in no screenshot and in no list of recent apps. */
    private void show(View page, boolean again) {
        browser.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        page.setTag(R.id.vault, true);
        if (again) browser.replace(page);
        else browser.open(page);
    }

    // Pages

    void openHome() {
        if (!Vault.exists() && Vault.hasScreenLock()) {
            new AlertDialog.Builder(browser).setTitle(t("Make a vault?"))
                    .setMessage(t("It keeps passwords, cards, addresses and texts on this phone only, encrypted, behind your screen lock.\n\n"
                            + "There is no copy anywhere. If you turn the screen lock off, delete Tidelight or lose the phone, everything in it is lost. Export your passwords if you need a copy."))
                    .setPositiveButton(t("Make it"), (d, which) -> with(() -> show(home(), false))).setNegativeButton(t("Cancel"), null).show();
            return;
        }
        with(() -> show(home(), false));
    }

    private View home() {
        LinearLayout page = panels.page(t("Vault"));
        LinearLayout list = ui.column();
        for (int i = 0; i < KINDS.length; i++) {
            int kind = i;
            int count = Core.vaultList(KINDS[i], "").size();
            list.addView(ui.row(ICONS[i], t(NAMES[i]), count == 0 ? t("None yet") : "" + count, () -> with(() -> show(entries(kind), false))));
        }
        list.addView(ui.section(t("Options")));
        panels.options.setting(list, t("Offer to save passwords"), t("When you signed in on a website"), "vault_offer", true, () -> {});
        list.addView(ui.row(R.drawable.ic_download, t("Import passwords"), t("From a CSV file of another browser"), this::importFile));
        list.addView(ui.row(R.drawable.ic_share, t("Export passwords"), t("As a CSV file that anyone can read"), this::askExport));
        list.addView(ui.row(R.drawable.ic_lock, t("Close the vault now"), null, Vault::close));
        list.addView(ui.row(R.drawable.ic_close, t("Delete the vault"), null, this::askDelete));
        list.addView(panels.note(t("It closes by itself 5 minutes after you used it, and 1 minute after you left Tidelight. "
                + "Security codes of cards are never kept.")));
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    private View entries(int kind) {
        LinearLayout page = panels.page(t(NAMES[kind]));
        EditText search = ui.field(t("Search"));
        LinearLayout list = ui.column();
        Runnable fill = () -> {
            list.removeAllViews();
            if (!Vault.isOpen()) return;
            for (Core.Secret each : Core.vaultList(KINDS[kind], search.getText().toString())) {
                list.addView(ui.row(ICONS[kind], each.title, each.note, () -> with(() -> show(entry(kind, each.id), false))));
            }
            list.addView(ui.row(R.drawable.ic_plus, t("Add"), null, () -> with(() -> show(edit(kind, 0, null), false))));
        };
        search.addTextChangedListener(Panels.changed(fill));
        LinearLayout.LayoutParams place = Ui.wide(ui.dp(46));
        place.setMargins(ui.dp(14), 0, ui.dp(14), ui.dp(8));
        page.addView(search, place);
        fill.run();
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    private static boolean isSecret(int kind, int field) {
        return kind == 0 && field == 2 || kind == 1 && field == 1;
    }

    private View entry(int kind, long id) {
        String[] all = Core.vaultGet(id);
        LinearLayout page = panels.page(all.length < 2 ? "" : all[1]);
        LinearLayout list = ui.column();
        for (int i = 0; i + 2 < all.length; i++) {
            String value = all[i + 2];
            if (value.isEmpty()) continue;
            boolean secret = isSecret(kind, i);
            String name = t(FIELDS[kind][i]);
            LinearLayout row = ui.row(0, name, secret ? "••••••••" : value, () -> copy(name, value));
            row.setContentDescription(name + (secret ? "" : ": " + value));
            if (secret) {
                boolean[] open = {false};
                TextView button = ui.text(t("Show"), 14, ui.accent);
                button.setPadding(ui.dp(10), ui.dp(12), ui.dp(4), ui.dp(12));
                button.setOnClickListener(v -> {
                    open[0] = !open[0];
                    Ui.note(row, open[0] ? value : "••••••••");
                    row.setContentDescription(name + (open[0] ? ": " + value : ""));
                    button.setText(t(open[0] ? "Hide" : "Show"));
                    Vault.used();
                });
                row.addView(button);
            }
            list.addView(row);
        }
        list.addView(panels.note(t("Tap a line to copy it. A minute later it is taken out of the clipboard.")));
        list.addView(ui.row(R.drawable.ic_edit, t("Change"), null, () -> with(() -> show(edit(kind, id, Core.vaultGet(id)), false))));
        list.addView(ui.row(R.drawable.ic_close, t("Delete"), null, () -> new AlertDialog.Builder(browser).setMessage(t("Delete this from the vault?"))
                .setPositiveButton(t("Delete"), (d, which) -> with(() -> {
                    Core.vaultRemove(id);
                    save();
                    backTo(kind);
                })).setNegativeButton(t("Cancel"), null).show()));
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    /** From an entry to its list, which is drawn anew. */
    private void backTo(int kind) {
        browser.closePanels();
        show(home(), false);
        show(entries(kind), false);
    }

    private View edit(int kind, long id, String[] old) {
        LinearLayout page = panels.page(t(id == 0 ? "Add" : "Change"));
        LinearLayout list = ui.column();
        list.setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(10));
        EditText[] fields = new EditText[FIELDS[kind].length + 1];
        for (int i = 0; i < fields.length; i++) {
            boolean area = kind == 3 && i == 1;
            String name = t(i == 0 ? "Title, if you like" : FIELDS[kind][i - 1]);
            fields[i] = area ? ui.area(name) : ui.field(name);
            fields[i].setContentDescription(name);
            if (kind == 0 && i == 3) fields[i].setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            if (kind == 1 && i >= 2 && i <= 4) fields[i].setInputType(InputType.TYPE_CLASS_NUMBER);
            // Keyboards should not learn what is typed here.
            if (Build.VERSION.SDK_INT >= 26) {
                fields[i].setImeOptions(fields[i].getImeOptions() | android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
                fields[i].setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            }
            if (old != null && i + 1 < old.length) fields[i].setText(old[i + 1]);
            LinearLayout.LayoutParams place = Ui.wide(area ? ui.dp(180) : ui.dp(46));
            place.bottomMargin = ui.dp(8);
            list.addView(fields[i], place);
        }
        if (kind == 0) list.addView(ui.row(R.drawable.ic_bolt, t("Make a strong password"), null, () -> fields[3].setText(strong())));
        if (kind == 1) list.addView(panels.note(t("The security code on the card is not kept: type it yourself when you pay.")));
        page.addView(ui.scroll(list), Panels.fill());
        LinearLayout bottom = ui.column();
        bottom.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(12));
        bottom.addView(ui.action(t("Save"), () -> with(() -> {
            String[] values = new String[fields.length];
            for (int i = 0; i < values.length; i++) values[i] = fields[i].getText().toString();
            if (kind == 0 && !values[1].contains("://")) values[1] = "https://" + values[1];
            String wrong = Core.vaultSet(id, KINDS[kind], values);
            if (wrong.startsWith("!")) {
                browser.say(why(wrong));
            } else if (save()) {
                backTo(kind);
            }
        })), Ui.wide(ui.dp(48)));
        page.addView(bottom);
        return page;
    }

    private static String why(String wrong) {
        switch (wrong) {
            case "!origin": return t("Passwords are only kept for sites that start with https://");
            case "!password": return t("The password is missing");
            case "!number": return t("This is not the number of a card");
            case "!month": return t("The month is a number from 1 to 12");
            case "!year": return t("The year is not right");
            default: return t("This could not be saved");
        }
    }

    /** 20 signs, without those that look alike. */
    private static String strong() {
        String signs = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789-_!+=.";
        SecureRandom chance = new SecureRandom();
        while (true) {
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < 20; i++) text.append(signs.charAt(chance.nextInt(signs.length())));
            String made = text.toString();
            if (made.matches(".*[a-z].*") && made.matches(".*[A-Z].*") && made.matches(".*[0-9].*") && made.matches(".*[-_!+=.].*")) return made;
        }
    }

    private void copy(String name, String value) {
        Vault.used();
        ClipboardManager board = (ClipboardManager) browser.getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData data = ClipData.newPlainText("", value);
        if (Build.VERSION.SDK_INT >= 24) {
            // Android 13 and newer then don't show it in their small window.
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean(Build.VERSION.SDK_INT >= 33 ? ClipDescription.EXTRA_IS_SENSITIVE : "android.content.extra.IS_SENSITIVE", true);
            data.getDescription().setExtras(extras);
        }
        board.setPrimaryClip(data);
        browser.say(name + ": " + t("copied"));
        handler.postDelayed(() -> {
            // Another text that came since stays. In the background Android does not let us look, so it is cleared then.
            ClipData now = board.getPrimaryClip();
            if (now != null && now.getItemCount() > 0 && !value.contentEquals(String.valueOf(now.getItemAt(0).getText()))) return;
            if (Build.VERSION.SDK_INT >= 28) board.clearPrimaryClip();
            else board.setPrimaryClip(ClipData.newPlainText("", ""));
        }, 60_000);
    }

    private void askDelete() {
        new AlertDialog.Builder(browser).setTitle(t("Delete the vault?")).setMessage(t("All passwords, cards, addresses and texts in it are lost for ever."))
                .setPositiveButton(t("Delete everything in it"), (d, which) -> {
                    Vault.delete();
                    browser.refresh();
                    browser.say(t("The vault is deleted"));
                }).setNegativeButton(t("Cancel"), null).show();
    }

    // Files

    private void askExport() {
        new AlertDialog.Builder(browser).setTitle(t("Export passwords?"))
                .setMessage(t("The file is NOT encrypted. Every app and person that gets it can read all your passwords. Delete it as soon as you don't need it."))
                .setPositiveButton(t("Export"), (d, which) -> browser.downloads.allowStorage(() -> {
                    // Asked again on purpose, also when the vault is open.
                    Vault.close();
                    with(this::export);
                })).setNegativeButton(t("Cancel"), null).show();
    }

    private void export() {
        byte[] text = Core.vaultCsv().getBytes(StandardCharsets.UTF_8);
        try {
            String place = Files.make("tidelight-passwords.csv");
            try (FileOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(Files.write(place))) {
                out.write(text);
            }
            Files.finish(place);
            browser.say(t("Exported to your Downloads folder"));
        } catch (IOException | RuntimeException e) {
            browser.say(t("The file could not be written"));
        } finally {
            java.util.Arrays.fill(text, (byte) 0);
        }
    }

    private void importFile() {
        browser.pick("*/*", uri -> with(() -> {
            String text = read(uri);
            String[] said = text == null ? new String[0] : Core.vaultImport(text);
            if (said.length < 3) {
                browser.say(t("This is not a file with passwords"));
                return;
            }
            if (!save()) return;
            if (browser.hasPanel()) show(home(), true);
            else show(home(), false);
            new AlertDialog.Builder(browser).setTitle(t("Passwords imported"))
                    .setMessage(t("New:") + " " + said[0] + "\n" + t("Already there:") + " " + said[1] + "\n" + t("Left out, as they are not for an https site:") + " " + said[2]
                            + "\n\n" + t("The file is not encrypted. Delete it now if you don't need it."))
                    .setPositiveButton(t("OK"), null).show();
        }));
    }

    private String read(Uri uri) {
        try (InputStream in = browser.getContentResolver().openInputStream(uri)) {
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] part = new byte[65536];
            for (int n = in.read(part); n > 0; n = in.read(part)) {
                all.write(part, 0, n);
                if (all.size() > 10_000_000) return null;
            }
            return all.toString("UTF-8");
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    // Websites

    /** For the page that is open: what the vault can do there. */
    void openFor(Tab tab) {
        if (!Vault.exists()) {
            openHome();
            return;
        }
        with(() -> show(forPage(tab), false));
    }

    private View forPage(Tab tab) {
        String url = tab.url;
        LinearLayout page = panels.page(t("Fill in"));
        LinearLayout list = ui.column();
        if (Core.vaultOrigin(url).isEmpty()) {
            list.addView(panels.note(t("This page is not encrypted, so nothing is filled in here.")));
        } else {
            list.addView(panels.note(Core.vaultOrigin(url)));
            int count = 0;
            for (Core.Secret each : Core.vaultLogins(url)) {
                list.addView(ui.row(R.drawable.ic_key, each.note.isEmpty() ? each.title : each.note, t("Password of this site"), () -> fill(tab, url, each.id)));
                count++;
            }
            if (count == 0) list.addView(panels.note(t("No password is kept for exactly this site.")));
            for (int kind = 1; kind <= 2; kind++) {
                for (Core.Secret each : Core.vaultList(KINDS[kind], "")) {
                    list.addView(ui.row(ICONS[kind], each.title, t(kind == 1 ? "Card, without its security code" : "Address"), () -> fill(tab, url, each.id)));
                }
            }
        }
        list.addView(ui.section(t("Vault")));
        list.addView(ui.row(R.drawable.ic_key, t("Open the vault"), null, () -> with(() -> show(home(), false))));
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    private void fill(Tab tab, String url, long id) {
        with(() -> {
            WebView web = tab.web;
            // The address that the browser engine itself has, not the one that is shown.
            if (web == null || !browser.isCurrent(tab) || !Core.vaultOrigin(url).equals(Core.vaultOrigin(web.getUrl()))) {
                browser.say(t("The page has changed. Nothing was filled in."));
                return;
            }
            String script = Core.vaultFill(id, web.getUrl());
            if (script.isEmpty()) return;
            Vault.used();
            browser.closePanels();
            String[] entry = Core.vaultGet(id);
            filled = entry.length == 6 ? new String[] {Core.vaultOrigin(url), entry[3], entry[4]} : null;
            web.evaluateJavascript(script, answer -> {
                if ("\"done\"".equals(answer)) return;
                browser.say("\"leak\"".equals(answer) ? t("Not filled in: this form would send it without encryption")
                        : "\"origin\"".equals(answer) ? t("The page has changed. Nothing was filled in.") : t("There is no field for it on this page"));
            });
        });
    }

    /** Looks from time to time whether the page has fields for the vault, and remembers a sign-in to offer saving it. */
    void watch() {
        handler.removeCallbacks(look);
        if (Vault.exists()) handler.postDelayed(look, LOOK);
    }

    void rest() {
        handler.removeCallbacks(look);
    }

    private void look() {
        Tab tab = browser.current();
        if (!Vault.exists()) return;
        handler.postDelayed(look, LOOK);
        WebView web = tab == null ? null : tab.web;
        String url = web == null ? "" : String.valueOf(web.getUrl());
        String script = tab == null || tab.failure != null || tab.loading ? "" : Core.vaultScript("look", url);
        if (script.isEmpty()) {
            if (tab != null && !tab.loading) offer("");
            shown("");
            return;
        }
        web.evaluateJavascript(script, answer -> {
            if (!browser.isCurrent(tab)) return;
            String said = answer == null ? "" : answer.replace("\"", "");
            shown(said.equals("none") || said.equals("origin") || said.equals("http") || said.equals("null") ? "" : said);
            if (!found.contains("login")) {
                offer(url);
                return;
            }
            if (Core.get("vault_offer", "1").equals("0") || Core.siteValue(url, "nosave").equals("1")) return;
            web.evaluateJavascript(Core.vaultScript("read", url), text -> {
                try {
                    String inner = new JSONArray("[" + text + "]").optString(0);
                    // An emptied form means a wrong password more often than a right one, so what was typed is kept only for a moment.
                    if (inner.isEmpty() || !inner.startsWith("[")) return;
                    JSONArray both = new JSONArray(inner);
                    typed = new String[] {Core.vaultOrigin(url), both.getString(0), both.getString(1)};
                    typedOn = android.os.SystemClock.elapsedRealtime();
                } catch (JSONException ignored) {
                    // Nothing that could be saved.
                }
            });
        });
    }

    private void shown(String now) {
        if (now.equals(found)) return;
        found = now;
        browser.showKey(!now.isEmpty());
    }

    /** The page with the password is gone, so the person probably signed in. */
    private void offer(String url) {
        String[] login = typed;
        typed = null;
        if (login == null || browser.hasPanel()) return;
        if (android.os.SystemClock.elapsedRealtime() - typedOn > 30_000 || login[2].isEmpty()) return;
        // Filled in from here a moment ago.
        if (java.util.Arrays.equals(login, filled)) return;
        if (Vault.isOpen() && Core.vaultCompare(login[0], login[1], login[2])[0].isEmpty()) return;
        new AlertDialog.Builder(browser).setTitle(t("Save this password?"))
                .setMessage(login[0].replace("https://", "") + (login[1].isEmpty() ? "" : "\n" + login[1]))
                .setPositiveButton(t("Save"), (d, which) -> with(() -> keep(login)))
                .setNegativeButton(t("Not now"), null)
                .setNeutralButton(t("Never here"), (d, which) -> {
                    Core.setSiteValue(login[0], "nosave", "1");
                    App.saveSoon();
                }).show();
    }

    private void keep(String[] login) {
        String[] known = Core.vaultCompare(login[0], login[1], login[2]);
        if (known[0].isEmpty()) {
            browser.say(t("This password was already saved"));
            return;
        }
        long id = Long.parseLong(known[1]);
        String[] old = id == 0 ? null : Core.vaultGet(id);
        String said = Core.vaultSet(id, "login", new String[] {old == null ? "" : old[1], login[0], login[1], login[2], old == null ? "" : old[5]});
        if (!said.startsWith("!") && save()) browser.say(t(id == 0 ? "Password saved" : "New password saved"));
    }
}
