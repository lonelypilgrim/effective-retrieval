package io.effective.retrieval.mcp.golden;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.mcp.OutputClosureReplyTest;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 498 US3 (FR-008, TQ-007) — every stored golden that a reader treats as a tool's CURRENT expected
 * output validates against that tool's SERVED {@code outputSchema}, after {@code *Defaults} restoration.
 * A golden that no rule classifies fails the test, so a new one cannot go unchecked.
 *
 * <p>The published census ({@code target/498-golden-census.json}) lists every file with its class, tool,
 * reason and violation count; {@code -Dgolden498.census=true} also writes the committed copy
 * {@code retrieval-mcp/src/test/resources/498/golden-census.md}, which the normal run must reproduce exactly.
 */
class StoredGoldenConformanceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    static final String TSV = "retrieval-mcp/src/test/resources/498/golden-classification.tsv";
    static final String CENSUS = "retrieval-mcp/src/test/resources/498/golden-census.md";
    private static final int DETAIL_CAP = 5;

    record Outcome(GoldenClassification.Classified c, List<SchemaValidator.Violation> violations) {
    }

    static List<Outcome> run(Path repo, List<GoldenClassification.Classified> classified, ServedSchemas served) {
        List<Outcome> out = new ArrayList<>();
        for (GoldenClassification.Classified c : classified) {
            List<SchemaValidator.Violation> v = List.of();
            if (c.rule().kind() == GoldenClassification.Kind.CURRENT) {
                v = validate(repo.resolve(c.file()), c.rule(), served);
            }
            out.add(new Outcome(c, v));
        }
        return out;
    }

    static List<SchemaValidator.Violation> validate(Path file, GoldenClassification.Rule rule, ServedSchemas served) {
        JsonNode doc;
        try {
            doc = JSON.readTree(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return List.of(new SchemaValidator.Violation("", "parse", e.getMessage()));
        }
        JsonNode reply;
        try {
            reply = unwrap(doc, rule.unwrap());
        } catch (IOException | IllegalArgumentException e) {
            return List.of(new SchemaValidator.Violation("", "unwrap", e.getMessage()));
        }
        return SchemaValidator.validate(served.outputSchema(rule.tool()), OutputClosureReplyTest.restore(reply));
    }

    /**
     * 498 final-review fold: a rule whose tool is misspelled, or names a tool without an {@code outputSchema},
     * would be validated against the {@code {"type":"object"}} fallback ({@code ToolDocsService.output}) and pass
     * every file. Each rule that names a tool must name a served one whose output schema says more than that.
     */
    static List<String> toolProblems(List<GoldenClassification.Classified> classified, ServedSchemas served) {
        java.util.Set<String> seen = new java.util.TreeSet<>();
        List<String> problems = new ArrayList<>();
        JsonNode trivial = JSON.createObjectNode().put("type", "object");
        for (GoldenClassification.Classified c : classified) {
            String tool = c.rule().tool();
            if (tool.isBlank() || !seen.add(tool)) {
                continue;
            }
            if (!served.names().contains(tool)) {
                problems.add("line " + c.rule().line() + ": `" + tool + "` is not a served tool");
            } else if (trivial.equals(served.outputSchema(tool))) {
                problems.add("line " + c.rule().line() + ": `" + tool + "` serves no outputSchema beyond {type:object}");
            }
        }
        return problems;
    }

    /** The reply inside a stored file, per the rule's {@code unwrap} ({@link GoldenClassification#UNWRAPS}). */
    static JsonNode unwrap(JsonNode doc, String unwrap) throws IOException {
        return switch (unwrap) {
            case "none" -> doc;
            case "text-field" -> {
                if (!doc.path("text").isTextual()) {
                    throw new IllegalArgumentException("text-field: no string `text` member");
                }
                yield JSON.readTree(doc.path("text").asText());
            }
            default -> throw new IllegalArgumentException("unknown unwrap `" + unwrap + "`");
        };
    }

    @Test
    void everyCurrentGoldenConformsToItsToolsServedSchema() throws IOException {
        Path repo = GoldenRoots.repoRoot();
        GoldenClassification table = GoldenClassification.load(repo.resolve(TSV));
        List<GoldenClassification.Classified> classified =
                table.classify(GoldenRoots.discover(repo, GoldenRoots.ROOTS, GoldenRoots.FILES));
        assertThat(GoldenClassification.historicalProblems(repo, classified)).isEmpty();

        ServedSchemas served = ServedSchemas.served();
        assertThat(toolProblems(classified, served)).as("every rule names a served tool with a real outputSchema")
                .isEmpty();
        List<Outcome> outcomes = run(repo, classified, served);
        writeCensus(repo, outcomes);

        List<String> failures = new ArrayList<>();
        for (Outcome o : outcomes) {
            if (!o.violations().isEmpty()) {
                failures.add(o.c().file() + " (" + o.c().rule().tool() + "): "
                        + o.violations().stream().limit(DETAIL_CAP).toList()
                        + (o.violations().size() > DETAIL_CAP ? " … +" + (o.violations().size() - DETAIL_CAP) : ""));
            }
        }
        assertThat(failures).as("current goldens failing their served outputSchema").isEmpty();
        assertThat(outcomes.stream().filter(o -> o.c().rule().kind() == GoldenClassification.Kind.CURRENT).count())
                .as("the validated set is not empty").isGreaterThanOrEqualTo(20);
    }

    @Test
    void aDoctoredGoldenFailsWithTheFilePointerAndKeyword(@TempDir Path tmp) throws IOException {
        Path repo = GoldenRoots.repoRoot();
        GoldenClassification table = GoldenClassification.load(repo.resolve(TSV));
        String source = "retrieval-mcp/src/test/resources/whynot254/explain-related-found-path-golden.json";
        GoldenClassification.Rule rule = table.classify(List.of(source)).getFirst().rule();
        ObjectNode golden = (ObjectNode) JSON.readTree(Files.readString(repo.resolve(source)));
        ServedSchemas served = ServedSchemas.served();
        assertThat(validate(repo.resolve(source), rule, served)).as("the untouched golden is clean").isEmpty();

        ObjectNode missing = golden.deepCopy();
        // Feature 518: generationId left the path branch's `required` (a self-reference reply loads no snapshot);
        // `from` is still required on every path reply.
        missing.remove("from");
        Path m = tmp.resolve("missing.json");
        Files.writeString(m, JSON.writeValueAsString(missing));
        assertThat(validate(m, rule, served)).anySatisfy(v -> {
            assertThat(v.pointer()).isEqualTo("");
            assertThat(v.keyword()).isEqualTo("required");
            assertThat(v.detail()).isEqualTo("missing `from`");
        });

        ObjectNode wrong = golden.deepCopy();
        wrong.put("truncated", "no");
        Path w = tmp.resolve("wrong.json");
        Files.writeString(w, JSON.writeValueAsString(wrong));
        assertThat(validate(w, rule, served)).anySatisfy(v -> {
            assertThat(v.pointer()).isEqualTo("/truncated");
            assertThat(v.keyword()).isEqualTo("type");
        });
    }

    @Test
    void aTextFieldCaptureIsValidatedAsTheReplyItCarries(@TempDir Path tmp) throws IOException {
        // 498 fold after the master merge: 483's live-page captures wrap the served text in a
        // {request, text} object. Validated without unwrapping, the wrapper (not the reply) would be
        // checked; this control doctors the REPLY inside `text` and requires the failure to surface.
        Path repo = GoldenRoots.repoRoot();
        GoldenClassification table = GoldenClassification.load(repo.resolve(TSV));
        String source = "tests/fixtures/public-inputs/adapter-goldens/483/live-applied.json";
        GoldenClassification.Rule rule = table.classify(List.of(source)).getFirst().rule();
        assertThat(rule.unwrap()).isEqualTo("text-field");
        ServedSchemas served = ServedSchemas.served();
        assertThat(validate(repo.resolve(source), rule, served)).as("the untouched capture is clean").isEmpty();

        ObjectNode capture = (ObjectNode) JSON.readTree(Files.readString(repo.resolve(source)));
        ObjectNode reply = (ObjectNode) JSON.readTree(capture.path("text").asText());
        reply.put("generationId", 498);
        capture.put("text", JSON.writeValueAsString(reply));
        Path d = tmp.resolve("doctored.json");
        Files.writeString(d, JSON.writeValueAsString(capture));
        assertThat(validate(d, rule, served)).as("the doctored reply inside `text` fails at its own pointer")
                .anySatisfy(v -> {
                    assertThat(v.pointer()).isEqualTo("/generationId");
                    assertThat(v.keyword()).isEqualTo("type");
                });

        capture.remove("text");
        Files.writeString(d, JSON.writeValueAsString(capture));
        assertThat(validate(d, rule, served)).extracting(SchemaValidator.Violation::keyword).containsExactly("unwrap");
    }

    @Test
    void aRuleNamingAnUnservedOrSchemaLessToolIsRefused() throws IOException {
        GoldenClassification table = GoldenClassification.load(GoldenRoots.repoRoot().resolve(TSV));
        GoldenClassification.Rule real = table.classify(
                List.of("retrieval-mcp/src/test/resources/whynot254/explain-related-found-path-golden.json"))
                .getFirst().rule();
        ServedSchemas served = ServedSchemas.served();
        assertThat(toolProblems(List.of(withTool(real, real.tool())), served)).as("control: the real tool").isEmpty();
        assertThat(toolProblems(List.of(withTool(real, "explain_relatd")), served))
                .singleElement().asString().contains("`explain_relatd` is not a served tool");
        ServedSchemas schemaLess = ServedSchemas.over((tool, part) -> "output".equals(part)
                ? JSON.createObjectNode().put("type", "object") : JSON.createObjectNode(), List.of(real.tool()));
        assertThat(toolProblems(List.of(withTool(real, real.tool())), schemaLess))
                .singleElement().asString().contains("serves no outputSchema beyond {type:object}");
    }

    private static GoldenClassification.Classified withTool(GoldenClassification.Rule r, String tool) {
        return new GoldenClassification.Classified("x.json", new GoldenClassification.Rule(r.line(), r.pattern(),
                r.kind(), tool, r.unwrap(), r.reason(), r.reader(), r.sha256(), r.oracle()));
    }

    @Test
    void aWrongTypedHoistedDefaultIsCaughtOnlyAfterRestoration(@TempDir Path tmp) throws IOException {
        // T024 sabotage, mutant 11: with restore() as the identity this file stayed green. The row schema
        // and dataDefaults are both open objects, so an unrestored golden validates whatever its defaults
        // hold. This control is the case restoration exists for: a value hoisted into dataDefaults that is
        // wrong for the ROWS it is merged into (FR-011's row = {...dataDefaults, ...row}).
        Path repo = GoldenRoots.repoRoot();
        GoldenClassification table = GoldenClassification.load(repo.resolve(TSV));
        String source = "tests/fixtures/public-inputs/adapter-goldens/407/search-flat.golden.json";
        GoldenClassification.Rule rule = table.classify(List.of(source)).getFirst().rule();
        assertThat(rule.kind()).isEqualTo(GoldenClassification.Kind.CURRENT);
        ServedSchemas served = ServedSchemas.served();
        assertThat(validate(repo.resolve(source), rule, served)).as("the untouched golden is clean").isEmpty();

        ObjectNode golden = (ObjectNode) JSON.readTree(Files.readString(repo.resolve(source)));
        assertThat(golden.path("data").size()).as("rows to merge into").isPositive();
        ObjectNode doctored = golden.deepCopy();
        ((ObjectNode) doctored.path("dataDefaults")).put("matchedTokens", "not-an-array");
        Path d = tmp.resolve("hoisted.json");
        Files.writeString(d, JSON.writeValueAsString(doctored));

        assertThat(SchemaValidator.validate(served.outputSchema(rule.tool()), doctored))
                .as("unrestored, the open dataDefaults object accepts it").isEmpty();
        // Restored, every row carries a string matchedTokens; the payload branch of the served oneOf
        // rejects it, so the reply matches neither branch. The same document, only restoration differs.
        assertThat(validate(d, rule, served)).extracting(SchemaValidator.Violation::keyword).contains("oneOf");
    }

    private static void writeCensus(Path repo, List<Outcome> outcomes) throws IOException {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Outcome o : outcomes) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("file", o.c().file());
            row.put("class", o.c().rule().kind().name().toLowerCase(java.util.Locale.ROOT));
            row.put("tool", o.c().rule().tool());
            row.put("reason", o.c().rule().reason());
            row.put("reader", o.c().rule().reader());
            row.put("violations", o.violations().size());
            rows.add(row);
        }
        Path target = repo.resolve("retrieval-mcp/target/498-golden-census.json");
        Files.createDirectories(target.getParent());
        Files.writeString(target, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(rows));
        // 498 final-review fold: the committed census IS the pinned classification. Reordering rules or
        // widening an exclusion moves files between classes, so the computed census must equal the
        // committed one unless it is being regenerated on purpose.
        StringBuilder md = new StringBuilder("# Golden census (498 US3)\n\nGenerated by "
                + "`StoredGoldenConformanceTest` under `-Dgolden498.census=true`. Do not edit by hand.\n\n");
        Map<String, Integer> counts = GoldenClassification.counts(outcomes.stream().map(Outcome::c).toList());
        md.append("Totals: ").append(counts).append(", files ").append(outcomes.size()).append("\n\n");
        md.append("| File | Class | Tool | Reason | Reader | Violations |\n|---|---|---|---|---|---|\n");
        for (Map<String, Object> r : rows) {
            md.append("| `").append(r.get("file")).append("` | ").append(r.get("class")).append(" | ")
                    .append(r.get("tool")).append(" | ").append(r.get("reason")).append(" | ")
                    .append(r.get("reader")).append(" | ").append(r.get("violations")).append(" |\n");
        }
        // Beside golden-classification.tsv, not in the feature's evidence folder: a later feature that adds or
        // reclassifies a golden regenerates a test resource, never 498's archived evidence (agy r2 fold).
        Path ev = repo.resolve(CENSUS);
        if (Boolean.getBoolean("golden498.census")) {
            Files.createDirectories(ev.getParent());
            Files.writeString(ev, md.toString());
        } else {
            assertThat(md.toString()).as("the computed census equals the committed %s "
                    + "(regenerate with -Dgolden498.census=true when a golden is added or reclassified)", ev)
                    .isEqualTo(Files.readString(ev, StandardCharsets.UTF_8));
        }
    }
}
