package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.ControlDefaultDivergence;
import io.effective.retrieval.core.api.model.ControlDefaultDivergence.Layer;
import io.effective.retrieval.core.api.model.ControlDefaultDivergences;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 401 (ROADMAP #314), the MCP half — L1 against L3, and L2 against L3.
 *
 * <p>A control's default is stated in up to four places and, before this guard, nothing compared
 * them across the control set. Six mechanisms existed and every one was scoped by hand to the
 * control its own feature shipped;
 * {@code RetrievalControlsBuilderPreservationTest:135-138} says why out loud — the agreement is
 * asserted "deliberately in one place each, because the graphExpand split happened by nobody
 * asserting the agreement at all". That per-feature scoping is the defect: it protects the control
 * whose feature remembered, and nothing else. {@code graphExpand} (314) and then {@code subjectSeed}
 * (319) are what it failed to protect.
 *
 * <p>This is deliberately NOT the same comparison as {@link DeclaredDefaultParityTest}, which
 * observes declared-versus-served black-box, reads no literal, and keeps {@code graphExpand} as a
 * negative control that must come out GREEN because it measures the served layer only. This one
 * measures the RECORD layer, which that guard's javadoc says a check written against would "red on a
 * feature" — correct, and the point: it reds unless the divergence is registered with the feature
 * that decided it.
 */
class McpControlDefaultLayerParityTest {

    private static final ServedSchemas SEAM = ServedSchemas.served();
    private static final McpControlCapture.Observation OBSERVED = McpControlCapture.observe();

    private static List<ControlLayers.Cell> cells() {
        List<ControlLayers.Cell> cells = new ArrayList<>();
        OBSERVED.captured().forEach((form, controls) ->
                cells.addAll(ControlLayers.cells(form, Layer.MCP_OBSERVED, controls)));
        return cells;
    }

    // ---- FR-010: coverage is enforced on the CANDIDATE set, not on P-TOOL -------------------------

    @Test
    @DisplayName("FR-010 — every candidate tool has a driver")
    void everyCandidateHasADriver() {
        // P-TOOL is DEFINED by a successful capture, so "a P-TOOL member with no driver" is empty by
        // construction and can never fail. A new served tool declaring a control-named key with no
        // driver would then be: never invoked, not in P-TOOL, not in the out-of-population set
        // (which is DRIVEN), and absent from the golden — a false green with nothing to see it.
        assertThat(McpControlCapture.candidatesWithoutADriver())
                .as("a served tool declaring a control key and driven by nothing is not out of "
                        + "scope; it is a tool this guard was never extended to")
                .isEmpty();
    }

    @Test
    @DisplayName("FR-010 — no driver names a tool that is not a candidate")
    void noDriverIsStale() {
        assertThat(McpControlCapture.driversForNonCandidates())
                .as("a driver for a tool that declares no control key is a row nobody maintains")
                .isEmpty();
    }

    @Test
    @DisplayName("the candidate set is non-empty and contains the tool the feature is about")
    void theCandidateSetIsReal() {
        assertThat(McpControlCapture.candidates()).contains("search_artifacts");
    }

    // ---- FR-012 / FR-013: the two totality directions ---------------------------------------------

    @Test
    @DisplayName("FR-012 — every observed record-vs-MCP divergence is claimed by a registry entry")
    void everyObservedDivergenceIsRegistered() {
        assertThat(ControlLayers.unregistered(cells()))
                .as("an unregistered divergence is a control whose served default drifted from the "
                        + "record with nobody deciding it — how graphExpand and subjectSeed happened")
                .isEmpty();
    }

    @Test
    @DisplayName("FR-013 — every registered MCP divergence is still observed")
    void noRegistryEntryIsStale() {
        assertThat(ControlLayers.staleEntries(Layer.MCP_OBSERVED, cells()))
                .as("symmetric on purpose: a divergence that DISAPPEARED means a layer was "
                        + "collapsed, which changes served behaviour for every defaults() caller")
                .isEmpty();
    }

    @Test
    @DisplayName("SC-005 — graphExpand and subjectSeed are OBSERVED divergences, not merely registered")
    void theTwoKnownSplitsAreObservedNotJustRegistered() {
        // Without this, the whole guard is satisfiable by an empty capture: unregistered() would
        // return nothing because nothing was observed, and the run would look green. Feature 400
        // called this shape S23 — a constant all-clear printed beside a table it had excluded rows
        // from.
        List<String> divergingIds = cells().stream()
                .filter(ControlLayers.Cell::diverges)
                .map(cell -> cell.tool() + "." + cell.control())
                .toList();

        assertThat(divergingIds)
                .contains("search_artifacts.graphExpand", "search_artifacts.subjectSeed");
    }

    // ---- FR-015 / FR-015a: L2 against L3 -----------------------------------------------------------

    @Test
    @DisplayName("FR-015 — a declared schema default equals the value the tool applies on omission")
    void declaredDefaultsEqualTheAppliedValue() {
        List<String> mismatches = new ArrayList<>();
        Set<String> controls = Set.copyOf(ControlLayers.controls());

        OBSERVED.captured().forEach((form, applied) -> {
            String tool = ControlLayers.servedName(form);
            SEAM.inputProperties(tool).keySet().stream()
                    .filter(controls::contains)
                    .forEach(key -> {
                        Optional<JsonNode> declared = SEAM.declaredDefault(tool, key);
                        if (declared.isEmpty()) {
                            return;
                        }
                        Object applied1 = ControlLayers.valueOf(applied, key);
                        ControlDefaultDivergence entry = ControlDefaultDivergences.claiming(
                                key, tool, Layer.MCP_OBSERVED);
                        if (entry != null
                                && entry.kind() == ControlDefaultDivergence.Kind.RESOLVED_EQUIVALENT) {
                            // FR-015a REPLACES raw equality here rather than adding to it. The
                            // resolver is applied, so a registered pair is checked by a STRONGER
                            // rule, not exempted from this one. Requiring both would red queryMode
                            // at HEAD, where the parse deliberately passes null and one resolution
                            // point maps it to "auto".
                            Object resolved = entry.resolver().apply(applied1);
                            if (!sameValue(resolved, declared.get())) {
                                mismatches.add("%s.%s: declared %s, applied %s, resolver gave %s"
                                        .formatted(tool, key, declared.get(), applied1, resolved));
                            }
                            return;
                        }
                        if (!sameValue(applied1, declared.get())) {
                            mismatches.add(("%s.%s: schema declares %s, the tool applies %s on "
                                    + "omission, and no RESOLVED_EQUIVALENT entry covers the pair")
                                    .formatted(tool, key, declared.get(), applied1));
                        }
                    });
        });

        assertThat(mismatches)
                .as("this is the leg DeclaredDefaultParityTest cannot make: that guard reads no "
                        + "literal by design, so a declared default the parse contradicts on a key "
                        + "inert on its fixture is invisible to it")
                .isEmpty();
    }

    /**
     * Cross-representation equality: a JSON literal against a Java value.
     *
     * <p>Enums are compared by lower-cased name because that is how every schema spells them, and
     * integers by {@code long} because Jackson may hand back either width. This is a comparison of
     * two REPRESENTATIONS of one value, not a re-implementation of any parse.
     */
    private static boolean sameValue(Object applied, JsonNode declared) {
        if (applied == null) {
            return declared.isNull();
        }
        if (applied instanceof Enum<?> enumValue) {
            return declared.isTextual()
                    && declared.asText().equalsIgnoreCase(enumValue.name());
        }
        if (applied instanceof Boolean bool) {
            return declared.isBoolean() && declared.booleanValue() == bool;
        }
        if (applied instanceof Double || applied instanceof Float
                || applied instanceof java.math.BigDecimal) {
            // Fractional components compared as long would truncate BOTH sides to 0: a declared 0.5
            // against an applied 0.25 would PASS. `minScore` is a double and declares no default
            // today; the day it acquires one, this is the comparison FR-015 exists to make.
            return declared.isNumber()
                    && declared.doubleValue() == ((Number) applied).doubleValue();
        }
        if (applied instanceof Number number) {
            return declared.isNumber() && declared.asLong() == number.longValue();
        }
        if (applied instanceof String string) {
            return declared.isTextual() && declared.asText().equals(string);
        }
        // Deliberately loud rather than a guess. The previous fallback string-compared, which for a
        // collection component would have reported a spurious MISMATCH (an empty Set renders "[]"
        // while an array node's asText() is ""), and for anything else would have compared two
        // renderings and called it equality.
        throw new IllegalStateException("no FR-015 comparison is defined for a "
                + applied.getClass().getName() + " (" + applied + ") against declared " + declared
                + "; define one rather than letting the guard guess");
    }

    @Test
    @DisplayName("FR-013 — a RESOLVED_EQUIVALENT entry is not stale either, on BOTH of its values")
    void resolvedEquivalentEntriesAreNotStale() {
        // Found by this feature's own sabotage. `staleEntries` skips RESOLVED_EQUIVALENT — correctly,
        // because those entries live on the L2-vs-L3 axis and its comparison is L1-vs-L3 — and
        // nothing else checked them. Plant S9 removed `queryMode`'s declared default and the only
        // cell that reddened was SC-007's count of feature 398's population, which caught it by
        // ACCIDENT: a run that also added a default elsewhere would have left that count at 83 and
        // this entry silently describing a schema that no longer says what it claims.
        List<String> stale = new ArrayList<>();
        for (ControlDefaultDivergence entry : ControlDefaultDivergences.INTENDED) {
            if (entry.kind() != ControlDefaultDivergence.Kind.RESOLVED_EQUIVALENT
                    || entry.toLayer() != Layer.MCP_OBSERVED) {
                continue;
            }
            Optional<JsonNode> declared = SEAM.declaredDefault(entry.tool(), entry.control());
            if (declared.isEmpty()) {
                stale.add(entry.id() + ": the schema no longer declares a default for this key");
                continue;
            }
            if (!sameValue(entry.fromValue(), declared.get())) {
                stale.add(entry.id() + ": entry says the schema declares " + entry.fromValue()
                        + ", the schema declares " + declared.get());
            }
            // EVERY form, not findFirst() over a salted map: a served name with two handles must
            // not be able to answer from whichever one iteration happened to reach.
            List<Map.Entry<String, RetrievalControls>> forms = OBSERVED.captured().entrySet().stream()
                    .filter(e -> ControlLayers.servedName(e.getKey()).equals(entry.tool()))
                    .toList();
            if (forms.isEmpty()) {
                stale.add(entry.id() + ": the tool is no longer in P-TOOL, so nothing observes it");
            }
            for (Map.Entry<String, RetrievalControls> form : forms) {
                Object applied = ControlLayers.valueOf(form.getValue(), entry.control());
                if (!java.util.Objects.equals(applied, entry.toValue())) {
                    stale.add(entry.id() + ": entry says the tool applies " + entry.toValue()
                            + ", " + form.getKey() + " applies " + applied);
                }
            }
        }

        assertThat(stale)
                .as("a resolved-equivalence whose two literals have moved is a registry row "
                        + "describing a shape that no longer exists")
                .isEmpty();
    }

    @Test
    @DisplayName("FR-012/FR-013 — every form of one served name builds the SAME controls")
    void allFormsOfOneServedNameAgree() {
        // A registry entry names a served TOOL, and the lookup strips the form suffix, so one entry
        // answers for every handle behind that name. That is only legitimate while the handles
        // agree. `trace_boundary_flow` has two control-bearing handles; without this cell a
        // divergence on one would be claimed by an entry documenting the other, and a per-form
        // collapse would never redden the staleness check because the sibling still diverged.
        assertThat(ControlLayers.formsThatDisagree(OBSERVED.captured()))
                .as("two handles behind one served name apply different controls; the registry "
                        + "cannot describe that with one entry, and this guard would answer for "
                        + "both from whichever it read first")
                .isEmpty();
        // Compute the population rather than proxy it: counting forms with an "@" would pass on two
        // DIFFERENT served names carrying one form each, and `formsThatDisagree` would then have
        // compared nothing.
        java.util.Map<String, Long> formsPerName = OBSERVED.captured().keySet().stream()
                .collect(java.util.stream.Collectors.groupingBy(
                        ControlLayers::servedName, java.util.stream.Collectors.counting()));
        assertThat(formsPerName.values().stream().filter(count -> count >= 2).count())
                .as("the cell above is vacuous unless some ONE served name really has two forms; "
                        + "observed forms per name: %s", formsPerName)
                .isGreaterThanOrEqualTo(1);
    }

    // ---- FR-016: publication ------------------------------------------------------------------------

    @Test
    @DisplayName("FR-016 — the MCP half of the matrix is published, divergences first")
    void publishesTheObservedMatrix() {
        List<ControlLayers.Cell> cells = cells();
        List<ControlLayers.Cell> ordered = new ArrayList<>(cells.stream()
                .filter(ControlLayers.Cell::diverges).toList());
        ordered.addAll(cells.stream().filter(cell -> !cell.diverges()).toList());

        System.out.println("=== FR-016 MCP matrix === candidates=" + McpControlCapture.candidates().size()
                + " inPopulation=" + OBSERVED.captured().size()
                + " outOfPopulation=" + OBSERVED.noControls().size()
                + " controls=" + ControlLayers.controls().size()
                + " divergences=" + cells.stream().filter(ControlLayers.Cell::diverges).count()
                + "\nout of population (no RetrievalControls reached the service): "
                + OBSERVED.noControls()
                + "\n" + ControlLayers.header() + "\n" + ControlLayers.render(ordered));

        assertThat(cells).as("an empty matrix makes every assertion above vacuous").isNotEmpty();
    }

    @Test
    @DisplayName("SC-007 — this feature leaves DeclaredDefaultParityTest's population untouched")
    void featureFourZeroEightsPopulationIsUnchanged() {
        // 398 gates 83 declared defaults with 24 frozen witnesses. FR-015 is a DIFFERENT comparison
        // over a bounded intersection; if this feature had moved a schema default or a parse
        // fallback, that guard's numbers would move and this cell would say so.
        // Feature 402: 83 -> 84 with `search_artifacts.subjectAnchor`, a declared default that agrees with
        // the record (false), so the registry gains no entry while the population grows by one.
        // Feature 544 adds the explicit coverage delivery default, outside RetrievalControls.
        assertThat(SEAM.pDefault()).hasSize(90).contains("get_test_coverage.deliveryPolicy");
        // Feature 407: + 1, `search_artifacts.groupBy` (default "none", agrees with the record).
        // Feature 490: + 1, `impact.includeImportOnly` (default false, agrees with the record).
        // Feature 506: + 1, `search_artifacts.docSink` (default false, agrees with the record).
        // Feature 508: + 1, `search_artifacts.bm25Tail` (default false, agrees with the record).
        // Feature 531: + 1, `impact.seedsFromDiff` (default false, agrees with the record).
        // Feature 402: 24 -> 25, `search_artifacts.subjectAnchor` witnessed and frozen (evidence/parity.md).
        // Feature 407: 25 -> 26, `search_artifacts.groupBy` witnessed (files[] vs data[]) and frozen.
        assertThat(DeclaredDefaultParityTest.FROZEN_WITNESSED).hasSize(26);
    }

    @Test
    @DisplayName("A3 — a tool that lands no RetrievalControls is OUT of the population, and named")
    void toolsWithNoControlsAreNamedRatherThanSkipped() {
        assertThat(OBSERVED.noControls())
                .as("traverse declares three control-named keys but they reach the service inside a "
                        + "TraverseQuery, which has no record layer to diverge from")
                .contains("traverse");
        assertThat(OBSERVED.captured()).as("something must be in the population").isNotEmpty();
    }

    /** Sanity: the drivers must not accidentally SET a control key, which would fake the observation. */
    @Test
    @DisplayName("FR-010 — no driver sets a control key")
    void noDriverSetsAControlKey() {
        Set<String> controls = Set.copyOf(ControlLayers.controls());
        for (Map.Entry<String, Map<String, Object>> driver : McpControlCapture.drivers().entrySet()) {
            assertThat(driver.getValue().keySet())
                    .as("%s's driver supplies a control key, so 'omitted' would mean 'set' for it — "
                            + "the trap DeclaredDefaultParityTest's base request hit with maxResults",
                            driver.getKey())
                    .doesNotContainAnyElementsOf(controls);
        }
    }
}
