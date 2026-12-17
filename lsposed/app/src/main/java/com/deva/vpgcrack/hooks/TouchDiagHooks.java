package com.deva.vpgcrack.hooks;

import android.content.Context;
import android.view.InputEvent;
import android.view.MotionEvent;

import com.deva.vpgcrack.LogFile;
import com.deva.vpgcrack.Logs;
import com.deva.vpgcrack.Refl;
import com.deva.vpgcrack.Target;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedInterface;

/**
 * 触摸输入链路诊断（只读埋点，不改变任何行为）。
 *
 * <p>目标：定位"虚拟机画面正常、时钟在走，但点屏幕没反应"断在哪一环：
 * <ol>
 *   <li>{@code NativeActivity.onInputQueueCreated} 是否被调用（Java 侧拿到 InputQueue 了吗）</li>
 *   <li>{@code ViewRootImpl$WindowInputEventReceiver.onInputEvent} 是否收到注入的触摸</li>
 *   <li>{@code ViewRootImpl$NativePostImeInputStage.onProcess} 是否把事件送给 native 队列</li>
 *   <li>{@code InputQueue.sendInputEvent} 是否真正下发（含队列指针）</li>
 *   <li>{@code InputQueue.finishInputEvent} 是否回调（native 侧有没有回包、handled 是什么）</li>
 * </ol>
 *
 * <p>Android 17 的 framework 里 {@code InputQueue} 是隐藏类，编译期不能直接引用，
 * 这里全部用反射拿类/方法。日志走 {@link Logs}（logcat 标签 VpgCrack），
 * 并在 {@code MyApp.attachBaseContext} 补挂一次 {@link LogFile#init} 落盘，避免 logcat 环形缓冲冲掉。
 */
public final class TouchDiagHooks {

    /** 防止事件洪水把日志写爆：一次排障只记前 N 条。 */
    private static final AtomicInteger BUDGET = new AtomicInteger(120);

    private TouchDiagHooks() {
    }

    public static void install(XposedInterface xp, ClassLoader cl) {
        try {
            installLogSink(xp, cl);
        } catch (Throwable t) {
            Logs.e("TouchDiag: installLogSink 异常", t);
        }
        try {
            installNativeActivity(xp, cl);
        } catch (Throwable t) {
            Logs.e("TouchDiag: installNativeActivity 异常", t);
        }
        try {
            installInputQueue(xp, cl);
        } catch (Throwable t) {
            Logs.e("TouchDiag: installInputQueue 异常", t);
        }
        try {
            installStages(xp, cl);
        } catch (Throwable t) {
            Logs.e("TouchDiag: installStages 异常", t);
        }
        Logs.i("TouchDiag: 已安装触摸链路埋点");
    }

    private static boolean allow() {
        return BUDGET.getAndDecrement() > 0;
    }

    // ---------------- 日志落盘 ----------------

    /** 最小模式不装 DumpHooks，这里单独补一个只做 LogFile.init 的 Hook。 */
    private static void installLogSink(XposedInterface xp, ClassLoader cl) {
        Class<?> c = Refl.cls(cl, Target.C_MY_APP);
        if (c == null) return;
        Method m = Refl.method(c, Target.M_APP_ATTACH_BASE_CONTEXT, Context.class);
        if (m == null) return;
        try {
            xp.hook(m)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .setId("touchdiag_logfile_init")
                    .intercept(chain -> {
                        Object ctx = chain.getArg(0);
                        if (ctx instanceof Context) {
                            try {
                                LogFile.init((Context) ctx);
                            } catch (Throwable ignored) {
                            }
                        }
                        return chain.proceed();
                    });
        } catch (Throwable t) {
            Logs.e("TouchDiag: hook attachBaseContext 失败", t);
        }
    }

    // ---------------- NativeActivity ----------------

    private static void installNativeActivity(XposedInterface xp, ClassLoader cl) {
        Class<?> cNa = Refl.cls(cl, "android.app.NativeActivity");
        Class<?> cIq = Refl.cls(cl, "android.view.InputQueue");
        if (cNa == null || cIq == null) {
            Logs.w("TouchDiag: 缺 NativeActivity/InputQueue 类");
            return;
        }
        for (String name : new String[]{"onInputQueueCreated", "onInputQueueDestroyed"}) {
            Method m = Refl.method(cNa, name, cIq);
            if (m == null) {
                Logs.w("TouchDiag: 缺 NativeActivity." + name);
                continue;
            }
            try {
                xp.hook(m)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("touchdiag_na_" + name)
                        .intercept(chain -> {
                            if (allow()) {
                                Object q = chain.getArg(0);
                                Logs.i("TouchDiag: NativeActivity." + name
                                        + " queue=" + (q == null ? "null" : q.getClass().getName())
                                        + " ptr=" + queuePtr(q));
                            }
                            return chain.proceed();
                        });
            } catch (Throwable t) {
                Logs.e("TouchDiag: hook NativeActivity." + name + " 失败", t);
            }
        }
    }

    // ---------------- InputQueue ----------------

    private static void installInputQueue(XposedInterface xp, ClassLoader cl) {
        Class<?> cIq = Refl.cls(cl, "android.view.InputQueue");
        if (cIq == null) return;
        ClassLoader bootCl = cIq.getClassLoader();

        // sendInputEvent(InputEvent, Object token, boolean preImeOnly?, FinishedInputEventCallback)
        Class<?> cCb = Refl.cls(bootCl, "android.view.InputQueue$FinishedInputEventCallback");
        Method send = cCb == null ? null : Refl.method(cIq, "sendInputEvent",
                InputEvent.class, Object.class, boolean.class, cCb);
        if (send != null) {
            try {
                xp.hook(send)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("touchdiag_iq_send")
                        .intercept(chain -> {
                            if (allow()) {
                                Logs.i("TouchDiag: IQ.sendInputEvent flag=" + chain.getArg(2)
                                        + " ev=" + describe(chain.getArg(0))
                                        + " q=" + queuePtr(chain.getThisObject()));
                            }
                            return chain.proceed();
                        });
                Logs.i("TouchDiag: 已挂 InputQueue.sendInputEvent");
            } catch (Throwable t) {
                Logs.e("TouchDiag: hook sendInputEvent 失败", t);
            }
        } else {
            Logs.w("TouchDiag: 缺 InputQueue.sendInputEvent");
        }

        // private void finishInputEvent(long eventTime, boolean handled) —— native 回调出口
        Method fin = Refl.method(cIq, "finishInputEvent", long.class, boolean.class);
        if (fin != null) {
            try {
                xp.hook(fin)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("touchdiag_iq_finish")
                        .intercept(chain -> {
                            if (allow()) {
                                Logs.i("TouchDiag: IQ.finishInputEvent time=" + chain.getArg(0)
                                        + " handled=" + chain.getArg(1)
                                        + " q=" + queuePtr(chain.getThisObject()));
                            }
                            return chain.proceed();
                        });
                Logs.i("TouchDiag: 已挂 InputQueue.finishInputEvent");
            } catch (Throwable t) {
                Logs.e("TouchDiag: hook finishInputEvent 失败", t);
            }
        } else {
            Logs.w("TouchDiag: 缺 InputQueue.finishInputEvent");
        }
    }

    // ---------------- ViewRootImpl 输入阶段 ----------------

    private static void installStages(XposedInterface xp, ClassLoader cl) {
        Class<?> cQie = Refl.cls(cl, "android.view.ViewRootImpl$QueuedInputEvent");
        if (cQie == null) {
            Logs.w("TouchDiag: 缺 ViewRootImpl$QueuedInputEvent");
            return;
        }

        // 1) 输入事件最早落地处：WindowInputEventReceiver.onInputEvent(InputEvent)
        Class<?> cReceiver = Refl.cls(cl, "android.view.ViewRootImpl$WindowInputEventReceiver");
        Method onInput = cReceiver == null ? null : Refl.method(cReceiver, "onInputEvent", InputEvent.class);
        if (onInput != null) {
            try {
                xp.hook(onInput)
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .setId("touchdiag_receiver_onInputEvent")
                        .intercept(chain -> {
                            if (allow()) {
                                Logs.i("TouchDiag: WindowInputEventReceiver.onInputEvent ev="
                                        + describe(chain.getArg(0)));
                            }
                            return chain.proceed();
                        });
                Logs.i("TouchDiag: 已挂 WindowInputEventReceiver.onInputEvent");
            } catch (Throwable t) {
                Logs.e("TouchDiag: hook onInputEvent 失败", t);
            }
        } else {
            Logs.w("TouchDiag: 缺 WindowInputEventReceiver.onInputEvent");
        }

        // 2) Native 输入阶段：onProcess / onFinishedInputEvent
        for (String cn : new String[]{
                "android.view.ViewRootImpl$NativePostImeInputStage",
                "android.view.ViewRootImpl$NativePreImeInputStage"}) {
            Class<?> c = Refl.cls(cl, cn);
            Method process = c == null ? null : Refl.method(c, "onProcess", cQie);
            if (process != null) {
                final String simple = cn.substring(cn.lastIndexOf('.') + 1);
                try {
                    xp.hook(process)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .setId("touchdiag_stage_onProcess_" + simple)
                            .intercept(chain -> {
                                Object r = chain.proceed();
                                if (allow()) {
                                    Logs.i("TouchDiag: " + simple + ".onProcess "
                                            + queued(chain.getArg(0)) + " -> " + r);
                                }
                                return r;
                            });
                    Logs.i("TouchDiag: 已挂 " + simple + ".onProcess");
                } catch (Throwable t) {
                    Logs.e("TouchDiag: hook " + simple + ".onProcess 失败", t);
                }
            }
            Method finished = c == null ? null : Refl.method(c, "onFinishedInputEvent", Object.class, boolean.class);
            if (finished != null) {
                final String simple = cn.substring(cn.lastIndexOf('.') + 1);
                try {
                    xp.hook(finished)
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .setId("touchdiag_stage_onFinished_" + simple)
                            .intercept(chain -> {
                                if (allow()) {
                                    Logs.i("TouchDiag: " + simple + ".onFinishedInputEvent "
                                            + queued(chain.getArg(0)) + " handled=" + chain.getArg(1));
                                }
                                return chain.proceed();
                            });
                    Logs.i("TouchDiag: 已挂 " + simple + ".onFinishedInputEvent");
                } catch (Throwable t) {
                    Logs.e("TouchDiag: hook " + simple + ".onFinishedInputEvent 失败", t);
                }
            }
        }
    }

    // ---------------- 工具 ----------------

    private static String queuePtr(Object q) {
        if (q == null) return "0";
        try {
            Method m = Refl.method(q.getClass(), "getNativePtr");
            if (m == null) return "?";
            Object r = m.invoke(q);
            return String.valueOf(r);
        } catch (Throwable t) {
            return "err";
        }
    }

    private static String queued(Object qie) {
        if (qie == null) return "(qie=null)";
        try {
            Field fEv = Refl.field(qie.getClass(), "mEvent");
            Field fFl = Refl.field(qie.getClass(), "mFlags");
            Object ev = fEv == null ? null : fEv.get(qie);
            int flags = fFl == null ? -1 : fFl.getInt(qie);
            return describe(ev) + ",flags=" + flags;
        } catch (Throwable t) {
            return "(qie?)";
        }
    }

    private static String describe(Object ev) {
        if (ev == null) return "null";
        try {
            if (ev instanceof MotionEvent) {
                MotionEvent me = (MotionEvent) ev;
                return "Motion{act=" + me.getActionMasked()
                        + ",x=" + fmt(me.getX()) + ",y=" + fmt(me.getY())
                        + ",rawX=" + fmt(me.getRawX()) + ",rawY=" + fmt(me.getRawY())
                        + ",src=0x" + Integer.toHexString(me.getSource())
                        + ",dev=" + me.getDeviceId()
                        + ",ptr=" + me.getPointerCount() + "}";
            }
            if (ev instanceof InputEvent) {
                InputEvent ie = (InputEvent) ev;
                return ev.getClass().getSimpleName()
                        + "{src=0x" + Integer.toHexString(ie.getSource())
                        + ",dev=" + ie.getDeviceId() + "}";
            }
        } catch (Throwable t) {
            return ev.getClass().getSimpleName() + "(describeErr)";
        }
        return ev.getClass().getName();
    }

    private static String fmt(float f) {
        return String.format(Locale.US, "%.1f", f);
    }
}
