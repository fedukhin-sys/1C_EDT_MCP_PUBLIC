package ru.fedukhin.edt.mcp.tests.tools.quality;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import com.e1c.g5.v8.dt.check.settings.*;
import java.util.List;
import java.util.Map;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.junit.Test;
import ru.fedukhin.edt.mcp.core.api.ToolException;
import ru.fedukhin.edt.mcp.tools.quality.internal.ProjectCheckProfiles;

public class ProjectChecksToolTest {
    @Test public void rejectUnsafeProfileBeforeChangingSettings() throws Exception {
        var project = mock(IProject.class);
        when(project.getWorkspace()).thenReturn(ResourcesPlugin.getWorkspace());
        for (String profile : List.of("../outside","a/b","a\\b","..")) {
            assertThrows(ToolException.class,() -> ProjectCheckProfiles.profileName(project,profile));
        }
    }

    @Test public void loadingProjectHasActionableError() {
        var repo = mock(ICheckRepository.class);
        var project = mock(IProject.class);
        when(repo.getActiveSettingsProfile(project)).thenThrow(new NullPointerException());
        var error = assertThrows(ToolException.class,
            () -> ProjectCheckProfiles.perform(repo, project, Map.of("action", "list")));
        assertTrue(error.getMessage().contains("wait_project_ready"));
        verify(repo, never()).applyChanges(anyCollection(), eq(project));
    }

    @Test public void criticalDisableRequiresConfirmationAndReportsEffectiveState() throws Exception {
        var repo = mock(ICheckRepository.class);
        var project = mock(IProject.class);
        when(project.getWorkspace()).thenReturn(ResourcesPlugin.getWorkspace());
        when(repo.getActiveSettingsProfile(project)).thenReturn("Default");
        var uid = new CheckUid("sample","contributor");
        var desc = mock(ICheckDescription.class);
        when(desc.isCriticalDataIntegrityCheck()).thenReturn(true);
        when(desc.getId()).thenReturn(uid);
        when(repo.getRootElements(project)).thenAnswer(c -> List.of(desc));
        when(repo.getChecksWithDescriptions()).thenAnswer(c -> Map.of(uid,desc));
        var settings = mock(ICheckSettings.class);
        when(settings.getSeverity()).thenReturn(IssueSeverity.MAJOR);
        var enabled = new java.util.concurrent.atomic.AtomicBoolean(true);
        when(settings.isEnabled()).thenAnswer(c -> enabled.get());
        doAnswer(c -> { enabled.set(c.getArgument(0)); return null; }).when(settings).setEnabled(anyBoolean());
        when(repo.getSettings(uid,project)).thenReturn(settings);
        var args = new java.util.HashMap<String,Object>(Map.of("action","setEnabled","checkId",uid.getCheckId(),"enabled",false));
        assertThrows(ToolException.class,() -> ProjectCheckProfiles.perform(repo,project,args));
        verify(repo,never()).applyChanges(anyCollection(),eq(project));
        args.put("confirmCritical",true);
        var out = ProjectCheckProfiles.perform(repo,project,args);
        assertEquals(true,((Map<?,?>)out.get("before")).get("enabled"));
        assertEquals(false,((Map<?,?>)out.get("after")).get("enabled"));
        assertEquals(true,out.get("changed"));
        assertTrue(out.containsKey("warning"));
        verify(repo).applyChanges(anyCollection(),eq(project));
        assertEquals(false, ProjectCheckProfiles.perform(repo,project,args).get("changed"));
        verify(repo,times(1)).applyChanges(anyCollection(),eq(project));

        var severity = new java.util.concurrent.atomic.AtomicReference<>(IssueSeverity.MAJOR);
        when(settings.getSeverity()).thenAnswer(c -> severity.get());
        doAnswer(c -> { severity.set(c.getArgument(0)); return null; }).when(settings).setSeverity(any());
        var edited = ProjectCheckProfiles.perform(repo,project,
            Map.of("action","setSeverity","checkId",uid.getCheckId(),"severity","minor"));
        assertEquals("MAJOR", ((Map<?,?>)edited.get("before")).get("severity"));
        assertEquals("MINOR", ((Map<?,?>)edited.get("after")).get("severity"));
    }
}
