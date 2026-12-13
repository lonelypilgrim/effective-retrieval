package io.effective.retrieval.core.runtime.smells;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.smell.DetectSmellsResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 492 (diff gate I3): {@code coverage.untested-impact} counts the reverse walk at the default depth, so with
 * type-reference links on (the default since 492) a {@code defaultWalk: leaf} link adds its source to the count and
 * nothing behind it. The subject has 24 callers, one short of the threshold. A class that names it by type tips it
 * to 25. That class's five subclasses are not counted: 490's walk, which expanded the link, would have counted 30.
 */
class UntestedImpactLeafLinkTest {

    private static final String SUBJECT = "java.class:p.Subject";
    private static final String NAMER = "java.class:p.Namer";

    private final GraphSmellService service = new GraphSmellService();

    @Test
    void aLeafSourceCountsOnceAndItsDependentsDoNot() {
        DetectSmellsResult r = detect(graph(true));

        assertThat(r.findings()).hasSize(1);
        assertThat(r.findings().get(0).subjects()).containsExactly(SUBJECT);
        assertThat(r.findings().get(0).metrics()).containsEntry("impactCount", 25);
    }

    @Test
    void withoutTheLeafLinkTheSubjectStaysBelowTheThreshold() {
        assertThat(detect(graph(false)).findings()).isEmpty();
    }

    private DetectSmellsResult detect(GraphSnapshot g) {
        return service.detectSmells(g, "CURRENT",
                new DetectSmellsRequest(null, Set.of(GraphSmellService.KIND_UNTESTED_IMPACT), 50, null, null));
    }

    private static GraphSnapshot graph(boolean withLeafLink) {
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(Smell268Fixtures.javaClass(SUBJECT, "Subject", "root"));
        for (int i = 0; i < 24; i++) {
            String caller = "java.method:p.C" + i + "#run()";
            arts.add(Smell268Fixtures.javaMethod(caller, "run", "root"));
            links.add(Smell268Fixtures.calls(caller, SUBJECT));
        }
        arts.add(Smell268Fixtures.javaClass(NAMER, "Namer", "root"));
        for (int i = 0; i < 5; i++) {
            String sub = "java.class:p.Sub" + i;
            arts.add(Smell268Fixtures.javaClass(sub, "Sub" + i, "root"));
            links.add(link(sub, NAMER, "extends", Map.of()));
        }
        if (withLeafLink) {
            links.add(link(NAMER, SUBJECT, "references_type",
                    Map.of("defaultWalk", "leaf", "sites", List.of("field"), "members", List.of(NAMER + "#f"))));
        }
        return new GraphSnapshotStore().build(Smell268Fixtures.GEN, Smell268Fixtures.GEN, arts, links);
    }

    private static Link link(String from, String to, String type, Map<String, Object> fields) {
        Evidence ev = new Evidence("test", "C.java", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(type + ":" + from + "->" + to, from, to, type, Confidence.EXACT, "fixture", fields, "test",
                Smell268Fixtures.GEN, List.of(ev));
    }
}
