package app.sensorium;

import android.content.Context;
import android.content.SharedPreferences;

import java.security.SecureRandom;

final class Prefs {
    static final int ASK = 0, ALLOW = 1, DENY = 2;
    static final String CAMERA = "camera", MIC = "mic", LOCATION = "location";
    static final String[] CAPS = {CAMERA, MIC, LOCATION};

    private Prefs() {}

    static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("sensorium", Context.MODE_PRIVATE);
    }

    static synchronized String token(Context c) {
        String t = sp(c).getString("token", null);
        if (t == null) {
            byte[] b = new byte[18];
            new SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x & 0xff));
            t = sb.toString();
            sp(c).edit().putString("token", t).commit();
        }
        return t;
    }

    static void resetToken(Context c) {
        sp(c).edit().remove("token").commit();
    }

    static int mode(Context c, String cap) { return sp(c).getInt("mode_" + cap, ASK); }

    static void setMode(Context c, String cap, int m) { sp(c).edit().putInt("mode_" + cap, m).apply(); }

    static boolean paused(Context c) { return sp(c).getBoolean("paused", false); }

    static void setPaused(Context c, boolean p) { sp(c).edit().putBoolean("paused", p).apply(); }

    static String capRu(String cap) {
        switch (cap) {
            case CAMERA: return "Камера";
            case MIC: return "Микрофон";
            case LOCATION: return "Геолокация";
        }
        return cap;
    }

    static String modeRu(int m) {
        switch (m) {
            case ALLOW: return "разрешено";
            case DENY: return "запрещено";
            default: return "спрашивать";
        }
    }
}
