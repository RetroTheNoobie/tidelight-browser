package io.github.retrothenoobie.tidelight;

import android.content.Context;
import android.os.PowerManager;

/** Saves energy always, never, or when the phone does. */
final class Energy {
    private Energy() {}

    static boolean saves() {
        String when = Core.get("energy", "phone");
        if (!when.equals("phone")) return when.equals("always");
        PowerManager power = (PowerManager) App.context.getSystemService(Context.POWER_SERVICE);
        return power != null && power.isPowerSaveMode();
    }
}
