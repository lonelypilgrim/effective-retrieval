package io.effective.retrieval.mcp;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 389 (FR-006, contract C4): the population of readers of the shared page default is pinned
 * against SOURCE, not against a list someone remembered. The first draft of the roster listed
 * {@code list-clusters} from a truncated grep line; it pages by its own constant. A roster that is
 * not checked against the code is exactly the kind of "verified" claim that was wrong by one in 387.
 *
 * <p>Two questions, answered from the text of the surfaces: which MCP tools and CLI commands read
 * {@code RetrievalControls.defaults().maxResults()} (the record default the sibling pins hold at 20),
 * and — once the constant exists — which read {@code SearchPageDefault.ROWS} (exactly the two search
 * fallbacks). Comment lines are excluded so a javadoc mention cannot count as a reader.
 */
class SharedPageDefaultReaderCensusTest {

    private static final Path MCP_TOOLS = Path.of("src", "main", "java", "io", "effective", "retrieval", "mcp", "tools");
    private static final Path MCP_MAIN = Path.of("src", "main", "java", "io", "effective", "retrieval", "mcp");
    private static final Path CLI_MAIN = Path.of("..", "retrieval-cli", "src", "main", "java", "io", "effective",
            "retrieval", "cli");

    private static final Pattern ROWS_READER = Pattern.compile("SearchPageDefault\\.ROWS");

    private static final Pattern RECORD_DEFAULT_READER =
            Pattern.compile("defaults(\\(\\))?\\.maxResults\\(\\)");
    /** A class-level field declaration; a reader inside one is attributed to `field:NAME`, not to the
     *  method that happens to precede it (the CLI's usage text names the default and is such a reader). */
    private static final Pattern FIELD_HEADER = Pattern.compile(
            "^    (?:(?:public |private |protected )?static final )[\\w.<>\\[\\]]+ (\\w+)\\s*=");
    /** 388's method-header splitter: modifiers optional, a non-space return type, then the name. */
    private static final Pattern METHOD_HEADER = Pattern.compile(
            "^    (?:(?:public |private |protected |static |final |synchronized )+)?[\\w.<>\\[\\]?][\\w.<>\\[\\], ?]* (\\w+)\\(");

    /** MCP tools whose omitted-maxResults page follows the record default. */
    static final Set<String> MCP_RECORD_READERS = Set.of(
            "ImpactTool", "ExplainRelatedTool", "TraceFromEntrypointTool", "TraceFromTableTool");

    /** CLI command methods whose omitted --max-results follows the record default. */
    static final Set<String> CLI_RECORD_READERS = Set.of(
            "impact", "explain", "traceFromEntrypoint", "traceFromTable");

    /** Named absentees: they page by their own constants and must never join the roster silently. */
    static final Set<String> CLI_NON_READERS = Set.of("traverse", "listClusters");

    private static boolean isCode(String line) {
        String t = line.strip();
        return !(t.startsWith("//") || t.startsWith("*") || t.startsWith("/*"));
    }

    private static Set<String> mcpToolClassesReading(Pattern reader) throws IOException {
        Set<String> out = new TreeSet<>();
        try (Stream<Path> files = Files.list(MCP_TOOLS)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                for (String line : Files.readAllLines(file)) {
                    if (isCode(line) && reader.matcher(line).find()) {
                        out.add(file.getFileName().toString().replace(".java", ""));
                        break;
                    }
                }
            }
        }
        return out;
    }

    private static Set<String> cliMethodsReading(Pattern reader) throws IOException {
        Set<String> out = new TreeSet<>();
        String current = "<none>";
        for (String line : Files.readAllLines(CLI_MAIN.resolve("JavaRetrievalCli.java"))) {
            Matcher field = FIELD_HEADER.matcher(line);
            Matcher header = METHOD_HEADER.matcher(line);
            if (field.find()) {
                current = "field:" + field.group(1);
            } else if (header.find()) {
                current = header.group(1);
            }
            if (isCode(line) && reader.matcher(line).find()) {
                out.add(current);
            }
        }
        return out;
    }

    private static List<String> linesReading(Path file, Pattern reader) throws IOException {
        List<String> out = new ArrayList<>();
        for (String line : Files.readAllLines(file)) {
            if (isCode(line) && reader.matcher(line).find()) {
                out.add(line.strip());
            }
        }
        return out;
    }

    @Test
    void theMcpToolsReadingTheRecordDefaultAreExactlyTheRoster() throws IOException {
        assertThat(mcpToolClassesReading(RECORD_DEFAULT_READER)).isEqualTo(new TreeSet<>(MCP_RECORD_READERS));
    }

    @Test
    void theCliCommandsReadingTheRecordDefaultAreExactlyTheRoster() throws IOException {
        Set<String> readers = cliMethodsReading(RECORD_DEFAULT_READER);
        assertThat(readers).isEqualTo(new TreeSet<>(CLI_RECORD_READERS));
        assertThat(readers).doesNotContainAnyElementsOf(CLI_NON_READERS);
    }

    @Test
    void theRowsConstantIsReadOnlyByTheTwoSearchFallbacks() throws IOException {
        // A sibling tool importing the search constant would move with it (contract C4); the record-
        // default census above cannot see that, so the constant has its own reader roster.
        assertThat(mcpToolClassesReading(ROWS_READER)).containsExactly("SearchArtifactsTool");
        // The search command's fallback, and the usage text that names the default — nothing else.
        assertThat(cliMethodsReading(ROWS_READER)).containsExactly("field:SEARCH_USAGE", "search");
    }

    @Test
    void theFacadesAndTheServerMainReadNoPageDefault() throws IOException {
        assertThat(linesReading(MCP_MAIN.resolve("McpRetrievalFacade.java"), RECORD_DEFAULT_READER)).isEmpty();
        assertThat(linesReading(MCP_MAIN.resolve("McpServerMain.java"), RECORD_DEFAULT_READER)).isEmpty();
        assertThat(linesReading(CLI_MAIN.resolve("RetrievalCliFacade.java"), RECORD_DEFAULT_READER)).isEmpty();
    }

    @Test
    void theCensusIsNotVacuous() throws IOException {
        // Eight readers survive the move of the two search fallbacks; a detector that finds fewer has
        // stopped reading the source, not found a cleaner codebase.
        int found = mcpToolClassesReading(RECORD_DEFAULT_READER).size() + cliMethodsReading(RECORD_DEFAULT_READER).size();
        assertThat(found).isGreaterThanOrEqualTo(8);
        assertThat(cliMethodsReading(Pattern.compile("TRAVERSE_DEFAULT_MAX_PATHS")))
                .as("traverse pages by its own constant, which is why it is absent from the roster")
                .contains("traverse");
        assertThat(cliMethodsReading(Pattern.compile("ListClustersRequest\\.DEFAULT_MAX_RESULTS")))
                .contains("listClusters");
    }
}
