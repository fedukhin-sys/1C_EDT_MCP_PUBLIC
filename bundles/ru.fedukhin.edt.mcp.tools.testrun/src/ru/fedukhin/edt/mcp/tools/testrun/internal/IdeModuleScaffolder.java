package ru.fedukhin.edt.mcp.tools.testrun.internal;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.emf.ecore.EObject;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.internal.BmPersistentExecutor;
import ru.fedukhin.edt.mcp.tools.md.internal.BmSyncWaiter;
import ru.fedukhin.edt.mcp.tools.md.internal.EditorBuffers;
import ru.fedukhin.edt.mcp.tools.md.internal.FileEditLocks;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectFactory;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectLocator;
import ru.fedukhin.edt.mcp.tools.md.internal.ModuleFileBootstrap;
import ru.fedukhin.edt.mcp.tools.md.internal.PropertyAccessor;

/**
 * Реализация {@link TestRunnerInstaller.ModuleScaffolder} через BM Framework и Eclipse IProject.
 *
 * <p>Делегирует создание MdObject в {@link MdObjectFactory}, bootstrap пустого Module.bsl —
 * в {@link ModuleFileBootstrap}, установку флагов server/client — в {@link PropertyAccessor}.
 * Проверка существования ({@link #exists}) реализована через файловую систему (папка
 * {@code src/CommonModules/<Name>/}) — без BM-транзакции, что безопасно читать в любой момент.
 * Удаление ({@link #deleteModule}) удаляет папку CommonModule из файловой системы;
 * BM-индекс перестраивается при обновлении workspace в IDE.
 */
@Singleton
public class IdeModuleScaffolder implements TestRunnerInstaller.ModuleScaffolder {

    private static final String BOM = String.valueOf((char) 0xFEFF);

    private final EditorBuffers buffers = new EditorBuffers();
    private static final String CONFIGURATION_MDO = "src/Configuration/Configuration.mdo";

    private final BmPersistentExecutor executor;
    private final MdObjectFactory  factory;
    private final ModuleFileBootstrap bootstrap;
    private final PropertyAccessor properties;
    private final MdObjectLocator  locator;

    /** Предел ожидания записи {@code Configuration.mdo} при проверке остатков. */
    private final long configurationWaitMillis;

    @Inject
    public IdeModuleScaffolder(BmPersistentExecutor executor,
                                MdObjectFactory factory,
                                ModuleFileBootstrap bootstrap,
                                PropertyAccessor properties,
                                MdObjectLocator locator) {
        this(executor, factory, bootstrap, properties, locator, BmSyncWaiter.DEFAULT_MAX_MILLIS);
    }

    /** Test seam: свой предел ожидания {@code Configuration.mdo}. */
    public IdeModuleScaffolder(BmPersistentExecutor executor,
                                MdObjectFactory factory,
                                ModuleFileBootstrap bootstrap,
                                PropertyAccessor properties,
                                MdObjectLocator locator,
                                long configurationWaitMillis) {
        this.configurationWaitMillis = configurationWaitMillis;
        this.executor       = executor;
        this.factory        = factory;
        this.bootstrap      = bootstrap;
        this.properties     = properties;
        this.locator        = locator;
    }

    /**
     * Проверяет существование CommonModule по файловой системе.
     * fqn вида {@code "CommonModule.<Name>"} — извлекает имя после точки.
     */
    @Override
    public boolean exists(IProject project, String fqn) {
        String name = moduleNameFromFqn(fqn);
        if (name == null) return false;
        Path folder = commonModuleFolder(project, name);
        return Files.exists(folder);
    }

    /**
     * Task #10: проверяет наличие MdObject в BM-индексе (включая zombie от partial
     * install'ов до Fix B). Используется uninstall'ом, чтобы найти и почистить
     * остатки даже когда disk-folder уже отсутствует.
     */
    @Override
    public boolean existsInBm(IProject project, String fqn) {
        if (exists(project, fqn)) return true;
        boolean[] found = new boolean[1];
        executor.execute(project, "MCP check zombie " + fqn,
                (IBmSingleNamespaceTask<Void>) txn -> {
            found[0] = txn.getTopObjectByFqn(fqn) != null;
            return null;
        });
        return found[0];
    }

    /** Гейт по корню конфигурации: раннер пишет модули и врезку в модуль приложения. */
    @Override
    public void requireInstallable(IProject project) throws ToolException {
        try {
            executor.requireEditable(project, "Configuration");
        } catch (ToolException e) {
            throw new ToolException("раннер тестов не установлен: " + e.getMessage()
                + ". Установите раннер в расширение: install_test_runner с проектом расширения этой конфигурации", e);
        }
    }

    @Override
    public void createClientModule(IProject project, String name) throws ToolException {
        createModuleWithRollback(project, name, /*server*/ false, /*client*/ true,
                BslRunnerTemplates.clientModuleBody(
                        TestRunnerInstaller.serverModule(project.getName())));
    }

    @Override
    public void createServerModule(IProject project, String name) throws ToolException {
        createModuleWithRollback(project, name, /*server*/ true, /*client*/ false,
                BslRunnerTemplates.serverModuleBody());
        // Серверный модуль должен быть виден клиенту: без serverCall=true
        // тонкий клиент при старте падает «Переменная не определена
        // (EDT_MCP_TestRunner_Сервер)». Чиним отдельным шагом после
        // setFlags, чтобы PropertyAccessor.set успел распарсить FQN.
        setServerCall(project, "CommonModule." + name);
    }

    /**
     * Task #10 fix: atomic create — если любой шаг после {@code factory.create}
     * упадёт, откатываем BM-MdObject через {@link #deleteModule}. Без этого
     * partial install оставлял zombie BM-объект, и
     * {@code uninstall_test_runner}/{@code list_md_objects} его не видели
     * (потому что disk-folder отсутствовал), но повторный {@code install}
     * падал «name already exists». См. stage-8c-status §«Pre-existing bug».
     */
    private void createModuleWithRollback(IProject project, String name,
                                          boolean server, boolean client,
                                          String body) throws ToolException {
        String fqn = factory.create(project, "CommonModule", name, null, null);
        try {
            // BM пишет .mdo асинхронно: пока файла нет, каталог модуля появляется «из ниоткуда» посреди
            // создания Module.bsl, а откат ниже сносит то, что ещё пишется (chk.F2). Ждём с пределом;
            // не дождались — идём дальше, ensureFolder терпит уже существующий каталог.
            BmSyncWaiter.awaitStableFile(project, "src/CommonModules/" + name + "/" + name + ".mdo",
                    BmSyncWaiter.DEFAULT_MAX_MILLIS);
            String modulePath = bootstrap.ensureModuleBsl(project, fqn);
            writeBody(project, modulePath, body);
            setFlags(project, fqn, server, client);
        } catch (ToolException | RuntimeException e) {
            try {
                deleteModule(project, fqn);
            } catch (Throwable rollbackErr) {
                // Best-effort rollback; surface ORIGINAL error wrapped с подсказкой про cleanup.
                throw new ToolException("create CommonModule '" + name + "' failed: "
                        + e.getMessage() + "; rollback also failed: "
                        + rollbackErr.getMessage());
            }
            throw e instanceof ToolException te ? te
                    : new ToolException("create CommonModule '" + name + "' failed: " + e.getMessage());
        }
    }

    /**
     * Удаляет CommonModule: detach из BM (через глобальный контекст — auto-save
     * .mdo) + удаление папки CommonModule с диска. Без detach из BM
     * {@link MdObjectFactory#create} при последующем install_test_runner
     * получал бы «name already exists» от BM-индекса при том, что .mdo на
     * диске не было — старая bug Stage 7b Task #9.
     *
     * <p>Идемпотентен: если top-object нет в BM — просто чистит файлы;
     * если файлов нет — просто чистит BM.
     */
    @Override
    public void deleteModule(IProject project, String fqn) throws ToolException {
        String name = moduleNameFromFqn(fqn);
        if (name == null) return;

        Throwable[] err = new Throwable[1];
        executor.execute(project, "MCP delete " + fqn, (IBmSingleNamespaceTask<Void>) txn -> {
            try {
                IBmObject obj = txn.getTopObjectByFqn(fqn);
                if (obj == null) return null;
                // Убираем из Configuration.commonModules чтобы парент тоже
                // re-serialized без FQN-ссылки на удалённый модуль. Live smoke
                // 2026-05-17 показал: iterator.remove() на этой EList silent
                // no-op (под-капотом — BM proxy view); прямой remove(EObject)
                // должен работать т.к. EList API явно мутирующий.
                IBmObject cfgObj = txn.getTopObjectByFqn("Configuration");
                if (cfgObj instanceof Configuration cfg && obj instanceof CommonModule cm) {
                    cfg.getCommonModules().remove(cm);
                }
                txn.detachTopObject(obj);
            } catch (com._1c.g5.v8.bm.core.BmDeadlockDetectedException deadlock) {
                throw deadlock;     // откат и повтор задачи делает контекст редактирования
            } catch (Throwable t) {
                err[0] = t;
            }
            return null;
        });
        if (err[0] instanceof ToolException te) throw te;
        if (err[0] != null) {
            throw new ToolException("BM detach '" + fqn + "' failed: " + err[0].getMessage(),
                    err[0] instanceof Exception ex ? ex : new RuntimeException(err[0]));
        }

        List<String> failedToDelete = new ArrayList<>();
        Path folder = commonModuleFolder(project, name);
        if (Files.exists(folder)) {
            try (Stream<Path> stream = Files.walk(folder)) {
                stream.sorted(Comparator.reverseOrder())
                      .forEach(p -> {
                          try {
                              Files.delete(p);
                          } catch (IOException notDeleted) {
                              // не молчим: остаток увидит leftovers(), а ниже падает ToolException
                              failedToDelete.add(p + ": " + notDeleted.getMessage());
                          }
                      });
            } catch (IOException e) {
                throw new ToolException("delete CommonModule '" + name + "' failed: " + e.getMessage(), e);
            }
        }
        // Файлы убраны мимо workspace: без refreshLocal EDT держит в кэше старое дерево, и повторный
        // install упирается в «Ресурс уже существует» (chk.F2).
        refreshModuleFolder(project, name);
        if (!failedToDelete.isEmpty()) {
            throw new ToolException("CommonModule '" + name + "': не удалены файлы " + failedToDelete);
        }
    }

    /**
     * Остатки модулей после снятия: каталог на диске, объект в BM, ссылка в {@code Configuration.mdo}.
     * Workspace обновляется один раз на вызов. Строку в {@code Configuration.mdo} BM убирает асинхронно, поэтому
     * сперва ждём стабильного файла и ещё ограниченное время, пока строка уйдёт; если стоит и после предела,
     * это «запись может ещё идти», а не утверждение «не снят».
     */
    @Override
    public List<String> leftovers(IProject project, List<String> fqns) {
        IFolder modules = project.getFolder("src/CommonModules");
        if (modules != null) {
            try {
                modules.refreshLocal(IResource.DEPTH_ONE, null);
            } catch (CoreException e) {
                // Диск уже в нужном состоянии; кэш workspace EDT подтянет при следующем обновлении.
            }
        }
        BmSyncWaiter.awaitStableFile(project, CONFIGURATION_MDO, configurationWaitMillis);
        List<String> names = new ArrayList<>();
        for (String fqn : fqns) {
            String name = moduleNameFromFqn(fqn);
            if (name != null) names.add(name);
        }
        List<String> stillListed = mentionedInConfiguration(project, names, configurationWaitMillis);
        List<String> left = new ArrayList<>();
        for (String fqn : fqns) {
            String name = moduleNameFromFqn(fqn);
            if (name == null) continue;
            if (Files.exists(commonModuleFolder(project, name))) {
                left.add(fqn + ": каталог src/CommonModules/" + name + " остался на диске");
            }
            if (stillListed.contains(name)) {
                left.add(fqn + ": строка в src/Configuration/Configuration.mdo ещё стоит - запись может ещё идти, "
                    + "перепроверьте через несколько секунд (чтение файла или list_md_objects)");
            }
            if (inBm(project, fqn)) {
                left.add(fqn + ": объект остался в модели BM");
            }
        }
        return left;
    }

    private boolean inBm(IProject project, String fqn) {
        boolean[] found = new boolean[1];
        executor.execute(project, "MCP check leftovers " + fqn, (IBmSingleNamespaceTask<Void>) txn -> {
            found[0] = txn.getTopObjectByFqn(fqn) != null;
            return null;
        });
        return found[0];
    }

    /**
     * Имена модулей, на которые {@code Configuration.mdo} ещё ссылается; файл перечитывается до предела, пока
     * список не опустеет (блокирующее ожидание с пределом и нарастающей паузой, не холостой цикл).
     */
    private static List<String> mentionedInConfiguration(IProject project, List<String> names, long maxMillis) {
        Path mdo = Path.of(project.getLocation().toOSString(), "src", "Configuration", "Configuration.mdo");
        long deadline = System.currentTimeMillis() + maxMillis;
        long pause = 50L;
        while (true) {
            List<String> listed = new ArrayList<>();
            if (Files.isRegularFile(mdo)) {
                String text;
                try {
                    text = Files.readString(mdo, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    text = null; // прочитать не смогли: остаток не опровергнут, считаем стоящим
                }
                for (String name : names) {
                    if (text == null || text.contains(">CommonModule." + name + "<")) listed.add(name);
                }
            }
            long remaining = deadline - System.currentTimeMillis();
            if (listed.isEmpty() || remaining <= 0) return listed;
            try {
                Thread.sleep(Math.min(pause, remaining));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return listed;
            }
            pause = Math.min(pause * 2, 800L);
        }
    }

    /** Файлы убраны мимо workspace: родитель обновляется на один уровень, чтобы EDT не держал старое дерево. */
    private static void refreshModuleFolder(IProject project, String name) {
        IFolder folder = project.getFolder("src/CommonModules/" + name);
        if (folder == null || !(folder.getParent() instanceof IFolder parent)) return;
        try {
            parent.refreshLocal(IResource.DEPTH_ONE, null);
        } catch (CoreException e) {
            // Файлы на диске уже в нужном состоянии; кэш workspace EDT подтянет при следующем обновлении.
        }
    }

    @Override
    public String readModuleBody(IProject project, String name) {
        Path file = moduleFile(project, name);
        if (!Files.isRegularFile(file)) return null;
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            return text.startsWith(BOM) ? text.substring(1) : text;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Перезаписывает текст модуля раннера (обновление по шаблону). BOM сохраняется, если был:
     * EDT пишет .bsl с ним, и перезапись не должна менять форму файла. После записи ресурс
     * обновляется в workspace — иначе EDT до ручного обновления видит старый текст и
     * {@code deploy_project} публикует его.
     */
    @Override
    public void writeModuleBody(IProject project, String name, String body) throws ToolException {
        // Проверка BOM и запись: один цикл под замком файла, общим с write_module и остальными правками .bsl.
        IFile locked = project.getFile("src/CommonModules/" + name + "/Module.bsl");
        if (locked == null) {
            writeModuleBodyUnlocked(project, name, body);
            return;
        }
        FileEditLocks.withLock(locked, () -> {
            if (locked.exists()) {
                buffers.requireSaved(locked);   // несохранённые правки в редакторе не затираются
            }
            writeModuleBodyUnlocked(project, name, body);
            return null;
        });
    }

    private void writeModuleBodyUnlocked(IProject project, String name, String body) throws ToolException {
        Path file = moduleFile(project, name);
        try {
            boolean hadBom = Files.isRegularFile(file)
                && Files.readString(file, StandardCharsets.UTF_8).startsWith(BOM);
            Files.writeString(file, hadBom ? BOM + body : body, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ToolException("rewrite module '" + name + "' failed: " + e.getMessage(), e);
        }
        IFile resource = project.getFile("src/CommonModules/" + name + "/Module.bsl");
        if (resource != null) {
            try {
                resource.refreshLocal(IResource.DEPTH_ZERO, null);
            } catch (CoreException e) {
                // Файл записан; EDT подхватит его при следующем обновлении workspace.
            }
        }
    }

    // -------------------------------------------------------------------------

    private void writeBody(IProject project, String modulePath, String body) throws ToolException {
        Path absolute = Path.of(project.getLocation().toOSString()).resolve(modulePath);
        // Файл уже есть (повторная установка): запись под замком и не поверх несохранённого редактора.
        IFile resource = project.getFile(modulePath);
        if (resource != null && Files.exists(absolute)) {
            FileEditLocks.withLock(resource, () -> {
                buffers.requireSaved(resource);
                writeBodyFile(absolute, modulePath, body);
                return null;
            });
            return;
        }
        writeBodyFile(absolute, modulePath, body);
    }

    private static void writeBodyFile(Path absolute, String modulePath, String body) throws ToolException {
        try {
            Files.createDirectories(absolute.getParent());
            Files.writeString(absolute, body, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ToolException("write module body '" + modulePath + "' failed: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean ensureClientOrdinaryApplication(IProject project, String name) throws ToolException {
        String fqn = "CommonModule." + name;
        boolean[] changed = {false};
        ToolException[] failure = {null};
        executor.execute(project, "MCP update flags " + fqn, (IBmSingleNamespaceTask<Void>) txn -> {
            try {
                var module = (com._1c.g5.v8.dt.metadata.mdclass.CommonModule) locator.findTop(txn, fqn, project.getName());
                if (!module.isClientOrdinaryApplication()) {
                    module.setClientOrdinaryApplication(true);
                    changed[0] = true;
                }
            } catch (ToolException e) {
                failure[0] = e;
            }
            return null;
        });
        if (failure[0] != null) throw failure[0];
        return changed[0];
    }

    private void setFlags(IProject project, String fqn,
                          boolean server, boolean client) throws ToolException {
        Throwable[] err = new Throwable[1];
        executor.execute(project, "MCP set flags " + fqn, (IBmSingleNamespaceTask<Void>) txn -> {
            try {
                IBmObject bmObj = locator.findTop(txn, fqn, project.getName());
                EObject eobj = (EObject) bmObj;
                properties.set(eobj, "CommonModule", project, "server", server);
                properties.set(eobj, "CommonModule", project, "client", client);
                properties.set(eobj, "CommonModule", project, "clientOrdinaryApplication", client);
            } catch (ToolException te) {
                err[0] = te;
            }
            return null;
        });
        if (err[0] instanceof ToolException te) throw te;
    }

    private void setServerCall(IProject project, String fqn) throws ToolException {
        Throwable[] err = new Throwable[1];
        executor.execute(project, "MCP set serverCall " + fqn, (IBmSingleNamespaceTask<Void>) txn -> {
            try {
                IBmObject bmObj = locator.findTop(txn, fqn, project.getName());
                EObject eobj = (EObject) bmObj;
                // Whitelisted property name is "serverCallsAllowed" (PropertyAccessor maps
                // it to CommonModule.setServerCall) — "serverCall" is rejected by the whitelist.
                properties.set(eobj, "CommonModule", project, "serverCallsAllowed", true);
            } catch (ToolException te) {
                err[0] = te;
            }
            return null;
        });
        if (err[0] instanceof ToolException te) throw te;
    }

    private static String moduleNameFromFqn(String fqn) {
        if (fqn == null) return null;
        int dot = fqn.indexOf('.');
        if (dot < 0 || dot == fqn.length() - 1) return null;
        return fqn.substring(dot + 1);
    }

    private static Path commonModuleFolder(IProject project, String name) {
        return Path.of(project.getLocation().toOSString(), "src", "CommonModules", name);
    }

    private static Path moduleFile(IProject project, String name) {
        return commonModuleFolder(project, name).resolve("Module.bsl");
    }
}
