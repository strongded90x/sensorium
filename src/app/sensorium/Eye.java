package app.sensorium;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Size;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Headless Camera2 capture: a small YUV preview stream lets AE/AF settle, then one JPEG still. */
final class Eye {
    private Eye() {}

    static final class Shot {
        byte[] jpeg;
        int width, height;
        String meta;
    }

    /** Physical device rotation in degrees (0, 90, 180, 270), like OrientationEventListener; -1 when flat. */
    static int deviceRotation(Context c) {
        SensorManager sm = c.getSystemService(SensorManager.class);
        Sensor s = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (s == null) return 0;
        final float[] v = new float[3];
        final CountDownLatch got = new CountDownLatch(3);
        HandlerThread ht = new HandlerThread("rot");
        ht.start();
        SensorEventListener l = new SensorEventListener() {
            @Override public void onSensorChanged(SensorEvent e) { System.arraycopy(e.values, 0, v, 0, 3); got.countDown(); }
            @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
        };
        sm.registerListener(l, s, SensorManager.SENSOR_DELAY_GAME, new Handler(ht.getLooper()));
        try { got.await(800, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
        sm.unregisterListener(l);
        ht.quitSafely();
        float X = -v[0], Y = -v[1], Z = -v[2];
        float mag = X * X + Y * Y;
        if (mag * 4 < Z * Z) return -1; // flat: orientation undefined
        int o = 90 - (int) Math.round(Math.toDegrees(Math.atan2(-Y, X)));
        while (o >= 360) o -= 360;
        while (o < 0) o += 360;
        return ((o + 45) / 90 * 90) % 360;
    }

    static Shot capture(Context c, boolean front, boolean torch, int maxDim) throws Exception {
        CameraManager cm = c.getSystemService(CameraManager.class);
        String id = null;
        int want = front ? CameraCharacteristics.LENS_FACING_FRONT : CameraCharacteristics.LENS_FACING_BACK;
        for (String cid : cm.getCameraIdList()) {
            Integer f = cm.getCameraCharacteristics(cid).get(CameraCharacteristics.LENS_FACING);
            if (f != null && f == want) { id = cid; break; }
        }
        if (id == null) throw new IllegalStateException("no " + (front ? "front" : "back") + " camera");
        CameraCharacteristics ch = cm.getCameraCharacteristics(id);
        StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Integer sensorOri = ch.get(CameraCharacteristics.SENSOR_ORIENTATION);
        int so = sensorOri == null ? 90 : sensorOri;
        Boolean flashAvail = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);

        Size[] js = map.getOutputSizes(ImageFormat.JPEG);
        Arrays.sort(js, (a, b) -> Long.compare((long) b.getWidth() * b.getHeight(), (long) a.getWidth() * a.getHeight()));
        Size jpegSize = js[0];
        double targetAspect = 4.0 / 3.0;
        for (Size s : js) { // largest 4:3 not much bigger than ~4 MP (fast and plenty for a vision model)
            double ar = (double) s.getWidth() / s.getHeight();
            if (Math.abs(ar - targetAspect) < 0.02 && (long) s.getWidth() * s.getHeight() <= 4_200_000L) { jpegSize = s; break; }
        }
        Size[] ys = map.getOutputSizes(ImageFormat.YUV_420_888);
        Size prevSize = ys[ys.length - 1];
        for (Size s : ys) {
            if (s.getWidth() <= 800 && s.getHeight() <= 600 && (long) s.getWidth() * s.getHeight() > (long) prevSize.getWidth() * prevSize.getHeight()
                    && Math.abs((double) s.getWidth() / s.getHeight() - targetAspect) < 0.02) prevSize = s;
        }

        int rot = deviceRotation(c);
        int devRot = rot < 0 ? 0 : rot;

        HandlerThread ht = new HandlerThread("eye");
        ht.start();
        Handler h = new Handler(ht.getLooper());
        ImageReader jr = ImageReader.newInstance(jpegSize.getWidth(), jpegSize.getHeight(), ImageFormat.JPEG, 2);
        ImageReader pr = ImageReader.newInstance(prevSize.getWidth(), prevSize.getHeight(), ImageFormat.YUV_420_888, 4);
        ArrayBlockingQueue<byte[]> out = new ArrayBlockingQueue<>(2);
        pr.setOnImageAvailableListener(r -> { Image im = r.acquireLatestImage(); if (im != null) im.close(); }, h);
        jr.setOnImageAvailableListener(r -> {
            Image im = r.acquireNextImage();
            if (im == null) return;
            ByteBuffer b = im.getPlanes()[0].getBuffer();
            byte[] a = new byte[b.remaining()];
            b.get(a);
            im.close();
            out.offer(a);
        }, h);

        final CameraDevice[] dev = new CameraDevice[1];
        final String[] err = new String[1];
        CountDownLatch opened = new CountDownLatch(1);
        CameraDevice camera = null;
        CameraCaptureSession session = null;
        try {
            cm.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) { dev[0] = d; opened.countDown(); }
                @Override public void onDisconnected(CameraDevice d) { err[0] = "camera disconnected (in use by another app?)"; d.close(); opened.countDown(); }
                @Override public void onError(CameraDevice d, int e) { err[0] = "camera error " + e; d.close(); opened.countDown(); }
            }, h);
            if (!opened.await(5, TimeUnit.SECONDS) || dev[0] == null)
                throw new IllegalStateException(err[0] != null ? err[0] : "camera did not open");
            camera = dev[0];

            final CameraCaptureSession[] ses = new CameraCaptureSession[1];
            CountDownLatch configured = new CountDownLatch(1);
            SessionConfiguration sc = new SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                    Arrays.asList(new OutputConfiguration(pr.getSurface()), new OutputConfiguration(jr.getSurface())),
                    r -> h.post(r),
                    new CameraCaptureSession.StateCallback() {
                        @Override public void onConfigured(CameraCaptureSession s) { ses[0] = s; configured.countDown(); }
                        @Override public void onConfigureFailed(CameraCaptureSession s) { err[0] = "session configure failed"; configured.countDown(); }
                    });
            camera.createCaptureSession(sc);
            if (!configured.await(5, TimeUnit.SECONDS) || ses[0] == null)
                throw new IllegalStateException(err[0] != null ? err[0] : "session timeout");
            session = ses[0];

            boolean useTorch = torch && Boolean.TRUE.equals(flashAvail);
            CaptureRequest.Builder pb = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            pb.addTarget(pr.getSurface());
            pb.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
            pb.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            pb.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            if (useTorch) pb.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH);

            final int[] aeState = {-1}, afState = {-1};
            final Long[] exposure = {null};
            final Integer[] iso = {null};
            session.setRepeatingRequest(pb.build(), new CameraCaptureSession.CaptureCallback() {
                @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest rq, TotalCaptureResult res) {
                    Integer ae = res.get(CaptureResult.CONTROL_AE_STATE);
                    Integer af = res.get(CaptureResult.CONTROL_AF_STATE);
                    aeState[0] = ae == null ? -1 : ae;
                    afState[0] = af == null ? -1 : af;
                    exposure[0] = res.get(CaptureResult.SENSOR_EXPOSURE_TIME);
                    iso[0] = res.get(CaptureResult.SENSOR_SENSITIVITY);
                }
            }, h);
            long t0 = SystemClock.elapsedRealtime();
            while (SystemClock.elapsedRealtime() - t0 < 2500) {
                Thread.sleep(100);
                long el = SystemClock.elapsedRealtime() - t0;
                boolean aeOk = aeState[0] == CaptureResult.CONTROL_AE_STATE_CONVERGED || aeState[0] == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED || aeState[0] == -1;
                boolean afOk = afState[0] == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED || afState[0] == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED
                        || afState[0] == CaptureResult.CONTROL_AF_STATE_INACTIVE || afState[0] == -1;
                if (el > 700 && aeOk && afOk) break;
            }

            CaptureRequest.Builder sb = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            sb.addTarget(jr.getSurface());
            sb.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
            sb.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            sb.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            sb.set(CaptureRequest.JPEG_QUALITY, (byte) 92);
            if (useTorch) sb.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH);
            session.capture(sb.build(), null, h);
            byte[] raw = out.poll(6, TimeUnit.SECONDS);
            if (raw == null) throw new IllegalStateException("no image from camera");

            // ---- rotate upright and downscale
            BitmapFactory.Options bo = new BitmapFactory.Options();
            bo.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, bo);
            int longest = Math.max(bo.outWidth, bo.outHeight);
            int sample = 1;
            while (longest / (sample * 2) >= maxDim) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length, o2);
            int rotation = front ? (so - devRot + 360) % 360 : (so + devRot) % 360;
            float scale = Math.min(1f, (float) maxDim / Math.max(bmp.getWidth(), bmp.getHeight()));
            Matrix m = new Matrix();
            m.postScale(scale, scale);
            m.postRotate(rotation);
            Bitmap fin = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            if (fin != bmp) bmp.recycle();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            fin.compress(Bitmap.CompressFormat.JPEG, 82, bos);

            Shot shot = new Shot();
            shot.jpeg = bos.toByteArray();
            shot.width = fin.getWidth();
            shot.height = fin.getHeight();
            fin.recycle();
            shot.meta = (front ? "Front (selfie)" : "Back") + " camera, " + shot.width + "×" + shot.height
                    + ", taken " + new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date())
                    + (rot < 0 ? ", phone lying flat (camera pointed " + (front ? "up at the ceiling or face" : "down/up along the table normal") + ")" : ", phone rotation " + rot + "°")
                    + (exposure[0] != null ? ", exposure " + String.format(Locale.US, "%.1f", exposure[0] / 1e6) + " ms" : "")
                    + (iso[0] != null ? ", ISO " + iso[0] : "")
                    + (useTorch ? ", torch on" : "")
                    + ". The image was taken with the human's explicit consent; describe what matters, don't over-scrutinise people.";
            return shot;
        } finally {
            try { if (session != null) session.close(); } catch (Exception ignored) {}
            try { if (camera != null) camera.close(); } catch (Exception ignored) {}
            jr.close();
            pr.close();
            ht.quitSafely();
        }
    }
}
