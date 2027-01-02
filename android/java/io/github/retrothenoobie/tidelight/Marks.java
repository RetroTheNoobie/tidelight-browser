package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** The bookmarks with their folders, and the file that other browsers read and write. */
final class Marks {
    private final BrowserActivity browser;
    private final Panels panels;
    private final Ui ui;

    Marks(BrowserActivity browser, Panels panels) {
        this.browser = browser;
        this.panels = panels;
        this.ui = browser.ui;
    }

    View view() {
        return view("");
    }

    /** The bookmarks of a folder; without a name the folders and the bookmarks in none. */
    private View view(String folder) {
        LinearLayout page = panels.page(folder.isEmpty() ? t("Bookmarks") : folder);
        LinearLayout top = (LinearLayout) page.getChildAt(0);
        List<String[]> folders = new ArrayList<>();
        List<Core.Page> marks = new ArrayList<>();
        TextView nothing = panels.note(t("Nothing here yet. Open a site, then tap Menu and Bookmark."));
        page.addView(nothing);
        Runnable[] fill = {null};
        BaseAdapter adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return folders.size() + marks.size();
            }

            @Override
            public Object getItem(int at) {
                return at;
            }

            @Override
            public long getItemId(int at) {
                return at;
            }

            @Override
            public View getView(int at, View old, ViewGroup parent) {
                return at < folders.size() ? folderRow(folders.get(at), fill[0]) : row(marks.get(at - folders.size()), fill[0]);
            }
        };
        fill[0] = () -> {
            folders.clear();
            marks.clear();
            if (folder.isEmpty()) folders.addAll(Core.folders());
            for (Core.Page mark : Core.bookmarksIn(folder)) marks.add(mark);
            nothing.setVisibility(folders.isEmpty() && marks.isEmpty() ? View.VISIBLE : View.GONE);
            adapter.notifyDataSetChanged();
        };
        // Comes into view again when a folder over it closes, and may have changed meanwhile.
        ListView list = new ListView(browser) {
            @Override
            protected void onVisibilityChanged(View changed, int visibility) {
                super.onVisibilityChanged(changed, visibility);
                if (visibility == VISIBLE) post(fill[0]);
            }
        };
        list.setDivider(null);
        list.addFooterView(panels.note(t("Hold a bookmark or a folder to change it.")), null, false);
        list.setAdapter(adapter);
        if (folder.isEmpty()) {
            top.addView(ui.button(R.drawable.ic_dots, t("More for bookmarks"), () -> files(fill[0])), top.getChildCount() - 1,
                    new LinearLayout.LayoutParams(ui.dp(44), ui.dp(48)));
        }
        fill[0].run();
        page.addView(list, Panels.fill());
        return page;
    }

    private LinearLayout folderRow(String[] folder, Runnable changed) {
        LinearLayout row = ui.row(R.drawable.ic_folder, folder[0], t("Bookmarks:") + " " + folder[1], () -> browser.open(view(folder[0])));
        row.setContentDescription(t("Folder") + " " + folder[0]);
        row.setOnLongClickListener(v -> {
            new AlertDialog.Builder(browser).setTitle(folder[0])
                    .setItems(new String[] {t("Rename"), t("Remove the folder, keep its bookmarks"), t("Delete the folder and its bookmarks")}, (d, which) -> {
                        if (which == 0) renameFolder(folder[0], changed);
                        if (which == 1) Core.renameFolder(folder[0], "");
                        if (which == 2) deleteFolder(folder, changed);
                        App.saveSoon();
                        changed.run();
                    }).show();
            return true;
        });
        return row;
    }

    private void renameFolder(String old, Runnable changed) {
        EditText name = ui.field(t("Name"));
        name.setText(old);
        panels.form(t("Rename the folder"), new EditText[] {name}, () -> {
            if (name.getText().toString().trim().isEmpty()) return false;
            Core.renameFolder(old, name.getText().toString());
            App.saveSoon();
            changed.run();
            return true;
        });
    }

    private void deleteFolder(String[] folder, Runnable changed) {
        new AlertDialog.Builder(browser).setTitle(t("Delete the folder and its bookmarks?")).setMessage(folder[0] + "\n" + t("Bookmarks:") + " " + folder[1])
                .setPositiveButton(t("Delete"), (d, which) -> {
                    Core.deleteFolder(folder[0]);
                    App.saveSoon();
                    changed.run();
                }).setNegativeButton(t("Cancel"), null).show();
    }

    private LinearLayout row(Core.Page mark, Runnable changed) {
        LinearLayout row = ui.site(R.drawable.ic_star, mark.url, mark.title, mark.url, () -> browser.load(mark.url));
        row.setPadding(ui.dp(18), ui.dp(7), ui.dp(4), ui.dp(7));
        row.setOnLongClickListener(v -> {
            new AlertDialog.Builder(browser).setTitle(mark.title).setItems(new String[] {t("Rename"), t("Move to a folder")}, (d, which) -> {
                if (which == 0) rename(mark, changed);
                else move(mark, changed);
            }).show();
            return true;
        });
        row.addView(ui.button(R.drawable.ic_close, t("Remove") + " " + mark.title, () -> {
            Core.removeBookmark(mark.url);
            App.saveSoon();
            changed.run();
        }), ui.dp(48), ui.dp(48));
        return row;
    }

    private void rename(Core.Page mark, Runnable changed) {
        EditText name = ui.field(t("Name"));
        name.setText(mark.title);
        panels.form(t("Rename bookmark"), new EditText[] {name}, () -> {
            Core.bookmark(mark.url, name.getText().toString());
            App.saveSoon();
            changed.run();
            return true;
        });
    }

    private void move(Core.Page mark, Runnable changed) {
        List<String> names = new ArrayList<>();
        names.add(t("No folder"));
        for (String[] folder : Core.folders()) names.add(folder[0]);
        names.add(t("New folder"));
        new AlertDialog.Builder(browser).setTitle(t("Move to a folder")).setItems(names.toArray(new String[0]), (d, which) -> {
            if (which == names.size() - 1) {
                EditText name = ui.field(t("Name"));
                panels.form(t("New folder"), new EditText[] {name}, () -> {
                    if (name.getText().toString().trim().isEmpty()) return false;
                    put(mark, name.getText().toString(), changed);
                    return true;
                });
            } else {
                put(mark, which == 0 ? "" : names.get(which), changed);
            }
        }).setNegativeButton(t("Cancel"), null).show();
    }

    private void put(Core.Page mark, String folder, Runnable changed) {
        Core.moveBookmark(mark.url, folder);
        App.saveSoon();
        changed.run();
    }

    // The file

    void files(Runnable changed) {
        new AlertDialog.Builder(browser).setTitle(t("Bookmarks as a file"))
                .setItems(new String[] {t("Import from another browser"), t("Export to a file")}, (d, which) -> {
                    if (which == 0) bring(changed);
                    else YourData.save(browser, "tidelight-bookmarks.html", Core::exportBookmarks);
                }).setNegativeButton(t("Cancel"), null).show();
    }

    private void bring(Runnable changed) {
        // Not every app that shows files knows this one as HTML.
        browser.pick("*/*", file -> YourData.read(browser, file, 20 << 20, Core::importBookmarks, taken -> {
            if (taken.length < 3) {
                browser.say(t("This file could not be read"));
                return;
            }
            App.saveSoon();
            changed.run();
            boolean empty = taken[0].equals("0") && taken[1].equals("0") && taken[2].equals("0");
            String said = empty ? t("There are no bookmarks in this file. Choose the HTML file that the other browser exported.")
                    : t("New:") + " " + taken[0] + "\n" + t("Already here:") + " " + taken[1]
                    + (taken[2].equals("0") ? "" : "\n" + t("Left out, as they are no websites:") + " " + taken[2]);
            new AlertDialog.Builder(browser).setTitle(t("Bookmarks")).setMessage(said).setPositiveButton(t("OK"), null).show();
        }));
    }
}
