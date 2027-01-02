package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/** What an empty tab shows: a layout with a clock, notes, bookmarks and a picture, as the person likes it. */
final class StartPage {
    private final BrowserActivity browser;
    private final Ui ui;
    private static Bitmap photo;

    StartPage(BrowserActivity browser) {
        this.browser = browser;
        this.ui = browser.ui;
    }

    static File photoFile() {
        return new File(App.context.getFilesDir(), "photo.jpg");
    }

    private static boolean on(String key, String layouts) {
        String chosen = Core.get(key, "");
        return chosen.isEmpty() ? layouts.contains(Core.get("start", "calm")) : chosen.equals("1");
    }

    static boolean hasClock() {
        return on("start_clock", "clock board");
    }

    static boolean hasNotes() {
        return on("start_notes", "board");
    }

    void fill(LinearLayout start) {
        start.removeAllViews();
        start.setBackgroundColor(ui.back);
        if (App.isPrivate) {
            start.setPadding(0, ui.dp(36), 0, ui.dp(16));
            picture(start);
            title(start, t("Private tab"), t("When you close your private tabs, their history, cookies and site data are deleted. Files you download stay. "
                    + "Websites and your internet provider can still see your visits."));
            return;
        }
        String layout = Core.get("start", "calm");
        String look = Core.get("start_picture", "light");
        boolean photographed = look.equals("photo") && loadPhoto();
        if (photographed) start.setBackground(new Cover(photo, ui.back));
        else if (look.equals("waves")) start.setBackground(ui.new Waves());
        if (layout.equals("blank")) return;
        start.setPadding(0, ui.dp(layout.equals("calm") ? 36 : 20), 0, ui.dp(16));
        if (look.equals("light")) picture(start);
        else start.addView(new View(browser), Ui.wide(ui.dp(24)));
        if (hasClock()) clock(start);
        if (layout.equals("calm")) title(start, "Tidelight", t("Tap the bar below to search or open a site."));
        if (Extras.isNew()) {
            LinearLayout row = ui.row(R.drawable.ic_bolt, t("New here?"), t("The first steps with Tidelight"), () -> browser.open(browser.panels.extras.welcome()));
            row.addView(ui.button(R.drawable.ic_close, t("Put away"), () -> {
                Core.set("welcomed", "1");
                App.saveSoon();
                fill(start);
            }), ui.dp(48), ui.dp(48));
            start.addView(row);
        }
        if (hasNotes()) notes(start);
        List<Core.Page> marks = Core.bookmarks();
        if (marks.isEmpty()) return;
        if (layout.equals("calm")) {
            start.addView(ui.section(t("Bookmarks")));
            for (Core.Page mark : marks.subList(0, Math.min(8, marks.size()))) {
                start.addView(ui.site(R.drawable.ic_star, mark.url, mark.title, Core.describe(mark.url)[1], () -> browser.load(mark.url)));
            }
        } else {
            tiles(start, marks.subList(0, Math.min(12, marks.size())));
        }
    }

    private void picture(LinearLayout start) {
        Ui.Horizon picture = ui.new Horizon();
        picture.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        start.addView(picture, Ui.wide(ui.dp(150)));
    }

    private void title(LinearLayout start, String name, String text) {
        TextView title = ui.heading(name, 24);
        title.setGravity(Gravity.CENTER);
        start.addView(title);
        TextView hint = ui.text(text, 15, ui.quiet);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(ui.dp(32), ui.dp(6), ui.dp(32), ui.dp(18));
        start.addView(hint);
    }

    /** Android's own clock view: it follows the time by itself and only while it can be seen. */
    private void clock(LinearLayout start) {
        TextClock time = new TextClock(browser);
        time.setTextSize(58);
        time.setTextColor(ui.text);
        time.setTypeface(android.graphics.Typeface.create("sans-serif-light", 0));
        time.setGravity(Gravity.CENTER);
        start.addView(time);
        TextClock day = new TextClock(browser);
        String format = android.text.format.DateFormat.getBestDateTimePattern(browser.getResources().getConfiguration().locale, "EEEEdMMMM");
        day.setFormat12Hour(format);
        day.setFormat24Hour(format);
        day.setTextSize(15);
        day.setTextColor(ui.quiet);
        day.setGravity(Gravity.CENTER);
        day.setPadding(0, 0, 0, ui.dp(18));
        start.addView(day);
    }

    private void notes(LinearLayout start) {
        EditText field = ui.area(t("Notes"));
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setText(Core.get("notes", ""));
        field.setMinLines(3);
        field.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                Core.set("notes", s.toString());
                App.saveSoon();
            }
        });
        LinearLayout.LayoutParams place = Ui.wide(Ui.WRAP);
        place.setMargins(ui.dp(16), 0, ui.dp(16), ui.dp(14));
        start.addView(field, place);
    }

    private void tiles(LinearLayout start, List<Core.Page> marks) {
        LinearLayout line = null;
        int across = Math.max(4, browser.getResources().getConfiguration().screenWidthDp / 96);
        for (Core.Page mark : marks) {
            if (line == null || line.getChildCount() == across) {
                line = ui.bar();
                line.setGravity(Gravity.TOP);
                line.setWeightSum(across);
                line.setPadding(ui.dp(8), 0, ui.dp(8), 0);
                start.addView(line);
            }
            LinearLayout tile = ui.column();
            tile.setGravity(Gravity.CENTER_HORIZONTAL);
            tile.setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(8));
            tile.setBackground(ui.pressable(0, 14));
            FrameLayout round = new FrameLayout(browser);
            round.setBackground(ui.shape(ui.surface, 16));
            Bitmap icon = Pictures.icon(mark.url);
            if (icon != null) {
                ImageView image = new ImageView(browser);
                image.setImageBitmap(icon);
                round.addView(image, new FrameLayout.LayoutParams(ui.dp(26), ui.dp(26), Gravity.CENTER));
            } else {
                String host = Core.describe(mark.url)[1].replaceFirst("^www\\.", "");
                TextView letter = ui.heading(host.isEmpty() ? "?" : host.substring(0, 1).toUpperCase(), 20);
                letter.setTextColor(ui.accent);
                round.addView(letter, new FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.CENTER));
            }
            tile.addView(round, ui.dp(50), ui.dp(50));
            TextView name = ui.oneLine(mark.title, 12, ui.text);
            name.setGravity(Gravity.CENTER);
            name.setPadding(0, ui.dp(5), 0, 0);
            tile.addView(name, Ui.wide(Ui.WRAP));
            tile.setContentDescription(mark.title);
            tile.setOnClickListener(v -> browser.load(mark.url));
            line.addView(tile, Ui.rest(Ui.WRAP));
        }
    }

    // The photo

    private static boolean loadPhoto() {
        if (photo == null) photo = BitmapFactory.decodeFile(photoFile().getPath());
        return photo != null;
    }

    /** Keeps a small copy, without what the camera wrote into the file, such as the place. Takes a moment. */
    static boolean keepPhoto(Uri from, boolean blurred) {
        try {
            BitmapFactory.Options size = new BitmapFactory.Options();
            size.inJustDecodeBounds = true;
            try (InputStream in = App.context.getContentResolver().openInputStream(from)) {
                BitmapFactory.decodeStream(in, null, size);
            }
            BitmapFactory.Options small = new BitmapFactory.Options();
            small.inSampleSize = 1;
            while (Math.max(size.outWidth, size.outHeight) / small.inSampleSize > 2400) small.inSampleSize *= 2;
            Bitmap read;
            try (InputStream in = App.context.getContentResolver().openInputStream(from)) {
                read = BitmapFactory.decodeStream(in, null, small);
            }
            if (read == null) return false;
            float scale = Math.min(1, 1600f / Math.max(read.getWidth(), read.getHeight()));
            Bitmap fit = Bitmap.createScaledBitmap(read, Math.max(1, (int) (read.getWidth() * scale)), Math.max(1, (int) (read.getHeight() * scale)), true);
            if (blurred) {
                // Very small and large again in steps: a soft blur on every Android version.
                Bitmap tiny = fit;
                while (Math.max(tiny.getWidth(), tiny.getHeight()) > 60) tiny = half(tiny, 0.5f);
                while (Math.max(tiny.getWidth(), tiny.getHeight()) < 800) tiny = half(tiny, 2);
                fit = tiny;
            }
            try (FileOutputStream out = new FileOutputStream(photoFile())) {
                if (!fit.compress(Bitmap.CompressFormat.JPEG, 82, out)) return false;
            }
            photo = null;
            return true;
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            return false;
        }
    }

    private static Bitmap half(Bitmap from, float by) {
        return Bitmap.createScaledBitmap(from, Math.max(1, (int) (from.getWidth() * by)), Math.max(1, (int) (from.getHeight() * by)), true);
    }

    static void dropPhoto() {
        photo = null;
        photoFile().delete();
    }

    /** A photo over the whole place, under a veil in the color of the theme so that texts stay readable. */
    private static final class Cover extends android.graphics.drawable.Drawable {
        private final Bitmap picture;
        private final int veil;
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);

        Cover(Bitmap picture, int back) {
            this.picture = picture;
            this.veil = (back & 0xFFFFFF) | 0xA6000000;
        }

        @Override
        public void draw(android.graphics.Canvas canvas) {
            android.graphics.Rect place = getBounds();
            float scale = Math.max(place.width() / (float) picture.getWidth(), place.height() / (float) picture.getHeight());
            float width = picture.getWidth() * scale;
            float height = picture.getHeight() * scale;
            float left = place.left + (place.width() - width) / 2;
            float top = place.top + (place.height() - height) / 2;
            canvas.save();
            canvas.clipRect(place);
            canvas.drawBitmap(picture, null, new android.graphics.RectF(left, top, left + width, top + height), paint);
            canvas.drawColor(veil);
            canvas.restore();
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(android.graphics.ColorFilter filter) {}

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.OPAQUE;
        }
    }
}
