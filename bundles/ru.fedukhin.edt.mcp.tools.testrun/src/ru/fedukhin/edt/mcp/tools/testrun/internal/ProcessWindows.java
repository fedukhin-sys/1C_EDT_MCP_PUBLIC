package ru.fedukhin.edt.mcp.tools.testrun.internal;

import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.DWORD;
import com.sun.jna.ptr.IntByReference;
import java.util.ArrayList;
import java.util.List;

/** Заголовки диалогов процесса теста перед остановкой. Содержимое окон и сообщения не изменяются. */
public final class ProcessWindows {
    private ProcessWindows() {}

    public static List<String> titles(long pid) {
        if (pid <= 0 || !System.getProperty("os.name", "").startsWith("Windows")) return List.of();
        try {
            return Windows.read(pid);
        } catch (RuntimeException | LinkageError unsupported) {
            return List.of();
        }
    }

    private static final class Windows {
        static List<String> read(long pid) {
            var api = User32.INSTANCE;
            var out = new ArrayList<String>();
            var process = new IntByReference();
            api.EnumWindows((window, data) -> {
                api.GetWindowThreadProcessId(window, process);
                if (Integer.toUnsignedLong(process.getValue()) != pid || !api.IsWindowVisible(window)
                        || !api.IsWindowEnabled(window)) return true;
                var owner = api.GetWindow(window, new DWORD(4)); // GW_OWNER
                if (owner == null || api.IsWindowEnabled(owner)) return true;
                api.GetWindowThreadProcessId(owner, process);
                if (Integer.toUnsignedLong(process.getValue()) != pid) return true;
                char[] title = new char[256];
                int length = api.GetWindowText(window, title, title.length);
                out.add(new String(title, 0, length));
                return out.size() < 4;
            }, null);
            return List.copyOf(out);
        }
    }
}
