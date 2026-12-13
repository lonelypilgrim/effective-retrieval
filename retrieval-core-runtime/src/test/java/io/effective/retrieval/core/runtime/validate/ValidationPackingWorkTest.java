package io.effective.retrieval.core.runtime.validate;

import static io.effective.retrieval.core.runtime.validate.ValidationResponsePackerTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.output.CompactJsonSizer;
import io.effective.retrieval.core.runtime.output.ResponseJson;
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

class ValidationPackingWorkTest {
    @ParameterizedTest
    @ValueSource(ints = {7, 8, 9, 10, 11, 50})
    void everyCandidateLengthIsCheckedByAnIndependentServedByteOracle(int count) throws Exception {
        List<Finding> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) rows.add(row(i, 500, i < 3 ? Severity.BREAKING : Severity.REVIEW));
        ValidationResult original = result(rows, 0, SUBJECT, List.of(), "Unicode 😀 and escaped \" note");
        String before = wire(original);
        for (int limit : List.of(4096, 9000, 21000)) {
            ValidationResult out = pack(original, limit);
            if (bytes(original) <= limit) {
                assertThat(out).isSameAs(original);
            } else {
                int expected = 0;
                for (int keep = 1; keep <= count; keep++) {
                    if (candidateBytes(original, out, keep) <= limit) expected = keep;
                }
                assertThat(out.findings()).containsExactlyElementsOf(rows.subList(0, expected));
                if (expected > 0) {
                    assertThat(out.overall()).isEqualTo(Severity.BREAKING);
                    assertThat(ValidationPayload.toPayload(out)).isEqualTo(candidate(original, out, expected));
                    List<JsonNode> wanted = projectedRows(original).subList(0, expected).stream()
                            .<JsonNode>map(value -> JSON.valueToTree(ResponseJson.compact(value))).toList();
                    assertThat(expanded(json(out))).containsExactlyElementsOf(wanted);
                    assertThat(out.omittedCount()).isEqualTo(count - expected);
                } else assertThat(out.status()).isEqualTo(ValidationResult.STATUS_DELIVERY_REFUSED);
            }
            assertThat(bytes(out)).isLessThanOrEqualTo(limit);
            assertThat(wire(original)).isEqualTo(before);
        }
    }

    @Test
    void tenFindingsCanFitWhenNineDoNotBecauseWholeEvidenceBecomesShared() throws Exception {
        List<Finding> rows = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            Finding base = row(i, 0, Severity.BREAKING);
            String evidence = i == 8 ? "different/" + "d".repeat(6000)
                    : i == 10 ? "huge/" + "z".repeat(100_000) : "shared/" + "s".repeat(6000);
            rows.add(new Finding(base.domain(), base.severity(), base.confidence(), base.dependentId(), base.dependentKind(),
                    base.linkType(), base.via(), new Finding.Evidence(evidence, 1, 2), base.note(), base.remediation()));
        }
        ValidationResult original = result(rows, 0, SUBJECT, List.of(), "note");
        ValidationResult out = pack(original, 20_000);
        assertThat(bytes(original)).isGreaterThan(20_000);
        assertThat(candidateBytes(original, out, 9)).isGreaterThan(20_000);
        assertThat(candidateBytes(original, out, 10)).isLessThanOrEqualTo(20_000);
        assertThat(out.findings()).containsExactlyElementsOf(rows.subList(0, 10));
        JsonNode value = json(out);
        assertThat(value.path("findingsDefaults").path("evidence").path("sourcePath").asText()).isEqualTo("shared/" + "s".repeat(6000));
        assertThat(expanded(value).get(8).path("evidence").path("sourcePath").asText()).isEqualTo("different/" + "d".repeat(6000));
        assertThat(out.delivery().byteOmittedCount()).isEqualTo(1);
    }

    @Test
    void fourHundredFiftyOneDistinctGiantRowsRespectAttemptAndOutputBounds() throws Exception {
        ValidationResult produced = maximumResult();
        List<Finding> rows = new ArrayList<>();
        for (int i = 0; i < produced.findings().size(); i++) {
            Finding base = produced.findings().get(i);
            rows.add(new Finding(base.domain(), base.severity(), base.confidence(), base.dependentId(), base.dependentKind(),
                    base.linkType(), base.via(), new Finding.Evidence("src/" + i + "/" + "界".repeat(90_000), 1, 2), base.note(), base.remediation()));
        }
        ValidationResult stress = new ValidationResult(produced.status(), produced.recoveryHint(), produced.subject(),
                produced.changeType(), produced.overall(), rows, produced.findingsTruncated(), produced.omittedCount(),
                produced.followupHandle(), produced.byDomain(), produced.bySeverity(), produced.uncheckedDomains(),
                produced.missingEvidence(), produced.note(), produced.artifactGenerationId(), produced.graphGenerationId());
        int limit = ValidateRefactoringReadModel.RESPONSE_SIZE_CEILING;
        List<Integer> measuredBytes = new ArrayList<>();
        List<Integer> prefixLengths = new ArrayList<>();
        ValidationResponsePacker packer = new ValidationResponsePacker(limit, (payload, bound) -> {
            Map<?, ?> map = (Map<?, ?>) payload;
            if ("ok".equals(map.get("status")) && map.get("delivery") instanceof Map<?, ?> delivery)
                prefixLengths.add((Integer) delivery.get("returnedFindings"));
            var measured = CompactJsonSizer.measure(payload, bound);
            measuredBytes.add(measured.bytes());
            return measured;
        });
        ValidationResult out = packer.pack(stress);
        assertRefusal(json(out), "first_finding_too_large", 451, 0);
        assertThat(json(out).path("knownOverall").asText()).isEqualTo("BREAKING");
        assertThat(prefixLengths).containsExactlyElementsOf(java.util.stream.IntStream.iterate(451, n -> n >= 0, n -> n - 1).boxed().toList());
        assertThat(measuredBytes.size()).isLessThanOrEqualTo(451 + 12);
        assertThat(measuredBytes).allSatisfy(size -> assertThat(size).isLessThanOrEqualTo(limit + CompactJsonSizer.MAX_BUFFER_BYTES));
        assertThat(measuredBytes.stream().filter(size -> size > limit).count()).isEqualTo(452);
        assertThat(bytes(out)).isLessThanOrEqualTo(limit);
        System.out.println("ER425 distinct451 measurement attempts=" + measuredBytes.size() + " maxCount=" + measuredBytes.stream().mapToInt(Integer::intValue).max().orElseThrow());
    }

    @Test
    void separatelyAllocatedEqualGiantValuesAreActuallyHoisted() throws Exception {
        List<Finding> rows = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            Finding base = row(i, 0, Severity.BREAKING);
            String path = new String("shared/" + "😀".repeat(30_000));
            rows.add(new Finding(base.domain(), base.severity(), base.confidence(), base.dependentId(), base.dependentKind(),
                    base.linkType(), base.via(), new Finding.Evidence(path, 2, 3), base.note(), base.remediation()));
        }
        assertThat(rows.get(0).evidence().sourcePath()).isEqualTo(rows.get(1).evidence().sourcePath())
                .isNotSameAs(rows.get(1).evidence().sourcePath());
        AtomicInteger calls = new AtomicInteger();
        ValidationResult original = result(rows, 0, SUBJECT, List.of(), "note");
        ValidationResult out = new ValidationResponsePacker(262144, (payload, limit) -> {
            calls.incrementAndGet(); return CompactJsonSizer.measure(payload, limit);
        }).pack(original);
        assertThat(out).isSameAs(original);
        assertThat(calls.get()).isEqualTo(1);
        JsonNode value = json(out);
        assertThat(value.path("findingsDefaults").path("evidence").path("sourcePath").asText()).isEqualTo(rows.getFirst().evidence().sourcePath());
        assertThat(value.path("findings")).allSatisfy(row -> assertThat(row.has("evidence")).isFalse());
        assertThat(expanded(value)).allSatisfy(row -> assertThat(row.path("evidence").path("lineStart").asInt()).isEqualTo(2));
        assertThat(out.findings()).containsExactlyElementsOf(rows);
        assertThat(bytes(out)).isLessThanOrEqualTo(262144);
        System.out.println("ER425 equal-content16 measurement attempts=" + calls.get() + " compactBytes=" + bytes(out));
    }

    @Test
    void realGraphReachesNineDomainCapsPlusOneCollision() {
        // Feature 493 raised the class-subject maximum from 8 capped domains (401) to 9 (451): java.type-reference.
        ValidationResult out = maximumResult();
        assertThat(out.findings()).hasSize(451);
        assertThat(out.byDomain()).containsExactlyInAnyOrderEntriesOf(Map.of("spring.injection", 50, "spring.bean-config", 50,
                "web.servlet", 50, "junit.caller", 50, "java.caller", 50, "jpa.mapping", 50, "config.ref", 50,
                "mybatis.mapper", 50, "java.type-reference", 50, "collision", 1));
        assertThat(out.bySeverity()).containsExactlyInAnyOrderEntriesOf(Map.of("BREAKING", 201, "REVIEW", 250));
        assertThat(out.overall()).isEqualTo(Severity.BREAKING);
        assertThat(out.omittedCount()).isZero();
        assertThat(out.findingsTruncated()).isFalse();
        assertThat(bytes(out)).isLessThanOrEqualTo(262144);
    }

    private static ValidationResult maximumResult() {
        String target = "java.class:C";
        var builder = ValidateRefactoringFixtures.builder().add(target, "java.class", "C", "C.java")
                .add("java.class:Other", "java.class", "Other", "Other.java");
        for (int i = 0; i < 50; i++) {
            String bean = "spring.bean:b" + i;
            String injector = "java.class:I" + i;
            builder.add(bean, "spring.bean", "b" + i, "beans.xml").link(bean, target, "configured_as", Confidence.EXACT)
                    .add(injector, "java.class", "I" + i, "I.java").link(injector, bean, "injects", Confidence.EXACT);
            for (String[] pair : List.of(new String[]{"web.servlet", "web.handled_by"}, new String[]{"junit.test", "tests"},
                    new String[]{"java.method", "calls"}, new String[]{"config.property", "configures"})) {
                String id = pair[0] + ":D" + i;
                builder.add(id, pair[0], "D" + i, "D.java").link(id, target, pair[1], Confidence.INFERRED);
            }
            for (String[] pair : List.of(new String[]{"db.table", "maps_to"}, new String[]{"mybatis.statement", "class.implements_statement"})) {
                String id = pair[0] + ":D" + i;
                builder.add(id, pair[0], "D" + i, "D.xml").link(target, id, pair[1], Confidence.EXACT);
            }
            // Feature 493: the ninth capped class domain, java.type-reference (an EXACT extends clause is BREAKING).
            String sub = "java.class:S" + i;
            builder.add(sub, "java.class", "S" + i, "S" + i + ".java").link(sub, target, "extends", Confidence.EXACT);
        }
        return new ValidateRefactoringReadModel().validate(builder.build(), target, ChangeType.RENAME,
                "Other", null, null, true);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> projectedRows(ValidationResult original) {
        return (List<Map<String, Object>>) ValidationPayload.toPayload(original).get("findings");
    }

    /** Independent prefix oracle edits the served map and sums source rows, never calls packer helpers. */
    private static Map<String, Object> candidate(ValidationResult original, ValidationResult delivered, int keep) {
        Map<String, Object> value = new LinkedHashMap<>(ValidationPayload.toPayload(original));
        List<Map<String, Object>> rows = projectedRows(original).subList(0, keep);
        value.put("findings", rows);
        Map<String, Integer> domains = new TreeMap<>();
        Map<String, Integer> bands = new TreeMap<>();
        rows.forEach(row -> { domains.merge((String) row.get("domain"), 1, Integer::sum); bands.merge((String) row.get("severity"), 1, Integer::sum); });
        value.put("summary", Map.of("byDomain", domains, "bySeverity", bands));
        value.put("findingsTruncated", true);
        value.put("omittedCount", original.omittedCount() + original.findings().size() - keep);
        Map<?, ?> actualDisclosure = (Map<?, ?>) ValidationPayload.toPayload(delivered).get("delivery");
        value.put("delivery", Map.of("reason", "response_too_large", "materializedFindings", original.findings().size(),
                "returnedFindings", keep, "byteOmittedCount", original.findings().size() - keep, "capOmittedCount", original.omittedCount(),
                "scope", actualDisclosure.get("scope"), "omittedFields", List.of()));
        return value;
    }

    private static int candidateBytes(ValidationResult original, ValidationResult delivered, int keep) {
        return ResponseJson.toJson(candidate(original, delivered, keep)).getBytes(StandardCharsets.UTF_8).length;
    }

    private static List<JsonNode> expanded(JsonNode value) {
        List<JsonNode> rows = new ArrayList<>();
        value.path("findings").forEach(row -> {
            ObjectNode merged = value.path("findingsDefaults").isObject() ? ((ObjectNode) value.path("findingsDefaults")).deepCopy() : JSON.createObjectNode();
            row.fields().forEachRemaining(field -> merged.set(field.getKey(), field.getValue()));
            rows.add(merged);
        });
        return rows;
    }
}
