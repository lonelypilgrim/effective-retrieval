package io.effective.retrieval.core.runtime.validate;

import static io.effective.retrieval.core.runtime.validate.ValidateRefactoringTypeReferenceIdentityTest.typeReference;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 493 (T007, FR-001-FR-004, TQ-002/TQ-003): every branch of the {@code java.type-reference} domain on
 * hand-built snapshots, with whole finding lists asserted.
 */
class ValidateRefactoringTypeReferenceDomainTest {

    private static final String T = "java.class:p.Target";
    private static final String NOTE = "the dependent names this type in its source (an import, a qualified name, "
            + "a simple name or a supertype clause); the change does not compile until that reference is updated.";
    private static final String FIX = "update the dependent's reference to the type (import, qualified name or "
            + "supertype clause) in the same change.";

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    private static ValidateRefactoringFixtures.Builder base() {
        return ValidateRefactoringFixtures.builder()
                .add(T, "java.class", "Target", "src/main/java/p/Target.java")
                .add("java.class:q.A", "java.class", "A", "src/main/java/q/A.java")
                .add("java.class:q.B", "java.class", "B", "src/main/java/q/B.java")
                .add("java.class:q.C", "java.class", "C", "src/main/java/q/C.java")
                .add("java.interface:q.I", "java.interface", "I", "src/main/java/q/I.java");
    }

    private static Finding finding(Severity severity, String confidence, String dependent, String kind,
                                   String linkType, String path, Integer line) {
        return new Finding(Domains.JAVA_TYPE_REFERENCE, severity, confidence, dependent, kind, linkType, List.of(),
                path == null ? null : new Finding.Evidence(path, line, line), NOTE, FIX);
    }

    private static Link inheritance(String source, String target, String type, Confidence confidence, String id) {
        Evidence ev = new Evidence("test", "src/main/java/" + source.substring(source.indexOf(':') + 1)
                .replace('.', '/') + ".java", 3, 3, "extends", "fixture", confidence);
        return new Link(id, source, target, type, confidence, "fixture-link", Map.of(), "test",
                ValidateRefactoringFixtures.GEN, List.of(ev));
    }

    private List<Finding> domain(GraphSnapshot snapshot, String subject, ChangeType change, String newPath,
                                 boolean includeInferred) {
        return readModel.validate(snapshot, subject, change, null, null, newPath, includeInferred).findings()
                .stream().filter(f -> Domains.JAVA_TYPE_REFERENCE.equals(f.domain())).toList();
    }

    @Test
    void confidenceDecidesTheBandOnEveryTypeChange() {
        GraphSnapshot g = base()
                .rawLink(typeReference("java.class:q.A", T, Confidence.EXACT, false))
                .rawLink(typeReference("java.class:q.B", T, Confidence.INFERRED, false))
                .rawLink(inheritance("java.class:q.C", T, "extends", Confidence.HEURISTIC, "extends:C->T"))
                .build();
        List<Finding> expected = List.of(
                finding(Severity.BREAKING, "EXACT", "java.class:q.A", "java.class", "references_type",
                        "src/main/java/q/A.java", 7),
                finding(Severity.REVIEW, "INFERRED", "java.class:q.B", "java.class", "references_type",
                        "src/main/java/q/B.java", 7),
                finding(Severity.REVIEW, "HEURISTIC", "java.class:q.C", "java.class", "extends",
                        "src/main/java/q/C.java", 3));
        assertThat(domain(g, T, ChangeType.RENAME, null, true)).containsExactlyElementsOf(expected);
        assertThat(domain(g, T, ChangeType.DELETE, null, true)).containsExactlyElementsOf(expected);
        assertThat(domain(g, T, ChangeType.MOVE, "r.Target", true)).containsExactlyElementsOf(expected);
        assertThat(domain(g, T, ChangeType.MOVE, null, true)).containsExactlyElementsOf(expected);
        assertThat(readModel.validate(g, T, ChangeType.RENAME, null, null, null, true).overall())
                .isEqualTo(Severity.BREAKING);

        // includeInferred=false keeps only the EXACT source.
        assertThat(domain(g, T, ChangeType.RENAME, null, false)).containsExactly(expected.get(0));
    }

    @Test
    void anInferredOnlyDependentIsReviewNotBreaking() {
        GraphSnapshot g = base().rawLink(typeReference("java.class:q.B", T, Confidence.INFERRED, false)).build();
        ValidationResult r = readModel.validate(g, T, ChangeType.DELETE, null, null, null, true);
        assertThat(r.overall()).isEqualTo(Severity.REVIEW);
        assertThat(domain(g, T, ChangeType.DELETE, null, false)).isEmpty();
        assertThat(readModel.validate(g, T, ChangeType.DELETE, null, null, null, false).overall())
                .isEqualTo(Severity.SAFE);
    }

    /**
     * Research R12: a type reference is any link carrying a non-empty {@code sites} facet whose {@code defaultWalk}
     * is not {@code exclude}. Core never reads the producer's link type or its plugin-private {@code importOnly}.
     */
    @Test
    void excludedFacetLinksAreNotFindings() {
        Map<String, Object> excludeOnly = new LinkedHashMap<>(typeReference("java.class:q.B", T, Confidence.EXACT,
                false).fields());
        excludeOnly.put("defaultWalk", "exclude");
        Link b = typeReference("java.class:q.B", T, Confidence.EXACT, false);
        GraphSnapshot g = base()
                .rawLink(typeReference("java.class:q.A", T, Confidence.EXACT, true))
                .rawLink(withFields(b, excludeOnly))
                .build();
        assertThat(domain(g, T, ChangeType.RENAME, null, true)).isEmpty();
    }

    /** The plugin's own import-only flag is not core's to read: only {@code defaultWalk: exclude} excludes. */
    @Test
    void thePluginsImportOnlyFlagAloneDoesNotExclude() {
        Link c = typeReference("java.class:q.C", T, Confidence.EXACT, false);
        Map<String, Object> importOnlyLeaf = new LinkedHashMap<>(c.fields());
        importOnlyLeaf.put("importOnly", true);
        GraphSnapshot g = base().rawLink(withFields(c, importOnlyLeaf)).build();
        assertThat(domain(g, T, ChangeType.RENAME, null, true)).containsExactly(
                finding(Severity.BREAKING, "EXACT", "java.class:q.C", "java.class", "references_type",
                        "src/main/java/q/C.java", 7));
    }

    /** The facet, not the type name, makes a type reference: any plugin's link carrying {@code sites} counts. */
    @Test
    void anyLinkTypeCarryingTheSitesFacetIsAFinding() {
        Link a = typeReference("java.class:q.A", T, Confidence.EXACT, false);
        Link uses = new Link("x.uses:A->T", a.sourceId(), a.targetId(), "x.uses", a.confidence(), a.reason(),
                a.fields(), a.producer(), a.generationId(), a.evidence());
        GraphSnapshot g = base().rawLink(uses).build();
        assertThat(domain(g, T, ChangeType.RENAME, null, true)).containsExactly(
                finding(Severity.BREAKING, "EXACT", "java.class:q.A", "java.class", "x.uses",
                        "src/main/java/q/A.java", 7));
    }

    /** A link of the producer's type without the facet (no sites, or an empty list) is not a type reference. */
    @Test
    void aLinkWithoutANonEmptySitesFacetIsNotAFinding() {
        Link b = typeReference("java.class:q.B", T, Confidence.EXACT, false);
        Map<String, Object> emptySites = new LinkedHashMap<>(b.fields());
        emptySites.put("sites", List.of());
        Map<String, Object> scalarSites = new LinkedHashMap<>(b.fields());
        scalarSites.put("sites", "field");
        GraphSnapshot g = base()
                .rawLink(withFields(b, Map.of()))
                .rawLink(withFields(typeReference("java.class:q.A", T, Confidence.EXACT, false), emptySites))
                .rawLink(withFields(typeReference("java.class:q.C", T, Confidence.EXACT, false), scalarSites))
                .build();
        assertThat(domain(g, T, ChangeType.RENAME, null, true)).isEmpty();
    }

    private static Link withFields(Link l, Map<String, Object> fields) {
        return new Link(l.id(), l.sourceId(), l.targetId(), l.type(), l.confidence(), l.reason(), fields,
                l.producer(), l.generationId(), l.evidence());
    }

    @Test
    void supertypeClausesAreFindings() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.interface:p.Api", "java.interface", "Api", "src/main/java/p/Api.java")
                .add("java.class:q.A", "java.class", "A", "src/main/java/q/A.java")
                .add("java.interface:q.I", "java.interface", "I", "src/main/java/q/I.java")
                .rawLink(inheritance("java.class:q.A", "java.interface:p.Api", "implements", Confidence.EXACT,
                        "implements:A->Api"))
                .rawLink(inheritance("java.interface:q.I", "java.interface:p.Api", "extends", Confidence.INFERRED,
                        "extends:I->Api"))
                .build();
        // An interface subject routes to the same cells as a class (pre-impl gate r1).
        assertThat(domain(g, "java.interface:p.Api", ChangeType.RENAME, null, true)).containsExactly(
                finding(Severity.BREAKING, "EXACT", "java.class:q.A", "java.class", "implements",
                        "src/main/java/q/A.java", 3),
                finding(Severity.REVIEW, "INFERRED", "java.interface:q.I", "java.interface", "extends",
                        "src/main/java/q/I.java", 3));
    }

    @Test
    void oneFindingPerSourceChosenByConfidenceThenTypeThenId() {
        // The supertype links' ids sort AFTER the reference's ("references_type:..."), and A's implements id sorts
        // before its extends id, so only the type rank (extends, implements, references_type) chooses A's and B's.
        Link aRef = typeReference("java.class:q.A", T, Confidence.EXACT, false);
        Link aExt = inheritance("java.class:q.A", T, "extends", Confidence.EXACT, "zz-extends:A->T");
        Link aImpl = inheritance("java.class:q.A", T, "implements", Confidence.EXACT, "zy-implements:A->T");
        Link bRef = typeReference("java.class:q.B", T, Confidence.EXACT, false);
        Link bImpl = inheritance("java.class:q.B", T, "implements", Confidence.EXACT, "zz-implements:B->T");
        Link cRef = typeReference("java.class:q.C", T, Confidence.EXACT, false);
        Link cExt = inheritance("java.class:q.C", T, "extends", Confidence.INFERRED, "extends:C->T");
        Link iRef1 = withId(typeReference("java.interface:q.I", T, Confidence.EXACT, false), "rt:2");
        Link iRef0 = withPath(withId(typeReference("java.interface:q.I", T, Confidence.EXACT, false), "rt:1"),
                "src/main/java/q/I0.java");
        // The store merges links that share (source, target, type), so the id tie-break is reachable only through
        // a snapshot that serves both: the test serves I's two links after A, B and C's.
        GraphSnapshot stored = base().rawLink(aRef).rawLink(aImpl).rawLink(aExt).rawLink(bImpl).rawLink(bRef).rawLink(cExt)
                .rawLink(cRef).build();
        GraphSnapshot g = new ExtraIncoming(stored, T, List.of(iRef1, iRef0));
        assertThat(domain(g, T, ChangeType.RENAME, null, true)).containsExactly(
                finding(Severity.BREAKING, "EXACT", "java.class:q.A", "java.class", "extends",
                        "src/main/java/q/A.java", 3),
                finding(Severity.BREAKING, "EXACT", "java.class:q.B", "java.class", "implements",
                        "src/main/java/q/B.java", 3),
                // confidence first: the EXACT reference outranks the INFERRED supertype clause.
                finding(Severity.BREAKING, "EXACT", "java.class:q.C", "java.class", "references_type",
                        "src/main/java/q/C.java", 7),
                // same confidence and type: the smaller link id.
                finding(Severity.BREAKING, "EXACT", "java.interface:q.I", "java.interface", "references_type",
                        "src/main/java/q/I0.java", 7));

        // includeInferred=false: C's chosen link is its EXACT reference, so C is kept.
        assertThat(domain(g, T, ChangeType.RENAME, null, false)).extracting(Finding::dependentId)
                .containsExactly("java.class:q.A", "java.class:q.B", "java.class:q.C", "java.interface:q.I");
    }

    @Test
    void anExactSupertypeOutranksAnInferredReferenceWithoutInferred() {
        GraphSnapshot g = base()
                .rawLink(typeReference("java.class:q.A", T, Confidence.INFERRED, false))
                .rawLink(inheritance("java.class:q.A", T, "extends", Confidence.EXACT, "extends:A->T"))
                .build();
        assertThat(domain(g, T, ChangeType.DELETE, null, false)).containsExactly(
                finding(Severity.BREAKING, "EXACT", "java.class:q.A", "java.class", "extends",
                        "src/main/java/q/A.java", 3));
    }

    private static Link withId(Link l, String id) {
        return new Link(id, l.sourceId(), l.targetId(), l.type(), l.confidence(), l.reason(), l.fields(),
                l.producer(), l.generationId(), l.evidence());
    }

    private static Link withPath(Link l, String path) {
        Evidence e = l.evidence().get(0);
        return new Link(l.id(), l.sourceId(), l.targetId(), l.type(), l.confidence(), l.reason(), l.fields(),
                l.producer(), l.generationId(), List.of(new Evidence(e.producer(), path, e.lineStart(), e.lineEnd(),
                        e.snippet(), e.reason(), e.confidence(), e.precision())));
    }

    /** A snapshot serving extra incoming links for one id, every other read delegated. */
    private record ExtraIncoming(GraphSnapshot delegate, String id, List<Link> extra) implements GraphSnapshot {
        @Override public String schemaVersion() { return delegate.schemaVersion(); }
        @Override public String artifactGenerationId() { return delegate.artifactGenerationId(); }
        @Override public String graphGenerationId() { return delegate.graphGenerationId(); }
        @Override public long artifactCount() { return delegate.artifactCount(); }
        @Override public long linkCount() { return delegate.linkCount() + extra.size(); }
        @Override public boolean holdsLinkField(String key) { return delegate.holdsLinkField(key); }
        @Override public java.util.Optional<io.effective.retrieval.core.api.model.Artifact> artifact(String a) {
            return delegate.artifact(a);
        }
        @Override public boolean exists(String a) { return delegate.exists(a); }
        @Override public Iterable<io.effective.retrieval.core.api.model.Artifact> artifacts() {
            return delegate.artifacts();
        }
        @Override public Iterable<String> neighborsOut(String a) { return delegate.neighborsOut(a); }
        @Override public Iterable<String> neighborsIn(String a) { return delegate.neighborsIn(a); }
        @Override public Iterable<Link> linksFrom(String a) { return delegate.linksFrom(a); }
        @Override public Iterable<Link> linksTo(String a) {
            List<Link> links = new java.util.ArrayList<>();
            delegate.linksTo(a).forEach(links::add);
            if (id.equals(a)) {
                links.addAll(extra);
            }
            return links;
        }
        @Override public Iterable<Link> linksUnboundedScan() { throw new AssertionError("unbounded scan"); }
    }

    @Test
    void sourcesInsideTheSubjectsOwnTreeAreNotDependents() {
        // Diff gate r1: `class Target { static class Leaf extends Target {} }` stores an extends link (the inheritance
        // extractor has no own-tree rule), but Leaf moves and renames with Target in one file. A type whose name
        // only starts with the subject's (TargetX) is outside the tree.
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:p.Target", "java.class", "p.Target", "src/main/java/p/Target.java")
                .add("java.class:p.Target.Leaf", "java.class", "p.Target.Leaf", "src/main/java/p/Target.java")
                .add("java.class:p.Target.Inner", "java.class", "p.Target.Inner", "src/main/java/p/Target.java")
                .add("java.class:p.Target.Other", "java.class", "p.Target.Other", "src/main/java/p/Target.java")
                .add("java.class:p.TargetX", "java.class", "p.TargetX", "src/main/java/p/TargetX.java")
                .add("java.class:q.A", "java.class", "q.A", "src/main/java/q/A.java")
                .rawLink(inheritance("java.class:p.Target.Leaf", "java.class:p.Target", "extends", Confidence.EXACT,
                        "extends:Leaf->Target"))
                .rawLink(inheritance("java.class:p.TargetX", "java.class:p.Target", "extends", Confidence.EXACT,
                        "extends:TargetX->Target"))
                .rawLink(typeReference("java.class:q.A", "java.class:p.Target", Confidence.EXACT, false))
                // A nested subject: its sibling and its top-level type are the same tree.
                .rawLink(inheritance("java.class:p.Target.Other", "java.class:p.Target.Inner", "extends",
                        Confidence.EXACT, "extends:Other->Inner"))
                .rawLink(typeReference("java.class:p.Target", "java.class:p.Target.Inner", Confidence.EXACT, false))
                .rawLink(typeReference("java.class:q.A", "java.class:p.Target.Inner", Confidence.EXACT, false))
                .build();
        for (ChangeType change : List.of(ChangeType.RENAME, ChangeType.DELETE, ChangeType.MOVE)) {
            assertThat(domain(g, "java.class:p.Target", change, change == ChangeType.MOVE ? "r.Target" : null, true))
                    .extracting(Finding::dependentId).containsExactly("java.class:p.TargetX", "java.class:q.A");
        }
        assertThat(domain(g, "java.class:p.Target.Inner", ChangeType.RENAME, null, true))
                .extracting(Finding::dependentId).containsExactly("java.class:q.A");
    }

    @Test
    void aManualLinkRanksAndPromotesWithExact() {
        // The choice and the includeInferred filter rank MANUAL with EXACT (Finding.confidenceRank); so does the
        // BREAKING promotion, or a MANUAL supertype would outrank an EXACT reference and demote it to REVIEW.
        GraphSnapshot g = base()
                .rawLink(inheritance("java.class:q.A", T, "extends", Confidence.MANUAL, "zz-extends:A->T"))
                .rawLink(typeReference("java.class:q.B", T, Confidence.EXACT, false))
                .rawLink(inheritance("java.class:q.B", T, "extends", Confidence.MANUAL, "zz-extends:B->T"))
                .build();
        List<Finding> expected = List.of(
                finding(Severity.BREAKING, "MANUAL", "java.class:q.A", "java.class", "extends",
                        "src/main/java/q/A.java", 3),
                finding(Severity.BREAKING, "MANUAL", "java.class:q.B", "java.class", "extends",
                        "src/main/java/q/B.java", 3));
        assertThat(domain(g, T, ChangeType.RENAME, null, true)).containsExactlyElementsOf(expected);
        assertThat(domain(g, T, ChangeType.RENAME, null, false)).containsExactlyElementsOf(expected);
    }

    @Test
    void aSelfSourceIsSkipped() {
        GraphSnapshot g = base()
                .rawLink(inheritance(T, T, "extends", Confidence.EXACT, "extends:T->T"))
                .rawLink(typeReference("java.class:q.A", T, Confidence.EXACT, false))
                .build();
        assertThat(domain(g, T, ChangeType.RENAME, null, true)).extracting(Finding::dependentId)
                .containsExactly("java.class:q.A");
    }

    @Test
    void theDomainIsCappedWithTheOverflowCounters() {
        ValidateRefactoringFixtures.Builder b = base();
        for (int i = 0; i < 51; i++) {
            String id = String.format("java.class:d.D%02d", i);
            b.add(id, "java.class", "D" + i, "src/main/java/d/D" + i + ".java");
            b.rawLink(typeReference(id, T, Confidence.EXACT, false));
        }
        ValidationResult r = readModel.validate(b.build(), T, ChangeType.RENAME, null, null, null, true);
        List<Finding> kept = r.findings().stream().filter(f -> Domains.JAVA_TYPE_REFERENCE.equals(f.domain()))
                .toList();
        assertThat(kept).hasSize(50);
        assertThat(kept.get(49).dependentId()).isEqualTo("java.class:d.D49");
        assertThat(r.findingsTruncated()).isTrue();
        assertThat(r.omittedCount()).isEqualTo(1);
        assertThat(r.followupHandle()).isEqualTo("java.type-reference@after=java.class:d.D49");
    }

    @Test
    void aLinkWithoutEvidenceIsListedInMissingEvidence() {
        Link l = typeReference("java.class:q.A", T, Confidence.EXACT, false);
        GraphSnapshot g = base().rawLink(withPath(l, "")).build();
        ValidationResult r = readModel.validate(g, T, ChangeType.DELETE, null, null, null, true);
        assertThat(domain(g, T, ChangeType.DELETE, null, true)).containsExactly(
                finding(Severity.BREAKING, "EXACT", "java.class:q.A", "java.class", "references_type", null, null));
        assertThat(r.missingEvidence()).containsExactly("java.class:q.A");
    }

    @Test
    void aSameFqnMoveListsNothing() {
        GraphSnapshot g = base().rawLink(typeReference("java.class:q.A", T, Confidence.EXACT, false)).build();
        ValidationResult r = readModel.validate(g, T, ChangeType.MOVE, null, null, "p.Target", true);
        assertThat(r.findings()).isEmpty();
        assertThat(r.overall()).isEqualTo(Severity.SAFE);
    }

    @Test
    void otherSubjectKindsDoNotReadTheDomain() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.method:p.T#m()", "java.method", "m", "src/main/java/p/T.java")
                .add("jpa.entity:p.E", "jpa.entity", "E", "src/main/java/p/E.java")
                .add("spring.bean:b", "spring.bean", "b", "spring/applicationContext.xml")
                .add("java.class:q.A", "java.class", "A", "src/main/java/q/A.java")
                .rawLink(typeReference("java.class:q.A", "java.method:p.T#m()", Confidence.EXACT, false))
                .rawLink(typeReference("java.class:q.A", "jpa.entity:p.E", Confidence.EXACT, false))
                .rawLink(typeReference("java.class:q.A", "spring.bean:b", Confidence.EXACT, false))
                .rawLink(inheritance("java.class:q.A", "jpa.entity:p.E", "extends", Confidence.EXACT, "x"))
                .build();
        for (String subject : List.of("java.method:p.T#m()", "jpa.entity:p.E", "spring.bean:b")) {
            for (ChangeType change : List.of(ChangeType.RENAME, ChangeType.DELETE)) {
                assertThat(readModel.validate(g, subject, change, null, null, null, true).findings())
                        .as(subject + " " + change).isEmpty();
            }
        }
    }

    @Test
    void otherIncomingLinkTypesAreNotTypeReferences() {
        GraphSnapshot g = base()
                .link("java.class:q.A", T, "calls", Confidence.EXACT)
                .link("java.class:q.B", T, "overrides", Confidence.EXACT)
                .build();
        assertThat(domain(g, T, ChangeType.RENAME, null, true)).isEmpty();
    }
}
