package io.github.retrothenoobie.tidelight;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** Colours and the few kinds of views that Tidelight is made of. */
final class Ui {
    static final int FILL = ViewGroup.LayoutParams.MATCH_PARENT;
    static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    final Activity activity;
    final boolean dark;
    final int back;
    final int surface;
    final int text;
    final int quiet;
    final int accent;
    final int onAccent;
    final int line;
    final int warning;
    /** How much room rows and bars take, 1 being normal. */
    final float room;

    Ui(Activity activity) {
        this.activity = activity;
        String theme = Core.get("theme", "system");
        int night = activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        dark = App.isPrivate || theme.equals("dark") || (!theme.equals("light") && night == Configuration.UI_MODE_NIGHT_YES);
        activity.setTheme(App.isPrivate ? R.style.Private : dark ? R.style.Dark : R.style.Light);
        if (App.isPrivate) {
            back = 0xFF15121F;
            surface = 0xFF252036;
            text = 0xFFEDE9F7;
            quiet = 0xFFA9A1C2;
            accent = 0xFFC4B0FF;
            onAccent = 0xFF1E1633;
            line = 0xFF342D4B;
            warning = 0xFFFFA58F;
        } else {
            int[] colors = Core.colors(dark);
            back = colors[0];
            surface = colors[1];
            text = colors[2];
            quiet = colors[3];
            accent = colors[4];
            line = colors[5];
            warning = colors[6];
            onAccent = colors[7];
        }
        String density = Core.get("density", "normal");
        room = density.equals("compact") ? 0.84f : density.equals("roomy") ? 1.18f : 1;
        // What the style can't know, as the colours may be the person's own.
        android.view.Window window = activity.getWindow();
        window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(back));
        window.setStatusBarColor(back);
        // Before Android 8.1 its buttons are always white.
        if (dark || android.os.Build.VERSION.SDK_INT >= 27) window.setNavigationBarColor(back);
    }

    int dp(float size) {
        return Math.round(size * activity.getResources().getDisplayMetrics().density);
    }

    LinearLayout column() {
        LinearLayout view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    LinearLayout bar() {
        LinearLayout view = new LinearLayout(activity);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    static LinearLayout.LayoutParams wide(int height) {
        return new LinearLayout.LayoutParams(FILL, height);
    }

    static LinearLayout.LayoutParams rest(int height) {
        return new LinearLayout.LayoutParams(0, height, 1);
    }

    TextView text(CharSequence content, float size, int color) {
        TextView view = new TextView(activity);
        view.setText(content);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    TextView oneLine(CharSequence content, float size, int color) {
        TextView view = text(content, size, color);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    TextView heading(CharSequence content, float size) {
        TextView view = text(content, size, text);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    GradientDrawable shape(int color, float radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private ColorStateList touch() {
        return ColorStateList.valueOf((accent & 0xFFFFFF) | 0x33000000);
    }

    /** A background that answers the finger. */
    Drawable pressable(int color, float radius) {
        return new RippleDrawable(touch(), shape(color, radius), shape(0xFFFFFFFF, radius));
    }

    ImageView image(int icon, int color) {
        ImageView view = new ImageView(activity);
        view.setImageResource(icon);
        view.setImageTintList(ColorStateList.valueOf(color));
        view.setScaleType(ImageView.ScaleType.CENTER);
        return view;
    }

    ImageView button(int icon, String name, Runnable action) {
        ImageView view = image(icon, text);
        view.setContentDescription(name);
        view.setBackground(new RippleDrawable(touch(), null, null));
        view.setMinimumWidth(dp(48));
        view.setMinimumHeight(dp(48));
        view.setOnClickListener(v -> action.run());
        return view;
    }

    TextView action(String name, Runnable action) {
        TextView view = heading(name, 15);
        view.setTextColor(onAccent);
        view.setGravity(Gravity.CENTER);
        view.setBackground(pressable(accent, 24));
        view.setPadding(dp(24), 0, dp(24), 0);
        view.setMinHeight(dp(48));
        view.setOnClickListener(v -> action.run());
        return view;
    }

    /** A line of a menu or list: icon (0 for none), title, and a quieter text (or null). */
    LinearLayout row(int icon, CharSequence title, CharSequence note, Runnable action) {
        LinearLayout row = bar();
        row.setMinimumHeight(dp(52 * room));
        row.setPadding(dp(18), dp(7 * room), dp(18), dp(7 * room));
        if (icon != 0) {
            LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(dp(24), dp(24));
            place.rightMargin = dp(16);
            row.addView(image(icon, quiet), place);
        }
        LinearLayout texts = column();
        texts.addView(oneLine(title, 16, text));
        if (note != null) {
            TextView view = text(note, 13, quiet);
            view.setMaxLines(3);
            view.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(view);
        }
        row.addView(texts, rest(WRAP));
        if (action != null) {
            row.setBackground(new RippleDrawable(touch(), null, shape(0xFFFFFFFF, 0)));
            row.setOnClickListener(v -> action.run());
        }
        return row;
    }

    /** A row for a page, with the icon of its site if that is known. */
    LinearLayout site(int icon, String url, CharSequence title, CharSequence note, Runnable action) {
        LinearLayout row = row(icon, title, note, action);
        android.graphics.Bitmap own = Pictures.icon(url);
        if (own != null) {
            ImageView image = (ImageView) row.getChildAt(0);
            image.setImageTintList(null);
            image.setImageBitmap(own);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setPadding(dp(2), dp(2), dp(2), dp(2));
        }
        return row;
    }

    /** Changes the quieter text of a row. */
    static void note(LinearLayout row, CharSequence text) {
        for (int i = 0; i < row.getChildCount(); i++) {
            if (!(row.getChildAt(i) instanceof LinearLayout)) continue;
            LinearLayout texts = (LinearLayout) row.getChildAt(i);
            if (texts.getChildCount() > 1) ((TextView) texts.getChildAt(1)).setText(text);
        }
    }

    interface Changed {
        void to(boolean on);
    }

    LinearLayout toggle(int icon, CharSequence title, CharSequence note, boolean on, Changed changed) {
        Switch box = new Switch(activity);
        box.setChecked(on);
        box.setClickable(false);
        box.setFocusable(false);
        box.setContentDescription(title);
        LinearLayout row = row(icon, title, note, () -> {
            box.toggle();
            changed.to(box.isChecked());
        });
        row.addView(box);
        return row;
    }

    TextView section(String name) {
        TextView view = heading(name, 13);
        view.setTextColor(accent);
        view.setPadding(dp(18), dp(20), dp(18), dp(6));
        return view;
    }

    EditText field(String hint) {
        EditText field = new EditText(activity);
        field.setSingleLine();
        field.setHint(hint);
        field.setTextSize(16);
        field.setTextColor(text);
        field.setHintTextColor(quiet);
        field.setBackground(shape(surface, 24));
        field.setPadding(dp(18), 0, dp(18), 0);
        field.setSelectAllOnFocus(true);
        return field;
    }

    /** A field for many lines. */
    EditText area(String hint) {
        EditText field = field(hint);
        field.setSingleLine(false);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setGravity(Gravity.TOP);
        field.setSelectAllOnFocus(false);
        field.setTextSize(14);
        field.setBackground(shape(surface, 16));
        field.setPadding(dp(14), dp(12), dp(14), dp(12));
        return field;
    }

    ScrollView scroll(View content) {
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.addView(content);
        return scroll;
    }

    /** A low light over the water: the picture of an empty tab. */
    final class Horizon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF light = new RectF();

        Horizon() {
            super(activity);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float middle = getWidth() / 2f;
            float sea = getHeight() * 0.56f;
            float radius = getHeight() * 0.34f;
            paint.setStyle(Paint.Style.FILL);
            for (int ring = 3; ring >= 0; ring--) {
                float r = radius * (1 + ring * 0.22f);
                paint.setColor((accent & 0xFFFFFF) | (ring == 0 ? 0xFF000000 : (0x30 - ring * 0x0C) << 24));
                light.set(middle - r, sea - r, middle + r, sea + r);
                canvas.drawArc(light, 180, 180, true, paint);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(dp(2.5f));
            float[] widths = {2.1f, 1.5f, 1.05f, 0.6f, 0.25f};
            for (int i = 0; i < widths.length; i++) {
                float y = sea + dp(9) + i * getHeight() * 0.075f;
                paint.setColor(i == 0 ? quiet : (accent & 0xFFFFFF) | (0xD0 - i * 0x20) << 24);
                canvas.drawLine(middle - radius * widths[i], y, middle + radius * widths[i], y, paint);
            }
        }
    }

    /** Lines of waves from edge to edge. */
    final class Waves extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path path = new android.graphics.Path();

        @Override
        public void draw(Canvas canvas) {
            canvas.drawColor(back);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1.5f));
            paint.setColor(line);
            float length = dp(64);
            for (int row = 0; row * dp(34) < getBounds().height(); row++) {
                float y = row * dp(34) + dp(17);
                path.reset();
                path.moveTo(-length + row % 2 * length / 2, y);
                for (float x = 0; x < getBounds().width() + 2 * length; x += length) {
                    path.rQuadTo(length / 4, -dp(9), length / 2, 0);
                    path.rQuadTo(length / 4, dp(9), length / 2, 0);
                }
                canvas.drawPath(path, paint);
            }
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
