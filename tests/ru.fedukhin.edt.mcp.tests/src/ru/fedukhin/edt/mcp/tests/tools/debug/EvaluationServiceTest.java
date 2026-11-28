package ru.fedukhin.edt.mcp.tests.tools.debug;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.Test;
import com._1c.g5.v8.dt.debug.core.model.IBslStackFrame;
import com._1c.g5.v8.dt.debug.core.model.IRuntimeDebugClientTarget;
import com._1c.g5.v8.dt.debug.core.model.evaluation.IEvaluationEngine;
import com._1c.g5.v8.dt.debug.core.model.evaluation.IEvaluationListener;
import com._1c.g5.v8.dt.debug.core.model.evaluation.IEvaluationRequest;
import com._1c.g5.v8.dt.debug.core.model.evaluation.IEvaluationResult;
import ru.fedukhin.edt.mcp.tools.debug.internal.EvalOutcome;
import ru.fedukhin.edt.mcp.tools.debug.internal.EvaluationService;

public class EvaluationServiceTest {

    private final EvaluationService service = new EvaluationService();

    /** A fake engine that fires the request's listener inline (the fast path). */
    private static void fireInline(IEvaluationEngine engine, IEvaluationResult result)
            throws Exception {
        doAnswer(inv -> {
            IEvaluationRequest req = inv.getArgument(0);
            try {
                req.getEvaluationListener().evaluationComplete(result);
            } catch (org.eclipse.debug.core.DebugException e) {
                throw new RuntimeException(e);
            }
            return null;
        }).when(engine).evaluateExpression(any(IEvaluationRequest.class));
    }

    @Test
    public void evaluate_successResult_returnsOkWithValueAndType() throws Exception {
        IEvaluationEngine engine = mock(IEvaluationEngine.class);
        IRuntimeDebugClientTarget target = mock(IRuntimeDebugClientTarget.class);
        when(target.getEvaluationEngine()).thenReturn(engine);
        IBslStackFrame frame = mock(IBslStackFrame.class);

        IEvaluationResult ok = mock(IEvaluationResult.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        when(ok.getResult().getErrorOccurred()).thenReturn(Boolean.FALSE);
        when(ok.getResult().getResultValueInfo().getTypeName()).thenReturn("Число");
        fireInline(engine, ok);

        EvalOutcome out = service.evaluate(target, frame, "1 + 1", 5);

        assertTrue(out.ok());
        assertEquals("Число", out.type());
        org.junit.Assert.assertNotNull(out.value());
    }

    @Test
    public void evaluate_errorResult_returnsNotOkWithError() throws Exception {
        IEvaluationEngine engine = mock(IEvaluationEngine.class);
        IRuntimeDebugClientTarget target = mock(IRuntimeDebugClientTarget.class);
        when(target.getEvaluationEngine()).thenReturn(engine);
        IBslStackFrame frame = mock(IBslStackFrame.class);

        IEvaluationResult err = mock(IEvaluationResult.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        when(err.getResult().getErrorOccurred()).thenReturn(Boolean.TRUE);
        when(err.getResult().getExceptionStr()).thenReturn("bad expr".getBytes());
        fireInline(engine, err);

        EvalOutcome out = service.evaluate(target, frame, "не выражение", 5);

        assertFalse(out.ok());
        // also confirms the UTF-8 decode of getExceptionStr() actually ran
        assertTrue(out.error().contains("bad expr"));
    }

    // ---------------- T98 (A39) ----------------

    private static IEvaluationResult okWithPresentation(String presentation) {
        IEvaluationResult ok = mock(IEvaluationResult.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        when(ok.getResult().getErrorOccurred()).thenReturn(Boolean.FALSE);
        when(ok.getResult().getResultValueInfo().getTypeName()).thenReturn("Строка");
        when(ok.getResult().getResultValueInfo().getPres())
            .thenReturn(presentation.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return ok;
    }

    private static IRuntimeDebugClientTarget targetWith(IEvaluationEngine engine) {
        IRuntimeDebugClientTarget target = mock(IRuntimeDebugClientTarget.class);
        when(target.getEvaluationEngine()).thenReturn(engine);
        return target;
    }

    @Test
    public void disabledFrame_butEvaluationSucceeds_returnsSuccess() throws Exception {
        // isEnabled()=false не отменяет вычисление: смысл признака зондом не подтверждён.
        IEvaluationEngine engine = mock(IEvaluationEngine.class);
        fireInline(engine, okWithPresentation("42"));
        IBslStackFrame disabled = mock(IBslStackFrame.class);   // isEnabled() == false

        EvalOutcome out = service.evaluate(targetWith(engine), disabled, "6*7", 5);

        assertTrue(out.error(), out.ok());
        assertEquals("42", out.value());
    }

    @Test
    public void disabledFrame_timeout_keepsTimeoutTextAndAddsNote() throws Exception {
        IEvaluationEngine engine = mock(IEvaluationEngine.class);   // молчит
        EvalOutcome out = service.evaluate(targetWith(engine), mock(IBslStackFrame.class), "1", 1);

        assertFalse(out.ok());
        assertTrue(out.error(), out.error().contains("evaluation timed out after 1s"));
        assertTrue(out.error(), out.error().contains("frame reports isEnabled()=false"));
    }

    @Test
    public void enabledFrame_timeout_hasNoNote() throws Exception {
        IBslStackFrame frame = mock(IBslStackFrame.class);
        when(frame.isEnabled()).thenReturn(true);
        EvalOutcome out = service.evaluate(targetWith(mock(IEvaluationEngine.class)), frame, "1", 1);

        assertFalse(out.error().contains("isEnabled"));
    }

    @Test
    public void disabledFrame_engineException_addsNote() throws Exception {
        IEvaluationEngine engine = mock(IEvaluationEngine.class);
        doAnswer(inv -> {
            throw new org.eclipse.debug.core.DebugException(new org.eclipse.core.runtime.Status(
                org.eclipse.core.runtime.IStatus.ERROR, "t", "boom"));
        }).when(engine).evaluateExpression(any(IEvaluationRequest.class));

        EvalOutcome out = service.evaluate(targetWith(engine), mock(IBslStackFrame.class), "1", 5);

        assertTrue(out.error(), out.error().contains("boom"));
        assertTrue(out.error(), out.error().contains("frame reports isEnabled()=false"));
    }

    @Test
    public void isEnabledMissingOnBranch_noCrash() throws Exception {
        IBslStackFrame frame = mock(IBslStackFrame.class);
        when(frame.isEnabled()).thenThrow(new NoSuchMethodError("isEnabled"));
        EvalOutcome out = service.evaluate(targetWith(mock(IEvaluationEngine.class)), frame, "1", 1);

        assertTrue(out.error(), out.error().contains("timed out"));
    }

    @Test
    public void truncatedByUtf8Bytes_flagged() throws Exception {
        IEvaluationEngine engine = mock(IEvaluationEngine.class);
        fireInline(engine, okWithPresentation("я".repeat(10)));   // 10 символов, 20 байт

        EvalOutcome out = new EvaluationService(() -> 20).evaluate(targetWith(engine), mock(IBslStackFrame.class), "С", 5);

        assertTrue(out.truncated());
    }

    @Test
    public void truncatedValue_flagged() throws Exception {
        IEvaluationEngine engine = mock(IEvaluationEngine.class);
        fireInline(engine, okWithPresentation("x".repeat(20)));

        EvalOutcome out = new EvaluationService(() -> 20).evaluate(targetWith(engine), mock(IBslStackFrame.class), "Строка", 5);

        assertTrue(out.ok());
        assertTrue("значение дошло до предела: помечено", out.truncated());
    }

    @Test
    public void shortValue_notFlagged() throws Exception {
        IEvaluationEngine engine = mock(IEvaluationEngine.class);
        fireInline(engine, okWithPresentation("короткое"));

        EvalOutcome out = new EvaluationService(() -> 20).evaluate(targetWith(engine), mock(IBslStackFrame.class), "Строка", 5);

        assertTrue(out.ok());
        assertFalse(out.truncated());
    }

    @Test
    public void requestCarriesConfiguredLimit_defaultIs10240() throws Exception {
        java.util.List<Integer> limits = new java.util.ArrayList<>();
        IEvaluationEngine engine = mock(IEvaluationEngine.class);
        doAnswer(inv -> {
            IEvaluationRequest req = inv.getArgument(0);
            limits.add(req.getMaxTextSize());
            req.getEvaluationListener().evaluationComplete(okWithPresentation("a"));
            return null;
        }).when(engine).evaluateExpression(any(IEvaluationRequest.class));

        service.evaluate(targetWith(engine), mock(IBslStackFrame.class), "1", 5);
        new EvaluationService(() -> 777).evaluate(targetWith(engine), mock(IBslStackFrame.class), "1", 5);

        assertEquals(java.util.List.of(10240, 777), limits);
    }

    @Test
    public void evaluate_listenerNeverFires_returnsTimeoutError() throws Exception {
        IEvaluationEngine engine = mock(IEvaluationEngine.class); // evaluateExpression is a no-op
        IRuntimeDebugClientTarget target = mock(IRuntimeDebugClientTarget.class);
        when(target.getEvaluationEngine()).thenReturn(engine);
        IBslStackFrame frame = mock(IBslStackFrame.class);

        EvalOutcome out = service.evaluate(target, frame, "1", 1); // 1s timeout, no callback

        assertFalse(out.ok());
        assertTrue(out.error().toLowerCase().contains("timed out"));
    }

    @Test
    public void evaluate_listenerFiresFromAnotherThread_returnsResult() throws Exception {
        // The slow path: evaluateExpression returns immediately and the listener fires LATER
        // from a background thread (the notifyEvaluated case). This is exactly the path the
        // arm-latch-before-call discipline exists to make safe — the latch is armed before
        // the engine call, so a late count-down is still observed by await().
        IEvaluationEngine engine = mock(IEvaluationEngine.class);
        IRuntimeDebugClientTarget target = mock(IRuntimeDebugClientTarget.class);
        when(target.getEvaluationEngine()).thenReturn(engine);
        IBslStackFrame frame = mock(IBslStackFrame.class);

        IEvaluationResult ok = mock(IEvaluationResult.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        when(ok.getResult().getErrorOccurred()).thenReturn(Boolean.FALSE);
        when(ok.getResult().getResultValueInfo().getTypeName()).thenReturn("Число");
        doAnswer(inv -> {
            IEvaluationRequest req = inv.getArgument(0);
            IEvaluationListener l = req.getEvaluationListener();
            Thread t = new Thread(() -> {
                try {
                    Thread.sleep(100);
                    l.evaluationComplete(ok);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            t.setDaemon(true);
            t.start();
            return null;
        }).when(engine).evaluateExpression(any(IEvaluationRequest.class));

        EvalOutcome out = service.evaluate(target, frame, "1 + 1", 5);

        assertTrue(out.ok());
        assertEquals("Число", out.type());
    }
}
