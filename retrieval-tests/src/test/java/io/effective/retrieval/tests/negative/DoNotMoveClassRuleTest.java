package io.effective.retrieval.tests.negative;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintCodes;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import io.effective.retrieval.core.runtime.negative.Severity;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 166 (T014/T015, US2, FR-006/C1) — DO_NOT_MOVE_CLASS firing + near-miss. The discriminator is the
 * incoming {@code configured_as} link from a {@code spring.bean} whose {@code xmlSource=="spring-xml"}.
 */
class DoNotMoveClassRuleTest {

    private static final String CLASS = "java.class:com.acme.UserService";
    private static final String XML_BEAN = "spring.bean:userService";
    private static final String ANN_BEAN = "spring.bean:annUserService";

    private static List<NegativeConstraint> moves(NegativeConstraintsBlock block) {
        return block.constraints().stream()
                .filter(c -> c.code().equals(NegativeConstraintCodes.DO_NOT_MOVE_CLASS)).toList();
    }

    @Test
    void firesExactDoNotMoveClassCitingTheXmlBean() {
        GraphSnapshot snapshot = NegativeRuleFixtures.builder()
                .artifact(CLASS, "java.class", "UserService", "UserService.java", 1)
                .artifact(XML_BEAN, "spring.bean", "userService", "beans.xml", 7,
                        NegativeRuleFixtures.fields("xmlSource", "spring-xml",
                                "className", "com.acme.UserService"), Confidence.EXACT)
                .link(XML_BEAN, CLASS, "configured_as", Confidence.EXACT, "beans.xml", 7)
                .build();
        List<NegativeConstraint> moves = moves(NegativeRuleFixtures.compose(snapshot, CLASS));
        assertThat(moves).hasSize(1);
        NegativeConstraint move = moves.get(0);
        assertThat(move.severity()).isEqualTo(Severity.DO_NOT);
        assertThat(move.confidence()).isEqualTo(Confidence.EXACT);
        ConstraintEvidence primary = move.primaryEvidence();
        assertThat(primary.type()).isEqualTo("spring.bean");
        assertThat(primary.id()).isEqualTo(XML_BEAN);
        assertThat(primary.file()).isEqualTo("beans.xml");
        assertThat(primary.line()).isEqualTo(7);
    }

    @Test
    void annotationBeanEmitsNoMoveConstraint() {
        GraphSnapshot snapshot = NegativeRuleFixtures.builder()
                .artifact(CLASS, "java.class", "UserService", "UserService.java", 1)
                .artifact(ANN_BEAN, "spring.bean", "annUserService", "UserService.java", 1,
                        NegativeRuleFixtures.fields("annotationType", "Service",
                                "beanSourceKind", "stereotype_class"), Confidence.EXACT)
                .link(ANN_BEAN, CLASS, "configured_as", Confidence.EXACT, "UserService.java", 1)
                .build();
        assertThat(moves(NegativeRuleFixtures.compose(snapshot, CLASS))).isEmpty();
    }

    @Test
    void xmlBeanWithoutConfiguredAsLinkToSubjectEmitsNothing() {
        // unresolved className: the XML bean exists but no configured_as link reaches the subject class.
        GraphSnapshot snapshot = NegativeRuleFixtures.builder()
                .artifact(CLASS, "java.class", "UserService", "UserService.java", 1)
                .artifact(XML_BEAN, "spring.bean", "userService", "beans.xml", 7,
                        NegativeRuleFixtures.fields("xmlSource", "spring-xml",
                                "className", "com.acme.Unresolved"), Confidence.EXACT)
                .build();
        assertThat(moves(NegativeRuleFixtures.compose(snapshot, CLASS))).isEmpty();
    }
}
