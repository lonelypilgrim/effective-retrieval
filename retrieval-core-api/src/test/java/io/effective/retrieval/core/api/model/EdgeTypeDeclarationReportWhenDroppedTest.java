package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 268 (T003 / FR-011): the additive {@code reportWhenDropped} opt-in defaults to {@code false}
 * (default-not-reported), round-trips when set {@code true}, and the legacy 4-arg constructor never opts
 * a link type in.
 */
class EdgeTypeDeclarationReportWhenDroppedTest {

    @Test
    void legacyFourArgConstructorDefaultsToNotReported() {
        EdgeTypeDeclaration declaration = new EdgeTypeDeclaration("calls", "A invokes B", "EXACT", 1);
        assertThat(declaration.reportWhenDropped()).isFalse();
    }

    @Test
    void fiveArgConstructorRoundTripsTheOptIn() {
        EdgeTypeDeclaration optedIn =
                new EdgeTypeDeclaration("mybatis.statement", "stmt -> table", "INFERRED", 1, true);
        assertThat(optedIn.reportWhenDropped()).isTrue();

        EdgeTypeDeclaration optedOut =
                new EdgeTypeDeclaration("mybatis.statement", "stmt -> table", "INFERRED", 1, false);
        assertThat(optedOut.reportWhenDropped()).isFalse();
    }
}
