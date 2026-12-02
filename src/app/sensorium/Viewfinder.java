package app.sensorium;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;

import java.io.ByteArrayOutputStream;
import java.util.Collections;

/**
 * Live camera preview shown inside a camera consent card. The human aims, presses the shutter,
 * and Claude receives exactly the frame that was on screen — no hidden shots.
 */
final class Viewfinder implements TextureView.SurfaceTextureListener {
    final TextureView view;
    boolean front;
    private final Context ctx;
    private CameraDevice cam;
    private CameraCaptureSession ses;
    private HandlerThread thread;
    private Handler h;
    private Surface surface;
    private int gen;
    private boolean closed;

    Viewfinder(Context c, boolean front) {
        this.ctx = c;
        this.front = front;
        view = new TextureView(c);
        view.setSurfaceTextureListener(this);
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) { open(); }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {}
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) { close(); return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {}

    void flip() {
        front = !front;
        open();
    }

    void open() {
        if (closed || !view.isAvailable()) return;
        releaseCamera();
        final int g = ++gen;
        thread = new HandlerThread("finder");
        thread.start();
        h = new Handler(thread.getLooper());
        try {
            CameraManager cm = ctx.getSystemService(CameraManager.class);
            String id = null;
            int want = front ? CameraCharacteristics.LENS_FACING_FRONT : CameraCharacteristics.LENS_FACING_BACK;
            for (String cid : cm.getCameraIdList()) {
                Integer f = cm.getCameraCharacteristics(cid).get(CameraCharacteristics.LENS_FACING);
                if (f != null && f == want) { id = cid; break; }
            }
            if (id == null) return;
            StreamConfigurationMap map = cm.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Size best = null;
            for (Size s : map.getOutputSizes(SurfaceTexture.class)) {
                if (Math.abs((double) s.getWidth() / s.getHeight() - 4.0 / 3.0) > 0.02 || s.getWidth() > 1920) continue;
                if (best == null || s.getWidth() > best.getWidth()) best = s;
            }
            if (best == null) best = new Size(1440, 1080);
            SurfaceTexture st = view.getSurfaceTexture();
            st.setDefaultBufferSize(best.getWidth(), best.getHeight());
            surface = new Surface(st);
            final Surface target = surface;
            cm.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) {
                    if (g != gen) { d.close(); return; }
                    cam = d;
                    try {
                        d.createCaptureSession(new SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                                Collections.singletonList(new OutputConfiguration(target)), r -> h.post(r),
                                new CameraCaptureSession.StateCallback() {
                                    @Override public void onConfigured(CameraCaptureSession s) {
                                        if (g != gen) { s.close(); return; }
                                        ses = s;
                                        try {
                                            CaptureRequest.Builder b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                                            b.addTarget(target);
                                            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                                            s.setRepeatingRequest(b.build(), null, h);
                                        } catch (Exception ignored) {}
                                    }
                                    @Override public void onConfigureFailed(CameraCaptureSession s) {}
                                }));
                    } catch (Exception ignored) {}
                }
                @Override public void onDisconnected(CameraDevice d) { d.close(); }
                @Override public void onError(CameraDevice d, int e) { d.close(); }
            }, h);
        } catch (SecurityException | android.hardware.camera2.CameraAccessException ignored) {
        }
    }

    /** Grab the frame currently on screen, upright and un-mirrored, as JPEG. Call on the main thread. */
    Bitmap grab(int maxDim) {
        int L = Math.min(maxDim, 1440);
        return view.getBitmap(L * 3 / 4, L);
    }

    static byte[] finish(Bitmap b, boolean front, int deviceRotation, int[] outWH) {
        Matrix m = new Matrix();
        if (front) m.postScale(-1, 1); // preview of the selfie camera is mirrored; undo it so text reads correctly
        if (deviceRotation > 0) m.postRotate(deviceRotation);
        Bitmap fin = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        fin.compress(Bitmap.CompressFormat.JPEG, 85, bos);
        outWH[0] = fin.getWidth();
        outWH[1] = fin.getHeight();
        if (fin != b) fin.recycle();
        b.recycle();
        return bos.toByteArray();
    }

    private void releaseCamera() {
        gen++;
        try { if (ses != null) ses.close(); } catch (Exception ignored) {}
        try { if (cam != null) cam.close(); } catch (Exception ignored) {}
        ses = null;
        cam = null;
        if (surface != null) { surface.release(); surface = null; }
        if (thread != null) { thread.quitSafely(); thread = null; }
    }

    void close() {
        closed = true;
        releaseCamera();
    }
}
