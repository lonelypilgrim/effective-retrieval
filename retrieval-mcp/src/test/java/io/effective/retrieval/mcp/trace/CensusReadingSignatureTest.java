package io.effective.retrieval.mcp.trace;

import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T018 / guard <strong>C7</strong> / SC-007 — the no-threshold guarantee is STRUCTURAL.
 *
 * <p><strong>Not a grep.</strong> A text scan for {@code resultBytes} over the diff is
 * pattern-matching over text, which this repository's discipline forbids as a derivation method, and
 * it cannot survive a rename. What is asserted here is the classifier's SIGNATURE: a value it cannot
 * accept is a value it cannot consult, and that fails closed on a later edit rather than on a
 * reviewer noticing.
 *
 * <p>The assertions are relations over the declared API, not pins on any literal.
 */
class CensusReadingSignatureTest {

    private static List<Method> classifiers() {
        return Arrays.stream(CensusReading.class.getDeclaredMethods())
                .filter(m -> m.getName().equals("classify"))
                .toList();
    }

    @Test
    void thereIsExactlyOneClassifier() {
        // An overload is a second door, and a guard over one of two doors is not a guard. This is
        // also the only form of the C7 sabotage that COMPILES, so it is the form the red run uses.
        assertThat(classifiers())
                .as("one classifier, called by both the guards and the CLI")
                .hasSize(1);
    }

    @Test
    void theClassifierAdmitsAStateAndTwoCountsAndNothingElse() {
        assertThat(classifiers().get(0).getParameterTypes())
                .as("(state, artifactCount, linkCount) -- FR-013")
                .containsExactly(String.class, Integer.class, Integer.class);
    }

    @Test
    void noDeclaredMemberOfTheClassifierAdmitsAPerEntryMagnitudeOrAnEntry() {
        // resultBytes and durationMs are `long` on TraceEntry. A classifier that could be handed
        // either -- or handed the entry itself -- could be made to consult one.
        List<String> offenders = new ArrayList<>();
        List<Executable> members = new ArrayList<>();
        members.addAll(Arrays.asList(CensusReading.class.getDeclaredMethods()));
        members.addAll(Arrays.asList(CensusReading.class.getDeclaredConstructors()));
        for (Executable member : members) {
            for (Class<?> parameter : member.getParameterTypes()) {
                if (parameter == long.class || parameter == Long.class
                        || parameter == double.class || parameter == Double.class
                        || parameter == TraceEntry.class) {
                    offenders.add(member.getName() + "(" + parameter.getSimpleName() + ")");
                }
            }
        }
        assertThat(offenders)
                .as("no per-entry magnitude, and no entry, may reach the census classification")
                .isEmpty();
    }

    @Test
    void theClassifierDeclaresNoFieldOverAnEntryOrAMagnitude() {
        assertThat(Arrays.stream(CensusReading.class.getDeclaredFields())
                .map(f -> f.getType())
                .filter(t -> t == long.class || t == Long.class || t == TraceEntry.class)
                .toList())
                .isEmpty();
    }

    // --- the classification itself, so the signature guard is not the only thing asserted --------

    @Test
    void theArtifactAxisSeparatesAtAFIXEDLinkCount() {
        // The link count is HELD FIXED at 7. A first draft varied both counts together, and it
        // passed under the C2 sabotage -- a classifier that ignored artifactCount entirely still
        // produced three distinct readings, because the LINK axis was doing the separating. An
        // axis is only tested when the other one is held still.
        List<CensusReading> bound = List.of(
                CensusReading.classify(TraceCensusLine.STATE_BOUND, 41032, 7),
                CensusReading.classify(TraceCensusLine.STATE_BOUND, 0, 7),
                CensusReading.classify(TraceCensusLine.STATE_BOUND, null, 7));
        assertThat(bound)
                .as("populated, measured-empty and not-measurable are three different facts")
                .doesNotHaveDuplicates();
    }

    @Test
    void theTwoNonBoundStatesSeparateFromEachOtherAndFromEveryBoundReading() {
        List<CensusReading> readings = List.of(
                CensusReading.classify(TraceCensusLine.STATE_BOUND, 41032, 7),
                CensusReading.classify(TraceCensusLine.STATE_BOUND, 0, 7),
                CensusReading.classify(TraceCensusLine.STATE_BOUND, null, 7),
                CensusReading.classify(TraceCensusLine.STATE_UNAVAILABLE, null, null),
                CensusReading.classify(TraceCensusLine.STATE_UNBOUND, null, null));
        assertThat(readings).doesNotHaveDuplicates();
    }
}
