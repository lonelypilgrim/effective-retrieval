package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.RecordComponent;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 060 — additive {@code accessMode} field on the {@link FlowStep} envelope record.
 * The field is the 18th positional component, nullable, with allowed values
 * {@code "read" / "write" / "both" / null}. The pre-060 17-arg canonical constructor
 * gains one trailing component; the 16-arg convenience constructor must continue to
 * compile and delegate with a trailing {@code null} so existing call sites stay green.
 */
class FlowStepAccessModeTest {

    private static Evidence sampleEvidence() {
        return new Evidence("producer", "src/main/resources/schema.sql", 1, 1, null,
                "fixture", Confidence.EXACT);
    }

    @Test
    void recordHasEighteenComponentsAndAccessModeIsTheLastOne() {
        RecordComponent[] components = FlowStep.class.getRecordComponents();

        assertThat(components).hasSize(18);
        assertThat(components[17].getName()).isEqualTo("accessMode");
        assertThat(components[17].getType()).isEqualTo(String.class);
    }

    @Test
    void canonicalConstructorAcceptsNullAccessMode() {
        FlowStep step = new FlowStep(1, 1, "a:b", "c:d", "c", "d", "", "role.x", "l",
                "links_to", Confidence.EXACT, 1.0d, "r", "p", "g", null, List.of(sampleEvidence()), null);

        assertThat(step.accessMode()).isNull();
    }

    @Test
    void canonicalConstructorAcceptsReadAndWriteAndBoth() {
        FlowStep read = new FlowStep(1, 1, "a:b", "c:d", "db.table", "ORDERS", "", "role.data",
                "l", "reads", Confidence.EXACT, 1.0d, "r", "p", "g", null, List.of(sampleEvidence()), "read");
        FlowStep write = new FlowStep(1, 1, "a:b", "c:d", "db.table", "ORDERS", "", "role.data",
                "l", "writes", Confidence.EXACT, 1.0d, "r", "p", "g", null, List.of(sampleEvidence()), "write");
        FlowStep both = new FlowStep(1, 1, "a:b", "c:d", "db.table", "ORDERS", "", "role.data",
                "l", "reads", Confidence.EXACT, 1.0d, "r", "p", "g", null, List.of(sampleEvidence()), "both");

        assertThat(read.accessMode()).isEqualTo("read");
        assertThat(write.accessMode()).isEqualTo("write");
        assertThat(both.accessMode()).isEqualTo("both");
    }

    @Test
    void secondarySixteenArgConvenienceConstructorStillCompilesAndDelegatesWithNullAccessMode() {
        // This test pins T007 acceptance criterion (f): the 16-arg secondary constructor at
        // FlowStep.java:25-46 MUST continue to delegate without callers having to know about
        // accessMode. Production callers like FlowExplanationEngine.java:190 use this form.
        FlowStep step = new FlowStep(1, 1, "a:b", "c:d", "c", "d", "qualified", "role.x", "l",
                "links_to", Confidence.EXACT, "reason", "producer", "gen-1", null, List.of(sampleEvidence()));

        assertThat(step.accessMode()).isNull();
        // The derived confidenceWeight is still populated by the secondary constructor.
        assertThat(step.confidenceWeight()).isEqualTo(Confidence.EXACT.weight());
    }
}
