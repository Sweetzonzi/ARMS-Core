package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.util.control.GaitAnalysis;
import io.github.sweetzonzi.arms_core.util.control.GaitAnalysis.Stance;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WalkEventsTest {
    private static final List<WalkCycle.Sample> SAMPLES = Collections.nCopies(128, new WalkCycle.Sample(0, 0, 0));

    @Test
    void onlyUnambiguousBranchesIncludeTheirAccessories() {
        var parents = Map.of("hip1", "branch", "armor", "branch", "branch", "pelvis",
                "hip2", "pelvis", "pelvis", "body", "gun", "body");
        var result = WalkCycleLoader.exclusiveBranches(parents, Map.of(8, "hip2", 5, "hip1"));
        assertEquals(Map.of("branch", 5, "armor", 5, "hip1", 5, "hip2", 8), result);
        assertEquals(Map.of("hip1", 5), WalkCycleLoader.exclusiveBranches(parents, Map.of(5, "hip1")));
        assertTrue(WalkCycleLoader.exclusiveBranches(parents, Map.of(0, "hip1", 1, "hip1")).isEmpty());
    }

    @Test
    void preservesBothWindowsAndTheirIndicesAcrossZero() {
        var contacts = GaitAnalysis.findStances(new float[]{0,-1,-2,-1,0,1,2,1,0,-1,-2,-1,0,1,2,1},
                new float[16], 2f);
        assertEquals(2, contacts.size());
        assertEquals(new Stance(7f / 16, 9f / 16, 8f), contacts.getFirst());
        assertEquals(new Stance(15f / 16, 1f / 16, 8f), contacts.getLast());
        assertEquals(0f, contacts.getLast().center());
        var leg = new WalkCycle.Foot("a", contacts.getFirst(), SAMPLES, contacts);
        var events = new WalkCycle(2f, 8f, List.of(leg)).events();
        assertEquals(4, events.size());
        assertFalse(events.getFirst().landing());
        assertEquals(1, events.getFirst().members().getFirst().window());
        assertEquals(0f, contacts.getFirst().rmsError());
        assertThrows(UnsupportedOperationException.class, () -> leg.contacts().clear());
    }

    @Test
    void eventOrderComesFromClipAndIsIndependentOfLegOrder() {
        for (int legs : new int[]{3, 4, 6}) {
            var feet = new ArrayList<WalkCycle.Foot>();
            int beats = legs == 3 ? 3 : 2;
            for (int i = 0; i < legs; i++) {
                float land = (float) (i % beats) / beats;
                feet.add(new WalkCycle.Foot("mount" + i, new Stance(land, (land + 0.4f) % 1f, 2f), SAMPLES));
            }
            var events = new WalkCycle(1f, 2f, feet).events();
            assertEquals(2 * beats, events.size());
            for (var group : events) {
                assertEquals(legs / beats, group.members().size());
                for (var member : group.members()) {
                    var window = feet.stream().filter(f -> f.hip().equals(member.hip())).findFirst()
                            .orElseThrow().contacts().get(member.window());
                    assertEquals(group.landing() ? window.landingPhase() : window.liftOffPhase(), member.phase());
                }
            }
            Collections.reverse(feet);
            assertEquals(events, new WalkCycle(1f, 2f, feet).events());
        }
    }

    @Test
    void groupingWrapsButCannotChainTogetherSeveralBinsOrDifferentKinds() {
        var feet = List.of(
                new WalkCycle.Foot("a", new Stance(127f / 128, 0.2f, 1f), SAMPLES),
                new WalkCycle.Foot("b", new Stance(0, 0.3f, 1f), SAMPLES),
                new WalkCycle.Foot("c", new Stance(1f / 128, 0, 1f), SAMPLES));
        var groups = new WalkCycle(1f, 1f, feet).events();
        assertEquals(5, groups.size());
        assertEquals(2, groups.getLast().members().size());
        assertFalse(groups.getFirst().landing());
    }
}
