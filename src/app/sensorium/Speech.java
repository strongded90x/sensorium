package app.sensorium;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Speech-to-text through the system recognizer (must be driven from the main thread). */
final class Speech {
    private Speech() {}

    static String listen(Context c, int maxSeconds, String lang) throws Exception {
        Handler main = new Handler(Looper.getMainLooper());
        CountDownLatch done = new CountDownLatch(1);
        final String[] result = {null};
        final String[] partial = {""};
        final int[] error = {0};
        final SpeechRecognizer[] sr = new SpeechRecognizer[1];
        final boolean[] heardSpeech = {false};

        Runnable start = () -> {
            try {
                if (SpeechRecognizer.isRecognitionAvailable(c)) sr[0] = SpeechRecognizer.createSpeechRecognizer(c);
                else if (SpeechRecognizer.isOnDeviceRecognitionAvailable(c)) sr[0] = SpeechRecognizer.createOnDeviceSpeechRecognizer(c);
                else { error[0] = -1; done.countDown(); return; }
                sr[0].setRecognitionListener(new RecognitionListener() {
                    @Override public void onReadyForSpeech(Bundle b) { Hub.I.pulse(Hub.K_VOICE); }
                    @Override public void onBeginningOfSpeech() { heardSpeech[0] = true; Hub.I.pulse(Hub.K_VOICE); }
                    @Override public void onRmsChanged(float v) { if (v > 6) Hub.I.pulse(Hub.K_VOICE); }
                    @Override public void onBufferReceived(byte[] b) {}
                    @Override public void onEndOfSpeech() {}
                    @Override public void onError(int e) { error[0] = e; done.countDown(); }
                    @Override public void onResults(Bundle b) {
                        ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        result[0] = (r == null || r.isEmpty()) ? "" : r.get(0);
                        done.countDown();
                    }
                    @Override public void onPartialResults(Bundle b) {
                        ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        if (r != null && !r.isEmpty() && !r.get(0).isEmpty()) partial[0] = r.get(0);
                    }
                    @Override public void onEvent(int t, Bundle b) {}
                });
                Intent it = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                it.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                it.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
                it.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
                it.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
                it.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L);
                it.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L);
                sr[0].startListening(it);
            } catch (Exception e) {
                error[0] = -2;
                done.countDown();
            }
        };
        main.post(start);
        boolean finished = done.await(maxSeconds + 2, TimeUnit.SECONDS);
        if (!finished) {
            main.post(() -> { if (sr[0] != null) sr[0].stopListening(); });
            done.await(5, TimeUnit.SECONDS);
        }
        main.post(() -> { if (sr[0] != null) sr[0].destroy(); });

        if (result[0] != null && !result[0].isEmpty()) return "The human said: \"" + result[0] + "\"";
        if (!partial[0].isEmpty()) return "Partial transcript (recognition cut off): \"" + partial[0] + "\"";
        switch (error[0]) {
            case -1: return "No speech recognition service is available on the phone.";
            case -2: return "Could not start speech recognition.";
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                return heardSpeech[0] ? "Heard something but could not make out words." : "Silence — the human did not say anything (they may be away).";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: return "The speech recognizer lacks microphone permission.";
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: return "Speech recognition needs network and failed (error " + error[0] + ").";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY: return "The recognizer is busy; try again in a moment.";
            case SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED:
            case SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE: return "Language " + lang + " is not available for recognition.";
            case 0: return "Nothing recognised within " + maxSeconds + " s.";
            default: return "Speech recognition failed (error " + error[0] + ").";
        }
    }
}
