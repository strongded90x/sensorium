package app.sensorium;

import android.content.Context;
import android.os.PowerManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A tiny MCP server (Streamable HTTP transport, JSON responses, stateless) bound to the
 * phone's loopback interface only. The computer reaches it through `adb forward`, i.e. over USB.
 */
final class McpServer {
    static final int PORT = 8765;
    static final String VERSION = "1.0.0";
    private static final String[] PROTOCOLS = {"2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05"};

    private final Context ctx;
    private final Tools tools;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private volatile ServerSocket ss;
    private volatile boolean running;

    McpServer(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.tools = new Tools(this.ctx);
    }

    void start() {
        running = true;
        Thread t = new Thread(this::loop, "mcp-accept");
        t.setDaemon(true);
        t.start();
    }

    void stop() {
        running = false;
        try { if (ss != null) ss.close(); } catch (IOException ignored) {}
        pool.shutdownNow();
        Hub.I.serverUp = false;
        Hub.I.changed();
    }

    private void loop() {
        int attempt = 0;
        while (running) {
            try {
                ServerSocket s = new ServerSocket();
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), PORT), 32);
                ss = s;
                Hub.I.serverUp = true;
                Hub.I.serverError = null;
                Hub.I.changed();
                attempt = 0;
                while (running) {
                    Socket c = s.accept();
                    pool.execute(() -> handle(c));
                }
            } catch (Exception e) {
                Hub.I.serverUp = false;
                Hub.I.serverError = e.getClass().getSimpleName() + ": " + e.getMessage();
                Hub.I.changed();
                if (!running) return;
                try { Thread.sleep(Math.min(10000, 500L << Math.min(attempt++, 5))); } catch (InterruptedException ie) { return; }
            }
        }
    }

    // ---------------------------------------------------------------- HTTP

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(128);
        int ch;
        while ((ch = in.read()) != -1) {
            if (ch == '\n') break;
            if (ch != '\r') b.write(ch);
            if (b.size() > 16384) throw new IOException("line too long");
        }
        if (ch == -1 && b.size() == 0) return null;
        return b.toString("ISO-8859-1");
    }

    private void handle(Socket sock) {
        try (Socket s = sock) {
            s.setSoTimeout(60000);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            String req = readLine(in);
            if (req == null) return;
            String[] parts = req.split(" ");
            if (parts.length < 2) { send(out, 400, "text/plain", "bad request", null); return; }
            String method = parts[0];
            String path = parts[1];
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);
            Map<String, String> h = new HashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int c = line.indexOf(':');
                if (c > 0) h.put(line.substring(0, c).trim().toLowerCase(Locale.ROOT), line.substring(c + 1).trim());
            }
            int len = 0;
            try { len = Integer.parseInt(h.getOrDefault("content-length", "0")); } catch (NumberFormatException ignored) {}
            if (len > 4 * 1024 * 1024) { send(out, 413, "text/plain", "too large", null); return; }
            byte[] body = new byte[len];
            int off = 0;
            while (off < len) {
                int n = in.read(body, off, len - off);
                if (n < 0) break;
                off += n;
            }

            if (path.equals("/") || path.equals("/health")) {
                JSONObject j = new JSONObject();
                j.put("name", "sensorium");
                j.put("version", VERSION);
                j.put("ok", true);
                j.put("mcp", "/mcp");
                send(out, 200, "application/json", j.toString(), null);
                return;
            }
            if (!path.equals("/mcp")) { send(out, 404, "application/json", "{\"error\":\"not found\"}", null); return; }

            if (!authorized(h.get("authorization"))) {
                Hub.I.log(Hub.K_DENIED, "Отклонён чужой запрос", "Неверный или отсутствующий токен", null);
                send(out, 401, "application/json", "{\"error\":\"missing or wrong bearer token — see the Sensorium app\"}", null);
                return;
            }
            if (method.equals("GET")) { send(out, 405, "text/plain", "SSE stream not offered", "Allow: POST, DELETE\r\n"); return; }
            if (method.equals("DELETE")) { send(out, 200, "text/plain", "", null); return; }
            if (!method.equals("POST")) { send(out, 405, "text/plain", "method not allowed", "Allow: POST\r\n"); return; }

            String text = new String(body, 0, off, StandardCharsets.UTF_8).trim();
            Hub.I.requests++;
            Hub.I.lastRequest = System.currentTimeMillis();
            if (text.startsWith("[")) {
                JSONArray arr = new JSONArray(text);
                JSONArray res = new JSONArray();
                for (int k = 0; k < arr.length(); k++) {
                    JSONObject r = rpc(arr.getJSONObject(k));
                    if (r != null) res.put(r);
                }
                if (res.length() == 0) send(out, 202, "text/plain", "", null);
                else send(out, 200, "application/json", res.toString(), null);
            } else {
                JSONObject r = rpc(new JSONObject(text));
                if (r == null) send(out, 202, "text/plain", "", null);
                else send(out, 200, "application/json", r.toString(), null);
            }
        } catch (Exception e) {
            // connection-level failure; nothing useful to tell the peer
        }
    }

    private boolean authorized(String header) {
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) return false;
        byte[] got = header.substring(7).trim().getBytes(StandardCharsets.UTF_8);
        byte[] want = Prefs.token(ctx).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(got, want);
    }

    private static void send(OutputStream out, int code, String type, String body, String extra) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        String reason;
        switch (code) {
            case 200: reason = "OK"; break;
            case 202: reason = "Accepted"; break;
            case 400: reason = "Bad Request"; break;
            case 401: reason = "Unauthorized"; break;
            case 404: reason = "Not Found"; break;
            case 405: reason = "Method Not Allowed"; break;
            case 413: reason = "Payload Too Large"; break;
            default: reason = "Error";
        }
        String head = "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: " + type + (type.startsWith("application/json") ? "; charset=utf-8" : "") + "\r\n"
                + "Content-Length: " + b.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + (extra == null ? "" : extra)
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(b);
        out.flush();
    }

    // ---------------------------------------------------------------- JSON-RPC

    private JSONObject rpc(JSONObject m) {
        Object id = m.opt("id");
        String method = m.optString("method", "");
        JSONObject params = m.optJSONObject("params");
        if (params == null) params = new JSONObject();
        if (id == null || id == JSONObject.NULL) {
            // notification (or a stray response) — acknowledge silently
            return null;
        }
        try {
            JSONObject result;
            switch (method) {
                case "initialize": result = initialize(params); break;
                case "ping": result = new JSONObject(); break;
                case "tools/list": result = new JSONObject().put("tools", tools.list()); break;
                case "tools/call": result = call(params); break;
                case "resources/list": result = new JSONObject().put("resources", new JSONArray()); break;
                case "prompts/list": result = new JSONObject().put("prompts", new JSONArray()); break;
                default:
                    return error(id, -32601, "Method not found: " + method);
            }
            return new JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result);
        } catch (Exception e) {
            return error(id, -32603, "Internal error: " + e);
        }
    }

    private static JSONObject error(Object id, int code, String msg) {
        try {
            return new JSONObject().put("jsonrpc", "2.0").put("id", id)
                    .put("error", new JSONObject().put("code", code).put("message", msg));
        } catch (Exception e) {
            return null;
        }
    }

    private JSONObject initialize(JSONObject p) throws Exception {
        String asked = p.optString("protocolVersion", PROTOCOLS[1]);
        String version = PROTOCOLS[1];
        for (String v : PROTOCOLS) if (v.equals(asked)) version = v;
        JSONObject info = p.optJSONObject("clientInfo");
        String who = info == null ? "клиент" : info.optString("name", "клиент") + " " + info.optString("version", "");
        Hub.I.client = who.trim();
        Hub.I.log(Hub.K_INFO, "Подключился " + Hub.I.client, "Протокол MCP " + version, null);
        return new JSONObject()
                .put("protocolVersion", version)
                .put("capabilities", new JSONObject().put("tools", new JSONObject().put("listChanged", false)))
                .put("serverInfo", new JSONObject().put("name", "sensorium").put("title", "Sensorium").put("version", VERSION))
                .put("instructions", INSTRUCTIONS);
    }

    private JSONObject call(JSONObject p) throws Exception {
        String name = p.getString("name");
        JSONObject args = p.optJSONObject("arguments");
        if (args == null) args = new JSONObject();
        PowerManager pm = ctx.getSystemService(PowerManager.class);
        PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sensorium:call");
        wl.acquire(31 * 60 * 1000L);
        Hub.I.busy++;
        Hub.I.changed();
        try {
            return tools.call(name, args);
        } catch (Throwable t) {
            Hub.I.log(Hub.K_ERROR, "Ошибка в " + name, String.valueOf(t), null);
            return Tools.text("Tool '" + name + "' failed on the phone: " + t, true);
        } finally {
            Hub.I.busy--;
            Hub.I.changed();
            if (wl.isHeld()) wl.release();
        }
    }

    static final String INSTRUCTIONS =
            "Sensorium turns the human's Android phone into your senses in the physical world and a direct line to the person.\n"
            + "The phone is usually near them (in a hand, pocket, or on the desk). Use it to ground yourself in reality: "
            + "what time of day it really is, whether it's dark, whether the human is nearby, what is in front of the camera, "
            + "where they are, and to ask them something when they are away from the keyboard.\n"
            + "Etiquette: (1) Camera, microphone and location always show a consent prompt on the phone unless the human chose "
            + "'always allow' — give an honest, specific `reason`; it is shown verbatim. (2) A declined request is final for now; "
            + "do not nag. (3) Prefer the least invasive sense: `sense` (no consent) before `look`/`hear`/`locate`. "
            + "(4) Long-running work: when you finish something the human is waiting for, `show_message` or `speak` the result, "
            + "or `wait_for` them to pick the phone up first. (5) Every perception is logged visibly on the phone.";
}
