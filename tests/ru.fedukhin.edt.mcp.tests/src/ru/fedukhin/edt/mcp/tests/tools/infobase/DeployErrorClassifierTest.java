package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.NoSuchFileException;
import java.util.List;
import java.util.Optional;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.MultiStatus;
import org.eclipse.core.runtime.Status;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployErrorClassifier;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployErrorClassifier.Classified;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployErrorClassifier.DeployErrorKind;

public class DeployErrorClassifierTest {

    private static final String PLUGIN = "ru.fedukhin.edt.mcp.tests";
    private static final String WRAPPER = "Ошибка получения списка изменений";

    /** Корень спрятан под обёрткой EDT: верхнее сообщение ничего не говорит. */
    private static Classified viaChain(String rootText) {
        IStatus status = new Status(IStatus.ERROR, PLUGIN, WRAPPER, new RuntimeException(rootText));
        return DeployErrorClassifier.classify(status, null);
    }

    private static void check(DeployErrorKind kind, String rootText) {
        Classified c = viaChain(rootText);
        assertEquals(rootText, kind, c.kind());
        assertTrue(c.rootCause(), c.rootCause().contains(rootText));
        assertFalse(c.hint().isBlank());
    }

    @Test
    public void knownTexts_classified() {
        check(DeployErrorKind.SNAPSHOT_FORMAT, "Неизвестная версия формата 2.21");
        check(DeployErrorKind.EXTENSION_MISSING, "расширение конфигурации с указанным именем не найдено");
        check(DeployErrorKind.IB_LOCKED, "Ошибка блокировки ИБ");
        check(DeployErrorKind.DANGLING_OBJECT, "zip:///CommonModules/null.xml");
        check(DeployErrorKind.ROOT_UUID_MISMATCH,
            "Идентификатор корня 11111111-2222-3333-4444-555555555555 отличается от 66666666-7777-8888-9999-000000000000");
        check(DeployErrorKind.UNKNOWN_METADATA_OBJECT, "Неизвестный объект метаданных: Справочник.Икс");
        check(DeployErrorKind.OBJECT_FILE_MISSING, "Файл объекта не существует");
        check(DeployErrorKind.XDTO_FORM,
            "Несоответствие свойства и элемента данных XDTO: Свойство: 'ValuesPicture'");
        check(DeployErrorKind.MERGE_IN_PROGRESS, "База находится в процессе объединения");
        check(DeployErrorKind.ALREADY_CONNECTED, "Infobase is already connected");
    }

    @Test
    public void snapshotFormat_hintHasVersion() {
        assertTrue(viaChain("Неизвестная версия формата 2.21").hint().contains("2.21"));
    }

    @Test
    public void xdto_hintNamesPropertyAndTool() {
        Classified c = viaChain("Несоответствие свойства и элемента данных XDTO: Свойство: 'ValuesPicture'");
        assertTrue(c.hint(), c.hint().contains("ValuesPicture"));
        assertTrue(c.hint(), c.hint().contains("borrow_form_pictures"));
    }

    @Test
    public void xdto_englishText() {
        Classified c = viaChain("Property and data element mismatch: Property: 'ValuesPicture'");
        assertEquals(DeployErrorKind.XDTO_FORM, c.kind());
        assertTrue(c.hint().contains("ValuesPicture"));
    }

    @Test
    public void rootUuidMismatch_hintHasBothIds() {
        Classified c = viaChain(
            "Идентификатор 11111111-2222-3333-4444-555555555555 отличается от 66666666-7777-8888-9999-000000000000");
        assertTrue(c.hint().contains("11111111-2222-3333-4444-555555555555"));
        assertTrue(c.hint().contains("66666666-7777-8888-9999-000000000000"));
    }

    @Test
    public void unsupportedOperationWithoutMessage_isDangling() {
        Classified c = DeployErrorClassifier.classify(null, new UnsupportedOperationException());
        assertEquals(DeployErrorKind.DANGLING_OBJECT, c.kind());
        assertTrue(c.rootCause(), c.rootCause().contains("UnsupportedOperationException"));
    }

    @Test
    public void unsupportedOperationNestedInStatus_isDangling() {
        IStatus status = new Status(IStatus.ERROR, PLUGIN, WRAPPER,
            new RuntimeException(new UnsupportedOperationException()));
        assertEquals(DeployErrorKind.DANGLING_OBJECT, DeployErrorClassifier.classify(status, null).kind());
    }

    @Test
    public void flowRace_noSuchFile() {
        Classified c = DeployErrorClassifier.classify(null,
            new RuntimeException(new NoSuchFileException("C:\\ws\\.metadata\\ib-sync\\flows\\26")));
        assertEquals(DeployErrorKind.FLOW_RACE, c.kind());
    }

    /** Маркер ищется по всей цепочке, в том числе в дочернем статусе MultiStatus. */
    @Test
    public void markerInChildStatus_found() {
        MultiStatus top = new MultiStatus(PLUGIN, 0, WRAPPER, null);
        top.add(new Status(IStatus.ERROR, PLUGIN, "что-то лишнее"));
        top.add(new Status(IStatus.ERROR, PLUGIN, "Файл объекта не существует"));
        assertEquals(DeployErrorKind.OBJECT_FILE_MISSING, DeployErrorClassifier.classify(top, null).kind());
    }

    /** Подделка DesignerClientException: бандл класс не называет, читается рефлексией. */
    public static class FakeDesignerClientException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String type;

        public FakeDesignerClientException(String message, String type) {
            super(message);
            this.type = type;
        }

        public Optional<String> getErrorType() {
            return Optional.ofNullable(type);
        }
    }

    @Test
    public void englishText_classifiedByErrorType() {
        Classified c = DeployErrorClassifier.classify(null,
            new FakeDesignerClientException("Extension was not found in the infobase", "ExtensionNotFound"));
        assertEquals(DeployErrorKind.EXTENSION_MISSING, c.kind());
        c = DeployErrorClassifier.classify(null,
            new FakeDesignerClientException("Exclusive access is required", "InfoBaseExclusiveLockRequired"));
        assertEquals(DeployErrorKind.IB_LOCKED, c.kind());
    }

    /** ConfigurationLoadException.getIssues(): тексты замечаний участвуют в разборе. */
    public static class FakeLoadException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public FakeLoadException() {
            super("Ошибка загрузки конфигурации");
        }

        public List<FakeIssue> getIssues() {
            return List.of(new FakeIssue("Несоответствие свойства и элемента данных XDTO: Свойство: 'ValuesPicture'"));
        }
    }

    public static class FakeIssue {
        private final String message;

        FakeIssue(String message) {
            this.message = message;
        }

        public String getMessage() {
            return message;
        }
    }

    @Test
    public void loadIssues_participate() {
        Classified c = DeployErrorClassifier.classify(null, new FakeLoadException());
        assertEquals(DeployErrorKind.XDTO_FORM, c.kind());
        assertTrue(c.hint().contains("ValuesPicture"));
    }

    /** Находка A44: оставшийся /AgentMode держит файловую базу после неудачного деплоя. */
    @Test
    public void ibLockedByLeftoverAgent_hintNamesAgent() {
        Classified lock = viaChain("Ошибка блокировки информационной базы для конфигурирования");
        assertEquals(DeployErrorKind.IB_LOCKED, lock.kind());
        assertTrue(lock.hint(), lock.hint().contains("/AgentMode"));
    }

    @Test
    public void connectionFailureWithoutLock_preservesUnderlyingCause() {
        var reason = new IllegalStateException("Для проекта не найдена установка платформы");
        var wrapper = new RuntimeException("Ошибка открытия соединения", reason);
        Classified open = DeployErrorClassifier.classify(null, wrapper);
        assertEquals(DeployErrorKind.CONNECTION_FAILED, open.kind());
        assertEquals(reason.getMessage(), open.rootCause());
        assertTrue(open.hint().contains("get_agent_log"));
        assertFalse(open.hint().contains("/AgentMode"));
    }

    @Test
    public void connectionFailureWithExplicitLock_keepsLockDiagnosis() {
        var wrapper = new RuntimeException("Ошибка открытия соединения",
            new IllegalStateException("Ошибка блокировки информационной базы"));
        assertEquals(DeployErrorKind.IB_LOCKED, DeployErrorClassifier.classify(null, wrapper).kind());
    }

    @Test
    public void commandCancelled_outcomeUnknown() {
        Classified c = viaChain("Command execution cancelled");
        assertEquals(DeployErrorKind.UNKNOWN, c.kind());
        assertTrue(c.hint(), c.hint().contains("Исход неизвестен"));
        Classified byType = DeployErrorClassifier.classify(null,
            new FakeDesignerClientException("cancelled", "edt-especific-cancelled"));
        assertTrue(byType.hint().contains("Исход неизвестен"));
    }

    @Test
    public void unrecognized_neutralWithPlatformText() {
        Classified c = viaChain("Совсем новая ошибка платформы");
        assertEquals(DeployErrorKind.UNKNOWN, c.kind());
        assertEquals("Совсем новая ошибка платформы", c.rootCause());
        Classified internal = viaChain("InternalInfo: 0x1234");
        assertEquals(DeployErrorKind.UNKNOWN, internal.kind());
        assertTrue(internal.hint().contains("InternalInfo"));
    }

    @Test
    public void secretsMasked_inRootCause() {
        Classified c = viaChain("Команда 1cv8.exe DESIGNER /N admin /P topsecret завершилась с ошибкой");
        assertFalse(c.rootCause(), c.rootCause().contains("topsecret"));
    }

    @Test
    public void message_hasKindRootAndHint() {
        String m = viaChain("Файл объекта не существует").toMessage();
        assertTrue(m, m.startsWith("deploy failed (OBJECT_FILE_MISSING): Файл объекта не существует"));
        assertTrue(m, m.contains("\nПодсказка: "));
    }
}
