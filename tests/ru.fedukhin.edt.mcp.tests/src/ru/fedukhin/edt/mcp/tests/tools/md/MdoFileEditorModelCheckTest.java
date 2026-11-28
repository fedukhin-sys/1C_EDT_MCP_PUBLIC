package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com._1c.g5.v8.bm.integration.IBmSingleNamespaceTask;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogAttribute;
import java.util.List;
import org.eclipse.core.resources.IProject;
import org.junit.Test;
import org.mockito.Mockito;
import ru.fedukhin.edt.mcp.core.api.ToolWarnings;
import ru.fedukhin.edt.mcp.tools.md.internal.MdoFileEditor;

/** D3: запись на диске есть, а модель её не приняла: ответ говорит об этом, а не молчит. */
public class MdoFileEditorModelCheckTest {

    /** Объект модели в той форме, которую читает проверка. */
    public static final class Owner {
        private final List<CatalogAttribute> attributes;

        Owner(List<CatalogAttribute> attributes) {
            this.attributes = attributes;
        }

        public List<CatalogAttribute> getAttributes() {
            return attributes;
        }
    }

    private static CatalogAttribute attribute(String name) {
        CatalogAttribute attribute = mock(CatalogAttribute.class);
        when(attribute.getName()).thenReturn(name);
        return attribute;
    }

    @Test
    public void hasMember_readsCollection() {
        Owner owner = new Owner(List.of(attribute("Артикул")));
        assertEquals(Boolean.TRUE, MdoFileEditor.hasMember(owner, "getAttributes", "Артикул"));
        assertEquals(Boolean.FALSE, MdoFileEditor.hasMember(owner, "getAttributes", "Новый"));
        assertNull("коллекции нет", MdoFileEditor.hasMember(owner, "getDimensions", "Новый"));
        assertNull("объекта нет", MdoFileEditor.hasMember(null, "getAttributes", "Новый"));
    }

    private static List<String> warningsWhenModelAnswers(Boolean present) {
        IBmModelManager models = mock(IBmModelManager.class);
        when(models.executeReadOnlyTask(any(IProject.class), any(IBmSingleNamespaceTask.class))).thenReturn(present);
        ToolWarnings.begin();
        new MdoFileEditor(models, null).warnIfNotInModel(mock(IProject.class), "Catalog.Товары", "getAttributes", "Новый");
        return ToolWarnings.end();
    }

    @Test
    public void inModel_silent() {
        assertEquals(List.of(), warningsWhenModelAnswers(Boolean.TRUE));
    }

    @Test
    public void unknown_silent() {
        assertEquals(List.of(), warningsWhenModelAnswers(null));
    }

    @Test
    public void notInModel_warns() {
        List<String> warnings = warningsWhenModelAnswers(Boolean.FALSE);
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0), warnings.get(0).contains("Новый") && warnings.get(0).contains("does not have it"));
    }

    /** Сбой чтения модели: сказать нечего, запись уже прошла. */
    @Test
    public void readFailure_silent() {
        IBmModelManager models = mock(IBmModelManager.class);
        Mockito.doThrow(new IllegalStateException("namespace")).when(models)
            .executeReadOnlyTask(any(IProject.class), any(IBmSingleNamespaceTask.class));
        ToolWarnings.begin();
        new MdoFileEditor(models, null).warnIfNotInModel(mock(IProject.class), "Catalog.Товары", "getAttributes", "Новый");
        assertEquals(List.of(), ToolWarnings.end());
    }
}
