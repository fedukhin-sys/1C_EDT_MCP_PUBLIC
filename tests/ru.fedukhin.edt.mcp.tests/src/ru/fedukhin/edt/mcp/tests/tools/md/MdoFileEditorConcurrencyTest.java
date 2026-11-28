package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.xml.parsers.DocumentBuilderFactory;
import org.eclipse.core.resources.IFile;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import ru.fedukhin.edt.mcp.tools.form.internal.FormFileEditor;
import ru.fedukhin.edt.mcp.tools.md.internal.DcsFileEditor;
import ru.fedukhin.edt.mcp.tools.md.internal.MdoFileEditor;

/**
 * Находка A13: 10 параллельных {@code add_attribute} отвечали успехом, а на диске оставалось 2–4
 * реквизита. Параллельные потоки, настоящая запись во временный файл, все правки обязаны остаться.
 */
public class MdoFileEditorConcurrencyTest {

    private static final int THREADS = 10;

    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    @Test(timeout = 120_000)
    public void tenParallelAdds_allPresent() throws Exception {
        Path file = write("Catalog.mdo", "<mdclass:Catalog xmlns:mdclass=\"urn:m\"><name>X</name></mdclass:Catalog>");
        IFile iFile = RealFileIFile.of(file, "/P/src/Catalogs/X/X.mdo");
        MdoFileEditor editor = new MdoFileEditor();

        runParallel(i -> editor.addMdObjectAttribute(iFile,
            new MdoFileEditor.MdAttributeSpec("Реквизит" + i, "String(10)")));

        assertAllNamed(file, "attributes", "name", "Реквизит");
    }

    @Test(timeout = 120_000)
    public void tenParallelFormAttributes_allPresent() throws Exception {
        Path file = write("Form.form", "<form:Form xmlns:form=\"urn:f\"></form:Form>");
        IFile iFile = RealFileIFile.of(file, "/P/src/Catalogs/X/Forms/Y/Form.form");
        FormFileEditor editor = new FormFileEditor();

        runParallel(i -> editor.addAttribute(iFile,
            new FormFileEditor.AttributeSpec("Реквизит" + i, "String", null, false)));

        assertAllNamed(file, "attributes", "name", "Реквизит");
    }

    @Test(timeout = 120_000)
    public void tenParallelDcsParameters_allPresent() throws Exception {
        Path file = write("Template.dcs", "<DataCompositionSchema xmlns=\"http://v8.1c.ru/8.1/data-composition-system/schema\" "
            + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:v8=\"http://v8.1c.ru/8.1/data/core\">"
            + "</DataCompositionSchema>");
        IFile iFile = RealFileIFile.of(file, "/P/src/Reports/X/Templates/T/Template.dcs");
        DcsFileEditor editor = new DcsFileEditor();

        runParallel(i -> editor.addParameter(iFile, "Параметр" + i, "xs:string", "Параметр"));

        assertAllNamed(file, "parameter", "name", "Параметр");
    }

    @FunctionalInterface
    private interface Edit {
        void apply(int index) throws Exception;
    }

    private Path write(String name, String xml) throws Exception {
        Path file = tmp.newFile(name).toPath();
        Files.write(file, xml.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    /** Все потоки стартуют разом; любой отказ или исключение роняет тест, как и потерянная правка. */
    private static void runParallel(Edit edit) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Void>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                int index = i;
                Callable<Void> task = () -> {
                    start.await();
                    edit.apply(index);
                    return null;
                };
                futures.add(pool.submit(task));
            }
            start.countDown();
            for (Future<Void> f : futures) {
                f.get(100, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static void assertAllNamed(Path file, String tag, String nameTag, String prefix) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        Document doc = dbf.newDocumentBuilder().parse(file.toFile());
        List<String> names = new ArrayList<>();
        NodeList all = doc.getDocumentElement().getChildNodes();
        for (int i = 0; i < all.getLength(); i++) {
            if (all.item(i) instanceof Element e && tag.equals(e.getTagName())) {
                NodeList n = e.getElementsByTagName(nameTag);
                names.add(n.getLength() > 0 ? n.item(0).getTextContent() : "");
            }
        }
        for (int i = 0; i < THREADS; i++) {
            assertTrue("правка " + prefix + i + " потеряна, на диске: " + names, names.contains(prefix + i));
        }
        assertEquals("лишних записей нет: " + names, THREADS, names.size());
    }
}
