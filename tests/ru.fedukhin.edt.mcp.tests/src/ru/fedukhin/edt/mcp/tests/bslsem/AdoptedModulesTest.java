package ru.fedukhin.edt.mcp.tests.bslsem;

import static org.junit.Assert.*;
import java.io.StringReader;
import org.eclipse.core.runtime.Path;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.AdoptedModules;
import ru.fedukhin.edt.mcp.tools.md.internal.XmlFiles;

public class AdoptedModulesTest {
    @Test public void extensionCopyResolvedByUuidAfterRename() throws Exception {
        var base = XmlFiles.read(new StringReader("<object><forms uuid='A'><name>Форма</name></forms></object>")).getDocumentElement();
        var ext = XmlFiles.read(new StringReader("<object><forms extendedConfigurationObject='A'>"
            + "<name>Новая</name><objectBelonging>Adopted</objectBelonging></forms></object>")).getDocumentElement();
        var path = new Path("Forms/Форма/Module.bsl");
        assertEquals("Forms/Новая/Module.bsl",AdoptedModules.copiedPath(base,ext,path).toPortableString());
        ((org.w3c.dom.Element)ext.getFirstChild()).setAttribute("extendedConfigurationObject","B");
        assertNull(AdoptedModules.copiedPath(base,ext,path));
    }

    @Test public void onlyInterceptorAnnotationsBindToMethod() {
        assertEquals("Метод",AdoptedModules.interceptedName("&После(\"Метод\")"));
        assertEquals("Method",AdoptedModules.interceptedName("&Around ( \"Method\" )"));
        assertNull(AdoptedModules.interceptedName("// &После(\"Метод\")"));
        assertNull(AdoptedModules.interceptedName("&НаКлиенте"));
    }
}
