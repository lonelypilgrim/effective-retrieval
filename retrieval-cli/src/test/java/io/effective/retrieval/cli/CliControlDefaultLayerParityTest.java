package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ControlDefaultDivergence.Layer;
import io.effective.retrieval.mcp.ControlLayers;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 401 (ROADMAP #314), the CLI half — L1 against L4.
 *
 * <p>The same comparison as the MCP half, through the same {@link ControlLayers} helper, because two
 * copies of a totality check drift and a divergence registered against one surface would come to be
 * read as covering the other. {@code retrieval-cli} takes {@code retrieval-mcp}'s test-jar for that
 * one class and nothing else.
 *
 * <p>The CLI surface is where ROADMAP #314's own premise breaks down. The row names one control on
 * one MCP tool. {@code link-census} hard-wires {@code graphExpand} ON with **no flag at all**
 * ({@code LinkCensusCommand:179}), and nothing had ever observed it: it does not pass its controls
 * through {@link RetrievalCliFacade}, and {@code LinkCensusCommandTest} asserts only the parsed
 * options.
 */
class CliControlDefaultLayerParityTest {

    @TempDir
    Path scratch;

    private CliControlCapture.Observation observed;

    private List<ControlLayers.Cell> cells() {
        if (observed == null) {
            observed = CliControlCapture.observe(scratch);
        }
        List<ControlLayers.Cell> cells = new ArrayList<>();
        observed.captured().forEach((command, controls) ->
                cells.addAll(ControlLayers.cells(command, Layer.CLI_OBSERVED, controls)));
        return cells;
    }

    // ---- FR-014a: coverage over the CANDIDATE set -------------------------------------------------

    @Test
    @DisplayName("FR-014a — every command in the CLI's own inventory has a driver")
    void everyCommandHasADriver() {
        // The candidate set is JavaRetrievalCli.commandNames(), not a frozen list: a golden cannot
        // redden for a command that was never invoked, so a new command building RetrievalControls
        // would be invisible — which is the link-census shape, on the surface it was found on.
        assertThat(CliControlCapture.candidatesWithoutADriver()).isEmpty();
    }

    @Test
    @DisplayName("the only driven names outside the inventory are the two known unlisted aliases")
    void driversOutsideTheInventoryAreExactlyTheKnownGap() {
        // `review-context` and `assemble-review-context` are dispatched at JavaRetrievalCli:197 and
        // are absent from commandNames(), so the "Supported commands" usage line omits them and
        // every commandNames()-driven contract test skips them. Neither builds a RetrievalControls,
        // so neither is this feature's to fix — but a THIRD unlisted name, or these being listed,
        // must be a decision somebody takes rather than a silent change.
        assertThat(CliControlCapture.driversForNonCandidates())
                .containsExactlyInAnyOrderElementsOf(CliControlCapture.KNOWN_UNLISTED_ALIASES);
    }

    @Test
    @DisplayName("no driver sets a control flag")
    void noDriverSetsAControlFlag() {
        // BOTH spellings. The flags that would actually corrupt the observation are the negations —
        // `--no-graph-expand` and `--no-subject-seed`, the two the registry reasons name — because
        // those are how a driver would turn a default-ON posture OFF and make "omitted" a lie.
        Set<String> flagNames = ControlLayers.controls().stream()
                .flatMap(control -> java.util.stream.Stream.of(
                        flagFor(control), "--no-" + flagFor(control).substring(2)))
                .collect(java.util.stream.Collectors.toSet());
        for (Map.Entry<String, String[]> driver : CliControlCapture.drivers().entrySet()) {
            assertThat(List.of(driver.getValue()))
                    .as("%s's driver supplies a control flag, so \"omitted\" would mean \"set\"",
                            driver.getKey())
                    .doesNotContainAnyElementsOf(flagNames);
        }
    }

    /** `graphExpand` -> `--graph-expand`; the CLI spells controls in kebab case. */
    private static String flagFor(String control) {
        return "--" + control.replaceAll("([a-z0-9])([A-Z])", "$1-$2").toLowerCase(java.util.Locale.ROOT);
    }

    // ---- FR-012 / FR-013 ---------------------------------------------------------------------------

    @Test
    @DisplayName("FR-012 — every observed record-vs-CLI divergence is claimed by a registry entry")
    void everyObservedDivergenceIsRegistered() {
        assertThat(ControlLayers.unregistered(cells()))
                .as("an unregistered divergence is a control whose CLI default drifted from the "
                        + "record with nobody deciding it — which is exactly what link-census did")
                .isEmpty();
    }

    @Test
    @DisplayName("FR-013 — every registered CLI divergence is still observed")
    void noRegistryEntryIsStale() {
        assertThat(ControlLayers.staleEntries(Layer.CLI_OBSERVED, cells())).isEmpty();
    }

    @Test
    @DisplayName("SC-005 — link-census's hard-wired graphExpand is OBSERVED, not merely registered")
    void theLinkCensusHardWireIsObserved() {
        List<String> divergingIds = cells().stream()
                .filter(ControlLayers.Cell::diverges)
                .map(cell -> cell.tool() + "." + cell.control())
                .toList();

        assertThat(divergingIds)
                .as("the finding this surface contributed: a command that turns a ranking posture ON "
                        + "with no flag, decided by no feature, seen by nothing")
                .contains("link-census.graphExpand", "search.graphExpand", "search.subjectSeed");
    }

    @Test
    @DisplayName("FR-016 — the CLI half of the matrix is published, divergences first")
    void publishesTheObservedMatrix() {
        List<ControlLayers.Cell> cells = cells();
        List<ControlLayers.Cell> ordered = new ArrayList<>(cells.stream()
                .filter(ControlLayers.Cell::diverges).toList());
        ordered.addAll(cells.stream().filter(cell -> !cell.diverges()).toList());

        System.out.println("=== FR-016 CLI matrix === candidates=" + CliControlCapture.candidates().size()
                + " inPopulation=" + observed.captured().size()
                + " outOfPopulation=" + observed.noControls().size()
                + " controls=" + ControlLayers.controls().size()
                + " divergences=" + cells.stream().filter(ControlLayers.Cell::diverges).count()
                + "\nout of population (no RetrievalControls reached the facade): "
                + observed.noControls()
                + "\n" + ControlLayers.header() + "\n" + ControlLayers.render(ordered));

        assertThat(cells).isNotEmpty();
    }
}
