package org.pepsoft.worldpainter.util;

import org.lwjgl.system.APIUtil;
import org.lwjgl.system.Library;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Pointer;
import org.lwjgl.system.SharedLibrary;
import org.pepsoft.util.SystemUtils;

import java.awt.*;
import java.awt.event.WindowEvent;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.lwjgl.system.JNI.*;
import static org.lwjgl.system.MemoryUtil.*;

/**
 * Makes it possible to pin WorldPainter to the taskbar of Windows. WorldPainter.exe starts {@code javaw.exe}, to which
 * the windows belong, and Windows does not allow that to be pinned. Therefore this tells Windows for every window that
 * it belongs to an application of its own, and which program should be started by the pinned icon.
 *
 * <p>This is a convenience, so any problem is only logged.
 */
public final class WindowsTaskbar {
    private WindowsTaskbar() {
        // Prevent instantiation
    }

    /**
     * Start identifying all windows that are opened from now on. Does nothing if this is not Windows, or WorldPainter
     * was not started from the package for Windows.
     */
    public static void install() {
        if (! SystemUtils.isWindows()) {
            return;
        }
        final Path program = getProgram();
        if (program == null) {
            return;
        }
        Toolkit.getDefaultToolkit().addAWTEventListener(event -> {
            if ((event.getID() == WindowEvent.WINDOW_OPENED) && (event.getSource() instanceof Frame)) {
                identifyLater(program);
            }
        }, AWTEvent.WINDOW_EVENT_MASK);
        installedProgram = program;
    }

    /**
     * Identify the windows again, because one of them was replaced without being opened as far as Java is concerned.
     */
    public static void refresh() {
        if (installedProgram != null) {
            identifyLater(installedProgram);
        }
    }

    private static void identifyLater(Path program) {
        // Use a separate thread, so that COM can be initialised without affecting that of AWT
        final Thread thread = new Thread(() -> identifyWindows(program), "Taskbar Identifier");
        thread.setDaemon(true);
        thread.start();
    }

    private static Path installedProgram;

    private static Path getProgram() {
        try {
            final Path libDir = Paths.get(WindowsTaskbar.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent();
            final Path program = libDir.resolveSibling("WorldPainter.exe").toAbsolutePath();
            return (libDir.endsWith("lib") && Files.isRegularFile(program)) ? program : null;
        } catch (URISyntaxException | RuntimeException e) {
            logger.warn("Could not determine where WorldPainter is installed", e);
            return null;
        }
    }

    private static synchronized void identifyWindows(Path program) {
        try {
            if (Pointer.POINTER_SIZE != 8) {
                // The structures below are those of 64-bit Windows
                return;
            }
            final SharedLibrary ole32 = load("ole32"), shell32 = load("shell32"), user32 = load("user32");
            final long coInitializeEx = address(ole32, "CoInitializeEx"), coUninitialize = address(ole32, "CoUninitialize"),
                    getPropertyStore = address(shell32, "SHGetPropertyStoreForWindow"),
                    findWindowEx = address(user32, "FindWindowExW"),
                    getWindowThreadProcessId = address(user32, "GetWindowThreadProcessId");
            final int initResult = callPI(NULL, COINIT_APARTMENTTHREADED, coInitializeEx);
            if (initResult < 0) {
                logger.warn("Could not initialise COM (error 0x{})", Integer.toHexString(initResult));
                return;
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                final long className = memAddress(stack.UTF16(AWT_FRAME_CLASS));
                final IntBuffer processId = stack.mallocInt(1);
                final int myProcessId = (int) ProcessHandle.current().pid();
                int count = 0;
                long window = NULL;
                while ((window = callPPPPP(NULL, window, className, NULL, findWindowEx)) != NULL) {
                    processId.put(0, 0);
                    callPPI(window, memAddress(processId), getWindowThreadProcessId);
                    if ((processId.get(0) == myProcessId) && identifyWindow(window, program.toString(), getPropertyStore)) {
                        count++;
                    }
                }
                logger.debug("Identified {} window(s) to the taskbar", count);
            } finally {
                callV(coUninitialize);
            }
        } catch (RuntimeException | LinkageError e) {
            logger.warn("Could not identify WorldPainter to the taskbar", e);
        }
    }

    private static boolean identifyWindow(long window, String program, long getPropertyStore) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            final ByteBuffer storePointer = stack.calloc(8, 8);
            int result = callPPPI(window, guid(stack, 0x886D8EEB, 0x8CF2, 0x4446, 0x8D02CDBA1DBDCF99L), memAddress(storePointer), getPropertyStore);
            final long store = storePointer.getLong(0);
            if ((result < 0) || (store == NULL)) {
                logger.warn("Could not get the properties of a window (error 0x{})", Integer.toHexString(result));
                return false;
            }
            final long methods = memGetAddress(store);
            try {
                // The ID has to be last, since that is what makes the taskbar look at the others
                result = setProperty(store, methods, PID_RELAUNCH_COMMAND, '"' + program + '"');
                if (result >= 0) {
                    result = setProperty(store, methods, PID_RELAUNCH_DISPLAY_NAME, "WorldPainter");
                }
                if (result >= 0) {
                    result = setProperty(store, methods, PID_RELAUNCH_ICON, program + ",0");
                }
                if (result >= 0) {
                    result = setProperty(store, methods, PID_ID, APPLICATION_ID);
                }
                if (result >= 0) {
                    result = callPI(store, memGetAddress(methods + METHOD_COMMIT * 8L));
                }
                if (result < 0) {
                    logger.warn("Could not set the properties of a window (error 0x{})", Integer.toHexString(result));
                }
                return result >= 0;
            } finally {
                callPI(store, memGetAddress(methods + METHOD_RELEASE * 8L));
            }
        }
    }

    private static int setProperty(long store, long methods, int propertyId, String value) {
        final ByteBuffer text = memUTF16(value);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // PROPERTYKEY: a GUID followed by a number
            final ByteBuffer key = stack.calloc(4, 20);
            putGuid(key, 0x9F4C2855, 0x9F79, 0x4B39, 0xA8D0E1D42DE1D5F3L);
            key.putInt(16, propertyId);
            // PROPVARIANT: the type, padding, and a pointer to the text. The text is copied by SetValue()
            final ByteBuffer variant = stack.calloc(8, 24);
            variant.putShort(0, VT_LPWSTR);
            variant.putLong(8, memAddress(text));
            return callPPPI(store, memAddress(key), memAddress(variant), memGetAddress(methods + METHOD_SET_VALUE * 8L));
        } finally {
            memFree(text);
        }
    }

    private static long guid(MemoryStack stack, int data1, int data2, int data3, long data4) {
        final ByteBuffer guid = stack.calloc(4, 16);
        putGuid(guid, data1, data2, data3, data4);
        return memAddress(guid);
    }

    private static void putGuid(ByteBuffer buffer, int data1, int data2, int data3, long data4) {
        buffer.putInt(0, data1);
        buffer.putShort(4, (short) data2);
        buffer.putShort(6, (short) data3);
        // The last part is a series of bytes, rather than a little endian number
        buffer.putLong(8, Long.reverseBytes(data4));
    }

    private static SharedLibrary load(String name) {
        return Library.loadNative(WindowsTaskbar.class, "org.lwjgl", name);
    }

    private static long address(SharedLibrary library, String function) {
        return APIUtil.apiGetFunctionAddress(library, function);
    }

    /**
     * Identifies this version of WorldPainter to Windows. Don't change this: icons that were pinned before would no
     * longer belong to the windows.
     */
    private static final String APPLICATION_ID = "evil-WorldPainter.WorldPainter";

    private static final String AWT_FRAME_CLASS = "SunAwtFrame";
    private static final int COINIT_APARTMENTTHREADED = 2;
    private static final short VT_LPWSTR = 31;
    private static final int PID_RELAUNCH_COMMAND = 2, PID_RELAUNCH_ICON = 3, PID_RELAUNCH_DISPLAY_NAME = 4, PID_ID = 5;
    /** Positions in the method table of IPropertyStore. */
    private static final int METHOD_RELEASE = 2, METHOD_SET_VALUE = 6, METHOD_COMMIT = 7;

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(WindowsTaskbar.class);
}
