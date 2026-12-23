package com.marrow.hostcore;

import java.util.ArrayList;
import java.util.List;

/** Stand-in for the vanilla title screen and button classes, with the names both adapters map. */
public final class FakeTitleScreen {
    private FakeTitleScreen() {}

    public static class Widget {
        public int x;
        public int y;
        public int width;
        public int height;
        public int getX() { return x; }
        public int getY() { return y; }
        public int getWidth() { return width; }
        public int getHeight() { return height; }
    }

    public interface OnPress {
        void onPress(Button button);
    }

    public static final class Text {
        public final String text;
        private Text(String text) { this.text = text; }
        public static Text literal(String text) { return new Text(text); }
    }

    public static final class Button extends Widget {
        public Text message;
        public OnPress onPress;
        public static Builder builder(Text message, OnPress onPress) {
            Builder b = new Builder();
            b.made.message = message;
            b.made.onPress = onPress;
            return b;
        }
    }

    public static final class Builder {
        final Button made = new Button();
        public Builder bounds(int x, int y, int width, int height) {
            made.x = x;
            made.y = y;
            made.width = width;
            made.height = height;
            return this;
        }
        public Button build() { return made; }
    }

    public static final class Screen {
        private final List<Object> children = new ArrayList<Object>();
        public int focusClears;

        public Screen() { rebuild(100); }

        /** Drops every widget and lays the screen out again, as vanilla does on resize. */
        public void rebuild(int x) {
            children.clear();
            // Vanilla screens can hold children that are not widgets.
            children.add("not a widget");
            Widget first = new Widget();
            first.x = x;
            first.y = 108;
            first.width = 200;
            first.height = 20;
            children.add(first);
        }

        public List<Object> children() { return children; }
        protected Object addRenderableWidget(Object widget) { children.add(widget); return widget; }
        public void clearFocus() { focusClears++; }

        /** Returns the only added button, or {@code null} when there is not exactly one. */
        public Button mods() {
            Button found = null;
            for (Object c : children) {
                if (c instanceof Button) {
                    if (found != null) {
                        return null;
                    }
                    found = (Button) c;
                }
            }
            return found;
        }
    }

    private static final String GUI = "net/minecraft/client/gui/";
    private static final String BUTTON = GUI + "components/Button";
    private static final String LISTENER = "L" + GUI + "components/events/GuiEventListener;";

    private static String iname(Class<?> c) { return c.getName().replace('.', '/'); }
    private static String ldesc(Class<?> c) { return "L" + iname(c) + ";"; }

    /** Class rows {@code {mojang, obf}}. */
    public static String[][] classes() {
        return new String[][] {
            { GUI + "screens/TitleScreen", iname(Screen.class) },
            { GUI + "screens/Screen", iname(Screen.class) },
            { GUI + "components/AbstractWidget", iname(Widget.class) },
            { BUTTON, iname(Button.class) },
            { BUTTON + "$Builder", iname(Builder.class) },
            { BUTTON + "$OnPress", iname(OnPress.class) },
            { "net/minecraft/network/chat/Component", iname(Text.class) },
        };
    }

    /** Method rows {@code {owner, mojang, mojangDesc, obf, obfDesc}}. */
    public static String[][] methods() {
        String w = GUI + "components/AbstractWidget";
        String s = GUI + "screens/Screen";
        return new String[][] {
            { w, "getX", "()I", "getX", "()I" },
            { w, "getY", "()I", "getY", "()I" },
            { w, "getWidth", "()I", "getWidth", "()I" },
            { w, "getHeight", "()I", "getHeight", "()I" },
            { s, "children", "()Ljava/util/List;", "children", "()Ljava/util/List;" },
            { s, "clearFocus", "()V", "clearFocus", "()V" },
            { s, "addRenderableWidget", "(" + LISTENER + ")" + LISTENER,
                "addRenderableWidget", "(Ljava/lang/Object;)Ljava/lang/Object;" },
            { "net/minecraft/network/chat/Component", "literal",
                "(Ljava/lang/String;)Lnet/minecraft/network/chat/MutableComponent;",
                "literal", "(Ljava/lang/String;)" + ldesc(Text.class) },
            { BUTTON, "builder", "(Lnet/minecraft/network/chat/Component;L" + BUTTON + "$OnPress;)L" + BUTTON + "$Builder;",
                "builder", "(" + ldesc(Text.class) + ldesc(OnPress.class) + ")" + ldesc(Builder.class) },
            { BUTTON + "$Builder", "bounds", "(IIII)L" + BUTTON + "$Builder;", "bounds", "(IIII)" + ldesc(Builder.class) },
            { BUTTON + "$Builder", "build", "()L" + BUTTON + ";", "build", "()" + ldesc(Button.class) },
        };
    }

    /** Returns {@code a} followed by {@code b}. */
    public static String[][] join(String[][] a, String[][] b) {
        String[][] out = new String[a.length + b.length][];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}
