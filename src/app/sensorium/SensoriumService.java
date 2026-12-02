package app.sensorium;

import android.Manifest;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

/** Foreground service that keeps the loopback MCP server alive while the app is in the background. */
public class SensoriumService extends Service {
    static final String ACTION_STOP = "app.sensorium.STOP";
    private McpServer server;
    private final Runnable statusUpdater = this::updateNotification;
    private String lastText = "";

    @Override public void onCreate() {
        super.onCreate();
        Notifier.channels(this);
        Hub.I.addListener(statusUpdater);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!goForeground()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (server == null) {
            server = new McpServer(this);
            server.start();
        }
        return START_STICKY;
    }

    private boolean granted(String p) { return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }

    private boolean goForeground() {
        int types = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
        if (granted(Manifest.permission.CAMERA)) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
        if (granted(Manifest.permission.RECORD_AUDIO)) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        if (granted(Manifest.permission.ACCESS_COARSE_LOCATION)) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
        try {
            startForeground(Notifier.SERVICE_ID, Notifier.service(this, statusText()), types);
            return true;
        } catch (Exception e) {
            try {
                // e.g. restarted from the background, where camera/mic types are not allowed
                startForeground(Notifier.SERVICE_ID, Notifier.service(this, statusText()), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                return true;
            } catch (Exception e2) {
                Hub.I.serverError = "cannot start foreground service: " + e2.getMessage();
                Hub.I.changed();
                return false;
            }
        }
    }

    private String statusText() {
        Hub h = Hub.I;
        int p = h.pendingCount();
        if (p > 0) return "Ждёт вашего ответа: " + p;
        if (h.busy > 0) return "Claude воспринимает…";
        if (h.client != null) return "Подключён: " + h.client + " · запросов " + h.requests;
        return "Ожидает подключения по USB (adb forward)";
    }

    private void updateNotification() {
        String t = statusText();
        if (t.equals(lastText)) return;
        lastText = t;
        Notifier.updateService(this, t);
    }

    @Override public void onDestroy() {
        Hub.I.removeListener(statusUpdater);
        if (server != null) server.stop();
        server = null;
        Voice.shutdown();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
