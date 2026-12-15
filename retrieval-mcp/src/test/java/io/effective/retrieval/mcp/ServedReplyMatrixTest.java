package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.mcp.golden.SchemaValidator;
import io.effective.retrieval.mcp.madd.MaddDeliveryDecision;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Feature 518 (FR-003, FR-004, FR-009; plan D3, D4) — the state table cannot silently skip what a served schema
 * obliges. Obligations are DERIVED from the served schemas, never listed:
 * <ul>
 *   <li>every served tool has states, and the table names no tool that is not served;</li>
 *   <li>every branch of every served output schema has a state bound to it (an N/A never covers a branch);</li>
 *   <li>a success branch declaring {@code diagnostics} obliges a CLEAN and a DIAG state;</li>
 *   <li>a success branch declaring a top-level array obliges a row key, and ROWS and ZERO states;</li>
 *   <li>a success branch declaring a cursor-like key obliges PAGE and LAST states;</li>
 *   <li>each enumerated value of a projection input obliges a state with that projection;</li>
 *   <li>a tool taking an id-like input obliges a NOT_FOUND state;</li>
 *   <li>every MADD origin ({@link MaddDeliveryDecision#SUPPORTED_TOOLS}) obliges a {@code read_cached_result}
 *       state delivering its payload, held to the origin's schema (feature 518 final gate); an origin with a
 *       NOT_FOUND state obliges its not-found payload delivered too, and every branch it serves on F1 outside its
 *       deferral states obliges a delivery held to that branch.</li>
 * </ul>
 * Each obligation is met by a state or listed in {@link ServedReplyStates#NA} with a reason; an N/A that meets no
 * obligation is stale and fails too.
 */
class ServedReplyMatrixTest {

    static final ServedSchemas SERVED = ServedSchemas.served();

    /**
     * Enumerated inputs that never oblige a state: {@code responseFormat} renders non-JSON text that carries no
     * output schema, and {@code deliveryPolicy}'s effect is the deferral branch, obliged as a branch. Every OTHER
     * enumerated input obliges one state per value (plan gate r2): a value that only filters rows is waived by an
     * N/A entry {@code tool/input=*} with that reason, so a projection cannot hide behind an unlisted name.
     */
    static final Set<String> NON_OBLIGING_INPUTS = Set.of("responseFormat", "deliveryPolicy");

    /** Inputs that name something which may not exist. */
    static final Set<String> ID_INPUTS = Set.of("artifactId", "artifactIds", "from", "fromArtifactId",
            "entrypoint", "resultHandle", "name", "targets", "pluginId", "stackTrace", "claims");

    static final Set<String> CURSOR_KEYS = Set.of("cursor", "nextCursor", "continuation");

    static final String MATRIX = "retrieval-mcp/src/test/resources/public-inputs/state-matrix.md";

    @Test
    void theTableCoversExactlyTheServedTools() {
        Set<String> tabled = ServedReplyStates.all().stream().map(ServedReplyStates.State::tool)
                .collect(Collectors.toCollection(TreeSet::new));
        assertThat(tabled).as("FR-004: every served tool has states, and no unserved tool does")
                .isEqualTo(new TreeSet<>(SERVED.names()));
    }

    @Test
    void everyObligationIsServedOrNamedNotApplicable() {
        List<String> unmet = unmet(ServedReplyStates.all(), ServedReplyStates.NA, SERVED);
        assertThat(unmet).as("FR-003 obligations with neither a state nor an N/A reason").isEmpty();
    }

    @Test
    void noNotApplicableEntryIsStale() {
        Set<String> obligations = new TreeSet<>();
        for (String tool : SERVED.names()) {
            obligations.addAll(obligations(tool, SERVED));
        }
        for (String o : List.copyOf(obligations)) {
            if (o.contains("=")) {
                obligations.add(o.substring(0, o.indexOf('=')) + "=*");
            }
        }
        assertThat(new TreeSet<>(ServedReplyStates.NA.keySet())).as("N/A entries that meet no obligation")
                .isSubsetOf(obligations);
    }

    @Test
    void everyKeywordInEveryServedOutputSchemaIsImplementedOrAnAnnotation() {
        assertThat(unsupportedKeywords(SERVED)).as("FR-009: keywords the validator would not check").isEmpty();
    }

    @Test
    void theReviewCopyOfTheMatrixIsCurrent() throws Exception {
        Path file = repoRoot().resolve(MATRIX);
        String rendered = render(ServedReplyStates.all());
        if (Boolean.getBoolean("served518.matrix")) {
            Files.writeString(file, rendered, StandardCharsets.UTF_8);
        }
        assertThat(Files.readString(file, StandardCharsets.UTF_8))
                .as("regenerate with -Dserved518.matrix=true").isEqualTo(rendered);
    }

    // ---- derivation -----------------------------------------------------------------------------------------

    /** Obligation keys a tool's served schema imposes: {@code tool/branch:N}, {@code tool/KIND}, {@code tool/p=v}. */
    static Set<String> obligations(String tool, ServedSchemas served) {
        Set<String> out = new TreeSet<>();
        JsonNode output = served.outputSchema(tool);
        List<JsonNode> branches = ServedReplyConformanceTest.branches(output);
        for (int i = 0; i < branches.size(); i++) {
            out.add(tool + "/branch:" + i);
        }
        JsonNode success = deref(output, branches.get(0));
        JsonNode props = success.path("properties");
        if (props.has("diagnostics")) {
            out.add(tool + "/CLEAN");
            out.add(tool + "/DIAG");
        }
        boolean hasArray = false;
        var names = props.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            if (declaresType(deref(output, props.get(name)), "array") && !name.equals("diagnostics")) {
                hasArray = true;
            }
        }
        if (hasArray) {
            out.add(tool + "/ROWS");
            out.add(tool + "/ZERO");
        }
        JsonNode pageInfo = deref(output, props.path("pageInfo")).path("properties");
        boolean paged = CURSOR_KEYS.stream().anyMatch(props::has) || pageInfo.has("cursor")
                || pageInfo.has("hasMore") || props.has("hasMore");
        if (paged) {
            out.add(tool + "/PAGE");
            out.add(tool + "/LAST");
        }
        JsonNode inputs = served.inputSchema(tool).path("properties");
        var inputNames = inputs.fieldNames();
        while (inputNames.hasNext()) {
            String input = inputNames.next();
            if (NON_OBLIGING_INPUTS.contains(input)) {
                continue;
            }
            for (JsonNode value : inputs.path(input).path("enum")) {
                if (!value.isNull()) {
                    out.add(tool + "/" + input + "=" + value.asText());
                }
            }
        }
        if (ID_INPUTS.stream().anyMatch(inputs::has)) {
            out.add(tool + "/NOT_FOUND");
        }
        return out;
    }

    static List<String> unmet(List<ServedReplyStates.State> states, Map<String, String> na, ServedSchemas served) {
        Set<String> met = new TreeSet<>();
        for (ServedReplyStates.State s : states) {
            met.add(s.tool() + "/branch:" + s.branch());
            s.kinds().forEach(k -> met.add(s.tool() + "/" + k));
            s.projections().forEach(p -> met.add(s.tool() + "/" + p));
        }
        List<String> unmet = new ArrayList<>();
        for (String tool : served.names()) {
            for (String obligation : obligations(tool, served)) {
                boolean branch = obligation.contains("/branch:");
                String wildcard = obligation.contains("=") ? obligation.substring(0, obligation.indexOf('=')) + "=*"
                        : obligation;
                if (!met.contains(obligation) && (branch || !(na.containsKey(obligation)
                        || na.containsKey(wildcard)))) {
                    unmet.add(obligation);
                }
            }
            // Every MADD origin's delivered payload is served through read_cached_result and held to the origin.
            if (tool.equals("read_cached_result")) {
                for (String origin : MaddDeliveryDecision.SUPPORTED_TOOLS) {
                    boolean delivered = states.stream().anyMatch(s -> s.tool().equals(tool)
                            && origin.equals(s.origin()));
                    if (served.names().contains(origin) && !delivered) {
                        unmet.add(tool + "/origin=" + origin);
                    }
                    // Except for coverage, explicit deferral includes failures. An origin that serves a
                    // NOT_FOUND state obliges that reply delivered, held to a branch its not-found states use; and
                    // every branch an origin serves on the shared fixture outside its deferral states obliges a
                    // delivery held to that branch (a byte-bound refusal is direct-only: CAPPED, not F1).
                    List<ServedReplyStates.State> own = states.stream().filter(s -> s.tool().equals(origin)).toList();
                    Set<Integer> nfBranches = new TreeSet<>();
                    own.stream().filter(s -> s.kinds().contains(ServedReplyStates.Kind.NOT_FOUND))
                            .forEach(s -> nfBranches.add(s.branch()));
                    if (origin.equals("get_test_coverage")) {
                        // Unlike other producers a coverage failure has no verified delivery identity.
                        if (own.stream().noneMatch(s -> s.name().equals("directFailure")
                                && s.kinds().contains(ServedReplyStates.Kind.NOT_FOUND) && s.branch() == 0)) {
                            unmet.add(tool + "/origin=" + origin + "/DIRECT_FAILURE");
                        }
                    } else if (!nfBranches.isEmpty() && states.stream().noneMatch(s -> s.tool().equals(tool)
                            && origin.equals(s.origin()) && s.kinds().contains(ServedReplyStates.Kind.NOT_FOUND)
                            && nfBranches.contains(s.originBranch()))) {
                        unmet.add(tool + "/origin=" + origin + "/NOT_FOUND");
                    }
                    Set<Integer> bound = new TreeSet<>();
                    own.stream().filter(s -> s.fixture() == ServedReplyStates.Fixture.F1
                            && !s.name().startsWith("deferral")).forEach(s -> bound.add(s.branch()));
                    for (int b : bound) {
                        if (states.stream().noneMatch(s -> s.tool().equals(tool) && origin.equals(s.origin())
                                && s.originBranch() == b)) {
                            unmet.add(tool + "/origin=" + origin + "#" + b);
                        }
                    }
                }
            }
            String rowKey = ServedReplyStates.ROW_KEY.get(tool);
            if (obligations(tool, served).contains(tool + "/ROWS") && rowKey == null
                    && !na.containsKey(tool + "/ROWS")) {
                unmet.add(tool + "/ROW_KEY");
            }
        }
        return unmet;
    }

    static Set<String> unsupportedKeywords(ServedSchemas served) {
        Set<String> out = new TreeSet<>();
        for (String tool : served.names()) {
            collect(served.outputSchema(tool), out);
        }
        out.removeAll(SchemaValidator.SUPPORTED);
        out.removeAll(SchemaValidator.CONTAINERS);
        out.removeAll(SchemaValidator.ANNOTATIONS);
        return out;
    }

    /** Keywords at schema positions; property names and enum/const/default/example values are not keywords. */
    private static void collect(JsonNode schema, Set<String> out) {
        if (schema.isArray()) {
            schema.forEach(child -> collect(child, out));
            return;
        }
        if (!schema.isObject()) {
            return;
        }
        var fields = schema.fields();
        while (fields.hasNext()) {
            var e = fields.next();
            String k = e.getKey();
            out.add(k);
            switch (k) {
                case "properties", "$defs", "definitions" -> e.getValue().forEach(child -> collect(child, out));
                case "enum", "const", "default", "examples", "required", "description", "title" -> { }
                default -> collect(e.getValue(), out);
            }
        }
    }

    private static boolean declaresType(JsonNode schema, String type) {
        JsonNode t = schema.path("type");
        if (t.isTextual()) {
            return t.asText().equals(type);
        }
        for (JsonNode each : t) {
            if (each.asText().equals(type)) {
                return true;
            }
        }
        return false;
    }

    private static JsonNode deref(JsonNode root, JsonNode node) {
        JsonNode current = node;
        for (int i = 0; i < 16 && current.has("$ref"); i++) {
            current = root.at(current.get("$ref").asText().substring(1));
        }
        return current;
    }

    // ---- review copy ----------------------------------------------------------------------------------------

    static String render(List<ServedReplyStates.State> states) {
        StringBuilder out = new StringBuilder();
        out.append("# Reply-state matrix (FR-003, plan D3)\n\n")
                .append("Generated from `ServedReplyStates` by `ServedReplyMatrixTest` (`-Dserved518.matrix=true`); ")
                .append("the normal run fails if this file is stale. Fixtures: F1 the shared indexed project, F0 ")
                .append("unbound, F2 clustering on with two clusters, F2_EMPTY clustering on with none, PRIVATE a ")
                .append("private copy of F1 (mutating states last), STALE_PLUGIN an unbound gateway with a stale ")
                .append("plugin service line, INDEXING a gateway held inside a forced reindex, COVERAGE JUnit test ")
                .append("methods calling one method, BUDGET COVERAGE with a one-node trace budget, CAPPED a one-tool ")
                .append("gateway with a per-state byte cap (default ").append(ServedReplyConformanceTest.CAP)
                .append(") delegating to F1.\n\n")
                .append("| Tool | State | Fixture | Branch | Kinds | Projections | Proof |\n")
                .append("|---|---|---|--:|---|---|---|\n");
        for (ServedReplyStates.State s : states) {
            out.append("| ").append(s.tool()).append(" | ").append(s.name()).append(" | ").append(s.fixture())
                    .append(" | ").append(s.branch()).append(" | ")
                    .append(s.kinds().stream().map(Enum::name).sorted().collect(Collectors.joining(", ")))
                    .append(" | ").append(String.join(", ", new TreeSet<>(s.projections()))).append(" | ")
                    .append(s.proofText().replace("|", "\\|")).append(" |\n");
        }
        out.append("\n## Not applicable\n\n| Obligation | Reason |\n|---|---|\n");
        new TreeMap<>(ServedReplyStates.NA).forEach((k, v) -> out.append("| ").append(k).append(" | ")
                .append(v.replace("|", "\\|")).append(" |\n"));
        return out.toString();
    }

    static Path repoRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null && !Files.exists(p.resolve("index.sh"))) {
            p = p.getParent();
        }
        if (p == null) {
            throw new IllegalStateException("repository root not found above " + Path.of("").toAbsolutePath());
        }
        return p;
    }
}
