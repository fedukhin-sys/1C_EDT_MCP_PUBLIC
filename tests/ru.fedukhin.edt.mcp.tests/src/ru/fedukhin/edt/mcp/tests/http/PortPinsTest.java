package ru.fedukhin.edt.mcp.tests.http;

import static org.junit.Assert.assertEquals;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.core.ipc.InstanceBeacon;
import ru.fedukhin.edt.mcp.core.ipc.InstanceRecord;
import ru.fedukhin.edt.mcp.core.ipc.McpHome;
import ru.fedukhin.edt.mcp.core.ipc.PortPins;

public class PortPinsTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    private String oldHome;
    @Before public void before() {
        oldHome = System.getProperty(McpHome.SYS_PROP);
        System.setProperty(McpHome.SYS_PROP, tmp.getRoot().toString());
    }
    @After public void after() {
        if (oldHome == null) System.clearProperty(McpHome.SYS_PROP);
        else System.setProperty(McpHome.SYS_PROP, oldHome);
    }
    private PortPins.Selection pick(String name) throws Exception {
        return PortPins.resolve(tmp.getRoot().toPath().resolve(name).toString(), 3101, 3102, p -> true);
    }

    @Test public void reverseStartOrderKeepsBothPorts() throws Exception {
        assertEquals(3101, pick("A").port());
        assertEquals(3102, pick("B").port());
        assertEquals(3102, pick("B").port());
        assertEquals(3101, pick("A").port());
    }

    @Test public void ignoresForeignLiveBeacon() throws Exception {
        var beacon = new InstanceRecord(ProcessHandle.current().pid(), 3101, "127.0.0.1", "", "X", "X",
            List.of(), "test", "");
        try (var held = InstanceBeacon.publish(beacon)) {
            assertEquals(3102, pick("B").port());
        }
    }

    @Test public void lostPortReportsPreviousAndPersistsNewChoice() throws Exception {
        assertEquals(3101, pick("A").port());
        String path = tmp.getRoot().toPath().resolve("A").toString();
        var replacement = PortPins.resolve(path, 3101, 3102, p -> p != 3101);
        assertEquals(Integer.valueOf(3101), replacement.previous());
        assertEquals(3102, pick("A").port());
    }

    @Test public void exhaustedRangeReassignsOldestInactivePin() throws Exception {
        pick("A");
        pick("B");
        // Время у файловой системы может иметь крупный шаг: задаём порядок однозначно.
        var file = McpHome.root().resolve("port-pins.json");
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var pins = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(file.toFile());
        pins.properties().forEach(entry -> ((com.fasterxml.jackson.databind.node.ObjectNode) entry.getValue())
            .put("lastUsed", entry.getValue().get("port").asInt() == 3101 ? 1L : 2L));
        mapper.writeValue(file.toFile(), pins);
        assertEquals(3101, pick("C").port());
        String workspace = tmp.getRoot().toPath().resolve("A").toString();
        var returned = PortPins.resolve(workspace, 3101, 3103, port -> true);
        assertEquals(Integer.valueOf(3101), returned.previous());
        assertEquals(3103, returned.port());
        assertEquals(3102, pick("B").port());
    }
}
