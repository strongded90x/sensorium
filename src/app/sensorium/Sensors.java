package app.sensorium;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

final class Sensors {
    private Sensors() {}

    static final class Stats {
        int n; double sum, sq, min = Double.MAX_VALUE, max = -Double.MAX_VALUE, last;
        void add(double v) { n++; sum += v; sq += v * v; min = Math.min(min, v); max = Math.max(max, v); last = v; }
        double mean() { return n == 0 ? 0 : sum / n; }
        double std() { if (n < 2) return 0; double m = mean(); return Math.sqrt(Math.max(0, sq / n - m * m)); }
    }

    static final class Reading {
        String report;
        String summaryRu;
    }

    private static String f(double v, int d) { return String.format(Locale.US, "%." + d + "f", v); }

    /** Collected raw values from one sampling window. */
    private static final class Window implements SensorEventListener {
        final Stats lux = new Stats(), press = new Stats(), prox = new Stats(), temp = new Stats(), hum = new Stats(),
                accMag = new Stats(), gyro = new Stats();
        final double[] g = new double[3];
        int gn;
        float[] acc, mag;
        double hSin, hCos; int hn;
        float steps = -1;
        float proxMax = 5;

        @Override public synchronized void onSensorChanged(SensorEvent e) {
            float[] v = e.values;
            switch (e.sensor.getType()) {
                case Sensor.TYPE_LIGHT: lux.add(v[0]); break;
                case Sensor.TYPE_PRESSURE: press.add(v[0]); break;
                case Sensor.TYPE_PROXIMITY: prox.add(v[0]); proxMax = e.sensor.getMaximumRange(); break;
                case Sensor.TYPE_AMBIENT_TEMPERATURE: temp.add(v[0]); break;
                case Sensor.TYPE_RELATIVE_HUMIDITY: hum.add(v[0]); break;
                case Sensor.TYPE_STEP_COUNTER: steps = v[0]; break;
                case Sensor.TYPE_GYROSCOPE: gyro.add(Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])); break;
                case Sensor.TYPE_MAGNETIC_FIELD: mag = v.clone(); heading(); break;
                case Sensor.TYPE_ACCELEROMETER:
                    acc = v.clone();
                    accMag.add(Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]));
                    g[0] += v[0]; g[1] += v[1]; g[2] += v[2]; gn++;
                    heading();
                    break;
            }
        }

        private void heading() {
            if (acc == null || mag == null) return;
            float[] R = new float[9], I = new float[9], o = new float[3];
            if (SensorManager.getRotationMatrix(R, I, acc, mag)) {
                SensorManager.getOrientation(R, o);
                hSin += Math.sin(o[0]); hCos += Math.cos(o[0]); hn++;
            }
        }

        @Override public void onAccuracyChanged(Sensor s, int a) {}
    }

    private static final int[] TYPES = {Sensor.TYPE_LIGHT, Sensor.TYPE_PRESSURE, Sensor.TYPE_PROXIMITY,
            Sensor.TYPE_AMBIENT_TEMPERATURE, Sensor.TYPE_RELATIVE_HUMIDITY, Sensor.TYPE_STEP_COUNTER,
            Sensor.TYPE_GYROSCOPE, Sensor.TYPE_MAGNETIC_FIELD, Sensor.TYPE_ACCELEROMETER};

    private static Window sample(Context c, int ms, int[] types) throws InterruptedException {
        SensorManager sm = c.getSystemService(SensorManager.class);
        HandlerThread ht = new HandlerThread("sense");
        ht.start();
        Handler h = new Handler(ht.getLooper());
        Window w = new Window();
        for (int t : types) {
            Sensor s = sm.getDefaultSensor(t);
            if (s != null) sm.registerListener(w, s, SensorManager.SENSOR_DELAY_GAME, h);
        }
        Thread.sleep(ms);
        sm.unregisterListener(w);
        ht.quitSafely();
        return w;
    }

    static String cardinal(double deg) {
        String[] n = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        return n[(int) Math.round(((deg % 360) + 360) % 360 / 45.0) % 8];
    }

    static Reading sense(Context c, int ms) throws Exception {
        Window w = sample(c, ms, TYPES);
        StringBuilder r = new StringBuilder();
        StringBuilder scene = new StringBuilder();
        StringBuilder ru = new StringBuilder();

        // ---- time
        Date now = new Date();
        TimeZone tz = TimeZone.getDefault();
        String time = new SimpleDateFormat("EEEE yyyy-MM-dd HH:mm:ss", Locale.US).format(now);
        int hour = Integer.parseInt(new SimpleDateFormat("H", Locale.US).format(now));
        r.append("Local time: ").append(time).append(" (").append(tz.getID()).append(", UTC")
                .append(f(tz.getOffset(now.getTime()) / 3600000.0, 1)).append(")\n");

        // ---- orientation and motion
        String pose = "unknown";
        String motion = "unknown";
        if (w.gn > 0) {
            double gx = w.g[0] / w.gn, gy = w.g[1] / w.gn, gz = w.g[2] / w.gn;
            double norm = Math.sqrt(gx * gx + gy * gy + gz * gz);
            double pitch = Math.toDegrees(Math.atan2(gy, gz));
            if (gz > 0.88 * norm) pose = "lying flat, screen up";
            else if (gz < -0.88 * norm) pose = "lying flat, screen down";
            else if (gy > 0.75 * norm) pose = "upright (portrait), like held to look at or propped up";
            else if (gy < -0.75 * norm) pose = "upside down";
            else if (Math.abs(gx) > 0.75 * norm) pose = "on its side (landscape)";
            else pose = "tilted ~" + Math.round(pitch) + "° from flat, as when held in a hand";
            double sd = w.accMag.std();
            if (sd < 0.04) motion = "perfectly still — resting on a solid surface";
            else if (sd < 0.20) motion = "almost still — maybe in a hand, on a lap, or on a soft surface";
            else if (sd < 1.5) motion = "moving — being handled or carried";
            else motion = "strong motion — walking, running, shaking, or in a vehicle";
            r.append("Pose: ").append(pose).append(" (gravity x=").append(f(gx, 2)).append(" y=").append(f(gy, 2))
                    .append(" z=").append(f(gz, 2)).append(" m/s²)\n");
            r.append("Motion: ").append(motion).append(" (accel σ=").append(f(sd, 3)).append(" m/s²");
            if (w.gyro.n > 0) r.append(", rotation ").append(f(Math.toDegrees(w.gyro.mean()), 1)).append("°/s");
            r.append(")\n");
        }
        if (w.hn > 0) {
            double hd = (Math.toDegrees(Math.atan2(w.hSin / w.hn, w.hCos / w.hn)) + 360) % 360;
            r.append("Compass: top of phone points ").append(Math.round(hd)).append("° (").append(cardinal(hd))
                    .append(")").append(pose.startsWith("lying flat") ? "" : " — less reliable when not flat").append("\n");
        }

        // ---- light
        String light = null;
        if (w.lux.n > 0) {
            double lx = w.lux.mean();
            if (lx < 1) light = "pitch dark";
            else if (lx < 15) light = "dark / very dim";
            else if (lx < 120) light = "dim indoor light";
            else if (lx < 600) light = "normal indoor light";
            else if (lx < 3000) light = "bright — well-lit room or overcast outdoors";
            else if (lx < 25000) light = "daylight";
            else light = "direct sunlight";
            r.append("Light: ").append(f(lx, 1)).append(" lux — ").append(light);
            if (w.lux.max > 2.5 * Math.max(1, w.lux.min)) r.append(" (flickering/changing: ").append(f(w.lux.min, 0)).append("–").append(f(w.lux.max, 0)).append(")");
            r.append("\n");
        } else r.append("Light: no light sensor reading\n");

        // ---- proximity
        Boolean near = null;
        if (w.prox.n > 0) {
            near = w.prox.last < Math.min(w.proxMax, 5f) - 0.01;
            r.append("Proximity: ").append(near ? "something is right against the screen (covered)" : "clear").append("\n");
        }

        // ---- environment
        if (w.press.n > 0) {
            double p = w.press.mean();
            r.append("Air pressure: ").append(f(p, 1)).append(" hPa (≈").append(Math.round(SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, (float) p)))
                    .append(" m above sea level by standard atmosphere)\n");
        }
        if (w.temp.n > 0) r.append("Ambient temperature: ").append(f(w.temp.mean(), 1)).append(" °C\n");
        if (w.hum.n > 0) r.append("Relative humidity: ").append(f(w.hum.mean(), 0)).append(" %\n");
        if (w.steps >= 0) r.append("Steps since phone boot: ").append(Math.round(w.steps)).append("\n");

        // ---- device state
        Intent bat = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (bat != null) {
            int lvl = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int plugged = bat.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            int st = bat.getIntExtra(BatteryManager.EXTRA_STATUS, 0);
            double bt = bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0;
            String plug = plugged == BatteryManager.BATTERY_PLUGGED_USB ? "USB" : plugged == BatteryManager.BATTERY_PLUGGED_AC ? "charger"
                    : plugged == BatteryManager.BATTERY_PLUGGED_WIRELESS ? "wireless pad" : plugged != 0 ? "power" : null;
            r.append("Battery: ").append(Math.round(100.0 * lvl / scale)).append("%")
                    .append(st == BatteryManager.BATTERY_STATUS_FULL ? ", full" : st == BatteryManager.BATTERY_STATUS_CHARGING ? ", charging" : "")
                    .append(plug == null ? ", unplugged" : " via " + plug)
                    .append(", ").append(f(bt, 1)).append(" °C\n");
        }
        PowerManager pm = c.getSystemService(PowerManager.class);
        KeyguardManager km = c.getSystemService(KeyguardManager.class);
        boolean screenOn = pm.isInteractive();
        boolean locked = km.isKeyguardLocked();
        r.append("Screen: ").append(screenOn ? "on" : "off").append(locked ? ", locked" : ", unlocked")
                .append(pm.isPowerSaveMode() ? ", battery saver on" : "")
                .append(pm.getCurrentThermalStatus() > PowerManager.THERMAL_STATUS_NONE ? ", thermal status " + pm.getCurrentThermalStatus() : "")
                .append("\n");
        AudioManager am = c.getSystemService(AudioManager.class);
        String ring = am.getRingerMode() == AudioManager.RINGER_MODE_SILENT ? "silent" : am.getRingerMode() == AudioManager.RINGER_MODE_VIBRATE ? "vibrate" : "normal";
        StringBuilder outs = new StringBuilder();
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || t == AudioDeviceInfo.TYPE_WIRED_HEADSET) outs.append("wired headphones; ");
            if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == AudioDeviceInfo.TYPE_BLE_HEADSET) outs.append("bluetooth audio: ").append(d.getProductName()).append("; ");
        }
        r.append("Audio: ringer ").append(ring).append(am.isMusicActive() ? ", media is playing" : "")
                .append(outs.length() > 0 ? ", " + outs.toString().trim() : "").append("\n");
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        Network n = cm.getActiveNetwork();
        NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
        String net = nc == null ? "offline" : nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "Wi-Fi"
                : nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "mobile data" : nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ? "ethernet" : "other";
        if (nc != null && !nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) net += " (no internet)";
        r.append("Network: ").append(net).append("\n");
        r.append("Device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append(", Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append("), up ").append(SystemClock.elapsedRealtime() / 3600000).append(" h\n");

        // ---- interpretation
        boolean dark = w.lux.n > 0 && w.lux.mean() < 15;
        if (pose.contains("screen down") && dark) scene.append("The phone is lying face down (light sensor covered). ");
        else if (Boolean.TRUE.equals(near) && dark && !pose.startsWith("lying flat")) scene.append("The phone is probably in a pocket or bag. ");
        else if (pose.startsWith("lying flat") && motion.startsWith("perfectly")) scene.append("The phone is resting on a table or desk; the human may not be touching it. ");
        else if (motion.startsWith("almost") || pose.startsWith("tilted") || pose.startsWith("upright")) scene.append("The phone looks like it is in someone's hand or propped up. ");
        else if (motion.startsWith("strong")) scene.append("The phone is on the move with its owner. ");
        if (screenOn && !locked) scene.append("The screen is on and unlocked — the human is likely looking at it right now. ");
        if (light != null && !pose.contains("screen down") && !Boolean.TRUE.equals(near)) {
            if (dark && (hour >= 21 || hour < 7)) scene.append("It is dark and late — the human may be resting; be gentle with sound. ");
            else if (w.lux.mean() > 3000) scene.append("Bright light — possibly outdoors or by a window. ");
        }
        if (scene.length() == 0) scene.append("No strong cues about the scene.");
        r.append("Interpretation: ").append(scene.toString().trim());

        // ---- russian summary for the on-phone log
        ru.append(new SimpleDateFormat("HH:mm", Locale.US).format(now));
        if (w.lux.n > 0) ru.append(" · ").append(Math.round(w.lux.mean())).append(" лк");
        ru.append(" · ").append(poseRu(pose)).append(" · ").append(motionRu(motion));
        if (bat != null) ru.append(" · 🔋").append(Math.round(100.0 * bat.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) / bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100))).append("%");

        Reading out = new Reading();
        out.report = r.toString();
        out.summaryRu = ru.toString();
        return out;
    }

    private static String poseRu(String p) {
        if (p.contains("screen up")) return "лежит экраном вверх";
        if (p.contains("screen down")) return "лежит экраном вниз";
        if (p.startsWith("upright")) return "вертикально";
        if (p.startsWith("upside")) return "вверх ногами";
        if (p.startsWith("on its side")) return "горизонтально";
        if (p.startsWith("tilted")) return "наклонён";
        return "?";
    }

    private static String motionRu(String m) {
        if (m.startsWith("perfectly")) return "неподвижен";
        if (m.startsWith("almost")) return "почти неподвижен";
        if (m.startsWith("moving")) return "в движении";
        if (m.startsWith("strong")) return "сильное движение";
        return "?";
    }

    static String conditionRu(String c) {
        switch (c) {
            case "motion": return "вы возьмёте телефон";
            case "still": return "телефон положат";
            case "screen_on": return "включится экран";
            case "unlock": return "разблокировка";
            case "near": return "жест над датчиком";
            case "light_change": return "смена освещения";
            case "dark": return "станет темно";
            case "bright": return "станет светло";
        }
        return c;
    }

    // ------------------------------------------------------------ wait_for

    private static final class Live implements SensorEventListener {
        volatile float ax, ay, az, lux = -1, prox = -1, proxMax = 5;
        volatile long accT;
        @Override public void onSensorChanged(SensorEvent e) {
            switch (e.sensor.getType()) {
                case Sensor.TYPE_ACCELEROMETER: ax = e.values[0]; ay = e.values[1]; az = e.values[2]; accT = SystemClock.elapsedRealtime(); break;
                case Sensor.TYPE_LIGHT: lux = e.values[0]; break;
                case Sensor.TYPE_PROXIMITY: prox = e.values[0]; proxMax = e.sensor.getMaximumRange(); break;
            }
        }
        @Override public void onAccuracyChanged(Sensor s, int a) {}
    }

    static String waitFor(Context c, String cond, int timeoutSec) throws Exception {
        SensorManager sm = c.getSystemService(SensorManager.class);
        PowerManager pm = c.getSystemService(PowerManager.class);
        KeyguardManager km = c.getSystemService(KeyguardManager.class);
        HandlerThread ht = new HandlerThread("wait");
        ht.start();
        Live l = new Live();
        Handler h = new Handler(ht.getLooper());
        for (int t : new int[]{Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_LIGHT, Sensor.TYPE_PROXIMITY}) {
            Sensor s = sm.getDefaultSensor(t);
            if (s != null) sm.registerListener(l, s, SensorManager.SENSOR_DELAY_UI, h);
        }
        long t0 = SystemClock.elapsedRealtime();
        long end = t0 + timeoutSec * 1000L;
        try {
            Thread.sleep(600);
            // baselines
            double bx = l.ax, by = l.ay, bz = l.az;
            float baseLux = l.lux;
            boolean screen0 = pm.isInteractive();
            boolean locked0 = km.isKeyguardLocked() || !screen0;
            boolean prox0 = l.prox >= 0 && l.prox < Math.min(l.proxMax, 5f) - 0.01;
            long stillSince = SystemClock.elapsedRealtime();
            double px = bx, py = by, pz = bz;
            while (SystemClock.elapsedRealtime() < end) {
                Thread.sleep(120);
                double x = l.ax, y = l.ay, z = l.az;
                double mag = Math.sqrt(x * x + y * y + z * z);
                double jerk = Math.sqrt((x - px) * (x - px) + (y - py) * (y - py) + (z - pz) * (z - pz));
                px = x; py = y; pz = z;
                double nb = Math.sqrt(bx * bx + by * by + bz * bz);
                double cos = nb * mag == 0 ? 1 : (bx * x + by * y + bz * z) / (nb * mag);
                double tiltDeg = Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, cos))));
                if (jerk > 0.6) stillSince = SystemClock.elapsedRealtime();
                double el = (SystemClock.elapsedRealtime() - t0) / 1000.0;
                String hit = null;
                switch (cond) {
                    case "motion":
                        if (tiltDeg > 20 || jerk > 2.5) hit = "The phone was moved/picked up (tilted " + Math.round(tiltDeg) + "° from where it lay).";
                        break;
                    case "still":
                        if (SystemClock.elapsedRealtime() - stillSince > 4000) hit = "The phone has been still for 4 s (put down).";
                        break;
                    case "screen_on":
                        if (pm.isInteractive()) hit = screen0 ? "The screen was already on." : "The human turned the screen on.";
                        break;
                    case "unlock":
                        boolean lk = km.isKeyguardLocked() || !pm.isInteractive();
                        if (lk) locked0 = true;
                        else hit = locked0 ? "The human unlocked the phone." : "The phone was already unlocked and in use.";
                        break;
                    case "near":
                        boolean nr = l.prox >= 0 && l.prox < Math.min(l.proxMax, 5f) - 0.01;
                        if (nr && !prox0) hit = "Something covered the proximity sensor (hand wave / gesture).";
                        if (!nr) prox0 = false;
                        break;
                    case "light_change":
                        if (baseLux >= 0 && l.lux >= 0) {
                            double ratio = (l.lux + 3) / (baseLux + 3);
                            if (ratio > 3 || ratio < 1 / 3.0) hit = "Lighting changed from " + Math.round(baseLux) + " to " + Math.round(l.lux) + " lux.";
                        }
                        break;
                    case "dark":
                        if (l.lux >= 0 && l.lux < 8) hit = "It became dark (" + f(l.lux, 1) + " lux).";
                        break;
                    case "bright":
                        if (l.lux > 250) hit = "It became bright (" + Math.round(l.lux) + " lux).";
                        break;
                    default:
                        return "Unknown condition '" + cond + "'.";
                }
                if (hit != null) return hit + "\nWaited " + f(el, 1) + " s.";
            }
            return "Timed out after " + timeoutSec + " s; condition '" + cond + "' did not happen.";
        } finally {
            sm.unregisterListener(l);
            ht.quitSafely();
        }
    }
}
