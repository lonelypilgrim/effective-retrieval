package io.effective.retrieval.mcp.schema;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 399 (T001, FR-001) — what "droppable" means, against Rule 1's ACTUAL behaviour.
 *
 * <p>Feature 398's residual emitter read {@code declared.path("type").asText("")}, which yields
 * {@code ""} for an array node, so every key declared {@code ["string","null"]} scored as
 * non-droppable. Twenty keys across eight tools were invisible to it — and they are drawn from the
 * population MOST at risk, since {@code ResponseJson.stripEmpties} omits {@code null}
 * unconditionally. The undercount ran in the direction that made the residual look safe.
 *
 * <p>The line between Class A and Class B is {@code ResponseJsonTest.preservesBooleanFalseAndZero}:
 * Rule 1 keeps {@code false} and {@code 0}, so a {@code boolean} or {@code integer} key that is
 * absent from the wire is absent because the producer never emitted it — not because of Rule 1.
 */
class DeclaredTypeClassificationTest {

    @Test
    void aUnionOfStringAndNullIsDroppable() {
        assertThat(ServedSchemas.isRule1Droppable(Set.of("string", "null")))
                .as("both members are droppable; this is the shape 398's emitter scored as zero")
                .isTrue();
    }

    @Test
    void aPlainBooleanAndAPlainIntegerAreNotDroppable() {
        assertThat(ServedSchemas.isRule1Droppable(Set.of("boolean")))
                .as("Rule 1 preserves false — an absent boolean is a producer gap, not a strip")
                .isFalse();
        assertThat(ServedSchemas.isRule1Droppable(Set.of("integer")))
                .as("Rule 1 preserves 0")
                .isFalse();
    }

    @Test
    void aNullableBooleanIsDroppableThroughNull() {
        // INTERSECTS, not subset and not equals. Classification is type-against-Rule-1; "nullable
        // implies Class A" is the right answer here for the right reason — null is droppable — and
        // a subset rule would get it wrong.
        assertThat(ServedSchemas.isRule1Droppable(Set.of("boolean", "null")))
                .as("a nullable boolean can serialize as null, which Rule 1 removes")
                .isTrue();
    }

    @Test
    void theDroppableSetIsExactlyRule1sOwn() {
        for (String t : new String[] {"array", "object", "string", "null"}) {
            assertThat(ServedSchemas.isRule1Droppable(Set.of(t))).as("%s is droppable", t).isTrue();
        }
        for (String t : new String[] {"boolean", "integer", "number"}) {
            assertThat(ServedSchemas.isRule1Droppable(Set.of(t))).as("%s is not", t).isFalse();
        }
        assertThat(ServedSchemas.isRule1Droppable(Set.of()))
                .as("an undeclared type cannot be asserted droppable")
                .isFalse();
    }
}
