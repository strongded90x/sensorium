package app.sensorium;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;

/** Process-wide state shared by the MCP server (worker threads) and the UI (main thread). */
public final class Hub {
    public static final Hub I = new Hub();

    public static final int K_INFO = 0, K_SENSE = 1, K_SIGHT = 2, K_SOUND = 3, K_PLACE = 4,
            K_HUMAN = 5, K_VOICE = 6, K_DENIED = 7, K_MESSAGE = 8, K_ERROR = 9, K_WAIT = 10;

    public static final class Entry {
        public final long time = System.currentTimeMillis();
        public final int kind;
        public final String title;
        public final String text;
        public final Bitmap thumb;

        Entry(int kind, String title, String text, Bitmap thumb) {
            this.kind = kind; this.title = title; this.text = text; this.thumb = thumb;
        }
    }

    public static final class Pending {
        public static final int CONSENT = 1, QUESTION = 2;
        public final int id;
        public final int type;
        public final String cap;
        public final String title;
        public final String body;
        public final String[] options;
        /** Free-form detail for the UI, e.g. "front" / "back" for camera requests. */
        public final String extra;
        public final long created = System.currentTimeMillis();
        public final long deadline;
        final CountDownLatch latch = new CountDownLatch(1);
        volatile boolean granted;
        volatile boolean always;
        volatile String answer;
        /** Set when the human shot the frame themselves from the in-app viewfinder. */
        volatile byte[] image;
        volatile int imageW, imageH;
        volatile boolean imageFront;

        Pending(int id, int type, String cap, String title, String body, String[] options, String extra, int timeoutSec) {
            this.id = id; this.type = type; this.cap = cap; this.title = title; this.body = body;
            this.options = options; this.extra = extra; this.deadline = created + timeoutSec * 1000L;
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Entry> log = new ArrayList<>();
    private final List<Pending> pending = new ArrayList<>();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private int nextId = 1;

    /** True while MainActivity is in the foreground (so a viewfinder can be shown). */
    public volatile boolean uiVisible;
    public volatile boolean serverUp;
    public volatile String serverError;
    public volatile String client;
    public volatile long lastRequest;
    public volatile int requests;
    public volatile int busy;
    public volatile long pulseAt;
    public volatile int pulseKind;

    private Hub() {}

    public synchronized List<Entry> logSnapshot() { return new ArrayList<>(log); }
    public synchronized List<Pending> pendingSnapshot() { return new ArrayList<>(pending); }
    public synchronized int pendingCount() { return pending.size(); }

    public void log(int kind, String title, String text, Bitmap thumb) {
        synchronized (this) {
            log.add(0, new Entry(kind, title, text, thumb));
            while (log.size() > 150) log.remove(log.size() - 1);
        }
        pulse(kind);
        changed();
    }

    public void pulse(int kind) {
        pulseAt = System.currentTimeMillis();
        pulseKind = kind;
    }

    public Pending open(int type, String cap, String title, String body, String[] options, String extra, int timeoutSec) {
        Pending p;
        synchronized (this) {
            p = new Pending(nextId++, type, cap, title, body, options, extra, timeoutSec);
            pending.add(p);
        }
        pulse(type == Pending.QUESTION ? K_HUMAN : K_INFO);
        changed();
        return p;
    }

    public synchronized Pending find(int id) {
        for (Pending p : pending) if (p.id == id) return p;
        return null;
    }

    public void resolve(int id, boolean granted, String answer, boolean always) {
        Pending p;
        synchronized (this) {
            p = null;
            for (Pending q : pending) if (q.id == id) { p = q; break; }
            if (p == null) return;
            pending.remove(p);
        }
        p.granted = granted;
        p.answer = answer;
        p.always = always;
        p.latch.countDown();
        changed();
    }

    public void drop(Pending p) {
        synchronized (this) { pending.remove(p); }
        changed();
    }

    public void addListener(Runnable r) { listeners.add(r); }
    public void removeListener(Runnable r) { listeners.remove(r); }

    public void changed() {
        main.post(() -> { for (Runnable r : listeners) r.run(); });
    }
}
