package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 346 — the census must be cut exactly the way production will be cut (spec TQ-008d, TQ-008e).
 *
 * <p>The spec gate flagged a census/production cut mismatch <b>twice</b>, on two different paths, so
 * this is not a formality: <b>a census that over-counts its own fix cannot be its oracle</b>. These
 * fixtures need no corpus, so the guarantee is checked on every build even though the corpus run is
 * manual.
 */
class NestedResolutionCensusTest {

    @TempDir
    Path projectRoot;

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    /**
     * Classify with a baseline that resolves nothing, so every reference is bucketed by the NEW rule.
     *
     * <p>The census's "before" oracle is perishable — it was the pre-346 resolver, and that no longer
     * exists. What these tests must protect is the thing that outlives it: <b>the classifier cuts its
     * buckets exactly the way production cuts its reachability</b> (TQ-008d, TQ-008e). A refuse-all
     * baseline isolates that question from the vanished one.
     */
    private List<NestedResolutionCensus.Reference> classify() {
        return classify(NestedResolutionCensus.Baseline.refusesEverything());
    }

    private List<NestedResolutionCensus.Reference> classify(NestedResolutionCensus.Baseline baseline) {
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(projectRoot);
        return new NestedResolutionCensus("fixture", artifacts, baseline).classify();
    }

    private NestedResolutionCensus.Reference reference(String declaringFqn) {
        return reference(classify(), declaringFqn);
    }

    private static NestedResolutionCensus.Reference reference(
            List<NestedResolutionCensus.Reference> references, String declaringFqn) {
        return references.stream()
                .filter(r -> declaringFqn.equals(r.declaringFqn()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no reference written by " + declaringFqn
                        + "; got " + references));
    }

    // ---- TQ-008d: own-member refusals are NOT the fix's population --------------------------------

    /**
     * {@code Foo extends Inner} where the only candidate is {@code Foo}'s own member. The fix
     * deliberately leaves this refused (FR-006a), so counting it as enclosing-scope recall would
     * inflate the bucket that gates User Story 3 — and, because SC-004 requires the resolve count to
     * rise by exactly that bucket, would fail a correct User Story 2.
     */
    @Test
    void ownMemberRefusalIsCountedAsAnUnchangedRefusalNotAsRecall() throws IOException {
        write("src/main/java/com/acme/Foo.java", """
                package com.acme;
                public class Foo extends Inner {
                    public static class Inner {}
                }
                """);

        NestedResolutionCensus.Reference reference = reference("com.acme.Foo");

        assertThat(reference.bucket()).isEqualTo(NestedResolutionCensus.OWN_MEMBER);
        assertThat(reference.newTargetId()).isNull();
        assertThat(reference.isRetarget()).isFalse();
    }

    /**
     * {@code Foo extends Bar} with both a package-level {@code Bar} and a nested {@code Foo.Bar}
     * resolves today, correctly, to the package-level one — and must keep doing so. FR-006a forbids
     * that rebind, so listing it as a retarget would enumerate a change the feature does not make.
     */
    @Test
    void ownMemberCompetitorNeverAppearsInTheRetargetEnumeration() throws IOException {
        write("src/main/java/com/acme/Bar.java", "package com.acme;\npublic class Bar {}\n");
        write("src/main/java/com/acme/Foo.java", """
                package com.acme;
                public class Foo extends Bar {
                    public static class Bar {}
                }
                """);

        // Baseline: the package-level bind, which is what the pre-346 resolver produced here and what
        // the shipped resolver still produces. FR-006a forbids rebinding it to the nested homonym.
        NestedResolutionCensus.Reference reference = reference(
                classify((declaring, written) -> findType("com.acme.Bar")),
                "com.acme.Foo");

        assertThat(reference.bucket()).isEqualTo(NestedResolutionCensus.RESOLVED_TODAY);
        assertThat(reference.oldTargetId()).isEqualTo("java.class:com.acme.Bar");
        assertThat(reference.newTargetId()).isEqualTo("java.class:com.acme.Bar");
        assertThat(reference.isRetarget()).isFalse();
    }

    private Artifact findType(String qualifiedName) {
        return new JavaSourceArtifactExtractor().extract(projectRoot).stream()
                .filter(a -> qualifiedName.equals(a.qualifiedName()) && a.kind().startsWith("java.class"))
                .findFirst().orElseThrow();
    }

    // ---- the retarget the feature DOES make -------------------------------------------------------

    @Test
    void theFalseBindIsEnumeratedAsARetargetWithBothTargetsNamed() throws IOException {
        write("src/main/java/com/acme/BookBean.java", "package com.acme;\npublic class BookBean {}\n");
        write("src/main/java/com/acme/BookStore.java", """
                package com.acme;
                public class BookStore {
                    public static class BookBean {}
                    public static class BookBeanExtended extends BookBean {}
                }
                """);

        // The pre-346 resolver bound the top-level homonym; that is supplied as the baseline, because
        // the rule that produced it no longer exists in the tree. What is under test is that the census
        // NAMES both ends of a target change rather than merely counting one.
        NestedResolutionCensus.Reference reference = reference(
                classify((declaring, written) -> findType("com.acme.BookBean")),
                "com.acme.BookStore.BookBeanExtended");

        assertThat(reference.isRetarget()).isTrue();
        assertThat(reference.oldTargetId()).isEqualTo("java.class:com.acme.BookBean");
        assertThat(reference.newTargetId()).isEqualTo("java.class:com.acme.BookStore.BookBean");
    }

    // ---- TQ-008e: the dotted cut uses the POST-fix relation, not today's --------------------------

    /**
     * The leading segment {@code Mid} is itself nested and is neither same-package nor imported, so
     * today's rule cannot reach it and would count this reference as non-recoverable — under-counting
     * exactly the split that gates User Story 4. Cut by the post-FR-006 relation it is recoverable.
     */
    @Test
    void dottedNameWithANestedLeadingSegmentIsRecoverableUnderTheNewRule() throws IOException {
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Mid {
                        public static class Inner {}
                    }
                    public static class Writer extends Mid.Inner {}
                }
                """);

        NestedResolutionCensus.Reference reference = reference("com.acme.Outer.Writer");

        assertThat(reference.bucket()).isEqualTo(NestedResolutionCensus.DOTTED_RECOVERABLE);
        assertThat(reference.oldTargetId()).isNull();
        assertThat(reference.newTargetId()).isEqualTo("java.class:com.acme.Outer.Mid.Inner");
    }

    /** A genuinely external dotted name is the control split, and it dominates in real corpora. */
    @Test
    void genuinelyExternalDottedNameIsNonRecoverable() throws IOException {
        write("src/main/java/com/acme/Writer.java",
                "package com.acme;\npublic class Writer extends java.util.ArrayList {}\n");

        NestedResolutionCensus.Reference reference = reference("com.acme.Writer");

        assertThat(reference.bucket()).isEqualTo(NestedResolutionCensus.DOTTED_NON_RECOVERABLE);
        assertThat(reference.newTargetId()).isNull();
    }

    // ---- AS2 precedence: enclosing-scope outranks today's ambiguity -------------------------------

    /**
     * The writer is lexically enclosed AND the name is genuinely ambiguous today: two top-level
     * homonyms are explicitly imported, so today's rule finds two reachable candidates and refuses.
     * The nested sibling is nearer, so the fix decides it — and it must be filed under
     * {@code enclosing-scope}, not {@code ambiguous}, or the bucket the User Story 3 bar reads shrinks.
     *
     * <p>A same-package top-level homonym would <b>not</b> exercise this: only one of the two is
     * reachable today, so that reference resolves (wrongly) rather than refusing, and it is a
     * retarget instead — which is what {@link #theFalseBindIsEnumeratedAsARetargetWithBothTargetsNamed}
     * covers.
     */
    @Test
    void aReferenceThatIsBothEnclosedAndAmbiguousTodayCountsAsEnclosingScope() throws IOException {
        write("src/main/java/com/one/Thing.java", "package com.one;\npublic class Thing {}\n");
        write("src/main/java/com/two/Thing.java", "package com.two;\npublic class Thing {}\n");
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                import com.one.Thing;
                import com.two.Thing;
                public class Outer {
                    public static class Thing {}
                    public static class Writer extends Thing {}
                }
                """);

        NestedResolutionCensus.Reference reference = reference("com.acme.Outer.Writer");

        assertThat(reference.bucket()).isEqualTo(NestedResolutionCensus.ENCLOSING_SCOPE);
        assertThat(reference.oldTargetId()).isNull();
        assertThat(reference.newTargetId()).isEqualTo("java.class:com.acme.Outer.Thing");
    }

    // ---- inherited-member vs undecidable ----------------------------------------------------------

    /**
     * A member type inherited from a supertype is legal Java that the fix deliberately does not
     * implement. It must be classified, not recovered — and it must not be confused with a name
     * nothing can decide.
     */
    @Test
    void memberTypeInheritedFromASupertypeIsClassifiedNotRecovered() throws IOException {
        write("src/main/java/com/acme/Base.java", """
                package com.acme;
                public class Base {
                    public static class Shared {}
                }
                """);
        write("src/main/java/com/acme/Sub.java", """
                package com.acme;
                public class Sub extends Base {
                    public static class Child extends Shared {}
                }
                """);

        NestedResolutionCensus.Reference reference = reference("com.acme.Sub.Child");

        assertThat(reference.bucket()).isEqualTo(NestedResolutionCensus.INHERITED_MEMBER);
        assertThat(reference.newTargetId()).isNull();
    }

    @Test
    void aNameWithNoProjectCandidateAtAllIsItsOwnBucket() throws IOException {
        write("src/main/java/com/acme/Writer.java",
                "package com.acme;\npublic class Writer extends Nowhere {}\n");

        assertThat(reference("com.acme.Writer").bucket())
                .isEqualTo(NestedResolutionCensus.NO_CANDIDATE);
    }

    // ---- reconciliation ---------------------------------------------------------------------------

    /**
     * Buckets are disjoint, total, and drawn from the DECLARED closed set — with the expected count in
     * each one for a fixture whose four references are known.
     *
     * <p>An earlier version asserted only that the tally summed to the reference count, which
     * {@code tally()} makes true by construction whatever it counts. The diff gate caught it. The sum
     * is still asserted, because it is what the census report's reconciliation line depends on, but it
     * is no longer the only thing asserted.
     */
    @Test
    void everyReferenceLandsInExactlyOneDeclaredBucketWithTheExpectedCounts() throws IOException {
        write("src/main/java/com/acme/Bar.java", "package com.acme;\npublic class Bar {}\n");
        write("src/main/java/com/acme/Outer.java", """
                package com.acme;
                public class Outer {
                    public static class Inner {}
                    public static class Writer extends Inner {}
                    public static class Plain extends Bar {}
                    public static class Missing extends Nowhere {}
                }
                """);

        List<NestedResolutionCensus.Reference> references = classify();
        java.util.Map<String, Integer> tally = NestedResolutionCensus.tally(references);

        assertThat(references).hasSize(3);
        assertThat(tally).containsEntry(NestedResolutionCensus.ENCLOSING_SCOPE, 1)
                .containsEntry(NestedResolutionCensus.UNDECIDABLE, 1)
                .containsEntry(NestedResolutionCensus.NO_CANDIDATE, 1);
        assertThat(tally.keySet()).containsExactlyInAnyOrder(
                NestedResolutionCensus.RESOLVED_TODAY, NestedResolutionCensus.ENCLOSING_SCOPE,
                NestedResolutionCensus.INHERITED_MEMBER, NestedResolutionCensus.OWN_MEMBER,
                NestedResolutionCensus.AMBIGUOUS, NestedResolutionCensus.UNDECIDABLE,
                NestedResolutionCensus.NO_CANDIDATE, NestedResolutionCensus.DOTTED_RECOVERABLE,
                NestedResolutionCensus.DOTTED_NON_RECOVERABLE);
        assertThat(tally.values().stream().mapToInt(Integer::intValue).sum())
                .isEqualTo(references.size());
    }
}
