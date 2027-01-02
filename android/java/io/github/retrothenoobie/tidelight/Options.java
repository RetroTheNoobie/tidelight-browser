package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;
import android.text.format.DateUtils;
import android.view.View;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.util.List;
import java.util.function.Supplier;

/** The settings, and the pages under them. */
final class Options {
    private final BrowserActivity browser;
    private final Panels panels;
    private final Ui ui;

    Options(BrowserActivity browser, Panels panels) {
        this.browser = browser;
        this.panels = panels;
        this.ui = browser.ui;
    }

    /** A switch for one of the settings. */
    void setting(LinearLayout list, String title, String note, String key, boolean otherwise, Runnable then) {
        list.addView(ui.toggle(0, title, note, Core.get(key, otherwise ? "1" : "0").equals("1"), on -> {
            Core.set(key, on ? "1" : "0");
            App.saveSoon();
            then.run();
        }));
    }

    View settings() {
        LinearLayout page = panels.page("Settings");
        LinearLayout list = ui.column();
        list.addView(ui.section("Browsing"));
        choice(list, R.drawable.ic_find, "Search engine", "engine", "duckduckgo", Core.engines(), () -> {}, this::settings);
        list.addView(ui.row(0, "Your own search engines", "With a keyword in the address bar", () -> browser.open(engines())));
        setting(list, "Complete addresses while typing", "From your bookmarks and history, on this phone only", "complete", true, () -> {});
        choice(list, R.drawable.ic_info, "Page text size", "zoom", "100",
                new String[] {"85", "Small", "100", "Normal", "115", "Large", "130", "Larger", "150", "Largest"}, browser::applySettings, this::settings);
        choice(list, R.drawable.ic_moon, "Theme", "theme", "system",
                new String[] {"system", "Same as phone", "light", "Light", "dark", "Dark"}, () -> {
                    browser.closePanels();
                    browser.recreate();
                }, this::settings);
        list.addView(ui.row(R.drawable.ic_palette, t("Looks"), t("Colors, start page and bar"), () -> browser.open(panels.looks.view())));
        list.addView(ui.row(R.drawable.ic_globe, "Make Tidelight your main browser", "Links from other apps open here", this::openDefaultApps));

        list.addView(ui.row(R.drawable.ic_moon, "Tabs and energy", Energy.saves() ? "Saving energy now" : null, () -> browser.open(energy())));

        choice(list, R.drawable.ic_download, "Connections for each download", "connections", "4", new String[] {"1", "1", "2", "2", "4", "4", "8", "8"},
                () -> {}, this::settings);

        list.addView(ui.section("Privacy and safety"));
        int size = 0;
        for (Core.BlockList each : Core.lists()) if (each.used) size++;
        boolean blocks = !Core.get("block", "1").equals("0");
        list.addView(ui.row(R.drawable.ic_shield, "Ad and tracker blocking",
                !blocks ? "Off" : size == 0 ? "On, with the built-in list only" : "On, with the built-in list and " + size + " public ones",
                () -> browser.open(blocking())));
        String level = Core.privacyLevel();
        list.addView(ui.row(R.drawable.ic_lock, "Privacy", level.equals("strict") ? "Strict" : level.equals("custom") ? "Your own choice" : "Standard",
                () -> browser.open(privacy())));
        if (Build.VERSION.SDK_INT >= 26) {
            list.addView(ui.toggle(R.drawable.ic_unlocked, "Warn about dangerous sites", "Uses Google Safe Browsing, part of your phone's WebView",
                    !Core.get("safe", "1").equals("0"), on -> {
                        Core.set("safe", on ? "1" : "0");
                        App.saveSoon();
                        browser.applySettings();
                    }));
        }
        list.addView(ui.row(R.drawable.ic_key, t("Vault"), t(Vault.exists() ? "Passwords, cards, addresses and texts" : "Off"), panels.vault::openHome));
        list.addView(ui.row(R.drawable.ic_clock, "Clear history", null, () -> panels.clearHistory(() -> {})));
        list.addView(ui.row(R.drawable.ic_close, "Delete cookies and site data", "Signs you out of websites", this::deleteSiteData));
        list.addView(ui.row(R.drawable.ic_layers, "Time Machine", TimeMachine.isOn() ? "On" : "Off", () -> browser.open(panels.machine.home())));

        panels.data.rows(list);

        list.addView(ui.section("Tidelight"));
        list.addView(ui.row(0, t("Keyboard shortcuts"), null, () -> browser.open(browser.keys.view(panels))));
        list.addView(ui.row(R.drawable.ic_reload, t("Look for a new version"), t("Asks GitHub, only when you tap this"), panels.extras::checkUpdate));
        list.addView(ui.row(R.drawable.ic_info, "About & licenses", "Version " + panels.version(), () -> browser.open(panels.about())));
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    /** `values` holds identifier and name of each choice, one after the other. */
    void choice(LinearLayout list, int icon, String title, String key, String otherwise, String[] values, Runnable then, Supplier<View> again) {
        String now = Core.get(key, otherwise);
        String[] names = new String[values.length / 2];
        int chosen = 0;
        for (int i = 0; i < names.length; i++) {
            names[i] = values[2 * i + 1];
            if (values[2 * i].equals(now)) chosen = i;
        }
        int marked = chosen;
        list.addView(ui.row(icon, title, names[marked], () -> new AlertDialog.Builder(browser)
                .setTitle(title)
                .setSingleChoiceItems(names, marked, (dialog, which) -> {
                    dialog.dismiss();
                    Core.set(key, values[2 * which]);
                    App.saveSoon();
                    browser.replace(again.get());
                    then.run();
                })
                .setNegativeButton("Cancel", null)
                .show()));
    }

    private void allowedSites(String[] sites) {
        new AlertDialog.Builder(browser)
                .setTitle("Tap a site to block its ads again")
                .setItems(sites, (d, which) -> {
                    Core.setSiteAllowed("https://" + sites[which] + "/", false);
                    App.saveSoon();
                    browser.applyScripts();
                    browser.replace(blocking());
                })
                .setNegativeButton("Close", null)
                .show();
    }

    void openDefaultApps() {
        try {
            browser.startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
        } catch (ActivityNotFoundException e) {
            browser.say("Look for default apps in the settings of your phone");
        }
    }

    private void deleteSiteData() {
        new AlertDialog.Builder(browser)
                .setTitle("Delete cookies and site data?")
                .setMessage(t(Core.jar().isEmpty() ? "You will be signed out of websites." : "You will be signed out of websites in this workspace."))
                .setPositiveButton("Delete", (d, which) -> {
                    Engine.empty(Core.jar());
                    WebView any = new WebView(browser);
                    any.clearCache(true);
                    any.destroy();
                    browser.say("Deleted");
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private View energy() {
        LinearLayout page = panels.page("Tabs and energy");
        LinearLayout list = ui.column();
        choice(list, R.drawable.ic_moon, "Let tabs sleep", "sleep", "30", new String[] {"5", "After 5 minutes", "10", "After 10 minutes",
            "15", "After 15 minutes", "30", "After 30 minutes", "60", "After an hour", "0", "Not by time"}, () -> {}, this::energy);
        choice(list, R.drawable.ic_layers, "Most pages awake at once", "awake", "3", new String[] {"1", "1, the lightest", "2", "2", "3", "3", "5", "5",
            "10", "10, for phones with much memory"}, () -> {}, this::energy);
        list.addView(panels.note("A sleeping tab loads again when you open it. Tabs with typed text stay awake."));
        choice(list, R.drawable.ic_bolt, "Save energy", "energy", "phone", new String[] {"phone", "When the phone saves energy", "always", "Always",
            "never", "Never"}, () -> {}, this::energy);
        list.addView(panels.note("Then only one page stays awake, tabs sleep after 5 minutes, and nothing is loaded ahead."));
        setting(list, "Load links ahead when you touch them", "Pages of the same site open a little faster and use more data", "preload", false, browser::applyScripts);
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    // Search engines

    private View engines() {
        LinearLayout page = panels.page("Search engines");
        LinearLayout list = ui.column();
        String[] own = Core.ownEngines();
        for (int i = 0; i + 2 < own.length; i += 3) {
            String word = own[i];
            String name = own[i + 1];
            String url = own[i + 2];
            LinearLayout row = ui.row(R.drawable.ic_find, name, word + " · " + url, () -> editEngine(word, name, url));
            row.addView(ui.button(R.drawable.ic_close, "Remove " + name, () -> {
                Core.removeEngine(word);
                App.saveSoon();
                browser.replace(engines());
            }), ui.dp(48), ui.dp(48));
            list.addView(row);
        }
        list.addView(ui.row(R.drawable.ic_plus, "Add a search engine", null, () -> editEngine("", "", "")));
        list.addView(panels.note("Type the keyword, a space and your words into the address bar. "
                + "For the built-in ones put @ before the name, such as “@bing high tide”."));
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    private void editEngine(String oldWord, String oldName, String oldUrl) {
        EditText name = ui.field("Name");
        EditText word = ui.field("Keyword");
        EditText url = ui.field("Address with %s for the words");
        name.setText(oldName);
        word.setText(oldWord);
        url.setText(oldUrl);
        panels.form("Search engine", new EditText[] {name, word, url}, () -> {
            String wrong = Core.setEngine(word.getText().toString(), name.getText().toString(), url.getText().toString());
            if (!wrong.isEmpty()) {
                browser.say(wrong.equals("word") ? "The keyword is one word without . : / or @"
                        : wrong.equals("name") ? "Give it a name" : "The address starts with https:// and has %s after the site");
                return false;
            }
            if (!oldWord.isEmpty() && !oldWord.equalsIgnoreCase(word.getText().toString().trim())) Core.removeEngine(oldWord);
            App.saveSoon();
            browser.replace(engines());
            return true;
        });
    }

    // Privacy

    private void protection(LinearLayout list, String title, String note, String name, boolean otherwise) {
        setting(list, title, note, "p_" + name, otherwise, () -> {
            browser.applyScripts();
            browser.replace(privacy());
        });
    }

    View privacy() {
        LinearLayout page = panels.page("Privacy");
        LinearLayout list = ui.column();
        String level = Core.privacyLevel();
        String[] levels = {"standard", "Standard", "strict", "Strict: some sites may not work"};
        for (int i = 0; i < levels.length; i += 2) {
            String each = levels[i];
            list.addView(ui.row(level.equals(each) ? R.drawable.ic_check : R.drawable.ic_blank, levels[i + 1], null, () -> {
                Core.setPrivacyLevel(each);
                App.saveSoon();
                browser.applyScripts();
                browser.replace(privacy());
            }));
        }
        if (level.equals("custom")) list.addView(ui.row(R.drawable.ic_check, "Your own choice", "What you turned on below", null));
        list.addView(ui.section("Connections and links"));
        protection(list, "Always ask before opening a site without encryption", "Tries https first", "https", false);
        protection(list, "Clean links", "Takes out the parts that only follow you from site to site", "params", true);
        protection(list, "Ask sites not to sell or share your data", "Global Privacy Control", "gpc", true);
        protection(list, "Ask sites not to track you", "Do Not Track, an older sign that few sites follow", "dnt", false);
        protection(list, "Don't tell other sites where you come from", null, "referrer", false);
        list.addView(ui.section("What pages can find out"));
        if (!Engine.hasStartScripts()) list.addView(panels.note("Your Android System WebView is too old for these to always work. Update it in the Play Store."));
        protection(list, "Make your phone harder to recognize", "Blurs what canvas, sound, graphics and hardware tell about it", "fp", false);
        protection(list, "Hide your internet address in calls", "Calls then need the relay of the service, and fail where it has none", "webrtc", false);
        protection(list, "Block 3D graphics (WebGL)", "Maps and games need it", "webgl", false);
        protection(list, "Block WebGPU", null, "webgpu", false);
        protection(list, "Block motion sensors and devices", null, "sensors", false);
        protection(list, "Block hidden reports when you leave or tap", null, "beacons", false);
        protection(list, "Block reading the clipboard and your place", null, "clipboard", false);
        String off = Core.get("p_off", "");
        if (!off.isEmpty()) list.addView(ui.row(0, "Sites without these protections", off.replace(" ", ", "), () -> {
            String[] sites = off.split(" ");
            new AlertDialog.Builder(browser).setTitle("Tap a site to protect it again").setItems(sites, (d, which) -> {
                Core.setPrivacyOff("https://" + sites[which] + "/", false);
                App.saveSoon();
                browser.applyScripts();
                browser.replace(privacy());
            }).setNegativeButton("Close", null).show();
        }));
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    /** What holds for one site only. */
    View site(Tab tab) {
        String url = tab.url;
        LinearLayout page = panels.page(Core.describe(url)[1]);
        LinearLayout list = ui.column();
        list.addView(ui.toggle(R.drawable.ic_lock, "Privacy protections", "Turn off if the site doesn't work", !Core.privacyOff(url), on -> {
            Core.setPrivacyOff(url, !on);
            siteChanged();
        }));
        String[] sizes = {"", "As everywhere", "70", "Tiny", "85", "Small", "100", "Normal", "115", "Large", "130", "Larger", "150", "Largest", "200", "Double"};
        siteChoice(list, R.drawable.ic_info, "Text size", url, "zoom", sizes, tab, browser::applySettings);
        if (Build.VERSION.SDK_INT >= 29) {
            siteChoice(list, R.drawable.ic_moon, t("Dark colors"), url, "dark", new String[] {"", t("As everywhere"), "1", t("Always, while Tidelight is dark"), "0", t("Never")},
                    tab, browser::applySettings);
        }
        list.addView(ui.row(R.drawable.ic_home, t("Add to home screen"), null, () -> panels.extras.toHome(tab)));
        list.addView(ui.row(R.drawable.ic_print, t("Print"), t("Or save as PDF"), () -> panels.extras.print(tab)));
        list.addView(ui.row(R.drawable.ic_palette, t("Your styles (CSS)"), Core.siteValue(url, "css").isEmpty() ? null : t("In use"), () -> browser.open(code(tab, "css"))));
        list.addView(ui.row(R.drawable.ic_code, t("Your script (JavaScript)"), Core.siteValue(url, "js").isEmpty() ? null : t("In use"), () -> browser.open(code(tab, "js"))));
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    private View code(Tab tab, String kind) {
        String url = tab.url;
        boolean css = kind.equals("css");
        LinearLayout page = panels.page(t(css ? "Your styles" : "Your script"));
        page.addView(panels.note(t("For") + " " + Core.describe(url)[1] + ". " + t(css ? "They change how the site looks for you." :
                "It can do everything that you can do on this site, so only use what you wrote or understand. Not in private tabs.")));
        EditText text = ui.area(css ? "p { font-size: 20px }" : "document.title = 'Hello'");
        text.setTypeface(android.graphics.Typeface.MONOSPACE);
        text.setText(Core.siteValue(url, kind));
        LinearLayout.LayoutParams place = Panels.fill();
        place.setMargins(ui.dp(14), 0, ui.dp(14), 0);
        page.addView(text, place);
        LinearLayout bottom = ui.column();
        bottom.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(12));
        bottom.addView(ui.action(t("Save"), () -> {
            if (text.length() > 64_000) {
                browser.say(t("This is too long"));
                return;
            }
            Core.setSiteValue(url, kind, text.getText().toString().trim());
            browser.closePanel();
            browser.replace(site(tab));
            siteChanged();
        }), Ui.wide(ui.dp(48)));
        page.addView(bottom);
        return page;
    }

    private void siteChoice(LinearLayout list, int icon, String title, String url, String key, String[] values, Tab tab, Runnable then) {
        String now = Core.siteValue(url, key);
        String[] names = new String[values.length / 2];
        int chosen = 0;
        for (int i = 0; i < names.length; i++) {
            names[i] = values[2 * i + 1];
            if (values[2 * i].equals(now)) chosen = i;
        }
        int marked = chosen;
        list.addView(ui.row(icon, title, names[marked], () -> new AlertDialog.Builder(browser).setTitle(title)
                .setSingleChoiceItems(names, marked, (dialog, which) -> {
                    dialog.dismiss();
                    Core.setSiteValue(url, key, values[2 * which]);
                    App.saveSoon();
                    browser.replace(site(tab));
                    then.run();
                }).setNegativeButton("Cancel", null).show()));
    }

    private void siteChanged() {
        App.saveSoon();
        browser.applyScripts();
        browser.reloadOrStop();
    }

    // Blocking

    static String why(String reason) {
        switch (reason) {
            case "connection":
                return "no connection to its server";
            case "server":
                return "its server answered with an error";
            case "content":
                return "what came is not a list";
            case "storage":
                return "there is no room to save it";
            default:
                return "";
        }
    }

    private void changeRules() {
        App.saveSoon();
        Lists.read();
        Lists.soon(300);
        browser.applyScripts();
    }

    View blocking() {
        LinearLayout page = panels.page("Blocking");
        LinearLayout list = ui.column();
        boolean on = !Core.get("block", "1").equals("0");
        list.addView(ui.toggle(R.drawable.ic_shield, "Block ads and trackers", null, on, to -> {
            Core.set("block", to ? "1" : "0");
            changeRules();
            browser.replace(blocking());
        }));
        if (on) {
            choice(list, R.drawable.ic_sliders, "Public lists", "lists", "medium",
                    new String[] {"none", "None, only the built-in list", "small", "Small: ad servers", "medium", "Medium: ads and trackers",
                        "large", "Large: also cookie notices and other annoyances"}, this::changeRules, this::blocking);
            setting(list, "Hide what is left of ads", "Empty spaces and ads that come from the site itself", "hide", true, () -> {});
            setting(list, "Take ads out of YouTube videos", Engine.hasStartScripts() ? null : "Your Android System WebView is too old for this to always work",
                    "videoads", true, browser::applyScripts);
            list.addView(ui.row(0, "My own rules", "For people who know the syntax of uBlock Origin", () -> browser.open(rules())));
            String[] allowed = Core.allowedSites();
            if (allowed.length > 0) {
                list.addView(ui.row(0, "Sites where ads are allowed", String.join(", ", allowed), () -> allowedSites(allowed)));
            }
            boolean any = false;
            for (Core.BlockList each : Core.lists()) {
                if (!each.used) continue;
                if (!any) list.addView(ui.section("Lists in use"));
                any = true;
                String state = each.fresh == 0 ? "Not here yet"
                        : "Checked " + DateUtils.getRelativeTimeSpanString(each.fresh * 1000, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS);
                if (!each.reason.isEmpty()) {
                    state = "Could not be fetched: " + why(each.reason) + ". "
                            + (each.here ? "The last version stays in use." : "It is asked for again in some minutes.");
                }
                list.addView(ui.row(0, each.name, state + "\nLicense: " + each.license, () -> panels.open(each.home)));
            }
            if (any) {
                if (Lists.busy) {
                    list.addView(panels.note("Fetching the lists…"));
                } else {
                    list.addView(ui.row(R.drawable.ic_reload, "Update the lists now", "They are checked once a week", () -> {
                        Core.refreshLists();
                        Lists.soon(0);
                    }));
                }
                list.addView(panels.note("The lists come from the servers of their authors, which see the internet address of your phone. Tap a list for its page."));
            }
        }
        page.addView(ui.scroll(list), Panels.fill());
        Lists.watcher = () -> {
            if (page.isShown()) browser.replace(blocking());
        };
        return page;
    }

    private View rules() {
        LinearLayout page = panels.page("My own rules");
        page.addView(panels.note("One on each line. ||ads.example^ blocks a server, example.com##.banner hides a part of a site, and @@ in front makes an exception."));
        EditText text = ui.area("Rules");
        text.setText(Core.rules());
        LinearLayout.LayoutParams place = Panels.fill();
        place.setMargins(ui.dp(14), 0, ui.dp(14), 0);
        page.addView(text, place);
        LinearLayout bottom = ui.column();
        bottom.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(12));
        bottom.addView(ui.action("Save", () -> {
            List<String> bad = Core.setRules(text.getText().toString());
            if (bad == null) {
                browser.say("The rules could not be saved");
                return;
            }
            changeRules();
            if (bad.isEmpty()) {
                browser.closePanel();
                browser.say("Saved");
            } else {
                new AlertDialog.Builder(browser).setTitle("Saved, but these do nothing here")
                        .setMessage(String.join("\n", bad)).setPositiveButton("OK", null).show();
            }
        }), Ui.wide(ui.dp(48)));
        page.addView(bottom);
        return page;
    }
}
