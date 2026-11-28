package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;

/** Сопоставляет UUID из снимка последней синхронизации с UUID объектов текущей модели. */
public final class DataLossPlan {
    private static final Set<String> ROOTS = Set.of("Catalog","Document","InformationRegister","AccumulationRegister",
        "AccountingRegister","CalculationRegister","ChartOfCharacteristicTypes","ChartOfAccounts","ChartOfCalculationTypes",
        "ExchangePlan","BusinessProcess","Task","Constant","CommonAttribute","Sequence","Enum");
    private static final Set<String> PARTS = Set.of("Attribute","TabularSection","Dimension","Resource","AccountingFlag",
        "ExtDimensionAccountingFlag","AddressingAttribute","Recalculation","EnumValue");
    private static final Set<String> FEATURES = Set.of("attributes","tabularSections","dimensions","resources","accountingFlags",
        "extDimensionAccountingFlags","addressingAttributes","recalculations","enumValues");

    public enum Kind { DROPPED_OBJECT, DROPPED_PART }
    public record Loss(String fqn, Kind kind, String project) {
        public Loss(String fqn, Kind kind) { this(fqn, kind, null); }
        Map<String, String> fields() {
            return project == null ? Map.of("fqn", fqn, "kind", kind.name())
                : Map.of("fqn", fqn, "kind", kind.name(), "project", project);
        }
    }
    public record Check(String status, List<Loss> losses, String note) {
        public static Check unavailable(String reason) { return new Check("notCompared",List.of(),reason); }
        public boolean refused(boolean accepted) { return !accepted && !losses.isEmpty(); }
        public Map<String,Object> fields() {
            var result = new LinkedHashMap<String,Object>();
            result.put("dataLossCheck",status);
            result.put("dataLoss",losses.stream().limit(500).map(Loss::fields).toList());
            result.put("dataLossTotal",losses.size());
            if (losses.size()>500) result.put("dataLossTruncated",true);
            result.put("dataLossNote",note);
            return result;
        }
    }
    record Entry(UUID uuid, Loss loss) {}
    private DataLossPlan() {}

    public static List<Loss> compare(Path configDumpInfo, Configuration model) throws IOException {
        return compare(read(configDumpInfo),model);
    }

    static List<Entry> read(Path path) throws IOException {
        if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) || !path.toAbsolutePath().normalize().equals(path.toRealPath()))
            throw new IOException("Снимок синхронизации отсутствует или перенаправлен");
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD,false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES,false);
        var rows = new ArrayList<Entry>();
        boolean versions = false;
        try (var input = Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)) {
            var xml = factory.createXMLStreamReader(input);
            try {
                if (xml.nextTag()!=XMLStreamConstants.START_ELEMENT || !"ConfigDumpInfo".equals(xml.getLocalName()))
                    throw new IOException("Неизвестный формат снимка синхронизации");
                int depth = 1;
                boolean inVersions = false;
                while (xml.hasNext()) {
                    if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                    int event = xml.next();
                    if (event == XMLStreamConstants.END_ELEMENT) {
                        if (depth==2) inVersions = false;
                        depth--;
                    }
                    if (event != XMLStreamConstants.START_ELEMENT) continue;
                    depth++;
                    if (depth==2 && "ConfigVersions".equals(xml.getLocalName())) { versions = true; inVersions = true; }
                    if (!inVersions || !"Metadata".equals(xml.getLocalName())) continue;
                    String fqn = xml.getAttributeValue(null,"name");
                    String id = xml.getAttributeValue(null,"id");
                    Kind kind = classify(fqn);
                    if (kind == null || id == null || id.isBlank()) continue;
                    UUID uuid = UUID.fromString(id);
                    if (uuid.toString().equalsIgnoreCase(id)) rows.add(new Entry(uuid,new Loss(fqn,kind)));
                }
            } finally { xml.close(); }
        } catch (XMLStreamException | IllegalArgumentException e) { throw new IOException("Повреждён снимок синхронизации",e); }
        if (!versions) throw new IOException("В снимке отсутствует ConfigVersions");
        return rows;
    }

    private static Kind classify(String fqn) {
        if (fqn == null) return null;
        String[] seg = fqn.split("\\.",-1);
        if (seg.length<2 || seg.length%2!=0 || !ROOTS.contains(seg[0])) return null;
        for (int i=0;i<seg.length;i+=2) if (seg[i+1].isBlank() || i>0 && !PARTS.contains(seg[i])) return null;
        return seg.length==2 ? Kind.DROPPED_OBJECT : Kind.DROPPED_PART;
    }

    static List<Loss> compare(List<Entry> entries, Configuration model) {
        if (model == null || model.eIsProxy()) throw new IllegalStateException("Модель конфигурации недоступна");
        if (entries.isEmpty()) return List.of();
        var ids = new HashSet<UUID>();
        for (var ref : model.eClass().getEAllReferences()) {
            if (ROOTS.contains(ref.getEReferenceType().getName())) collect(model.eGet(ref),ids);
        }
        return entries.stream().filter(e -> !ids.contains(e.uuid())).map(Entry::loss).distinct()
            .sorted(Comparator.comparing(Loss::fqn)).toList();
    }

    private static void collect(Object value, Set<UUID> ids) {
        if (value instanceof Iterable<?> items) {
            for (var item : items) collect(item,ids);
        } else if (value instanceof MdObject object) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            if (object.eIsProxy() || object.getUuid()==null) throw new IllegalStateException("Не удалось прочитать UUID объекта модели");
            if (!ids.add(object.getUuid())) return;
            for (var ref : object.eClass().getEAllReferences()) {
                if (FEATURES.contains(ref.getName())) collect(object.eGet(ref),ids);
            }
        }
    }
}
