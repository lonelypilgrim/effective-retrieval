package io.effective.retrieval.core.runtime.claims;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 321: shared graph fixtures for the claim suites. Kept deliberately small and explicit —
 * each test names the exact artifacts and links it depends on rather than sharing one god-fixture,
 * so a failure points at a behavior instead of at a fixture edit (TQ-001).
 */
final class ClaimFixtures {

    private ClaimFixtures() {
    }

    static Evidence ev(String path, int line) {
        return new Evidence("test", path, line, line, "src", "fixture", Confidence.EXACT);
    }

    static Artifact artifact(String id, String kind, String name, String qn) {
        return new Artifact(id, kind, "api", name, qn, name, name, path(name), Map.of(), "test", "g",
                List.of(ev(path(name), 10)));
    }

    private static String path(String name) {
        return "api/" + name + ".java";
    }

    static Link link(String from, String to, String type) {
        return new Link(from + ":" + type + ":" + to, from, to, type, Confidence.EXACT,
                type + " " + from + " -> " + to, Map.of(), "test", "g",
                List.of(ev("api/link.java", 42)));
    }

    static GraphSnapshot graph(List<Artifact> artifacts, List<Link> links) {
        return new GraphSnapshotStore().build("g", "g", artifacts, links);
    }

    /** A registry declaring {@code declares} CLOSED and leaving everything else at the OPEN default. */
    static EdgeTypeRegistry registry() {
        List<EdgeTypeDeclaration> declarations = new ArrayList<>(List.of(
                new EdgeTypeDeclaration("declares", "type declares member", "EXACT", 1, false,
                        NegativeClaimPosture.CLOSED),
                new EdgeTypeDeclaration("calls", "A invokes B", "EXACT", 1, false),
                new EdgeTypeDeclaration("writes", "writes a table", "INFERRED", 1, false),
                new EdgeTypeDeclaration("tests", "test covers subject", "INFERRED", 1, false)));
        List<String> linkTypes = declarations.stream().map(EdgeTypeDeclaration::name).toList();
        return EdgeTypeRegistry.build(List.of(new PluginDescriptor("fixture", "1", List.of(), List.of(),
                List.of(), linkTypes, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), declarations)), null);
    }

    static FactClaim hasKind(String subject, String kind) {
        return new FactClaim(ClaimPredicate.HAS_KIND, ClaimReference.of(subject), null, null,
                List.of(), kind, null, null);
    }

    static FactClaim links(String subject, String edgeType, String object) {
        return new FactClaim(ClaimPredicate.LINKS, ClaimReference.of(subject),
                ClaimReference.of(object), edgeType, List.of(), null, null, null);
    }

    static FactClaim linksInbound(String subject, String edgeType) {
        return new FactClaim(ClaimPredicate.LINKS_INBOUND, ClaimReference.of(subject), null,
                edgeType, List.of(), null, null, null);
    }

    static FactClaim reaches(String subject, String object, Integer maxHops, List<String> edgeTypes) {
        return new FactClaim(ClaimPredicate.REACHES, ClaimReference.of(subject),
                ClaimReference.of(object), null, edgeTypes == null ? List.of() : edgeTypes, null, null,
                maxHops);
    }
}
