package ru.fedukhin.edt.mcp.tests.bslsem;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import ru.fedukhin.edt.mcp.tools.bslsem.internal.CallLevels;

public class CallLevelsTest {
    @Test public void cycleAndDiamondExpandEachMethodOncePerLevel() throws Exception {
        var levels = new ArrayList<Set<String>>();
        var graph = CallLevels.walk("a", false, 5, 100, (level, remaining) -> {
            levels.add(Set.copyOf(level));
            var edges = new ArrayList<CallLevels.Edge<String>>();
            for (var node : level) {
                for (var next : switch (node) { case "a" -> List.of("b","c"); case "d" -> List.of("a"); default -> List.of("d"); })
                    edges.add(new CallLevels.Edge<>(node,next));
            }
            return new CallLevels.Layer<>(edges,null);
        });
        assertEquals(List.of(Set.of("a"),Set.of("b","c"),Set.of("d")), levels);
        assertEquals(Integer.valueOf(3),graph.depths().get(new CallLevels.Edge<>("d","a")));
        assertEquals(4,graph.expanded());
        assertFalse(graph.truncated());
    }
    @Test public void incomingDepthClampedAndEdgeLimitHonored() throws Exception {
        CallLevels.Neighbors<Integer> previous = (level, remaining) -> {
            int n = level.iterator().next();
            return new CallLevels.Layer<>(List.of(new CallLevels.Edge<>(n-1,n)),null);
        };
        var deep = CallLevels.walk(10,true,90,12,previous);
        assertEquals(5,deep.depths().size());
        assertEquals(Integer.valueOf(5), deep.depths().get(new CallLevels.Edge<>(5,6)));
        var shortGraph = CallLevels.walk(10,true,5,2,previous);
        assertTrue(shortGraph.truncated());
        assertEquals(2,shortGraph.depths().size());
    }
    @Test public void timeoutRetainsPreviousEdges() throws Exception {
        var graph = CallLevels.walk(0,false,5,10,(level,remaining) -> level.contains(0)
            ? new CallLevels.Layer<>(List.of(new CallLevels.Edge<>(0,1)),null)
            : new CallLevels.Layer<>(List.of(),"timeout"));
        assertEquals("timeout",graph.partialReason());
        assertEquals(1,graph.depths().size());
    }
}
