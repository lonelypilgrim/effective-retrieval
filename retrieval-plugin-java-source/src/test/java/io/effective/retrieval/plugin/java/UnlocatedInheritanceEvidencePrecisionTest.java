package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 338 (FR-006) — the two java-source producers whose fallback line is fabricated.
 *
 * <p>Found by the final review, and it is the feature's own thesis violated inside the feature.
 * {@code JavaDeclaresLinkExtractor} and {@code JavaInheritanceLinkExtractor} both derived their
 * evidence line from a helper that collapsed "the member starts at line N" and "nothing was ever
 * located" into the same {@code 1}, then declared {@code PARTIAL_LINE} over both. On the fallback
 * that asserts <em>a nearest line was found, at line 1</em> — about a number nobody found. Three
 * sibling sites in the spring modules had already been split for exactly this reason; these two were
 * missed, and `evidence.md` claimed all five were done.
 *
 * <p>The discriminating input is an artifact whose evidence carries a {@code null} {@code lineStart}.
 * That is the shape a real extractor produces when it knows the file but not the position, and it is
 * indistinguishable — before this fix — from an artifact genuinely declared on line 1.
 */
class UnlocatedInheritanceEvidencePrecisionTest {

    private static final String SRC = "src/main/java/com/example/Widget.java";

    private static final String OWNER = "com.example.Widget";
    /** A member must name its containing type or the extractor mints nothing at all. */
    private static final Map<String, Object> MEMBER_FIELDS =
            Map.of(JavaArtifactFields.CONTAINING_TYPE, OWNER);

    private static Artifact artifact(String id, String kind, String qualifiedName,
            Map<String, Object> fields, Evidence evidence) {
        return new Artifact(id, kind, "core", qualifiedName.substring(qualifiedName.lastIndexOf('.') + 1),
                qualifiedName, "summary", "", SRC, fields, "java-source", "gen-1", List.of(evidence));
    }

    /** A member that names its file but located no line: {@code lineStart} is null. */
    private static Artifact unlocatedMember() {
        return artifact("java.method:" + OWNER + "#run()", "java.method", OWNER + "#run()",
                MEMBER_FIELDS,
                new Evidence("java-source", SRC, null, null, "", "file only", Confidence.HEURISTIC));
    }

    private static Artifact memberLocatedAt(int line) {
        return artifact("java.method:" + OWNER + "#run()", "java.method", OWNER + "#run()",
                MEMBER_FIELDS,
                new Evidence("java-source", SRC, line, line + 4, "", "located", Confidence.EXACT));
    }

    private static Artifact owner() {
        return artifact("java.class:" + OWNER, "java.class", OWNER, Map.of(),
                new Evidence("java-source", SRC, 3, 40, "", "located", Confidence.EXACT));
    }

    private static LinkContext context(List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("t", Path.of("/tmp/x"), List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "gen");
        return new LinkContext(profile, query -> null, artifacts, null);
    }

    private static List<Link> declaresLinks(List<Artifact> artifacts) {
        return new JavaDeclaresLinkExtractor().extract(context(artifacts));
    }

    private static List<Link> inheritanceLinks(List<Artifact> artifacts) {
        return new JavaInheritanceLinkExtractor().extract(context(artifacts));
    }

    /** A subtype declaring `extends com.example.Base`, with or without a located line. */
    private static Artifact subtype(boolean located) {
        Evidence e = located
                ? new Evidence("java-source", SRC, 12, 60, "", "located", Confidence.EXACT)
                : new Evidence("java-source", SRC, null, null, "", "file only", Confidence.HEURISTIC);
        return artifact("java.class:com.example.Sub", "java.class", "com.example.Sub",
                Map.of(JavaArtifactFields.SUPERCLASS, "com.example.Base"), e);
    }

    private static Artifact base() {
        return artifact("java.class:com.example.Base", "java.class", "com.example.Base", Map.of(),
                new Evidence("java-source", SRC, 2, 9, "", "located", Confidence.EXACT));
    }

    @Test
    @DisplayName("inheritance: an unlocated subtype yields FILE_LEVEL, never PARTIAL_LINE")
    void inheritanceOverAnUnlocatedSubtypeIsFileLevel() {
        // The second half of the C1 fix. The round-2 review caught that this class was NAMED for
        // JavaInheritanceLinkExtractor, and its javadoc described it, while every cell instantiated
        // only JavaDeclaresLinkExtractor — so three of the four corrected branches were guarded by
        // nothing but the roster's site COUNT, which cannot see which member a site declares.
        List<Link> links = inheritanceLinks(List.of(subtype(false), base()));

        assertThat(links).hasSize(1);
        Evidence evidence = links.getFirst().evidence().getFirst();
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
        assertThat(evidence.lineStart()).isEqualTo(1);
        assertThat(evidence.lineEnd()).isEqualTo(1);
    }

    @Test
    @DisplayName("inheritance diagnostic: an unlocated subtype with an UNRESOLVABLE supertype")
    void supertypeDiagnosticOverAnUnlocatedSubtypeIsFileLevel() {
        // Reaches emitSupertypeDiagnostic, a THIRD corrected site that the cells above do not touch:
        // they supply a resolvable base(), which mints an edge and never takes the honesty path.
        // Round 3 caught that 2 of the 4 corrected sites were still asserted by nothing but the
        // roster's site COUNT, which cannot see which member a site declares.
        LinkContext ctx = context(List.of(subtype(false)));
        new JavaInheritanceLinkExtractor().extract(ctx);

        assertThat(ctx.diagnostics())
                .as("an unresolvable supertype must take the honesty path")
                .hasSize(1);
        Evidence evidence = ctx.diagnostics().getFirst().evidence().getFirst();
        assertThat(evidence.precision())
                .as("the diagnostic's own evidence must not claim a located line either — a "
                        + "why-not that fabricates a position is the same defect wearing a "
                        + "different hat")
                .isEqualTo(EvidencePrecision.FILE_LEVEL);
        assertThat(evidence.lineStart()).isEqualTo(1);
    }

    @Test
    @DisplayName("inheritance diagnostic: a LOCATED subtype with an unresolvable supertype")
    void supertypeDiagnosticOverALocatedSubtypeStaysPartialLine() {
        LinkContext ctx = context(List.of(subtype(true)));
        new JavaInheritanceLinkExtractor().extract(ctx);

        assertThat(ctx.diagnostics()).hasSize(1);
        Evidence evidence = ctx.diagnostics().getFirst().evidence().getFirst();
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.PARTIAL_LINE);
        assertThat(evidence.lineStart()).isEqualTo(12);
    }

    /** An `@Override` method whose declaring type resolves but which overrides nothing. */
    private static Artifact overridingMethod(boolean located) {
        Evidence e = located
                ? new Evidence("java-source", SRC, 21, 30, "", "located", Confidence.EXACT)
                : new Evidence("java-source", SRC, null, null, "", "file only", Confidence.HEURISTIC);
        return artifact("java.method:com.example.Sub#run()", "java.method", "com.example.Sub#run()",
                Map.of(JavaArtifactFields.CONTAINING_TYPE, "com.example.Sub",
                        JavaArtifactFields.ANNOTATIONS, List.of("Override")), e);
    }

    private static Artifact plainSubtype() {
        return artifact("java.class:com.example.Sub", "java.class", "com.example.Sub", Map.of(),
                new Evidence("java-source", SRC, 5, 40, "", "located", Confidence.EXACT));
    }

    @Test
    @DisplayName("override diagnostic: an unlocated method yields FILE_LEVEL, never PARTIAL_LINE")
    void overrideDiagnosticOverAnUnlocatedMethodIsFileLevel() {
        // The FOURTH and last corrected site, emitOverrideDiagnostic. Round 3's record claimed this
        // branch was unreachable by any test; round 4 measured that the method is in fact already
        // reached by JavaInheritanceLinkExtractorEdgeTest — what was missing was any assertion on
        // its PRECISION. Covered means executed, not checked; the two are routinely confused, and
        // this feature has now been bitten by that confusion at both ends.
        LinkContext ctx = context(List.of(plainSubtype(), overridingMethod(false)));
        new JavaInheritanceLinkExtractor().extract(ctx);

        assertThat(ctx.diagnostics()).hasSize(1);
        Evidence evidence = ctx.diagnostics().getFirst().evidence().getFirst();
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
        assertThat(evidence.lineStart()).isEqualTo(1);
    }

    @Test
    @DisplayName("override diagnostic: a located method keeps PARTIAL_LINE at its own line")
    void overrideDiagnosticOverALocatedMethodStaysPartialLine() {
        LinkContext ctx = context(List.of(plainSubtype(), overridingMethod(true)));
        new JavaInheritanceLinkExtractor().extract(ctx);

        assertThat(ctx.diagnostics()).hasSize(1);
        Evidence evidence = ctx.diagnostics().getFirst().evidence().getFirst();
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.PARTIAL_LINE);
        assertThat(evidence.lineStart()).isEqualTo(21);
    }

    @Test
    @DisplayName("inheritance: a located subtype still yields PARTIAL_LINE at its own line")
    void inheritanceOverALocatedSubtypeStaysPartialLine() {
        List<Link> links = inheritanceLinks(List.of(subtype(true), base()));

        assertThat(links).hasSize(1);
        Evidence evidence = links.getFirst().evidence().getFirst();
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.PARTIAL_LINE);
        assertThat(evidence.lineStart())
                .as("a located subtype keeps its own starting line, unchanged by this feature")
                .isEqualTo(12);
    }

    @Test
    @DisplayName("declares: an unlocated member yields FILE_LEVEL, never PARTIAL_LINE")
    void declaresOverAnUnlocatedMemberIsFileLevel() {
        List<Link> links = declaresLinks(List.of(
                owner(), unlocatedMember()));

        assertThat(links).hasSize(1);
        Evidence evidence = links.getFirst().evidence().getFirst();
        assertThat(evidence.precision())
                .as("the line is a placeholder nobody located; PARTIAL_LINE would claim a nearest "
                        + "line was found, which is the fabrication FR-006 removes")
                .isEqualTo(EvidencePrecision.FILE_LEVEL);
        assertThat(evidence.lineStart())
                .as("the served span must not move: the placeholder is emitted unchanged")
                .isEqualTo(1);
        assertThat(evidence.lineEnd()).isEqualTo(1);
    }

    @Test
    @DisplayName("declares: a located member still yields PARTIAL_LINE — the pair discriminates")
    void declaresOverALocatedMemberStaysPartialLine() {
        // Both halves are required. Without this one the fix could have been "always FILE_LEVEL",
        // which destroys the located claim instead of correcting the fabricated one.
        List<Link> links = declaresLinks(List.of(
                owner(), memberLocatedAt(17)));

        assertThat(links).hasSize(1);
        Evidence evidence = links.getFirst().evidence().getFirst();
        assertThat(evidence.precision()).isEqualTo(EvidencePrecision.PARTIAL_LINE);
        assertThat(evidence.lineStart())
                .as("a located member keeps its own starting line, unchanged by this feature")
                .isEqualTo(17);
    }

    @Test
    @DisplayName("a located line 1 and an unlocated placeholder 1 are now distinguishable")
    void lineOneLocatedAndLineOnePlaceholderDiffer() {
        // The whole point of the feature, at the site that most recently got it wrong: identical
        // integers, opposite meanings. Before the fix both read (1, 1, PARTIAL_LINE).
        Evidence genuine = declaresLinks(List.of(
                owner(), memberLocatedAt(1)))
                .getFirst().evidence().getFirst();
        Evidence fabricated = declaresLinks(List.of(
                owner(), unlocatedMember()))
                .getFirst().evidence().getFirst();

        assertThat(genuine.lineStart()).isEqualTo(fabricated.lineStart()).isEqualTo(1);
        assertThat(genuine.lineEnd()).isEqualTo(fabricated.lineEnd()).isEqualTo(1);
        assertThat(genuine.precision())
                .as("identical coordinates, and only the declared member separates a real line 1 "
                        + "from a placeholder")
                .isNotEqualTo(fabricated.precision());
        assertThat(genuine.precision()).isEqualTo(EvidencePrecision.PARTIAL_LINE);
        assertThat(fabricated.precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
    }
}
