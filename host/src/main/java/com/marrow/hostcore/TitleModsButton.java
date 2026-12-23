package com.marrow.hostcore;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;

/**
 * Keeps one vanilla {@code Button} labelled {@code Mods} on the vanilla title screen, right of
 * the first button. Being a real widget it takes its sprites, text, fade, hover, click sound,
 * keyboard focus, and narration from Minecraft.
 */
final class TitleModsButton {
    private static final int GAP = 4;
    private static final int WIDTH = 48;

    /** Handles into Minecraft, typed with {@code Object} for every game class. */
    static final class Handles {
        /** {@code AbstractWidget}. */
        Class<?> widget;
        /** {@code Button.OnPress}. */
        Class<?> onPress;
        /** {@code Screen.children()}. */
        MethodHandle children;
        /** {@code Screen.addRenderableWidget(widget)}. */
        MethodHandle add;
        /** {@code Screen.clearFocus()}. */
        MethodHandle clearFocus;
        /** {@code AbstractWidget.getX()}. */
        MethodHandle x;
        /** {@code AbstractWidget.getY()}. */
        MethodHandle y;
        /** {@code AbstractWidget.getWidth()}. */
        MethodHandle width;
        /** {@code AbstractWidget.getHeight()}. */
        MethodHandle height;
        /** {@code Component.literal(text)}. */
        MethodHandle literal;
        /** {@code Button.builder(message, onPress)}. */
        MethodHandle builder;
        /** {@code Button.Builder.bounds(x, y, width, height)}. */
        MethodHandle bounds;
        /** {@code Button.Builder.build()}. */
        MethodHandle build;

        boolean complete() {
            return widget != null && onPress != null && children != null && add != null && clearFocus != null
                && x != null && y != null && width != null && height != null && literal != null
                && builder != null && bounds != null && build != null;
        }
    }

    private final Handles h;
    private final Runnable open;
    private Object button;
    private boolean pressed;

    TitleModsButton(Handles h, Runnable open) {
        this.h = h;
        this.open = open;
    }

    /**
     * Adds the button to {@code screen} unless it is already there. Vanilla drops all widgets
     * when it rebuilds a screen, for example on resize, so call this every frame.
     */
    void ensure(Object screen) throws Throwable {
        if (pressed) {
            // Vanilla focuses a clicked button. Returning from the list must not leave it lit.
            pressed = false;
            h.clearFocus.invoke(screen);
        }
        List<?> children = (List<?>) h.children.invoke(screen);
        Object first = null;
        for (int i = 0; i < children.size(); i++) {
            Object child = children.get(i);
            if (child == button && button != null) {
                return;
            }
            if (first == null && h.widget.isInstance(child)) {
                first = child;
            }
        }
        if (first == null) {
            return;
        }
        int x = (int) h.x.invoke(first) + (int) h.width.invoke(first) + GAP;
        Object builder = h.builder.invoke(h.literal.invoke((Object) "Mods"), pressAction());
        builder = h.bounds.invoke(builder, x, (int) h.y.invoke(first), WIDTH, (int) h.height.invoke(first));
        Object made = h.build.invoke(builder);
        h.add.invoke(screen, made);
        button = made;
    }

    private Object pressAction() {
        return Proxy.newProxyInstance(h.onPress.getClassLoader(), new Class<?>[] { h.onPress }, new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                if (method.getDeclaringClass() == Object.class) {
                    if ("equals".equals(method.getName())) {
                        return Boolean.valueOf(proxy == args[0]);
                    }
                    return "hashCode".equals(method.getName())
                        ? (Object) Integer.valueOf(System.identityHashCode(proxy)) : "MarrowModsButton";
                }
                pressed = true;
                open.run();
                return null;
            }
        });
    }
}
