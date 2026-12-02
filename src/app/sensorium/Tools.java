package app.sensorium;

import android.Manifest;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/** MCP tool catalogue and dispatch. Tool results are written for Claude (English); log lines for the human (Russian). */
final class Tools {
    private final Context c;
    private final Object cameraLock = new Object();

    Tools(Context c) { this.c = c; }

    // ------------------------------------------------------------ schema helpers

    private static JSONObject prop(String type, String desc) throws Exception {
        return new JSONObject().put("type", type).put("description", desc);
    }

    private static JSONObject enumProp(String desc, String... values) throws Exception {
        return new JSONObject().put("type", "string").put("description", desc).put("enum", new JSONArray(Arrays.asList(values)));
    }

    private static JSONObject tool(String name, String title, String desc, JSONObject props, String[] required,
                                   boolean readOnly) throws Exception {
        JSONObject schema = new JSONObject().put("type", "object").put("properties", props);
        if (required.length > 0) schema.put("required", new JSONArray(Arrays.asList(required)));
        return new JSONObject()
                .put("name", name)
                .put("title", title)
                .put("description", desc)
                .put("inputSchema", schema)
                .put("annotations", new JSONObject()
                        .put("title", title)
                        .put("readOnlyHint", readOnly)
                        .put("destructiveHint", false)
                        .put("openWorldHint", false));
    }

    private static final String REASON = "Why you need this, in one honest sentence. Shown verbatim to the human in the consent prompt.";

    JSONArray list() throws Exception {
        JSONArray a = new JSONArray();
        a.put(tool("sense", "Sense the surroundings",
                "Snapshot of the phone's physical context, no consent needed: ambient light (lux), motion/stillness, "
                        + "orientation (face up/down, upright, in hand), compass heading, air pressure and altitude, proximity, "
                        + "temperature/humidity if available, step count, battery and charging, screen/lock state, network, "
                        + "headphones, local time and timezone — plus a plain-language interpretation of the scene. "
                        + "Use it first to ground yourself (is it night? is the phone in a pocket? is the human holding it?).",
                new JSONObject().put("duration_ms", prop("integer", "How long to sample motion sensors, 300–5000 ms. Default 1500.")),
                new String[0], true));
        a.put(tool("wait_for", "Wait for a physical event",
                "Block until something happens in the physical world, then return. Conditions: motion (phone picked up / moved), "
                        + "still (phone put down and left alone), screen_on (human wakes the screen), unlock (human unlocks the phone), "
                        + "near (something covers the proximity sensor — e.g. a hand wave as a 'yes' gesture), light_change, dark, bright. "
                        + "Useful for delivering results at the moment the human returns.",
                new JSONObject()
                        .put("condition", enumProp("What to wait for.", "motion", "still", "screen_on", "unlock", "near", "light_change", "dark", "bright"))
                        .put("timeout_seconds", prop("integer", "Give up after this many seconds, 5–1800. Default 120.")),
                new String[]{"condition"}, true));
        a.put(tool("look", "Look through the camera",
                "Take one photo with the phone camera and return it as an image. The human approves each shot on the phone "
                        + "(unless they set camera to always-allowed). If the phone lies face up, the back camera sees the table; "
                        + "ask the human to point it if needed.",
                new JSONObject()
                        .put("camera", enumProp("Which camera. Default back.", "back", "front"))
                        .put("reason", prop("string", REASON))
                        .put("torch", prop("boolean", "Turn on the flashlight during the shot (for dark scenes). Default false."))
                        .put("max_size", prop("integer", "Longest side of the returned image in pixels, 320–2048. Default 1280.")),
                new String[]{"reason"}, true));
        a.put(tool("hear", "Listen to the ambient sound",
                "Measure the soundscape for a few seconds: loudness over time, frequency balance, tonality, dominant pitch, and a guess "
                        + "(silence, steady noise like a fan, speech, music, loud environment). Audio is analysed on the phone and "
                        + "never stored or sent. Requires microphone consent.",
                new JSONObject()
                        .put("seconds", prop("integer", "1–15. Default 4."))
                        .put("reason", prop("string", REASON)),
                new String[]{"reason"}, true));
        a.put(tool("listen", "Hear what the human says",
                "Speech-to-text: the phone listens and returns a transcript of what the human says (stops on silence). "
                        + "Good for a quick spoken answer when they are away from the keyboard. Requires microphone consent.",
                new JSONObject()
                        .put("prompt", prop("string", "Optional text shown (and spoken) to the human first, e.g. the question you want answered aloud."))
                        .put("language", prop("string", "BCP-47 language tag, e.g. ru-RU or en-US. Default ru-RU."))
                        .put("seconds", prop("integer", "Maximum listening time, 5–60. Default 20."))
                        .put("reason", prop("string", REASON)),
                new String[]{"reason"}, true));
        a.put(tool("locate", "Find where the phone is",
                "Current location: coordinates, accuracy, altitude, speed, and a street address if the phone can reverse-geocode. "
                        + "Requires location consent.",
                new JSONObject()
                        .put("precise", prop("boolean", "Ask for GPS-level precision. Default true."))
                        .put("reason", prop("string", REASON)),
                new String[]{"reason"}, true));
        a.put(tool("ask_human", "Ask the human",
                "Show a question on the phone (screen card + notification with inline reply) and wait for the answer. "
                        + "Offer up to 6 short options for one-tap answers; the human can always type a free answer instead.",
                new JSONObject()
                        .put("question", prop("string", "The question, concise and self-contained."))
                        .put("options", new JSONObject().put("type", "array").put("items", new JSONObject().put("type", "string"))
                                .put("description", "Optional quick answers (max 6)."))
                        .put("timeout_seconds", prop("integer", "How long to wait, 10–1800. Default 300."))
                        .put("urgent", prop("boolean", "Also vibrate and play a sound. Default false.")),
                new String[]{"question"}, false));
        a.put(tool("show_message", "Leave a note on the phone",
                "Display a message on the phone (card in the app + notification). Use it to hand the human a result, a summary, "
                        + "or instructions when they are away from the computer.",
                new JSONObject()
                        .put("title", prop("string", "Short title."))
                        .put("text", prop("string", "The message body (plain text).")),
                new String[]{"title", "text"}, false));
        a.put(tool("speak", "Say something aloud",
                "Speak text through the phone's speaker with text-to-speech and wait until it is finished.",
                new JSONObject()
                        .put("text", prop("string", "What to say. Keep it short."))
                        .put("language", prop("string", "BCP-47 tag. Default: auto (Cyrillic → ru-RU, else en-US).")),
                new String[]{"text"}, false));
        a.put(tool("get_attention", "Get the human's attention",
                "Make the phone vibrate, blink its flashlight, or play the notification sound — a gentle tap on the shoulder.",
                new JSONObject().put("method", enumProp("Default vibrate.", "vibrate", "torch", "sound", "all")),
                new String[0], false));
        return a;
    }

    // ------------------------------------------------------------ results

    static JSONObject text(String s, boolean isError) {
        try {
            return new JSONObject()
                    .put("content", new JSONArray().put(new JSONObject().put("type", "text").put("text", s)))
                    .put("isError", isError);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    private static String firstLine(String s) {
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }

    // ------------------------------------------------------------ dispatch

    JSONObject call(String name, JSONObject a) throws Exception {
        switch (name) {
            case "sense": {
                Hub.I.pulse(Hub.K_SENSE);
                Sensors.Reading r = Sensors.sense(c, clamp(a.optInt("duration_ms", 1500), 300, 5000));
                Hub.I.log(Hub.K_SENSE, "Ощупал окружение", r.summaryRu, null);
                return text(r.report, false);
            }
            case "wait_for": {
                String cond = a.optString("condition", "motion");
                int t = clamp(a.optInt("timeout_seconds", 120), 5, 1800);
                Hub.I.log(Hub.K_WAIT, "Жду: " + Sensors.conditionRu(cond), "до " + t + " с", null);
                String r = Sensors.waitFor(c, cond, t);
                Hub.I.log(Hub.K_WAIT, "Дождался?", firstLine(r), null);
                return text(r, false);
            }
            case "look": return look(a);
            case "hear": {
                String reason = a.optString("reason", "");
                String deny = Consent.require(c, Prefs.MIC, Manifest.permission.RECORD_AUDIO,
                        "the microphone (ambient sound analysis)", "послушать звук вокруг", reason, 90);
                if (deny != null) return text(deny, true);
                Hub.I.pulse(Hub.K_SOUND);
                Ear.Result r = Ear.hear(c, clamp(a.optInt("seconds", 4), 1, 15));
                Hub.I.log(Hub.K_SOUND, "Прислушался", r.summaryRu, null);
                return text(r.report, false);
            }
            case "listen": {
                String reason = a.optString("reason", "");
                String deny = Consent.require(c, Prefs.MIC, Manifest.permission.RECORD_AUDIO,
                        "the microphone (speech-to-text)", "выслушать вас (распознавание речи)", reason, 90);
                if (deny != null) return text(deny, true);
                String prompt = a.optString("prompt", "");
                String lang = a.optString("language", "ru-RU");
                if (!prompt.isEmpty()) {
                    Hub.I.log(Hub.K_HUMAN, "Claude просит сказать вслух", prompt, null);
                    Voice.speak(c, prompt, lang);
                }
                Hub.I.log(Hub.K_VOICE, "Слушаю вас…", "Говорите — до " + clamp(a.optInt("seconds", 20), 5, 60) + " с", null);
                String r = Speech.listen(c, clamp(a.optInt("seconds", 20), 5, 60), lang);
                Hub.I.log(Hub.K_VOICE, "Услышал", r, null);
                return text(r, false);
            }
            case "locate": {
                String reason = a.optString("reason", "");
                String deny = Consent.require(c, Prefs.LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
                        "location", "узнать, где вы находитесь", reason, 90);
                if (deny != null) return text(deny, true);
                Hub.I.pulse(Hub.K_PLACE);
                Locator.Result r = Locator.locate(c, a.optBoolean("precise", true));
                Hub.I.log(Hub.K_PLACE, "Узнал местоположение", r.summaryRu, null);
                return text(r.report, r.error);
            }
            case "ask_human": return ask(a);
            case "show_message": {
                String title = a.optString("title", "Claude");
                String body = a.optString("text", "");
                Hub.I.log(Hub.K_MESSAGE, title, body, null);
                Notifier.message(c, title, body);
                return text("Shown on the phone (in-app card + notification).", false);
            }
            case "speak": {
                String t = a.optString("text", "");
                Hub.I.log(Hub.K_VOICE, "Произнёс вслух", t, null);
                String r = Voice.speak(c, t, a.optString("language", ""));
                return text(r, r.startsWith("Could not"));
            }
            case "get_attention": {
                String m = a.optString("method", "vibrate");
                Hub.I.log(Hub.K_HUMAN, "Зову вас", "способ: " + m, null);
                String r = Signals.attention(c, m);
                return text(r, false);
            }
        }
        return text("Unknown tool: " + name, true);
    }

    private JSONObject look(JSONObject a) throws Exception {
        boolean front = "front".equals(a.optString("camera", "back"));
        String reason = a.optString("reason", "");
        int maxDim = clamp(a.optInt("max_size", 1280), 320, 2048);
        Hub.Pending[] used = new Hub.Pending[1];
        String deny = Consent.require(c, Prefs.CAMERA, Manifest.permission.CAMERA,
                "the camera", "посмотреть через " + (front ? "фронтальную" : "заднюю") + " камеру", reason, 120,
                (front ? "front" : "back") + ":" + maxDim, used);
        if (deny != null) return text(deny, true);
        Hub.I.pulse(Hub.K_SIGHT);
        Eye.Shot shot;
        Hub.Pending p = used[0];
        if (p != null && p.image != null) {
            // the human framed and took this shot in the viewfinder: exactly what they saw
            front = p.imageFront;
            shot = new Eye.Shot();
            shot.jpeg = p.image;
            shot.width = p.imageW;
            shot.height = p.imageH;
            boolean auto = p.extra != null && p.extra.endsWith(":auto");
            shot.meta = (front ? "Front (selfie)" : "Back") + " camera, " + shot.width + "×" + shot.height
                    + (auto ? ". Camera is always-allowed; the human saw this frame in a live viewfinder during a 3-second countdown and let it through."
                            : ". The human aimed the camera in a live viewfinder and pressed the shutter themselves — this is the view they chose to show you.");
        } else {
            synchronized (cameraLock) {
                try {
                    shot = Eye.capture(c, front, a.optBoolean("torch", false), maxDim);
                } catch (Exception e) {
                    Thread.sleep(900); // the in-app viewfinder may still be releasing the camera
                    shot = Eye.capture(c, front, a.optBoolean("torch", false), maxDim);
                }
            }
        }
        Bitmap thumb = null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = Math.max(1, Math.max(shot.width, shot.height) / 320);
            thumb = BitmapFactory.decodeByteArray(shot.jpeg, 0, shot.jpeg.length, o);
        } catch (Throwable ignored) {}
        Hub.I.log(Hub.K_SIGHT, "Посмотрел (" + (front ? "фронтальная" : "задняя") + ")", "«" + reason + "»", thumb);
        return new JSONObject()
                .put("content", new JSONArray()
                        .put(new JSONObject().put("type", "image").put("mimeType", "image/jpeg")
                                .put("data", Base64.encodeToString(shot.jpeg, Base64.NO_WRAP)))
                        .put(new JSONObject().put("type", "text").put("text", shot.meta)))
                .put("isError", false);
    }

    private JSONObject ask(JSONObject a) throws Exception {
        String q = a.optString("question", "").trim();
        if (q.isEmpty()) return text("question is empty", true);
        JSONArray oa = a.optJSONArray("options");
        String[] opts = null;
        if (oa != null && oa.length() > 0) {
            opts = new String[Math.min(6, oa.length())];
            for (int k = 0; k < opts.length; k++) opts[k] = oa.optString(k);
        }
        int timeout = clamp(a.optInt("timeout_seconds", 300), 10, 1800);
        Hub.Pending p = Hub.I.open(Hub.Pending.QUESTION, null, "Claude спрашивает", q, opts, null, timeout);
        Notifier.question(c, p);
        if (a.optBoolean("urgent", false)) Signals.attention(c, "all");
        else Signals.buzz(c, new long[]{0, 40, 60, 40});
        long t0 = System.currentTimeMillis();
        boolean done = p.latch.await(timeout, TimeUnit.SECONDS);
        Notifier.cancel(c, p.id);
        long secs = (System.currentTimeMillis() - t0) / 1000;
        if (!done) {
            Hub.I.drop(p);
            Hub.I.log(Hub.K_HUMAN, "Вопрос без ответа", q, null);
            return text("No answer within " + timeout + "s. The human may be away from the phone.", false);
        }
        if (!p.granted || p.answer == null) {
            Hub.I.log(Hub.K_HUMAN, "Вопрос отклонён", q, null);
            return text("The human dismissed the question without answering (after " + secs + "s).", false);
        }
        Hub.I.log(Hub.K_HUMAN, "Спросил → получил ответ", q + "\n→ " + p.answer, null);
        return text("The human answered after " + secs + "s: " + p.answer, false);
    }
}
