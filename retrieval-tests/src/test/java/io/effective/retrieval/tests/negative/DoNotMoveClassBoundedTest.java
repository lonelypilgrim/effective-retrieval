package io.effective.retrieval.tests.negative;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintCodes;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsReadModel;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Feature 166 (T016, C1/SC-009) — the DO_NOT_MOVE_CLASS path uses ONLY {@code linksTo(classId)} +
 * {@code artifact()}; the DELETED {@code className}-equality fallback is never reintroduced (proven by the
 * throwing-scan double: a className scan would require {@code linksUnboundedScan()} and fail loudly).
 */
class DoNotMoveClassBoundedTest {

    private static final String CLASS = "java.class:com.acme.UserService";

    @Test
    void moveRuleNeverScansEvenWhenAnUnreferencedXmlBeanExists() {
        // an XML bean naming the class by className but with NO configured_as link to the subject: a
        // className-equality fallback WOULD have to scan to find it → the double would throw.
        GraphSnapshot built = NegativeRuleFixtures.builder()
                .artifact(CLASS, "java.class", "UserService", "UserService.java", 1)
                .artifact("spring.bean:userService", "spring.bean", "userService", "beans.xml", 7,
                        NegativeRuleFixtures.fields("xmlSource", "spring-xml",
                                "className", "com.acme.UserService"), Confidence.EXACT)
                .build(); // deliberately NO configured_as link.
        GraphSnapshot snapshot = new ThrowingScanSnapshot(built);
        Artifact subject = snapshot.artifact(CLASS).orElseThrow();

        NegativeConstraintsReadModel readModel = new NegativeConstraintsReadModel();
        var ref = new Object() {
            NegativeConstraintsBlock block;
        };
        assertThatCode(() -> ref.block =
                readModel.compose(snapshot, subject, NegativeConstraintsConfig.DEFAULT, null, null))
                .doesNotThrowAnyException();
        // no constraint emitted (no bounded configured_as path), and NO scan attempted.
        assertThat(ref.block.constraints().stream().map(NegativeConstraint::code))
                .doesNotContain(NegativeConstraintCodes.DO_NOT_MOVE_CLASS);
    }

    @Test
    void moveRuleFiresViaBoundedConfiguredAsWithoutScanning() {
        GraphSnapshot built = NegativeRuleFixtures.builder()
                .artifact(CLASS, "java.class", "UserService", "UserService.java", 1)
                .artifact("spring.bean:userService", "spring.bean", "userService", "beans.xml", 7,
                        NegativeRuleFixtures.fields("xmlSource", "spring-xml"), Confidence.EXACT)
                .link("spring.bean:userService", CLASS, "configured_as", Confidence.EXACT, "beans.xml", 7)
                .build();
        GraphSnapshot snapshot = new ThrowingScanSnapshot(built);
        Artifact subject = snapshot.artifact(CLASS).orElseThrow();
        NegativeConstraintsBlock block = new NegativeConstraintsReadModel()
                .compose(snapshot, subject, NegativeConstraintsConfig.DEFAULT, null, null);
        assertThat(block.constraints().stream().map(NegativeConstraint::code))
                .contains(NegativeConstraintCodes.DO_NOT_MOVE_CLASS);
    }
}
