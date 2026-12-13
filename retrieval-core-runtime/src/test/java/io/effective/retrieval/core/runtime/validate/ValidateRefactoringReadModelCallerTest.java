package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 151 T013 (TQ item 9, I1) — constructor + class-targeted callers; every caller REVIEW + INFERRED. */
class ValidateRefactoringReadModelCallerTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    @Test
    void constructorCallersAreIncludedInCallerFindings() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.constructor:org.x.Foo#<init>()", "java.constructor", "<init>", "Foo.java")
                .add("java.class:org.x.Caller", "java.class", "Caller", "Caller.java")
                .link("java.class:org.x.Caller", "java.constructor:org.x.Foo#<init>()", "calls",
                        Confidence.INFERRED)
                .build();
        // Constructor is not a v1 subject kind — but a class-subject with an incoming ctor-style caller IS.
        GraphSnapshot g2 = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Foo", "java.class", "Foo", "Foo.java")
                .add("java.constructor:org.x.Bar#<init>()", "java.constructor", "<init>", "Bar.java")
                .link("java.constructor:org.x.Bar#<init>()", "java.class:org.x.Foo", "calls",
                        Confidence.INFERRED)
                .build();
        List<Finding> callers = readModel.validate(g2, "java.class:org.x.Foo", ChangeType.DELETE,
                        null, null, null, true).findings().stream()
                .filter(f -> f.domain().equals(Domains.JAVA_CALLER)).toList();
        assertThat(callers).extracting(Finding::dependentId)
                .containsExactly("java.constructor:org.x.Bar#<init>()");
        assertThat(callers.get(0).dependentKind()).isEqualTo("java.constructor");
    }

    @Test
    void classTargetedCallsSurfaceOnJavaClassSubjectsAsReviewInferred() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Target", "java.class", "Target", "T.java")
                .add("java.method:org.x.A#m()", "java.method", "m", "A.java")
                .add("java.method:org.x.B#n()", "java.method", "n", "B.java")
                .link("java.method:org.x.A#m()", "java.class:org.x.Target", "calls", Confidence.INFERRED)
                .link("java.method:org.x.B#n()", "java.class:org.x.Target", "calls", Confidence.HEURISTIC)
                .build();
        List<Finding> callers = readModel.validate(g, "java.class:org.x.Target", ChangeType.DELETE,
                        null, null, null, true).findings().stream()
                .filter(f -> f.domain().equals(Domains.JAVA_CALLER)).toList();

        assertThat(callers).hasSize(2);
        assertThat(callers).allSatisfy(f -> {
            assertThat(f.severity()).isEqualTo(Severity.REVIEW);
            assertThat(f.confidence()).isIn("INFERRED", "HEURISTIC");
        });
    }

    @Test
    void bytecodeConfirmedCallerOfClassPromotesReviewToBreaking() {
        // CG3 (275, G4/FR-006): a bytecode-confirmed EXACT calls caller of a java.class subject escalates
        // REVIEW→BREAKING; a heuristic caller of the same class stays REVIEW. The echoed confidence stays
        // consistent (EXACT for the promoted finding, never BREAKING-with-INFERRED).
        io.effective.retrieval.core.api.model.Evidence confirmedEv = new io.effective.retrieval.core.api.model
                .Evidence("java-source", "A.java", 9, 9, "t()", "call", Confidence.EXACT);
        io.effective.retrieval.core.api.model.Link confirmed = new io.effective.retrieval.core.api.model.Link(
                "calls:A->Target", "java.method:org.x.A#m()", "java.class:org.x.Target", "calls",
                Confidence.EXACT, "call",
                java.util.Map.of("resolutionStrategy", "bytecode-confirmed",
                        "targetPrecision", "bytecode-confirmed"),
                "java-source", ValidateRefactoringFixtures.GEN, List.of(confirmedEv));
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Target", "java.class", "Target", "T.java")
                .add("java.method:org.x.A#m()", "java.method", "m", "A.java")
                .add("java.method:org.x.B#n()", "java.method", "n", "B.java")
                .rawLink(confirmed)
                .link("java.method:org.x.B#n()", "java.class:org.x.Target", "calls", Confidence.HEURISTIC)
                .build();
        List<Finding> callers = readModel.validate(g, "java.class:org.x.Target", ChangeType.DELETE,
                        null, null, null, true).findings().stream()
                .filter(f -> f.domain().equals(Domains.JAVA_CALLER)).toList();

        assertThat(callers).filteredOn(f -> f.dependentId().equals("java.method:org.x.A#m()"))
                .singleElement().satisfies(f -> {
                    assertThat(f.severity()).isEqualTo(Severity.BREAKING);
                    assertThat(f.confidence()).isEqualTo("EXACT");
                });
        assertThat(callers).filteredOn(f -> f.dependentId().equals("java.method:org.x.B#n()"))
                .singleElement().satisfies(f -> {
                    assertThat(f.severity()).isEqualTo(Severity.REVIEW);
                    assertThat(f.confidence()).isEqualTo("HEURISTIC");
                });
    }
}
