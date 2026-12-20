package com.freefall.mobile;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.Surface;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * MediaProjection 1 FPS screen streamer for the Gemini Live engine.
 *
 * Captures downscaled 512px-max JPEG frames (quality 50) at 1 FPS through a
 * MediaProjection + VirtualDisplay + ImageReader. Frames are deduplicated with
 * a fast sampled byte hash so identical screens are skipped (saving 5G data
 * and API quota), with a heartbeat frame sent at least every 8 seconds.
 *
 * The capturer also listens for rotation/config changes and cleanly recreates
 * the VirtualDisplay + ImageReader for the new orientation without ending the
 * live session, and updates PointerOverlay / InkOverlay dimensions. While a
 * Banking/UPI/password screen is active, frame emission is paused.
 */
public final class ScreenStreamCapturer {
    private static final String TAG = "SkyPilotLiveCapture";
    private static final int MAX_DIMENSION = 512;
    private static final int JPEG_QUALITY = 50;
    private static final long FRAME_INTERVAL_MS = 1000L;
    private static final long HEARTBEAT_MS = 8000L;
    private static final int MAX_IMAGES = 2;

    public interface FrameListener {
        void onFrame(byte[] jpeg, int width, int height);
    }

    private final Context appContext;
    private final int resultCode;
    private final Intent consentData;
    private final HandlerThread thread;
    private final Handler handler;

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private DisplayManager displayManager;
    private DisplayManager.DisplayListener displayListener;
    private BroadcastReceiver configReceiver;
    private boolean receiverRegistered = false;
    private boolean displayListenerRegistered = false;

    private volatile FrameListener frameListener;
    private volatile boolean running = false;
    private volatile long lastProcessedMs = 0L;
    private long lastSentHash = Long.MIN_VALUE;
    private long lastSentMs = 0L;
    private int screenW = 1;
    private int screenH = 1;
    private int outW = 1;
    private int outH = 1;
    private boolean recreatePending = false;
    private byte[] lastJpeg;
    private int lastJpegW;
    private int lastJpegH;

    private final MediaProjection.Callback projectionCallback = new MediaProjection.Callback() {
        @Override
        public void onStop() {
            Log.i(TAG, "MediaProjection stopped by system");
            running = false;
        }
    };

    private final Runnable heartbeatRunnable = new Runnable() {
        @Override
        public void run() {
            if (!running) {
                return;
            }
            try {
                FrameListener listener = frameListener;
                long now = SystemClock.uptimeMillis();
                byte[] jpeg = lastJpeg;
                if (listener != null && jpeg != null && now - lastSentMs >= HEARTBEAT_MS) {
                    lastSentMs = now;
                    listener.onFrame(jpeg, lastJpegW, lastJpegH);
                }
            } catch (Throwable ignored) {
            }
            handler.postDelayed(this, 1000L);
        }
    };

    private final Runnable recreateRunnable = new Runnable() {
        @Override
        public void run() {
            recreatePending = false;
            if (!running) {
                return;
            }
            recreateDisplay();
        }
    };

    public ScreenStreamCapturer(Context context, int resultCode, Intent consentData) {
        this.appContext = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        this.resultCode = resultCode;
        this.consentData = consentData;
        this.thread = new HandlerThread("skypilot-live-capture");
        this.thread.start();
        this.handler = new Handler(thread.getLooper());
    }

    public void setFrameListener(FrameListener listener) {
        this.frameListener = listener;
    }

    public boolean isRunning() {
        return running;
    }

    public int getFrameWidth() {
        return outW;
    }

    public int getFrameHeight() {
        return outH;
    }

    public int getScreenWidth() {
        return screenW;
    }

    public int getScreenHeight() {
        return screenH;
    }

    /** Starts the projection on the capture thread. Returns true when started. */
    public boolean start() {
        if (running) {
            return true;
        }
        try {
            MediaProjectionManager manager = (MediaProjectionManager)
                    appContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (manager == null || consentData == null) {
                Log.w(TAG, "MediaProjectionManager or consent data unavailable");
                stop();
                return false;
            }
            projection = manager.getMediaProjection(resultCode, consentData);
            if (projection == null) {
                Log.w(TAG, "getMediaProjection returned null");
                stop();
                return false;
            }
            running = true;
            handler.post(() -> {
                if (!running) {
                    return;
                }
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        // Android 14+ requires the callback to be registered
                        // before createVirtualDisplay().
                        projection.registerCallback(projectionCallback, handler);
                    } else {
                        projection.registerCallback(projectionCallback, handler);
                    }
                    readDisplayMetrics();
                    createDisplayLocked();
                    registerRotationListeners();
                    handler.removeCallbacks(heartbeatRunnable);
                    handler.postDelayed(heartbeatRunnable, 1000L);
                } catch (Throwable t) {
                    Log.e(TAG, "failed to create VirtualDisplay", t);
                    running = false;
                }
            });
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "cannot start MediaProjection", t);
            running = false;
            stop();
            return false;
        }
    }

    public void stop() {
        running = false;
        frameListener = null;
        handler.removeCallbacks(heartbeatRunnable);
        handler.removeCallbacks(recreateRunnable);
        try {
            if (displayManager != null && displayListenerRegistered) {
                displayManager.unregisterDisplayListener(displayListener);
            }
        } catch (Exception ignored) {
        }
        displayListenerRegistered = false;
        if (receiverRegistered) {
            try {
                appContext.unregisterReceiver(configReceiver);
            } catch (Exception ignored) {
            }
        }
        receiverRegistered = false;
        handler.post(() -> {
            releaseDisplayLocked();
            if (projection != null) {
                try {
                    projection.unregisterCallback(projectionCallback);
                } catch (Exception ignored) {
                }
                try {
                    projection.stop();
                } catch (Exception ignored) {
                }
                projection = null;
            }
            thread.quitSafely();
        });
    }

    // --------------------------------------------------------------- internals

    private void readDisplayMetrics() {
        DisplayMetrics dm = new DisplayMetrics();
        try {
            WindowManager wm = (WindowManager) appContext.getSystemService(Context.WINDOW_SERVICE);
            Display display = wm == null ? null : wm.getDefaultDisplay();
            if (display != null) {
                display.getRealMetrics(dm);
            }
        } catch (Exception ignored) {
        }
        if (dm.widthPixels <= 0 || dm.heightPixels <= 0) {
            dm = appContext.getResources().getDisplayMetrics();
        }
        screenW = Math.max(1, dm.widthPixels);
        screenH = Math.max(1, dm.heightPixels);
    }

    private void computeOutputSize() {
        readDisplayMetrics();
        int maxSide = Math.max(screenW, screenH);
        float scale = Math.min(1f, (float) MAX_DIMENSION / (float) maxSide);
        outW = Math.max(2, Math.round(screenW * scale));
        outH = Math.max(2, Math.round(screenH * scale));
    }

    private void createDisplayLocked() {
        if (projection == null || !running) {
            return;
        }
        computeOutputSize();
        releaseDisplayLocked();
        try {
            imageReader = ImageReader.newInstance(outW, outH, PixelFormat.RGBA_8888, MAX_IMAGES);
            imageReader.setOnImageAvailableListener(this::onImageAvailable, handler);
            int densityDpi = Math.max(120, Math.round(
                    appContext.getResources().getDisplayMetrics().densityDpi
                            * ((float) Math.max(outW, outH) / (float) Math.max(screenW, screenH))));
            Surface surface = imageReader.getSurface();
            virtualDisplay = projection.createVirtualDisplay(
                    "SkyPilotLive",
                    outW, outH, densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    surface, null, handler);
            Log.i(TAG, "live capture started " + outW + "x" + outH
                    + " (screen " + screenW + "x" + screenH + ")");
        } catch (Throwable t) {
            Log.e(TAG, "createVirtualDisplay failed", t);
            releaseDisplayLocked();
            running = false;
        }
    }

    private void releaseDisplayLocked() {
        if (virtualDisplay != null) {
            try {
                virtualDisplay.release();
            } catch (Exception ignored) {
            }
            virtualDisplay = null;
        }
        if (imageReader != null) {
            try {
                imageReader.setOnImageAvailableListener(null, null);
                imageReader.close();
            } catch (Exception ignored) {
            }
            imageReader = null;
        }
    }

    private void registerRotationListeners() {
        try {
            displayManager = (DisplayManager)
                    appContext.getSystemService(Context.DISPLAY_SERVICE);
            if (displayManager != null && !displayListenerRegistered) {
                displayListener = new DisplayManager.DisplayListener() {
                    @Override
                    public void onDisplayAdded(int displayId) {
                    }

                    @Override
                    public void onDisplayRemoved(int displayId) {
                    }

                    @Override
                    public void onDisplayChanged(int displayId) {
                        if (displayId == Display.DEFAULT_DISPLAY) {
                            scheduleRecreate();
                        }
                    }
                };
                displayManager.registerDisplayListener(displayListener, handler);
                displayListenerRegistered = true;
            }
        } catch (Exception e) {
            Log.w(TAG, "cannot register display listener", e);
        }
        try {
            if (configReceiver == null) {
                configReceiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        scheduleRecreate();
                    }
                };
            }
            if (!receiverRegistered) {
                IntentFilter filter = new IntentFilter(Intent.ACTION_CONFIGURATION_CHANGED);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appContext.registerReceiver(configReceiver, filter,
                            Context.RECEIVER_NOT_EXPORTED);
                } else {
                    appContext.registerReceiver(configReceiver, filter);
                }
                receiverRegistered = true;
            }
        } catch (Exception e) {
            Log.w(TAG, "cannot register config receiver", e);
        }
    }

    private void scheduleRecreate() {
        if (!running || recreatePending) {
            return;
        }
        recreatePending = true;
        handler.postDelayed(recreateRunnable, 280L);
    }

    private void recreateDisplay() {
        if (!running || projection == null) {
            return;
        }
        int oldW = outW;
        int oldH = outH;
        readDisplayMetrics();
        int maxSide = Math.max(screenW, screenH);
        float scale = Math.min(1f, (float) MAX_DIMENSION / (float) maxSide);
        int newW = Math.max(2, Math.round(screenW * scale));
        int newH = Math.max(2, Math.round(screenH * scale));
        if (newW == oldW && newH == oldH) {
            // Display metrics changed but orientation/size did not: still keep
            // overlay bounds fresh.
            PointerOverlay.onDisplayChanged();
            InkOverlay.onDisplayChanged();
            return;
        }
        Log.i(TAG, "rotation/config change: recreating capture "
                + oldW + "x" + oldH + " -> " + newW + "x" + newH);
        createDisplayLocked();
        lastSentHash = Long.MIN_VALUE;
        lastSentMs = 0L;
        PointerOverlay.onDisplayChanged();
        InkOverlay.onDisplayChanged();
    }

    // ------------------------------------------------------------ frame capture

    private void onImageAvailable(ImageReader reader) {
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image == null) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            if (now - lastProcessedMs < FRAME_INTERVAL_MS - 40L) {
                return;
            }
            lastProcessedMs = now;
            if (!running) {
                return;
            }
            // Banking / UPI Auto-Shield: pause frame emission completely while
            // a protected app or password field is foreground.
            if (SafetyGate.isShieldActive(appContext)
                    || ScreenAgentService.isProtectedScreenActive()) {
                return;
            }
            FrameListener listener = frameListener;
            if (listener == null) {
                return;
            }
            processImage(image, listener, now);
        } catch (Throwable t) {
            Log.w(TAG, "frame processing error", t);
        } finally {
            if (image != null) {
                try {
                    image.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void processImage(Image image, FrameListener listener, long now) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer buffer = plane.getBuffer();
        int width = image.getWidth();
        int height = image.getHeight();
        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();
        if (width <= 0 || height <= 0 || pixelStride < 4) {
            return;
        }
        byte[] pixels = new byte[width * height * 4];
        ByteBuffer dup = buffer.duplicate();
        dup.rewind();
        if (rowStride == width * pixelStride) {
            int copyLen = Math.min(pixels.length, dup.remaining());
            dup.get(pixels, 0, copyLen);
        } else {
            for (int y = 0; y < height; y++) {
                int srcPos = y * rowStride;
                if (srcPos + width * pixelStride > dup.limit()) {
                    break;
                }
                dup.position(srcPos);
                dup.get(pixels, y * width * 4, width * 4);
            }
        }

        // Fast sampled byte hash for frame deduplication.
        long hash = 1469598103934665603L;
        int step = Math.max(4, pixels.length / 2048);
        for (int i = 0; i < pixels.length; i += step) {
            hash ^= (pixels[i] & 0xFF);
            hash *= 1099511628211L;
        }
        boolean same = (hash == lastSentHash);
        boolean heartbeat = now - lastSentMs >= HEARTBEAT_MS;
        if (same && !heartbeat) {
            return;
        }

        Bitmap bitmap = null;
        try {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(pixels));
            ByteArrayOutputStream jpeg = new ByteArrayOutputStream(16384);
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, jpeg)) {
                return;
            }
            lastSentHash = hash;
            lastSentMs = now;
            byte[] bytes = jpeg.toByteArray();
            lastJpeg = bytes;
            lastJpegW = width;
            lastJpegH = height;
            listener.onFrame(bytes, width, height);
        } catch (Throwable t) {
            Log.w(TAG, "JPEG encode failed", t);
        } finally {
            if (bitmap != null) {
                try {
                    bitmap.recycle();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
