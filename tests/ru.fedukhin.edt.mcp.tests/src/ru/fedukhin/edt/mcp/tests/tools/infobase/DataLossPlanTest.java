package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.*;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DataLossPlan;

public class DataLossPlanTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();
    @Test public void renameAndAddDoNotResembleLossAndDroppedAttributeIsReported() throws Exception {
        var factory = MdClassFactory.eINSTANCE;
        var cfg = factory.createConfiguration();
        var item = factory.createCatalog();
        item.setUuid(UUID.randomUUID());
        item.setName("НовоеИмя");
        cfg.getCatalogs().add(item);
        var added = factory.createCatalogAttribute();
        added.setUuid(UUID.randomUUID());
        item.getAttributes().add(added);
        var xml = tmp.newFile().toPath();
        Files.writeString(xml,"<ConfigDumpInfo><ConfigVersions><Metadata name='Catalog.СтароеИмя' id='" + item.getUuid() + "'>"
            + "<Metadata name='Catalog.СтароеИмя.Attribute.Удален' id='" + UUID.randomUUID() + "'/>"
            + "<Metadata name='Catalog.СтароеИмя.Attribute.БезИдентификатора'/>"
            + "<Metadata name='Catalog.СтароеИмя.Form.Форма' id='" + UUID.randomUUID() + "'/>"
            + "</Metadata></ConfigVersions></ConfigDumpInfo>");
        assertEquals(List.of(new DataLossPlan.Loss("Catalog.СтароеИмя.Attribute.Удален",DataLossPlan.Kind.DROPPED_PART)),
            DataLossPlan.compare(xml,cfg));
    }
    @Test public void enumAndTablePartAreDataButFormAttributesAreNot() throws Exception {
        var xml = tmp.newFile().toPath();
        Files.writeString(xml,"<ConfigDumpInfo><ConfigVersions><Metadata name='Enum.Удалено' id='" + UUID.randomUUID() + "'/>"
            + "<Metadata name='Document.X.TabularSection.Позиции.Attribute.Цена' id='" + UUID.randomUUID() + "'/>"
            + "<Metadata name='Document.X.Form.Форма.Attribute.Цена' id='" + UUID.randomUUID() + "'/>"
            + "</ConfigVersions></ConfigDumpInfo>");
        var rows = DataLossPlan.compare(xml,MdClassFactory.eINSTANCE.createConfiguration());
        assertEquals(2,rows.size());
        assertTrue(rows.contains(new DataLossPlan.Loss("Enum.Удалено",DataLossPlan.Kind.DROPPED_OBJECT)));
        assertTrue(rows.contains(new DataLossPlan.Loss("Document.X.TabularSection.Позиции.Attribute.Цена",DataLossPlan.Kind.DROPPED_PART)));
    }
}
