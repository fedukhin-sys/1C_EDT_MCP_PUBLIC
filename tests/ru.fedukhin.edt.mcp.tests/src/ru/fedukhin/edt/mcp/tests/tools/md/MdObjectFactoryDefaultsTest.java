package ru.fedukhin.edt.mcp.tests.tools.md;

import static org.junit.Assert.*;

import com._1c.g5.v8.dt.metadata.mdclass.ExchangePlan;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import java.lang.reflect.Method;
import org.eclipse.emf.ecore.EClass;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.md.internal.MdObjectFactory;

/**
 * Запасная фабрика: live-smoke 1.20.0 показал, что
 * ExchangePlan без {@code thisNode} даёт error MdValidationChecker «Должна быть задана
 * сущность 'thisNode'» — фабрика обязана проставлять uuid узла «ЭтотУзел» сама.
 */
public class MdObjectFactoryDefaultsTest {

    @Test
    public void exchangePlan_getsThisNodeUuid() throws Exception {
        Method factory = MdObjectFactory.class.getDeclaredMethod("createFallback", EClass.class);
        factory.setAccessible(true);
        ExchangePlan ep = (ExchangePlan) factory.invoke(null, MdClassPackage.Literals.EXCHANGE_PLAN);
        assertNotNull("thisNode обязан быть проставлен", ep.getThisNode());
    }
}
