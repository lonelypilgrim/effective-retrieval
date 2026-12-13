package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Feature 518 (FR-006, plan D14) — the dispositions are tested, not reviewed. Every row of
 * {@code evidence/dispositions.tsv} is checked against the SERVED schema and the state table:
 * <ul>
 *   <li>{@code removed-from-required}: the key is no longer guaranteed at that pointer, and either the nearest
 *       enclosing description names it ({@code omitted-when-empty}) or another alternative at the same level
 *       requires or names it ({@code family-split});</li>
 *   <li>{@code added-to-required}: the key is required there;</li>
 *   <li>{@code new-branch}: the branch exists and at least one state is bound to it;</li>
 *   <li>{@code enum-extended}: the enum at the pointer lists the key; {@code nested-oneOf}: the node is a
 *       {@code oneOf} whose alternatives pin the key to distinct constants;</li>
 *   <li>every state the row cites exists for that tool.</li>
 * </ul>
 * {@code measurement/required-diff.py} closes the other direction: the TSV lists every {@code required} change
 * between the merge base and the head, so no unlisted removal can hide behind this test.
 */
class ServedReplyDispositionTest {

    static final String TSV = "retrieval-mcp/src/test/resources/public-inputs/dispositions.tsv";

    record Row(String tool, String branch, String pointer, String key, String disposition, String reason,
            String states) {
        String id() {
            return tool + " b" + branch + " " + pointer + " " + key + " (" + disposition + ")";
        }
    }

    static List<Row> rows() throws Exception {
        List<String> lines = Files.readAllLines(ServedReplyMatrixTest.repoRoot().resolve(TSV), StandardCharsets.UTF_8);
        assertThat(lines.get(0)).isEqualTo("tool\tbranch\tpointer\tkey\tdisposition\treason\tstate\tsource");
        List<Row> out = new ArrayList<>();
        for (String line : lines.subList(1, lines.size())) {
            if (line.isBlank()) {
                continue;
            }
            String[] c = line.split("\t", -1);
            assertThat(c).as(line).hasSize(8);
            out.add(new Row(c[0], c[1], c[2], c[3], c[4], c[5], c[6]));
        }
        return out;
    }

    private final ServedSchemas served = ServedSchemas.served();

    @Test
    void everyDispositionHoldsOnTheServedSchema() throws Exception {
        List<Row> rows = rows();
        assertThat(rows).as("an empty table proves nothing").isNotEmpty();
        assertThat(rows.stream().filter(r -> r.disposition().equals("removed-from-required")))
                .as("the table carries the removals it exists to check").isNotEmpty();
        List<String> problems = new ArrayList<>();
        for (Row r : rows) {
            switch (r.disposition()) {
                case "removed-from-required" -> checkRemoved(r, problems);
                case "added-to-required" -> {
                    if (!required(node(r)).contains(r.key())) {
                        problems.add(r.id() + ": not required");
                    }
                }
                case "new-branch" -> {
                    int b = Integer.parseInt(r.branch());
                    if (b >= branches(r.tool()).size()) {
                        problems.add(r.id() + ": no such branch");
                    }
                    boolean bound = ServedReplyStates.all().stream()
                            .anyMatch(s -> s.tool().equals(r.tool()) && s.branch() == b);
                    if (!bound) {
                        problems.add(r.id() + ": no state is bound to the new branch");
                    }
                }
                case "enum-extended" -> {
                    boolean listed = false;
                    for (JsonNode v : node(r).path("enum")) {
                        listed |= v.asText().equals(r.key());
                    }
                    if (!listed) {
                        problems.add(r.id() + ": the enum does not list it");
                    }
                }
                case "nested-oneOf" -> {
                    // Discriminated as claimed: each alternative pins the key (the TSV's key column) to a distinct const.
                    Set<String> consts = new HashSet<>();
                    List<JsonNode> alts = alternatives(node(r));
                    alts.forEach(a -> consts.add(a.path("properties").path(r.key()).path("const").toString()));
                    if (alts.size() < 2 || consts.size() != alts.size() || consts.contains("")) {
                        problems.add(r.id() + ": not a oneOf discriminated by a const " + r.key());
                    }
                }
                case "removed-branch" -> { }
                default -> problems.add(r.id() + ": unknown disposition");
            }
        }
        assertThat(problems).as("dispositions that do not hold on the served schema").isEmpty();
    }

    @Test
    void everyCitedStateExists() throws Exception {
        Map<String, Set<String>> states = ServedReplyStates.all().stream().collect(Collectors.groupingBy(
                ServedReplyStates.State::tool, Collectors.mapping(ServedReplyStates.State::name, Collectors.toSet())));
        List<String> problems = new ArrayList<>();
        for (Row r : rows()) {
            if (r.states().equals("-")) {
                if (!r.disposition().equals("removed-branch")) {
                    problems.add(r.id() + ": cites no state");
                }
                continue;
            }
            for (String name : r.states().split(",")) {
                Set<String> known = states.getOrDefault(r.tool(), Set.of());
                boolean ok = name.endsWith("*")
                        ? known.stream().anyMatch(k -> k.startsWith(name.substring(0, name.length() - 1)))
                        : known.contains(name);
                if (!ok) {
                    problems.add(r.id() + ": unknown state " + name);
                }
            }
        }
        assertThat(problems).as("a disposition must cite the served state that showed it").isEmpty();
    }

    private void checkRemoved(Row r, List<String> problems) {
        JsonNode node = node(r);
        if (guaranteed(node).contains(r.key())) {
            problems.add(r.id() + ": still guaranteed");
            return;
        }
        if (r.reason().equals("family-split")) {
            List<JsonNode> siblings = r.pointer().equals("/") ? branches(r.tool()) : alternatives(node);
            boolean carried = siblings.stream().anyMatch(s -> required(s).contains(r.key())
                    || names(s.path("description").asText(""), r.key()));
            if (!carried) {
                problems.add(r.id() + ": no other alternative requires or names it");
            }
            return;
        }
        if (!names(nearestDescription(r), r.key())) {
            problems.add(r.id() + ": the nearest description does not name it");
        }
    }

    /** The nearest description at or above the pointer; at the pointer itself, its alternatives' count too. */
    private String nearestDescription(Row r) {
        JsonNode branch = branches(r.tool()).get(Integer.parseInt(r.branch()));
        List<JsonNode> chain = new ArrayList<>(List.of(branch));
        if (!r.pointer().equals("/")) {
            JsonNode current = branch;
            for (String part : r.pointer().substring(1).split("/")) {
                current = current.path(part);
                chain.add(current);
            }
        }
        for (int i = chain.size() - 1; i >= 0; i--) {
            JsonNode n = chain.get(i);
            StringBuilder text = new StringBuilder(n.path("description").asText(""));
            alternatives(n).forEach(a -> text.append(' ').append(a.path("description").asText("")));
            if (!text.toString().isBlank()) {
                return text.toString();
            }
        }
        return "";
    }

    private JsonNode node(Row r) {
        JsonNode branch = branches(r.tool()).get(Integer.parseInt(r.branch()));
        return r.pointer().equals("/") ? branch : branch.at(r.pointer());
    }

    private List<JsonNode> branches(String tool) {
        JsonNode output = served.outputSchema(tool);
        List<JsonNode> out = new ArrayList<>();
        if (output.path("oneOf").isArray()) {
            output.get("oneOf").forEach(out::add);
        } else {
            out.add(output);
        }
        return out;
    }

    private static List<JsonNode> alternatives(JsonNode node) {
        List<JsonNode> out = new ArrayList<>();
        node.path("oneOf").forEach(out::add);
        return out;
    }

    private static Set<String> required(JsonNode node) {
        Set<String> out = new HashSet<>();
        node.path("required").forEach(k -> out.add(k.asText()));
        return out;
    }

    /** Keys every reply valid at the node carries: its own `required` plus those all its alternatives share. */
    private static Set<String> guaranteed(JsonNode node) {
        Set<String> out = required(node);
        List<JsonNode> alts = alternatives(node);
        if (!alts.isEmpty()) {
            Set<String> shared = required(alts.get(0));
            alts.forEach(a -> shared.retainAll(required(a)));
            out.addAll(shared);
        }
        return out;
    }

    private static boolean names(String prose, String key) {
        return Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(key) + "(?![A-Za-z0-9_])").matcher(prose).find();
    }
}
