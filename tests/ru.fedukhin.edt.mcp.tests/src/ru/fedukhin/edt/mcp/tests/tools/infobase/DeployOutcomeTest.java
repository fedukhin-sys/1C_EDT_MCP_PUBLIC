package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployOutcome;
import ru.fedukhin.edt.mcp.tools.infobase.internal.DeployOutcome.Applied;

public class DeployOutcomeTest {

    @Test
    public void cleanBeforeAndAfter_noChanges() {
        DeployOutcome o = DeployOutcome.of(false, false, true, false);
        assertEquals(Applied.FALSE, o.applied());
        assertEquals("noChanges", o.reason());
    }

    /** D1: «чисто» без прочитанного снимка не доказывает, что заливать было нечего. */
    @Test
    public void cleanWithoutSnapshot_unverified_notNoChanges() {
        DeployOutcome o = DeployOutcome.of(false, false, true);
        assertEquals(Applied.UNKNOWN, o.applied());
        assertEquals("unverified", o.reason());
    }

    /** D1: снимок изменился: залито, что бы ни отвечал isProjectDirty (менеджер закрыт, отметка времени старая). */
    @Test
    public void recordedChanged_appliedWhateverDirtySays() {
        assertEquals(Applied.TRUE, DeployOutcome.of(false, false, true, true).applied());
        assertEquals(Applied.TRUE, DeployOutcome.of(true, true, true, true).applied());
        assertEquals(Applied.TRUE, DeployOutcome.of((Boolean) null, null, true, true).applied());
        assertEquals("notApplied", DeployOutcome.of(true, true, false, true).reason());
    }

    /** Снимок тот же и всё ещё грязно: не залито. Стало чисто без записи снимка: неизвестно. */
    @Test
    public void recordedSame() {
        assertEquals("notApplied", DeployOutcome.of(true, true, true, false).reason());
        assertEquals(Applied.UNKNOWN, DeployOutcome.of(true, false, true, false).applied());
        assertEquals(Applied.UNKNOWN, DeployOutcome.of(false, true, true, false).applied());
    }

    @Test
    public void dirtyThenClean_applied() {
        DeployOutcome o = DeployOutcome.of(Boolean.TRUE, Boolean.FALSE, true);
        assertEquals(Applied.TRUE, o.applied());
        assertNull(o.reason());
    }

    @Test
    public void dirtyThenDirty_notApplied() {
        DeployOutcome o = DeployOutcome.of(Boolean.TRUE, Boolean.TRUE, true);
        assertEquals(Applied.FALSE, o.applied());
        assertEquals("notApplied", o.reason());
    }

    @Test
    public void platformCancelled_notApplied_whateverDirtySays() {
        assertEquals("notApplied", DeployOutcome.of(Boolean.TRUE, Boolean.FALSE, false).reason());
        assertEquals(Applied.FALSE, DeployOutcome.of((Boolean) null, null, false).applied());
    }

    /** Неполные данные не дают ложного true: сам по себе EQUAL ничего не подтверждает. */
    @Test
    public void incompleteData_unknown() {
        assertEquals(Applied.UNKNOWN, DeployOutcome.of((Boolean) null, Boolean.FALSE, true).applied());
        assertEquals(Applied.UNKNOWN, DeployOutcome.of(Boolean.TRUE, (Boolean) null, true).applied());
        assertEquals(Applied.UNKNOWN, DeployOutcome.of((Boolean) null, null, true).applied());
        assertNull(DeployOutcome.of((Boolean) null, null, true).reason());
    }

    /** Было чисто, стало грязно: правка пришла во время деплоя, о ней ничего не известно. */
    @Test
    public void cleanThenDirty_unknown() {
        assertEquals(Applied.UNKNOWN, DeployOutcome.of(Boolean.FALSE, Boolean.TRUE, true).applied());
    }

    @Test
    public void wireValues() {
        assertEquals(Boolean.TRUE, Applied.TRUE.wire());
        assertEquals(Boolean.FALSE, Applied.FALSE.wire());
        assertEquals("unknown", Applied.UNKNOWN.wire());
    }
}
