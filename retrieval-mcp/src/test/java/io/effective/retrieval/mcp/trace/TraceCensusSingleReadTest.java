package io.effective.retrieval.mcp.trace;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T009a / guard <strong>C6</strong> and SC-006 — single-read consistency, asserted POSITIVELY
 * before its sabotage exists.
 *
 * <p><strong>The invariant, not a value.</strong> The claim is a relation: a census's
 * {@code generationId} and its two counts come from ONE {@link RetrievalStatus} obtained once
 * (FR-009). A census that mixed two reads could publish counts for a generation other than the one
 * it names, which is a lie no downstream reader could detect.
 *
 * <p><strong>Two legs, and they are not the same kind of check — said plainly rather than
 * implied.</strong> Leg 1 reads the production signature reflectively: there must be exactly ONE
 * {@code fromAttempt}, and it must take a status VALUE, so mixing two reads is not expressible.
 * That is the guard. Leg 2 drives an ALTERNATING source — every read returns a different status
 * with different counts — and asserts each census it produces is internally consistent; it
 * DOCUMENTS the invariant across differing inputs and proves the source was really read, but with a
 * value parameter it cannot be made to fail while leg 1 passes.
 *
 * <p><strong>What turns this red, measured.</strong> Replacing the parameter with
 * {@code Supplier<RetrievalStatus>} does not merely fail this class — it stops the whole module's
 * tests COMPILING, because every direct caller breaks. The invariant is therefore enforced by the
 * compiler, which is stronger than a test and is why leg 1 is written as a signature check. The
 * recorded red run uses the form that DOES compile and is the realistic first step of the defect: a
 * second, supplier-taking {@code fromAttempt} overload added beside the first. An overload is a
 * second way in, and a guard over one of two doors is not a guard.
 */
class TraceCensusSingleReadTest {

    /** A source whose consecutive reads DISAGREE — about the generation and about both counts. */
    private static final class AlternatingSource implements Supplier<RetrievalStatus> {
        private int reads;

        @Override
        public RetrievalStatus get() {
            RetrievalStatus next = reads++ % 2 == 0
                    ? CensusFixtures.bound("generation-a", 10, 5)
                    : CensusFixtures.bound("generation-b", 999, 888);
            return next;
        }

        int reads() {
            return reads;
        }
    }

    private static Method fromAttempt() {
        List<Method> named = Arrays.stream(TraceCensus.class.getDeclaredMethods())
                .filter(m -> m.getName().equals("fromAttempt"))
                .toList();
        assertThat(named)
                .as("TraceCensus must declare exactly one fromAttempt; an overload is a second way "
                        + "in, and a guard over one of two doors is not a guard")
                .hasSize(1);
        Method method = named.get(0);
        assertThat(Modifier.isStatic(method.getModifiers())).isTrue();
        return method;
    }

    // --- leg 1: the mixing defect is not expressible ---------------------------------------------

    @Test
    void fromAttemptTakesAStatusValueAndNotASupplier() {
        Class<?>[] parameters = fromAttempt().getParameterTypes();
        assertThat(parameters)
                .as("one status, obtained once (FR-009)")
                .containsExactly(RetrievalStatus.class);
        for (Class<?> parameter : parameters) {
            assertThat(parameter.isInterface())
                    .as("%s is a functional-interface parameter: it hands the census the power to "
                            + "read its source as many times as it likes", parameter)
                    .isFalse();
        }
    }

    // --- leg 2: an alternating source cannot produce a mixed line --------------------------------

    @Test
    void anAlternatingSourceCannotProduceACensusMixingTwoReads() {
        AlternatingSource source = new AlternatingSource();
        for (int attempt = 0; attempt < 6; attempt++) {
            // ONE read per census, by the signature. The alternation is what makes a mixed line
            // detectable at all: two identical statuses could be mixed invisibly.
            TraceCensus census = TraceCensus.fromAttempt(source.get());
            // The relation, not the values: whichever generation the census names, the counts it
            // publishes must be THAT generation's.
            if ("generation-a".equals(census.generationId())) {
                assertThat(census.artifactCount()).isEqualTo(10);
                assertThat(census.linkCount()).isEqualTo(5);
            } else {
                assertThat(census.generationId()).isEqualTo("generation-b");
                assertThat(census.artifactCount()).isEqualTo(999);
                assertThat(census.linkCount()).isEqualTo(888);
            }
        }
        assertThat(source.reads())
                .as("the source must actually have been read; a guard whose input was never "
                        + "touched proves nothing")
                .isGreaterThanOrEqualTo(6);
    }

}
