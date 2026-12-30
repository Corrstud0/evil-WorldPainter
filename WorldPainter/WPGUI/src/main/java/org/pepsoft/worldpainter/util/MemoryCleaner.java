package org.pepsoft.worldpainter.util;

import com.sun.management.HotSpotDiagnosticMXBean;
import org.slf4j.LoggerFactory;

import java.awt.*;
import java.lang.management.ManagementFactory;

/**
 * Makes sure that memory that is no longer needed goes back to the operating system.
 */
public final class MemoryCleaner {
    private MemoryCleaner() {
        // Prevent instantiation
    }

    /**
     * Have the Java runtime give memory it no longer needs back to the operating system. By default it keeps everything it
     * has ever used, for as long as nothing happens. This doesn't affect how much it may use.
     */
    public static void returnUnusedMemory() {
        setOption("MinHeapFreeRatio", "10");
        setOption("MaxHeapFreeRatio", "30");
        // Clean up when that has not happened for this many milliseconds. It is done in the background
        setOption("G1PeriodicGCInterval", "30000");
    }

    /**
     * Clean up the memory of a world that has just been closed, a few seconds from now. If left to itself Java may wait for
     * minutes, and keep the memory all that time.
     *
     * <p>Something in the background may still be working on the old world, so this is repeated a few times, but only while
     * the user isn't doing anything, because everything stops for a moment.
     */
    public static synchronized void cleanUpSoon() {
        if (! isWorthwhile()) {
            return;
        }
        if (! listening) {
            Toolkit.getDefaultToolkit().addAWTEventListener(event -> lastInput = System.nanoTime(),
                    AWTEvent.MOUSE_EVENT_MASK | AWTEvent.MOUSE_MOTION_EVENT_MASK | AWTEvent.MOUSE_WHEEL_EVENT_MASK | AWTEvent.KEY_EVENT_MASK);
            listening = true;
        }
        if (cleaner != null) {
            // Start again, for the world that was closed now
            cleaner.interrupt();
        }
        cleaner = new Thread(() -> {
            try {
                Thread.sleep(FIRST_DELAY);
                System.gc();
                for (int delay: NEXT_DELAYS) {
                    Thread.sleep(delay);
                    while (System.nanoTime() - lastInput < IDLE_TIME) {
                        Thread.sleep(500);
                    }
                    if (isWorthwhile()) {
                        System.gc();
                    }
                }
            } catch (InterruptedException e) {
                // Another world was closed
            }
        }, "Memory Cleaner");
        cleaner.setDaemon(true);
        cleaner.start();
    }

    private static boolean isWorthwhile() {
        final Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() >= Math.min(runtime.maxMemory() / 4, 1L << 30);
    }

    private static void setOption(String name, String value) {
        try {
            ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class).setVMOption(name, value);
        } catch (RuntimeException | LinkageError e) {
            // It is another kind of runtime, or it doesn't support this. That is not a problem
            LoggerFactory.getLogger(MemoryCleaner.class).info("Could not set {} ({})", name, e.toString());
        }
    }

    private static Thread cleaner;
    private static boolean listening;
    private static volatile long lastInput = System.nanoTime() - 60_000_000_000L;

    /** In milliseconds. The later ones count from the previous one. */
    private static final int FIRST_DELAY = 5000;
    private static final int[] NEXT_DELAYS = {10_000, 15_000, 30_000, 60_000};
    /** In nanoseconds. */
    private static final long IDLE_TIME = 2_000_000_000L;
}
