package com.ai.assistance.shower;

import android.content.Context;
import android.graphics.Bitmap;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;

/**
 * VirtualDisplay 会话管理：离屏 ImageReader 兜底、IME+windowing 策略与客户端 Surface 直挂。
 * 建屏标志位与跨 ROM 降级由 {@link VirtualDisplayCreator} 负责。
 */
final class DisplaySession {
    /** 与宿主 ImagePayloadCompressor.MAX_EDGE_PX 对齐，保证模型看到够清的坐标参考。 */
    private static final int CAPTURE_MAX_EDGE = 1280;
    /** 与宿主 ImagePayloadCompressor.JPEG_QUALITY 对齐。 */
    private static final int CAPTURE_JPEG_QUALITY = 80;
    private static final long CAPTURE_WAIT_MS = 1000L;
    /** 须匹配宿主 VirtualDisplayIdentity 的 ShowerVirtualDisplay- 前缀，否则 screencap 物理屏解析失败。 */
    private static final String DISPLAY_NAME = "ShowerVirtualDisplay-twin";

    final int displayId;
    final int width;
    final int height;
    final int dpi;
    final InputController input;
    /** trusted && 系统 secondary-home 可用 → 跳过自定义 backdrop */
    final boolean hasSecondaryHome;
    private final VirtualDisplay virtualDisplay;
    private final ImageReader imageReader;
    private final HandlerThread offscreenThread;
    private final Object offscreenLock = new Object();
    private Image latestOffscreen;
    /** 包内可见：创建时若已直挂客户端 Surface 可直接赋值。 */
    Surface clientSurface;
    private final boolean trusted;

    private DisplaySession(
            int displayId,
            int width,
            int height,
            int dpi,
            VirtualDisplay virtualDisplay,
            ImageReader imageReader,
            HandlerThread offscreenThread,
            InputController input,
            boolean trusted,
            boolean hasSecondaryHome
    ) {
        this.displayId = displayId;
        this.width = width;
        this.height = height;
        this.dpi = dpi;
        this.virtualDisplay = virtualDisplay;
        this.imageReader = imageReader;
        this.offscreenThread = offscreenThread;
        this.input = input;
        this.trusted = trusted;
        this.hasSecondaryHome = hasSecondaryHome;
    }

    /**
     * @param preferredClient 非空且 valid 时优先挂客户端 Surface，否则先挂 ImageReader 占位。
     */
    static DisplaySession create(
            Context context, int width, int height, int dpi, Surface preferredClient
    ) throws Exception {
        int w = ((width + 15) / 16) * 16;
        int h = ((height + 15) / 16) * 16;

        HandlerThread offscreen = new HandlerThread("guest-offscreen");
        offscreen.start();
        ImageReader reader = null;
        VirtualDisplay vd = null;
        boolean succeeded = false;
        try {
            Handler handler = new Handler(offscreen.getLooper());
            reader = VirtualDisplayCreator.createOffscreenReader(w, h);
            // 严禁开启 FLAG_SYSTEM_DECORATIONS / 拉起系统 SecondaryDisplayLauncher：
            // ColorOS/OEM 系统的 SecondaryDisplayLauncher（com.android.launcher）与主屏桌面共用同一份
            // launcher.db，在虚拟屏拉起并在高内存压力/LMK 下重启会损坏或重置主屏桌面图标与文件夹。
            // 统一使用太墟自带的隔离桌面 TwinLauncherActivity。
            boolean wantSecondaryHome = false;
            ServerLog.d(
                    "secondary home disabled (using TwinLauncherActivity) preferredValid="
                            + (preferredClient != null && preferredClient.isValid()),
                    null);

            VirtualDisplayCreator.CreatedDisplay created = VirtualDisplayCreator.createVirtualDisplay(
                    context,
                    DISPLAY_NAME,
                    w,
                    h,
                    dpi,
                    preferredClient,
                    reader.getSurface(),
                    wantSecondaryHome);
            vd = created.virtualDisplay;
            int id = vd.getDisplay().getDisplayId();
            applyImePolicy(id);
            applyWindowingMode(id);
            DisplayKeepAwake.pulse(id);

            InputController input = new InputController();
            input.setDisplayId(id);
            ServerLog.d(
                    "Created virtual display id=" + id + " size=" + w + "x" + h
                            + " owner=" + created.ownerPackage
                            + " trusted=" + created.trusted
                            + " flags=" + created.flags
                            + " secondaryHome=" + created.hasSecondaryHome
                            + " clientBoot=" + created.usedClientSurface
                            + " name=" + DISPLAY_NAME,
                    null);
            final DisplaySession session = new DisplaySession(
                    id, w, h, dpi, vd, reader, offscreen, input,
                    created.trusted, created.hasSecondaryHome);
            if (created.usedClientSurface) {
                session.clientSurface = preferredClient;
            }
            reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader imageReader) {
                    session.acceptOffscreenFrame(imageReader);
                }
            }, handler);
            succeeded = true;
            return session;
        } finally {
            if (!succeeded) {
                if (vd != null) {
                    try {
                        vd.release();
                    } catch (Throwable ignored) {
                    }
                }
                if (reader != null) {
                    try {
                        reader.close();
                    } catch (Throwable ignored) {
                    }
                }
                try {
                    offscreen.quitSafely();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private void acceptOffscreenFrame(ImageReader imageReader) {
        Image img;
        try {
            img = imageReader.acquireLatestImage();
        } catch (Throwable ignored) {
            return;
        }
        if (img == null) return;
        synchronized (offscreenLock) {
            if (latestOffscreen != null) {
                try {
                    latestOffscreen.close();
                } catch (Throwable ignored) {
                }
            }
            latestOffscreen = img;
        }
    }

    private static void applyImePolicy(int displayId) {
        try {
            Object wmg = windowManagerGlobal();
            Method m = wmg.getClass().getMethod("setDisplayImePolicy", int.class, int.class);
            m.invoke(wmg, displayId, 0);
        } catch (Throwable t) {
            ServerLog.d("ime policy: " + t, null);
        }
    }

    private static void applyWindowingMode(int displayId) {
        try {
            Object wmg = windowManagerGlobal();
            Method m = wmg.getClass().getMethod("setWindowingMode", int.class, int.class);
            m.invoke(wmg, displayId, 1);
        } catch (Throwable t) {
            ServerLog.d("windowing mode: " + t, null);
        }
    }

    private static Object windowManagerGlobal() throws Exception {
        Class<?> cls = Class.forName("android.view.WindowManagerGlobal");
        Method get = cls.getMethod("getInstance");
        return get.invoke(null);
    }

    synchronized void setClientSurface(Surface surface) {
        if (surface != null && !surface.isValid()) {
            ServerLog.d(
                    "setClientSurface ignored: invalid surface display=" + displayId, null);
            return;
        }
        clientSurface = surface;
        Surface target = surface != null ? surface : imageReader.getSurface();
        virtualDisplay.setSurface(target);
        if (surface != null) {
            DisplayKeepAwake.pulse(displayId);
        }
        ServerLog.d(
                "setClientSurface display=" + displayId + " attached=" + (surface != null)
                        + " trusted=" + trusted + " secondaryHome=" + hasSecondaryHome,
                null);
    }

    /**
     * 预览挂着时短暂切到 ImageReader 取帧，再挂回客户端 Surface。
     * 画质对齐宿主 ImagePayloadCompressor：长边 1280、JPEG 80，避免模型看糊图点偏。
     */
    synchronized byte[] captureJpeg() {
        Surface restore = clientSurface;
        boolean switched = false;
        try {
            if (restore != null) {
                virtualDisplay.setSurface(imageReader.getSurface());
                switched = true;
                synchronized (offscreenLock) {
                    if (latestOffscreen != null) {
                        try {
                            latestOffscreen.close();
                        } catch (Throwable ignored) {
                        }
                        latestOffscreen = null;
                    }
                }
            }
            Image snapshot = null;
            long deadline = System.currentTimeMillis() + CAPTURE_WAIT_MS;
            while (System.currentTimeMillis() < deadline) {
                synchronized (offscreenLock) {
                    if (latestOffscreen != null) {
                        snapshot = latestOffscreen;
                        latestOffscreen = null;
                        break;
                    }
                }
                try {
                    Thread.sleep(40L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (snapshot == null) {
                ServerLog.d("captureJpeg: no ImageReader frame display=" + displayId, null);
                return null;
            }
            try {
                return imageToJpeg(snapshot, CAPTURE_JPEG_QUALITY);
            } finally {
                try {
                    snapshot.close();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            ServerLog.d("captureJpeg failed: " + t.getMessage(), t);
            return null;
        } finally {
            if (switched) {
                // 必须挂回「最新」的客户端 Surface：取帧期间客户端可能已换 Surface（切页、TextureView 重建），
                // 进入时的快照 restore 这时已失效；旧代码拿 restore.isValid() 当开关，快照一失效就跳过还原，
                // VD 从此永久停在 ImageReader 上 —— 现象就是截图一直正常、预览永远全黑。
                Surface latest = clientSurface;
                boolean clientUsable = latest != null && latest.isValid();
                Surface target = clientUsable ? latest : imageReader.getSurface();
                if (target != restore) {
                    ServerLog.d("captureJpeg 还原目标改为最新 client surface, clientUsable=" + clientUsable, null);
                }
                try {
                    virtualDisplay.setSurface(target);
                } catch (Throwable t) {
                    ServerLog.d("captureJpeg restore surface failed: " + t.getMessage(), t);
                }
            }
        }
    }

    private static byte[] imageToJpeg(Image image, int quality) {
        int w = image.getWidth();
        int h = image.getHeight();
        Image.Plane[] planes = image.getPlanes();
        if (planes == null || planes.length == 0) return null;
        ByteBuffer buffer = planes[0].getBuffer();
        int pixelStride = planes[0].getPixelStride();
        int rowStride = planes[0].getRowStride();
        int rowPadding = rowStride - pixelStride * w;
        Bitmap bitmap = Bitmap.createBitmap(w + rowPadding / pixelStride, h, Bitmap.Config.ARGB_8888);
        bitmap.copyPixelsFromBuffer(buffer);
        Bitmap cropped = bitmap;
        if (bitmap.getWidth() != w) {
            cropped = Bitmap.createBitmap(bitmap, 0, 0, w, h);
            bitmap.recycle();
        }
        Bitmap scaled = cropped;
        if (w > CAPTURE_MAX_EDGE || h > CAPTURE_MAX_EDGE) {
            float scale = Math.min(CAPTURE_MAX_EDGE / (float) w, CAPTURE_MAX_EDGE / (float) h);
            int nw = Math.max(1, Math.round(w * scale));
            int nh = Math.max(1, Math.round(h * scale));
            scaled = Bitmap.createScaledBitmap(cropped, nw, nh, true);
            if (scaled != cropped) cropped.recycle();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out);
        scaled.recycle();
        return out.toByteArray();
    }

    synchronized void release() {
        try {
            virtualDisplay.release();
        } catch (Throwable t) {
            ServerLog.d("virtualDisplay.release failed: " + t.getMessage(), t);
        }
        synchronized (offscreenLock) {
            if (latestOffscreen != null) {
                try {
                    latestOffscreen.close();
                } catch (Throwable ignored) {
                }
                latestOffscreen = null;
            }
        }
        try {
            imageReader.close();
        } catch (Throwable t) {
            ServerLog.d("imageReader.close failed: " + t.getMessage(), t);
        }
        try {
            offscreenThread.quitSafely();
        } catch (Throwable t) {
            ServerLog.d("offscreenThread.quit failed: " + t.getMessage(), t);
        }
        clientSurface = null;
        input.setDisplayId(0);
    }
}
