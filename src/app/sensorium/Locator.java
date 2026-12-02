package app.sensorium;

import android.annotation.SuppressLint;
import android.content.Context;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import android.os.CancellationSignal;
import android.os.SystemClock;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

final class Locator {
    private Locator() {}

    static final class Result {
        String report;
        String summaryRu;
        boolean error;
    }

    private static String f(double v, int d) { return String.format(Locale.US, "%." + d + "f", v); }

    @SuppressLint("MissingPermission")
    static Result locate(Context c, boolean precise) throws Exception {
        Result res = new Result();
        LocationManager lm = c.getSystemService(LocationManager.class);
        if (!lm.isLocationEnabled()) {
            res.report = "Location services are switched off on the phone.";
            res.summaryRu = "геолокация выключена в системе";
            res.error = true;
            return res;
        }
        String prov = null;
        if (lm.getAllProviders().contains(LocationManager.FUSED_PROVIDER) && lm.isProviderEnabled(LocationManager.FUSED_PROVIDER)) prov = LocationManager.FUSED_PROVIDER;
        else if (precise && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) prov = LocationManager.GPS_PROVIDER;
        else if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) prov = LocationManager.NETWORK_PROVIDER;
        else if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) prov = LocationManager.GPS_PROVIDER;

        Location loc = null;
        if (prov != null) {
            CountDownLatch l = new CountDownLatch(1);
            Location[] out = new Location[1];
            CancellationSignal cs = new CancellationSignal();
            lm.getCurrentLocation(prov, cs, Executors.newSingleThreadExecutor(), x -> { out[0] = x; l.countDown(); });
            if (!l.await(25, TimeUnit.SECONDS)) cs.cancel();
            loc = out[0];
        }
        boolean stale = false;
        if (loc == null) {
            for (String p : lm.getProviders(true)) {
                Location x = lm.getLastKnownLocation(p);
                if (x != null && (loc == null || x.getElapsedRealtimeNanos() > loc.getElapsedRealtimeNanos())) loc = x;
            }
            stale = loc != null;
        }
        if (loc == null) {
            res.report = "Could not get a location fix (no signal, indoors, or providers unavailable).";
            res.summaryRu = "не удалось определить";
            res.error = true;
            return res;
        }
        long ageS = (SystemClock.elapsedRealtimeNanos() - loc.getElapsedRealtimeNanos()) / 1_000_000_000L;
        StringBuilder r = new StringBuilder();
        r.append("Location: ").append(f(loc.getLatitude(), 6)).append(", ").append(f(loc.getLongitude(), 6));
        if (loc.hasAccuracy()) r.append(" (±").append(Math.round(loc.getAccuracy())).append(" m)");
        r.append(", provider ").append(loc.getProvider()).append(", fix age ").append(ageS).append(" s").append(stale ? " (last known, not fresh)" : "").append("\n");
        if (loc.hasAltitude()) r.append("Altitude: ").append(Math.round(loc.getAltitude())).append(" m\n");
        if (loc.hasSpeed() && loc.getSpeed() > 0.3) r.append("Moving at ").append(f(loc.getSpeed() * 3.6, 1)).append(" km/h")
                .append(loc.hasBearing() ? " heading " + Math.round(loc.getBearing()) + "° (" + Sensors.cardinal(loc.getBearing()) + ")" : "").append("\n");
        r.append("Map: https://www.openstreetmap.org/?mlat=").append(f(loc.getLatitude(), 6)).append("&mlon=").append(f(loc.getLongitude(), 6)).append("#map=17/")
                .append(f(loc.getLatitude(), 6)).append("/").append(f(loc.getLongitude(), 6)).append("\n");

        String addr = null;
        if (Geocoder.isPresent()) {
            CountDownLatch g = new CountDownLatch(1);
            String[] a = new String[1];
            try {
                new Geocoder(c, Locale.getDefault()).getFromLocation(loc.getLatitude(), loc.getLongitude(), 1, new Geocoder.GeocodeListener() {
                    @Override public void onGeocode(List<Address> list) {
                        if (!list.isEmpty()) {
                            Address ad = list.get(0);
                            a[0] = ad.getMaxAddressLineIndex() >= 0 ? ad.getAddressLine(0) : (ad.getLocality() + ", " + ad.getCountryName());
                        }
                        g.countDown();
                    }
                    @Override public void onError(String e) { g.countDown(); }
                });
                g.await(8, TimeUnit.SECONDS);
            } catch (Exception ignored) {}
            addr = a[0];
        }
        if (addr != null) r.append("Address (approximate): ").append(addr).append("\n");
        r.append("Treat this as private; mention it only as needed for the task.");
        res.report = r.toString();
        res.summaryRu = (addr != null ? addr : f(loc.getLatitude(), 4) + ", " + f(loc.getLongitude(), 4))
                + (loc.hasAccuracy() ? " (±" + Math.round(loc.getAccuracy()) + " м)" : "");
        return res;
    }
}
