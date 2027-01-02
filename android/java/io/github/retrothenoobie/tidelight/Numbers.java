package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.app.AlertDialog;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.NumberFormat;
import java.util.TimeZone;

/** The page with the numbers that Tidelight keeps for the person, on this phone only. */
final class Numbers {
    private final BrowserActivity browser;
    private final Panels panels;
    private final Ui ui;

    Numbers(BrowserActivity browser, Panels panels) {
        this.browser = browser;
        this.panels = panels;
        this.ui = browser.ui;
    }

    /** Tells the core when a day begins here. */
    static void zone() {
        Core.setZone(TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000);
    }

    View view() {
        zone();
        long[] n = Core.numbers();
        LinearLayout page = panels.page(t("Statistics"));
        LinearLayout list = ui.column();
        list.addView(panels.note(t("These numbers are made on this phone and sent to nobody. Private tabs are not counted.")
                + (n[8] == 0 ? "" : "\n" + t("Counted since") + " " + DateUtils.formatDateTime(browser, n[8] * 1000, DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_YEAR))));
        list.addView(ui.section(t("Blocked ads and trackers")));
        counts(list, n, 3);
        list.addView(ui.section(t("Pages visited")));
        counts(list, n, 0);
        list.addView(panels.note(t("From your history, which keeps the last 2000 pages. A page counts once a day.")));
        String[] sites = Core.topSites();
        if (sites.length > 0) list.addView(ui.section(t("Most visited sites")));
        for (int i = 0; i + 1 < sites.length; i += 2) {
            String url = "https://" + sites[i] + "/";
            LinearLayout row = ui.site(R.drawable.ic_globe, url, sites[i], null, null);
            number(row, count(Long.parseLong(sites[i + 1])));
            list.addView(row);
        }
        list.addView(ui.section(t("Downloads")));
        line(list, t("In your list"), count(n[6]));
        line(list, t("Downloaded for them"), Formatter.formatShortFileSize(browser, n[7]));
        list.addView(ui.row(R.drawable.ic_reload, t("Start the numbers again"), t("Your history and downloads stay"), this::reset));
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    private void counts(LinearLayout list, long[] n, int at) {
        line(list, t("Today"), count(n[at]));
        line(list, t("In the last 7 days"), count(n[at + 1]));
        line(list, t("In all"), count(n[at + 2]));
    }

    private static String count(long number) {
        return NumberFormat.getIntegerInstance().format(number);
    }

    private void line(LinearLayout list, String name, String number) {
        LinearLayout row = ui.row(0, name, null, null);
        number(row, number);
        list.addView(row);
    }

    private void number(LinearLayout row, String number) {
        TextView view = ui.heading(number, 16);
        view.setPadding(ui.dp(12), 0, 0, 0);
        row.addView(view);
    }

    private void reset() {
        new AlertDialog.Builder(browser).setTitle(t("Start the numbers again?")).setMessage(t("Only what comes from now on is counted."))
                .setPositiveButton(t("Start again"), (d, which) -> {
                    Core.resetNumbers();
                    App.saveSoon();
                    browser.replace(view());
                }).setNegativeButton(t("Cancel"), null).show();
    }
}
