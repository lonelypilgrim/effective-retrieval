package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.ControlDefaultDivergence.Kind;
import io.effective.retrieval.core.api.model.ControlDefaultDivergence.Layer;
import java.util.HashSet;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 401 (FR-007, FR-007a, FR-007b) — the registry entry's construction contract.
 *
 * <p>Every invariant here exists because the thing it forbids is how the record this type replaces
 * went wrong. An entry with no deciding feature is a comment; an entry whose two values are equal
 * claims a divergence that is not there; a {@code RESOLVED_EQUIVALENT} entry with no resolver is a
 * promise the guard would have to take on trust.
 */
class ControlDefaultDivergenceTest {

    private static ControlDefaultDivergence split(String control, String tool) {
        return new ControlDefaultDivergence(control, tool, Kind.INTENDED_SPLIT,
                Layer.RECORD, false, Layer.MCP_OBSERVED, true, "314", "flipped at the served surfaces",
                null);
    }

    @Test
    @DisplayName("a well-formed INTENDED_SPLIT entry constructs")
    void wellFormedEntryConstructs() {
        ControlDefaultDivergence entry = split("graphExpand", "search_artifacts");

        assertThat(entry.control()).isEqualTo("graphExpand");
        assertThat(entry.id()).isEqualTo("MCP_OBSERVED search_artifacts.graphExpand");
        assertThat(entry.covers("graphExpand", "search_artifacts", Layer.MCP_OBSERVED)).isTrue();
        assertThat(entry.covers("graphExpand", "search_artifacts", Layer.CLI_OBSERVED))
                .as("an MCP entry must not claim the CLI surface's divergence for the same control")
                .isFalse();
    }

    @Test
    @DisplayName("FR-007: a blank decidingFeature fails construction")
    void blankDecidingFeatureFails() {
        assertThatThrownBy(() -> new ControlDefaultDivergence("graphExpand", "search_artifacts",
                Kind.INTENDED_SPLIT, Layer.RECORD, false, Layer.MCP_OBSERVED, true, "  ", "because",
                null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("decidingFeature");
    }

    @Test
    @DisplayName("FR-007: a blank reason fails construction")
    void blankReasonFails() {
        assertThatThrownBy(() -> new ControlDefaultDivergence("graphExpand", "search_artifacts",
                Kind.INTENDED_SPLIT, Layer.RECORD, false, Layer.MCP_OBSERVED, true, "314", "",
                null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reason");
    }

    @Test
    @DisplayName("FR-007b: RESOLVED_EQUIVALENT without a resolver fails construction")
    void resolvedEquivalentWithoutResolverFails() {
        assertThatThrownBy(() -> new ControlDefaultDivergence("queryMode", "search_artifacts",
                Kind.RESOLVED_EQUIVALENT, Layer.DECLARED_SCHEMA, "auto", Layer.MCP_OBSERVED, null,
                "384", "one resolver maps null to auto", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("resolver itself");
    }

    @Test
    @DisplayName("FR-007b: a non-RESOLVED_EQUIVALENT entry may NOT carry a resolver")
    void otherKindsMayNotCarryAResolver() {
        // Otherwise a split could be quietly turned into a resolved-equivalence by attaching a
        // function, and the stronger rule would silently replace the weaker one.
        assertThatThrownBy(() -> new ControlDefaultDivergence("graphExpand", "search_artifacts",
                Kind.INTENDED_SPLIT, Layer.RECORD, false, Layer.MCP_OBSERVED, true, "314", "because",
                UnaryOperator.identity()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not carry a resolver");
    }

    @Test
    @DisplayName("an entry whose two values are EQUAL claims a divergence that does not exist")
    void equalValuesFailConstruction() {
        assertThatThrownBy(() -> new ControlDefaultDivergence("roleDemote", "search_artifacts",
                Kind.INTENDED_SPLIT, Layer.RECORD, true, Layer.MCP_OBSERVED, true, "296", "because",
                null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("EQUAL");
    }

    @Test
    @DisplayName("the toLayer must be an OBSERVED layer — the registry never records a schema-only pair")
    void toLayerMustBeObserved() {
        assertThatThrownBy(() -> new ControlDefaultDivergence("graphExpand", "search_artifacts",
                Kind.INTENDED_SPLIT, Layer.RECORD, false, Layer.DECLARED_SCHEMA, true, "314", "x",
                null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("toLayer");
    }

    @Test
    @DisplayName("INTENDED_SPLIT compares the RECORD, RESOLVED_EQUIVALENT the DECLARED schema")
    void eachKindPinsItsOwnLeftHandLayer() {
        assertThatThrownBy(() -> new ControlDefaultDivergence("graphExpand", "search_artifacts",
                Kind.INTENDED_SPLIT, Layer.DECLARED_SCHEMA, false, Layer.MCP_OBSERVED, true, "314",
                "x", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("compares the RECORD");

        assertThatThrownBy(() -> new ControlDefaultDivergence("queryMode", "search_artifacts",
                Kind.RESOLVED_EQUIVALENT, Layer.RECORD, "auto", Layer.MCP_OBSERVED, null, "384", "x",
                UnaryOperator.identity()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DECLARED schema");
    }

    @Test
    @DisplayName("no two registry entries name the same (control, tool, layer, kind)")
    void theRegistryHasNoDuplicateEntries() {
        Set<String> seen = new HashSet<>();

        for (ControlDefaultDivergence entry : ControlDefaultDivergences.INTENDED) {
            // Keyed on the KIND too, since `unregistered` now treats a RESOLVED_EQUIVALENT entry as
            // not claiming an L1 split: one control on one tool may legitimately carry a row on each
            // axis, and this must not read that as a duplicate.
            assertThat(seen.add(entry.id() + "/" + entry.kind()))
                    .as("two entries claim %s at the same kind; the guard would then be satisfied "
                            + "by whichever it found first, and the other could say anything",
                            entry.id())
                    .isTrue();
        }
    }

    @Test
    @DisplayName("claiming() finds nothing for a control no entry covers")
    void claimingReturnsNullWhenNothingCovers() {
        assertThat(ControlDefaultDivergences.claiming(
                "__no_such_control__", "search_artifacts", Layer.MCP_OBSERVED)).isNull();
    }
}
