package io.github.retrothenoobie.tidelight;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebStorage;

/** The browser again, in the process of the private tabs. When the last one closes, all of it goes. */
public final class PrivateActivity extends BrowserActivity {
    private static final String URL = "url";
    private static PrivateActivity current;

    static void open(Context context, String url) {
        context.startActivity(new Intent(context, PrivateActivity.class).putExtra(URL, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    @Override
    protected void onCreate(Bundle state) {
        current = this;
        // Keeps the pages out of screenshots and out of the list of recent apps.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        super.onCreate(state);
    }

    @Override
    protected void onStart() {
        super.onStart();
        Core.reloadSettings();
        try {
            startService(new Intent(this, PrivateGuard.class));
        } catch (IllegalStateException e) {
            // Not in front any more. What is left behind goes at the next start.
        }
    }

    @Override
    protected String addressIn(Intent intent) {
        return intent.getStringExtra(URL);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (current != this) return;
        current = null;
        if (!isFinishing()) return;
        CookieManager.getInstance().removeAllCookies(null);
        WebStorage.getInstance().deleteAllData();
        // A moment for Android to note that the screen is gone; unless a new one opened meanwhile.
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (current == null) end(getApplicationContext());
        }, 300);
    }

    static void end(Context context) {
        App.wipePrivate(context);
        Process.killProcess(Process.myPid());
    }
}
