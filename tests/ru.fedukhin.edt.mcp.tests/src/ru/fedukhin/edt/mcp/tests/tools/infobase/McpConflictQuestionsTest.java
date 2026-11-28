package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import com._1c.g5.designer.ssh.client.IQuestionContext;
import com._1c.g5.designer.ssh.client.IQuestionHandler;
import com._1c.g5.designer.ssh.client.QuestionAnswer;
import com.google.inject.Injector;
import org.eclipse.core.runtime.Platform;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchonizationQuestionHandler.IInfobaseSynchonizationQuestionContext;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchonizationQuestionHandler.InfobaseSynchonizationQuestionAnswer;
import com._1c.g5.v8.dt.platform.services.core.infobases.sync.IInfobaseSynchonizationQuestionHandler;
import com._1c.g5.wiring.AbstractServiceAwareModule;
import com.google.inject.Guice;
import java.util.Hashtable;
import java.util.List;
import java.util.Optional;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Test;
import org.osgi.framework.Constants;
import ru.fedukhin.edt.mcp.core.McpCorePlugin;
import ru.fedukhin.edt.mcp.core.jobs.JobContext;
import ru.fedukhin.edt.mcp.tools.infobase.internal.McpConflictQuestions;
import ru.fedukhin.edt.mcp.tools.infobase.internal.McpConflictQuestions.Policy;

public class McpConflictQuestionsTest {
    /** У менеджера EDT прокси Peaberry уже существует к моменту начала деплоя. */
    @Test public void usedEdtServiceProxyKeepsOriginalHandlerWhenHigherRankAppears() throws Exception {
        var plugin = McpCorePlugin.getPlugin();
        var services = plugin.getBundle().getBundleContext();
        var type = IInfobaseSynchonizationQuestionHandler.class;
        var userAnswer = new InfobaseSynchonizationQuestionAnswer("ui", "Выбор пользователя", false);
        var cancel = new InfobaseSynchonizationQuestionAnswer("0", "Отмена", false);
        var question = mock(IInfobaseSynchonizationQuestionContext.class);
        when(question.getMessage()).thenReturn("Не удалось установить монопольный доступ");
        when(question.getAnswers()).thenReturn(List.of(cancel));
        var props = new Hashtable<String, Object>();
        props.put(Constants.SERVICE_RANKING, Integer.MAX_VALUE - 1);
        var existing = services.registerService(type, q -> Optional.of(userAnswer), props);
        try {
            var injector = Guice.createInjector(new AbstractServiceAwareModule(plugin) {
                @Override protected void doConfigure() { bind(type).toService(); }
            });
            var proxy = injector.getInstance(type);
            assertSame(userAnswer, proxy.handleQuestion(question).orElseThrow());
            // Зонд поведения EDT: поздняя регистрация видна в OSGi, но уже использованный
            // прокси toService() остаётся привязан к первому обработчику.
            var higherProps = new Hashtable<String, Object>();
            higherProps.put(Constants.SERVICE_RANKING, Integer.MAX_VALUE);
            var replacement = services.registerService(type, q -> Optional.of(cancel), higherProps);
            try {
                assertSame(replacement.getReference(), services.getServiceReference(type));
                assertSame(userAnswer, proxy.handleQuestion(question).orElseThrow());
            } finally {
                replacement.unregister();
            }
            assertSame(userAnswer, proxy.handleQuestion(question).orElseThrow());
            assertSame(existing.getReference(), services.getServiceReference(type));
        } finally {
            existing.unregister();
        }
    }

    @Test public void warmedNativeDispatcherRoutesOnlyTheDeployingThread() throws Exception {
        var bundle = Platform.getBundle("com._1c.g5.v8.dt.platform.services.core");
        var type = bundle.loadClass("com._1c.g5.v8.dt.internal.platform.services.core.PlatformServicesCore");
        var getter = type.getDeclaredMethod("getInjector");
        getter.setAccessible(true);
        var injector = (Injector) getter.invoke(type.getMethod("getDefault").invoke(null));
        var dispatcher = injector.getInstance(IQuestionHandler.class);
        var existing = McpCorePlugin.getPlugin().getBundle().getBundleContext().registerService(
            IInfobaseSynchonizationQuestionHandler.class, q -> Optional.of(
                new InfobaseSynchonizationQuestionAnswer("ui", "Штатный ответ", false)),
            new Hashtable<>(java.util.Map.of(Constants.SERVICE_RANKING, Integer.MAX_VALUE)));
        try {
            var question = mock(IQuestionContext.class);
            when(question.getMessage()).thenReturn("Ошибка исключительной блокировки информационной базы.\nАктивны сеансы:");
            when(question.getAnswers()).thenReturn(List.of(new QuestionAnswer("0", "Отмена", false)));
            var job = mock(JobContext.class);
            when(job.monitor()).thenReturn(new NullProgressMonitor());
            assertEquals("ui", dispatcher.handleQuestion(question).orElseThrow().getAnswer());
            try (var scope = McpConflictQuestions.enter(job, Policy.FAIL)) {
                assertEquals("0", dispatcher.handleQuestion(question).orElseThrow().getAnswer());
                assertEquals("ui", java.util.concurrent.CompletableFuture.supplyAsync(
                    () -> dispatcher.handleQuestion(question).orElseThrow().getAnswer()).get());
                try (var nested = McpConflictQuestions.enter(job, Policy.ASK)) {
                    assertEquals("ui", dispatcher.handleQuestion(question).orElseThrow().getAnswer());
                }
                assertEquals("0", dispatcher.handleQuestion(question).orElseThrow().getAnswer());
            }
            assertEquals("ui", dispatcher.handleQuestion(question).orElseThrow().getAnswer());
        } finally {
            existing.unregister();
        }
    }

    @Test public void policiesAreBoundToTheCurrentDeploymentThread() throws Exception {
        var cancel = new InfobaseSynchonizationQuestionAnswer("0", "Отмена", false);
        var retry = new InfobaseSynchonizationQuestionAnswer("1", "Повторить", true);
        var question = mock(IInfobaseSynchonizationQuestionContext.class);
        when(question.getMessage()).thenReturn("Невозможно установить монопольный доступ к информационной базе");
        when(question.getAnswers()).thenReturn(List.of(cancel, retry));
        var job = mock(JobContext.class);
        when(job.monitor()).thenReturn(new NullProgressMonitor());
        var handler = new McpConflictQuestions(q -> Optional.empty());
        assertTrue(handler.handleQuestion(question).isEmpty());
        try (var scope = McpConflictQuestions.operation(job, Policy.RETRY)) {
            assertTrue(java.util.concurrent.CompletableFuture.supplyAsync(() -> handler.handleQuestion(question)).get().isEmpty());
            assertSame(retry, handler.handleQuestion(question).orElseThrow());
            assertSame(retry, handler.handleQuestion(question).orElseThrow());
            assertSame(cancel, handler.handleQuestion(question).orElseThrow());
        }
        assertTrue(handler.handleQuestion(question).isEmpty());
        for (var policy : List.of(Policy.DYNAMIC, Policy.FAIL)) {
            try (var scope = McpConflictQuestions.operation(job, policy)) {
                assertSame(cancel, handler.handleQuestion(question).orElseThrow());
            }
        }
        try (var scope = McpConflictQuestions.operation(job, Policy.ASK)) {
            assertTrue(handler.handleQuestion(question).isEmpty());
        }
        var dynamic = new InfobaseSynchonizationQuestionAnswer("2", "Обновить динамически", false);
        when(question.getAnswers()).thenReturn(List.of(cancel, dynamic, retry));
        try (var scope = McpConflictQuestions.operation(job, Policy.DYNAMIC)) {
            assertSame(dynamic, handler.handleQuestion(question).orElseThrow());
            assertSame(cancel, handler.handleQuestion(question).orElseThrow());
        }
        when(question.getMessage()).thenReturn("Обновить приложение?");
        try (var scope = McpConflictQuestions.operation(job, Policy.FAIL)) {
            assertTrue(handler.handleQuestion(question).isEmpty());
        }
    }
}
