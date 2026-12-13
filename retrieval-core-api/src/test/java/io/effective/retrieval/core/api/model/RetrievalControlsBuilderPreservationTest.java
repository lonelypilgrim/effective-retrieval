package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 310 — every {@code withX} copy method must carry EVERY other component through.
 *
 * <p>Written because a real defect got past a green build and a full `clean verify`: feature 310
 * added the {@code appendixPlacement} component and updated twelve of the thirteen {@code withX}
 * methods, but {@code withPhaseFilter} was formatted differently and silently kept the old
 * constructor call. Since the MCP tool sets the placement and then calls {@code withPhaseFilter},
 * the strategy was dropped on the way to the service — and the live probe reported
 * {@code reserved-budget} for a request that asked for {@code trailing}.
 *
 * <p>Patching that one method would fix that one bug. This test fixes the CLASS of bug: it walks
 * every {@code withX} method reflectively, so the next component added to this record cannot be
 * dropped by a copy method without a red test — including copy methods that do not exist yet.
 */
class RetrievalControlsBuilderPreservationTest {

    /** Non-default on every component, so a dropped one shows up as a reversion to the default. */
    private static RetrievalControls distinctive() {
        return new RetrievalControls(0.5, 7, 4096, 3, 4, 50, false, Set.of("calls"), Set.of("java.class"),
                DetailLevel.FULL, distinctiveFilters(), true, true, true, Confidence.EXACT,
                Set.of(MatchPhase.GRAPH), true, true, false, true, true, true)
                .withAppendixPlacement("trailing")
                // Feature 311: the new component gets a non-default sample value here, and the
                // reflective sweep below covers it with no new test — which is the whole payoff of
                // having written this test generically rather than as one named regression.
                .withTieBreak("alphabetical")
                // Feature 343: the two calls-facet widens must be NON-DEFAULT here or the sweep below is
                // vacuous for them — a wither that dropped either would copy false onto false and look
                // identical. Sixteen pre-existing withers had to be edited by hand for this feature, and a
                // wither that silently drops a component still COMPILES; this is the only falsifier.
                .withIncludeMentions(true)
                .withIncludeMay(true)
                // Feature 371: same reasoning as 343's two above, and the same trap. semanticGroupExpand
                // defaults to false, so leaving it out here would make the reflective sweep VACUOUS for
                // it — a wither that dropped it would copy false onto false and every assertion would
                // still pass. This test's own comment already records that hazard; 371 is the third
                // component it applies to.
                .withSemanticGroupExpand(true)
                // Feature 402: the fourth component this hazard applies to. subjectAnchor defaults to
                // false and the record's twenty withers call the 29-arg form, which after 402 is a
                // back-compat constructor defaulting it to false — so a wither that forgot to pass it
                // through would copy false onto false and pass every assertion below. Only a non-default
                // sample here makes the sweep bite (the pre-impl gate's Important 3).
                .withSubjectAnchor(true)
                // Feature 407: groupBy defaults to NONE, so the same vacuity trap applies.
                .withGroupBy(GroupBy.FILE)
                // Feature 490: includeImportOnly defaults to false — the same vacuity trap.
                .withIncludeImportOnly(true)
                // Feature 506: docSink defaults to false — the same vacuity trap.
                .withDocSink(true)
                // Feature 508: bm25Tail defaults to false — the same vacuity trap.
                .withBm25Tail(true);
    }

    /**
     * Non-empty, so a copy method that DROPPED {@code queryFilters} would produce
     * {@code QueryFilters.empty()} and be caught. Using {@code empty()} here would make that one
     * component's preservation check vacuous — the hole the final review found in this test.
     */
    private static QueryFilters distinctiveFilters() {
        return new QueryFilters(Set.of("java.class"), null, Set.of("dispatch"), Set.of("noise"),
                null, Set.of());
    }

    @Test
    void everyWithMethodPreservesEveryOtherComponent() {
        RetrievalControls source = distinctive();
        List<String> offenders = new ArrayList<>();

        for (Method method : RetrievalControls.class.getDeclaredMethods()) {
            if (!method.getName().startsWith("with") || method.getParameterCount() != 1
                    || !method.getReturnType().equals(RetrievalControls.class)) {
                continue;
            }
            Object argument = sampleArgumentFor(method.getParameters()[0]);
            RetrievalControls copy;
            try {
                copy = (RetrievalControls) method.invoke(source, argument);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError("could not invoke " + method.getName(), e);
            }
            // Every component EXCEPT the one this method sets must survive the copy.
            for (String component : componentsOtherThan(method.getName())) {
                Object before = read(source, component);
                Object after = read(copy, component);
                if (before == null ? after != null : !before.equals(after)) {
                    offenders.add(method.getName() + " dropped '" + component
                            + "' (" + before + " -> " + after + ")");
                }
            }
        }

        assertThat(offenders)
                .as("each withX must carry every other component through the copy")
                .isEmpty();
    }

    @Test
    void withPhaseFilterPreservesAppendixPlacement() {
        // The specific regression, pinned by name so its history stays readable.
        RetrievalControls source = RetrievalControls.defaults().withAppendixPlacement("trailing");

        RetrievalControls copy = source.withPhaseFilter(Set.of(MatchPhase.GRAPH));

        assertThat(copy.appendixPlacement()).isEqualTo("trailing");
        assertThat(copy.phaseFilter()).containsExactly(MatchPhase.GRAPH);
    }

    @Test
    void tieBreakDefaultsToNullAndIsNotValidated() {
        assertThat(RetrievalControls.defaults().tieBreak()).isNull();
        // FR-011: no validation here — an unknown name resolves to the default at request time.
        assertThat(RetrievalControls.defaults().withTieBreak("no-such-rule").tieBreak())
                .isEqualTo("no-such-rule");
    }

    @Test
    void withPhaseFilterPreservesTieBreak() {
        // Same shape as the appendixPlacement regression above: the MCP tool sets the control and
        // then calls withPhaseFilter, so this is the copy method a dropped component hides behind.
        RetrievalControls source = RetrievalControls.defaults().withTieBreak("alphabetical");

        RetrievalControls copy = source.withPhaseFilter(Set.of(MatchPhase.GRAPH));

        assertThat(copy.tieBreak()).isEqualTo("alphabetical");
    }

    @Test
    void appendixPlacementDefaultsToNullAndIsNotValidated() {
        assertThat(RetrievalControls.defaults().appendixPlacement()).isNull();
        // FR-018: no validation here — an unknown name resolves to the default at request time.
        assertThat(RetrievalControls.defaults().withAppendixPlacement("no-such-strategy")
                .appendixPlacement()).isEqualTo("no-such-strategy");
    }

    @Test
    void callsFacetWidensDefaultToFalseOnTheRecord() {
        // Feature 343 (FR-009 / contract §4): the RECORD default. The tool schemas, tool parses and CLI
        // commands are asserted to agree in CallsFacetWidenControlsParityTest — deliberately in one place
        // each, because the graphExpand split (record false, served true) happened by nobody asserting the
        // agreement at all.
        assertThat(RetrievalControls.defaults().includeMentions()).isFalse();
        assertThat(RetrievalControls.defaults().includeMay()).isFalse();
    }

    @Test
    void includeImportOnlyDefaultsToFalseAndBackCompatConstructorKeepsIt() {
        // Feature 490 (FR-013b): the record default, and the 31-argument back-compat constructor the
        // existing positional call sites use.
        assertThat(RetrievalControls.defaults().includeImportOnly()).isFalse();
        RetrievalControls widened = RetrievalControls.defaults().withIncludeImportOnly(true);
        assertThat(widened.includeImportOnly()).isTrue();
        assertThat(widened.withMaxResults(3).includeImportOnly()).isTrue();
        assertThat(widened.withIncludeImportOnly(false)).isEqualTo(RetrievalControls.defaults());
    }

    @Test
    void withPhaseFilterPreservesTheCallsFacetWidens() {
        // The named regression shape, applied to this feature's components: withPhaseFilter is the wither
        // formatted differently from its fifteen siblings, and it is the one feature 310 dropped a
        // component in. It is also the LAST wither the search tool calls, so a drop here reaches the
        // service.
        RetrievalControls source = RetrievalControls.defaults()
                .withIncludeMentions(true).withIncludeMay(true);

        RetrievalControls copy = source.withPhaseFilter(Set.of(MatchPhase.GRAPH));

        assertThat(copy.includeMentions()).isTrue();
        assertThat(copy.includeMay()).isTrue();
    }

    @Test
    void theTwoCallsFacetWidensAreIndependentComponents() {
        // FR-007: a single strict/lenient switch is a defect. If the two were ever collapsed onto one
        // field, this cell fails.
        RetrievalControls mentionsOnly = RetrievalControls.defaults().withIncludeMentions(true);
        assertThat(mentionsOnly.includeMentions()).isTrue();
        assertThat(mentionsOnly.includeMay()).isFalse();

        RetrievalControls mayOnly = RetrievalControls.defaults().withIncludeMay(true);
        assertThat(mayOnly.includeMentions()).isFalse();
        assertThat(mayOnly.includeMay()).isTrue();
    }

    @Test
    void theBackCompatConstructorAtThePriorAritySetsBothWidensFalse() {
        // 219 positional `new RetrievalControls(` sites exist repo-wide. The record's own documented
        // mitigation for widening is a back-compat constructor at the prior canonical signature; this
        // asserts the 24-arg form still exists AND defaults both new components to false rather than
        // leaving them to whatever the compiler picked.
        RetrievalControls priorArity = new RetrievalControls(0.5, 7, 4096, 3, 4, 50, false,
                Set.of("calls"), Set.of("java.class"), DetailLevel.FULL, distinctiveFilters(), true, true,
                true, Confidence.EXACT, Set.of(MatchPhase.GRAPH), true, true, false, true, true, true,
                "trailing", "alphabetical");

        assertThat(priorArity.includeMentions()).isFalse();
        assertThat(priorArity.includeMay()).isFalse();
        assertThat(priorArity.tieBreak()).isEqualTo("alphabetical");
        assertThat(priorArity.appendixPlacement()).isEqualTo("trailing");
    }

    private static List<String> componentsOtherThan(String withMethodName) {
        String target = Character.toLowerCase(withMethodName.charAt(4)) + withMethodName.substring(5);
        List<String> components = new ArrayList<>();
        for (var component : RetrievalControls.class.getRecordComponents()) {
            if (!component.getName().equals(target)) {
                components.add(component.getName());
            }
        }
        return components;
    }

    private static Object read(RetrievalControls controls, String component) {
        try {
            return RetrievalControls.class.getMethod(component).invoke(controls);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("could not read component " + component, e);
        }
    }

    /** A value DIFFERENT from the distinctive fixture's, so the copy is observably a change. */
    private static Object sampleArgumentFor(Parameter parameter) {
        Class<?> type = parameter.getType();
        if (type.equals(boolean.class)) {
            return false;
        }
        if (type.equals(int.class)) {
            return 11;
        }
        if (type.equals(double.class)) {
            return 0.75;
        }
        if (type.equals(String.class)) {
            return "reserved-budget";
        }
        if (type.equals(Confidence.class)) {
            return Confidence.INFERRED;
        }
        if (type.equals(DetailLevel.class)) {
            return DetailLevel.SUMMARY;
        }
        if (type.equals(QueryFilters.class)) {
            return QueryFilters.empty(); // different from distinctiveFilters(), so the copy is a change
        }
        if (type.equals(Set.class)) {
            return Set.of();
        }
        if (type.equals(GroupBy.class)) {
            return GroupBy.NONE; // different from the distinctive fixture's FILE
        }
        throw new AssertionError("unhandled withX parameter type: " + type
                + " — extend this switch rather than skipping the method, or the new copy method "
                + "escapes the preservation check entirely");
    }
}
