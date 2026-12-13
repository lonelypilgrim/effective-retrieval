package io.effective.retrieval.size;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 338 (FR-004, TQ-002, US3, SC-005) — the precision roster.
 *
 * <p>Equality is <strong>two-sided</strong>. A containment assertion in either direction would pass
 * while the undeclared set grew, which is the one thing this test exists to prevent: an evidence
 * item that states no precision is indistinguishable, to an agent, from one whose producer
 * deliberately declined to claim locality. The roster converts that invisible gap into a reviewed,
 * non-growing list.
 *
 * <p>It also asserts a non-zero site count. Two empty sets are equal, so an equality test alone would
 * pass on a scan that found nothing — the same false green {@link Markers#CANNOT_MEASURE} guards on
 * the size ratchet.
 */
class EvidencePrecisionRosterTest {

    private static final String ROOT_PROPERTY = "er.reactor.root";
    private static final String ROSTER = "evidence-precision-roster.tsv";

    /**
     * The count measured after feature 338 wired every producer. Asserted so that a scan which
     * silently stopped finding constructions — a walk that missed a module, a parser that skipped
     * files — fails loudly instead of reporting a small, tidy, wrong roster.
     *
     * <p>124 at specification time; 134 after ten one-construction-two-regime sites were SPLIT into
     * two literal declarations each; <strong>138</strong> after the final review found four more
     * such sites in {@code JavaDeclaresLinkExtractor} and {@code JavaInheritanceLinkExtractor} that
     * had been missed — they declared {@code PARTIAL_LINE} over a hardcoded fallback {@code 1},
     * asserting a nearest line had been located for a number nobody located.
     *
     * <p><strong>139</strong> after feature 344 added one construction in
     * {@code SpringHttpInvokesLinkExtractor}, which declares {@code EXACT_RANGE} over the recovered
     * path's own AST range. It is a single regime, so it did not split: that extractor writes no
     * missing-range fallback at all, because {@code JavaParserBackend} never disables
     * {@code storeTokens} and every source-parsed node therefore carries a range — an unreachable
     * fallback arm would have been the untested silence this file exists to stop.
     *
     * <p>The constant is deliberately not derived from the scan: a split has to be acknowledged here
     * rather than absorbed silently, because the alternative to splitting was a ternary keyed on line
     * nullity, which no test can distinguish from the derivation FR-003 forbids. That design earned
     * itself on the C1 fix — the four new constructions turned this cell red immediately, which is
     * precisely the acknowledgement it exists to force.
     *
     * <p>139 → 143, feature 348 (ROADMAP #185). Four constructions, two producers, two regimes each:
     * {@code ExternalBoundaryArtifactFactory} and {@code JavaExternalBoundaryLinkExtractor} both
     * write a located arm ({@code PARTIAL_LINE} — a real referencing line, but not a bound on the
     * reference) and an unlocated arm ({@code FILE_LEVEL} over the pre-338 placeholder). Both arms
     * are reachable: the referencing artifact's evidence is normally located, and a producer that
     * ever emits an artifact without one must not have its placeholder line dressed as partial.
     * Neither producer appears in {@code ROSTER} — all four sites pass an
     * {@code EvidencePrecision} the producer can justify from its own code, which is what the
     * roster's other half checks.
     *
     * <p>143 -> 150, feature 350 (ROADMAP #187). The new {@code retrieval-plugin-jaxrs} adds SEVEN
     * construction sites across four producers, most with two regimes: the endpoint and application
     * artifact extractors each write a located arm ({@code EXACT_RANGE} - the designator method's or
     * the annotated type's own range) and an unlocated arm ({@code FILE_LEVEL}) for a node JavaParser
     * gave no range; {@code JaxrsHandlerLinkExtractor} does the same and additionally propagates the
     * endpoint artifact's own precision, so the bridge never claims to be more precise than the fact
     * it mirrors; {@code JaxrsMountedUnderLinkExtractor} writes one. None appears in {@code ROSTER}:
     * every site passes an {@code EvidencePrecision} the producer can justify from its own code,
     * which is what the roster's other half checks - and that half stayed GREEN while this count
     * moved, which is how the seven were confirmed declared rather than silently undeclared.
     *
     * <p>150 to 154 for feature 405. Mapper origins and the annotation bridge declare source
     * precision, the parser abort preserves the available source range, and SQL-schema reverse
     * links carry the precision of the validated MyBatis support.
     *
     * <p>154 to 155 for feature 490: {@code JavaTypeReferenceLinkExtractor} builds one evidence item per
     * {@code references_type} link, at its first site's line, and declares {@code EXACT_RANGE}.
     *
     * <p>155 to 162 for feature 504: a start-tag-only XML citation is split into two literal
     * constructions on {@code start == tagEnd} ({@code EXACT_LINE} over one line, else
     * {@code EXACT_RANGE} over {@code [<, tag end]}), following feature 338's precedent. One split each
     * in {@code SpringSecurityRuleExtractor} (security.rule), {@code StrutsActionExtractor}
     * (struts.action), {@code WebXmlArtifactExtractor} (web.* elements),
     * {@code MyBatisStatementExtractor.mapperArtifact} (mybatis.mapper, shared by the lineage path) and
     * {@code SpringXmlBeanArtifactExtractor} (injects links), and two in
     * {@code OfbizTestdefArtifactExtractor} (test.suite.junit, test.junit.method). Every one declares
     * its precision, so the roster is unchanged.
     *
     * <p>162 to 164 for feature 509: {@code SqlScriptArtifactFactory} builds the one {@code sql.script}
     * evidence item (first to last recognised statement) and {@code SqlScriptLinkFactory} one item per kept
     * statement range of a script link. Both declare {@code EXACT_RANGE}, so the roster is unchanged.
     *
     * <p>164 to 165 for feature 522: {@code FeignRequestLineLinkExtractor} builds one evidence item per
     * {@code feign.http.invokes} link over the {@code @RequestLine} annotation's own AST range. It declares
     * {@code EXACT_RANGE} and, like 344's extractor, has no missing-range fallback (a missing range throws), so
     * the roster is unchanged.
     */
    private static final int EXPECTED_TOTAL_SITES = 165;

    @Test
    @DisplayName("the undeclared production sites equal the roster exactly, in both directions")
    void undeclaredSitesEqualTheRosterExactly() {
        EvidenceSiteScanner.Scan scan = EvidenceSiteScanner.scan(reactorRoot());

        Map<String, Long> actual = scan.undeclared().stream()
                .collect(Collectors.groupingBy(
                        EvidenceSiteScanner.Site::relativePath,
                        LinkedHashMap::new,
                        Collectors.counting()));
        Map<String, Long> pinned = roster();

        assertThat(actual)
                .as("""
                        Undeclared `new Evidence(...)` sites must equal %s exactly.

                        Either wire the site (pass an EvidencePrecision the producer can justify by
                        reading its own code) or add a row with a written reason. Do not widen the
                        roster to make this pass: a wrong declaration is worse than silence, but an
                        unreviewed silence is what this file exists to stop.
                        """.formatted(ROSTER))
                .containsExactlyInAnyOrderEntriesOf(pinned);
    }

    @Test
    @DisplayName("the scan finds a non-zero, expected number of construction sites")
    void theScanIsNotVacuous() {
        EvidenceSiteScanner.Scan scan = EvidenceSiteScanner.scan(reactorRoot());

        assertThat(scan.total())
                .as("a scan that found nothing would satisfy any roster from below")
                .isEqualTo(EXPECTED_TOTAL_SITES);
    }

    @Test
    @DisplayName("the scan finds the sites a naive text scan drops (WebXmlArtifactExtractor)")
    void theScanIsAstBasedNotTextual() {
        EvidenceSiteScanner.Scan scan = EvidenceSiteScanner.scan(reactorRoot());

        List<EvidenceSiteScanner.Site> webXml = scan.sites().stream()
                .filter(s -> s.relativePath().endsWith("WebXmlArtifactExtractor.java"))
                .toList();

        // That file contains `listener/*-mapping` inside a `//` comment. Regex comment-stripping
        // treats the `/*` as opening a block comment and swallows the rest of the file, losing this
        // construction entirely. Finding it is the proof that the scan parses rather than greps.
        // Asserted as a COUNT, not a line number: the construction's line legitimately moves when the
        // file is edited, and a cell that goes red for that reason teaches people to update it
        // without reading it. What matters is that the scan sees the sites at all — a text-based scan
        // reports zero here. Feature 504 split the one construction into two (EXACT_LINE / EXACT_RANGE
        // on start == tag end), both still after the comment.
        assertThat(webXml)
                .as("a text-based scan loses these sites entirely; an AST-based one cannot")
                .hasSize(2);
        assertThat(webXml)
                .as("and they are wired, so they must not be sitting silently in the roster")
                .allMatch(EvidenceSiteScanner.Site::declaresPrecision);
    }

    @Test
    @DisplayName("an absent reactor root fails the scan closed rather than scanning nothing")
    // Deliberately NOT named `absentReactorRootFailsClosed`: HotClassSizeRatchetTest has a method of
    // that exact name, the two classes share a surefire fork, and the identical name made the report
    // file this cell under the OTHER class — 4+3 reported for a 3+4 reality. Every test still ran,
    // but a per-class count that silently moves a cell between classes is one bad day away from
    // reading as a cell that stopped running.
    void absentReactorRootFailsTheScanClosed() {
        assertThatThrownBy(() -> EvidenceSiteScanner.scan(Path.of("/nonexistent-reactor-root")))
                .as("there is deliberately no working-directory fallback: a wrong root would "
                        + "resolve to an empty scan and report a clean roster")
                .isInstanceOf(UncheckedIOException.class);
    }

    private static Map<String, Long> roster() {
        Path file = reactorRoot().resolve("retrieval-size-guard/src/test/resources").resolve(ROSTER);
        try {
            Map<String, Long> rows = new LinkedHashMap<>();
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String trimmed = line.strip();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                String[] parts = trimmed.split("\t");
                if (parts.length < 3) {
                    throw new IllegalStateException(Markers.MALFORMED_INVENTORY
                            + " a roster row needs path, count and a written reason: " + line);
                }
                rows.merge(parts[0], Long.parseLong(parts[1]), Long::sum);
            }
            return rows;
        } catch (IOException e) {
            throw new UncheckedIOException("reading " + file, e);
        }
    }

    private static Path reactorRoot() {
        String configured = System.getProperty(ROOT_PROPERTY);
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException(Markers.CANNOT_MEASURE
                    + " reactor root unknown: system property '" + ROOT_PROPERTY + "' is unset. "
                    + "When running this test directly, pass -D" + ROOT_PROPERTY + "=<repo root>.");
        }
        return Path.of(configured).normalize();
    }
}
