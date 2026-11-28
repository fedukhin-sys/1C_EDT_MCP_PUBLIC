package ru.fedukhin.edt.mcp.tools.infobase.internal;

import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseReferenceException;
import com._1c.g5.v8.dt.platform.services.model.FileConnectionString;
import com._1c.g5.v8.dt.platform.services.model.IConnectionString;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com._1c.g5.v8.dt.platform.services.model.ModelFactory;
import com._1c.g5.v8.dt.platform.services.model.Section;
import com._1c.g5.v8.dt.platform.services.model.ServerConnectionString;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import ru.fedukhin.edt.mcp.core.api.ToolException;

public class InfobaseRegistry {

    private final IInfobaseManager manager;
    private final RuntimeCli runtimeCli;

    @Inject
    public InfobaseRegistry(IInfobaseManager manager, RuntimeCli runtimeCli) {
        this.manager = manager;
        this.runtimeCli = runtimeCli;
    }

    public void reload() throws ToolException {
        try (var lock = listLock("reload_infobases")) {
            reloadList();
        } catch (IOException e) {
            throw new ToolException("Не удалось перечитать список баз: " + e.getMessage(), e);
        }
    }

    private void reloadList() throws ToolException {
        invokeManager("reload", org.eclipse.core.runtime.IProgressMonitor.class, new org.eclipse.core.runtime.NullProgressMonitor());
        var status = manager.getLoadStatus();
        if (status != null && status.matches(org.eclipse.core.runtime.IStatus.ERROR | org.eclipse.core.runtime.IStatus.CANCEL)) {
            throw new ToolException("Не удалось перечитать список баз: " + status.getMessage());
        }
    }

    private static ru.fedukhin.edt.mcp.core.ipc.InterProcessLock listLock(String operation)
            throws ToolException, IOException {
        try {
            return ru.fedukhin.edt.mcp.core.ipc.InterProcessLock.acquire("ibases-v8i",
                    operation + " pid=" + ProcessHandle.current().pid(), Duration.ofSeconds(10));
        } catch (ru.fedukhin.edt.mcp.core.ipc.LockTimeoutException e) {
            throw new ToolException(e.getMessage(), e);
        }
    }

    /** Меняем копию секции. Объект в модели EDT обновляет сам менеджер в транзакции. */
    public String setVersion(String name, String version) throws ToolException {
        if (!version.matches("[0-9]+([.][0-9]+){2,3}")) {
            throw new ToolException("version: ожидается версия платформы из трёх или четырёх чисел");
        }
        InfobaseReference ref = findByName(name).orElseThrow(() -> new ToolException("База не найдена: " + name));
        var id = ref.getUuid();
        try (var lock = listLock("set_infobase_version")) {
            // EDT сохраняет список целиком. У соседней инстанции с момента открытия могли появиться новые базы.
            reloadList();
            var current = findByUuid(id).orElseThrow(() -> new ToolException("Регистрация базы изменилась: " + name));
            if (!name.equals(current.getName())) throw new ToolException("Регистрация базы изменилась: " + name);
            if (!version.equals(current.getVersion())) {
                InfobaseReference copy = org.eclipse.emf.ecore.util.EcoreUtil.copy(current);
                copy.setVersion(version);
                invokeManager("update", Section.class, copy);
            }
            String saved = findByUuid(id).map(InfobaseReference::getVersion).orElse(null);
            if (!version.equals(saved)) throw new ToolException("EDT не подтвердила версию базы " + name);
            return saved;
        } catch (IOException e) {
            throw new ToolException("Не удалось изменить список баз: " + e.getMessage(), e);
        }
    }

    private void invokeManager(String operation, Class<?> parameter, Object value) throws ToolException {
        try {
            IInfobaseManager.class.getMethod(operation, parameter).invoke(manager, value);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause();
            throw new ToolException("EDT: " + operation + ": " + cause.getMessage(), cause);
        } catch (ReflectiveOperationException | LinkageError e) {
            throw new ToolException("Метод менеджера баз недоступен в этой версии EDT: " + operation, e);
        }
    }

    public List<InfobaseReference> listAll() {
        List<InfobaseReference> out = new ArrayList<>();
        var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Section, Boolean>());
        var pending = new java.util.ArrayDeque<java.util.Iterator<Section>>();
        pending.push(manager.getAll().iterator());
        while (!pending.isEmpty()) {
            var entries = pending.peek();
            if (!entries.hasNext()) {
                pending.pop();
                continue;
            }
            Section section = entries.next();
            if (!seen.add(section)) continue;
            if (section instanceof InfobaseReference ref) out.add(ref);
            else if (section instanceof com._1c.g5.v8.dt.platform.services.model.Group group) {
                pending.push(group.getSubsections().iterator());
            }
        }
        return out;
    }

    public Optional<InfobaseReference> findByName(String name) { return manager.findInfobaseByName(name); }

    public Optional<InfobaseReference> findByUuid(UUID uuid) { return manager.findInfobaseByUuid(uuid); }

    /** При одинаковых именах групп выбор базы требует её UUID. */
    public InfobaseReference unique(String nameOrUuid) throws ToolException {
        UUID uuid = null;
        try { uuid = UUID.fromString(nameOrUuid); } catch (IllegalArgumentException ignored) { }
        if (uuid != null && uuid.toString().equalsIgnoreCase(nameOrUuid)) {
            return findByUuid(uuid).orElseThrow(() -> new ToolException("База не найдена: " + nameOrUuid));
        }
        var matches = listAll().stream().filter(r -> nameOrUuid.equalsIgnoreCase(r.getName())).toList();
        if (matches.isEmpty()) throw new ToolException("База не найдена: " + nameOrUuid);
        if (matches.size() > 1) throw new ToolException("Несколько баз с именем " + nameOrUuid + ", укажите UUID: "
            + matches.stream().map(r -> String.valueOf(r.getUuid())).toList());
        return matches.get(0);
    }

    /**
     * Create a FILE infobase: launch {@code 1cv8.exe CREATEINFOBASE} via {@link RuntimeCli},
     * then register the resulting {@link InfobaseReference} in EDT under {@code groupName}.
     * The {@code location} folder must NOT exist or must be empty.
     */
    public InfobaseReference createFileInfobase(String name, Path location, String version,
                                                String groupName, Duration timeout) throws ToolException {
        return createFileInfobase(name, UUID.randomUUID(), location, version, groupName, timeout);
    }

    /**
     * То же с заданным UUID: сценарий «база из .dt» берёт межпроцессный замок по UUID будущей
     * базы ещё до её создания, поэтому UUID выбирается заранее.
     */
    public InfobaseReference createFileInfobase(String name, UUID uuid, Path location, String version,
                                                String groupName, Duration timeout) throws ToolException {
        if (Files.exists(location)) {
            try (Stream<Path> children = Files.list(location)) {
                if (children.findAny().isPresent()) {
                    throw new ToolException("location '" + location + "' is not empty");
                }
            } catch (IOException e) {
                throw new ToolException("failed to inspect '" + location + "': " + e.getMessage(), e);
            }
        }

        runtimeCli.createFileInfobase(location, version, timeout);

        FileConnectionString cs = ModelFactory.eINSTANCE.createFileConnectionString();
        cs.setFile(location.toString());
        return register(name, uuid, cs, version, groupName);
    }

    /**
     * Серверная база: {@code CREATEINFOBASE Srvr=…;Ref=…} через {@link RuntimeCli} и регистрация в EDT
     * со строкой подключения {@code Srvr=<server>;Ref=<ref>}. {@code groupName = null} — корень
     * списка баз.
     */
    public InfobaseReference createServerInfobase(String name, UUID uuid, ServerInfobaseParams params,
                                                  String version, String groupName, Duration timeout)
            throws ToolException {
        runtimeCli.createServerInfobase(params, version, timeout);

        ServerConnectionString cs = ModelFactory.eINSTANCE.createServerConnectionString();
        cs.setServer(params.server());
        cs.setReference(params.ref());
        return register(name, uuid, cs, version, groupName);
    }

    private InfobaseReference register(String name, UUID uuid, IConnectionString connection, String version,
                                       String groupName) throws ToolException {
        InfobaseReference ref = ModelFactory.eINSTANCE.createInfobaseReference();
        ref.setName(name);
        ref.setUuid(uuid);
        // При создании базы конкретная сборка нужна CLI. В списке EDT хранится ветка платформы.
        ref.setVersion(version != null && version.matches("[0-9]+([.][0-9]+){3}")
                ? version.substring(0, version.lastIndexOf('.')) : version);
        ref.setConnectionString(connection);
        ref.setShowInList(true);

        try {
            manager.add(ref, groupName);
        } catch (InfobaseReferenceException e) {
            throw new ToolException("failed to register infobase: " + e.getMessage(), e);
        }
        return ref;
    }

    public void delete(InfobaseReference ref, boolean deleteFiles) throws ToolException {
        try {
            manager.delete(ref);
        } catch (InfobaseReferenceException e) {
            throw new ToolException("infobase in use: " + e.getMessage(), e);
        }
        if (deleteFiles && ref.getConnectionString() instanceof FileConnectionString fcs) {
            Path dir = Path.of(fcs.getFile());
            if (Files.exists(dir)) {
                deleteRecursively(dir);
            }
        }
    }

    /**
     * Удаляет каталог ИБ и сообщает о том, что удалить не удалось.
     *
     * <p>Раньше здесь стоял {@code forEach(File::delete)}, а он возвращает {@code false} вместо
     * исключения: при занятом файле ИБ (открыт клиент 1С, работает отладчик) каталог оставался
     * на диске, а инструмент рапортовал успех. Обходим дерево «снизу вверх», ошибки копим и
     * поднимаем одним {@link ToolException} — так видно все остатки, а не только первый.
     */
    static void deleteRecursively(Path dir) throws ToolException {
        List<String> failed = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException | RuntimeException e) {
                    failed.add(p.toString());
                }
            });
        } catch (IOException e) {
            throw new ToolException("failed to delete files: " + e.getMessage(), e);
        }
        if (!failed.isEmpty()) {
            throw new ToolException("failed to delete " + failed.size() + " file(s) under '"
                + dir + "' (infobase files may still be in use by a running 1С client): "
                + String.join(", ", failed));
        }
    }
}
