package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.ControlDefaultDivergence;
import io.effective.retrieval.core.api.model.ControlDefaultDivergence.Layer;
import io.effective.retrieval.core.api.model.ControlDefaultDivergences;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Feature 401 — the ONE comparison both surface guards use (FR-012, FR-013, plan §Constitution).
 *
 * <p>The MCP guard lives beside this class and the CLI guard reaches it through
 * {@code retrieval-mcp}'s test-jar, so the two totality checks are literally the same code. Written
 * twice they would drift, and a divergence registered against one surface would eventually be read
 * as covering the other.
 *
 * <p><b>The control population is reflected, never listed</b> (FR-009). A component added to
 * {@link RetrievalControls} by a later feature enters this guard without an edit here; a guard that
 * enumerated the twenty-nine names as literals would silently stop covering the thirtieth.
 */
public final class ControlLayers {

    /** L1 — the record layer, read once. */
    public static final RetrievalControls RECORD = RetrievalControls.defaults();

    private static final List<RecordComponent> COMPONENTS =
            List.of(RetrievalControls.class.getRecordComponents());

    private ControlLayers() {
    }

    /** P-CONTROL — every record component name, in declaration order. */
    public static List<String> controls() {
        return COMPONENTS.stream().map(RecordComponent::getName).toList();
    }

    /** One component's value, by name, through its accessor. No type-specific logic. */
    public static Object valueOf(RetrievalControls controls, String control) {
        RecordComponent component = COMPONENTS.stream()
                .filter(c -> c.getName().equals(control))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        control + " is not a RetrievalControls component"));
        try {
            return component.getAccessor().invoke(controls);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("cannot read " + control, ex);
        }
    }

    /**
     * One observed cell of the matrix.
     *
     * @param tool the served tool name or CLI command name, with a form suffix where one served name
     *     has more than one control-bearing handle
     * @param layer which observed layer this is
     * @param control the record component
     * @param recordValue L1
     * @param observed the captured value
     */
    public record Cell(String tool, Layer layer, String control, Object recordValue, Object observed) {

        public boolean diverges() {
            return !Objects.equals(recordValue, observed);
        }

        public String id() {
            return layer + " " + tool + "." + control;
        }

        /** Rendered so a `null` is distinguishable from the string "null" and from an empty set. */
        private static String show(Object value) {
            if (value == null) {
                return "null";
            }
            if (value instanceof String string) {
                return '"' + string + '"';
            }
            return String.valueOf(value);
        }

        public String render() {
            return "| `%s` | `%s` | %s | %s | %s | %s |".formatted(tool, control, layer,
                    show(recordValue), show(observed), diverges() ? "**DIVERGES**" : "=");
        }
    }

    /** Every control's cell for one captured controls object. */
    public static List<Cell> cells(String tool, Layer layer, RetrievalControls observed) {
        List<Cell> cells = new ArrayList<>();
        for (String control : controls()) {
            cells.add(new Cell(tool, layer, control, valueOf(RECORD, control), valueOf(observed, control)));
        }
        return cells;
    }

    /**
     * FR-012 — every divergence no registry entry claims.
     *
     * <p>The served name is used for the lookup, not the form-suffixed one: a registry entry names a
     * tool, and a tool with two handles is one tool.
     */
    public static List<String> unregistered(List<Cell> cells) {
        return cells.stream()
                .filter(Cell::diverges)
                .filter(cell -> {
                    // A RESOLVED_EQUIVALENT entry lives on the L2-vs-L3 axis and must NOT be able to
                    // claim an L1-vs-L3 split. `queryMode`'s entry has toLayer = MCP_OBSERVED, so
                    // without this filter a record default that later moved off `null` while the
                    // parse kept it would be silently claimed by that entry — and `staleEntries`
                    // skips the kind by design, so nothing else would look. Latent at HEAD (both
                    // sides are null), found by both final reviewers.
                    ControlDefaultDivergence entry = ControlDefaultDivergences.claiming(
                            cell.control(), servedName(cell.tool()), cell.layer());
                    return entry == null
                            || entry.kind() == ControlDefaultDivergence.Kind.RESOLVED_EQUIVALENT;
                })
                .map(cell -> "%s: record=%s observed=%s — NO registry entry claims this"
                        .formatted(cell.id(), Cell.show(cell.recordValue()), Cell.show(cell.observed())))
                .toList();
    }

    /**
     * FR-013 — every registry entry for this layer whose divergence is no longer observed.
     *
     * <p><b>Symmetric, deliberately unlike feature 400's asymmetric totality guard.</b> There, a
     * registered-but-unobserved code was merely unexercised. Here it means a layer was collapsed,
     * which is a served-behaviour change for all forty {@code RetrievalControls.defaults()} call
     * sites — the population ROADMAP #314's Refuse clause protects.
     *
     * <p>{@code RESOLVED_EQUIVALENT} entries are skipped: they live on the L2-vs-L3 axis and their
     * two values are not the pair this method compares.
     */
    public static List<String> staleEntries(Layer layer, List<Cell> cells) {
        List<Cell> diverging = cells.stream().filter(Cell::diverges).toList();
        List<String> stale = new ArrayList<>();
        for (ControlDefaultDivergence entry : ControlDefaultDivergences.INTENDED) {
            if (entry.toLayer() != layer
                    || entry.kind() == ControlDefaultDivergence.Kind.RESOLVED_EQUIVALENT) {
                continue;
            }
            List<Cell> matches = diverging.stream()
                    // The LAYER too: both callers pass single-layer cells today, but a stitched list
                    // would otherwise let a CLI cell satisfy an MCP entry.
                    .filter(cell -> cell.layer() == layer
                            && servedName(cell.tool()).equals(entry.tool())
                            && cell.control().equals(entry.control()))
                    .toList();
            if (matches.isEmpty()) {
                stale.add(("%s is registered (%s, decided by %s) but is NOT observed — a divergence "
                        + "that disappeared means a layer was COLLAPSED, which changes served "
                        + "behaviour for every defaults() caller")
                        .formatted(entry.id(), entry.kind(), entry.decidingFeature()));
                continue;
            }
            // The VALUES, not merely the presence of a divergence. Both final reviewers found this
            // independently: without it, `SearchPageDefault.ROWS` moving 30 -> 50 leaves the cell
            // diverging, still claimed and still observed, so both totality guards stay green while
            // the registry goes on publishing `30`. Worse, inverting BOTH layers of a split keeps it
            // a divergence — the entry would then describe the exact opposite of what runs. FR-007
            // says these fields are the contract; unread, they are comments with extra syntax.
            for (Cell cell : matches) {
                if (!Objects.equals(cell.recordValue(), entry.fromValue())
                        || !Objects.equals(cell.observed(), entry.toValue())) {
                    stale.add(("%s says record=%s observed=%s; the run observed %s -> %s on %s")
                            .formatted(entry.id(), entry.fromValue(), entry.toValue(),
                                    cell.recordValue(), cell.observed(), cell.tool()));
                }
            }
        }
        return List.copyOf(stale);
    }

    /**
     * Every form of one served name must build component-wise EQUAL controls.
     *
     * <p>A registry entry names a served tool, and {@link #servedName} strips the form suffix before
     * the lookup — so one entry answers for every handle behind that name. That is only legitimate
     * if the handles agree. `trace_boundary_flow` has two control-bearing handles; without this,
     * a divergence appearing on one would be claimed by an entry documenting the other, and a
     * per-form collapse would never redden {@link #staleEntries} because the sibling form still
     * diverges. Both final reviewers found it; the plan added the forms saying that answering for
     * both from one "would state something the run never checked".
     */
    public static List<String> formsThatDisagree(Map<String, RetrievalControls> captured) {
        Map<String, List<String>> byName = new java.util.LinkedHashMap<>();
        captured.keySet().forEach(form ->
                byName.computeIfAbsent(servedName(form), k -> new ArrayList<>()).add(form));
        List<String> disagreements = new ArrayList<>();
        byName.forEach((name, forms) -> {
            if (forms.size() < 2) {
                return;
            }
            RetrievalControls first = captured.get(forms.get(0));
            for (String other : forms.subList(1, forms.size())) {
                for (String control : controls()) {
                    Object a = valueOf(first, control);
                    Object b = valueOf(captured.get(other), control);
                    if (!Objects.equals(a, b)) {
                        disagreements.add(("%s: %s applies %s, %s applies %s — one registry entry "
                                + "cannot answer for both")
                                .formatted(control, forms.get(0), a, other, b));
                    }
                }
            }
        });
        return List.copyOf(disagreements);
    }

    /** `trace_boundary_flow@entrypoint` names one handle of one served tool; the tool is the name. */
    public static String servedName(String tool) {
        int at = tool.indexOf('@');
        return at < 0 ? tool : tool.substring(0, at);
    }

    /** The matrix table header, so both guards publish the same shape. */
    public static String header() {
        return "| tool / command | control | layer | record (L1) | observed | |\n|---|---|---|---|---|---|";
    }

    public static String render(List<Cell> cells) {
        return cells.stream().map(Cell::render).collect(Collectors.joining("\n"));
    }

    static {
        // A sanity check that costs nothing and would have caught a class of silent breakage: the
        // reflected population must be non-empty and must contain the two controls the whole feature
        // is about. If reflection ever returns nothing, every downstream assertion passes vacuously.
        List<String> names = COMPONENTS.stream().map(RecordComponent::getName).toList();
        if (!names.containsAll(Arrays.asList("graphExpand", "subjectSeed"))) {
            throw new IllegalStateException(
                    "RetrievalControls no longer declares graphExpand/subjectSeed; the reflected "
                            + "population is " + names);
        }
    }
}
