package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 (FR-013) — a java.method subject recovers both DIRECT {@code tests} edges AND sibling tests via
 * the {@code same_method_as} junit join, deduplicated; method-level test findings are BREAKING per the matrix.
 */
class ValidateRefactoringReadModelMethodTestsTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    private List<Finding> junit(GraphSnapshot g, String id) {
        return readModel.validate(g, id, ChangeType.RENAME, null, null, null, true).findings().stream()
                .filter(f -> f.domain().equals(Domains.JUNIT_CALLER)).toList();
    }

    @Test
    void directMethodTestFindingIsBreaking() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.method:org.x.Svc#m()", "java.method", "m", "Svc.java")
                .add("test.junit.method:org.x.SvcTest#tm", "test.junit.method", "tm", "SvcTest.java")
                .link("test.junit.method:org.x.SvcTest#tm", "java.method:org.x.Svc#m()", "tests",
                        Confidence.EXACT)
                .build();
        List<Finding> junit = junit(g, "java.method:org.x.Svc#m()");
        assertThat(junit).singleElement().satisfies(f -> {
            assertThat(f.severity()).isEqualTo(Severity.BREAKING);
            assertThat(f.dependentId()).isEqualTo("test.junit.method:org.x.SvcTest#tm");
            assertThat(f.linkType()).isEqualTo("tests");
        });
    }

    @Test
    void siblingTestRecoveredViaSameMethodAsJoin() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.method:org.x.Svc#m()", "java.method", "m", "Svc.java")
                .add("test.junit.method:org.x.SvcTest#sibling", "test.junit.method", "sibling", "SvcTest.java")
                .link("test.junit.method:org.x.SvcTest#sibling", "java.method:org.x.Svc#m()", "same_method_as",
                        Confidence.EXACT)
                .build();
        List<Finding> junit = junit(g, "java.method:org.x.Svc#m()");
        assertThat(junit).singleElement().satisfies(f -> {
            assertThat(f.dependentId()).isEqualTo("test.junit.method:org.x.SvcTest#sibling");
            assertThat(f.linkType()).isEqualTo("same_method_as");
            assertThat(f.via()).containsExactly("same_method_as:java.method:org.x.Svc#m()");
        });
    }

    @Test
    void directAndSiblingTestForTheSameTestIdAreDeduplicated() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.method:org.x.Svc#m()", "java.method", "m", "Svc.java")
                .add("test.junit.method:org.x.SvcTest#tm", "test.junit.method", "tm", "SvcTest.java")
                .link("test.junit.method:org.x.SvcTest#tm", "java.method:org.x.Svc#m()", "tests",
                        Confidence.EXACT)
                .link("test.junit.method:org.x.SvcTest#tm", "java.method:org.x.Svc#m()", "same_method_as",
                        Confidence.EXACT)
                .build();
        List<Finding> junit = junit(g, "java.method:org.x.Svc#m()");
        assertThat(junit).hasSize(1);
        // The direct tests edge wins (collected first).
        assertThat(junit.get(0).linkType()).isEqualTo("tests");
    }
}
