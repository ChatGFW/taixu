package com.ai.assistance.shower;

import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.ImageReader;
import android.os.Build;
import android.os.Process;
import android.view.Surface;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;

/**
 * 跨 ROM（含小米澎湃 OS 1–4 / Android 14–16）虚拟屏构建器：
 * - ImageReader HardwareBuffer usage 多级兜底，防止 Gralloc 拒绝特定 usage 组合；
 * - Trusted 档先遍历可用宿主包身份，再退回 Untrusted 与纯公共 SDK 标志位；
 * - 同时拦截 SecurityException / IllegalArgumentException 等运行时异常；
 * - 若客户端预置 Surface 失效或已被其他生产者占用，自动回退到离屏 ImageReader Surface。
 */
final class VirtualDisplayCreator {
    /** CPU_READ_OFTEN(3) | GPU_SAMPLED_IMAGE(256) | GPU_COLOR_OUTPUT(512)。 */
    private static final long USAGE_GPU_SAMPLER_COLOR_CPU = 3L | 256L | 512L;
    private static final long OFFSCREEN_USAGE_LEGACY = 514L;

    private static final int FLAG_PUBLIC = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC; // 1
    private static final int FLAG_PRESENTATION = DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION; // 2
    private static final int FLAG_OWN_CONTENT_ONLY = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY; // 8
    private static final int FLAG_SUPPORTS_TOUCH = 1 << 6; // 64
    private static final int FLAG_ROTATES_WITH_CONTENT = 1 << 7; // 128
    private static final int FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 << 8; // 256
    private static final int FLAG_SYSTEM_DECORATIONS = 1 << 9; // 512
    private static final int FLAG_TRUSTED = 1 << 10; // 1024
    private static final int FLAG_OWN_DISPLAY_GROUP = 1 << 11; // 2048
    private static final int FLAG_ALWAYS_UNLOCKED = 1 << 12; // 4096
    private static final int FLAG_TOUCH_FEEDBACK_DISABLED = 1 << 13; // 8192
    private static final int FLAG_OWN_FOCUS = 1 << 14; // 16384
    private static final int FLAG_DEVICE_DISPLAY_GROUP = 1 << 15; // 32768
    private static final int FLAG_STEAL_TOP_FOCUS_DISABLED = 1 << 16; // 65536

    private static final int FLAGS_TRUSTED_HOST = 15689;
    private static final int FLAGS_SECONDARY_HOME = 16201;
    private static final int FLAGS_LEGACY_SCRCPY =
            FLAG_PUBLIC | FLAG_PRESENTATION | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH
                    | FLAG_ROTATES_WITH_CONTENT | FLAG_DESTROY_CONTENT_ON_REMOVAL
                    | FLAG_TRUSTED | FLAG_OWN_DISPLAY_GROUP | FLAG_ALWAYS_UNLOCKED
                    | FLAG_TOUCH_FEEDBACK_DISABLED; // 15819 (0x3dcb)
    private static final int FLAGS_TRUSTED_MINIMAL =
            FLAG_PUBLIC | FLAG_PRESENTATION | FLAG_OWN_CONTENT_ONLY
                    | FLAG_SUPPORTS_TOUCH | FLAG_DESTROY_CONTENT_ON_REMOVAL | FLAG_TRUSTED; // 1355
    private static final int FLAGS_UNTRUSTED_TOUCH_FEEDBACK = 8521;
    private static final int FLAGS_UNTRUSTED_TOUCH =
            FLAG_PUBLIC | FLAG_PRESENTATION | FLAG_OWN_CONTENT_ONLY
                    | FLAG_SUPPORTS_TOUCH | FLAG_DESTROY_CONTENT_ON_REMOVAL; // 331
    private static final int FLAGS_SDK_PUBLIC_PRESENTATION =
            FLAG_PUBLIC | FLAG_PRESENTATION | FLAG_OWN_CONTENT_ONLY; // 11
    private static final int FLAGS_SDK_PUBLIC_MINIMAL =
            FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY; // 9

    static final class CreatedDisplay {
        final VirtualDisplay virtualDisplay;
        final String ownerPackage;
        final boolean trusted;
        final boolean hasSecondaryHome;
        final boolean usedClientSurface;
        final int flags;

        CreatedDisplay(
                VirtualDisplay virtualDisplay,
                String ownerPackage,
                boolean trusted,
                boolean hasSecondaryHome,
                boolean usedClientSurface,
                int flags
        ) {
            this.virtualDisplay = virtualDisplay;
            this.ownerPackage = ownerPackage;
            this.trusted = trusted;
            this.hasSecondaryHome = hasSecondaryHome;
            this.usedClientSurface = usedClientSurface;
            this.flags = flags;
        }
    }

    private static final class FlagCandidate {
        final String name;
        final int flags;
        final boolean trusted;
        final boolean secondaryHome;

        FlagCandidate(String name, int flags, boolean trusted, boolean secondaryHome) {
            this.name = name;
            this.flags = flags;
            this.trusted = trusted;
            this.secondaryHome = secondaryHome;
        }
    }

    private VirtualDisplayCreator() {}

    static ImageReader createOffscreenReader(int w, int h) {
        if (Build.VERSION.SDK_INT >= 29) {
            for (long usage : new long[]{USAGE_GPU_SAMPLER_COLOR_CPU, OFFSCREEN_USAGE_LEGACY}) {
                try {
                    return ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2, usage);
                } catch (Throwable t) {
                    ServerLog.d("ImageReader usage=" + usage + " rejected: " + t, null);
                }
            }
        }
        return ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
    }

    static CreatedDisplay createVirtualDisplay(
            Context context,
            String displayName,
            int w,
            int h,
            int dpi,
            Surface preferredClient,
            Surface offscreenSurface,
            boolean wantSecondaryHome
    ) throws Exception {
        List<String> owners = candidateOwnerPackages(context);
        List<Surface> surfaces = new ArrayList<>(2);
        boolean clientValid = preferredClient != null && preferredClient.isValid();
        if (clientValid) {
            surfaces.add(preferredClient);
        }
        surfaces.add(offscreenSurface);

        Throwable lastError = null;
        // 先跑全部 Trusted 档（遍历候选 owner），确保 Root 等高权限下优先拿到 Trusted 虚拟屏；
        // 全部被拒（如 Android 15+/澎湃 Shizuku 收回 ADD_TRUSTED_DISPLAY）再平滑降级 Untrusted。
        for (boolean trustedPhase : new boolean[]{true, false}) {
            List<FlagCandidate> tiers = buildFlagTiers(wantSecondaryHome, trustedPhase);
            for (String owner : owners) {
                DisplayManager dm;
                try {
                    dm = createOwnedDisplayManager(context, owner);
                } catch (Throwable dmErr) {
                    lastError = dmErr;
                    ServerLog.d("createOwnedDisplayManager failed owner=" + owner + ": " + dmErr, dmErr);
                    continue;
                }
                for (FlagCandidate tier : tiers) {
                    for (int sIdx = 0; sIdx < surfaces.size(); sIdx++) {
                        Surface targetSurface = surfaces.get(sIdx);
                        boolean usingClient = clientValid && sIdx == 0;
                        try {
                            VirtualDisplay vd = dm.createVirtualDisplay(
                                    displayName, w, h, dpi, targetSurface, tier.flags);
                            if (vd != null && vd.getDisplay() != null) {
                                return new CreatedDisplay(
                                        vd,
                                        owner,
                                        tier.trusted,
                                        tier.secondaryHome,
                                        usingClient,
                                        tier.flags);
                            }
                            if (vd != null) {
                                try {
                                    vd.release();
                                } catch (Throwable ignored) {
                                }
                            }
                            ServerLog.d("createVirtualDisplay returned null tier=" + tier.name
                                    + " flags=" + tier.flags + " owner=" + owner
                                    + " clientSurface=" + usingClient, null);
                        } catch (Throwable t) {
                            lastError = t;
                            ServerLog.d("createVirtualDisplay rejected tier=" + tier.name
                                    + " flags=" + tier.flags + " owner=" + owner
                                    + " clientSurface=" + usingClient + ": " + t, null);
                            // 若并非客户端 Surface 自身异常（而是权限/标志位被拒），不必对同一 tier 再试 offscreenSurface
                            if (!(usingClient && isSurfaceError(t))) {
                                break;
                            }
                        }
                    }
                }
            }
        }
        if (lastError instanceof Exception) {
            throw (Exception) lastError;
        }
        throw new IllegalStateException(
                "All createVirtualDisplay tiers failed"
                        + (lastError != null ? ": " + lastError : ""),
                lastError);
    }

    private static boolean isSurfaceError(Throwable t) {
        if (!(t instanceof IllegalArgumentException || t instanceof IllegalStateException)) {
            return false;
        }
        String msg = t.getMessage();
        if (msg == null) return true;
        String lower = msg.toLowerCase();
        return lower.contains("surface") || lower.contains("buffer") || lower.contains("abandoned");
    }

    private static List<FlagCandidate> buildFlagTiers(boolean secondaryHome, boolean trustedPhase) {
        List<FlagCandidate> list = new ArrayList<>();
        int baseTrusted = secondaryHome ? FLAGS_SECONDARY_HOME : FLAGS_TRUSTED_HOST;
        if (trustedPhase) {
            if (Build.VERSION.SDK_INT >= 34) {
                list.add(new FlagCandidate(
                        "trusted-api34-no-steal",
                        baseTrusted | FLAG_OWN_FOCUS | FLAG_STEAL_TOP_FOCUS_DISABLED,
                        true,
                        secondaryHome));
                int scrcpyBase = FLAGS_LEGACY_SCRCPY | (secondaryHome ? FLAG_SYSTEM_DECORATIONS : 0);
                list.add(new FlagCandidate(
                        "trusted-api34-device-group",
                        scrcpyBase | FLAG_OWN_FOCUS | FLAG_DEVICE_DISPLAY_GROUP,
                        true,
                        secondaryHome));
                list.add(new FlagCandidate(
                        "trusted-api34-own-focus",
                        baseTrusted | FLAG_OWN_FOCUS,
                        true,
                        secondaryHome));
            }
            list.add(new FlagCandidate("trusted-base", baseTrusted, true, secondaryHome));
            list.add(new FlagCandidate(
                    "trusted-minimal",
                    FLAGS_TRUSTED_MINIMAL | (secondaryHome ? FLAG_SYSTEM_DECORATIONS : 0),
                    true,
                    secondaryHome));
        } else {
            list.add(new FlagCandidate(
                    "untrusted-touch-feedback", FLAGS_UNTRUSTED_TOUCH_FEEDBACK, false, false));
            list.add(new FlagCandidate(
                    "untrusted-touch", FLAGS_UNTRUSTED_TOUCH, false, false));
            list.add(new FlagCandidate(
                    "sdk-public-presentation", FLAGS_SDK_PUBLIC_PRESENTATION, false, false));
            list.add(new FlagCandidate(
                    "sdk-public-minimal", FLAGS_SDK_PUBLIC_MINIMAL, false, false));
        }
        return list;
    }

    private static List<String> candidateOwnerPackages(Context context) {
        int uid = Process.myUid();
        List<String> owners = new ArrayList<>(3);
        if (uid == 1000) {
            owners.add("android");
            return owners;
        }
        if (uid == 2000) {
            owners.add("com.android.shell");
            return owners;
        }
        if (uid == 0) {
            // Root (uid=0)：AOSP validatePackageName 放行任意包名；部分定制 ROM 按包名校验签名权限或 AppOps，
            // 依次尝试 com.android.shell 与 android 以兼容两种校验策略。
            owners.add("com.android.shell");
            owners.add("android");
            return owners;
        }
        String pkg = context.getPackageName();
        owners.add(pkg != null && !pkg.isEmpty() ? pkg : "com.android.shell");
        return owners;
    }

    private static DisplayManager createOwnedDisplayManager(Context context, String ownerPackage)
            throws Exception {
        Context owned = new OwnerPackageContext(context, ownerPackage);
        try {
            Constructor<DisplayManager> ctor =
                    DisplayManager.class.getDeclaredConstructor(Context.class);
            ctor.setAccessible(true);
            return ctor.newInstance(owned);
        } catch (Throwable ctorErr) {
            ServerLog.d("DisplayManager(Context) reflection fallback: " + ctorErr, null);
            Object dm = owned.getSystemService(Context.DISPLAY_SERVICE);
            if (dm instanceof DisplayManager) {
                return (DisplayManager) dm;
            }
            if (ctorErr instanceof Exception) throw (Exception) ctorErr;
            throw new RuntimeException(ctorErr);
        }
    }

    private static final class OwnerPackageContext extends ContextWrapper {
        private final String ownerPackage;

        OwnerPackageContext(Context base, String ownerPackage) {
            super(base);
            this.ownerPackage = ownerPackage;
        }

        @Override
        public String getPackageName() {
            return ownerPackage;
        }

        @Override
        public String getOpPackageName() {
            return ownerPackage;
        }

        @Override
        public int getDeviceId() {
            return 0;
        }

        @Override
        public AttributionSource getAttributionSource() {
            if (Build.VERSION.SDK_INT < 31) {
                return super.getAttributionSource();
            }
            return new AttributionSource.Builder(Process.myUid())
                    .setPackageName(ownerPackage)
                    .build();
        }
    }
}
