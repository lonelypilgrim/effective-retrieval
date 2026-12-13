package io.effective.retrieval.plugin.spring;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 504 (T013): Spring XML start tags are located by the shared SDK rule. Bean ranges were
 * already right (the old backward scan) and must not move; a multi-line injection start tag is
 * now cited {@code [<, tag end]} while its link id keeps {@code :L<tag end>} (FR-006).
 */
class SpringXmlStartTagLineTest {

    @TempDir
    Path project;

    @Test
    void multiLineInjectionStartTagIsCitedAsARangeAndItsIdKeepsTheTagEndLine() throws Exception {
        write("src/main/resources/beans.xml", """
                <beans xmlns="http://www.springframework.org/schema/beans">
                  <bean
                      id="orderService"
                      class="com.acme.OrderService">
                    <property
                        name="repository"
                        ref="orderRepository"/>
                    <constructor-arg ref="clock"/>
                  </bean>
                  <bean id="orderRepository" class="com.acme.OrderRepository"/>
                  <bean id="clock" class="com.acme.Clock"/>
                </beans>
                """.getBytes(StandardCharsets.UTF_8));

        SpringXmlExtractionResult result = new SpringXmlBeanArtifactExtractor().extractWithDiagnostics(project);

        Map<String, String> actual = new LinkedHashMap<>();
        for (Artifact a : result.artifacts()) {
            actual.put(a.id(), cite(a.evidence().getFirst()));
        }
        for (Link l : result.injectionLinks()) {
            actual.put(l.id(), cite(l.evidence().getFirst()));
        }
        assertThat(actual).containsExactlyInAnyOrderEntriesOf(Map.of(
                "spring.bean:orderService", "2,9 EXACT_RANGE",
                "spring.bean:orderRepository", "10,10 EXACT_RANGE",
                "spring.bean:clock", "11,11 EXACT_RANGE",
                "injects:spring.bean:orderService:spring.bean:orderRepository:property:L7", "5,7 EXACT_RANGE",
                "injects:spring.bean:orderService:spring.bean:clock:constructor-arg:L8", "8,8 EXACT_LINE"));
    }

    @Test
    void aBeanOpeningAfterAnotherElementOnItsLineIsNotCitedFromThePreviousBean() throws Exception {
        // The deleted backward scan skipped line 3 (its first '<' is <description>) and walked back
        // to the previous bean's <bean line, citing "audit" as [2,4].
        write("src/main/resources/audit.xml", """
                <beans xmlns="http://www.springframework.org/schema/beans">
                  <bean id="clock" class="com.acme.Clock"/>
                  <description>acme</description><bean id="audit"
                      class="com.acme.Audit"/>
                </beans>
                """.getBytes(StandardCharsets.UTF_8));

        SpringXmlExtractionResult result = new SpringXmlBeanArtifactExtractor().extractWithDiagnostics(project);

        Map<String, String> actual = new LinkedHashMap<>();
        for (Artifact a : result.artifacts()) {
            actual.put(a.id(), cite(a.evidence().getFirst()));
        }
        assertThat(actual).containsExactlyInAnyOrderEntriesOf(Map.of(
                "spring.bean:clock", "2,2 EXACT_RANGE",
                "spring.bean:audit", "3,4 EXACT_RANGE"));
    }

    @Test
    void aNonUtf8FileKeepsTodaysReadFailureAndYieldsNoArtifacts() throws Exception {
        // ISO-8859-1 'e acute' (0xE9) is not UTF-8. Before 504 Files.readAllLines failed on it; the
        // parser alone would accept it per the declaration, which would add artifacts (plan D5).
        byte[] latin1 = ("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n"
                + "<beans xmlns=\"http://www.springframework.org/schema/beans\">\n"
                + "  <bean id=\"café\" class=\"com.acme.Cafe\"/>\n"
                + "</beans>\n").getBytes(StandardCharsets.ISO_8859_1);
        write("src/main/resources/latin1.xml", latin1);

        SpringXmlExtractionResult result = new SpringXmlBeanArtifactExtractor().extractWithDiagnostics(project);

        assertThat(result.artifacts()).isEmpty();
        assertThat(result.injectionLinks()).isEmpty();
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals(SpringExtractionDiagnosticCodes.READ_FAILURE))
                .singleElement()
                .satisfies(d -> assertThat(d.details())
                        .containsEntry("path", "src/main/resources/latin1.xml")
                        .containsEntry("exception", "java.nio.charset.MalformedInputException"));
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain(SpringExtractionDiagnosticCodes.PARSE_FAILURE);
    }

    @Test
    void beansCompletedBeforeARejectedByteKeepTheirOpeningLine() throws Exception {
        // Diff gate, Opus r1: valid UTF-8 passes the strict read, but the declared US-ASCII rejects
        // the 'e acute'. The parser fails there; the beans it completed before keep their '<' line,
        // which the deleted backward scan gave them too (2, not the tag end 4). The padding is
        // longer than the parser's first read buffer, so elements are reached before the failure.
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"US-ASCII\"?>\n")
                .append("<beans xmlns=\"http://www.springframework.org/schema/beans\"><bean\n")
                .append("      id=\"orderService\"\n")
                .append("      class=\"com.acme.OrderService\"/>\n");
        for (int i = 0; i < 3000; i++) {
            xml.append("  <bean id=\"pad").append(i).append("\" class=\"com.acme.Pad\"/>\n");
        }
        xml.append("  <bean id=\"caf\u00E9\" class=\"com.acme.Cafe\"/>\n</beans>\n");
        write("src/main/resources/ascii.xml", xml.toString().getBytes(StandardCharsets.UTF_8));

        SpringXmlExtractionResult result = new SpringXmlBeanArtifactExtractor().extractWithDiagnostics(project);

        assertThat(result.artifacts()).filteredOn(a -> a.id().equals("spring.bean:orderService"))
                .singleElement()
                .satisfies(a -> assertThat(cite(a.evidence().getFirst())).isEqualTo("2,4 EXACT_RANGE"));
        assertThat(result.artifacts()).hasSizeBetween(2, 3000)
                .allSatisfy(a -> assertThat(a.evidence().getFirst().lineStart())
                        .isEqualTo(a.id().equals("spring.bean:orderService") ? 2
                                : 5 + Integer.parseInt(a.id().substring("spring.bean:pad".length()))));
        assertThat(result.diagnostics()).filteredOn(d -> d.code().equals(SpringExtractionDiagnosticCodes.PARSE_FAILURE))
                .singleElement()
                .satisfies(d -> assertThat(String.valueOf(d.details().get("message")))
                        .contains("is not a member of the (7-bit) ASCII character set"));
    }

    private static String cite(Evidence e) {
        return e.lineStart() + "," + e.lineEnd() + " " + e.precision();
    }

    private void write(String relative, byte[] content) throws Exception {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.write(file, content);
    }
}
