package io.effective.retrieval.coverage;

import static io.effective.retrieval.coverage.CoverageXmlFixtures.Cls;
import static io.effective.retrieval.coverage.CoverageXmlFixtures.Group;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.coverage.AggregateCoverageReport.Counter;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.xml.sax.SAXException;

/** Reading a {@code report-aggregate} document. */
class AggregateCoverageReportTest {

    private static AggregateCoverageReport parse(String xml) throws Exception {
        return AggregateCoverageReport.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    @DisplayName("classes nested under a <group> are found — the trap that would make the guard vacuous")
    void descendsIntoGroups() throws Exception {
        // report-aggregate nests every module's packages under its own <group>. A reader that only
        // walks top-level <package> children finds ZERO classes here, and a guard built on it would
        // pass on every build while measuring nothing.
        String xml = CoverageXmlFixtures.aggregate(
                new Group("mod-a", List.of(Cls.line("io/effective/test/A", 1, 9))),
                new Group("mod-b", List.of(Cls.line("io/effective/test/B", 2, 8))));

        AggregateCoverageReport report = parse(xml);

        assertThat(report.groupNames()).containsExactly("mod-a", "mod-b");
        assertThat(report.classElementCount()).isEqualTo(2);
        assertThat(report.classNames()).containsExactly("io/effective/test/A", "io/effective/test/B");
    }

    @Test
    @DisplayName("a counter with no code yields an EMPTY ratio, not zero")
    void zeroTotalYieldsNoRatio() throws Exception {
        AggregateCoverageReport report = parse(CoverageXmlFixtures.aggregate(
                new Group("mod-a", List.of(Cls.line("io/effective/test/Marker", 0, 0)))));

        AggregateCoverageReport.ClassCounter counter =
                report.counter("io/effective/test/Marker", Counter.LINE).orElseThrow();
        assertThat(counter.total()).isZero();
        assertThat(counter.ratio())
                .as("0/0 is undefined. Reading it as 0.0 would false-fail every interface")
                .isEmpty();
    }

    @Test
    @DisplayName("an absent counter is absent, not zero-covered")
    void absentCounterIsEmpty() throws Exception {
        AggregateCoverageReport report = parse(CoverageXmlFixtures.aggregate(
                new Group("mod-a", List.of(Cls.line("io/effective/test/NoBranches", 1, 9)))));

        assertThat(report.counter("io/effective/test/NoBranches", Counter.BRANCH)).isEmpty();
        assertThat(report.counter("io/effective/test/Missing", Counter.LINE)).isEmpty();
    }

    @Test
    @DisplayName("the same class under two groups is SUMMED, so no contribution is lost")
    void sameClassInTwoGroupsIsSummed() throws Exception {
        AggregateCoverageReport report = parse(CoverageXmlFixtures.aggregate(
                new Group("mod-a", List.of(Cls.line("io/effective/test/Shared", 10, 0))),
                new Group("mod-b", List.of(Cls.line("io/effective/test/Shared", 4, 6)))));

        Optional<Double> ratio =
                report.counter("io/effective/test/Shared", Counter.LINE).orElseThrow().ratio();
        assertThat(ratio).hasValueSatisfying(r -> assertThat(r).isEqualTo(6.0 / 20.0));
    }

    @Test
    @DisplayName("a JaCoCo DOCTYPE is ACCEPTED — the real report opens with one")
    void jacocoDoctypeIsAccepted() {
        // The first version of the parser used the reflex hardening recipe, which starts with
        // disallow-doctype-decl. Every fixture passed and the real aggregate failed at line 1,
        // column 65, because report-aggregate emits
        //   <!DOCTYPE report PUBLIC "-//JACOCO//DTD Report 1.1//EN" "report.dtd">
        // A guard that refuses its own input is not hardened, it is broken.
        String realShape = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<!DOCTYPE report PUBLIC \"-//JACOCO//DTD Report 1.1//EN\" "
                + "\"report.dtd\"><report name=\"x\"><group name=\"g\">"
                + "<package name=\"p\"><class name=\"io/effective/test/A\">"
                + "<counter type=\"LINE\" missed=\"1\" covered=\"9\"/></class></package></group></report>";

        assertThatCode(() -> parse(realShape)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("an external entity is never expanded into the parsed document")
    void externalEntitiesAreNotResolved(@TempDir Path tempDir) throws Exception {
        // A real file with known content, so this asserts the actual protection rather than a
        // proxy for it: whatever the parser does with the reference, the secret must not end up
        // in the document. Asserting "it throws" would have been a guess — a non-validating parser
        // is permitted to silently skip an external entity instead.
        Path secret = tempDir.resolve("secret.txt");
        Files.writeString(secret, "TOP-SECRET-MARKER");
        String withXxe = "<?xml version=\"1.0\"?>"
                + "<!DOCTYPE report [<!ENTITY xxe SYSTEM \"" + secret.toUri() + "\">]>"
                + "<report name=\"x\"><group name=\"&xxe;\"><package name=\"p\"/></group></report>";

        List<String> groups;
        try {
            groups = parse(withXxe).groupNames();
        } catch (SAXException refused) {
            return; // Refusing outright is also an acceptable outcome; the secret cannot leak.
        }
        assertThat(groups)
                .as("refusing the DOCTYPE declaration is not what protects anything here; refusing "
                        + "to resolve what it points at is")
                .noneMatch(name -> name.contains("TOP-SECRET-MARKER"));
    }

    @Test
    @DisplayName("a truncated report raises a parse failure the caller can classify, not silence")
    void truncatedReportFailsToParse() {
        // A half-written jacoco.xml — an interrupted build, a full disk — must not read as "no
        // classes below the floor". The reactor test converts this into CANNOT_MEASURE; here we
        // only pin that it is a checked parse failure rather than an empty successful parse.
        String truncated = "<?xml version=\"1.0\"?><report name=\"x\"><group name=\"g\">"
                + "<package name=\"p\"><class name=\"io/effective/test/A\">";

        assertThatThrownBy(() -> parse(truncated)).isInstanceOf(SAXException.class);
    }

    @Test
    @DisplayName("an aggregate with no groups parses to zero groups rather than failing quietly")
    void groupsCanBeEmpty() throws Exception {
        // The degraded shape 322 measured: BUILD SUCCESS, zero groups. Parsing must surface it as
        // an observable count so the rule can fail on it, rather than throwing here.
        AggregateCoverageReport report = parse(
                CoverageXmlFixtures.aggregateWithoutGroups(List.of(Cls.line("io/effective/test/A", 1, 9))));

        assertThat(report.groupNames()).isEmpty();
        assertThat(report.classElementCount()).isEqualTo(1);
    }
}
