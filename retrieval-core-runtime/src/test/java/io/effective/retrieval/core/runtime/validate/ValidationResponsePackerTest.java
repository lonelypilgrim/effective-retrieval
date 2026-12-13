package io.effective.retrieval.core.runtime.validate;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.output.CompactJsonSizer;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ValidationResponsePackerTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final ValidationResult.Subject SUBJECT = new ValidationResult.Subject("java.method:C#m()", "m", "C#m()",
            "java.method", "java.class:C", "src/C.java", 1, 2, "EXACT");
    static final List<String> UNCHECKED = List.of("reflection", "wiring.by-type-vs-by-name", "jsp");

    @Test
    void fittingOriginalAndGenuinelyEmptySafeRemainIdentical() {
        for (List<Finding> rows : List.of(List.of(row(0, 0, Severity.BREAKING)), List.<Finding>of())) {
            ValidationResult original = result(rows, 0, SUBJECT, List.of(), "note");
            String before = wire(original);
            ValidationResult out = new ValidationResponsePacker().pack(original);
            assertThat(out).isSameAs(original);
            assertThat(wire(out)).isEqualTo(before);
            assertThat(out.delivery()).isNull();
            assertThat(out.safe()).isEqualTo(rows.isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"BREAKING", "REVIEW"})
    void firstIndivisibleFindingRefusesWithoutSkippingToAFittingLaterRow(String risk) throws Exception {
        Severity severity = Severity.valueOf(risk);
        List<Finding> rows = new ArrayList<>();
        rows.add(row(0, 20_000, severity));
        for (int i = 1; i < 50; i++) rows.add(row(i, 0, severity));
        ValidationResult original = result(rows, 3, SUBJECT, List.of(), "note");
        ValidationResult out = pack(original, 4096);
        assertThat(out.ok()).isFalse();
        assertThat(out.safe()).isFalse();
        assertThat(out.overall()).isNull();
        JsonNode value = json(out);
        assertRefusal(value, "first_finding_too_large", 50, 3);
        assertThat(value.path("knownOverall").asText()).isEqualTo(risk);
        assertThat(value.path("knownSummary").path("bySeverity").path(risk).asInt()).isEqualTo(50);
        assertThat(value.path("knownSummary").path("byDomain").path("java.caller").asInt()).isEqualTo(50);
        assertThat(value.path("changeType").asText()).isEqualTo("delete");
        assertThat(bytes(out)).isLessThanOrEqualTo(4096);
        assertThat(original.findings()).hasSize(50);
        assertThat(original.omittedCount()).isEqualTo(3);
    }

    @Test
    void missingEvidenceIsIndivisibleAndStillCountedWhenItsListCannotFit() throws Exception {
        String dependent = "java.method:" + "x".repeat(10_000);
        Finding missing = new Finding("java.caller", Severity.BREAKING, "EXACT", dependent, "java.method", "calls",
                List.of(), null, "known call", "update caller");
        ValidationResult out = pack(result(List.of(missing), 0, SUBJECT, List.of(dependent), "note"), 4096);
        JsonNode value = json(out);
        assertRefusal(value, "envelope_too_large", 1, 0);
        assertThat(value.path("knownOverall").asText()).isEqualTo("BREAKING");
        assertThat(value.path("missingEvidenceCount").asInt()).isEqualTo(1);
        assertThat(value.has("missingEvidence")).isFalse();
        assertThat(value.path("delivery").path("omittedFields").toString()).contains("missingEvidence");
        assertThat(bytes(out)).isLessThanOrEqualTo(4096);
    }

    @Test
    void zeroMaterializedFindingsWithGiantSubjectRefusesWithoutInventingRisk() throws Exception {
        ValidationResult.Subject huge = new ValidationResult.Subject(SUBJECT.id(), "n".repeat(20_000), SUBJECT.qualifiedName(),
                SUBJECT.kind(), null, "src/C.java", 1, 2, "EXACT");
        ValidationResult original = result(List.of(), 0, huge, List.of(), "keep this small note");
        ValidationResult out = pack(original, 4096);
        JsonNode value = json(out);
        assertRefusal(value, "envelope_too_large", 0, 0);
        assertThat(value.has("knownOverall")).isFalse();
        assertThat(value.path("knownSummary").path("bySeverity")).isEqualTo(JSON.readTree("{\"SAFE\":0,\"REVIEW\":0,\"BREAKING\":0}"));
        assertThat(value.has("subject")).isFalse();
        assertThat(value.path("note").asText()).isEqualTo("keep this small note");
        assertThat(value.path("artifactGenerationId").asText()).isEqualTo("artifacts-1");
        assertThat(value.path("graphGenerationId").asText()).isEqualTo("graph-1");
        assertThat(value.path("delivery").path("omittedFields")).isEqualTo(JSON.valueToTree(List.of("subject")));
        assertThat(out.safe()).isFalse();
        assertThat(bytes(out)).isLessThanOrEqualTo(4096);
    }

    @ParameterizedTest
    @ValueSource(strings = {"io", "runtime", "compaction"})
    void actualMeasurementFailuresKeepKnownCountsAndNeverRetry(String failure) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        Map<String, Object> brokenMap = new java.util.AbstractMap<>() {
            @Override public java.util.Set<Entry<String, Object>> entrySet() { throw new IllegalStateException("compaction failed"); }
        };
        ValidationResponsePacker packer = new ValidationResponsePacker(4096, (value, limit) -> {
            calls.incrementAndGet();
            if (failure.equals("io")) throw new IOException("serializer failed");
            if (failure.equals("runtime")) throw new IllegalStateException("runtime failed");
            return CompactJsonSizer.measure(brokenMap, limit);
        });
        List<Finding> rows = new ArrayList<>();
        rows.add(row(0, 0, Severity.BREAKING));
        for (int i = 1; i < 50; i++) rows.add(row(i, 0, Severity.REVIEW));
        rows.set(49, withoutEvidence(rows.get(49)));
        ValidationResult original = result(rows, 7, SUBJECT, List.of(rows.get(49).dependentId()), "note");
        ValidationResult out = packer.pack(original);
        JsonNode value = json(out);
        assertThat(calls.get()).isEqualTo(1);
        assertRefusal(value, "measurement_failed", 50, 7);
        assertThat(value.path("knownOverall").asText()).isEqualTo("BREAKING");
        assertThat(value.path("knownSummary").path("bySeverity").path("BREAKING").asInt()).isEqualTo(1);
        assertThat(value.path("knownSummary").path("bySeverity").path("REVIEW").asInt()).isEqualTo(49);
        assertThat(value.path("missingEvidenceCount").asInt()).isEqualTo(1);
        assertThat(value.path("uncheckedDomains")).isEqualTo(JSON.valueToTree(UNCHECKED));
        for (String field : List.of("subject", "artifactGenerationId", "graphGenerationId", "note", "missingEvidence"))
            assertThat(value.has(field)).as(field).isFalse();
        assertThat(value.path("delivery").path("omittedFields").size()).isEqualTo(5);
        assertThat(bytes(out)).isLessThanOrEqualTo(4096);
    }

    @Test
    void aFailureAfterAnOversizedAttemptDoesNotBecomeAPartialSuccess() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        ValidationResponsePacker packer = new ValidationResponsePacker(4096, (value, limit) -> {
            if (calls.incrementAndGet() == 2) throw new IOException("later failure");
            return CompactJsonSizer.measure(value, limit);
        });
        ValidationResult out = packer.pack(result(List.of(row(0, 20_000, Severity.BREAKING)), 0, SUBJECT, List.of(), "note"));
        assertRefusal(json(out), "measurement_failed", 1, 0);
        assertThat(calls.get()).isEqualTo(2);
        assertThat(json(out).path("knownOverall").asText()).isEqualTo("BREAKING");
    }

    @Test
    void aFailureDuringOptionalFieldsDropsPreviouslyRetainedValuesWithoutAnotherMeasurement() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger failedAt = new AtomicInteger();
        ValidationResponsePacker packer = new ValidationResponsePacker(4096, (value, limit) -> {
            calls.incrementAndGet();
            Map<?, ?> map = (Map<?, ?>) value;
            if (ValidationResult.STATUS_DELIVERY_REFUSED.equals(map.get("status")) && map.get("artifactGenerationId") != null) {
                failedAt.set(calls.get());
                throw new IOException("optional-field failure");
            }
            return CompactJsonSizer.measure(value, limit);
        });
        ValidationResult out = packer.pack(result(List.of(row(0, 20_000, Severity.BREAKING)), 0, SUBJECT, List.of(), "note"));
        assertRefusal(json(out), "measurement_failed", 1, 0);
        assertThat(failedAt.get()).isGreaterThan(1);
        assertThat(calls.get()).isEqualTo(failedAt.get());
        assertThat(json(out).has("subject")).isFalse();
        assertThat(json(out).has("artifactGenerationId")).isFalse();
    }

    @Test
    void completePrefixPreservesRiskWhileSeparatingCapAndByteLoss() throws Exception {
        List<Finding> rows = new ArrayList<>();
        for (int i = 0; i < 50; i++) rows.add(row(i, 1000, i < 6 ? Severity.BREAKING : Severity.REVIEW));
        rows.set(49, withoutEvidence(rows.get(49)));
        ValidationResult original = result(rows, 3, SUBJECT, List.of(rows.get(49).dependentId()), "note");
        String before = wire(original);
        ValidationResult out = pack(original, 9000);
        assertThat(out.findings()).containsExactlyElementsOf(rows.subList(0, 2));
        assertThat(out.byDomain()).containsExactlyEntriesOf(Map.of("java.caller", 2));
        assertThat(out.bySeverity()).containsExactlyEntriesOf(Map.of("BREAKING", 2));
        assertThat(out.overall()).isEqualTo(Severity.BREAKING);
        assertThat(out.findingsTruncated()).isTrue();
        assertThat(out.omittedCount()).isEqualTo(51);
        assertThat(out.delivery().materializedFindings()).isEqualTo(50);
        assertThat(out.delivery().returnedFindings()).isEqualTo(2);
        assertThat(out.delivery().byteOmittedCount()).isEqualTo(48);
        assertThat(out.delivery().capOmittedCount()).isEqualTo(3);
        assertThat(out.missingEvidence()).containsExactly(rows.get(49).dependentId());
        assertThat(out.followupHandle()).isEqualTo(original.followupHandle());
        assertThat(bytes(out)).isLessThanOrEqualTo(9000);
        assertThat(wire(original)).isEqualTo(before);
    }

    @Test
    void byteOnlyLossNeverManufacturesADiagnosticLocator() {
        List<Finding> rows = List.of(row(0, 800, Severity.BREAKING), row(1, 800, Severity.REVIEW));
        ValidationResult out = pack(result(rows, 0, SUBJECT, List.of(), null), 4096);
        assertThat(out.findings()).containsExactly(rows.getFirst());
        assertThat(out.followupHandle()).isNull();
        assertThat(wire(out)).doesNotContain("@after=");
        assertThat(out.delivery().byteOmittedCount()).isEqualTo(1);
    }

    @Test
    void returnedOptionalCandidateIsExactlyWhatWasLastMeasuredToFit() {
        List<String> fitting = new ArrayList<>();
        ValidationResponsePacker packer = new ValidationResponsePacker(4096, (value, limit) -> {
            var measured = CompactJsonSizer.measure(value, limit);
            if (!measured.exceededLimit()) fitting.add(ResponseJson.toJson(value));
            return measured;
        });
        ValidationResult.Subject huge = new ValidationResult.Subject(SUBJECT.id(), "x".repeat(20_000), "C#m()",
                "java.method", null, null, null, null, "EXACT");
        ValidationResult out = packer.pack(result(List.of(row(0, 20_000, Severity.BREAKING)), 0, huge, List.of(), "small note"));
        assertThat(wire(out)).isEqualTo(fitting.getLast());
        assertThat(out.subject()).isNull();
        assertThat(out.note()).isEqualTo("small note");
        assertThat(out.delivery().omittedFields()).containsExactly("subject");
    }

    @Test
    void mandatoryFailureFrameFitsWithEveryDomainAndMaximumOmissionWidths() throws Exception {
        List<String> domains = List.of("spring.injection", "spring.bean-config", "web.servlet", "spring.endpoint",
                "junit.caller", "java.caller", "jpa.mapping", "liquibase", "config.ref", "collision", "mybatis.mapper", "struts.action",
                "java.type-reference");
        // Conservative disclosure proof across every producer domain, not a claim that one subject emits all 13.
        // 451 = the class-subject maximum since feature 493 (9 capped domains + one collision).
        List<Finding> rows = new ArrayList<>();
        for (int i = 0; i < 451; i++) {
            Finding base = row(i, 0, Severity.BREAKING);
            rows.add(new Finding(domains.get(i % domains.size()), base.severity(), base.confidence(), base.dependentId(),
                    base.dependentKind(), base.linkType(), base.via(), null, base.note(), base.remediation()));
        }
        ValidationResult original = result(rows, Integer.MAX_VALUE - 451, SUBJECT,
                rows.stream().map(Finding::dependentId).toList(), "note");
        AtomicInteger calls = new AtomicInteger();
        ValidationResult out = new ValidationResponsePacker(4096, (value, limit) -> {
            calls.incrementAndGet(); throw new IOException("fixed failure");
        }).pack(original);
        JsonNode value = json(out);
        assertRefusal(value, "measurement_failed", 451, Integer.MAX_VALUE - 451);
        assertThat(value.path("omittedCount").asInt()).isEqualTo(Integer.MAX_VALUE);
        assertThat(value.path("knownSummary").path("byDomain").size()).isEqualTo(13);
        for (int i = 0; i < domains.size(); i++)
            assertThat(value.path("knownSummary").path("byDomain").path(domains.get(i)).asInt()).isEqualTo(i < 9 ? 35 : 34);
        assertThat(value.path("missingEvidenceCount").asInt()).isEqualTo(451);
        assertThat(value.path("knownOverall").asText()).isEqualTo("BREAKING");
        assertThat(bytes(out)).isLessThanOrEqualTo(4096);
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void deliveryCopiesMutableKnowledgeAndOmissionCollections() {
        Map<String, Integer> domains = new LinkedHashMap<>(Map.of("java.caller", 1));
        Map<String, Integer> severities = new LinkedHashMap<>(Map.of("BREAKING", 1));
        List<String> omitted = new ArrayList<>(List.of("subject"));
        var delivery = new ValidationResult.Delivery("measurement_failed", 1, 0, 1, 0,
                Severity.BREAKING, domains, severities, 0, omitted);
        domains.put("java.caller", 9); severities.clear(); omitted.add("note");
        assertThat(delivery.knownByDomain()).containsExactlyEntriesOf(Map.of("java.caller", 1));
        assertThat(delivery.knownBySeverity()).containsExactlyEntriesOf(Map.of("BREAKING", 1));
        assertThat(delivery.omittedFields()).containsExactly("subject");
    }

    static Finding withoutEvidence(Finding row) {
        return new Finding(row.domain(), row.severity(), row.confidence(), row.dependentId(), row.dependentKind(),
                row.linkType(), row.via(), null, row.note(), row.remediation());
    }

    static ValidationResult pack(ValidationResult value, int limit) {
        return new ValidationResponsePacker(limit, CompactJsonSizer::measure).pack(value);
    }

    static Finding row(int index, int width, Severity severity) {
        return new Finding("java.caller", severity, "EXACT", "java.method:M%03d#m()".formatted(index), "java.method", "calls",
                List.of("declares:java.class:C", "call-site:" + index),
                new Finding.Evidence("src/" + index + "/" + "界".repeat(width) + "C.java", index + 1, index + 3),
                "reason " + index, "update caller " + index);
    }

    static ValidationResult result(List<Finding> rows, int cap, ValidationResult.Subject subject, List<String> missing, String note) {
        Map<String, Integer> domains = new TreeMap<>();
        Map<String, Integer> bands = new TreeMap<>();
        rows.forEach(row -> { domains.merge(row.domain(), 1, Integer::sum); bands.merge(row.severity().name(), 1, Integer::sum); });
        return new ValidationResult("ok", null, subject, "delete", Severity.overall(rows.stream().map(Finding::severity).toList()),
                rows, cap > 0, cap, cap > 0 ? "java.caller@after=" + rows.getLast().dependentId() : null,
                domains, bands, UNCHECKED, missing, note, "artifacts-1", "graph-1");
    }

    static void assertRefusal(JsonNode value, String reason, int count, int capped) {
        assertThat(value.path("status").asText()).isEqualTo("validate_refactoring.delivery_refused");
        assertThat(value.path("findingsTruncated").asBoolean()).isTrue();
        assertThat(value.path("omittedCount").asInt(-1)).isEqualTo(count + capped);
        JsonNode delivery = value.path("delivery");
        assertThat(delivery.path("reason").asText()).isEqualTo(reason);
        assertThat(delivery.path("materializedFindings").asInt(-1)).isEqualTo(count);
        assertThat(delivery.path("returnedFindings").asInt(-1)).isZero();
        assertThat(delivery.path("byteOmittedCount").asInt(-1)).isEqualTo(count);
        assertThat(delivery.path("capOmittedCount").asInt(-1)).isEqualTo(capped);
        for (String field : List.of("overall", "summary", "findings", "followupHandle", "nextCursor", "resultHandle"))
            assertThat(value.has(field)).as(field).isFalse();
    }

    static String wire(ValidationResult value) { return ResponseJson.toJson(ValidationPayload.toPayload(value)); }
    static int bytes(ValidationResult value) { return wire(value).getBytes(StandardCharsets.UTF_8).length; }
    static JsonNode json(ValidationResult value) throws Exception { return JSON.readTree(wire(value)); }
}
