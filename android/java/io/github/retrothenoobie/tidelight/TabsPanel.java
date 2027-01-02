package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** All open tabs: as pictures or as a list, with their groups, the closed ones, and the workspaces. */
final class TabsPanel {
    /** Names and colours for groups. */
    static final String[] COLORS = {"teal", "amber", "coral", "violet", "blue", "moss"};
    private static final int[] TINTS = {0xFF1E8A8F, 0xFFD98A1F, 0xFFD0533A, 0xFF8362C9, 0xFF3B74C4, 0xFF5F8A35};

    private final BrowserActivity browser;
    private final Panels panels;
    private final Ui ui;
    private String query = "";

    TabsPanel(BrowserActivity browser, Panels panels) {
        this.browser = browser;
        this.panels = panels;
        this.ui = browser.ui;
    }

    private static int tint(String color) {
        for (int i = 0; i < COLORS.length; i++) if (COLORS[i].equals(color)) return TINTS[i];
        return TINTS[0];
    }

    View view() {
        query = "";
        if (browser.current() != null) Pictures.take(browser.current());
        return build();
    }

    private void again() {
        if (!browser.isFinishing()) browser.replace(build());
    }

    private View build() {
        LinearLayout page = panels.page(t(App.isPrivate ? "Private tabs" : "Tabs"));
        LinearLayout top = (LinearLayout) page.getChildAt(0);
        boolean pictures = !Core.get("tabs", "pictures").equals("list");
        if (!App.isPrivate) {
            top.addView(ui.button(R.drawable.ic_folder, t("Workspaces"), () -> browser.open(spaces())), top.getChildCount() - 1,
                    new LinearLayout.LayoutParams(ui.dp(44), ui.dp(48)));
        }
        top.addView(ui.button(R.drawable.ic_dots, t("More for tabs"), this::more), top.getChildCount() - 1, new LinearLayout.LayoutParams(ui.dp(44), ui.dp(48)));
        EditText search = ui.field(t("Search tabs"));
        LinearLayout list = ui.column();
        list.setPadding(ui.dp(8), 0, ui.dp(8), ui.dp(8));
        ScrollView scroll = ui.scroll(list);
        LinearLayout.LayoutParams place = Ui.wide(ui.dp(42));
        place.setMargins(ui.dp(14), 0, ui.dp(14), ui.dp(8));
        page.addView(search, place);
        search.setVisibility(Core.tabs().size() > 2 || !query.isEmpty() ? View.VISIBLE : View.GONE);
        search.setText(query);
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                query = s.toString();
                fill(list, null, pictures);
            }
        });
        fill(list, scroll, pictures);
        page.addView(scroll, Panels.fill());

        LinearLayout bottom = ui.bar();
        bottom.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(12));
        if (!App.isPrivate) {
            TextView other = ui.heading(t("Private tabs"), 15);
            other.setGravity(Gravity.CENTER);
            other.setBackground(ui.pressable(ui.surface, 24));
            other.setOnClickListener(v -> {
                browser.closePanels();
                panels.openPrivate();
            });
            LinearLayout.LayoutParams side = Ui.rest(ui.dp(48));
            side.rightMargin = ui.dp(10);
            bottom.addView(other, side);
        }
        bottom.addView(ui.action(t(App.isPrivate ? "New private tab" : "New tab"), () -> {
            browser.closePanels();
            browser.newTab("", 0);
        }), Ui.rest(ui.dp(48)));
        page.addView(bottom);
        return page;
    }

    private void fill(LinearLayout list, ScrollView scroll, boolean pictures) {
        list.removeAllViews();
        Set<Long> found = new HashSet<>(Core.searchTabs(query));
        List<Core.Group> groups = Core.groups();
        LinearLayout line = null;
        long group = 0;
        for (Core.TabMore more : Core.tabsMore()) {
            Tab tab = browser.tab(more.id);
            if (tab == null || !found.contains(more.id)) continue;
            if (more.group != group) {
                group = more.group;
                line = null;
                for (Core.Group each : groups) if (each.id == group) list.addView(header(each));
                if (group == 0) list.addView(new View(browser), Ui.wide(ui.dp(10)));
            }
            boolean folded = false;
            for (Core.Group each : groups) folded |= each.id == group && each.folded;
            if (folded && query.isEmpty()) continue;
            View card = card(tab, more, pictures);
            if (tab == browser.current() && scroll != null) scroll.post(() -> {
                View top = (View) (card.getParent() == list ? card : card.getParent());
                scroll.scrollTo(0, Math.max(0, top.getTop() - ui.dp(60)));
            });
            if (!pictures) {
                LinearLayout.LayoutParams place = Ui.wide(Ui.WRAP);
                place.setMargins(ui.dp(4), 0, ui.dp(4), ui.dp(8));
                list.addView(card, place);
                continue;
            }
            int across = Math.max(2, browser.getResources().getConfiguration().screenWidthDp / 190);
            if (line == null || line.getChildCount() == across) {
                if (line != null) line.setWeightSum(across);
                line = ui.bar();
                line.setWeightSum(across);
                list.addView(line);
            }
            LinearLayout.LayoutParams place = Ui.rest(ui.dp(168));
            place.setMargins(ui.dp(4), 0, ui.dp(4), ui.dp(8));
            line.addView(card, place);
        }
        String[] closed = Core.closedTabs();
        int shown = 0;
        for (int i = 0; i + 1 < closed.length; i += 2) {
            String title = closed[i + 1].isEmpty() ? closed[i] : closed[i + 1];
            if (!query.isEmpty() && !(title + " " + closed[i]).toLowerCase().contains(query.toLowerCase())) continue;
            if (shown == 0) list.addView(ui.section(t("Closed lately")));
            if (++shown > (query.isEmpty() ? 5 : 25)) break;
            int place = i / 2;
            LinearLayout row = ui.row(R.drawable.ic_clock, title, Core.describe(closed[i])[1], () -> {
                browser.closePanels();
                browser.reopen(place);
            });
            row.setContentDescription(t("Open again:") + " " + title);
            list.addView(row);
        }
    }

    private View header(Core.Group group) {
        LinearLayout row = ui.bar();
        row.setMinimumHeight(ui.dp(46));
        row.setPadding(ui.dp(10), 0, 0, 0);
        View dot = new View(browser);
        dot.setBackground(ui.shape(tint(group.color), 7));
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(ui.dp(14), ui.dp(14));
        place.rightMargin = ui.dp(10);
        row.addView(dot, place);
        row.addView(ui.heading(group.name.isEmpty() ? t("Group") : group.name, 15), Ui.rest(Ui.WRAP));
        row.addView(ui.image(group.folded ? R.drawable.ic_down : R.drawable.ic_up, ui.quiet), ui.dp(44), ui.dp(44));
        row.setContentDescription(t("Group") + " " + group.name);
        row.setOnClickListener(v -> {
            Core.editGroup(group.id, group.name, group.color, !group.folded);
            App.saveSoon();
            again();
        });
        row.setOnLongClickListener(v -> {
            new AlertDialog.Builder(browser).setTitle(group.name).setItems(new String[] {t("Name and color"), t("Take the group apart"), t("Close its tabs")}, (d, which) -> {
                if (which == 0) {
                    editGroup(group, 0);
                    return;
                }
                for (Core.TabMore each : Core.tabsMore()) {
                    if (each.group != group.id) continue;
                    if (which == 1) Core.setGroup(each.id, 0);
                    else browser.close(each.id);
                }
                App.saveSoon();
                again();
            }).show();
            return true;
        });
        return row;
    }

    private View card(Tab tab, Core.TabMore more, boolean pictures) {
        boolean here = tab == browser.current();
        String host = Core.describe(tab.url)[1];
        String title = tab.name();
        String note = host.isEmpty() ? null : tab.web == null ? host + " · " + t("asleep") : host;
        LinearLayout row = ui.row(0, title, note, null);
        row.setMinimumHeight(ui.dp(pictures ? 50 : 62));
        row.setPadding(ui.dp(pictures ? 12 : 16), ui.dp(pictures ? 7 : 6), ui.dp(pictures ? 0 : 4), ui.dp(pictures ? 2 : 6));
        Bitmap icon = Pictures.icon(tab.url);
        if (icon != null) {
            ImageView image = new ImageView(browser);
            image.setImageBitmap(icon);
            LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18));
            place.rightMargin = ui.dp(8);
            row.addView(image, 0, place);
        }
        if (more.muted) row.addView(ui.image(R.drawable.ic_mute, ui.quiet), ui.dp(24), ui.dp(24));
        int size = ui.dp(pictures ? 38 : 48);
        if (more.pinned) {
            row.addView(ui.image(R.drawable.ic_pin, ui.accent), size, size);
        } else {
            row.addView(ui.button(R.drawable.ic_close, t("Close") + " " + title, () -> {
                browser.close(tab.id);
                again();
            }), size, size);
        }
        LinearLayout card = ui.column();
        card.addView(row);
        if (pictures) {
            FrameLayout frame = new FrameLayout(browser);
            Bitmap picture = tab.url.isEmpty() ? null : Pictures.ofTab(tab.id);
            if (picture != null) {
                ImageView image = new ImageView(browser);
                image.setScaleType(ImageView.ScaleType.MATRIX);
                image.setImageBitmap(picture);
                // The top of the page over the whole width.
                image.addOnLayoutChangeListener((v, a, b, c, d, e, f, g, h) -> {
                    android.graphics.Matrix matrix = new android.graphics.Matrix();
                    float scale = (c - a) / (float) picture.getWidth();
                    matrix.setScale(scale, scale);
                    image.setImageMatrix(matrix);
                });
                frame.addView(image, Ui.FILL, Ui.FILL);
            } else {
                frame.addView(ui.image(tab.url.isEmpty() ? R.drawable.ic_plus : R.drawable.ic_moon, ui.line), Ui.FILL, Ui.FILL);
            }
            card.addView(frame, Panels.fill());
        }
        GradientDrawable shape = ui.shape(ui.surface, 16);
        if (here) shape.setStroke(ui.dp(2), ui.accent);
        card.setBackground(shape);
        card.setClipToOutline(true);
        if (here && pictures) card.setPadding(ui.dp(2), ui.dp(2), ui.dp(2), ui.dp(2));
        card.setContentDescription(t(here ? "Current tab:" : "Tab:") + " " + title);
        card.setOnClickListener(v -> {
            browser.closePanels();
            browser.select(tab.id);
        });
        card.setOnLongClickListener(v -> {
            actions(tab, more);
            return true;
        });
        return card;
    }

    private void actions(Tab tab, Core.TabMore more) {
        List<String> names = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        names.add(t(more.pinned ? "Unpin" : "Pin"));
        actions.add(() -> Core.setPinned(tab.id, !more.pinned));
        names.add(t(more.muted ? "Sound on" : "Mute"));
        actions.add(() -> {
            Core.setMuted(tab.id, !more.muted);
            tab.muted = !more.muted;
            if (tab.web != null && !Engine.mute(tab.web, tab.muted)) browser.say(t("Your Android System WebView is too old for this"));
        });
        names.add(t("Duplicate"));
        actions.add(() -> browser.know(Core.duplicate(tab.id)));
        names.add(t("Move forward"));
        actions.add(() -> Core.moveTab(tab.id, -1));
        names.add(t("Move back"));
        actions.add(() -> Core.moveTab(tab.id, 1));
        names.add(t("Add to a new group"));
        actions.add(() -> editGroup(null, tab.id));
        for (Core.Group group : Core.groups()) {
            if (group.id == more.group) continue;
            names.add(t("Add to group") + " " + group.name);
            actions.add(() -> Core.setGroup(tab.id, group.id));
        }
        if (more.group != 0) {
            names.add(t("Take out of the group"));
            actions.add(() -> Core.setGroup(tab.id, 0));
        }
        if (tab != browser.current() && !tab.url.isEmpty()) {
            names.add(t("Show beside the current tab"));
            actions.add(() -> {
                browser.closePanels();
                browser.split(tab.id);
            });
        }
        names.add(t("Close the other tabs"));
        actions.add(() -> {
            for (Core.TabMore each : Core.tabsMore()) if (each.id != tab.id && !each.pinned) browser.close(each.id);
        });
        new AlertDialog.Builder(browser).setTitle(tab.name()).setItems(names.toArray(new String[0]), (d, which) -> {
            actions.get(which).run();
            App.saveSoon();
            if (browser.hasPanel()) again();
        }).show();
    }

    /** Changes a group, or makes one with a tab when it is null. */
    private void editGroup(Core.Group group, long tab) {
        EditText name = ui.field(t("Name"));
        if (group != null) name.setText(group.name);
        LinearLayout around = ui.column();
        around.setPadding(ui.dp(18), ui.dp(10), ui.dp(18), 0);
        around.addView(name, Ui.wide(ui.dp(48)));
        LinearLayout colors = ui.bar();
        String[] chosen = {group == null ? COLORS[(int) (Core.groups().size() % COLORS.length)] : group.color};
        Runnable[] paint = {null};
        for (String color : COLORS) {
            View dot = new View(browser);
            dot.setContentDescription(t(color));
            dot.setTag(color);
            dot.setOnClickListener(v -> {
                chosen[0] = color;
                paint[0].run();
            });
            LinearLayout.LayoutParams place = Ui.rest(ui.dp(36));
            place.setMargins(ui.dp(4), ui.dp(12), ui.dp(4), 0);
            colors.addView(dot, place);
        }
        paint[0] = () -> {
            for (int i = 0; i < colors.getChildCount(); i++) {
                GradientDrawable shape = ui.shape(TINTS[i], 18);
                if (COLORS[i].equals(chosen[0])) shape.setStroke(ui.dp(4), ui.text);
                colors.getChildAt(i).setBackground(shape);
            }
        };
        paint[0].run();
        around.addView(colors);
        new AlertDialog.Builder(browser).setTitle(t("Group")).setView(around)
                .setPositiveButton(t("Save"), (d, which) -> {
                    if (group == null) Core.newGroup(tab, name.getText().toString(), chosen[0]);
                    else Core.editGroup(group.id, name.getText().toString(), chosen[0], group.folded);
                    App.saveSoon();
                    if (browser.hasPanel()) again();
                })
                .setNegativeButton(t("Cancel"), null).show();
    }

    private void more() {
        boolean pictures = !Core.get("tabs", "pictures").equals("list");
        List<String> names = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        names.add(t(pictures ? "Show as a list" : "Show with pictures"));
        actions.add(() -> {
            Core.set("tabs", pictures ? "list" : "pictures");
            App.saveSoon();
            again();
        });
        names.add(t("Let the other tabs sleep now"));
        actions.add(() -> {
            browser.restNow();
            again();
        });
        if (browser.isSplit()) {
            names.add(t("End the split view"));
            actions.add(() -> {
                browser.closePanels();
                browser.endSplit();
            });
        }
        names.add(t("Close all tabs"));
        actions.add(() -> new AlertDialog.Builder(browser).setTitle(t("Close all tabs?"))
                .setPositiveButton(t("Close"), (d, which) -> browser.closeAll()).setNegativeButton(t("Cancel"), null).show());
        new AlertDialog.Builder(browser).setItems(names.toArray(new String[0]), (d, which) -> actions.get(which).run()).show();
    }

    // Workspaces

    private View spaces() {
        LinearLayout page = panels.page(t("Workspaces"));
        LinearLayout list = ui.column();
        list.addView(panels.note(t("Each workspace has tabs and groups of its own. The others take no memory while they are closed.")));
        String[] all = Core.spaces();
        String now = all.length == 0 ? "" : all[0];
        list.addView(ui.row(R.drawable.ic_check, name(now), t("Open now") + " · " + t("tap to rename"), () -> {
            EditText field = ui.field(t("Name"));
            field.setText(now);
            panels.form(t("Rename"), new EditText[] {field}, () -> {
                if (!Core.nameSpace(field.getText().toString())) {
                    browser.say(t("There is one with this name already"));
                    return false;
                }
                App.saveSoon();
                browser.replace(spaces());
                return true;
            });
        }));
        if (Engine.hasProfiles()) {
            list.addView(ui.toggle(R.drawable.ic_person, t("Sign-ins of its own"), t("In this workspace websites don't know who you are in the others"),
                    !Core.jar().isEmpty(), this::ownJar));
        } else {
            list.addView(panels.note(t("Sign-ins for each workspace need a newer Android System WebView.")));
        }
        for (int i = 1; i + 1 < all.length; i += 2) {
            String name = all[i];
            LinearLayout row = ui.row(R.drawable.ic_folder, name(name), all[i + 1].equals("1") ? t("1 tab") : t("%s tabs").replace("%s", all[i + 1]), () -> change(name));
            row.addView(ui.button(R.drawable.ic_close, t("Delete") + " " + name(name), () -> new AlertDialog.Builder(browser)
                    .setTitle(t("Delete this workspace and its tabs?"))
                    .setPositiveButton(t("Delete"), (d, which) -> {
                        String jar = Core.get("jar:" + name, "");
                        Core.deleteSpace(name);
                        if (!jar.isEmpty() && Engine.hasProfiles()) Engine.empty(jar);
                        browser.replace(spaces());
                    }).setNegativeButton(t("Cancel"), null).show()), ui.dp(48), ui.dp(48));
            list.addView(row);
        }
        list.addView(ui.row(R.drawable.ic_plus, t("New workspace"), null, () -> {
            EditText field = ui.field(t("Name"));
            panels.form(t("New workspace"), new EditText[] {field}, () -> {
                if (field.getText().toString().trim().isEmpty()) return false;
                change(field.getText().toString());
                return true;
            });
        }));
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    private static String name(String space) {
        return space.isEmpty() ? t("First workspace") : space;
    }

    private void ownJar(boolean own) {
        new AlertDialog.Builder(browser).setTitle(t(own ? "Give this workspace sign-ins of its own?" : "Use the common sign-ins again?"))
                .setMessage(t(own ? "You start signed out here, and the pages that are open load again. Cookies and site data are kept apart from now on; history and bookmarks are not."
                        : "Cookies and site data of this workspace are deleted, and the pages that are open load again."))
                .setPositiveButton(t("OK"), (d, which) -> {
                    String old = Core.jar();
                    browser.closePanels();
                    browser.forgetPages();
                    Core.setJar(own);
                    if (!own && !old.isEmpty()) Engine.empty(old);
                    App.saveNow();
                    browser.readTabs();
                }).setNegativeButton(t("Cancel"), (d, which) -> browser.replace(spaces())).setOnCancelListener(d -> browser.replace(spaces())).show();
    }

    private void change(String name) {
        browser.closePanels();
        if (Core.openSpace(name)) browser.readTabs();
        else browser.say(t("This did not work. Is there room on the phone?"));
        App.saveNow();
    }
}
