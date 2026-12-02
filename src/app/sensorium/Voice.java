package app.sensorium;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Text-to-speech, lazily initialised once per process. */
final class Voice {
    private Voice() {}

    private static TextToSpeech tts;
    private static volatile boolean ready;
    private static CountDownLatch initLatch;

    private static synchronized CountDownLatch ensure(Context c) {
        if (initLatch != null) return initLatch;
        initLatch = new CountDownLatch(1);
        final CountDownLatch l = initLatch;
        new Handler(Looper.getMainLooper()).post(() ->
                tts = new TextToSpeech(c.getApplicationContext(), status -> {
                    ready = status == TextToSpeech.SUCCESS;
                    l.countDown();
                }));
        return l;
    }

    static String speak(Context c, String text, String lang) {
        if (text == null || text.trim().isEmpty()) return "Nothing to say.";
        try {
            CountDownLatch init = ensure(c);
            if (!init.await(8, TimeUnit.SECONDS) || !ready) {
                synchronized (Voice.class) { initLatch = null; }
                return "Could not start text-to-speech on the phone.";
            }
            Locale loc;
            if (lang != null && !lang.isEmpty()) loc = Locale.forLanguageTag(lang);
            else loc = text.matches("(?s).*[\\u0400-\\u04FF].*") ? Locale.forLanguageTag("ru-RU") : Locale.US;
            int ok = tts.setLanguage(loc);
            CountDownLatch done = new CountDownLatch(1);
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) { Hub.I.pulse(Hub.K_VOICE); }
                @Override public void onDone(String id) { done.countDown(); }
                @Override public void onError(String id) { done.countDown(); }
            });
            String id = "u" + System.nanoTime();
            tts.speak(text, TextToSpeech.QUEUE_ADD, new Bundle(), id);
            done.await(10 + text.length() / 8, TimeUnit.SECONDS);
            return "Spoken aloud on the phone" + (ok < 0 ? " (voice for " + loc.toLanguageTag() + " missing; default voice used)" : "") + ".";
        } catch (Exception e) {
            return "Could not speak: " + e;
        }
    }

    static synchronized void shutdown() {
        if (tts != null) { tts.shutdown(); tts = null; }
        ready = false;
        initLatch = null;
    }
}
