package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 372, FR-016 / SC-008 — the tool counts printed in {@code README.md} and
 * {@code ARCHITECTURE.md} must equal the counts the server actually registers.
 *
 * <p><b>Why the drift survived so long.</b> Both documents stated Core <b>9</b> and
 * <b>26</b> registered against a live surface of <b>13</b> and <b>30</b>, and the numbers had been
 * wrong across several features. Nothing caught them because every assertion in the test suite is
 * <i>computed</i> from the registry — {@code McpServerMainDefaultGatewayTest} asserts 13 and 30 and is
 * correct — while the documents are prose that no test read. A count in prose beside a computed
 * assertion is invisible drift by construction.
 *
 * <p>This test closes that by making the prose an input. It does not restate the numbers: it reads
 * them out of the documents and compares them to the live registry, so the day the surface changes,
 * the documents fail rather than quietly diverge.
 *
 * <p><b>Deliberately not asserted here:</b> the tier *lists* of tool names. Those are checked by
 * {@code McpServerMainDefaultGatewayTest}; duplicating them would be the same fact in two places,
 * which TQ-001 forbids.
 */
class DocumentedToolCountTest {

    /** "Core tier <b>13</b>" / "Core tier (default, 13 tools)" / "**13** core" — the digit near "core". */
    private static final Pattern CORE_COUNT =
            Pattern.compile("(?i)core[^.\\n]{0,24}?\\*{0,2}(\\d{1,3})\\*{0,2}\\s*(?:tools?\\b|\\(default)"
                    + "|\\*{0,2}(\\d{1,3})\\*{0,2}\\s*core\\s*\\(");

    /** "= 30 registered" / "registration is 30" — the digit attached to the word "regist…". */
    private static final Pattern REGISTERED_COUNT =
            Pattern.compile("(?i)(?:=\\s*|is\\s+)\\*{0,2}(\\d{1,3})\\*{0,2}\\s*registered"
                    + "|registration\\s+(?:is|=)\\s*\\*{0,2}(\\d{1,3})\\*{0,2}");

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        while (here != null && !Files.isRegularFile(here.resolve("ARCHITECTURE.md"))) {
            here = here.getParent();
        }
        return here;
    }

    private static List<Integer> matches(String text, Pattern pattern) {
        List<Integer> found = new ArrayList<>();
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            for (int g = 1; g <= m.groupCount(); g++) {
                if (m.group(g) != null) {
                    found.add(Integer.parseInt(m.group(g)));
                }
            }
        }
        return found;
    }

    private static String read(String name) throws IOException {
        Path root = repoRoot();
        assertThat(root).as("repository root must be locatable from the test working directory").isNotNull();
        return Files.readString(root.resolve(name), StandardCharsets.UTF_8);
    }

    private static int liveRegisteredCount() {
        return McpServerMain.gatewayForTier(true).descriptors().size();
    }

    private static int liveCoreCount() {
        return McpServerMain.gatewayForTier(false).descriptors().size();
    }

    @Test
    @DisplayName("the pattern can actually find a count — a scan that matches nothing reports a clean tree forever")
    void theExtractionPatternsFire() {
        // A control on the control. Feature 371's counting errors all came from a pattern that matched
        // less than it appeared to, and feature 360 shipped three constant-true controls. Prove the
        // matchers fire on known text before trusting what they report about the real documents.
        assertThat(matches("Core tier **13** (default)", CORE_COUNT)).contains(13);
        assertThat(matches("| **MCP tools** | **13** core (default)", CORE_COUNT)).contains(13);
        assertThat(matches("(+2 meta = 30 registered)", REGISTERED_COUNT)).contains(30);
        assertThat(matches("full advanced-tier registration is 30", REGISTERED_COUNT)).contains(30);

        // NEGATIVE control, and it is here because the first draft of this pattern FAILED it.
        // README.md:45 reads "12 core/infrastructure modules" -- a MODULE count. The original
        // second alternative matched any "<digits> core" and dragged that 12 in, which would have
        // demanded a correction to an unrelated and correct number. Requiring "core (" excludes it.
        // This is the same prose-scanning hazard that produced feature 371's seven counting errors,
        // caught here only because the RED run printed the matched values instead of a bare failure.
        assertThat(matches("12 core/infrastructure modules, **25 plugins**", CORE_COUNT))
                .as("a module count must never be read as a tool count")
                .isEmpty();
        assertThat(matches("42 modules", CORE_COUNT)).isEmpty();
    }

    @Test
    @DisplayName("every Core count printed in README and ARCHITECTURE equals the live Core registration")
    void documentedCoreCountsMatchTheLiveSurface() throws IOException {
        int live = liveCoreCount();
        for (String doc : List.of("README.md", "ARCHITECTURE.md")) {
            List<Integer> printed = matches(read(doc), CORE_COUNT);
            assertThat(printed)
                    .as("%s must state at least one Core tool count for this test to be meaningful", doc)
                    .isNotEmpty();
            assertThat(printed)
                    .as("%s prints Core counts %s; the server registers %d at Core tier "
                            + "(McpServerMainDefaultGatewayTest asserts the same number)", doc, printed, live)
                    .allMatch(n -> n == live);
        }
    }

    /**
     * <b>The durable fix for what the final review found (I1).</b> The count patterns above read only
     * the numbers, so both documents could print a correct 13 and 30 beside an <i>enumeration</i> that
     * omitted tools — and they did: {@code query_graph} and {@code assemble_review_context} appeared
     * <b>nowhere</b> in either file, while the prose asserted "24 advertised + 2 meta = 30", which is
     * 26. A count guard that cannot see the list beside it leaves the more useful half unguarded.
     */
    @Test
    @DisplayName("every registered tool is NAMED somewhere in README and ARCHITECTURE, not just counted")
    void everyRegisteredToolIsNamedInBothDocuments() throws IOException {
        List<String> missing = new ArrayList<>();
        for (String doc : List.of("README.md", "ARCHITECTURE.md")) {
            String text = read(doc);
            for (PluginToolDescriptor descriptor : McpServerMain.gatewayForTier(true).descriptors()) {
                // Word-boundary, not `contains`: `impact` and `traverse` are matched by ordinary
                // prose ("impact analysis", "traversal"), so a substring check leaves exactly those
                // two effectively unguarded.
                if (!Pattern.compile("(?<![\\w.])" + Pattern.quote(descriptor.name()) + "(?![\\w])")
                        .matcher(text).find()) {
                    missing.add(doc + " never names " + descriptor.name());
                }
            }
        }

        assertThat(missing)
                .as("a tool the server registers but no document names is invisible to a reader "
                        + "deciding whether ER can answer their question — the same defect as a wrong "
                        + "count, one level down")
                .isEmpty();
    }

    @Test
    @DisplayName("every registered-tool count printed in README and ARCHITECTURE equals the live registration")
    void documentedRegisteredCountsMatchTheLiveSurface() throws IOException {
        int live = liveRegisteredCount();
        for (String doc : List.of("README.md", "ARCHITECTURE.md")) {
            List<Integer> printed = matches(read(doc), REGISTERED_COUNT);
            assertThat(printed)
                    .as("%s must state at least one registered-tool count", doc)
                    .isNotEmpty();
            assertThat(printed)
                    .as("%s prints registered counts %s; the server registers %d", doc, printed, live)
                    .allMatch(n -> n == live);
        }
    }
}
