package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T028 (TQ item 14, C-B/Q5) — candidate id present (via the real GraphSnapshot.exists) → BREAKING
 * collision; candidate absent → no collision; self-rename no-op (newName/newSignature == current) → none.
 */
class ValidateRefactoringReadModelCollisionTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    private static GraphSnapshot overloadGraph() {
        return ValidateRefactoringFixtures.builder()
                .add("java.method:org.x.Allergies#add(Allergy)", "java.method", "add", "Allergies.java")
                .add("java.method:org.x.Allergies#add(int,Allergy)", "java.method", "add", "Allergies.java")
                .build();
    }

    private List<Finding> collisions(GraphSnapshot g, String id, ChangeType change, String newName,
                                     String newSig) {
        return readModel.validate(g, id, change, newName, newSig, null, true).findings().stream()
                .filter(f -> f.domain().equals(Domains.COLLISION)).toList();
    }

    @Test
    void presentCandidateIdYieldsBreakingOverloadCollision() {
        List<Finding> collisions = collisions(overloadGraph(), "java.method:org.x.Allergies#add(Allergy)",
                ChangeType.SIGNATURE_CHANGE, null, "add(int,Allergy)");
        assertThat(collisions).singleElement().satisfies(f -> {
            assertThat(f.severity()).isEqualTo(Severity.BREAKING);
            assertThat(f.dependentId()).isEqualTo("java.method:org.x.Allergies#add(int,Allergy)");
            assertThat(f.note()).contains("overloadCollision").contains("JLS-erasure");
        });
    }

    @Test
    void absentCandidateIdYieldsNoCollision() {
        List<Finding> collisions = collisions(overloadGraph(), "java.method:org.x.Allergies#add(Allergy)",
                ChangeType.SIGNATURE_CHANGE, null, "add(String)");
        assertThat(collisions).isEmpty();
    }

    @Test
    void selfRenameNoOpYieldsNoCollision() {
        // newSignature equal to the current → candidate id == subject id → no collision probe.
        List<Finding> collisions = collisions(overloadGraph(), "java.method:org.x.Allergies#add(Allergy)",
                ChangeType.SIGNATURE_CHANGE, null, "add(Allergy)");
        assertThat(collisions).isEmpty();
    }

    @Test
    void renameNameCollisionYieldsBreakingNameCollision() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.class:org.x.Old", "java.class", "Old", "Old.java")
                .add("java.class:org.x.New", "java.class", "New", "New.java")
                .build();
        List<Finding> collisions = collisions(g, "java.class:org.x.Old", ChangeType.RENAME, "New", null);
        assertThat(collisions).singleElement().satisfies(f -> {
            assertThat(f.severity()).isEqualTo(Severity.BREAKING);
            assertThat(f.dependentId()).isEqualTo("java.class:org.x.New");
            assertThat(f.note()).contains("nameCollision");
        });
    }

    @Test
    void noNewNameSuppliedSkipsCollisionProbe() {
        List<Finding> collisions = collisions(overloadGraph(), "java.method:org.x.Allergies#add(Allergy)",
                ChangeType.DELETE, null, null);
        assertThat(collisions).isEmpty();
    }

    @Test
    void methodRenameRenamesTheMethodSegmentAndDetectsCollisionWhenTargetExists() {
        // gate-4 #2: a java.method rename must rename the METHOD segment (keeping declaring FQCN + params), so
        // add(Allergy) renamed to "remove" → java.method:org.x.Allergies#remove(Allergy). When that candidate
        // already exists → BREAKING nameCollision.
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.method:org.x.Allergies#add(Allergy)", "java.method", "add", "Allergies.java")
                .add("java.method:org.x.Allergies#remove(Allergy)", "java.method", "remove", "Allergies.java")
                .build();
        List<Finding> collisions = collisions(g, "java.method:org.x.Allergies#add(Allergy)",
                ChangeType.RENAME, "remove", null);
        assertThat(collisions).singleElement().satisfies(f -> {
            assertThat(f.severity()).isEqualTo(Severity.BREAKING);
            assertThat(f.dependentId()).isEqualTo("java.method:org.x.Allergies#remove(Allergy)");
            assertThat(f.note()).contains("nameCollision");
        });
    }

    @Test
    void methodRenameToAFreeNameYieldsNoCollision() {
        // The renamed-method candidate (clear(Allergy)) is absent from the index → no collision finding.
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("java.method:org.x.Allergies#add(Allergy)", "java.method", "add", "Allergies.java")
                .add("java.method:org.x.Allergies#remove(Allergy)", "java.method", "remove", "Allergies.java")
                .build();
        List<Finding> collisions = collisions(g, "java.method:org.x.Allergies#add(Allergy)",
                ChangeType.RENAME, "clear", null);
        assertThat(collisions).isEmpty();
    }
}
