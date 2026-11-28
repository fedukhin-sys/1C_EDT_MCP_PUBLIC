package ru.fedukhin.edt.mcp.tools.edt.workspace;

import com._1c.g5.v8.dt.core.platform.IConfigurationProjectManager;
import com._1c.g5.v8.dt.core.platform.IExtensionProjectManager;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProjectManager;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.DefaultDataLockControlMode;
import com._1c.g5.v8.dt.metadata.mdclass.Language;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;
import com._1c.g5.v8.dt.platform.IRuntime;
import com._1c.g5.v8.dt.platform.IRuntimeRegistry;
import com._1c.g5.v8.dt.platform.version.Version;
import jakarta.inject.Inject;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import javax.xml.parsers.DocumentBuilderFactory;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.IProgressMonitor;
import ru.fedukhin.edt.mcp.core.api.ToolProperty;
import ru.fedukhin.edt.mcp.core.api.Bounded;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import ru.fedukhin.edt.mcp.core.api.IMcpTool;
import ru.fedukhin.edt.mcp.core.api.ToolException;

public class CreateProjectTool implements IMcpTool {

    @Override public boolean readOnly() { return false; }

    /** Предел создания проекта и перезагрузки: ниже обрыва транспорта нет, но зависшая платформа не держит вызов вечно. */
    static final java.time.Duration CREATE_LIMIT = java.time.Duration.ofSeconds(600);

    private static String limitText(String what) {
        return what + " не уложилось в " + CREATE_LIMIT.toSeconds() + " с, исход неизвестен: проект мог быть создан "
            + "частично. Проверьте list_projects и состояние проекта, вслепую не повторяйте";
    }


    private final IWorkspace workspace;
    private final Supplier<IWorkspaceRoot> rootSupplier;
    private final IRuntimeRegistry runtimeRegistry;
    private final IConfigurationProjectManager cpm;
    private final IExtensionProjectManager epm;
    private final IExternalObjectProjectManager xpm;
    private final IV8ProjectManager projectManager;

    @Inject
    public CreateProjectTool(IRuntimeRegistry runtimeRegistry,
                             IConfigurationProjectManager cpm,
                             IExtensionProjectManager epm,
                             IExternalObjectProjectManager xpm,
                             IV8ProjectManager projectManager) {
        this(ResourcesPlugin.getWorkspace(),
             () -> ResourcesPlugin.getWorkspace().getRoot(),
             runtimeRegistry, cpm, epm, xpm, projectManager);
    }

    public CreateProjectTool(IWorkspace workspace,
                             Supplier<IWorkspaceRoot> rootSupplier,
                             IRuntimeRegistry runtimeRegistry,
                             IConfigurationProjectManager cpm,
                             IExtensionProjectManager epm,
                             IExternalObjectProjectManager xpm,
                             IV8ProjectManager projectManager) {
        this.workspace = workspace;
        this.rootSupplier = rootSupplier;
        this.runtimeRegistry = runtimeRegistry;
        this.cpm = cpm;
        this.epm = epm;
        this.xpm = xpm;
        this.projectManager = projectManager;
    }

    @Override public String name() { return "create_project"; }
    @Override public String description() {
        return "Create a new 1C project (configuration, extension, or external-object). "
             + "For an extension the compatibility mode is the requested version capped by the "
             + "parent configuration's compatibility mode (an extension above it does not deploy); "
             + "lowering is reported in 'warning', the result is 'extensionCompatibilityMode'.";
    }

    @Override public Map<String, Object> inputSchema() {
        Map<String, Object> nameProp = new LinkedHashMap<>(); nameProp.put("type", "string");
        Map<String, Object> typeProp = new LinkedHashMap<>();
        typeProp.put("type", "string");
        typeProp.put("enum", List.of("configuration", "extension", "external-object"));
        Map<String, Object> versionProp = new LinkedHashMap<>(); versionProp.put("type", "string");
        Map<String, Object> parentProp = new LinkedHashMap<>(); parentProp.put("type", "string");
        Map<String, Object> prefixProp = new LinkedHashMap<>(); prefixProp.put("type", "string");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("name", ToolProperty.described(nameProp, "Name of the new EDT project"));
        properties.put("type", ToolProperty.described(typeProp, "Kind of EDT project to create"));
        properties.put("version", ToolProperty.described(versionProp, "1C platform version or full build"));
        properties.put("parentConfigurationName", ToolProperty.described(parentProp,
            "Workspace name of the extension’s parent configuration"));
        properties.put("namePrefix", ToolProperty.described(prefixProp, "Prefix for metadata objects created in the extension"));

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("name", "type", "version"));
        schema.put("additionalProperties", false);
        return schema;
    }

    @Override public Map<String, Object> call(Map<String, Object> args) throws ToolException {
        String name = GetProjectTool.stringArg(args, "name");
        String type = GetProjectTool.stringArg(args, "type");
        String versionStr = GetProjectTool.stringArg(args, "version");
        String parentName = args == null ? null : (String) args.get("parentConfigurationName");
        String namePrefix = args == null ? null : (String) args.get("namePrefix");

        IWorkspaceRoot root = rootSupplier.get();
        if (root.getProject(name).exists()) {
            throw new ToolException("project '" + name + "' already exists");
        }

        Version version = findRuntimeVersion(versionStr);
        if (version == null) {
            throw new ToolException("unsupported runtime version: " + versionStr + "; supported: " + listVersions());
        }

        IProject parent = null;
        if ("extension".equals(type) || "external-object".equals(type)) {
            if (parentName == null || parentName.isEmpty()) {
                throw new ToolException("'" + type + "' project requires 'parentConfigurationName'");
            }
            parent = root.getProject(parentName);
            if (!parent.exists()) {
                throw new ToolException("parent project '" + parentName + "' not found");
            }
            if (!parent.isOpen()) {
                throw new ToolException("parent project '" + parentName + "' is closed");
            }
        }

        final IProject parentFinal = parent;
        final Version versionFinal = version;
        final IProject[] createdHolder = new IProject[1];

        IProgressMonitor limited = Bounded.deadlineMonitor(CREATE_LIMIT);
        try {
            workspace.run((IWorkspaceRunnable) monitor -> {
                switch (type) {
                    case "configuration":
                        createdHolder[0] = cpm.create(name, versionFinal,
                                newConfigurationSeed(configurationName(name), versionStr),
                                limited);
                        break;
                    case "extension":
                        createdHolder[0] = epm.create(name, versionFinal, null, parentFinal, limited);
                        break;
                    case "external-object":
                        createdHolder[0] = xpm.create(name, versionFinal, (MdObject) null, parentFinal, limited);
                        break;
                    default:
                        throw new CoreException(org.eclipse.core.runtime.Status.error("unsupported type: " + type));
                }
            }, limited);
        } catch (OperationCanceledException e) {
            throw new ToolException(limitText("создание проекта '" + name + "'"));
        } catch (CoreException e) {
            throw new ToolException("create failed: " + e.getMessage());
        }

        IProject created = createdHolder[0];

        // BUG-01/BUG-11 fix: IExtensionProjectManager.create() leaves an extension
        // project without src/Configuration/Configuration.mdo — the BM namespace
        // never activates and deploy later fails with a missing-InternalInfo error.
        boolean configWritten = false;
        String configWarning = null;
        String extensionCompatibility = null;
        if ("extension".equals(type)) {
            // Режим совместимости расширения не может быть выше режима основной конфигурации:
            // иначе deploy_project падает «Режим совместимости расширения конфигурации больше
            // режима совместимости основной конфигурации» (8.5.1 к конфигурации 8.3.27).
            String requested = String.valueOf(versionFinal);
            Element parentRoot = readParentConfiguration(parentFinal);
            String parentMode = parentRoot == null ? null : childText(parentRoot, "compatibilityMode");
            extensionCompatibility = notAbove(requested, parentMode);
            configWarning = writeExtensionConfiguration(created, parentRoot,
                    configurationName(name), namePrefix, extensionCompatibility);
            if (!extensionCompatibility.equals(requested)) {
                String lowered = "режим совместимости расширения понижен до " + extensionCompatibility
                        + " — режима основной конфигурации (запрошено " + requested
                        + "): расширение с режимом выше основной конфигурации не загружается в базу";
                configWarning = configWarning == null ? lowered : configWarning + "; " + lowered;
            }
            configWritten = true;
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", created.getName());
        out.put("type", type);
        out.put("version", String.valueOf(versionFinal));
        out.put("location", created.getLocation() == null ? null : created.getLocation().toString());
        if (configWritten) {
            out.put("configurationMdoWritten", true);
            out.put("extensionCompatibilityMode", extensionCompatibility);
            out.put("note", "Configuration.mdo written and project reloaded; "
                    + "the BM namespace may take a few seconds to activate — "
                    + "poll list_md_objects until it succeeds.");
            if (configWarning != null) {
                out.put("warning", configWarning);
            }
        } else if ("configuration".equals(type)) {
            // EDT записал Configuration.mdo сам (из seed) и активирует BM-namespace
            // асинхронно — немедленный create_md_object может ещё не найти namespace.
            out.put("note", "the BM namespace may take a few seconds to activate — "
                    + "poll list_md_objects until it succeeds before create_md_object.");
        }
        return out;
    }

    private static final List<String> CONTAINED_CLASS_IDS = List.of(
        "9cd510cd-abfc-11d4-9434-004095e12fc7",
        "9fcd25a0-4822-11d4-9414-008048da11f9",
        "e3687481-0a87-462c-a166-9f34594f9bba",
        "9de14907-ec23-4a07-96f0-85521cb6b53b",
        "51f2d5d8-ea4d-4064-8892-82951750031e",
        "e68182ea-4237-4383-967f-90c1e3370bc7",
        "fb282519-d103-4dd3-bc12-cb271d631dfc"
    );

    /**
     * Builds the seed {@link Configuration} EDT persists into {@code src/Configuration/Configuration.mdo}.
     *
     * <p>Passing {@code null} (as this tool did until BUG-NEW-B) makes
     * {@code IConfigurationProjectManager.create} skip context creation entirely — the branch
     * {@code seed == null && library == null} in {@code ConfigurationProjectManager.startProjectContext}
     * writes no {@code Configuration.mdo}, so the BM namespace never activates and later
     * {@code create_md_object} fails with «namespace may not be null». The IDE's New-Configuration
     * wizard always supplies a seed; we mirror the minimum it does: a name, the Russian script variant
     * and exactly one language set as the default.
     *
     * <p>Live-smoke 1.20.0 добавил недостающее — без этого валидатор давал 4 error'а на свежем
     * проекте: {@code uuid} у Configuration и Language («Должна быть задана сущность 'uuid'»),
     * {@code dataLockControlMode=Managed} («Приложение должно использовать управляемый режим»),
     * {@code compatibilityMode} по runtime-версии проекта (иначе остаётся дефолт метамодели —
     * на EDT 2026.x это 8.5.1 — и валидатор ругается «Неподдерживаемый режим совместимости»
     * на проектах с меньшим runtime).
     */
    static Configuration newConfigurationSeed(String configName, String runtimeVersion) {
        Configuration cfg = MdClassFactory.eINSTANCE.createConfiguration();
        cfg.setUuid(UUID.randomUUID());
        cfg.setName(configName);
        cfg.setScriptVariant(ScriptVariant.RUSSIAN);
        cfg.setDataLockControlMode(DefaultDataLockControlMode.MANAGED);
        CompatibilityMode cm = CompatibilityMode.get(runtimeVersion);
        if (cm != null) {
            cfg.setCompatibilityMode(cm);
        }
        Language lang = MdClassFactory.eINSTANCE.createLanguage();
        lang.setUuid(UUID.randomUUID());
        lang.setName("Русский");
        lang.setLanguageCode("ru");
        cfg.getLanguages().add(lang);
        cfg.setDefaultLanguage(lang);
        for (String classId : CONTAINED_CLASS_IDS) {
            var slot = MdClassFactory.eINSTANCE.createContainedObject();
            slot.setClassId(UUID.fromString(classId));
            slot.setObjectId(UUID.randomUUID());
            cfg.getContainedObjects().add(slot);
        }
        return cfg;
    }

    /** 1C configuration name (no dots) derived from the project name. */
    private static String configurationName(String projectName) {
        int dot = projectName.lastIndexOf('.');
        return dot >= 0 && dot < projectName.length() - 1
                ? projectName.substring(dot + 1)
                : projectName;
    }

    /**
     * Writes a complete extension {@code src/Configuration/Configuration.mdo}
     * (including the {@code <containedObjects>} block required so deploy does not
     * fail with «Отсутствует InternalInfo») and reloads the project so EDT parses
     * it into the BM model. No-op if the file already exists.
     *
     * <p>The adopted {@code <languages>} element must reference the parent
     * configuration's language by its real {@code uuid} via
     * {@code extendedConfigurationObject} — otherwise deploy fails with
     * «Значение контролируемого свойства ОбъектРасширяемойКонфигурации … не
     * совпадает». The uuid/name/languageCode are read from the parent's
     * {@code Configuration.mdo}.
     *
     * @return a warning message when the parent language could not be resolved
     *         (a placeholder uuid was used), otherwise {@code null}
     */
    private String writeExtensionConfiguration(IProject project, Element parent,
                                               String configName, String namePrefix,
                                               String version) throws ToolException {
        IFile mdo = project.getFile("src/Configuration/Configuration.mdo");
        if (mdo.exists()) {
            return null;
        }

        ParentLanguage lang = resolveParentLanguage(parent);
        String runMode = parent == null ? null : childText(parent, "defaultRunMode");
        List<String> purposes = new ArrayList<>();
        if (parent != null) {
            for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
                if ("usePurposes".equals(node.getNodeName())) purposes.add(node.getTextContent().trim());
            }
        }
        String warning = null;
        String langUuid;
        String langName;
        String langCode;
        if (lang != null) {
            langUuid = lang.uuid;
            langName = lang.name;
            langCode = lang.code;
        } else {
            langUuid = UUID.randomUUID().toString();
            langName = "Русский";
            langCode = "ru";
            warning = "could not resolve the parent configuration language from its "
                    + "Configuration.mdo; <languages extendedConfigurationObject> was "
                    + "filled with a placeholder uuid — deploy will fail until you set "
                    + "it to the parent language's real uuid.";
        }

        // Fixed mdclass classIds for the 7 contained-object slots an extension
        // Configuration must declare; objectIds are freshly generated.

        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<mdclass:Configuration xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"")
          .append(" xmlns:mdclass=\"http://g5.1c.ru/v8/dt/metadata/mdclass\"")
          .append(" xmlns:mdclassExtension=\"http://g5.1c.ru/v8/dt/metadata/mdclass/extension\"")
          .append(" uuid=\"").append(UUID.randomUUID()).append("\">\n");
        sb.append("  <name>").append(configName).append("</name>\n");
        sb.append("  <synonym>\n    <key>ru</key>\n    <value>").append(configName)
          .append("</value>\n  </synonym>\n");
        sb.append("  <objectBelonging>Adopted</objectBelonging>\n");
        sb.append("  <extension xsi:type=\"mdclassExtension:ConfigurationExtension\">\n");
        if (runMode != null) sb.append("    <defaultRunMode>Checked</defaultRunMode>\n");
        if (!purposes.isEmpty()) sb.append("    <usePurposes>Checked</usePurposes>\n");
        sb.append("    <defaultLanguage>Checked</defaultLanguage>\n");
        sb.append("  </extension>\n");
        for (String classId : CONTAINED_CLASS_IDS) {
            sb.append("  <containedObjects classId=\"").append(classId)
              .append("\" objectId=\"").append(UUID.randomUUID()).append("\"/>\n");
        }
        sb.append("  <keepMappingToExtendedConfigurationObjectsByIDs>true")
          .append("</keepMappingToExtendedConfigurationObjectsByIDs>\n");
        if (namePrefix != null && !namePrefix.isEmpty()) {
            sb.append("  <namePrefix>").append(namePrefix).append("</namePrefix>\n");
        }
        sb.append("  <configurationExtensionCompatibilityMode>").append(version)
          .append("</configurationExtensionCompatibilityMode>\n");
        sb.append("  <configurationExtensionPurpose>Customization</configurationExtensionPurpose>\n");
        if (runMode != null) sb.append("  <defaultRunMode>").append(xmlText(runMode)).append("</defaultRunMode>\n");
        for (String purpose : purposes) {
            sb.append("  <usePurposes>").append(xmlText(purpose)).append("</usePurposes>\n");
        }
        sb.append("  <scriptVariant>Russian</scriptVariant>\n");
        sb.append("  <defaultLanguage>Language.").append(langName).append("</defaultLanguage>\n");
        sb.append("  <languages uuid=\"").append(UUID.randomUUID())
          .append("\" extendedConfigurationObject=\"").append(langUuid).append("\">\n");
        sb.append("    <name>").append(langName).append("</name>\n");
        sb.append("    <objectBelonging>Adopted</objectBelonging>\n");
        sb.append("    <extension xsi:type=\"mdclassExtension:LanguageExtension\">\n");
        sb.append("      <extendedConfigurationObject>Checked</extendedConfigurationObject>\n");
        sb.append("      <languageCode>Checked</languageCode>\n");
        sb.append("    </extension>\n");
        sb.append("    <languageCode>").append(langCode).append("</languageCode>\n");
        sb.append("  </languages>\n");
        sb.append("</mdclass:Configuration>\n");

        byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        IProgressMonitor limited = Bounded.deadlineMonitor(CREATE_LIMIT);
        try {
            workspace.run((IWorkspaceRunnable) monitor -> {
                IFolder src = project.getFolder("src");
                if (!src.exists()) {
                    src.create(true, true, monitor);
                }
                IFolder cfgDir = project.getFolder("src/Configuration");
                if (!cfgDir.exists()) {
                    cfgDir.create(true, true, monitor);
                }
                mdo.create(new ByteArrayInputStream(bytes), true, monitor);
            }, limited);
            // Reload so EDT parses the new Configuration.mdo into the BM model.
            project.close(limited);
            project.open(limited);
        } catch (OperationCanceledException e) {
            throw new ToolException(limitText("запись Configuration.mdo и перезагрузка расширения '"
                + project.getName() + "'"));
        } catch (CoreException e) {
            throw new ToolException("extension project created, but writing "
                    + "Configuration.mdo failed: " + e.getMessage());
        }
        return warning;
    }

    /** Parent configuration language coordinates needed for an adopted extension language. */
    private static final class ParentLanguage {
        final String uuid;
        final String name;
        final String code;
        ParentLanguage(String uuid, String name, String code) {
            this.uuid = uuid;
            this.name = name;
            this.code = code;
        }
    }

    /**
     * Reads the parent configuration's primary {@code <languages>} element from its
     * {@code src/Configuration/Configuration.mdo}. Returns {@code null} when the file
     * is missing or cannot be parsed.
     */
    private static ParentLanguage resolveParentLanguage(Element parent) {
        if (parent == null) return null;
        NodeList langs = parent.getElementsByTagName("languages");
        if (langs.getLength() == 0) {
            return null;
        }
        Element lang = (Element) langs.item(0);
        String uuid = lang.getAttribute("uuid");
        if (uuid == null || uuid.isEmpty()) {
            return null;
        }
        String name = childText(lang, "name");
        String code = childText(lang, "languageCode");
        return new ParentLanguage(uuid,
                name == null || name.isEmpty() ? "Русский" : name,
                code == null || code.isEmpty() ? "ru" : code);
    }

    /**
     * Корневой элемент метаданных родителя для заимствования языка и контролируемых свойств.
     */
    private Element readParentConfiguration(IProject parent) {
        if (parent == null) {
            return null;
        }
        IFile cfg = parent.getFile("src/Configuration/Configuration.mdo");
        try {
            if (cfg == null || !cfg.exists()) {
                return null;
            }
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            try {
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            } catch (Exception ignore) {
                // feature unsupported by this parser — the parsed file is trusted project metadata
            }
            Document doc;
            try (InputStream in = cfg.getContents()) {
                doc = factory.newDocumentBuilder().parse(in);
            }
            return doc.getDocumentElement();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * {@code requested}, но не выше {@code limit}; версии вида {@code 8.3.27} сравниваются по
     * числам. Предел неизвестен или не разбирается как версия — {@code requested} как есть.
     */
    static String notAbove(String requested, String limit) {
        int[] r = versionNumbers(requested);
        int[] l = versionNumbers(limit);
        if (r == null || l == null) {
            return requested;
        }
        for (int i = 0; i < Math.max(r.length, l.length); i++) {
            int a = i < r.length ? r[i] : 0;
            int b = i < l.length ? l[i] : 0;
            if (a != b) {
                return a > b ? limit : requested;
            }
        }
        return requested;
    }

    private static int[] versionNumbers(String version) {
        if (version == null || version.isBlank()) {
            return null;
        }
        String[] parts = version.trim().split("\\.");
        int[] out = new int[parts.length];
        try {
            for (int i = 0; i < parts.length; i++) {
                out[i] = Integer.parseInt(parts[i]);
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return out;
    }

    /** Text of the first direct child element {@code <tag>} of {@code parent}, or {@code null}. */
    private static String xmlText(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String childText(Element parent, String tag) {
        NodeList nl = parent.getElementsByTagName(tag);
        for (int i = 0; i < nl.getLength(); i++) {
            Node n = nl.item(i);
            if (n.getParentNode() == parent) {
                String text = n.getTextContent();
                return text == null ? null : text.trim();
            }
        }
        return null;
    }

    private Version findRuntimeVersion(String s) {
        for (IRuntime r : runtimeRegistry.getRuntimes()) {
            if (String.valueOf(r.getVersion()).equals(s)) {
                return r.getVersion();
            }
        }
        return null;
    }

    private List<String> listVersions() {
        List<String> out = new ArrayList<>();
        for (IRuntime r : runtimeRegistry.getRuntimes()) {
            out.add(String.valueOf(r.getVersion()));
        }
        return out;
    }
}
