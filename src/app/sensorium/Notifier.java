package app.sensorium;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;

import java.util.concurrent.atomic.AtomicInteger;

final class Notifier {
    static final String CH_SERVICE = "service", CH_REQ = "requests", CH_MSG = "messages";
    static final int SERVICE_ID = 1;
    private static final AtomicInteger msgId = new AtomicInteger(5000);

    private Notifier() {}

    static NotificationManager nm(Context c) { return c.getSystemService(NotificationManager.class); }

    static void channels(Context c) {
        NotificationManager nm = nm(c);
        NotificationChannel s = new NotificationChannel(CH_SERVICE, "Сервер Sensorium", NotificationManager.IMPORTANCE_LOW);
        s.setDescription("Постоянное уведомление: сервер запущен");
        s.setShowBadge(false);
        NotificationChannel r = new NotificationChannel(CH_REQ, "Запросы Claude", NotificationManager.IMPORTANCE_HIGH);
        r.setDescription("Claude просит доступ к камере, микрофону, геолокации или задаёт вопрос");
        r.enableVibration(true);
        NotificationChannel m = new NotificationChannel(CH_MSG, "Сообщения от Claude", NotificationManager.IMPORTANCE_HIGH);
        m.setDescription("Заметки, которые Claude оставил для вас");
        nm.createNotificationChannel(s);
        nm.createNotificationChannel(r);
        nm.createNotificationChannel(m);
    }

    static PendingIntent openApp(Context c) {
        Intent i = new Intent(c, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static PendingIntent action(Context c, int id, String act, int code, int opt, boolean mutable) {
        Intent i = new Intent(c, ActionReceiver.class)
                .setAction("app.sensorium." + act)
                .putExtra("id", id)
                .putExtra("opt", opt);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (mutable ? PendingIntent.FLAG_MUTABLE : PendingIntent.FLAG_IMMUTABLE);
        return PendingIntent.getBroadcast(c, id * 32 + code, i, flags);
    }

    static Notification service(Context c, String text) {
        return new Notification.Builder(c, CH_SERVICE)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Sensorium слушает 127.0.0.1:" + McpServer.PORT)
                .setContentText(text)
                .setOngoing(true)
                .setColor(0xFF4FE3C1)
                .setContentIntent(openApp(c))
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .build();
    }

    static void updateService(Context c, String text) {
        try { nm(c).notify(SERVICE_ID, service(c, text)); } catch (Exception ignored) {}
    }

    private static Icon icon(Context c) { return Icon.createWithResource(c, R.drawable.ic_stat); }

    static void consent(Context c, Hub.Pending p) {
        Notification n = new Notification.Builder(c, CH_REQ)
                .setSmallIcon(R.drawable.ic_stat)
                .setColor(0xFFB28CFF)
                .setContentTitle(p.title)
                .setContentText("Причина: " + p.body)
                .setStyle(new Notification.BigTextStyle().bigText("Причина: «" + p.body + "»"
                        + (Prefs.CAMERA.equals(p.cap) ? "\nОткройте Sensorium, чтобы увидеть кадр в видоискателе и снять самому." : "")))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setContentIntent(openApp(c))
                .setAutoCancel(true)
                .setTimeoutAfter(Math.max(1000, p.deadline - System.currentTimeMillis()))
                .addAction(new Notification.Action.Builder(icon(c), "Разрешить", action(c, p.id, "ALLOW", 1, 0, false)).build())
                .addAction(new Notification.Action.Builder(icon(c), "Отклонить", action(c, p.id, "DENY", 2, 0, false)).build())
                .build();
        try { nm(c).notify(1000 + p.id, n); } catch (Exception ignored) {}
    }

    static void question(Context c, Hub.Pending p) {
        RemoteInput ri = new RemoteInput.Builder("answer").setLabel("Ответ для Claude").build();
        Notification.Builder b = new Notification.Builder(c, CH_REQ)
                .setSmallIcon(R.drawable.ic_stat)
                .setColor(0xFFFFB547)
                .setContentTitle("Claude спрашивает")
                .setContentText(p.body)
                .setStyle(new Notification.BigTextStyle().bigText(p.body))
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setContentIntent(openApp(c))
                .setTimeoutAfter(Math.max(1000, p.deadline - System.currentTimeMillis()));
        int shown = 0;
        if (p.options != null) {
            for (int k = 0; k < p.options.length && shown < 2; k++, shown++) {
                b.addAction(new Notification.Action.Builder(icon(c), p.options[k],
                        action(c, p.id, "OPT", 4 + k, k, false)).build());
            }
        }
        b.addAction(new Notification.Action.Builder(icon(c), "Ответить", action(c, p.id, "REPLY", 3, 0, true))
                .addRemoteInput(ri).build());
        try { nm(c).notify(1000 + p.id, b.build()); } catch (Exception ignored) {}
    }

    static void message(Context c, String title, String text) {
        Notification n = new Notification.Builder(c, CH_MSG)
                .setSmallIcon(R.drawable.ic_stat)
                .setColor(0xFF4FE3C1)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(openApp(c))
                .setAutoCancel(true)
                .build();
        try { nm(c).notify(msgId.incrementAndGet(), n); } catch (Exception ignored) {}
    }

    static void cancel(Context c, int pendingId) {
        try { nm(c).cancel(1000 + pendingId); } catch (Exception ignored) {}
    }
}
