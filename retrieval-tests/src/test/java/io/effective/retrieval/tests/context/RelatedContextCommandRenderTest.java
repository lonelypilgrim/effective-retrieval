package io.effective.retrieval.tests.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.commands.RelatedContextCommand;
import io.effective.retrieval.core.runtime.context.FollowUpHint;
import io.effective.retrieval.core.runtime.context.OmittedAccount;
import io.effective.retrieval.core.runtime.context.PathHop;
import io.effective.retrieval.core.runtime.context.RankedResource;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.context.RelationshipPath;
import io.effective.retrieval.core.runtime.context.Summary;
import io.effective.retrieval.core.runtime.context.UncertaintyNote;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 (T031) — the CLI text renderer surface: shows intent, summary, ranked resources with
 * whyRelated, paths, hints, omitted accounting, and the embedded-changeSurface marker.
 */
class RelatedContextCommandRenderTest {

    private RelatedContextResponse sample(Object changeSurface, OmittedAccount omitted) {
        RankedResource res = new RankedResource(1, "java.method:a.b.Svc#save()", "java.method", "save",
                "a.b.Svc#save", "root", "java-source", 9000, "primary", "service",
                List.of("Discovered seed matching the prompt."), null, List.of("ev-1"), List.of(),
                changeSurface);
        RelationshipPath path = new RelationshipPath("java.method:a.b.Svc#save()", "db.table:invoice",
                List.of(new PathHop("java.method:a.b.Svc#save()", "writes", "db.table:invoice", "INFERRED",
                        List.of("ev-1"))), "writes invoice", 1, Map.of("INFERRED", 1));
        FollowUpHint hint = new FollowUpHint(1, "validate_refactoring",
                Map.of("artifactId", "java.method:a.b.Svc#save()", "changeType", "rename"),
                "pre-flight", "risk report");
        return new RelatedContextResponse("change save", "modify", "high", List.of("caller-override:modify"),
                "graph-1", "index:artifacts-1:graph-1", "FRESH", Summary.ofDeterministic("Intent modify: 1 related resource."),
                List.of(res), List.of(path), List.of(), List.of(new UncertaintyNote("c", "m", null)),
                List.of(hint), omitted, List.of());
    }

    @Test
    void renderShowsIntentResourcesPathsAndHints() {
        String out = new RelatedContextCommand().render(sample(null, OmittedAccount.none()));
        assertThat(out).contains("intent=modify").contains("confidence=high");
        assertThat(out).contains("Intent modify: 1 related resource.");
        assertThat(out).contains("#1 java.method:a.b.Svc#save()").contains("primary");
        assertThat(out).contains("why: Discovered seed matching the prompt.");
        assertThat(out).contains("java.method:a.b.Svc#save() → db.table:invoice");
        assertThat(out).contains("validate_refactoring");
        assertThat(out).contains("uncertainty: 1 note(s)");
    }

    @Test
    void renderShowsChangeSurfaceMarkerWhenPresent() {
        String out = new RelatedContextCommand().render(sample(Map.of("subject", "x"), OmittedAccount.none()));
        assertThat(out).contains("changeSurface: (embedded fix-context packet)");
    }

    @Test
    void renderShowsOmittedAccountingWhenTruncated() {
        OmittedAccount omitted = new OmittedAccount(3, 1, 2, 1, "maxResponseSize",
                List.of("Raise maxArtifacts or maxResponseSize"));
        String out = new RelatedContextCommand().render(sample(null, omitted));
        assertThat(out).contains("omitted: resources=3").contains("paths=1").contains("maxResponseSize");
    }

    @Test
    void usageLineNamesTheCommandAndItsKeyFlags() {
        String usage = RelatedContextCommand.usageLine();
        assertThat(usage).contains("related-context").contains("--intent").contains("--format");
    }
}
