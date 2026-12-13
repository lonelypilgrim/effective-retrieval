package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Constructor;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 402 (FR-001, FR-002): the 30th control, {@code subjectAnchor}, defaults to {@code false} on every
 * positional constructor and on {@link RetrievalControls#defaults()}, and its wither touches nothing else.
 *
 * <p>The constructor sweep is REFLECTIVE rather than a hand-written list of arities. The pre-impl gate
 * found the first draft's list named nine arities where the record has nineteen; a list goes stale the
 * day somebody adds an overload, a reflection over {@code getConstructors()} does not. The count is
 * asserted so that a constructor added later is a deliberate edit of this test, not a silent widening.
 */
class RetrievalControlsSubjectAnchorTest {

    /**
     * Every positional constructor after feature 407: 20 back-compatible forms plus the canonical. 407's
     * 30-arg form (ending in subjectAnchor) TAKES subjectAnchor, so the sweep asserts it carries the value
     * rather than defaulting it.
     */
    private static final int EXPECTED_CONSTRUCTOR_COUNT = 24; // feature 490 added the 31-arg form, 506 the 32-arg, 508 the 33-arg

    private static final int CANONICAL_ARITY = 34;

    /** Feature 506's back-compat form at 490's canonical signature (ending in includeImportOnly). */
    private static final int IMPORT_ONLY_CARRYING_ARITY = 32;

    /** Feature 508's back-compat form at 506's canonical signature (ending in docSink). */
    private static final int DOC_SINK_CARRYING_ARITY = 33;

    /** Feature 407's back-compat form at 402's canonical signature: subjectAnchor is its last parameter. */
    private static final int SUBJECT_ANCHOR_CARRYING_ARITY = 30;

    /** Feature 490's back-compat form at 407's canonical signature (ending in groupBy): it takes subjectAnchor too. */
    private static final int GROUP_BY_CARRYING_ARITY = 31;

    @Test
    void everyBackCompatibleConstructorDefaultsSubjectAnchorToFalse() throws Exception {
        Constructor<?>[] constructors = RetrievalControls.class.getConstructors();
        assertThat(constructors)
                .as("the record's public constructors — a new one is a deliberate edit of this test")
                .hasSize(EXPECTED_CONSTRUCTOR_COUNT);
        List<Integer> swept = new ArrayList<>();
        for (Constructor<?> constructor : constructors) {
            if (constructor.getParameterCount() == CANONICAL_ARITY) {
                continue; // the canonical takes subjectAnchor as a parameter; it is not a defaulting form
            }
            Object[] args = nonDefaultArguments(constructor.getParameters());
            RetrievalControls built = (RetrievalControls) constructor.newInstance(args);
            if (constructor.getParameterCount() == SUBJECT_ANCHOR_CARRYING_ARITY
                    || constructor.getParameterCount() == GROUP_BY_CARRYING_ARITY
                    || constructor.getParameterCount() == IMPORT_ONLY_CARRYING_ARITY
                    || constructor.getParameterCount() == DOC_SINK_CARRYING_ARITY) {
                assertThat(built.subjectAnchor())
                        .as("the 30- and 31-arg constructors take subjectAnchor (passed true) and must carry it")
                        .isTrue();
            } else {
                assertThat(built.subjectAnchor())
                        .as("the %d-arg constructor must default subjectAnchor to false", constructor.getParameterCount())
                        .isFalse();
            }
            // Feature 490: every back-compat form but 506's and 508's predates includeImportOnly, so each must
            // default it to false; 506's 32-arg and 508's 33-arg forms take it (passed true) and must carry it.
            assertThat(built.includeImportOnly())
                    .as("the %d-arg constructor's includeImportOnly", constructor.getParameterCount())
                    .isEqualTo(constructor.getParameterCount() >= IMPORT_ONLY_CARRYING_ARITY);
            // Feature 506: every back-compat form but 508's predates docSink, so each must default it to false;
            // 508's 33-arg form takes it (passed true) and must carry it.
            assertThat(built.docSink())
                    .as("the %d-arg constructor's docSink", constructor.getParameterCount())
                    .isEqualTo(constructor.getParameterCount() == DOC_SINK_CARRYING_ARITY);
            // Feature 508: every back-compat form predates bm25Tail, so each must default it to false.
            assertThat(built.bm25Tail())
                    .as("the %d-arg constructor must default bm25Tail to false", constructor.getParameterCount())
                    .isFalse();
            swept.add(constructor.getParameterCount());
        }
        assertThat(swept).as("every non-canonical form was swept").hasSize(EXPECTED_CONSTRUCTOR_COUNT - 1);
        assertThat(swept).doesNotHaveDuplicates();
        assertThat(RetrievalControls.defaults().subjectAnchor()).isFalse();
    }

    @Test
    void theCanonicalConstructorCarriesSubjectAnchorAsItsLastComponent() {
        RetrievalControls on = new RetrievalControls(0.3, 7, 2048, 5, 6, 150, false,
                Set.of("calls"), Set.of("java.class"), DetailLevel.FULL,
                new QueryFilters(Set.of("java.method"), null, Set.of("a"), Set.of("b"), null, Set.of()),
                true, true, true, Confidence.INFERRED, Set.of(MatchPhase.BM25), true, true, false, true,
                true, true, "trailing", "alphabetical", true, true, "reserved", true, "verbatim", true);
        assertThat(on.subjectAnchor()).isTrue();
        assertThat(on.queryMode()).isEqualTo("verbatim");
    }

    @Test
    void withSubjectAnchorTogglesOnlyThatComponent() {
        RetrievalControls before = new RetrievalControls(0.3, 7, 2048, 5, 6, 150, false,
                Set.of("calls"), Set.of("java.class"), DetailLevel.FULL,
                new QueryFilters(Set.of("java.method"), null, Set.of("a"), Set.of("b"), null, Set.of()),
                true, true, true, Confidence.INFERRED, Set.of(MatchPhase.BM25), true, true, false, true,
                true, true, "trailing", "alphabetical", true, true, "reserved", true, "verbatim");

        RetrievalControls after = before.withSubjectAnchor(true);

        assertThat(after.subjectAnchor()).isTrue();
        assertThat(before.subjectAnchor()).isFalse();
        // Every other component is carried across unchanged — asserted componentwise rather than by a
        // single equals(), which would pass if two components were swapped.
        assertThat(after.minScore()).isEqualTo(before.minScore());
        assertThat(after.maxResults()).isEqualTo(before.maxResults());
        assertThat(after.maxResponseSize()).isEqualTo(before.maxResponseSize());
        assertThat(after.maxHops()).isEqualTo(before.maxHops());
        assertThat(after.maxDepth()).isEqualTo(before.maxDepth());
        assertThat(after.bm25MaxCandidates()).isEqualTo(before.bm25MaxCandidates());
        assertThat(after.includeLowConfidence()).isEqualTo(before.includeLowConfidence());
        assertThat(after.allowedLinkTypes()).isEqualTo(before.allowedLinkTypes());
        assertThat(after.intermediateKinds()).isEqualTo(before.intermediateKinds());
        assertThat(after.detailLevel()).isEqualTo(before.detailLevel());
        assertThat(after.queryFilters()).isEqualTo(before.queryFilters());
        assertThat(after.includeFuzzyMatches()).isEqualTo(before.includeFuzzyMatches());
        assertThat(after.graphExpand()).isEqualTo(before.graphExpand());
        assertThat(after.includeLexical()).isEqualTo(before.includeLexical());
        assertThat(after.minConfidence()).isEqualTo(before.minConfidence());
        assertThat(after.phaseFilter()).isEqualTo(before.phaseFilter());
        assertThat(after.implExpand()).isEqualTo(before.implExpand());
        assertThat(after.recallFloor()).isEqualTo(before.recallFloor());
        assertThat(after.roleDemote()).isEqualTo(before.roleDemote());
        assertThat(after.collapseMembers()).isEqualTo(before.collapseMembers());
        assertThat(after.subjectSeed()).isEqualTo(before.subjectSeed());
        assertThat(after.memberSeed()).isEqualTo(before.memberSeed());
        assertThat(after.appendixPlacement()).isEqualTo(before.appendixPlacement());
        assertThat(after.tieBreak()).isEqualTo(before.tieBreak());
        assertThat(after.includeMentions()).isEqualTo(before.includeMentions());
        assertThat(after.includeMay()).isEqualTo(before.includeMay());
        assertThat(after.appendixWindow()).isEqualTo(before.appendixWindow());
        assertThat(after.semanticGroupExpand()).isEqualTo(before.semanticGroupExpand());
        assertThat(after.queryMode()).isEqualTo(before.queryMode());
        assertThat(after.groupBy()).isEqualTo(before.groupBy());
        assertThat(after.withSubjectAnchor(false)).isEqualTo(before);
    }

    @Test
    void subjectAnchorIsTheThirtiethRecordComponent() {
        // Feature 407 appended groupBy after it, so subjectAnchor is no longer the last component.
        var components = RetrievalControls.class.getRecordComponents();
        assertThat(components).hasSize(34);
        assertThat(components[29].getName()).isEqualTo("subjectAnchor");
        assertThat(components[29].getType()).isEqualTo(boolean.class);
        assertThat(components[30].getName()).isEqualTo("groupBy");
        // Feature 490 appended includeImportOnly after groupBy.
        assertThat(components[31].getName()).isEqualTo("includeImportOnly");
        // Feature 506 appended docSink after includeImportOnly.
        assertThat(components[32].getName()).isEqualTo("docSink");
    }

    /**
     * Non-default, type-appropriate arguments for a positional constructor: every boolean {@code true},
     * every number non-default and valid, sets empty (both {@code Set<String>} and {@code Set<MatchPhase>}
     * erase to {@code Set}, so a populated set of the wrong element type would be heap pollution), enums and
     * strings non-null.
     */
    private static Object[] nonDefaultArguments(Parameter[] parameters) {
        Object[] args = new Object[parameters.length];
        for (int i = 0; i < parameters.length; i++) {
            Class<?> type = parameters[i].getType();
            if (type == double.class) {
                args[i] = 0.5;
            } else if (type == int.class) {
                args[i] = 7;
            } else if (type == boolean.class) {
                args[i] = true;
            } else if (type == Set.class) {
                args[i] = Set.of();
            } else if (type == DetailLevel.class) {
                args[i] = DetailLevel.FULL;
            } else if (type == QueryFilters.class) {
                args[i] = QueryFilters.empty();
            } else if (type == Confidence.class) {
                args[i] = Confidence.EXACT;
            } else if (type == String.class) {
                args[i] = "x";
            } else if (type == GroupBy.class) {
                args[i] = GroupBy.FILE; // feature 490: the 31-arg form is the first back-compat one to take it
            } else {
                throw new IllegalStateException("unhandled constructor parameter type " + type
                        + " — extend this sweep deliberately");
            }
        }
        return args;
    }
}
