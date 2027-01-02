package io.github.retrothenoobie.tidelight;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;
import android.text.format.DateUtils;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebStorage;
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
    private void setting(LinearLayout list, String title, String note, String key, boolean otherwise, Runnable then) {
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
        choice(list, R.drawable.ic_info, "Page text size", "zoom", "100",
                new String[] {"85", "Small", "100", "Normal", "115", "Large", "130", "Larger", "150", "Largest"}, browser::applySettings, this::settings);
        choice(list, R.drawable.ic_moon, "Theme", "theme", "system",
                new String[] {"system", "Same as phone", "light", "Light", "dark", "Dark"}, () -> {
                    browser.closePanels();
                    browser.recreate();
                }, this::settings);
        list.addView(ui.row(R.drawable.ic_globe, "Make Tidelight your main browser", "Links from other apps open here", this::openDefaultApps));

        list.addView(ui.section("Privacy and safety"));
        int size = 0;
        for (Core.BlockList each : Core.lists()) if (each.used) size++;
        boolean blocks = !Core.get("block", "1").equals("0");
        list.addView(ui.row(R.drawable.ic_shield, "Ad and tracker blocking",
                !blocks ? "Off" : size == 0 ? "On, with the built-in list only" : "On, with the built-in list and " + size + " public ones",
                () -> browser.open(blocking())));
        if (Build.VERSION.SDK_INT >= 26) {
            list.addView(ui.toggle(R.drawable.ic_unlocked, "Warn about dangerous sites", "Uses Google Safe Browsing, part of your phone's WebView",
                    !Core.get("safe", "1").equals("0"), on -> {
                        Core.set("safe", on ? "1" : "0");
                        App.saveSoon();
                        browser.applySettings();
                    }));
        }
        list.addView(ui.row(R.drawable.ic_clock, "Clear history", null, () -> panels.clearHistory(() -> {})));
        list.addView(ui.row(R.drawable.ic_close, "Delete cookies and site data", "Signs you out of websites", this::deleteSiteData));
        list.addView(ui.row(R.drawable.ic_layers, "Time Machine", TimeMachine.isOn() ? "On" : "Off", () -> browser.open(panels.machine.home())));

        list.addView(ui.section("Tidelight"));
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

    private void openDefaultApps() {
        try {
            browser.startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
        } catch (ActivityNotFoundException e) {
            browser.say("Look for default apps in the settings of your phone");
        }
    }

    private void deleteSiteData() {
        new AlertDialog.Builder(browser)
                .setTitle("Delete cookies and site data?")
                .setMessage("You will be signed out of websites.")
                .setPositiveButton("Delete", (d, which) -> {
                    CookieManager.getInstance().removeAllCookies(null);
                    CookieManager.getInstance().flush();
                    WebStorage.getInstance().deleteAllData();
                    WebView any = new WebView(browser);
                    any.clearCache(true);
                    any.destroy();
                    browser.say("Deleted");
                })
                .setNegativeButton("Cancel", null)
                .show();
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
