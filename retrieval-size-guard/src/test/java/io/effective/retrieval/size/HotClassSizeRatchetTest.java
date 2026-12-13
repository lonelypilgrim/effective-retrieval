package io.effective.retrieval.size;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The gate: the only test in this module that reads the three real production files.
 *
 * <p>Run by the dedicated {@code hot-class-size-ratchet} surefire execution, which carries
 * {@code failIfNoTests=true} because surefire defaults that to {@code false} — without it, deleting
 * or renaming this class would leave the build green with the freeze measuring nothing.
 */
class HotClassSizeRatchetTest {

    /** The reactor root the inventory's relative paths resolve against. */
    private static final String ROOT_PROPERTY = "er.reactor.root";

    private static final String INVENTORY_RESOURCE = "/hot-class-size-pins.tsv";

    static final String RETRIEVAL_SERVICE =
            "retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/service/RetrievalService.java";
    static final String JAVA_RETRIEVAL_CLI =
            "retrieval-cli/src/main/java/io/effective/retrieval/cli/JavaRetrievalCli.java";
    static final String MCP_SERVER_MAIN =
            "retrieval-mcp/src/main/java/io/effective/retrieval/mcp/McpServerMain.java";
    /** Feature 331 (ROADMAP #143): LINES only — see the inventory header on not completing the grid. */
    private static final String INDEXING_COORDINATOR =
            "retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/index/IndexingCoordinator.java";

    /**
     * The roster: eight (path, metric) pairs — three tracked files on LINES and PUBLIC_METHODS, plus CONSTRUCTORS on RetrievalService alone (feature 330). Not a cross-product, in code rather than read from the inventory.
     *
     * <p>If the roster came from the file, deleting a row would silently un-track a file. It is
     * pinned a third time, in another module, by {@code HotClassSizeGuardShapeTest} — because a
     * contributor editing this constant <em>and</em> the inventory together would otherwise leave a
     * self-consistent pair over a file nobody measures.
     *
     * <p>The pin values here are placeholders; the committed integers live in the inventory and
     * these are overwritten from it. Only the (path, metric) pairs are load-bearing.
     */
    static final List<SizePin> ROSTER = List.of(
            new SizePin(INDEXING_COORDINATOR, SizeMetric.LINES, 0, "roster"),
            new SizePin(RETRIEVAL_SERVICE, SizeMetric.LINES, 0, "roster"),
            new SizePin(RETRIEVAL_SERVICE, SizeMetric.PUBLIC_METHODS, 0, "roster"),
            // Feature 330: CONSTRUCTORS is pinned on RetrievalService ONLY, so this roster is a list
            // of (path, metric) pairs rather than a product. Do not "complete the grid".
            new SizePin(RETRIEVAL_SERVICE, SizeMetric.CONSTRUCTORS, 0, "roster"),
            new SizePin(JAVA_RETRIEVAL_CLI, SizeMetric.LINES, 0, "roster"),
            new SizePin(JAVA_RETRIEVAL_CLI, SizeMetric.PUBLIC_METHODS, 0, "roster"),
            new SizePin(MCP_SERVER_MAIN, SizeMetric.LINES, 0, "roster"),
            new SizePin(MCP_SERVER_MAIN, SizeMetric.PUBLIC_METHODS, 0, "roster"));

    @Test
    @DisplayName("the three churn-leader classes hold their committed size exactly (FR-001/005)")
    void hotClassesHoldTheirPins() {
        Path root = reactorRoot();
        String inventory = readInventory();

        HotClassSizeRule.Report report = HotClassSizeRule.evaluate(root, ROSTER, inventory);

        if (!report.clean()) {
            fail("""
                    The hot-class size ratchet failed.

                    %s
                    Raising a pin is allowed — it is a reviewable line in your diff, and that
                    visibility is the point. Lowering one is required after a deliberate shrink.
                    Pins live in retrieval-size-guard/src/test/resources/hot-class-size-pins.tsv.
                    """.formatted(report.failureReport()));
        }
        // Counts, not a boolean: a bare OK cannot distinguish "all eight pins held" from
        // "nothing was measured".
        String okLine = report.okLine(ROSTER);
        System.out.println(okLine);
        // Asserted against the committed pins rather than by prefix: equality with the pins is
        // what the run just established, so publishing them is a snapshot of the whole contract in
        // one line. A prefix check would still pass if the counts were rendered in the wrong order
        // or the wrong metric.
        assertThat(okLine)
                .as("the published line IS the evidence quoted in evidence.md; it must be exact")
                .isEqualTo(Markers.OK + " files=4 pins=8 lines=" + expected(SizeMetric.LINES)
                        + " publicMethods=" + expected(SizeMetric.PUBLIC_METHODS)
                        + " constructors=" + expected(SizeMetric.CONSTRUCTORS));

        // Feature 330. HONEST NOTE, added after the final review pointed it out: the exact-equality
        // assertion above is ALREADY what catches the pre-330 ternary — under that bug the line
        // renders `publicMethods=58/3/9/4 constructors=` and equality fails. This second assertion
        // is therefore not the thing standing between us and a false number, and earlier wording
        // here and in evidence.md claimed it was. What it still does is fail loudly and specifically
        // if the ROSTER grows a fourth PUBLIC_METHODS pin without this test being told, which the
        // equality assertion would report only as an opaque string mismatch.
        String publicMethodsBucket = okLine.substring(okLine.indexOf(" publicMethods=") + 15,
                okLine.indexOf(" constructors="));
        assertThat(publicMethodsBucket.split("/"))
                .as("no CONSTRUCTORS value may leak into the publicMethods bucket")
                .hasSize(3);
    }

    @Test
    @DisplayName("the cross-module oracle's source file still exists (feature 330 I3)")
    void oracleSourceFileStillExists() {
        // Reciprocal of the assertion HotClassSizeGuardShapeTest makes about THIS file. Until
        // feature 330 the guarding was one-way: deleting the ratchet was caught three ways, while
        // deleting the oracle was caught by nothing at all — and the oracle is the sole carrier of
        // FR-007 (a self-consistent roster shrink inside this module must still fail) and of the
        // FR-008 seam note. Feature 330 put more weight on that single file, so the asymmetry is
        // now closed from this side.
        //
        // Neither test can certify itself; each certifies the other, from a different module.
        Path oracle = reactorRoot().resolve(
                "retrieval-tests/src/test/java/io/effective/retrieval/tests/HotClassSizeGuardShapeTest.java");

        assertThat(oracle)
                .as("deleting the oracle would silently remove the only check that this module's "
                        + "roster and inventory cannot be shrunk together into a self-consistent "
                        + "pair over a file nobody measures")
                .exists();
    }

    @Test
    @DisplayName("an absent reactor root fails closed and names the property (D3a)")
    void absentReactorRootFailsClosed() {
        // There is deliberately no fallback to the working directory. A wrong root resolves to
        // missing files, and "missing" is indistinguishable from a file that was legitimately
        // deleted — so the gate would report CANNOT_MEASURE about the wrong thing, or worse, a
        // future maintainer would "fix" it by treating absence as a pass.
        List<String> faults = new ArrayList<>();
        resolveRoot(null, faults);

        assertThat(faults)
                .singleElement()
                .asString()
                .contains(Markers.CANNOT_MEASURE)
                .contains(ROOT_PROPERTY);
    }

    /** The committed pins for one metric, in roster order, as the OK line renders them. */
    private static String expected(SizeMetric metric) {
        HotClassSizePins.Parsed parsed = HotClassSizePins.parse(readInventory(), ROSTER);
        assertThat(parsed.valid()).as("inventory must parse: %s", parsed.faults()).isTrue();
        List<String> values = new ArrayList<>();
        for (SizePin required : ROSTER) {
            if (required.metric() != metric) {
                continue;
            }
            parsed.pins().stream()
                    .filter(pin -> pin.key().equals(required.key()))
                    .findFirst()
                    .ifPresent(pin -> values.add(String.valueOf(pin.pin())));
        }
        return String.join("/", values);
    }

    private static Path reactorRoot() {
        List<String> faults = new ArrayList<>();
        Path root = resolveRoot(System.getProperty(ROOT_PROPERTY), faults);
        if (root == null) {
            return fail(String.join(System.lineSeparator(), faults));
        }
        return root;
    }

    private static Path resolveRoot(String configured, List<String> faults) {
        if (configured == null || configured.isBlank()) {
            faults.add(Markers.CANNOT_MEASURE + " reactor root unknown: system property '"
                    + ROOT_PROPERTY + "' is not set. It is injected by the "
                    + "hot-class-size-ratchet surefire execution as ${project.basedir}/..; when "
                    + "running this test directly, pass -D" + ROOT_PROPERTY + "=<repo root>.");
            return null;
        }
        Path root = Path.of(configured).toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            faults.add(Markers.CANNOT_MEASURE + " reactor root '" + root + "' is not a directory");
            return null;
        }
        return root;
    }

    private static String readInventory() {
        try (var stream = HotClassSizeRatchetTest.class.getResourceAsStream(INVENTORY_RESOURCE)) {
            if (stream == null) {
                return null;
            }
            return new String(stream.readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
