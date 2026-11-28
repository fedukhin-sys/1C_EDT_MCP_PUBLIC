package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.fedukhin.edt.mcp.tools.md.internal.AdoptedObjectReader;

public class CheckReleaseFitnessToolTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static String attribute(String id, String name, String fields) {
        return "<attributes uuid='" + id + "'><name>" + name + "</name>" + fields + "</attributes>";
    }

    @Test public void compareByUuidAndCheckedTypeInTheExtensionBlock() throws Exception {
        Path ext = temp.newFolder("extension").toPath(), base = temp.newFolder("base").toPath();
        String extension = "<objectBelonging>Adopted</objectBelonging><extension><typeExtension>"
                + "<types><state>Checked</state><type>String</type></types></typeExtension></extension>";
        String original = "<type><types>String</types></type>";
        String copied = "";
        for (String id : List.of("keep","rename","gone","change")) {
            copied += attribute("copy-" + id, id, extension).replace("uuid=", "extendedConfigurationObject='" + id + "' uuid=");
        }
        write(ext, "Catalogs/Old/Old.mdo", copied);
        write(base, "Catalogs/New/New.mdo", attribute("keep","keep",original)
                + attribute("rename","newName",original) + attribute("change","change","<type><types>Number</types></type>"));
        var result = AdoptedObjectReader.compare(ext,base);
        assertEquals(Map.of("inSync",1,"sourceGone",1,"renamedInBase",1,"typeConflict",1),result.get("counts"));
        assertEquals(false,result.get("truncated"));
        assertTrue(result.containsKey("note"));
    }

    static void write(Path root, String relative, String body) throws Exception {
        Path path = root.resolve(relative);
        Files.createDirectories(path.getParent());
        Files.writeString(path,"<Catalog uuid='owner'><name>CatalogName</name>" + body + "</Catalog>");
    }
}
