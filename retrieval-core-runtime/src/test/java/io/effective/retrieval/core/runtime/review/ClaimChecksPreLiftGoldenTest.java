package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.ClaimCheck;
import io.effective.retrieval.core.api.model.review.ClaimType;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T001, FR-022) — the CAPTURE-BEFORE-REFACTOR pin for feature 215's shipped
 * {@code claimChecks} output.
 *
 * <p><strong>Why this test exists and why it is written first.</strong> Feature 321 lifts
 * {@code ClaimChecker} out of this package into {@code ...runtime.claims.ClaimEvaluator} and changes
 * its verdict vocabulary. FR-022 requires the review packet's serialized claim results to stay
 * byte-identical across that move for every claim whose dependency tokens all resolve. A pin written
 * <em>after</em> the move proves nothing — it would simply record whatever the moved code does. So
 * this golden is captured against the CURRENT, unmoved implementation and committed before task T011
 * touches anything (research D6; the same discipline feature 249 used for its entrypoint-trace
 * goldens).
 *
 * <p><strong>What it deliberately does NOT assert.</strong> It pins the serialized
 * {@link ClaimCheck} shape only. It does not pin verdicts that FR-021 is expected to change: the
 * {@code simpleNamedSupertype} row is present precisely BECAUSE it is expected to flip
 * {@code REFUTED → CONFIRMED} once dependency tokens are resolved to FQNs, and task T036 narrows
 * this assertion to an allow-list keyed by the table in {@code evidence.md}. Until then the golden
 * records the pre-fix truth, including the defect.
 */
class ClaimChecksPreLiftGoldenTest {

    private static final Path GOLDEN =
            Path.of("src/test/resources/golden/321/claimchecks-pre-lift.json");

    // Feature 321 T013: repointed to the adapter over the LIFTED engine. Assertions are
    // UNCHANGED — a test rewritten to keep passing would prove nothing about the move.
    private final LegacyClaimCheckAdapter checker = new LegacyClaimCheckAdapter();

    /**
     * Feature 321 (T037 / FR-022, FR-022b): the golden is compared ROW BY ROW against the pre-lift
     * capture, and a row may differ ONLY if it is listed in {@link #SANCTIONED_FR021_CHANGES} — where
     * it must match the listed post-fix value exactly.
     *
     * <p>This is deliberately stronger than regenerating the golden. Regeneration would bless whatever
     * the code now does and destroy the only evidence FR-022 rests on; an allow-list forces every
     * change to be named, justified in {@code evidence.md}, and pinned to an exact expected string. An
     * unlisted diff fails the build, and a listed diff that drifts fails it too.
     */
    @Test
    void everyRowIsByteIdenticalExceptTheSanctionedFr021Changes() {
        List<String> before = rows(readGolden());
        List<String> after = rows(render(evaluateAll()));

        assertThat(after)
                .describedAs("FR-022: the row COUNT and order are part of the wire form")
                .hasSameSizeAs(before);

        for (int i = 0; i < before.size(); i++) {
            String sanctioned = SANCTIONED_FR021_CHANGES.get(i);
            if (sanctioned == null) {
                assertThat(after.get(i))
                        .describedAs("row %d is not in the FR-021 allow-list, so it must be byte-identical "
                                + "to the pre-lift capture", i)
                        .isEqualTo(before.get(i));
            } else {
                assertThat(after.get(i))
                        .describedAs("row %d is a sanctioned FR-021 change and must match the value "
                                + "recorded in specs/321-claim-verification-surface/evidence.md", i)
                        .isEqualTo(sanctioned);
                assertThat(after.get(i))
                        .describedAs("a 'sanctioned change' that changed nothing means the allow-list is "
                                + "stale and is silently widening what may drift")
                        .isNotEqualTo(before.get(i));
            }
        }
    }

    /**
     * Feature 321 (final review, C1) — <strong>the change this golden CANNOT see, pinned separately.
     * </strong>
     *
     * <p>The {@code livesInLayer} package rung is reachable only after the module rung, the role rung
     * and the representability guard have all fallen through — which is exactly where feature 215
     * returned {@code REFUTED}. Its entire effect on the review packet is therefore
     * {@code REFUTED → CONFIRMED}, and the comment claiming "215's outputs are unchanged wherever they
     * already decided" was FALSE. The final review caught it by executing the shipped code.
     *
     * <p>The golden above cannot catch it: none of its seven rows reaches the rung (row 6 asks for
     * layer {@code "web"} against package {@code "app.api"}, which misses). Rather than regenerate a
     * pre-lift capture — which would destroy the only evidence FR-022 rests on — the change is pinned
     * here, by construction, and listed in {@code evidence.md}'s changed-verdict table.
     *
     * <p>It is reachable from the packet: {@code ClaimInput.value} is caller-supplied and
     * {@code LegacyClaimCheckAdapter}'s {@code LIVES_IN_LAYER} template captures dotted identifiers,
     * so {@code "lives in layer org.openmrs.api"} arrives here as a package-shaped value.
     */
    @Test
    void thePackageRungChangesAPacketVerdictAndTheChangeIsDeclaredNotHidden() {
        // app.api.Svc: module='api', role='role.service'. Layer 'app.api' matches NEITHER, so feature
        // 215 returned REFUTED "subject is in module='api' role='role.service', not layer 'app.api'".
        ClaimCheck c = checker.evaluate(dependencyGraph(), null, ClaimType.LIVES_IN_LAYER,
                "java.class:svc", "java.class:svc", "app.api");

        assertThat(c.verdict().name())
                .describedAs("321 flips this row; the flip is intended (the class IS in app.api) and is "
                        + "declared in evidence.md, but it IS a packet-visible change")
                .isEqualTo("CONFIRMED");
        assertThat(c.reason()).isEqualTo("matched package 'app.api'");
        assertThat(c.evidence()).containsExactly("app.api");
    }

    /**
     * The rung must not fire where 215 already decided — and this fixture is built so that a
     * REORDERING would be caught, not merely a deletion.
     *
     * <p>The re-review found the first version of this control could not fail: it used layers
     * {@code "api"} and {@code "service"} against package {@code "app.api"}, which the package rung's
     * own predicate does not match, so moving the rung to the top would have left both assertions
     * green. Here the subject's module, role and package ALL match the asserted layer, and each rung
     * reports a different reason — so the reason string identifies WHICH rung decided.
     */
    @Test
    void theModuleAndRoleRungsStillDecideBeforeThePackageRung() {
        GraphSnapshot g = layerAmbiguousGraph();
        assertThat(checker.evaluate(g, null, ClaimType.LIVES_IN_LAYER,
                "java.class:amb", "java.class:amb", "app.api").reason())
                .describedAs("module, role and package all match 'app.api'; the MODULE rung must win")
                .isEqualTo("matched module 'app.api'");

        // With the module rung out of the running, the ROLE rung must still beat the package rung.
        assertThat(checker.evaluate(g, null, ClaimType.LIVES_IN_LAYER,
                "java.class:amb", "java.class:amb", "app").reason())
                .describedAs("role 'role.app' and package prefix 'app' both match; ROLE must win")
                .isEqualTo("matched architectural role 'role.app'");
    }

    /** A subject whose module, architectural role AND package all answer to the same layer value. */
    private GraphSnapshot layerAmbiguousGraph() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("architecturalRole", "role.app");
        Artifact amb = new Artifact("java.class:amb", "java.class", "app.api", "Svc", "app.api.Svc",
                "Svc", "Svc", "app/api/Svc.java:1", fields, "test", "g", List.of(ev()));
        return new GraphSnapshotStore().build("g", "g", List.of(amb), List.of());
    }

    /**
     * The complete FR-021 change set, keyed by row index into {@link #evaluateAll()}. One row. Adding
     * an entry here is a deliberate act that must be mirrored in {@code evidence.md}.
     *
     * <p>NOTE: this allow-list bounds only the seven rows {@link #evaluateAll()} renders. The
     * {@code livesInLayer} package rung is NOT among them and is pinned by
     * {@link #thePackageRungChangesAPacketVerdictAndTheChangeIsDeclaredNotHidden} instead.
     *
     * <p><strong>Row 3</strong> — {@code HibernateVisitDAO implements VisitDAO}, allow-list
     * {@code app.api}. The written token is the SIMPLE name; the real type is
     * {@code app.api.db.VisitDAO}, inside the allowed package. Feature 215 compared the token as
     * written and refuted a true claim. FR-021 resolves the simple name and compares FQNs, so it
     * confirms. This is the defect the measured gate blocked the feature on.
     */
    private static final Map<Integer, String> SANCTIONED_FR021_CHANGES = Map.of(
            3, "  {\"type\":\"depends-only-on\",\"subject\":\"java.class:impl\",\"value\":\"app.api\","
                    + "\"verdict\":\"CONFIRMED\",\"evidence\":[\"VisitDAO\"],"
                    + "\"reason\":\"all 1 dependencies are within 'app.api'\"}");

    /** Split the rendered array into one string per claim row, stripped of the array punctuation. */
    private static List<String> rows(String rendered) {
        List<String> out = new ArrayList<>();
        for (String line : rendered.split("\n")) {
            if (line.startsWith("  {")) {
                out.add(line.endsWith(",") ? line.substring(0, line.length() - 1) : line);
            }
        }
        return out;
    }

    /**
     * Feature 321 (FR-021): the defect T001 pinned, now FIXED — this test flipped from recording the
     * bug to asserting the repair, which is the entire reason it was written before the change.
     *
     * <p>{@code Impl} implements the simple-named {@code VisitDAO}, whose real type
     * ({@code app.api.db.VisitDAO}) lives inside the allowed package. Feature 215's
     * {@code matchesAllowed} compared the token as written, so it refuted a true claim; the measured
     * gate found this on real corpus shape and the spec made fixing it the blocking precondition for
     * the whole surface. A verifier that over-refutes is worse than none, because its false negatives
     * are the ones a caller acts on.
     */
    @Test
    void aSimpleNamedSupertypeInsideTheAllowedPackageIsNowConfirmed() {
        ClaimCheck c = checker.evaluate(simpleNameSupertypeGraph(), null, ClaimType.DEPENDS_ONLY_ON,
                "java.class:impl", "java.class:impl", "app.api");
        assertThat(c.verdict().name())
                .describedAs("FR-021: the simple name is resolved and FQNs are compared")
                .isEqualTo("CONFIRMED");
        assertThat(c.evidence())
                .describedAs("the witness stays the token the source actually wrote")
                .containsExactly("VisitDAO");
    }

    /**
     * Feature 321 (FR-026): the vacuous-confirm hazard T001 surfaced, now FIXED — this test flipped
     * from pinning the defect to asserting the defence, which is the whole point of having pinned it.
     *
     * <p><strong>What it was.</strong> Feature 215's only unresolved-subject guard was
     * {@code subjectId == null}. Hand the engine a subject id that is non-null but ABSENT from the
     * snapshot and {@code dependsOnlyOn} collected zero dependency tokens and returned
     * <em>CONFIRMED, "all 0 dependencies are within X"</em> — a vacuous confirm for an artifact that
     * does not exist, against a tool schema promising "honest over-refute, never a false confirm".
     *
     * <p><strong>Why it was never a live bug.</strong> The packet path passes {@code null} for an
     * unresolved target ({@code AssembleReviewContextService:383}), so nothing produced a dangling
     * id. It became reachable only because feature 321 calls the engine DIRECTLY — so the lift
     * carries the defence with it rather than shipping the hazard to a new caller.
     */
    @Test
    void anAbsentButNonNullSubjectIdIsNotFoundRatherThanVacuouslyConfirmed() {
        ClaimCheck c = checker.evaluate(dependencyGraph(), null, ClaimType.DEPENDS_ONLY_ON,
                "java.class:does-not-exist", "does-not-exist", "app.api");
        assertThat(c.verdict().name())
                .describedAs("FR-026: an absent subject must never produce a verdict derived from an "
                        + "empty dependency set")
                .isEqualTo("UNVERIFIABLE");
        assertThat(c.reason()).contains("did not resolve");
    }

    // ===== fixtures =====

    private List<ClaimCheck> evaluateAll() {
        List<ClaimCheck> out = new ArrayList<>();
        GraphSnapshot deps = dependencyGraph();
        out.add(checker.evaluate(deps, null, ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "app.api"));
        out.add(checker.evaluate(deps, null, ClaimType.DEPENDS_ONLY_ON,
                "java.class:svc", "java.class:svc", "app.web"));
        // Production shape for an unresolved subject: AssembleReviewContextService passes NULL
        // (`rt.resolution().isResolved() ? rt.artifactId() : null`, :383), never a dangling id.
        out.add(checker.evaluate(deps, null, ClaimType.DEPENDS_ONLY_ON,
                null, "app.api.Missing", "app.api"));
        out.add(checker.evaluate(simpleNameSupertypeGraph(), null, ClaimType.DEPENDS_ONLY_ON,
                "java.class:impl", "java.class:impl", "app.api"));
        out.add(checker.evaluate(deps, ArchitectureFactsIndex.of(deps), ClaimType.NO_CYCLE,
                "java.class:svc", "java.class:svc", ""));
        out.add(checker.evaluate(deps, null, ClaimType.LIVES_IN_LAYER,
                "java.class:svc", "java.class:svc", "api"));
        out.add(checker.evaluate(deps, null, ClaimType.LIVES_IN_LAYER,
                "java.class:svc", "java.class:svc", "web"));
        return out;
    }

    /** {@code app.api.Svc} in module {@code api}: one in-package supertype, one in-package import. */
    private GraphSnapshot dependencyGraph() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("superclass", "app.api.Base");
        fields.put("interfaces", List.of("app.api.Iface"));
        fields.put("imports", Map.of("normal", List.of("app.api.Helper")));
        fields.put("architecturalRole", "role.service");
        Artifact svc = new Artifact("java.class:svc", "java.class", "api", "Svc", "app.api.Svc", "Svc",
                "Svc", "api/Svc.java:1", fields, "test", "g", List.of(ev()));
        return new GraphSnapshotStore().build("g", "g", List.of(svc), List.of());
    }

    /** The FR-021 case: {@code interfaces} holds the SIMPLE name while the real type is in-package. */
    private GraphSnapshot simpleNameSupertypeGraph() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("superclass", "");
        fields.put("interfaces", List.of("VisitDAO"));
        fields.put("imports", Map.of("normal", List.of()));
        Artifact impl = new Artifact("java.class:impl", "java.class", "api", "HibernateVisitDAO",
                "app.api.db.HibernateVisitDAO", "HibernateVisitDAO", "HibernateVisitDAO",
                "api/HibernateVisitDAO.java:1", fields, "test", "g", List.of(ev()));
        Artifact iface = new Artifact("java.interface:dao", "java.interface", "api", "VisitDAO",
                "app.api.db.VisitDAO", "VisitDAO", "VisitDAO", "api/VisitDAO.java:1", Map.of(),
                "test", "g", List.of(ev()));
        return new GraphSnapshotStore().build("g", "g", List.of(impl, iface), List.of());
    }

    private static Evidence ev() {
        return new Evidence("test", "Svc.java", 1, 1, "class Svc", "fixture", Confidence.EXACT);
    }

    // ===== deterministic rendering (stable field order; no JSON library dependency) =====

    private static String render(List<ClaimCheck> checks) {
        StringBuilder sb = new StringBuilder("[\n");
        for (int i = 0; i < checks.size(); i++) {
            ClaimCheck c = checks.get(i);
            sb.append("  {\"type\":").append(quote(c.type()))
                    .append(",\"subject\":").append(quote(c.subject()))
                    .append(",\"value\":").append(quote(c.value()))
                    .append(",\"verdict\":").append(quote(c.verdict().name()))
                    .append(",\"evidence\":[");
            for (int j = 0; j < c.evidence().size(); j++) {
                sb.append(j == 0 ? "" : ",").append(quote(c.evidence().get(j)));
            }
            sb.append("],\"reason\":").append(quote(c.reason())).append("}");
            sb.append(i == checks.size() - 1 ? "\n" : ",\n");
        }
        return sb.append("]\n").toString();
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private String readGolden() {
        try {
            return Files.readString(GOLDEN, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(
                    "Missing FR-022 golden " + GOLDEN.toAbsolutePath()
                            + " — regenerate with -Dgolden.321.regenerate=true, and ONLY against pre-lift "
                            + "code; a golden captured after the lift proves nothing", e);
        }
    }

    /**
     * Deliberately gated one-shot capture. Run once, on pre-lift code, to create the golden:
     * {@code ./mvnw test -Dtest=ClaimChecksPreLiftGoldenTest -Dgolden.321.regenerate=true}.
     *
     * <p>Regenerating AFTER task T011 would silently bless the moved code and destroy the only
     * evidence FR-022 rests on. That hazard is the reason this is a flag rather than an
     * auto-heal: a missing golden fails loudly instead of writing itself.
     */
    @Test
    void regenerateGoldenWhenExplicitlyRequested() throws IOException {
        if (!Boolean.getBoolean("golden.321.regenerate")) {
            return; // inert on every normal run
        }
        Files.createDirectories(GOLDEN.getParent());
        Files.writeString(GOLDEN, render(evaluateAll()), StandardCharsets.UTF_8);
    }
}
