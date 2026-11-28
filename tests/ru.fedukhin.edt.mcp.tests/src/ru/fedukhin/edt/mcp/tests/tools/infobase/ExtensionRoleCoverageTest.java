package ru.fedukhin.edt.mcp.tests.tools.infobase;

import static org.junit.Assert.*;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.rights.model.RightValue;
import com._1c.g5.v8.dt.rights.model.RightsFactory;
import java.util.Map;
import org.eclipse.emf.ecore.EObject;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.infobase.internal.ExtensionRoleCoverage;

public class ExtensionRoleCoverageTest {
    @Test public void onlyOwnObjectsWithRightsAndNoGrantAreListed() {
        var factory = MdClassFactory.eINSTANCE;
        var own = factory.createSubsystem();
        var borrowed = factory.createCatalog();
        borrowed.setObjectBelonging(ObjectBelonging.ADOPTED);
        var role = factory.createRole();
        var rights = RightsFactory.eINSTANCE;
        var description = rights.createRoleDescription();
        role.setRights(description);
        Map<String, EObject> refs = Map.of("Subsystem.New", own, "Catalog.Old", borrowed,
                "Role.Reader", role, "CommonPicture.Icon", factory.createCommonPicture());
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
        var missing = ExtensionRoleCoverage.warnings(refs.keySet(), refs::get, obj -> obj == own || obj == borrowed ? java.util.Set.of("View") : java.util.Set.of(), deadline);
        assertEquals(1, missing.size());
        assertTrue(missing.get(0).contains("Subsystem.New"));
        assertFalse(missing.get(0).contains("Catalog.Old"));
        assertFalse(missing.get(0).contains("CommonPicture.Icon"));
        var object = rights.createObjectRights();
        object.setObject(own);
        description.getRights().add(object);
        var view = rights.createObjectRight();
        object.getRights().add(view);
        view.setValue(RightValue.UNSET);
        assertFalse(ExtensionRoleCoverage.warnings(refs.keySet(), refs::get, obj -> obj == own ? java.util.Set.of("View") : java.util.Set.of(), deadline).isEmpty());
        view.setValue(RightValue.SET);
        assertTrue(ExtensionRoleCoverage.warnings(refs.keySet(), refs::get, obj -> obj == own ? java.util.Set.of("View") : java.util.Set.of(), deadline).isEmpty());
        description.getRights().clear();
        description.setSetForNewObjects(true);
        assertTrue(ExtensionRoleCoverage.warnings(refs.keySet(), refs::get, obj -> obj == own ? java.util.Set.of("View") : java.util.Set.of(), deadline).isEmpty());
        var right = rights.createRight();
        right.setName("View");
        view.setRight(right);
        view.setValue(RightValue.UNSET);
        description.getRights().add(object);
        assertFalse(ExtensionRoleCoverage.warnings(refs.keySet(), refs::get,
                obj -> obj == own ? java.util.Set.of("View") : java.util.Set.of(), deadline).isEmpty());
    }
}
