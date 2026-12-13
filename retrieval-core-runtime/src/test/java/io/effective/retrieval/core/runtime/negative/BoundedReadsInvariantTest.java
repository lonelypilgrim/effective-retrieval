package io.effective.retrieval.core.runtime.negative;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Feature 166 (T005/FR-004/SC-009) — composing over a clean subject through the throwing-snapshot double
 * never calls {@code linksUnboundedScan()}; it uses only the bounded {@code artifact}/{@code linksFrom}/
 * {@code linksTo} accessors.
 */
class BoundedReadsInvariantTest {

    @Test
    void composeOverCleanSubjectUsesOnlyBoundedReads() {
        GraphSnapshot snapshot = NegativeFixtures.builder()
                .add("java.method:com.acme.Svc.doThing", "java.method", "doThing", "Svc.java", 10)
                .buildNoUnboundedScan();
        Artifact subject = snapshot.artifact("java.method:com.acme.Svc.doThing").orElseThrow();

        NegativeConstraintsReadModel readModel = new NegativeConstraintsReadModel();
        NegativeConstraintsBlock block = assertCompose(readModel, snapshot, subject);

        assertThat(block.clean()).isTrue();
        assertThat(block.constraints()).isEmpty();
    }

    @Test
    void composeWithAllRealRulesOverEachKindNeverScans() {
        // exercise every rule's appliesTo + bounded reads across a method, class, and table subject.
        GraphSnapshot snapshot = NegativeFixtures.builder()
                .add("java.method:com.acme.Svc.doThing", "java.method", "doThing", "Svc.java", 10)
                .add("java.class:com.acme.Svc", "java.class", "Svc", "Svc.java", 1)
                .add("db.table:users", "db.table", "users", "schema.xml", 1)
                .buildNoUnboundedScan();
        NegativeConstraintsReadModel readModel = new NegativeConstraintsReadModel();
        for (String id : new String[]{
                "java.method:com.acme.Svc.doThing", "java.class:com.acme.Svc", "db.table:users"}) {
            Artifact subject = snapshot.artifact(id).orElseThrow();
            assertCompose(readModel, snapshot, subject);
        }
    }

    private static NegativeConstraintsBlock assertCompose(NegativeConstraintsReadModel readModel,
                                                          GraphSnapshot snapshot, Artifact subject) {
        var ref = new Object() {
            NegativeConstraintsBlock block;
        };
        assertThatCode(() -> ref.block = readModel.compose(snapshot, subject,
                NegativeConstraintsConfig.DEFAULT, null, null))
                .doesNotThrowAnyException();
        return ref.block;
    }
}
