package ru.fedukhin.edt.mcp.tests.privacy;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.core.ipc.McpHome;
import ru.fedukhin.edt.mcp.core.privacy.AlwaysHidePersonalData;

/** Потеря или повреждение настройки не должны давать больше прав, чем явный выбор пользователя. */
public class PersonalDataSettingTest {
    @Rule public TemporaryFolder home = new TemporaryFolder();
    private String previous;

    @Before public void isolateProfile() {
        previous = System.getProperty(McpHome.SYS_PROP);
        System.setProperty(McpHome.SYS_PROP, home.getRoot().getAbsolutePath());
    }

    @After public void restoreProfile() {
        if (previous == null) System.clearProperty(McpHome.SYS_PROP);
        else System.setProperty(McpHome.SYS_PROP, previous);
    }

    @Test public void newProfileStartsProtected() {
        assertTrue("новый профиль", AlwaysHidePersonalData.isEnabled());
    }

    @Test public void losingTheSettingDoesNotWeakenProtection() throws IOException {
        AlwaysHidePersonalData.setEnabled(false);
        assertFalse(AlwaysHidePersonalData.isEnabled());
        AlwaysHidePersonalData.setEnabled(true);
        assertTrue(AlwaysHidePersonalData.isEnabled());
        Path setting = McpHome.privacy().resolve("always-hide-personal-data");
        Files.delete(setting);
        assertTrue("настройка утрачена", AlwaysHidePersonalData.isEnabled());
    }

    @Test public void invalidSettingCannotOptOut() throws IOException {
        AlwaysHidePersonalData.setEnabled(true);
        Path setting = McpHome.privacy().resolve("always-hide-personal-data");
        Files.writeString(setting, "false-invalid");
        assertTrue("повреждённая настройка", AlwaysHidePersonalData.isEnabled());
    }
}
