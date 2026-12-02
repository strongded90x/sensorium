package app.sensorium;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import java.util.Arrays;
import java.util.Locale;

/** Ambient sound analysis entirely on-device. Nothing is stored; only numbers leave this class. */
final class Ear {
    private Ear() {}

    static final class Result {
        String report;
        String summaryRu;
    }

    private static final int SR = 16000;
    private static final int N = 1024;

    private static String f(double v, int d) { return String.format(Locale.US, "%." + d + "f", v); }

    @SuppressLint("MissingPermission")
    static Result hear(Context c, int seconds) throws Exception {
        int min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord ar = new AudioRecord(MediaRecorder.AudioSource.UNPROCESSED, SR, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(min, SR));
        if (ar.getState() != AudioRecord.STATE_INITIALIZED) {
            ar.release();
            ar = new AudioRecord(MediaRecorder.AudioSource.MIC, SR, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, Math.max(min, SR));
        }
        if (ar.getState() != AudioRecord.STATE_INITIALIZED) {
            ar.release();
            throw new IllegalStateException("microphone unavailable (another app may be using it)");
        }
        int skip = SR / 4; // first 250 ms: mic warm-up
        short[] pcm = new short[SR * seconds + skip];
        ar.startRecording();
        int got = 0;
        try {
            while (got < pcm.length) {
                int n = ar.read(pcm, got, Math.min(2048, pcm.length - got));
                if (n <= 0) break;
                got += n;
            }
        } finally {
            ar.stop();
            ar.release();
        }
        if (got <= skip + N) throw new IllegalStateException("captured too little audio");

        // ---- loudness per 100 ms
        int win = SR / 10;
        int nw = (got - skip) / win;
        double[] db = new double[nw];
        double peak = 0, total = 0;
        for (int w = 0; w < nw; w++) {
            double s = 0;
            for (int i = 0; i < win; i++) {
                double x = pcm[skip + w * win + i] / 32768.0;
                s += x * x;
                peak = Math.max(peak, Math.abs(x));
            }
            total += s;
            db[w] = 10 * Math.log10(s / win + 1e-12);
        }
        double avgDb = 10 * Math.log10(total / (nw * (double) win) + 1e-12);
        double[] sorted = db.clone();
        Arrays.sort(sorted);
        double p10 = sorted[(int) (0.1 * (nw - 1))], p50 = sorted[nw / 2], p90 = sorted[(int) (0.9 * (nw - 1))];
        double dynamics = p90 - p10;

        // ---- average spectrum (Hann-windowed FFT frames)
        double[] spec = new double[N / 2];
        double[] hann = new double[N];
        for (int i = 0; i < N; i++) hann[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (N - 1));
        int frames = 0;
        double[] re = new double[N], im = new double[N];
        for (int start = skip; start + N <= got; start += N / 2) {
            for (int i = 0; i < N; i++) { re[i] = pcm[start + i] / 32768.0 * hann[i]; im[i] = 0; }
            fft(re, im);
            for (int k = 0; k < N / 2; k++) spec[k] += re[k] * re[k] + im[k] * im[k];
            frames++;
        }
        double hz = (double) SR / N;
        double[] bands = new double[5];
        double[] edges = {0, 150, 500, 2000, 5000, SR / 2.0};
        double all = 0, logSum = 0;
        int peakBin = 3;
        int cnt = 0;
        for (int k = 2; k < N / 2; k++) {
            double p = spec[k] / frames;
            double fr = k * hz;
            for (int b = 0; b < 5; b++) if (fr >= edges[b] && fr < edges[b + 1]) bands[b] += p;
            all += p;
            logSum += Math.log(p + 1e-20);
            cnt++;
            if (fr > 60 && p > spec[peakBin] / frames) peakBin = k;
        }
        double flatness = Math.exp(logSum / cnt) / (all / cnt + 1e-20); // 0 = pure tone, 1 = white noise
        double centroid = 0;
        for (int k = 2; k < N / 2; k++) centroid += k * hz * spec[k] / frames;
        centroid /= (all + 1e-20);
        String[] names = {"<150 Hz rumble", "150–500 Hz low", "500–2k Hz mid", "2–5 kHz presence", ">5 kHz air/hiss"};
        StringBuilder bs = new StringBuilder();
        int domBand = 0;
        for (int b = 0; b < 5; b++) {
            double pct = 100 * bands[b] / (all + 1e-20);
            if (bands[b] > bands[domBand]) domBand = b;
            bs.append(names[b]).append(" ").append(Math.round(pct)).append("%").append(b < 4 ? ", " : "");
        }

        // ---- modulation of loudness at syllable rate (speech ≈ 3–7 Hz envelope changes)
        int swings = 0;
        for (int w = 2; w < nw; w++) {
            if ((db[w] - db[w - 1]) * (db[w - 1] - db[w - 2]) < 0 && Math.abs(db[w] - db[w - 1]) > 3) swings++;
        }
        double swingRate = swings / (nw / 10.0);

        String guess;
        String ru;
        String hum = bands[0] > 0.5 * all ? ", dominated by low hum (computer fans, fridge, ventilation or distant traffic)" : "";
        if (p90 < -62) { guess = "near-silence — a quiet room" + hum; ru = "тишина"; }
        else if (p50 < -58) { guess = "a quiet room with occasional small sounds" + hum; ru = "тихо"; }
        else if (dynamics < 5 && flatness > 0.25) { guess = "steady broadband noise — fan, air conditioner, traffic hum, or rain"; ru = "ровный шум"; }
        else if (dynamics < 6 && flatness < 0.08) { guess = "a steady tone — appliance hum, whine, or a sustained note"; ru = "ровный тон"; }
        else if (swingRate > 2 && (domBand == 1 || domBand == 2) && dynamics > 8) { guess = "speech-like — someone talking nearby (or a TV/radio voice)"; ru = "похоже на речь"; }
        else if (flatness < 0.12 && dynamics > 6) { guess = "tonal and varying — likely music"; ru = "похоже на музыку"; }
        else if (p50 > -25) { guess = "loud environment"; ru = "громко"; }
        else { guess = "mixed everyday sounds"; ru = "смешанные звуки"; }

        StringBuilder r = new StringBuilder();
        r.append("Listened for ").append(f((got - skip) / (double) SR, 1)).append(" s (audio analysed on the phone, not stored).\n");
        r.append("Loudness: average ").append(f(avgDb, 1)).append(" dBFS; quietest 10% ").append(f(p10, 1))
                .append(", median ").append(f(p50, 1)).append(", loudest 10% ").append(f(p90, 1))
                .append(" dBFS; peak ").append(f(20 * Math.log10(peak + 1e-12), 1)).append(" dBFS.\n");
        r.append("Rough SPL (uncalibrated phone mic, ±10 dB): ≈").append(Math.round(avgDb + 100)).append(" dB(A)-ish.\n");
        r.append("Spectrum: ").append(bs).append("; centroid ").append(Math.round(centroid)).append(" Hz; strongest frequency ")
                .append(Math.round(peakBin * hz)).append(" Hz; flatness ").append(f(flatness, 2)).append(" (0 tonal … 1 noise).\n");
        r.append("Dynamics: ").append(f(dynamics, 1)).append(" dB spread, ").append(f(swingRate, 1)).append(" loudness swings/s.\n");
        r.append("Guess: ").append(guess).append(".");

        Result res = new Result();
        res.report = r.toString();
        res.summaryRu = ru + " · ≈" + Math.round(avgDb + 100) + " дБ · пик " + Math.round(peakBin * hz) + " Гц";
        return res;
    }

    /** In-place iterative radix-2 FFT. */
    static void fft(double[] re, double[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                double t = re[i]; re[i] = re[j]; re[j] = t;
                t = im[i]; im[i] = im[j]; im[j] = t;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = -2 * Math.PI / len;
            double wr = Math.cos(ang), wi = Math.sin(ang);
            for (int i = 0; i < n; i += len) {
                double cr = 1, ci = 0;
                for (int k = 0; k < len / 2; k++) {
                    int a = i + k, b = i + k + len / 2;
                    double xr = re[b] * cr - im[b] * ci, xi = re[b] * ci + im[b] * cr;
                    re[b] = re[a] - xr; im[b] = im[a] - xi;
                    re[a] += xr; im[a] += xi;
                    double nr = cr * wr - ci * wi;
                    ci = cr * wi + ci * wr;
                    cr = nr;
                }
            }
        }
    }
}
