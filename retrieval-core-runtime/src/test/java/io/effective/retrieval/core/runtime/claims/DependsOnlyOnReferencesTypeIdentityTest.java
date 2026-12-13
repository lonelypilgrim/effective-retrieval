package io.effective.retrieval.core.runtime.claims;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.claims.ClaimEvidence;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.api.model.review.ClaimCheck;
import io.effective.retrieval.core.api.model.review.ClaimType;
import io.effective.retrieval.core.runtime.review.ArchitectureFactsIndex;
import io.effective.retrieval.core.runtime.review.LegacyClaimCheckAdapter;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.core.api.plugin.LinkFacetFields;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 493 (T014, FR-012, FR-013, TQ-004): on an index that holds no {@code references_type} link, every
 * {@code depends-only-on} result equals the pre-493 result but for one appended evidence entry, and every other
 * predicate's result is unchanged. The golden was recorded from the evaluator before the change (branch
 * {@code a910a1e4e}, {@code -Ddepends493.recordGolden=true}) over the shapes {@code DependsOnlyOnFqnTest} pins.
 * {@code check_facts} and the review claim check answer the same verdict and witnesses for every claim.
 */
class DependsOnlyOnReferencesTypeIdentityTest {

    private static final Path GOLDEN = Path.of("src/test/resources/golden493/depends-only-on-identity.golden");
    private static final String ABSENT =
            "dependency sources: calls, supertypes, imports (type-reference links not present in index)";

    private final ClaimEvaluator evaluator = new ClaimEvaluator();

    private record Case(String name, ClaimPredicate predicate, String subject, String value) {}

    private static List<Case> cases() {
        List<Case> out = new ArrayList<>();
        for (String allowed : List.of("org.openmrs", "org.openmrs.api", "")) {
            for (String s : List.of("simple-inside", "simple-missing", "qualified-outside", "generic", "nested",
                    "all-kinds", "none", "caller", "disagree")) {
                out.add(new Case(s + "@" + allowed, ClaimPredicate.DEPENDS_ONLY_ON, "java.class:" + s, allowed));
            }
        }
        out.add(new Case("caller-method", ClaimPredicate.DEPENDS_ONLY_ON, "java.method:caller", "org.openmrs"));
        out.add(new Case("not-in-snapshot", ClaimPredicate.DEPENDS_ONLY_ON, "java.class:nope", "org.openmrs"));
        out.add(new Case("layer", ClaimPredicate.LIVES_IN_LAYER, "java.class:simple-inside", "org.openmrs.api.db"));
        return out;
    }

    static GraphSnapshot graph() {
        List<Artifact> artifacts = new ArrayList<>(List.of(
                subject("simple-inside", "org.openmrs.api.db.A", "", List.of("VisitDAO"), Map.of()),
                subject("simple-missing", "org.openmrs.api.db.B", "", List.of("Missing"), Map.of()),
                subject("qualified-outside", "org.openmrs.api.db.C", "", List.of(),
                        Map.of("normal", List.of("java.util.List"))),
                subject("generic", "org.openmrs.api.db.D", "", List.of("VisitDAO<org.openmrs.Visit>"), Map.of()),
                subject("nested", "org.openmrs.api.db.E", "VisitDAO.Callback", List.of(), Map.of()),
                subject("all-kinds", "org.openmrs.api.db.F", "", List.of(), Map.of(
                        "normal", List.of("org.openmrs.util.Helper"),
                        "static", List.of("org.openmrs.util.OpenmrsConstants.PERSON_TYPE"),
                        "wildcard", List.of("org.openmrs.api.*"))),
                subject("none", "org.openmrs.api.db.G", "", List.of(), Map.of()),
                subject("caller", "org.openmrs.api.db.H", "", List.of(), Map.of()),
                subject("disagree", "org.openmrs.api.db.I", "", List.of("Callback"), Map.of()),
                type("java.interface:dao", "VisitDAO", "org.openmrs.api.db.VisitDAO"),
                type("java.interface:cb", "Callback", "org.openmrs.api.db.VisitDAO.Callback"),
                type("java.interface:cb2", "Callback", "com.other.Callback"),
                type("java.class:helper", "Helper", "org.openmrs.util.Helper"),
                plain("java.field:pt", "java.field", "PERSON_TYPE", "org.openmrs.util.OpenmrsConstants#PERSON_TYPE"),
                plain("java.method:caller", "java.method", "load", "org.openmrs.api.db.H#load()"),
                plain("java.method:callee", "java.method", "save", "org.hibernate.Session#save(Object)")));
        Evidence ev = new Evidence("test", "x.java", 1, 1, "", "f", Confidence.EXACT);
        List<Link> links = List.of(
                new Link("l1", "java.method:caller", "java.method:callee", "calls", Confidence.EXACT, "calls",
                        Map.of(), "test", "g", List.of(ev)),
                new Link("l2", "java.class:caller", "java.method:callee", "calls", Confidence.EXACT, "calls",
                        Map.of(), "test", "g", List.of(ev)),
                new Link("l3", "java.class:simple-inside", "java.class:helper", "extends", Confidence.EXACT,
                        "extends", Map.of(), "test", "g", List.of(ev)));
        return new GraphSnapshotStore().build("g", "g", artifacts, links);
    }

    private static Artifact subject(String id, String qn, String superclass, List<String> interfaces,
                                    Map<String, List<String>> imports) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("superclass", superclass);
        fields.put("interfaces", new ArrayList<>(interfaces));
        fields.put("imports", new LinkedHashMap<>(imports));
        return plainWith("java.class:" + id, "java.class", qn.substring(qn.lastIndexOf('.') + 1), qn, fields);
    }

    private static Artifact type(String id, String name, String qn) {
        return plain(id, id.startsWith("java.interface") ? "java.interface" : "java.class", name, qn);
    }

    private static Artifact plain(String id, String kind, String name, String qn) {
        return plainWith(id, kind, name, qn, Map.of());
    }

    private static Artifact plainWith(String id, String kind, String name, String qn, Map<String, Object> fields) {
        return new Artifact(id, kind, "api", name, qn, name, name, "api/" + name + ".java:1", fields, "test", "g",
                List.of(new Evidence("test", "api/" + name + ".java", 1, 1, "src", "fixture", Confidence.EXACT)));
    }

    private ClaimResult evaluate(GraphSnapshot g, Case c) {
        FactClaim claim = new FactClaim(c.predicate(), ClaimReference.of(c.subject()), null, null, List.of(), null,
                c.value(), null);
        return evaluator.evaluateInherited(g, null, claim, c.subject());
    }

    @Test
    void withoutTheLinkTypeEveryResultIsTodaysPlusOneEntry() throws IOException {
        GraphSnapshot g = graph();
        assertThat(g.holdsLinkField(LinkFacetFields.SITES)).isFalse();
        Map<String, String> current = new LinkedHashMap<>();
        Map<String, ClaimResult> results = new LinkedHashMap<>();
        for (Case c : cases()) {
            ClaimResult r = evaluate(g, c);
            results.put(c.name(), r);
            current.put(c.name(), render(r));
        }
        if (Boolean.getBoolean("depends493.recordGolden")) {
            Files.createDirectories(GOLDEN.getParent());
            StringBuilder sb = new StringBuilder();
            current.forEach((k, v) -> sb.append(k).append('\t').append(v).append('\n'));
            Files.writeString(GOLDEN, sb.toString(), StandardCharsets.UTF_8);
        }
        Map<String, String> golden = new LinkedHashMap<>();
        for (String line : Files.readString(GOLDEN, StandardCharsets.UTF_8).split("\n")) {
            int tab = line.indexOf('\t');
            golden.put(line.substring(0, tab), line.substring(tab + 1));
        }
        assertThat(golden.keySet()).containsExactlyElementsOf(current.keySet());

        for (Case c : cases()) {
            ClaimResult r = results.get(c.name());
            boolean scanned = c.predicate() == ClaimPredicate.DEPENDS_ONLY_ON && !c.name().equals("not-in-snapshot");
            if (scanned) {
                List<ClaimEvidence> ev = r.evidence();
                assertThat(ev.get(ev.size() - 1)).as(c.name()).isEqualTo(ClaimEvidence.structural(ABSENT));
                ClaimResult today = new ClaimResult(r.claim(), r.verdict(), r.posture(), r.witnesses(),
                        ev.subList(0, ev.size() - 1), r.reason(), r.subject(), r.object());
                assertThat(render(today)).as(c.name()).isEqualTo(golden.get(c.name()));
            } else {
                assertThat(render(r)).as(c.name()).isEqualTo(golden.get(c.name()));
            }
        }
    }

    @Test
    void checkFactsAndTheReviewClaimCheckAgree() {
        GraphSnapshot g = graph();
        LegacyClaimCheckAdapter adapter = new LegacyClaimCheckAdapter();
        ArchitectureFactsIndex index = ArchitectureFactsIndex.of(g);
        List<FactClaim> claims = new ArrayList<>();
        // A blank allow-list is answered by check_facts' own input validation before the evaluator (a pre-493
        // difference between the two surfaces), so parity is asserted on every non-blank value.
        List<Case> dependsOnly = cases().stream().filter(c -> c.predicate() == ClaimPredicate.DEPENDS_ONLY_ON
                && !c.value().isBlank()).toList();
        for (Case c : dependsOnly) {
            claims.add(new FactClaim(c.predicate(), ClaimReference.of(c.subject()), null, null, List.of(), null,
                    c.value(), null));
        }
        List<ClaimResult> batch = new CheckFactsService().check(g, ClaimFixtures.registry(), null, claims, "FRESH",
                "g").results();
        for (int i = 0; i < dependsOnly.size(); i++) {
            Case c = dependsOnly.get(i);
            ClaimResult viaService = batch.get(i);
            ClaimCheck legacy = adapter.evaluate(g, index, ClaimType.DEPENDS_ONLY_ON, c.subject(), c.subject(),
                    c.value());
            String expected = switch (viaService.verdict()) {
                case CONFIRMED -> "CONFIRMED";
                case REFUTED -> "REFUTED";
                default -> "UNVERIFIABLE";
            };
            assertThat(legacy.verdict().name()).as(c.name()).isEqualTo(expected);
            assertThat(legacy.evidence()).as(c.name()).isEqualTo(viaService.witnesses());
        }
    }

    private static String render(ClaimResult r) {
        return r.verdict() + " | " + r.posture() + " | " + r.witnesses() + " | " + r.evidence() + " | " + r.reason()
                + " | " + r.subject() + " | " + r.object();
    }
}
