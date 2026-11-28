package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import java.util.List;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.SetDefaultRolesTool;

public class SetDefaultRolesToolTest {
    @Test public void adoptedConfigurationExtendsDefaultRoles() throws Exception {
        var factory = MdClassFactory.eINSTANCE;
        var cfg = factory.createConfiguration();
        cfg.setObjectBelonging(com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging.ADOPTED);
        var role = factory.createRole();
        role.setName("Просмотр");
        cfg.getRoles().add(role);
        cfg.getDefaultRoles().add(role);
        assertTrue(SetDefaultRolesTool.replace(cfg, List.of("Просмотр")));
        var ext = (com._1c.g5.v8.dt.metadata.mdclass.extension.ConfigurationExtension) cfg.getExtension();
        assertEquals(com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState.EXTENDED, ext.getDefaultRoles());
        assertFalse(SetDefaultRolesTool.replace(cfg, List.of("Просмотр")));
    }

    @Test public void borrowedRightPreventsDefaultRoleBeforeChangingConfiguration() throws Exception {
        var factory = MdClassFactory.eINSTANCE;
        var cfg = factory.createConfiguration();
        cfg.setObjectBelonging(com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging.ADOPTED);
        var role = factory.createRole();
        role.setName("Просмотр");
        cfg.getRoles().add(role);
        var catalog = factory.createCatalog();
        catalog.setObjectBelonging(com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging.ADOPTED);
        var rights = com._1c.g5.v8.dt.rights.model.RightsFactory.eINSTANCE;
        var entry = rights.createObjectRights();
        entry.setObject(catalog);
        entry.getRights().add(rights.createObjectRight());
        var description = rights.createRoleDescription();
        description.getRights().add(entry);
        role.setRights(description);

        assertThrows(ToolException.class, () -> SetDefaultRolesTool.replace(cfg, List.of("Просмотр")));
        assertTrue(cfg.getDefaultRoles().isEmpty());
        assertNull(cfg.getExtension());
    }

    @Test public void writesToConfiguration() throws Exception {
        var f = MdClassFactory.eINSTANCE;
        var cfg = f.createConfiguration();
        var first = f.createRole();
        first.setName("Чтение");
        var second = f.createRole();
        second.setName("Отчёты");
        cfg.getRoles().addAll(List.of(first, second));
        cfg.getDefaultRoles().add(first);

        assertTrue(SetDefaultRolesTool.replace(cfg, List.of("Role.Отчёты", "Чтение")));
        assertEquals(List.of(second, first), cfg.getDefaultRoles());
        assertFalse(SetDefaultRolesTool.replace(cfg, List.of("Отчёты", "Чтение")));
        assertThrows(ToolException.class, () -> SetDefaultRolesTool.replace(cfg, List.of("Чтение", "НетРоли")));
        assertThrows(ToolException.class, () -> SetDefaultRolesTool.replace(cfg, List.of("Чтение", "Role.Чтение")));
        assertEquals(List.of(second, first), cfg.getDefaultRoles());
        assertTrue(SetDefaultRolesTool.replace(cfg, List.of()));
        assertTrue(cfg.getDefaultRoles().isEmpty());
    }
}
