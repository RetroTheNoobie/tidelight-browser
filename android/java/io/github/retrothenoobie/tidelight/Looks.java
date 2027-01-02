package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The settings for how Tidelight looks: themes and their maker, the start page, and the bar. */
final class Looks {
    private static final String[] PARTS = {"Background", "Cards and fields", "Text", "Quieter text", "Accent", "Lines", "Warnings"};
    private static final String[] PART_IDS = {"back", "surface", "text", "quiet", "accent", "line", "warning"};
    private static final String[] ACCENTS = {"", "0B6B70", "B4472F", "7A4FC0", "2B66C2", "B08A00", "3E7D32", "C2417E"};
    /** Identifier, name and whether it is there at first. */
    private static final String[] BUTTONS = {"back", "Back", "1", "forward", "Forward", "", "home", "Start page", "", "new", "New tab", "",
        "mark", "Bookmark", "", "share", "Share", "", "tabs", "Tabs", "1"};
    static final int MOST_BUTTONS = 4;

    private final BrowserActivity browser;
    private final Panels panels;
    private final Ui ui;

    Looks(BrowserActivity browser, Panels panels) {
        this.browser = browser;
        this.panels = panels;
        this.ui = browser.ui;
    }

    static List<String> buttons() {
        return Arrays.asList(Core.get("bar", "back tabs").split(" "));
    }

    /** Colors reach every view, so the window is built anew. The pages in it stay. */
    private void redraw() {
        App.saveSoon();
        browser.closePanels();
        browser.recreate();
    }

    View view() {
        LinearLayout page = panels.page(t("Looks"));
        LinearLayout list = ui.column();
        list.addView(ui.section(t("Colors")));
        list.addView(ui.row(R.drawable.ic_palette, t("Light theme"), chosen(false).name, () -> browser.open(themes(false))));
        list.addView(ui.row(R.drawable.ic_moon, t("Dark theme"), chosen(true).name, () -> browser.open(themes(true))));
        accents(list);
        panels.options.choice(list, R.drawable.ic_sliders, t("Size of lists and bars"), "density", "normal", new String[] {
            "compact", t("Compact"), "normal", t("Normal"), "roomy", t("Roomy")}, this::redraw, this::view);
        if (Build.VERSION.SDK_INT >= 29) {
            panels.options.setting(list, t("Dark colors on websites"), t("Only while Tidelight is dark. Sites with dark colors of their own keep them."), "webdark", false,
                    browser::applySettings);
        } else {
            list.addView(panels.note(t("Dark colors on websites need Android 10.")));
        }
        list.addView(ui.section(t("Start page")));
        panels.options.choice(list, R.drawable.ic_home, t("Layout"), "start", "calm", new String[] {"calm", t("Calm: a picture and your bookmarks"),
            "clock", t("Clock: the time and your sites"), "board", t("Board: clock, notes and sites"), "blank", t("Blank"), "site", t("A site of yours")}, () -> {
                // Each layout brings its own parts.
                Core.set("start_clock", "");
                Core.set("start_notes", "");
                if (Core.get("start", "").equals("site")) askSite();
                browser.replace(view());
                browser.freshStart();
            }, this::view);
        String layout = Core.get("start", "calm");
        if (layout.equals("site")) {
            list.addView(ui.row(R.drawable.ic_globe, t("Its address"), Core.get("start_url", ""), this::askSite));
        } else {
            panels.options.choice(list, R.drawable.ic_palette, t("Picture"), "start_picture", "light", new String[] {"light", t("Light over the water"),
                "waves", t("Waves"), "photo", t("A photo of yours"), "none", t("None")}, () -> {
                    if (Core.get("start_picture", "").equals("photo")) askPhoto();
                    browser.freshStart();
                }, this::view);
            if (!layout.equals("blank")) {
                list.addView(ui.toggle(R.drawable.ic_clock, t("Clock"), null, StartPage.hasClock(), on -> part("start_clock", on)));
                list.addView(ui.toggle(R.drawable.ic_edit, t("Notes"), t("Kept on this phone, not encrypted"), StartPage.hasNotes(), on -> part("start_notes", on)));
            }
        }
        list.addView(ui.section(t("Bar")));
        panels.options.choice(list, R.drawable.ic_up, t("Place"), "bar_place", "bottom", new String[] {"bottom", t("At the bottom"), "top", t("At the top")},
                this::redraw, this::view);
        for (int i = 0; i < BUTTONS.length; i += 3) {
            String id = BUTTONS[i];
            list.addView(ui.toggle(0, t("Button:") + " " + t(BUTTONS[i + 1]), null, buttons().contains(id), on -> button(id, on)));
        }
        list.addView(panels.note(t("The menu always stays. What has no button is in the menu.")));
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    private void part(String key, boolean on) {
        Core.set(key, on ? "1" : "0");
        App.saveSoon();
        browser.freshStart();
    }

    private void button(String id, boolean on) {
        List<String> now = buttons();
        List<String> next = new ArrayList<>();
        // In the order of the list, whenever they were chosen.
        for (int i = 0; i < BUTTONS.length; i += 3) {
            if (BUTTONS[i].equals(id) ? on : now.contains(BUTTONS[i])) next.add(BUTTONS[i]);
        }
        if (next.size() > MOST_BUTTONS) {
            browser.say(t("There is room for %s buttons").replace("%s", "" + MOST_BUTTONS));
            browser.replace(view());
            return;
        }
        Core.set("bar", next.isEmpty() ? "none" : String.join(" ", next));
        App.saveSoon();
        browser.newBar();
    }

    private void askSite() {
        EditText field = ui.field(t("Address"));
        field.setText(Core.get("start_url", ""));
        panels.form(t("A site of yours"), new EditText[] {field}, () -> {
            String[] found = Core.resolve(field.getText().toString());
            if (!found[0].equals("web")) return false;
            Core.set("start_url", found[1]);
            App.saveSoon();
            if (browser.hasPanel()) browser.replace(view());
            return true;
        });
    }

    private void askPhoto() {
        new AlertDialog.Builder(browser).setTitle(t("A photo of yours")).setMessage(t("Tidelight keeps a small copy of it on this phone."))
                .setPositiveButton(t("Choose"), (d, which) -> pick(false)).setNeutralButton(t("Choose, and blur it"), (d, which) -> pick(true))
                .setNegativeButton(t("Cancel"), null).show();
    }

    private void pick(boolean blurred) {
        browser.pick("image/*", uri -> new Thread(() -> {
            boolean kept = StartPage.keepPhoto(uri, blurred);
            browser.runOnUiThread(() -> {
                if (!kept) browser.say(t("This picture could not be read"));
                browser.freshStart();
            });
        }).start());
    }

    // Themes

    private static Core.Theme chosen(boolean dark) {
        String id = Core.get(dark ? "theme_dark" : "theme_light", "");
        Core.Theme first = null;
        for (Core.Theme each : Core.themes()) {
            if (each.dark != dark) continue;
            if (each.id.equals(id)) return each;
            if (first == null) first = each;
        }
        return first;
    }

    private void accents(LinearLayout list) {
        list.addView(panels.note(t("Accent color, for any theme")));
        LinearLayout line = ui.bar();
        line.setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(8));
        String now = Core.get("accent", "");
        for (String each : ACCENTS) {
            TextView dot = ui.text(each.isEmpty() ? "–" : "", 18, ui.text);
            dot.setGravity(Gravity.CENTER);
            GradientDrawable shape = ui.shape(each.isEmpty() ? ui.surface : 0xFF000000 | Integer.parseInt(each, 16), 18);
            if (each.equals(now)) shape.setStroke(ui.dp(3), ui.text);
            dot.setBackground(shape);
            dot.setContentDescription(each.isEmpty() ? t("Accent of the theme") : t("Accent") + " " + each);
            dot.setOnClickListener(v -> {
                Core.set("accent", each);
                redraw();
            });
            LinearLayout.LayoutParams place = Ui.rest(ui.dp(36));
            place.setMargins(ui.dp(3), 0, ui.dp(3), 0);
            line.addView(dot, place);
        }
        list.addView(line);
    }

    private View themes(boolean dark) {
        LinearLayout page = panels.page(t(dark ? "Dark theme" : "Light theme"));
        LinearLayout list = ui.column();
        list.setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(12));
        Core.Theme now = chosen(dark);
        for (Core.Theme theme : Core.themes()) {
            if (theme.dark != dark) continue;
            LinearLayout card = sample(theme.colors, theme.name);
            card.setContentDescription(theme.name + (theme.id.equals(now.id) ? ", " + t("in use") : ""));
            GradientDrawable edge = ui.shape(theme.colors[0], 16);
            edge.setStroke(ui.dp(theme.id.equals(now.id) ? 3 : 1), theme.id.equals(now.id) ? ui.accent : ui.line);
            card.setBackground(edge);
            card.setOnClickListener(v -> {
                Core.set(dark ? "theme_dark" : "theme_light", theme.id);
                if (ui.dark == dark) {
                    redraw();
                } else {
                    App.saveSoon();
                    browser.replace(themes(dark));
                }
            });
            card.setOnLongClickListener(v -> {
                about(theme);
                return true;
            });
            LinearLayout.LayoutParams place = Ui.wide(Ui.WRAP);
            place.bottomMargin = ui.dp(10);
            list.addView(card, place);
        }
        list.addView(ui.row(R.drawable.ic_plus, t("Make a theme"), t("Starts from the one in use"), () -> browser.open(maker("", "", now.dark, now.colors.clone()))));
        list.addView(ui.row(R.drawable.ic_download, t("Paste a theme"), t("One line that someone gave you"), this::paste));
        list.addView(panels.note(t("Hold a theme to change, copy or delete it.")));
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    /** How texts look in these colors. */
    private LinearLayout sample(int[] colors, String name) {
        LinearLayout card = ui.bar();
        card.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12));
        LinearLayout texts = ui.column();
        TextView title = ui.heading(name, 16);
        title.setTextColor(colors[2]);
        texts.addView(title);
        texts.addView(ui.text(t("Quieter text"), 13, colors[3]));
        card.addView(texts, Ui.rest(Ui.WRAP));
        for (int part : new int[] {1, 4, 6}) {
            View dot = new View(browser);
            dot.setBackground(ui.shape(colors[part], 11));
            LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22));
            place.leftMargin = ui.dp(6);
            card.addView(dot, place);
        }
        return card;
    }

    private void about(Core.Theme theme) {
        List<String> names = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        names.add(t("Copy as one line"));
        actions.add(() -> browser.copy(Core.exportTheme(theme.id)));
        names.add(t(theme.own ? "Change" : "Make one like it"));
        actions.add(() -> browser.open(maker(theme.own ? theme.id : "", theme.own ? theme.name : "", theme.dark, theme.colors.clone())));
        if (theme.own) {
            names.add(t("Delete"));
            actions.add(() -> {
                Core.removeTheme(theme.id);
                if (ui.dark == theme.dark) redraw();
                else browser.replace(themes(theme.dark));
            });
        }
        new AlertDialog.Builder(browser).setTitle(theme.name).setItems(names.toArray(new String[0]), (d, which) -> actions.get(which).run()).show();
    }

    private void paste() {
        EditText field = ui.field("tidelight-theme;…");
        ClipData copied = ((ClipboardManager) browser.getSystemService(Context.CLIPBOARD_SERVICE)).getPrimaryClip();
        if (copied != null && copied.getItemCount() > 0) {
            String text = String.valueOf(copied.getItemAt(0).getText());
            if (text.startsWith("tidelight-theme;")) field.setText(text);
        }
        panels.form(t("Paste a theme"), new EditText[] {field}, () -> {
            String id = Core.importTheme(field.getText().toString());
            if (id.isEmpty()) {
                browser.say(t("This is not a theme of Tidelight"));
                return false;
            }
            for (Core.Theme each : Core.themes()) if (each.id.equals(id)) use(each.id, each.dark);
            return true;
        });
    }

    private void use(String id, boolean dark) {
        Core.set(dark ? "theme_dark" : "theme_light", id);
        if (ui.dark == dark) redraw();
        else browser.closePanel();
    }

    private View maker(String id, String oldName, boolean dark, int[] colors) {
        LinearLayout page = panels.page(t("Theme maker"));
        LinearLayout list = ui.column();
        LinearLayout preview = ui.column();
        preview.setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(8));
        TextView problems = panels.note("");
        EditText name = ui.field(t("Name"));
        name.setText(oldName);
        Runnable[] show = {null};
        LinearLayout[] rows = new LinearLayout[PARTS.length];
        show[0] = () -> {
            preview.removeAllViews();
            LinearLayout card = sample(colors, t("This is how it looks"));
            GradientDrawable edge = ui.shape(colors[0], 16);
            edge.setStroke(ui.dp(1), colors[5]);
            card.setBackground(edge);
            preview.addView(card);
            StringBuilder said = new StringBuilder();
            String[] found = Core.themeProblems(hex(colors));
            for (int i = 0; i + 2 < found.length; i += 3) {
                int part = Arrays.asList(PART_IDS).indexOf(found[i]);
                said.append(said.length() > 0 ? "\n" : "").append(t("Hard to read:")).append(' ').append(t(PARTS[part])).append(", ")
                        .append(t("contrast")).append(' ').append(found[i + 1]).append(" ").append(t("of")).append(' ').append(found[i + 2]);
            }
            problems.setText(said.length() == 0 ? t("Everything is easy to read.") : said);
            problems.setTextColor(said.length() == 0 ? ui.quiet : ui.warning);
            for (int i = 0; i < rows.length; i++) {
                Ui.note(rows[i], String.format("#%06X", colors[i] & 0xFFFFFF));
                rows[i].getChildAt(rows[i].getChildCount() - 1).setBackground(swatch(colors[i]));
            }
        };
        list.addView(preview);
        list.addView(problems);
        LinearLayout.LayoutParams place = Ui.wide(ui.dp(46));
        place.setMargins(ui.dp(14), 0, ui.dp(14), ui.dp(6));
        list.addView(name, place);
        for (int i = 0; i < PARTS.length; i++) {
            int part = i;
            rows[i] = ui.row(0, t(PARTS[i]), " ", () -> mix(t(PARTS[part]), colors[part], color -> {
                colors[part] = color;
                show[0].run();
            }));
            rows[i].addView(new View(browser), ui.dp(34), ui.dp(34));
            list.addView(rows[i]);
        }
        show[0].run();
        page.addView(ui.scroll(list), Panels.fill());
        LinearLayout bottom = ui.column();
        bottom.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(12));
        bottom.addView(ui.action(t("Save and use"), () -> {
            String said = name.getText().toString().trim();
            String saved = Core.setTheme(id, said.isEmpty() ? t("My theme") : said, dark, hex(colors));
            browser.closePanel();
            use(saved, dark);
        }), Ui.wide(ui.dp(48)));
        page.addView(bottom);
        return page;
    }

    private GradientDrawable swatch(int color) {
        GradientDrawable shape = ui.shape(color, 17);
        shape.setStroke(ui.dp(1), ui.line);
        return shape;
    }

    private static String hex(int[] colors) {
        StringBuilder all = new StringBuilder();
        for (int color : colors) all.append(String.format("%06X ", color & 0xFFFFFF));
        return all.toString();
    }

    interface Mixed {
        void to(int color);
    }

    /** Hue, strength and brightness, or the number of the color. */
    private void mix(String title, int old, Mixed then) {
        LinearLayout around = ui.column();
        around.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), 0);
        View sample = new View(browser);
        around.addView(sample, Ui.wide(ui.dp(40)));
        EditText number = ui.field("#RRGGBB");
        float[] hsv = new float[3];
        Color.colorToHSV(old, hsv);
        int[] now = {old};
        boolean[] own = {false};
        SeekBar[] bars = new SeekBar[3];
        int[] most = {360, 100, 100};
        String[] names = {"Hue", "Strength", "Brightness"};
        Runnable show = () -> {
            sample.setBackground(swatch(now[0]));
            own[0] = true;
            number.setText(String.format("#%06X", now[0] & 0xFFFFFF));
            own[0] = false;
        };
        for (int i = 0; i < 3; i++) {
            around.addView(ui.text(t(names[i]), 13, ui.quiet));
            bars[i] = new SeekBar(browser);
            bars[i].setMax(most[i]);
            bars[i].setProgress(Math.round(i == 0 ? hsv[0] : hsv[i] * 100));
            bars[i].setContentDescription(t(names[i]));
            bars[i].setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                    if (!fromUser) return;
                    now[0] = Color.HSVToColor(new float[] {bars[0].getProgress(), bars[1].getProgress() / 100f, bars[2].getProgress() / 100f});
                    show.run();
                }

                @Override
                public void onStartTrackingTouch(SeekBar bar) {}

                @Override
                public void onStopTrackingTouch(SeekBar bar) {}
            });
            around.addView(bars[i], Ui.wide(ui.dp(40)));
        }
        number.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(android.text.Editable s) {
                String text = s.toString().replace("#", "").trim();
                if (own[0] || !text.matches("[0-9a-fA-F]{6}")) return;
                now[0] = 0xFF000000 | Integer.parseInt(text, 16);
                float[] to = new float[3];
                Color.colorToHSV(now[0], to);
                for (int i = 0; i < 3; i++) bars[i].setProgress(Math.round(i == 0 ? to[0] : to[i] * 100));
                sample.setBackground(swatch(now[0]));
            }
        });
        around.addView(number, Ui.wide(ui.dp(46)));
        show.run();
        new AlertDialog.Builder(browser).setTitle(title).setView(ui.scroll(around)).setPositiveButton(t("Use"), (d, which) -> then.to(now[0]))
                .setNegativeButton(t("Cancel"), null).show();
    }
}
