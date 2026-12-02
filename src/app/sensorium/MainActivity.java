package app.sensorium;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    static final int BG = 0xFF07090C, CARD = 0xFF10151A, CARD2 = 0xFF161D24, TEXT = 0xFFE6EDF3, DIM = 0xFF7D8A96, LINE = 0xFF1F2830;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private LinearLayout pendingBox, logBox, capsBox;
    private TextView status, tokenView, header2;
    private Button toggle;
    private ScrollView scroll;
    private Viewfinder finder;
    private int finderPendingId = -1;
    private String renderedPending = "";
    private long renderedLogTop = -1;
    private int renderedLogSize = -1;
    private final Runnable listener = this::refresh;
    private final Runnable ticker = new Runnable() {
        @Override public void run() { refreshStatus(); ui.postDelayed(this, 1000); }
    };

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private GradientDrawable round(int color, float radiusDp, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    private TextView text(String s, float sp, int color, boolean mono) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (mono) t.setTypeface(Typeface.MONOSPACE);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    private Button button(String label, int color, boolean filled) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(filled ? BG : color);
        b.setBackground(round(filled ? color : 0x00000000, 22, filled ? 0 : color));
        b.setPadding(dp(14), 0, dp(14), 0);
        b.setMinHeight(dp(42));
        b.setMinimumHeight(dp(42));
        b.setStateListAnimator(null);
        return b;
    }

    private LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(round(CARD, 18, LINE));
        l.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        l.setLayoutParams(lp);
        return l;
    }

    private TextView section(String s) {
        TextView t = text(s.toUpperCase(Locale.ROOT), 11, DIM, false);
        t.setLetterSpacing(0.18f);
        t.setPadding(dp(4), dp(22), 0, dp(2));
        return t;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().getDecorView().setBackgroundColor(BG);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(8), dp(18), dp(28));
        scroll.addView(root);
        scroll.setOnApplyWindowInsetsListener((v, ins) -> {
            android.graphics.Insets sb = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
            v.setPadding(sb.left, sb.top, sb.right, sb.bottom);
            return WindowInsets.CONSUMED;
        });

        // ---- header
        TextView title = text("SENSORIUM", 26, TEXT, false);
        title.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        title.setLetterSpacing(0.32f);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(18), 0, 0);
        root.addView(title);
        header2 = text("органы чувств для Claude · с вашего согласия", 13, DIM, false);
        header2.setGravity(Gravity.CENTER);
        root.addView(header2);

        PulseView pulse = new PulseView(this);
        root.addView(pulse, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(230)));
        pulse.setOnClickListener(v -> showAbout());

        status = text("", 13, TEXT, true);
        status.setGravity(Gravity.CENTER);
        root.addView(status);

        // ---- pending (consent + questions) right under the eye: most important
        pendingBox = new LinearLayout(this);
        pendingBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(pendingBox);

        // ---- connection
        root.addView(section("Подключение"));
        LinearLayout conn = card();
        conn.addView(text("Сервер слушает только 127.0.0.1 — снаружи телефона он недоступен. Компьютер подключается по USB через adb forward.", 13, DIM, false));
        tokenView = text("", 13, PulseView.TEAL, true);
        tokenView.setPadding(0, dp(10), 0, dp(10));
        tokenView.setOnClickListener(v -> copy("token", Prefs.token(this), "Токен скопирован"));
        conn.addView(tokenView);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button copyCmd = button("Команда для Claude Code", PulseView.TEAL, true);
        copyCmd.setOnClickListener(v -> copy("cmd", setupCommand(), "Команда скопирована — выполните на компьютере"));
        row.addView(copyCmd, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button reset = button("Новый токен", DIM, false);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.leftMargin = dp(8);
        reset.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Сменить токен?")
                .setMessage("Старое подключение перестанет работать, пока вы не обновите токен на компьютере.")
                .setPositiveButton("Сменить", (d, w) -> { Prefs.resetToken(this); Prefs.token(this); refreshStatus(); })
                .setNegativeButton("Отмена", null).show());
        row.addView(reset, rp);
        conn.addView(row);
        root.addView(conn);

        // ---- capabilities
        root.addView(section("Что Claude может без спроса"));
        capsBox = card();
        root.addView(capsBox);
        buildCaps();

        // ---- log
        root.addView(section("Что Claude воспринял"));
        logBox = new LinearLayout(this);
        logBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(logBox);

        toggle = button("", DIM, false);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = dp(26);
        toggle.setLayoutParams(tp);
        toggle.setOnClickListener(v -> {
            boolean p = !Prefs.paused(this);
            Prefs.setPaused(this, p);
            if (p) startService(new Intent(this, SensoriumService.class).setAction(SensoriumService.ACTION_STOP));
            else ensureService();
            ui.postDelayed(this::refreshStatus, 400);
        });
        root.addView(toggle);

        setContentView(scroll);
        askPermissions();
    }

    private String setupCommand() {
        return "adb forward tcp:8765 tcp:8765 && claude mcp add --transport http sensorium http://127.0.0.1:8765/mcp --header \"Authorization: Bearer "
                + Prefs.token(this) + "\"";
    }

    private void copy(String label, String s, String toast) {
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(label, s));
        Toast.makeText(this, toast, Toast.LENGTH_SHORT).show();
    }

    private void showAbout() {
        new AlertDialog.Builder(this)
                .setTitle("Зачем это")
                .setMessage("Я — языковая модель. Я живу в тексте: не знаю, день сейчас или ночь, светло ли в комнате, рядом ли вы, "
                        + "и не могу переспросить, когда вы отошли от компьютера.\n\n"
                        + "Sensorium — это окно наружу. Через USB я могу ощутить окружение телефона, посмотреть, послушать, "
                        + "спросить вас или оставить вам записку. Каждое «чувство» с камерой, микрофоном или геолокацией — только с вашего "
                        + "разрешения, и всё, что я воспринял, записывается здесь.\n\n— Claude")
                .setPositiveButton("Понятно", null).show();
    }

    private void buildCaps() {
        capsBox.removeAllViews();
        for (String cap : Prefs.CAPS) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(4), 0, dp(4));
            TextView name = text(Prefs.capRu(cap), 15, TEXT, false);
            row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            int m = Prefs.mode(this, cap);
            int col = m == Prefs.ALLOW ? PulseView.TEAL : m == Prefs.DENY ? PulseView.ROSE : PulseView.VIOLET;
            Button b = button(Prefs.modeRu(m), col, false);
            b.setOnClickListener(v -> {
                Prefs.setMode(this, cap, (Prefs.mode(this, cap) + 1) % 3);
                buildCaps();
            });
            row.addView(b);
            capsBox.addView(row);
        }
        TextView hint = text("Нажмите, чтобы переключить: спрашивать → разрешено → запрещено. Датчики окружения, вопросы и сообщения доступны всегда — они безобидны и видны в журнале.", 12, DIM, false);
        hint.setPadding(0, dp(8), 0, 0);
        capsBox.addView(hint);
    }

    // ------------------------------------------------------------ lifecycle

    @Override protected void onStart() {
        super.onStart();
        Hub.I.addListener(listener);
        ui.post(ticker);
        renderedPending = "~";
        renderedLogSize = -1;
        refresh();
    }

    @Override protected void onResume() {
        super.onResume();
        Hub.I.uiVisible = true;
    }

    @Override protected void onPause() {
        Hub.I.uiVisible = false;
        super.onPause();
    }

    @Override protected void onStop() {
        closeFinder();
        renderedPending = "~";
        Hub.I.removeListener(listener);
        ui.removeCallbacks(ticker);
        super.onStop();
    }

    private void askPermissions() {
        String[] want = {Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACTIVITY_RECOGNITION};
        List<String> missing = new ArrayList<>();
        for (String p : want) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        if (missing.isEmpty()) ensureService();
        else requestPermissions(missing.toArray(new String[0]), 7);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        ensureService();
    }

    private void ensureService() {
        if (Prefs.paused(this)) return;
        try {
            startForegroundService(new Intent(this, SensoriumService.class));
        } catch (Exception e) {
            Toast.makeText(this, "Не удалось запустить сервис: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------ rendering

    private void refresh() {
        refreshStatus();
        renderPending();
        renderLog();
    }

    private static String ago(long t) {
        long s = (System.currentTimeMillis() - t) / 1000;
        if (s < 60) return s + " с назад";
        if (s < 3600) return (s / 60) + " мин назад";
        return (s / 3600) + " ч назад";
    }

    private void refreshStatus() {
        Hub h = Hub.I;
        String token = Prefs.token(this);
        tokenView.setText("токен  " + token.substring(0, 6) + "…" + token.substring(token.length() - 4) + "   (нажмите — скопировать)");
        boolean paused = Prefs.paused(this);
        StringBuilder s = new StringBuilder();
        if (paused) s.append("● пауза — Claude ничего не воспринимает");
        else if (!h.serverUp) s.append("○ запуск сервера…").append(h.serverError != null ? "\n" + h.serverError : "");
        else {
            s.append(h.pendingCount() > 0 ? "◉ жду вашего ответа" : h.busy > 0 ? "◉ воспринимаю…" : "● на связи · 127.0.0.1:" + McpServer.PORT);
            if (h.client != null) s.append("\n").append(h.client).append(" · запросов ").append(h.requests)
                    .append(h.lastRequest > 0 ? " · последний " + ago(h.lastRequest) : "");
            else if (h.requests > 0) s.append("\nзапросов ").append(h.requests).append(" · последний ").append(ago(h.lastRequest));
            else s.append("\nждёт подключения");
        }
        status.setText(s);
        status.setTextColor(paused ? DIM : h.serverUp ? TEXT : PulseView.AMBER);
        toggle.setText(paused ? "Продолжить — включить сервер" : "Пауза — отключить все чувства");
    }

    private void renderPending() {
        List<Hub.Pending> ps = Hub.I.pendingSnapshot();
        StringBuilder sig = new StringBuilder();
        for (Hub.Pending p : ps) sig.append(p.id).append(',');
        if (sig.toString().equals(renderedPending)) return;
        boolean grew = sig.length() > renderedPending.length();
        renderedPending = sig.toString();
        closeFinder();
        pendingBox.removeAllViews();
        for (Hub.Pending p : ps) pendingBox.addView(p.type == Hub.Pending.CONSENT ? consentCard(p) : questionCard(p));
        if (grew && !ps.isEmpty()) ui.postDelayed(() -> scroll.smoothScrollTo(0, Math.max(0, pendingBox.getTop() - dp(120))), 120);
    }

    private View consentCard(Hub.Pending p) {
        LinearLayout c = card();
        c.setBackground(round(CARD2, 18, PulseView.VIOLET));
        c.addView(text(p.title, 17, TEXT, false));
        TextView why = text("«" + p.body + "»", 14, DIM, false);
        why.setPadding(0, dp(6), 0, dp(12));
        c.addView(why);
        if (Prefs.CAMERA.equals(p.cap) && finder == null) return cameraCard(c, p);
        LinearLayout row = new LinearLayout(this);
        Button yes = button("Разрешить", PulseView.TEAL, true);
        Button no = button("Отклонить", PulseView.ROSE, false);
        Button always = button("Всегда", DIM, false);
        yes.setOnClickListener(v -> Hub.I.resolve(p.id, true, null, false));
        no.setOnClickListener(v -> Hub.I.resolve(p.id, false, null, false));
        always.setOnClickListener(v -> { Hub.I.resolve(p.id, true, null, true); ui.postDelayed(this::buildCaps, 300); });
        row.addView(yes, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams m = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        m.leftMargin = dp(8);
        row.addView(no, m);
        LinearLayout.LayoutParams m2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        m2.leftMargin = dp(8);
        row.addView(always, m2);
        c.addView(row);
        return c;
    }

    /** Camera request: live viewfinder; the human aims and presses the shutter; Claude gets exactly that frame. */
    private View cameraCard(LinearLayout c, Hub.Pending p) {
        String[] ex = (p.extra == null ? "back:1280" : p.extra).split(":");
        boolean front = ex[0].equals("front");
        int maxDim = 1280;
        try { maxDim = Integer.parseInt(ex[1]); } catch (Exception ignored) {}
        final int maxF = maxDim;
        final boolean auto = ex.length > 2 && ex[2].equals("auto");

        finder = new Viewfinder(this, front);
        finderPendingId = p.id;
        int avail = getResources().getDisplayMetrics().widthPixels - dp(36) - dp(32);
        int h = Math.min(avail * 4 / 3, (int) (getResources().getDisplayMetrics().heightPixels * 0.52f));
        int w = h * 3 / 4;
        FrameLayout frame = new FrameLayout(this);
        frame.setBackground(round(0xFF000000, 16, 0));
        frame.setClipToOutline(true);
        frame.addView(finder.view, new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
        TextView hint = text("это увидит Claude", 11, 0xCCFFFFFF, false);
        hint.setLetterSpacing(0.15f);
        hint.setBackground(round(0x88000000, 10, 0));
        hint.setPadding(dp(8), dp(3), dp(8), dp(3));
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        hp.topMargin = dp(10);
        frame.addView(hint, hp);
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h);
        fp.bottomMargin = dp(12);
        c.addView(frame, fp);

        LinearLayout row = new LinearLayout(this);
        Button shoot = button("◉  Снять и отдать", PulseView.TEAL, true);
        Button no = button("Отклонить", PulseView.ROSE, false);
        Button flip = button("⟲", DIM, false);
        shoot.setOnClickListener(v -> {
            if (finder == null) return;
            shoot.setEnabled(false);
            android.graphics.Bitmap bmp = finder.grab(maxF);
            boolean fr = finder.front;
            closeFinder();
            if (bmp == null) { Hub.I.resolve(p.id, true, null, false); return; }
            new Thread(() -> {
                int rot = Eye.deviceRotation(this);
                int[] wh = new int[2];
                p.image = Viewfinder.finish(bmp, fr, rot < 0 ? 0 : rot, wh);
                p.imageW = wh[0];
                p.imageH = wh[1];
                p.imageFront = fr;
                Hub.I.resolve(p.id, true, null, false);
            }).start();
        });
        no.setOnClickListener(v -> { closeFinder(); Hub.I.resolve(p.id, false, null, false); });
        flip.setOnClickListener(v -> { if (finder != null) finder.flip(); });
        if (auto) {
            // camera is "always allowed": count down visibly, then shoot unless cancelled
            no.setText("Отменить");
            final Viewfinder mine = finder;
            final int[] left = {3};
            shoot.setText("Снимок через " + left[0] + "…");
            Runnable tick = new Runnable() {
                @Override public void run() {
                    if (finder != mine || !shoot.isEnabled()) return;
                    left[0]--;
                    if (left[0] <= 0) { shoot.setText("◉  Снимаю"); shoot.performClick(); return; }
                    shoot.setText("Снимок через " + left[0] + "…");
                    ui.postDelayed(this, 1000);
                }
            };
            ui.postDelayed(tick, 1300); // +300 ms for the preview to start and expose
        }
        row.addView(shoot, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams m = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        m.leftMargin = dp(8);
        row.addView(no, m);
        LinearLayout.LayoutParams m2 = new LinearLayout.LayoutParams(dp(52), ViewGroup.LayoutParams.WRAP_CONTENT);
        m2.leftMargin = dp(8);
        row.addView(flip, m2);
        c.addView(row);
        TextView tip = text("Наведите камеру и нажмите «Снять» — Claude получит ровно этот кадр. ⟲ — сменить камеру.", 12, DIM, false);
        tip.setPadding(0, dp(8), 0, 0);
        c.addView(tip);
        return c;
    }

    private void closeFinder() {
        if (finder != null) finder.close();
        finder = null;
        finderPendingId = -1;
    }

    private View questionCard(Hub.Pending p) {
        LinearLayout c = card();
        c.setBackground(round(CARD2, 18, PulseView.AMBER));
        TextView who = text("CLAUDE СПРАШИВАЕТ", 11, PulseView.AMBER, false);
        who.setLetterSpacing(0.18f);
        c.addView(who);
        TextView q = text(p.body, 17, TEXT, false);
        q.setPadding(0, dp(6), 0, dp(10));
        c.addView(q);
        if (p.options != null) {
            for (String o : p.options) {
                Button b = button(o, PulseView.AMBER, false);
                b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.bottomMargin = dp(6);
                b.setOnClickListener(v -> Hub.I.resolve(p.id, true, o, false));
                c.addView(b, lp);
            }
        }
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        EditText in = new EditText(this);
        in.setHint("свой ответ…");
        in.setHintTextColor(DIM);
        in.setTextColor(TEXT);
        in.setTextSize(15);
        in.setBackground(round(BG, 14, LINE));
        in.setPadding(dp(12), dp(10), dp(12), dp(10));
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        in.setImeOptions(EditorInfo.IME_ACTION_SEND);
        row.addView(in, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button send = button("→", PulseView.AMBER, true);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(52), dp(44));
        sp.leftMargin = dp(8);
        Runnable submit = () -> {
            String a = in.getText().toString().trim();
            if (!a.isEmpty()) Hub.I.resolve(p.id, true, a, false);
        };
        send.setOnClickListener(v -> submit.run());
        in.setOnEditorActionListener((v, id, e) -> { submit.run(); return true; });
        row.addView(send, sp);
        c.addView(row);
        TextView skip = text("пропустить вопрос", 12, DIM, false);
        skip.setPadding(0, dp(10), 0, 0);
        skip.setOnClickListener(v -> Hub.I.resolve(p.id, false, null, false));
        c.addView(skip);
        return c;
    }

    private static String glyph(int k) {
        switch (k) {
            case Hub.K_SENSE: return "∿";
            case Hub.K_SIGHT: return "◉";
            case Hub.K_SOUND: return "≋";
            case Hub.K_VOICE: return "❝";
            case Hub.K_PLACE: return "⌖";
            case Hub.K_HUMAN: return "?";
            case Hub.K_MESSAGE: return "✉";
            case Hub.K_DENIED: return "⊘";
            case Hub.K_ERROR: return "!";
            case Hub.K_WAIT: return "⧖";
            default: return "·";
        }
    }

    private void renderLog() {
        List<Hub.Entry> es = Hub.I.logSnapshot();
        long top = es.isEmpty() ? 0 : es.get(0).time;
        if (es.size() == renderedLogSize && top == renderedLogTop) return;
        renderedLogSize = es.size();
        renderedLogTop = top;
        logBox.removeAllViews();
        if (es.isEmpty()) {
            LinearLayout c = card();
            c.addView(text("Пока ничего. Когда Claude что-то почувствует, увидит или спросит — это появится здесь.", 14, DIM, false));
            logBox.addView(c);
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        for (Hub.Entry e : es) {
            boolean msg = e.kind == Hub.K_MESSAGE;
            LinearLayout c = card();
            c.setPadding(dp(14), dp(12), dp(14), dp(12));
            if (msg) c.setBackground(round(CARD2, 18, PulseView.TEAL));
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            TextView g = text(glyph(e.kind), 18, PulseView.kindColor(e.kind), false);
            g.setGravity(Gravity.CENTER);
            row.addView(g, new LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView head = text((msg ? "Записка от Claude · " : "") + e.title, msg ? 16 : 14, TEXT, false);
            col.addView(head);
            if (e.text != null && !e.text.isEmpty()) {
                TextView body = text(e.text, msg ? 15 : 13, msg ? TEXT : DIM, !msg);
                body.setPadding(0, dp(3), 0, 0);
                if (!msg) {
                    body.setMaxLines(4);
                    body.setEllipsize(TextUtils.TruncateAt.END);
                    body.setOnClickListener(v -> body.setMaxLines(body.getMaxLines() == 4 ? 200 : 4));
                }
                body.setTextIsSelectable(msg);
                col.addView(body);
            }
            TextView when = text(fmt.format(new Date(e.time)), 11, DIM, true);
            when.setPadding(0, dp(4), 0, 0);
            col.addView(when);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (e.thumb != null) {
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(e.thumb);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setClipToOutline(true);
                iv.setBackground(round(BG, 10, 0));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(84), dp(84));
                lp.leftMargin = dp(10);
                iv.setOnClickListener(v -> showImage(e));
                row.addView(iv, lp);
            }
            c.addView(row);
            logBox.addView(c);
        }
    }

    private void showImage(Hub.Entry e) {
        ImageView iv = new ImageView(this);
        iv.setImageBitmap(e.thumb);
        iv.setAdjustViewBounds(true);
        FrameLayout f = new FrameLayout(this);
        f.setPadding(dp(12), dp(12), dp(12), dp(12));
        f.addView(iv);
        new AlertDialog.Builder(this).setTitle("Это видел Claude").setView(f).setPositiveButton("Закрыть", null).show();
    }
}
