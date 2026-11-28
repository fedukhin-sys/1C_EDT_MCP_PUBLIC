package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.md.AddDcsFieldTool;
import ru.fedukhin.edt.mcp.tools.md.AddDcsParameterTool;
import ru.fedukhin.edt.mcp.tools.md.internal.DcsFileEditor;

/**
 * T62 (dcs.7): макет схемы в вызове не запоминается, умолчание {@code ОсновнаяСхема} у каждого
 * инструмента своё. Отказ «схема не найдена» должен назвать переданный {@code templateName} и
 * подсказать параметр, а не оставлять голое «Template.dcs not found».
 */
public class AddDcsFieldToolTest {

    private static IWorkspaceRoot rootWithoutDcs() {
        IFile missing = mock(IFile.class);
        when(missing.exists()).thenReturn(false);
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        when(project.getFile(anyString())).thenReturn(missing);
        IWorkspaceRoot root = mock(IWorkspaceRoot.class);
        when(root.getProject("Проект")).thenReturn(project);
        return root;
    }

    @Test public void externalReportResolvesRequestedTemplate() {
        var tool = new AddDcsFieldTool(AddDcsFieldToolTest::rootWithoutDcs, new DcsFileEditor());
        var error = org.junit.Assert.assertThrows(ToolException.class, () -> tool.call(Map.of(
            "project", "Проект", "reportFqn", "ExternalReport.Отчёт", "dataSetName", "Набор",
            "fieldName", "Поле", "templateName", "Макет")));
        assertTrue(error.getMessage(), error.getMessage().contains("src/ExternalReports/Отчёт/Templates/Макет/Template.dcs"));
    }

    @Test
    public void templateNotFound_namesTemplate() throws Exception {
        AddDcsFieldTool tool = new AddDcsFieldTool(AddDcsFieldToolTest::rootWithoutDcs, new DcsFileEditor());
        try {
            tool.call(Map.of("project", "Проект", "reportFqn", "Report.Отчёт",
                    "dataSetName", "Набор", "fieldName", "Поле", "templateName", "МойМакет"));
            fail("ожидался отказ: схемы нет");
        } catch (ToolException e) {
            String m = e.getMessage();
            assertTrue(m, m.contains("Template.dcs not found at"));
            assertTrue("назван переданный макет: " + m, m.contains("МойМакет"));
            assertTrue("подсказан параметр: " + m, m.contains("templateName"));
        }
    }

    @Test
    public void templateNotFound_defaultTemplateIsNamedToo() throws Exception {
        AddDcsParameterTool tool =
                new AddDcsParameterTool(AddDcsFieldToolTest::rootWithoutDcs, new DcsFileEditor());
        try {
            tool.call(Map.of("project", "Проект", "reportFqn", "Report.Отчёт", "parameterName", "П"));
            fail("ожидался отказ: схемы нет");
        } catch (ToolException e) {
            String m = e.getMessage();
            assertTrue(m, m.contains("ОсновнаяСхема"));
            assertTrue(m, m.contains("templateName"));
        }
    }
}
