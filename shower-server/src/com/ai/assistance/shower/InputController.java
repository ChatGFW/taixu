package com.ai.assistance.shower;

import android.os.IBinder;
import android.os.SystemClock;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * 虚拟屏输入注入器：
 * 1. Android 14+ / 澎湃 OS 优先走 InputManagerGlobal.getInstance()（兼容 2 参与 3 参重载）；
 * 2. 回退旧版 InputManager.getInstance()；
 * 3. 再回退 IInputManager Binder 直连；
 * 4. 构造绝不抛异常阻塞建屏，反射不可用或被安全策略拦截时退回 shell input -d 命令。
 */
final class InputController {
    private static final int MODE_ASYNC = 0;
    private static final int MODE_WAIT_FOR_RESULT = 1;
    private static final int INVALID_UID = -1;
    /** 普通点击按住时长；过短会被部分应用当成抖动忽略。 */
    private static final long TAP_HOLD_MS = 50L;

    private final Object target;
    private final Method injectMethod;
    private final boolean threeArgTargetUid;
    private final Method setDisplayIdMethod;
    private volatile int displayId;
    private volatile Runnable afterInject;
    /** touchDown/Move/Up 链路共用的 downTime；避免每次抬起都换新的 downTime。 */
    private long gestureDownTime;

    InputController() {
        Method setDisp = null;
        try {
            setDisp = InputEvent.class.getMethod("setDisplayId", int.class);
        } catch (NoSuchMethodException ignored) {
        }
        this.setDisplayIdMethod = setDisp;

        ResolvedInjector resolved = resolveInjector();
        this.target = resolved != null ? resolved.target : null;
        this.injectMethod = resolved != null ? resolved.method : null;
        this.threeArgTargetUid = resolved != null && resolved.threeArgs;
        if (resolved != null) {
            ServerLog.d("InputController ready via " + resolved.source
                    + " threeArgs=" + threeArgTargetUid
                    + " setDisplayId=" + (setDisp != null), null);
        } else {
            ServerLog.d("InputController reflection unavailable; will fallback to shell input", null);
        }
    }

    private static final class ResolvedInjector {
        final Object target;
        final Method method;
        final boolean threeArgs;
        final String source;

        ResolvedInjector(Object target, Method method, boolean threeArgs, String source) {
            this.target = target;
            this.method = method;
            this.threeArgs = threeArgs;
            this.source = source;
        }
    }

    private static ResolvedInjector resolveInjector() {
        // 1) Android 14+ / HyperOS：InputManagerGlobal.getInstance()
        ResolvedInjector global = trySingletonClass("android.hardware.input.InputManagerGlobal");
        if (global != null) return global;
        // 2) Android 13 及以下或保留兼容桥的 ROM：InputManager.getInstance()
        ResolvedInjector legacy = trySingletonClass("android.hardware.input.InputManager");
        if (legacy != null) return legacy;
        // 3) ServiceManager.getService("input") -> IInputManager
        return tryBinderService();
    }

    private static ResolvedInjector trySingletonClass(String className) {
        try {
            Class<?> cls = Class.forName(className);
            Method getInstance = cls.getDeclaredMethod("getInstance");
            getInstance.setAccessible(true);
            Object instance = getInstance.invoke(null);
            if (instance == null) return null;
            return findInjectMethod(cls, instance, className);
        } catch (Throwable t) {
            ServerLog.d("InputController probe " + className + " skipped: " + unwrap(t), null);
            return null;
        }
    }

    private static ResolvedInjector tryBinderService() {
        try {
            IBinder binder = (IBinder) Class.forName("android.os.ServiceManager")
                    .getDeclaredMethod("getService", String.class)
                    .invoke(null, "input");
            if (binder == null) return null;
            Object im = Class.forName("android.hardware.input.IInputManager$Stub")
                    .getDeclaredMethod("asInterface", IBinder.class)
                    .invoke(null, binder);
            if (im == null) return null;
            return findInjectMethod(im.getClass(), im, "IInputManager");
        } catch (Throwable t) {
            ServerLog.d("InputController probe IInputManager skipped: " + unwrap(t), null);
            return null;
        }
    }

    private static ResolvedInjector findInjectMethod(Class<?> cls, Object instance, String label) {
        try {
            Method twoArg = cls.getDeclaredMethod("injectInputEvent", InputEvent.class, int.class);
            twoArg.setAccessible(true);
            return new ResolvedInjector(instance, twoArg, false, label + "#injectInputEvent(2)");
        } catch (NoSuchMethodException ignored) {
        }
        for (String name : new String[]{"injectInputEvent", "injectInputEventToTarget"}) {
            try {
                Method threeArg = cls.getDeclaredMethod(
                        name, InputEvent.class, int.class, int.class);
                threeArg.setAccessible(true);
                return new ResolvedInjector(instance, threeArg, true, label + "#" + name + "(3)");
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    private static Throwable unwrap(Throwable t) {
        if (t instanceof InvocationTargetException && t.getCause() != null) {
            return t.getCause();
        }
        return t;
    }

    void setDisplayId(int id) {
        displayId = id;
        ServerLog.d("InputController.setDisplayId: " + id, null);
    }

    void setAfterInject(Runnable runnable) {
        afterInject = runnable;
    }

    private void fireAfterInject() {
        Runnable hook = afterInject;
        if (hook != null) {
            try {
                hook.run();
            } catch (Throwable ignored) {
            }
        }
    }

    boolean inject(InputEvent event, int mode) {
        if (target == null || injectMethod == null) {
            return false;
        }
        try {
            int disp = displayId;
            if (setDisplayIdMethod != null && disp != 0) {
                setDisplayIdMethod.invoke(event, disp);
            }
            if (threeArgTargetUid) {
                injectMethod.invoke(target, event, mode, INVALID_UID);
            } else {
                injectMethod.invoke(target, event, mode);
            }
            fireAfterInject();
            return true;
        } catch (Throwable t) {
            Throwable cause = unwrap(t);
            ServerLog.d("InputController.inject failed: " + cause, cause);
            return false;
        }
    }

    void key(int keyCode, int metaState) {
        long now = SystemClock.uptimeMillis();
        KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, metaState);
        down.setSource(257);
        boolean okDown = inject(down, MODE_WAIT_FOR_RESULT);
        KeyEvent up = new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, metaState);
        up.setSource(257);
        boolean okUp = inject(up, MODE_WAIT_FOR_RESULT);
        if (!okDown && !okUp && keyCode > 0) {
            shellInput("keyevent", String.valueOf(keyCode));
        }
    }

    boolean touch(int action, float x, float y, long downTime, long eventTime,
                  float pressure, float size, int metaState, float xPrecision, float yPrecision,
                  int deviceId, int edgeFlags) {
        long down = Math.max(0L, downTime);
        long when = Math.max(down, eventTime);
        MotionEvent ev = MotionEvent.obtain(
                down, when, action, x, y, pressure, size, metaState,
                xPrecision, yPrecision, deviceId, edgeFlags);
        ev.setSource(4098);
        try {
            return inject(ev, MODE_ASYNC);
        } finally {
            ev.recycle();
        }
    }

    void injectMotion(MotionEvent event) {
        if (event == null) return;
        inject(event, MODE_ASYNC);
    }

    void tap(float x, float y) {
        long start = SystemClock.uptimeMillis();
        boolean ok = touch(MotionEvent.ACTION_DOWN, x, y, start, start, 1f, 1f, 0, 1f, 1f, 0, 0);
        if (!ok) {
            shellInput("tap", String.valueOf(Math.round(x)), String.valueOf(Math.round(y)));
            return;
        }
        sleepUntil(start + TAP_HOLD_MS);
        touch(MotionEvent.ACTION_UP, x, y, start, SystemClock.uptimeMillis(), 1f, 1f, 0, 1f, 1f, 0, 0);
    }

    void touchDown(float x, float y) {
        long now = SystemClock.uptimeMillis();
        gestureDownTime = now;
        touch(MotionEvent.ACTION_DOWN, x, y, now, now, 1f, 1f, 0, 1f, 1f, 0, 0);
    }

    void touchMove(float x, float y) {
        long down = gestureDownTime > 0L ? gestureDownTime : SystemClock.uptimeMillis();
        long now = SystemClock.uptimeMillis();
        touch(MotionEvent.ACTION_MOVE, x, y, down, now, 1f, 1f, 0, 1f, 1f, 0, 0);
    }

    void touchUp(float x, float y) {
        long down = gestureDownTime > 0L ? gestureDownTime : SystemClock.uptimeMillis();
        long now = SystemClock.uptimeMillis();
        gestureDownTime = 0L;
        touch(MotionEvent.ACTION_UP, x, y, down, now, 1f, 1f, 0, 1f, 1f, 0, 0);
    }

    void swipe(float x1, float y1, float x2, float y2, long durationMs) {
        long start = SystemClock.uptimeMillis();
        long dur = Math.max(1L, durationMs);
        boolean ok = touch(MotionEvent.ACTION_DOWN, x1, y1, start, start, 1f, 1f, 0, 1f, 1f, 0, 0);
        if (!ok) {
            shellInput(
                    "swipe",
                    String.valueOf(Math.round(x1)),
                    String.valueOf(Math.round(y1)),
                    String.valueOf(Math.round(x2)),
                    String.valueOf(Math.round(y2)),
                    String.valueOf(dur));
            return;
        }
        int steps = Math.max(2, (int) Math.min(60L, Math.max(8L, dur / 16L)));
        for (int i = 1; i < steps; i++) {
            float t = i / (float) steps;
            sleepUntil(start + (long) (dur * t));
            long now = SystemClock.uptimeMillis();
            touch(MotionEvent.ACTION_MOVE,
                    x1 + (x2 - x1) * t, y1 + (y2 - y1) * t,
                    start, now, 1f, 1f, 0, 1f, 1f, 0, 0);
        }
        sleepUntil(start + dur);
        touch(MotionEvent.ACTION_UP, x2, y2, start, SystemClock.uptimeMillis(), 1f, 1f, 0, 1f, 1f, 0, 0);
    }

    private void shellInput(String... args) {
        try {
            int disp = displayId;
            String[] cmd;
            if (disp > 0) {
                cmd = new String[args.length + 3];
                cmd[0] = "input";
                cmd[1] = "-d";
                cmd[2] = String.valueOf(disp);
                System.arraycopy(args, 0, cmd, 3, args.length);
            } else {
                cmd = new String[args.length + 1];
                cmd[0] = "input";
                System.arraycopy(args, 0, cmd, 1, args.length);
            }
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            p.waitFor();
            fireAfterInject();
        } catch (Throwable t) {
            ServerLog.d("InputController.shellInput failed: " + t, t);
        }
    }

    private static void sleepUntil(long uptimeDeadlineMs) {
        while (true) {
            long remain = uptimeDeadlineMs - SystemClock.uptimeMillis();
            if (remain <= 0L) return;
            try {
                Thread.sleep(Math.min(remain, 50L));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
