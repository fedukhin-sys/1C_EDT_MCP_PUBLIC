package ru.fedukhin.edt.mcp.tools.infobase;

import com._1c.g5.v8.dt.platform.services.model.IConnectionString;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.InfobaseType;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociation;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationException;
import jakarta.inject.Inject;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.tools.infobase.internal.SyncV2;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.infobase.internal.InfobaseRegistry;

public class ListInfobasesTool implements IMcpTool {

    @Override public boolean readOnly() { return true; }

    private final InfobaseRegistry registry;

    private final IInfobaseAssociationManager associations;
    private final SyncV2 sync;

    @Inject
    public ListInfobasesTool(InfobaseRegistry registry, IInfobaseAssociationManager associations, SyncV2 sync) {
        this.registry = registry;
        this.associations = associations;
        this.sync = sync;
    }

    public ListInfobasesTool(InfobaseRegistry registry) {
        this(registry, null, null);
    }

    @Override public String name() { return "list_infobases"; }
    @Override public String description() { return "List infobases registered in 1C:EDT (with optional folder/type filter)"; }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> folder = new LinkedHashMap<>(); folder.put("type", "string");
        Map<String, Object> type = new LinkedHashMap<>();
        type.put("type", "string"); type.put("enum", List.of("FILE", "SERVER", "WEB"));
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("folder", ToolProperty.described(folder, "Group in the EDT infobase list"));
        properties.put("type", ToolProperty.described(type, "Filter registered infobases by connection type"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override public List<Map<String, Object>> call(Map<String, Object> args) throws ToolException {
        String folderFilter = args == null ? null : (String) args.get("folder");
        String typeFilter   = args == null ? null : (String) args.get("type");
        List<Map<String, Object>> out = new ArrayList<>();
        for (InfobaseReference ref : registry.listAll()) {
            InfobaseType t = ref.getInfobaseType();
            if (typeFilter != null && (t == null || !typeFilter.equals(t.name()))) continue;
            if (folderFilter != null && !folderFilter.equals(ref.getFolder())) continue;
            Map<String, Object> entry = serialise(ref);
            if (associations != null) {
                try {
                    var project = associations.getAssociation(ref).map(IInfobaseAssociation::getProject).orElse(null);
                    entry.put("associatedProject", project == null ? null : project.getName());
                    if (project != null) {
                        var snapshot = sync.previousConfiguration(project, ref);
                        entry.put("snapshotUuid", snapshot.uuid());
                        entry.put("snapshotStatus", snapshot.status().name());
                    }
                } catch (InfobaseAssociationException | LinkageError e) {
                    entry.put("associationWarning", "EDT не предоставила связь базы с проектом");
                }
            }
            out.add(entry);
        }
        return out;
    }

    static Map<String, Object> serialise(InfobaseReference ref) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", ref.getName());
        entry.put("version", ref.getVersion());
        entry.put("defaultVersion", ref.getDefaultVersion());
        entry.put("uuid", ref.getUuid() == null ? null : ref.getUuid().toString());
        InfobaseType t = ref.getInfobaseType();
        entry.put("type", t == null ? null : t.name());
        IConnectionString cs = ref.getConnectionString();
        entry.put("connection", cs == null ? null : ru.fedukhin.edt.mcp.core.api.EdtErrorChain.maskSecrets(cs.asConnectionString()));
        entry.put("folder", ref.getFolder());
        entry.put("isShown", ref.isShowInList());
        return entry;
    }
}
