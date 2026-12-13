package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Feature 440 (US2, FR-005) — a definition must live in the section that references it.
 *
 * <p>{@code get_tool_docs} serves each schema section ({@code output}, {@code params}) on its own, so a
 * consumer resolves {@code #/...} against that section. Four tools shipped references into a root
 * {@code $defs} that is never served (433 fixed one, 440 the other three). Two guards, because the served
 * view cannot see the resource root:
 * <ul>
 *   <li>(a) served closure: every {@code $ref} anywhere in a served section is a local JSON pointer that
 *       resolves inside that section — both {@code #/$defs/} and {@code #/definitions/} spellings are in use;
 *   <li>(b) resource hygiene: no {@code mcp/tools/*.schema.json} carries a root {@code $defs}/{@code definitions}.
 * </ul>
 * The population is the registered full-tier gateway roster, derived, never transcribed.
 */
class ServedSchemaClosureGuardTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> SECTIONS = List.of("output", "params");
    private static final Set<String> TARGETS =
            Set.of("get_architecture", "assemble_fix_context", "assemble_review_context");

    /** A guard finding: what dangles, and how many syntactic occurrences produced the distinct entries. */
    record Scan(Set<String> dangling, int occurrences, Set<String> rootDefinitions) { }

    static Scan scan(ServedSchemas schemas, Function<String, JsonNode> resource) {
        Set<String> dangling = new TreeSet<>();
        Set<String> roots = new TreeSet<>();
        int[] occurrences = {0};
        for (String tool : schemas.names()) {
            for (String section : SECTIONS) {
                JsonNode served = section.equals("output") ? schemas.outputSchema(tool) : schemas.inputSchema(tool);
                walk(served, served, ref -> {
                    occurrences[0]++;
                    dangling.add(tool + "/" + section + "/" + ref);
                });
            }
            JsonNode file = resource.apply(tool);
            for (String key : List.of("$defs", "definitions")) {
                if (file.has(key)) roots.add(tool + "/" + key);
            }
        }
        return new Scan(dangling, occurrences[0], roots);
    }

    /** Every object field and array element, at any depth; reports each $ref that does not resolve. */
    private static void walk(JsonNode section, JsonNode node, java.util.function.Consumer<String> onDangling) {
        if (node.isObject()) {
            JsonNode ref = node.get("$ref");
            if (ref != null && ref.isTextual() && resolve(section, ref.asText()) == null) {
                onDangling.accept(ref.asText());
            }
            node.elements().forEachRemaining(child -> walk(section, child, onDangling));
        } else if (node.isArray()) {
            node.elements().forEachRemaining(child -> walk(section, child, onDangling));
        }
    }

    /** RFC 6901 pointer resolution inside {@code section}; null for a non-local or unresolvable ref. */
    static JsonNode resolve(JsonNode section, String ref) {
        if (!ref.startsWith("#/")) return null;
        JsonNode target = section.at(ref.substring(1));
        return target.isMissingNode() ? null : target;
    }

    private static JsonNode classpathResource(String tool) {
        String path = "mcp/tools/" + tool + ".schema.json";
        try (InputStream in = ToolDocsService.class.getClassLoader().getResourceAsStream(path)) {
            assertThat(in).as("resource %s", path).isNotNull();
            return JSON.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Set<String> gatewayRoster() {
        return McpServerMain.gatewayForTier(true).descriptors().stream().map(PluginToolDescriptor::name)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    @Test
    void everyServedSectionIsSelfContainedAndNoResourceHidesDefinitionsAtItsRoot() {
        ServedSchemas served = ServedSchemas.served();
        assertThat(new TreeSet<>(served.names())).as("population = the registered gateway roster")
                .isEqualTo(gatewayRoster()).containsAll(TARGETS);

        Scan scan = scan(served, ServedSchemaClosureGuardTest::classpathResource);

        assertThat(scan.dangling()).as("a $ref must resolve inside the served section that contains it").isEmpty();
        assertThat(scan.rootDefinitions()).as("root definitions are never served; move them into the section")
                .isEmpty();
    }

    @Test
    void bothReferenceSpellingsInUseResolveAndForeignOrMissingPointersDoNot() throws Exception {
        JsonNode section = JSON.readTree("""
                {"$defs":{"a":{"type":"string"}},"definitions":{"b/c":{"type":"integer"}}}""");
        assertThat(resolve(section, "#/$defs/a")).isNotNull();
        assertThat(resolve(section, "#/definitions/b~1c")).isNotNull();
        assertThat(resolve(section, "#/$defs/missing")).isNull();
        assertThat(resolve(section, "other.json#/$defs/a")).isNull();
        assertThat(resolve(section, "#/definitions/b/c")).isNull();
        // The two real users of #/definitions/ stay resolvable through the production scan.
        ServedSchemas served = ServedSchemas.served();
        assertThat(served.inputSchema("structural_search").toString()).contains("#/definitions/");
        assertThat(served.outputSchema("resolve_symbol").toString()).contains("#/definitions/");
        assertThat(scan(ServedSchemas.over(ToolDocsService::docs, List.of("structural_search", "resolve_symbol")),
                ServedSchemaClosureGuardTest::classpathResource).dangling()).isEmpty();
    }

    @Test
    void danglingRefsPlantedFlatNestedAndInParamsAreEachReported() {
        ServedSchemas real = ServedSchemas.served();
        String tool = "get_architecture";
        BiFunction<String, String, Object> doctored = (name, section) -> {
            ObjectNode node = (ObjectNode) (section.equals("output") ? real.outputSchema(name) : real.inputSchema(name));
            if (section.equals("output")) {
                ((ObjectNode) node.path("properties")).putObject("planted").put("$ref", "#/$defs/flat");
                ((ObjectNode) node.path("properties")).putObject("nested").put("type", "array")
                        .putObject("items").putObject("additionalProperties").put("$ref", "#/$defs/deep");
            } else {
                ((ObjectNode) node.path("properties")).putObject("plantedParam").put("$ref", "#/definitions/p");
            }
            return JSON.convertValue(node, Object.class);
        };
        ServedSchemas sabotaged = ServedSchemas.over(doctored, List.of(tool));
        assertThat(sabotaged.outputSchema(tool).toString()).as("sabotage applied").contains("#/$defs/deep");

        Set<String> baseline = scan(ServedSchemas.over(ToolDocsService::docs, List.of(tool)),
                ServedSchemaClosureGuardTest::classpathResource).dangling();
        assertThat(baseline).as("the real tool is clean, so the subtraction hides nothing").isEmpty();
        Scan doctoredScan = scan(sabotaged, ServedSchemaClosureGuardTest::classpathResource);
        assertThat(doctoredScan.occurrences()).as("one occurrence per planted ref").isEqualTo(3);
        Set<String> found = new TreeSet<>(doctoredScan.dangling());
        found.removeAll(baseline);
        assertThat(found).containsExactly(
                tool + "/output/#/$defs/deep", tool + "/output/#/$defs/flat", tool + "/params/#/definitions/p");
    }

    @Test
    void aRootDefinitionBlockInAResourceIsReported() {
        String tool = "get_architecture";
        Function<String, JsonNode> planted = name -> {
            ObjectNode copy = classpathResource(name).deepCopy();
            copy.putObject("$defs").putObject("orphan").put("type", "string");
            return copy;
        };
        assertThat(planted.apply(tool).has("$defs")).as("sabotage applied").isTrue();

        Scan scan = scan(ServedSchemas.over(ToolDocsService::docs, List.of(tool)), planted);

        assertThat(scan.rootDefinitions()).containsExactly(tool + "/$defs");
    }
}
