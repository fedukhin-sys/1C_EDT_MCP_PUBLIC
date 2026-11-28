package ru.fedukhin.edt.mcp.tests.contract;

import static org.junit.Assert.assertTrue;

import com.google.inject.ConfigurationException;
import com.google.inject.Key;
import com.google.inject.Module;
import com.google.inject.Stage;
import com.google.inject.TypeLiteral;
import com.google.inject.spi.Dependency;
import com.google.inject.spi.Element;
import com.google.inject.spi.Elements;
import com.google.inject.spi.InjectionPoint;
import com.google.inject.spi.LinkedKeyBinding;
import com.google.inject.spi.UntargettedBinding;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.eclipse.core.runtime.Plugin;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.bsl.di.ToolsBslModule;
import ru.fedukhin.edt.mcp.tools.client.di.ToolsClientModule;
import ru.fedukhin.edt.mcp.tools.debug.di.ToolsDebugModule;
import ru.fedukhin.edt.mcp.tools.edt.di.ToolsEdtModule;
import ru.fedukhin.edt.mcp.tools.eventlog.di.ToolsEventLogModule;
import ru.fedukhin.edt.mcp.tools.form.di.ToolsFormModule;
import ru.fedukhin.edt.mcp.tools.infobase.di.ToolsInfobaseModule;
import ru.fedukhin.edt.mcp.tools.md.di.ToolsMdModule;
import ru.fedukhin.edt.mcp.tools.privacy.di.ToolsPrivacyModule;
import ru.fedukhin.edt.mcp.tools.quality.di.ToolsQualityModule;
import ru.fedukhin.edt.mcp.tools.testrun.di.ToolsTestrunModule;
import ru.fedukhin.edt.mcp.tools.tests.di.ToolsTestsModule;

/**
 * Граф зависимостей каждого Guice-модуля бандлов разрешается без запуска EDT (T79/T80, раунд 1): класс, привязанный
 * в модуле, обязан иметь все свои {@code @Inject}-зависимости привязанными в этом же модуле или создаваемыми Guice
 * сам (конкретный класс с подходящим конструктором). Интерфейс без привязки в модуле даёт падение инжектора всего
 * бандла при первом обращении, в юнит-тестах с подставными зависимостями этого не видно.
 *
 * <p>Модули читаются через {@link Elements#getElements}: {@code configure} выполняется, зависимости не создаются.
 */
public class GuiceGraphTest {

    private static Map<String, Function<Plugin, Module>> modules() {
        Map<String, Function<Plugin, Module>> m = new LinkedHashMap<>();
        m.put("bsl", ToolsBslModule::new);
        m.put("client", ToolsClientModule::new);
        m.put("debug", ToolsDebugModule::new);
        m.put("edt", ToolsEdtModule::new);
        m.put("eventlog", ToolsEventLogModule::new);
        m.put("form", ToolsFormModule::new);
        m.put("infobase", ToolsInfobaseModule::new);
        m.put("md", ToolsMdModule::new);
        m.put("privacy", ToolsPrivacyModule::new);
        m.put("quality", ToolsQualityModule::new);
        m.put("testrun", ToolsTestrunModule::new);
        m.put("tests", ToolsTestsModule::new);
        return m;
    }

    @Test
    public void everyModuleGraphIsResolvable() {
        List<String> violations = new ArrayList<>();
        int bindings = 0;
        for (Map.Entry<String, Function<Plugin, Module>> e : modules().entrySet()) {
            List<Element> elements = Elements.getElements(Stage.TOOL, e.getValue().apply(ru.fedukhin.edt.mcp.core.McpCorePlugin.getPlugin()));
            Set<Key<?>> bound = new HashSet<>();
            List<Class<?>> concrete = new ArrayList<>();
            for (Element element : elements) {
                if (element instanceof com.google.inject.Binding<?> b) {
                    bound.add(b.getKey());
                    if (b instanceof UntargettedBinding<?>) {
                        concrete.add(b.getKey().getTypeLiteral().getRawType());
                    } else if (b instanceof LinkedKeyBinding<?> linked) {
                        concrete.add(linked.getLinkedKey().getTypeLiteral().getRawType());
                    }
                }
            }
            for (Class<?> type : concrete) {
                bindings++;
                if (!type.isInterface()) {
                    check(e.getKey(), type, bound, new HashSet<>(), violations, type.getName());
                }
            }
        }
        assertTrue("Сканер не нашёл привязок: разбор модулей сломан", bindings > 50);
        assertTrue("Зависимость класса из модуля не привязана и не создаётся Guice сам (инжектор бандла упадёт):\n"
            + String.join("\n", violations), violations.isEmpty());
    }

    private static void check(String module, Class<?> type, Set<Key<?>> bound, Set<Class<?>> visiting,
                              List<String> violations, String path) {
        if (!visiting.add(type)) {
            return;
        }
        List<Dependency<?>> dependencies = new ArrayList<>();
        try {
            dependencies.addAll(InjectionPoint.forConstructorOf(TypeLiteral.get(type)).getDependencies());
            for (InjectionPoint point : InjectionPoint.forInstanceMethodsAndFields(type)) {
                dependencies.addAll(point.getDependencies());
            }
        } catch (ConfigurationException ex) {
            violations.add(module + ": " + path + ": нет подходящего конструктора (" + ex.getMessage().lines().findFirst().orElse("") + ")");
            return;
        }
        for (Dependency<?> dependency : dependencies) {
            Key<?> key = dependency.getKey();
            if (bound.contains(key)) {
                continue;
            }
            Class<?> raw = key.getTypeLiteral().getRawType();
            if (raw.getName().endsWith(".Provider")) {
                Type arg = ((ParameterizedType) key.getTypeLiteral().getType()).getActualTypeArguments()[0];
                raw = TypeLiteral.get(arg).getRawType();
                if (bound.contains(Key.get(arg))) {
                    continue;
                }
            }
            if (raw.isInterface() || java.lang.reflect.Modifier.isAbstract(raw.getModifiers()) || raw.isPrimitive()
                    || raw.getName().startsWith("java.") || key.getAnnotationType() != null) {
                if (dependency.isNullable()) {
                    continue;
                }
                violations.add(module + ": " + path + " требует " + key + ", привязки в модуле нет");
            } else {
                check(module, raw, bound, visiting, violations, path + " -> " + raw.getSimpleName());
            }
        }
    }
}
