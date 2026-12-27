// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.fabric;

//? if fabric {
import dev.permalan.replica.ShadowThread;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/** A listener of another mod that hears nothing of the chunks of a shadow world, see {@link ShadowThread}. */
public final class SilentEvents implements InvocationHandler {
    private static final String[] ABOUT_CHUNKS = {
        "net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents$",
        "net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents$",
    };

    private final Object listener;

    private SilentEvents(Object listener) {
        this.listener = listener;
    }

    /** What to register in place of [listener] for an event whose listeners are of this [type]. */
    public static Object around(Class<?> type, Object listener) {
        for (String events : ABOUT_CHUNKS) {
            if (!type.getName().startsWith(events) || !type.isInstance(listener)) continue;
            if (Proxy.isProxyClass(listener.getClass()) && Proxy.getInvocationHandler(listener) instanceof SilentEvents) return listener;
            return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, new SilentEvents(listener));
        }
        return listener;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if (method.getReturnType() == void.class && ShadowThread.here()) return null;
        try {
            return method.invoke(listener, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
//?}
