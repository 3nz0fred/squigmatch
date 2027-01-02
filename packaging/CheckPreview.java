import java.awt.Component;
import java.awt.EventQueue;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ServiceLoader;
import java.util.function.Predicate;
import javax.accessibility.*;

// Test entry point compiled into a disposable copy only. Never send system-wide input.
public final class CheckPreview {
    private static final class Snapshot {
        boolean search, tab, actions, headphones, iems;
        final java.util.Set<String> selected = new java.util.HashSet<>();
        double scale;
        void visit(Accessible node) {
            if (node == null) return;
            AccessibleContext c = node.getAccessibleContext();
            if (c == null) return;
            String name = c.getAccessibleName();
            if (name != null) {
                if (c.getAccessibleRole() == AccessibleRole.PAGE_TAB &&
                        c.getAccessibleStateSet().contains(AccessibleState.SELECTED)) selected.add(name);
                search |= name.equals("Global search");
                tab |= name.equals("IEMs") && c.getAccessibleRole() == AccessibleRole.PAGE_TAB
                        && c.getAccessibleStateSet().contains(AccessibleState.FOCUSED);
                actions |= name.contains("Open the other measurement kind tab");
                headphones |= name.equalsIgnoreCase("No source headphone yet");
                iems |= name.equals("No source IEM yet");
            }
            for (int i = 0; i < c.getAccessibleChildrenCount(); i++) visit(c.getAccessibleChild(i));
        }
    }

    private static void await(String label, Predicate<Snapshot> ready) throws Exception {
        long start = System.nanoTime();
        while (System.nanoTime() - start < 10_000_000_000L) {
            Snapshot state = new Snapshot();
            EventQueue.invokeAndWait(() -> {
                for (Window w : Window.getWindows()) if (w.isShowing()) state.visit(w);
                Window focused = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow();
                if (focused instanceof java.awt.Frame frame)
                    state.scale = frame.getGraphicsConfiguration().getDefaultTransform().getScaleX();
                else state.tab = false;
            });
            if (ready.test(state)) return;
            Thread.sleep(100);
        }
        throw new AssertionError(label);
    }

    private static void key(int code, int mods) throws Exception {
        EventQueue.invokeAndWait(() -> {
            Component c = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
            if (c == null) throw new AssertionError("No focus in preview");
            for (int type : new int[]{KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED})
                c.dispatchEvent(new KeyEvent(c, type, System.currentTimeMillis(), mods, code, KeyEvent.CHAR_UNDEFINED));
        });
    }

    private static void verify() throws Exception {
        if (ServiceLoader.load(AccessibilityProvider.class).stream().noneMatch(
                p -> "jdk.accessibility".equals(p.type().getModule().getName())))
            throw new AssertionError("No Windows accessibility provider");
        await("Initial window", s -> s.search && s.iems && !s.actions && !s.tab);
        key(KeyEvent.VK_TAB, 0);
        await("Tab focus", s -> s.tab);
        key(KeyEvent.VK_K, InputEvent.CTRL_DOWN_MASK);
        await("Search dialog", s -> s.actions);
        key(KeyEvent.VK_ESCAPE, 0);
        await("Focus after Escape", s -> s.tab && !s.actions);
        // Allow the dialog's dismissal animation and key handlers to finish.
        Thread.sleep(500);
        key(KeyEvent.VK_2, InputEvent.CTRL_DOWN_MASK);
        await("Headphones", s -> s.headphones && !s.iems);
        key(KeyEvent.VK_1, InputEvent.CTRL_DOWN_MASK);
        await("IEMs", s -> s.iems && !s.headphones);
        String expected = System.getProperty("squigmatch.testScale");
        if (expected != null)
            await("Window scale " + expected, s -> s.scale == Double.parseDouble(expected));
        String[] tabs = {"IEMs", "Headphones", "Compare", "EQ editor", "Device EQ", "Presets"};
        for (int index : new int[]{2, 3, 4, 5, 1, 0}) {
            key(KeyEvent.VK_1 + index, InputEvent.CTRL_DOWN_MASK);
            await("Selected " + tabs[index], s -> s.selected.contains(tabs[index]) &&
                    java.util.Arrays.stream(tabs).filter(s.selected::contains).count() == 1);
        }
    }

    public static void main(String[] args) {
        if (!"1".equals(System.getenv("SQUIGMATCH_NO_DEVICE_SCAN")) || System.getProperty("squigmatch.home") == null)
            throw new IllegalStateException("Requires an isolated test profile");
        new Thread(() -> {
            try {
                Path trace = Path.of(System.getenv("SQUIGMATCH_STARTUP_TRACE"));
                for (int n = 0; !Files.exists(trace) || !Files.readString(trace).contains("usable"); n++) {
                    if (n == 200) throw new AssertionError("Engine readiness");
                    Thread.sleep(100);
                }
                verify();
                Files.writeString(Path.of("passed.txt"), "OK");
                EventQueue.invokeAndWait(() -> {
                    Window w = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow();
                    if (w == null) throw new AssertionError("Lost preview window");
                    w.dispatchEvent(new WindowEvent(w, WindowEvent.WINDOW_CLOSING));
                });
            } catch (Throwable t) {
                try (var out = new java.io.PrintStream("error.txt")) {
                    t.printStackTrace(out);
                } catch (java.io.IOException e) {
                    e.printStackTrace();
                }
                System.exit(1);
            }
        }, "preview-check").start();
        app.squigmatch.desktop.MainKt.main();
    }
}
