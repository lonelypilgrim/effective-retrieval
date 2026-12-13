package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 504 (T014): Hibernate mapping start tags are located by the shared SDK rule instead of
 * a backward line scan. Ranges the scan already got right do not move (FR-008); the scan's one
 * blind spot, a start tag opening on a line whose first {@code <} belongs to another element, is
 * corrected; the strict UTF-8 read is kept (plan D5).
 */
class HibernateMappingStartTagLineTest {

    @TempDir
    Path project;

    @Test
    void multiLineEntityStartTagsKeepTheirRangesAndTheScansBlindSpotIsCorrected() throws Exception {
        write("src/main/resources/orders.hbm.xml", """
                <hibernate-mapping package="com.acme">
                  <class
                      name="Order"
                      table="ACME_ORDERS">
                    <id name="id"/>
                    <joined-subclass
                        name="RushOrder"
                        table="ACME_RUSH_ORDERS">
                      <key column="ORDER_ID"/>
                    </joined-subclass>
                  </class>
                  <meta attribute="owner">acme</meta><class name="Invoice"
                      table="ACME_INVOICES">
                  </class>
                  <class name="Clock" table="ACME_CLOCKS"/>
                </hibernate-mapping>
                """.getBytes(StandardCharsets.UTF_8));

        Map<String, String> actual = ranges(new HibernateMappingArtifactExtractor().extractWithDiagnostics(project));

        assertThat(actual).containsExactlyInAnyOrderEntriesOf(Map.of(
                "jpa.entity:com.acme.Order", "2,11",
                "jpa.entity:com.acme.RushOrder", "6,10",
                // The old scan skipped line 12 (its first '<' is <meta>) and kept walking back to
                // Order's <class> on line 2, citing Invoice as [2,14].
                "jpa.entity:com.acme.Invoice", "12,14",
                "jpa.entity:com.acme.Clock", "15,15"));
    }

    @Test
    void aDeclarationThatDisagreesWithStrictUtf8BytesStillParsesWithExactLines() throws Exception {
        // The bytes are valid UTF-8 (so the strict read passes) but declared ISO-8859-1, so the
        // parser decodes "é" as two characters; lines are unaffected and must stay exact.
        write("src/main/resources/cafe.hbm.xml", ("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n"
                + "<hibernate-mapping>\n"
                + "  <!-- café -->\n"
                + "  <class\n"
                + "      name=\"com.acme.Cafe\"\n"
                + "      table=\"ACME_CAFÉ\"/>\n"
                + "</hibernate-mapping>\n").getBytes(StandardCharsets.UTF_8));

        Map<String, String> actual = ranges(new HibernateMappingArtifactExtractor().extractWithDiagnostics(project));

        assertThat(actual).containsExactlyEntriesOf(Map.of("jpa.entity:com.acme.Cafe", "4,6"));
    }

    @Test
    void aNonUtf8FileKeepsTodaysReadFailureAndYieldsNoArtifacts() throws Exception {
        write("src/main/resources/latin1.hbm.xml", ("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n"
                + "<hibernate-mapping>\n"
                + "  <class name=\"com.acme.Cafe\" table=\"ACME_CAFÉ\"/>\n"
                + "</hibernate-mapping>\n").getBytes(StandardCharsets.ISO_8859_1));

        HibernateMappingExtractionResult result = new HibernateMappingArtifactExtractor().extractWithDiagnostics(project);

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals(JpaExtractionDiagnosticCodes.READ_FAILED))
                .singleElement()
                .satisfies(d -> assertThat(d.details())
                        .containsEntry("exception", "java.nio.charset.MalformedInputException"));
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(JpaExtractionDiagnosticCodes.PARSE_FAILED);
    }

    @Test
    void entitiesCompletedBeforeARejectedByteKeepTheirOpeningLine() throws Exception {
        // Diff gate, Opus r1/r2: valid UTF-8 passes the strict read, but the declared US-ASCII rejects
        // the 'e acute'. The parser fails there; entities it completed before keep their '<' line (2,
        // not the tag end 4), as the deleted backward scan gave them. The pad outgrows the parser's
        // first read buffer, so elements are reached before the failure.
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"US-ASCII\"?>\n")
                .append("<hibernate-mapping package=\"com.acme\"><class\n")
                .append("      name=\"Order\"\n")
                .append("      table=\"ACME_ORDERS\"/>\n");
        for (int i = 0; i < 3000; i++) {
            xml.append("  <class name=\"Pad").append(i).append("\" table=\"ACME_PAD\"/>\n");
        }
        xml.append("  <class name=\"Caf\u00E9\" table=\"ACME_CAFE\"/>\n</hibernate-mapping>\n");
        write("src/main/resources/ascii.hbm.xml", xml.toString().getBytes(StandardCharsets.UTF_8));

        HibernateMappingExtractionResult result = new HibernateMappingArtifactExtractor().extractWithDiagnostics(project);

        Map<String, String> actual = ranges(result);
        assertThat(actual).containsEntry("jpa.entity:com.acme.Order", "2,4");
        assertThat(actual).hasSizeBetween(2, 3000);
        actual.forEach((id, range) -> {
            if (!id.equals("jpa.entity:com.acme.Order")) {
                int line = 5 + Integer.parseInt(id.substring("jpa.entity:com.acme.Pad".length()));
                assertThat(range).as(id).isEqualTo(line + "," + line);
            }
        });
        assertThat(result.diagnostics()).extracting(Diagnostic::code).contains(JpaExtractionDiagnosticCodes.PARSE_FAILED);
    }

    private static Map<String, String> ranges(HibernateMappingExtractionResult result) {
        Map<String, String> ranges = new LinkedHashMap<>();
        for (Artifact a : result.artifacts()) {
            var e = a.evidence().getFirst();
            ranges.put(a.id(), e.lineStart() + "," + e.lineEnd());
        }
        return ranges;
    }

    private void write(String relative, byte[] content) throws Exception {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.write(file, content);
    }
}
