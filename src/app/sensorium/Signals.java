package app.sensorium;

import android.content.Context;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioAttributes;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

final class Signals {
    private Signals() {}

    static void buzz(Context c, long[] pattern) {
        try {
            Vibrator v = c.getSystemService(VibratorManager.class).getDefaultVibrator();
            if (v.hasVibrator()) v.vibrate(VibrationEffect.createWaveform(pattern, -1));
        } catch (Exception ignored) {}
    }

    static String attention(Context c, String method) {
        StringBuilder done = new StringBuilder();
        boolean all = "all".equals(method);
        if (all || "vibrate".equals(method)) {
            buzz(c, new long[]{0, 180, 120, 180, 120, 400});
            done.append("vibrated; ");
        }
        if (all || "sound".equals(method)) {
            try {
                Ringtone r = RingtoneManager.getRingtone(c, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION));
                if (r != null) {
                    r.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build());
                    r.play();
                    done.append("played notification sound; ");
                }
            } catch (Exception e) {
                done.append("sound failed; ");
            }
        }
        if (all || "torch".equals(method)) {
            try {
                CameraManager cm = c.getSystemService(CameraManager.class);
                String id = null;
                for (String cid : cm.getCameraIdList()) {
                    CameraCharacteristics ch = cm.getCameraCharacteristics(cid);
                    if (Boolean.TRUE.equals(ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE))) { id = cid; break; }
                }
                if (id != null) {
                    for (int i = 0; i < 4; i++) {
                        cm.setTorchMode(id, true);
                        Thread.sleep(160);
                        cm.setTorchMode(id, false);
                        Thread.sleep(200);
                    }
                    done.append("blinked the flashlight; ");
                }
            } catch (Exception e) {
                done.append("torch unavailable (camera busy?); ");
            }
        }
        String s = done.toString().trim();
        return s.isEmpty() ? "Unknown method '" + method + "'." : "Done: " + s.replaceAll(";$", "") + ".";
    }
}
