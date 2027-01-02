package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.Manifest;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import java.util.ArrayList;
import java.util.List;

/** Camera, microphone and location for websites: no, unless the person says yes, and only this time. */
final class Permissions {
    interface Answer {
        void is(boolean yes);
    }

    private final BrowserActivity browser;
    private AlertDialog dialog;
    private PermissionRequest asking;
    private Answer waiting;
    private static final int REQUEST = 7;

    Permissions(BrowserActivity browser) {
        this.browser = browser;
    }

    void ask(Tab tab, PermissionRequest request) {
        List<String> wanted = new ArrayList<>();
        List<String> names = new ArrayList<>();
        List<String> android = new ArrayList<>();
        for (String resource : request.getResources()) {
            if (resource.equals(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) {
                wanted.add(resource);
                names.add(t("camera"));
                android.add(Manifest.permission.CAMERA);
            } else if (resource.equals(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) {
                wanted.add(resource);
                names.add(t("microphone"));
                android.add(Manifest.permission.RECORD_AUDIO);
            }
        }
        if (wanted.isEmpty() || !browser.isCurrent(tab) || dialog != null) {
            request.deny();
            return;
        }
        asking = request;
        prompt(host(request.getOrigin().toString()), t("use your") + " " + String.join(" " + t("and") + " ", names), android, yes -> {
            if (asking != request) return;
            asking = null;
            if (yes) request.grant(wanted.toArray(new String[0]));
            else request.deny();
        });
    }

    void withdrawn(PermissionRequest request) {
        if (asking != request) return;
        asking = null;
        if (dialog != null) dialog.dismiss();
    }

    void askPlace(Tab tab, String origin, GeolocationPermissions.Callback callback) {
        if (!browser.isCurrent(tab) || dialog != null) {
            callback.invoke(origin, false, false);
            return;
        }
        List<String> android = new ArrayList<>();
        android.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        android.add(Manifest.permission.ACCESS_FINE_LOCATION);
        prompt(host(origin), t("know where you are"), android, yes -> callback.invoke(origin, yes, false));
    }

    private static String host(String origin) {
        String host = Core.describe(origin)[1];
        return host.isEmpty() ? Uri.parse(origin).toString() : host;
    }

    private void prompt(String host, String what, List<String> android, Answer answer) {
        boolean[] allowed = {false};
        dialog = new AlertDialog.Builder(browser)
                .setTitle(host)
                .setMessage(t("This site wants to") + " " + what + ".")
                .setPositiveButton(t("Allow this time"), (d, which) -> allowed[0] = true)
                .setNegativeButton(t("Don't allow"), null)
                .setOnDismissListener(d -> {
                    dialog = null;
                    if (allowed[0]) askAndroid(android, answer);
                    else answer.is(false);
                })
                .show();
    }

    /** Android's own question, if it has not been answered yet. One of the permissions is enough for the location. */
    void askAndroid(List<String> permissions, Answer answer) {
        List<String> missing = new ArrayList<>();
        for (String permission : permissions) {
            if (browser.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) missing.add(permission);
        }
        boolean place = permissions.contains(Manifest.permission.ACCESS_COARSE_LOCATION);
        if (missing.isEmpty() || (place && missing.size() < permissions.size())) {
            answer.is(true);
            return;
        }
        if (waiting != null) {
            answer.is(false);
            return;
        }
        waiting = answer;
        browser.requestPermissions(missing.toArray(new String[0]), REQUEST);
    }

    void answered(int request, String[] permissions, int[] results) {
        if (request != REQUEST || waiting == null) return;
        Answer answer = waiting;
        waiting = null;
        int granted = 0;
        boolean place = false;
        for (int i = 0; i < results.length; i++) {
            if (results[i] == PackageManager.PERMISSION_GRANTED) granted++;
            if (permissions[i].equals(Manifest.permission.ACCESS_COARSE_LOCATION)) place = true;
        }
        answer.is(granted > 0 && (place || granted == results.length));
    }
}
