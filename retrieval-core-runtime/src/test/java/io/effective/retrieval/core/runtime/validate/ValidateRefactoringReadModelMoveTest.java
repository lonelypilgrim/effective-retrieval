package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 T026 (TQ item 2, Q6/FR-012) — java.class same-FQN move → findings=[], SAFE, note; pkg-change
 * move → findings == the rename row; jpa.entity likewise; move on a non-class/entity kind →
 * validation.unsupported_change_type.
 */
class ValidateRefactoringReadModelMoveTest {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    private static GraphSnapshot classGraph() {
        return ValidateRefactoringFixtures.builder()
                .add("java.class:org.old.Svc", "java.class", "Svc", "Svc.java")
                .add("spring.bean:svc", "spring.bean", "svc", "ctx.xml")
                .add("spring.bean:dep", "spring.bean", "dep", "ctx.xml")
                .link("spring.bean:svc", "java.class:org.old.Svc", "configured_as", Confidence.EXACT)
                .link("spring.bean:dep", "spring.bean:svc", "injects", Confidence.EXACT)
                .build();
    }

    @Test
    void sameFqnMoveIsSafeWithNote() {
        ValidationResult result = readModel.validate(classGraph(), "java.class:org.old.Svc", ChangeType.MOVE,
                null, null, "org/old/Svc.java", true);
        assertThat(result.findings()).isEmpty();
        assertThat(result.overall()).isEqualTo(Severity.SAFE);
        assertThat(result.note()).contains("same-FQN move breaks nothing");
    }

    @Test
    void packageChangeMoveEqualsRenameRow() {
        List<Finding> moveFindings = readModel.validate(classGraph(), "java.class:org.old.Svc",
                ChangeType.MOVE, null, null, "org.new.Svc", true).findings();
        List<Finding> renameFindings = readModel.validate(classGraph(), "java.class:org.old.Svc",
                ChangeType.RENAME, null, null, null, true).findings();
        assertThat(moveFindings).extracting(Finding::dependentId, Finding::severity, Finding::domain)
                .isEqualTo(renameFindings.stream()
                        .map(f -> org.assertj.core.groups.Tuple.tuple(f.dependentId(), f.severity(), f.domain()))
                        .toList());
    }

    @Test
    void moveWithoutNewPathListsRenameRowDependentsWithUndeterminedNote() {
        ValidationResult result = readModel.validate(classGraph(), "java.class:org.old.Svc", ChangeType.MOVE,
                null, null, null, true);
        assertThat(result.findings()).isNotEmpty();
        assertThat(result.note()).contains("could not be determined");
    }

    @Test
    void moveOnNonClassEntityKindIsUnsupportedChangeType() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("spring.bean:svc", "spring.bean", "svc", "ctx.xml").build();
        ValidationResult result = readModel.validate(g, "spring.bean:svc", ChangeType.MOVE,
                null, null, "x", true);
        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_UNSUPPORTED_CHANGE_TYPE);
    }

    @Test
    void entityPackageChangeMoveEqualsRenameRow() {
        GraphSnapshot g = ValidateRefactoringFixtures.builder()
                .add("jpa.entity:org.old.E", "jpa.entity", "E", "E.java")
                .add("db.table:T", "db.table", "T", "schema.xml")
                .link("jpa.entity:org.old.E", "db.table:T", "maps_to", Confidence.EXACT)
                .build();
        List<Finding> moveFindings = readModel.validate(g, "jpa.entity:org.old.E", ChangeType.MOVE,
                null, null, "org.new.E", true).findings();
        assertThat(moveFindings).singleElement().satisfies(f -> {
            assertThat(f.severity()).isEqualTo(Severity.REVIEW); // entity rename maps_to = REVIEW (I-B)
            assertThat(f.dependentId()).isEqualTo("db.table:T");
        });
    }
}
