package io.effective.retrieval.mcp.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Feature 398 (FR-009) — the single parse seam over SERVED tool schemas.
 *
 * <p>Every conformance guard in this feature reads the schemas through here, and here reads
 * {@link ToolDocsService#docs(String, String)} — the view an agent actually receives — never the
 * {@code mcp/tools/*.schema.json} resource on disk. The distinction is the point: feature 312
 * established there is no JSON-Schema validator on the dispatch path, so a guard that reads the
 * resource file is asserting about a document nobody serves.
 *
 * <p>The docs source is <b>injectable</b> so sabotage S4 can substitute a doctored served view with
 * the resource untouched and observe that every guard follows the stub. A guard that bypasses this
 * seam passes the seam's own self-test while failing that plant.
 *
 * <p>Populations are <b>derived</b> here, never transcribed (FR-008): {@link #pInput()} is "declares
 * a projectRoot property" and {@link #pOutput()} is "has an output branch with a top-level data
 * property". Feature 397 shipped counts in prose that went stale silently; a derived population
 * cannot.
 */
public final class ServedSchemas {

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * P-EXEMPT — the retrieval controls that are default-less BY CONTRACT, enumerated exactly once
     * in this repository (FR-011, FR-012).
     *
     * <p>Scope: these are {@code search_artifacts}' registry-backed retrieval controls. The constant
     * is not global — no other tool declares them — and both consumers apply it to that tool only.
     *
     * <p>Their effective rule is chosen at request time and only when expansion is on, so declaring
     * a concrete default would state something false about every request that leaves expansion off.
     * {@code maxDepth} is deliberately NOT a member: it happens to declare no default today, but
     * nothing contracts it to stay that way, and ROADMAP {@code #270} miscounted it as one of these.
     */
    public static final Set<String> EXEMPT_FROM_DEFAULT =
            Set.of("appendixPlacement", "tieBreak", "appendixWindow");

    /**
     * The declared types Rule 1 can remove. Feature 399: {@code array}/{@code object}/{@code string}
     * are the empty-collection cases and {@code null} is removed unconditionally
     * ({@code ResponseJson.stripEmpties}). {@code boolean} and {@code integer} are deliberately NOT
     * members — {@code ResponseJsonTest.preservesBooleanFalseAndZero} pins that {@code false} and
     * {@code 0} survive, so an absent boolean or integer is a producer gap rather than a strip.
     */
    public static final Set<String> RULE_1_DROPPABLE_TYPES =
            Set.of("array", "object", "string", "null");

    /** The MADD deferral envelope's keys. A page carrying these is not a success page. */
    public static final Set<String> DEFERRAL_ENVELOPE_KEYS =
            Set.of("status", "resultHandle", "snapshotId", "meta");

    private final BiFunction<String, String, Object> docsSource;
    private final List<String> names;

    ServedSchemas(BiFunction<String, String, Object> docsSource, List<String> names) {
        this.docsSource = docsSource;
        this.names = List.copyOf(names);
    }

    /** The seam over the real served view. */
    public static ServedSchemas served() {
        return new ServedSchemas(ToolDocsService::docs, ToolDocsService.toolNames());
    }

    /** The seam over a substituted served view — sabotage S4, and nothing else. */
    public static ServedSchemas over(BiFunction<String, String, Object> docsSource, List<String> names) {
        return new ServedSchemas(docsSource, names);
    }

    public List<String> names() {
        return names;
    }

    public JsonNode inputSchema(String tool) {
        return JSON.valueToTree(docsSource.apply(tool, "params"));
    }

    public JsonNode outputSchema(String tool) {
        return JSON.valueToTree(docsSource.apply(tool, "output"));
    }

    /** Declared input properties, in served order. */
    public Map<String, JsonNode> inputProperties(String tool) {
        return propertiesOf(inputSchema(tool));
    }

    /** Declared input {@code required} list; empty when the schema declares none. */
    public List<String> inputRequired(String tool) {
        return requiredOf(inputSchema(tool));
    }

    /**
     * The declared {@code default} for one input property. {@link Optional#empty()} means the key
     * carries NO {@code default}; a present-but-null default is a different thing and stays present.
     */
    public Optional<JsonNode> declaredDefault(String tool, String property) {
        JsonNode prop = inputProperties(tool).get(property);
        if (prop == null || !prop.has("default")) {
            return Optional.empty();
        }
        return Optional.of(prop.get("default"));
    }

    /** One branch of a tool's output schema. A schema without {@code oneOf} has exactly one. */
    public record OutputBranch(String tool, int index, List<String> required,
                               Map<String, JsonNode> properties, JsonNode node) {

        /**
         * Whether this branch declares a top-level {@code data} property. This identifies the
         * SUCCESS BRANCH OF A SCHEMA — it must never be used to classify a served PAGE, because
         * {@code data} is itself Rule-1-droppable and is absent from a zero-row success page.
         */
        public boolean declaresData() {
            return properties.containsKey("data");
        }
    }

    /**
     * A property's declared type as a SET, so {@code "type": ["string","null"]} is
     * {@code {string, null}} rather than the empty string.
     *
     * <p>Feature 398's residual emitter read {@code path("type").asText("")} and scored every union
     * type as non-droppable — 20 keys across 8 tools, and precisely the ones most at risk, since a
     * nullable key can serialize as {@code null} and Rule 1 removes that unconditionally.
     */
    public static Set<String> declaredTypes(JsonNode declared) {
        if (declared == null) {
            return Set.of();
        }
        JsonNode type = declared.path("type");
        if (type.isTextual()) {
            return Set.of(type.asText());
        }
        if (type.isArray()) {
            Set<String> out = new java.util.LinkedHashSet<>();
            type.forEach(n -> out.add(n.asText()));
            return out;
        }
        return Set.of();
    }

    /**
     * Whether Rule 1 can explain a key's absence. INTERSECTS, never subset or equals: a
     * {@code ["boolean","null"]} key is droppable through {@code null} even though {@code boolean}
     * alone is not.
     */
    public static boolean isRule1Droppable(Set<String> declaredTypes) {
        return declaredTypes.stream().anyMatch(RULE_1_DROPPABLE_TYPES::contains);
    }

    /** A true origin deferral declares status=deferred; the reader's status enum remains a control carrier. */
    public List<OutputBranch> nonDeferralBranches(String tool) {
        return outputBranches(tool).stream().filter(b -> !(b.properties().containsKey("resultHandle")
                && "deferred".equals(b.node().path("properties").path("status").path("const").asText()))).toList();
    }

    public List<OutputBranch> outputBranches(String tool) {
        JsonNode schema = outputSchema(tool);
        List<OutputBranch> branches = new ArrayList<>();
        JsonNode oneOf = schema.path("oneOf");
        if (oneOf.isArray()) {
            for (int i = 0; i < oneOf.size(); i++) {
                JsonNode b = oneOf.get(i);
                branches.add(new OutputBranch(tool, i, requiredOf(b), propertiesOf(b), b));
            }
        } else {
            branches.add(new OutputBranch(tool, 0, requiredOf(schema), propertiesOf(schema), schema));
        }
        return branches;
    }

    /**
     * Feature 399 (FR-003) — the branch a served page claims, by BEST MATCH over declared type.
     *
     * <p>The page claims the non-deferral branch with the fewest {@code required} keys absent from
     * {@code wireKeys}, <b>counting only absences Rule 1 could explain</b>. A tie throws.
     *
     * <p>Two properties of this rule are load-bearing and easy to get wrong:
     * <ul>
     *   <li><b>Best match, not exact.</b> At HEAD the Class-A keys this feature exists to find are
     *       still {@code required} and still absent, so an "all present" rule selects nothing on
     *       every page and reports "no branch" instead of the miss.</li>
     *   <li><b>Ignore by declared TYPE, not by an exemption list.</b> The exemption set is derived
     *       from a classification that only exists once a branch is chosen, so consulting it here is
     *       circular. Type is readable from the schema alone.</li>
     * </ul>
     */
    public OutputBranch selectBranch(String tool, Set<String> wireKeys) {
        List<OutputBranch> candidates = nonDeferralBranches(tool);
        if (candidates.isEmpty()) {
            throw new IllegalArgumentException(tool + " declares no non-deferral output branch");
        }
        int best = Integer.MAX_VALUE;
        List<OutputBranch> winners = new ArrayList<>();
        for (OutputBranch branch : candidates) {
            // Feature 518: a branch that declares a non-object type (get_tool_docs' manual string, examples array)
            // cannot claim a page that has keys.
            String declaredType = branch.node().path("type").asText("");
            if (!declaredType.isEmpty() && !"object".equals(declaredType)) continue;
            // Required constants are branch discriminators; an absent one cannot claim this page.
            if (branch.required().stream().anyMatch(key -> !wireKeys.contains(key)
                    && branch.properties().getOrDefault(key, JSON.createObjectNode()).has("const"))) continue;
            // A simple presence exclusion is decidable from keys. Do not treat a value-aware
            // `not` (e.g. resolve_symbol's status constraints) as a forbidden key list.
            JsonNode not = branch.node().path("not");
            if (not.size() == 1 && not.path("required").isArray()) {
                boolean excluded = true;
                for (JsonNode key : not.get("required")) excluded &= wireKeys.contains(key.asText());
                if (excluded) continue;
            }
            // Feature 507: `not: {anyOf: [{required: [k1]}, {required: [k2]}, ...]}` excludes the branch when ANY
            // ki is on the wire -- the exact JSON-Schema meaning for single-key `required` disjuncts. Without it a
            // marked resolve_symbol NONE page ties NONE with UNAVAILABLE at 0 misses.
            if (not.size() == 1 && not.path("anyOf").isArray() && anyOfSingleKeyRequired(not.get("anyOf"))) {
                boolean excluded = false;
                for (JsonNode disjunct : not.get("anyOf")) {
                    excluded |= wireKeys.contains(disjunct.get("required").get(0).asText());
                }
                if (excluded) continue;
            }
            // Feature 523: a top-level `anyOf: [{required: [k1]}, {required: [k2]}, ...]` makes the branch claim a
            // page only when SOME ki is on the wire -- the exact JSON-Schema meaning, decidable from keys.
            // trace_boundary_flow's forward and reverse branches discriminate this way; without it a no-rows page
            // ties forward, reverse and no-rows at 0 misses.
            JsonNode anyOf = branch.node().path("anyOf");
            if (anyOf.isArray() && anyOfSingleKeyRequired(anyOf)) {
                boolean claimed = false;
                for (JsonNode disjunct : anyOf) {
                    claimed |= wireKeys.contains(disjunct.get("required").get(0).asText());
                }
                if (!claimed) continue;
            }
            int misses = 0;
            for (String key : branch.required()) {
                if (wireKeys.contains(key)) {
                    continue;
                }
                Set<String> types = declaredTypes(branch.properties().get(key));
                // An absence counts toward "this is not the branch" when Rule 1 could explain it OR
                // when the key declares no type at all. Feature 399 shipped the first form only, and
                // a no-match `resolve_symbol` page then selected the `unique` branch — because
                // `unique` declares no `type` and its absence was invisible to this loop.
                if (types.isEmpty() || isRule1Droppable(types)) {
                    misses++;
                }
            }
            if (misses < best) {
                best = misses;
                winners.clear();
                winners.add(branch);
            } else if (misses == best) {
                winners.add(branch);
            }
        }
        if (winners.size() > 1) {
            throw new IllegalStateException(tool + ": " + winners.size() + " non-deferral branches "
                    + "tie at " + best + " Rule-1-explicable misses; the page does not identify one. "
                    + "Picking by declaration order would decide this tool's `required` edits by "
                    + "accident, so this fails instead.");
        }
        if (winners.isEmpty()) throw new IllegalStateException(tool + ": no eligible non-deferral branch");
        return winners.get(0);
    }

    private static boolean anyOfSingleKeyRequired(JsonNode anyOf) {
        for (JsonNode disjunct : anyOf) {
            if (disjunct.size() != 1 || !disjunct.path("required").isArray() || disjunct.get("required").size() != 1) {
                return false;
            }
        }
        return anyOf.size() > 0;
    }

    /** The branch a success page claims: the one declaring {@code data}. */
    public OutputBranch successBranch(String tool) {
        return outputBranches(tool).stream()
                .filter(OutputBranch::declaresData)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        tool + " declares no output branch carrying a top-level 'data' property; "
                                + "it is not in pOutput() and has no success branch to gate"));
    }

    // ---- derived populations (FR-008: derived, never transcribed) --------------------------------

    /** P-INPUT — every tool declaring a {@code projectRoot} input property. */
    public List<String> pInput() {
        return names.stream().filter(t -> inputProperties(t).containsKey("projectRoot")).toList();
    }

    /** P-OUTPUT — every tool with an output branch declaring a top-level {@code data} property. */
    public List<String> pOutput() {
        return names.stream()
                .filter(t -> outputBranches(t).stream().anyMatch(OutputBranch::declaresData))
                .toList();
    }

    /**
     * P-DEFAULT — every {@code tool.property} pair declaring a {@code default}, in served order.
     */
    public List<String> pDefault() {
        List<String> out = new ArrayList<>();
        for (String tool : names) {
            inputProperties(tool).forEach((name, prop) -> {
                if (prop.has("default")) {
                    out.add(tool + "." + name);
                }
            });
        }
        return out;
    }

    // ---- the FR-008 report figures --------------------------------------------------------------

    /** Top-level {@code required} keys across every output branch of one tool. */
    public int topLevelRequiredCount(String tool) {
        return outputBranches(tool).stream().mapToInt(b -> b.required().size()).sum();
    }

    /**
     * Required keys reachable by a RECURSIVE walk of the output schema — the population ROADMAP
     * {@code #299} counted. Reported (FR-008), never gated: a {@code required} block nested inside a
     * {@code data[]} row describes an object the schema never claims is always present.
     */
    public int nestedRequiredCount(String tool) {
        return walkRequired(outputSchema(tool));
    }

    private static int walkRequired(JsonNode node) {
        if (node == null || !node.isObject()) {
            return 0;
        }
        int total = requiredOf(node).size();
        for (JsonNode child : propertiesOf(node).values()) {
            total += walkRequired(child);
        }
        for (String key : List.of("items", "additionalProperties")) {
            total += walkRequired(node.has(key) ? node.get(key) : null);
        }
        for (String key : List.of("oneOf", "anyOf", "allOf")) {
            JsonNode arr = node.path(key);
            if (arr.isArray()) {
                for (JsonNode b : arr) {
                    total += walkRequired(b);
                }
            }
        }
        return total;
    }

    private static Map<String, JsonNode> propertiesOf(JsonNode schema) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        JsonNode props = schema == null ? null : schema.path("properties");
        if (props != null && props.isObject()) {
            props.fields().forEachRemaining(e -> out.put(e.getKey(), e.getValue()));
        }
        return out;
    }

    private static List<String> requiredOf(JsonNode schema) {
        List<String> out = new ArrayList<>();
        JsonNode req = schema == null ? null : schema.path("required");
        if (req != null && req.isArray()) {
            req.forEach(n -> out.add(n.asText()));
        }
        return out;
    }
}
