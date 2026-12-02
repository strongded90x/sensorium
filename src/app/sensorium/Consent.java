package app.sensorium;

import android.content.Context;
import android.content.pm.PackageManager;

import java.util.concurrent.TimeUnit;

/** The gate every sensitive sense passes through: Android permission, the human's standing choice, then a live prompt. */
final class Consent {
    private Consent() {}

    /** @return null when allowed, otherwise a message for Claude explaining why not. */
    static String require(Context c, String cap, String permission, String whatEn, String whatRu, String reason, int timeoutSec) {
        return require(c, cap, permission, whatEn, whatRu, reason, timeoutSec, null, null);
    }

    /** @param used if non-null, receives the prompt that was answered (null when no prompt was needed). */
    static String require(Context c, String cap, String permission, String whatEn, String whatRu, String reason, int timeoutSec,
                          String extra, Hub.Pending[] used) {
        if (permission != null && c.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            Hub.I.log(Hub.K_DENIED, "Нет разрешения Android", whatRu + " — откройте Sensorium и выдайте разрешение", null);
            return "The Android permission for " + whatEn + " is not granted on the phone. Ask the human to open the Sensorium app and grant it.";
        }
        int m = Prefs.mode(c, cap);
        if (m == Prefs.DENY) {
            Hub.I.log(Hub.K_DENIED, "Заблокировано настройкой", whatRu + ": «" + reason + "»", null);
            return "The human has switched off " + whatEn + " in Sensorium. Respect that; do not ask them to turn it back on unless it is essential.";
        }
        if (m == Prefs.ALLOW) {
            if (used == null || !Hub.I.uiVisible || extra == null) return null;
            // Allowed without asking, but the app is open: show what is being seen, auto-shoot after a countdown.
            Hub.Pending p = Hub.I.open(Hub.Pending.CONSENT, cap, "Claude смотрит", reason, null, extra + ":auto", 15);
            used[0] = p;
            boolean answered;
            try { answered = p.latch.await(15, TimeUnit.SECONDS); } catch (InterruptedException e) { answered = false; }
            if (!answered) { Hub.I.drop(p); return null; }
            if (!p.granted) {
                Hub.I.log(Hub.K_DENIED, "Отменено в видоискателе", whatRu + ": «" + reason + "»", null);
                return "The human cancelled this shot in the viewfinder. Don't retry it right away.";
            }
            return null;
        }

        Hub.Pending p = Hub.I.open(Hub.Pending.CONSENT, cap, "Claude хочет: " + whatRu, reason, null, extra, timeoutSec);
        if (used != null) used[0] = p;
        Notifier.consent(c, p);
        Signals.buzz(c, new long[]{0, 60, 80, 60});
        boolean answered;
        try {
            answered = p.latch.await(timeoutSec, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            answered = false;
        }
        Notifier.cancel(c, p.id);
        if (!answered) {
            Hub.I.drop(p);
            Hub.I.log(Hub.K_DENIED, "Запрос истёк", whatRu + " — никто не ответил за " + timeoutSec + " с", null);
            return "Nobody answered the consent prompt on the phone within " + timeoutSec + "s (the human may be away). Try again later, or use show_message/get_attention first.";
        }
        if (p.always && p.granted) Prefs.setMode(c, cap, Prefs.ALLOW);
        if (!p.granted) {
            Hub.I.log(Hub.K_DENIED, "Отказано", whatRu + ": «" + reason + "»", null);
            return "The human declined this request (" + whatEn + "). Don't retry it right away.";
        }
        return null;
    }
}
