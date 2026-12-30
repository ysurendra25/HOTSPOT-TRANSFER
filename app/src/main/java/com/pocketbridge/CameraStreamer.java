package com.pocketbridge;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * The phone camera as a webcam window for the laptop browser: a Camera2
 * preview at 720p, handed over as JPEG frames the server streams as MJPEG
 * (same framing as the screen stream). Only the newest frame is kept — a
 * viewer that falls behind sees a lower frame rate, never a growing delay.
 * Started and stopped explicitly from the Desk tab, behind the camera
 * feature switch and the CAMERA permission.
 */
final class CameraStreamer {
    private static final int WIDTH = 1280;
    private static final int HEIGHT = 720;

    private final Object lock = new Object();
    private CameraDevice device;
    private CameraCaptureSession session;
    private ImageReader reader;
    private HandlerThread thread;
    private Handler handler;
    private volatile byte[] latestFrame;
    private volatile long sequence;
    private volatile boolean running;
    private volatile boolean closed;

    boolean isRunning() {
        return running;
    }

    long sequence() {
        return sequence;
    }

    byte[] latest() {
        return latestFrame;
    }

    /** The newest frame after {@code afterSequence}, or null on timeout/stop. */
    byte[] awaitFrame(long afterSequence, long timeoutMs) throws InterruptedException {
        synchronized (lock) {
            long deadline = System.currentTimeMillis() + Math.max(0, timeoutMs);
            while ((latestFrame == null || sequence <= afterSequence) && !closed) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) break;
                lock.wait(remaining);
            }
            return latestFrame != null && sequence > afterSequence ? latestFrame : null;
        }
    }

    boolean awaitRunning(long timeoutMs) throws InterruptedException {
        synchronized (lock) {
            long deadline = System.currentTimeMillis() + Math.max(0, timeoutMs);
            while (!running && !closed) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) break;
                lock.wait(remaining);
            }
            return running;
        }
    }

    private static String pickCamera(CameraManager manager) {
        try {
            String first = null;
            for (String id : manager.getCameraIdList()) {
                if (first == null) first = id;
                CameraCharacteristics characteristics = manager.getCameraCharacteristics(id);
                Integer facing = characteristics.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) return id;
            }
            return first;
        } catch (CameraAccessException unavailable) {
            return null;
        }
    }

    /** Opens the back camera and starts delivering JPEG frames. False when permission/camera is unavailable. */
    synchronized boolean start(Context context) {
        if (running) return true;
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        try {
            CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
            if (manager == null) return false;
            String cameraId = pickCamera(manager);
            if (cameraId == null) return false;
            if (thread == null) {
                thread = new HandlerThread("PocketBridge-camera");
                thread.start();
                handler = new Handler(thread.getLooper());
            }
            reader = ImageReader.newInstance(WIDTH, HEIGHT, ImageFormat.JPEG, 3);
            reader.setOnImageAvailableListener(imageReader -> {
                Image image = null;
                try {
                    image = imageReader.acquireLatestImage();
                    if (image == null) return;
                    ByteBuffer buffer = image.getPlanes()[0].getBuffer();
                    byte[] bytes = new byte[buffer.remaining()];
                    buffer.get(bytes);
                    synchronized (lock) {
                        latestFrame = bytes;
                        sequence++;
                        lock.notifyAll();
                    }
                } catch (Exception ignored) {
                    // A dropped frame only costs a little smoothness.
                } finally {
                    if (image != null) image.close();
                }
            }, handler);
            closed = false;
            manager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice camera) {
                    device = camera;
                    try {
                        List<Surface> surfaces = new ArrayList<>();
                        surfaces.add(reader.getSurface());
                        camera.createCaptureSession(surfaces, new CameraCaptureSession.StateCallback() {
                            @Override public void onConfigured(CameraCaptureSession configured) {
                                session = configured;
                                try {
                                    CaptureRequest.Builder builder =
                                            camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                                    builder.addTarget(reader.getSurface());
                                    builder.set(CaptureRequest.CONTROL_AF_MODE,
                                            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                                    configured.setRepeatingRequest(builder.build(), null, handler);
                                    synchronized (lock) {
                                        running = true;
                                        lock.notifyAll();
                                    }
                                } catch (Exception failed) {
                                    synchronized (lock) { lock.notifyAll(); }
                                }
                            }

                            @Override public void onConfigureFailed(CameraCaptureSession failed) {
                                synchronized (lock) { lock.notifyAll(); }
                            }
                        }, handler);
                    } catch (Exception failed) {
                        synchronized (lock) { lock.notifyAll(); }
                    }
                }

                @Override public void onDisconnected(CameraDevice camera) {
                    camera.close();
                    synchronized (lock) {
                        running = false;
                        lock.notifyAll();
                    }
                }

                @Override public void onError(CameraDevice camera, int error) {
                    camera.close();
                    synchronized (lock) {
                        running = false;
                        lock.notifyAll();
                    }
                }
            }, handler);
            return true;
        } catch (Exception failed) {
            stop();
            return false;
        }
    }

    synchronized void stop() {
        closed = true;
        synchronized (lock) {
            running = false;
            lock.notifyAll();
        }
        try { if (session != null) session.close(); } catch (Exception ignored) { }
        session = null;
        try { if (device != null) device.close(); } catch (Exception ignored) { }
        device = null;
        try { if (reader != null) reader.close(); } catch (Exception ignored) { }
        reader = null;
        if (thread != null) {
            thread.quitSafely();
            thread = null;
            handler = null;
        }
    }
}
