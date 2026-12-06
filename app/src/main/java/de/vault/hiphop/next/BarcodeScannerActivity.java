package de.vault.hiphop.next;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.hardware.Camera;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A short-lived camera activity. It decodes preview frames in memory without saving or uploading them. */
@SuppressWarnings("deprecation") // Camera preview is intentionally isolated here; no service or camera library is required.
public final class BarcodeScannerActivity extends Activity implements SurfaceHolder.Callback {
    public static final String EXTRA_BARCODE = "de.vault.hiphop.vault20.extra.BARCODE";
    private static final int CAMERA_REQUEST = 520;
    private static final int GOLD = 0xffeac276, PANEL = 0xff101012, TEXT = 0xfffaf4e9;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final Runnable nextFrame = this::requestFrame;

    private Camera camera;
    private boolean resumed, permissionRequested, surfaceReady, torchOn, decodeRunning;
    private int cameraIndex = -1, frameWidth, frameHeight, previewRotation;
    private FrameLayout previewContainer;
    private SurfaceView preview;
    private TextView hint;
    private Button torch;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setResult(RESULT_CANCELED);
        permissionRequested = state != null && state.getBoolean("camera_requested");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setBackgroundColor(PANEL);
        applyPadding(screen, 0, 0, 0, 0);
        screen.setOnApplyWindowInsetsListener((view, insets) -> {
            boolean edge = Build.VERSION.SDK_INT >= 35 && getApplicationInfo().targetSdkVersion >= 35;
            applyPadding(screen, edge ? insets.getSystemWindowInsetLeft() : 0,
                    edge ? insets.getSystemWindowInsetTop() : 0, edge ? insets.getSystemWindowInsetRight() : 0,
                    edge ? insets.getSystemWindowInsetBottom() : 0);
            return insets;
        });

        TextView title = label("Barcode scannen", 23, GOLD);
        screen.addView(title);
        hint = label("Halte den Barcode auf der Rückseite mittig ins Kamerabild.", 15, TEXT);
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        screen.addView(hint);
        previewContainer = new FrameLayout(this);
        previewContainer.setBackgroundColor(Color.BLACK);
        preview = new SurfaceView(this);
        preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        preview.getHolder().addCallback(this);
        previewContainer.addView(preview, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        previewContainer.addOnLayoutChangeListener((v, l, t, r, b, pl, pt, pr, pb) -> fitPreview());
        screen.addView(previewContainer, new LinearLayout.LayoutParams(-1, 0, 1));
        previewContainer.setOnClickListener(v -> focusOnce());
        previewContainer.setContentDescription("Kameravorschau. Tippen zum Fokussieren.");

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        screen.addView(actions);
        torch = new Button(this);
        torch.setText("Licht an");
        torch.setOnClickListener(v -> toggleTorch());
        torch.setVisibility(View.GONE);
        actions.addView(torch);
        Button cancel = new Button(this);
        cancel.setText("Abbrechen");
        cancel.setOnClickListener(v -> finish());
        actions.addView(cancel);
        setContentView(screen);
    }

    private void applyPadding(View screen, int left, int top, int right, int bottom) {
        screen.setPadding(left + dp(14), top + dp(8), right + dp(14), bottom + dp(8));
    }

    private TextView label(String content, int size, int color) {
        TextView result = new TextView(this);
        result.setText(content);
        result.setTextSize(size);
        result.setTextColor(color);
        result.setPadding(0, dp(5), 0, dp(10));
        return result;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        try {
            cameraIndex = chooseCamera();
        } catch (RuntimeException noCamera) {
            cameraIndex = -1;
        }
        if (cameraIndex < 0) {
            showManualHint("Keine Kamera verfügbar.");
        } else if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        } else if (!permissionRequested) {
            permissionRequested = true;
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_REQUEST);
        } else {
            showManualHint("Kein Kamerazugriff.");
        }
    }

    @Override protected void onPause() {
        resumed = false;
        releaseCamera();
        super.onPause();
    }

    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        decoder.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("camera_requested", permissionRequested);
        super.onSaveInstanceState(state);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != CAMERA_REQUEST) return;
        if (results.length == 1 && results[0] == PackageManager.PERMISSION_GRANTED) startCamera();
        else showManualHint("Kein Kamerazugriff.");
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        startCamera();
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        fitPreview();
        startCamera();
    }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        releaseCamera();
    }

    private static int chooseCamera() {
        int count = Camera.getNumberOfCameras();
        for (int i = 0; i < count; i++) {
            Camera.CameraInfo info = new Camera.CameraInfo();
            Camera.getCameraInfo(i, info);
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) return i;
        }
        return count == 0 ? -1 : 0;
    }

    private void startCamera() {
        if (!resumed || !surfaceReady || cameraIndex < 0 || camera != null || isFinishing()
                || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
                || !preview.getHolder().getSurface().isValid()) return;

        try {
            camera = Camera.open(cameraIndex);
            Camera.CameraInfo info = new Camera.CameraInfo();
            Camera.getCameraInfo(cameraIndex, info);
            int display = preview.getDisplay() == null ? Surface.ROTATION_0 : preview.getDisplay().getRotation();
            int degrees;
            switch (display) {
                case Surface.ROTATION_90: degrees = 90; break;
                case Surface.ROTATION_180: degrees = 180; break;
                case Surface.ROTATION_270: degrees = 270; break;
                default: degrees = 0;
            }
            previewRotation = info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT
                    ? (360 - (info.orientation + degrees) % 360) % 360
                    : (info.orientation - degrees + 360) % 360;
            camera.setDisplayOrientation(previewRotation);
            Camera.Parameters params = camera.getParameters();
            Camera.Size preferred = choosePreviewSize(params.getSupportedPreviewSizes());
            if (preferred != null) params.setPreviewSize(preferred.width, preferred.height);
            params.setPreviewFormat(ImageFormat.NV21);
            List<String> focusModes = params.getSupportedFocusModes();
            if (focusModes != null) {
                if (focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
                    params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
                else if (focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO))
                    params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO);
                else if (focusModes.contains(Camera.Parameters.FOCUS_MODE_AUTO))
                    params.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            }
            camera.setParameters(params);
            params = camera.getParameters();
            Camera.Size actual = params.getPreviewSize();
            frameWidth = actual.width;
            frameHeight = actual.height;
            if (frameWidth <= 0 || frameHeight <= 0 || (long) frameWidth * frameHeight > 4_194_304)
                throw new IllegalStateException("Unsupported preview size");
            List<String> flashModes = params.getSupportedFlashModes();
            torch.setVisibility(flashModes != null && flashModes.contains(Camera.Parameters.FLASH_MODE_TORCH)
                    && flashModes.contains(Camera.Parameters.FLASH_MODE_OFF) ? View.VISIBLE : View.GONE);
            torchOn = false;
            torch.setText("Licht an");
            camera.setPreviewDisplay(preview.getHolder());
            camera.setErrorCallback((error, source) -> {
                if (source != camera) return;
                releaseCamera();
                showManualHint("Die Kamera ist gerade nicht verfügbar.");
            });
            camera.startPreview();
            fitPreview();
            hint.setText("Halte den Barcode auf der Rückseite mittig ins Kamerabild.");
            if (Camera.Parameters.FOCUS_MODE_AUTO.equals(params.getFocusMode())) focusOnce();
            requestFrame();
        } catch (IOException | RuntimeException unavailable) {
            releaseCamera();
            showManualHint("Die Kamera konnte nicht geöffnet werden.");
        }
    }

    private static Camera.Size choosePreviewSize(List<Camera.Size> sizes) {
        if (sizes == null) return null;
        Camera.Size best = null;
        long cost = Long.MAX_VALUE;
        for (Camera.Size candidate : sizes) {
            long pixels = (long) candidate.width * candidate.height;
            if (pixels > 4_194_304 || candidate.width < 32 || candidate.height < 32) continue;
            // Keep enough detail for a narrow UPC without forcing the largest sensor resolution.
            long score = Math.abs(pixels - 1280L * 720);
            if (score < cost) {
                best = candidate;
                cost = score;
            }
        }
        return best;
    }

    private void fitPreview() {
        int availableWidth = previewContainer.getWidth();
        int availableHeight = previewContainer.getHeight();
        if (frameWidth == 0 || frameHeight == 0 || availableWidth == 0 || availableHeight == 0) return;
        boolean sideways = previewRotation == 90 || previewRotation == 270;
        int w = sideways ? frameHeight : frameWidth;
        int h = sideways ? frameWidth : frameHeight;
        float scale = Math.min((float) availableWidth / w, (float) availableHeight / h);
        int targetWidth = Math.max(1, Math.round(w * scale));
        int targetHeight = Math.max(1, Math.round(h * scale));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) preview.getLayoutParams();
        if (lp.width == targetWidth && lp.height == targetHeight) return;
        lp.width = targetWidth;
        lp.height = targetHeight;
        preview.setLayoutParams(lp);
    }

    private void requestFrame() {
        Camera active = camera;
        if (!resumed || active == null || decodeRunning || isFinishing()) return;
        try {
            active.setOneShotPreviewCallback(this::decodeFrame);
        } catch (RuntimeException previewLost) {
            releaseCamera();
            showManualHint("Die Kamera ist gerade nicht verfügbar.");
        }
    }

    private void decodeFrame(byte[] frame, Camera source) {
        if (!resumed || source != camera || isFinishing() || decodeRunning) return;
        final int width = frameWidth, height = frameHeight, pixels = width * height;
        if (frame == null || pixels <= 0 || frame.length < pixels) {
            main.postDelayed(nextFrame, 140);
            return;
        }
        // Only copy luma. Pass neither chroma nor the vendor-owned callback data to the worker.
        byte[] luma = Arrays.copyOf(frame, pixels);
        decodeRunning = true;
        decoder.execute(() -> {
            String result = null;
            try {
                result = BarcodeDecoder.decode(luma, width, height);
            } catch (RuntimeException badFrame) {
                // Some camera implementations briefly deliver malformed frames. Keep scanning.
            }
            String barcode = result;
            main.post(() -> {
                decodeRunning = false;
                if (!resumed || camera == null || isFinishing() || isDestroyed()) return;
                if (camera == source && barcode != null) {
                    setResult(RESULT_OK, new Intent().putExtra(EXTRA_BARCODE, barcode));
                    releaseCamera();
                    finish();
                } else {
                    main.postDelayed(nextFrame, 90);
                }
            });
        });
    }

    private void focusOnce() {
        Camera active = camera;
        if (active == null) return;
        try {
            String mode = active.getParameters().getFocusMode();
            if (Camera.Parameters.FOCUS_MODE_AUTO.equals(mode)
                    || Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE.equals(mode)
                    || Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO.equals(mode)) {
                active.cancelAutoFocus();
                active.autoFocus((success, focused) -> {
                    if (focused == camera && !Camera.Parameters.FOCUS_MODE_AUTO.equals(mode)) {
                        try { focused.cancelAutoFocus(); } catch (RuntimeException ignored) { }
                    }
                });
            }
        } catch (RuntimeException unavailable) {
            // Fixed-focus and temporarily busy camera hardware can still provide preview frames.
        }
    }

    private void toggleTorch() {
        if (camera == null) return;
        try {
            Camera.Parameters params = camera.getParameters();
            params.setFlashMode(torchOn ? Camera.Parameters.FLASH_MODE_OFF : Camera.Parameters.FLASH_MODE_TORCH);
            camera.setParameters(params);
            torchOn = !torchOn;
            torch.setText(torchOn ? "Licht aus" : "Licht an");
        } catch (RuntimeException unsupported) {
            torch.setVisibility(View.GONE);
        }
    }

    private void showManualHint(String problem) {
        hint.setText(problem + " Du kannst den Barcode in der App von Hand eingeben.");
    }

    private void releaseCamera() {
        main.removeCallbacks(nextFrame);
        Camera active = camera;
        camera = null;
        frameWidth = frameHeight = 0;
        if (active == null) return;
        try {
            active.setErrorCallback(null);
            active.setPreviewCallback(null);
            active.stopPreview();
        } catch (RuntimeException ignored) {
            // Release even if a vendor's preview pipeline has already been stopped.
        } finally {
            active.release();
        }
    }
}
