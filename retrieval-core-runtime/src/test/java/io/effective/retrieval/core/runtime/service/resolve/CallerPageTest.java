package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CallerPageTest {
    private static final GenerationFreshnessState CURRENT = GenerationFreshnessState.CURRENT;

    private static String qualified(int n) {
        return "p.C%03d#save()".formatted(n);
    }

    private static Artifact method(int n) {
        String qualified = qualified(n);
        Evidence evidence = new Evidence("p", "F.java", 1, 1, "save", "x", Confidence.EXACT);
        return new Artifact("java.method:" + qualified, "java.method", "root", "save", qualified,
                "s", "t", "F.java:L1", Map.of(), "p", "g", List.of(evidence));
    }

    private static ResolveSymbolService service(int count, int replaceLast) {
        var input = new ArrayList<Artifact>();
        for (int i = 0; i < count; i++) input.add(method(i));
        if (replaceLast > 0) input.set(count - 1, method(replaceLast));
        Collections.reverse(input);
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(input, "g");
        return new ResolveSymbolService(search);
    }

    private static ResolveSymbolRequest request(String token, Integer limit) {
        return new ResolveSymbolRequest("save", "java.method", limit, token);
    }

    private static ResolveSymbolOutcome page(ResolveSymbolService service, String token, Integer size) {
        return service.resolve(request(token, size), "g", CURRENT);
    }

    @Test
    void pagesConcatenateExactlyInLegacyOrderAcrossProcesses() {
        var service = service(51, 0);
        var other = service(51, 0);
        var legacy = page(service, null, 50);
        assertThat(legacy.nextCallerPage()).isNull();
        assertThat(legacy.omittedCount()).isOne();
        assertThat(legacy.candidates()).containsExactlyElementsOf(page(service, "first", 50).candidates());
        for (int size : List.of(1, 10, 50)) {
            var rows = new ArrayList<ResolvedRef>();
            String token = "first";
            do {
                var result = page(service, token, size);
                assertThat(result).isEqualTo(page(other, token, size));
                assertThat(result.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
                assertThat(result.callerPageRejected()).isFalse();
                assertThat(result.candidates()).hasSize(Math.min(size, 51 - rows.size()));
                for (var row : result.candidates()) {
                    assertThat(row.rank()).isEqualTo(rows.size() + 1);
                    assertThat(row.qualifiedName()).isEqualTo(qualified(rows.size()));
                    assertThat(row.artifactId()).isEqualTo("java.method:" + row.qualifiedName());
                    assertThat(row.confidence()).isEqualTo(Confidence.EXACT);
                    assertThat(row.matchedAttributes()).extracting("key").contains("qualifiedName");
                    rows.add(row);
                }
                assertThat(result.omittedCount()).isEqualTo(51 - rows.size());
                assertThat(result.truncated()).isEqualTo(rows.size() < 51);
                token = result.nextCallerPage();
                if (rows.size() < 51) assertThat(token).matches("p1\\.[1-9][0-9]*\\.[0-9a-f]{64}");
                else assertThat(token).isNull();
            } while (token != null);
            assertThat(rows).hasSize(51);
        }
    }

    @Test
    void defaultLimitAndExactBoundary() {
        var service = service(20, 0);
        var first = page(service, "first", null);
        assertThat(first).isEqualTo(page(service, "first", 10));
        assertThat(first.candidates()).hasSize(10);
        assertThat(first.omittedCount()).isEqualTo(10);
        var last = page(service, first.nextCallerPage(), 10);
        assertThat(last.nextCallerPage()).isNull();
        assertThat(last.candidates()).hasSize(10);
        assertThat(last.candidates().getLast().rank()).isEqualTo(20);
        assertThat(last.omittedCount()).isZero();
        assertThat(last.truncated()).isFalse();
        assertThat(page(service, "first", 20).nextCallerPage()).isNull();
    }

    private static void refused(ResolveSymbolOutcome result) {
        assertThat(result.callerPageRejected()).isTrue();
        assertThat(result.nextCallerPage()).isNull();
        assertThat(result.candidates()).isEmpty();
        assertThat(result.unique()).isNull();
        assertThat(result.nearMisses()).isEmpty();
        assertThat(result.tokenNearMisses()).isEmpty();
        assertThat(result.diagnostics()).extracting("code").doesNotContain("resolve.no_match");
    }

    @Test
    void refusesCrossRequestAndStaleOrReplacedPublication() {
        var service = service(5, 0);
        String token = page(service, "first", 2).nextCallerPage();
        var query = request(token, 2);
        refused(service.resolve(query, "new", CURRENT));
        refused(service.resolve(query, "g", GenerationFreshnessState.STALE));
        refused(service.resolve(query, "", CURRENT));
        refused(service.resolve(query, null, CURRENT));
        refused(service.resolve(new ResolveSymbolRequest("Save", "java.method", 2, token), "g", CURRENT));
        refused(service.resolve(new ResolveSymbolRequest("save", "java.class", 2, token), "g", CURRENT));
        refused(page(service, token, 1));
        refused(page(service(5, 99), token, 2));
        refused(page(service(6, 0), token, 2));
        refused(page(service(4, 0), token, 2));
        var trim = new ResolveSymbolRequest("  save ", "java.method", 2, token);
        assertThat(service.resolve(trim, "g", CURRENT)).isEqualTo(page(service, token, 2));
    }

    @Test
    void refusesChangedAnswerAndBadOffsetsWithoutRevealingAlternatives() {
        var service = service(10, 0);
        String token = page(service, "first", 2).nextCallerPage();
        refused(page(service(1, 0), token, 2));
        refused(service.resolve(new ResolveSymbolRequest("missing", "java.method", 2, token), "g", CURRENT));
        refused(service.resolve(new ResolveSymbolRequest("#", "java.method", 2, token), "g", CURRENT));
        for (String bad : List.of("", "first ", "0", "x".repeat(129), token + "0", "p2" + token.substring(2),
                token.replace(".2.", ".02."), token.replace(".2.", ".1."), token.replace(".2.", ".4."),
                token.replace(".2.", ".10."), token.replace(".2.", ".2147483648."))) {
            refused(page(service, bad, 2));
        }
        for (int size : List.of(-1, 0, 51, 10000)) refused(page(service, "first", size));
    }

    @Test
    void keepsInitialAbsenceAndUniqueAndLegacyClamping() {
        var service = service(1, 0);
        var answer = page(service, "first", 1);
        assertThat(answer.variant()).isEqualTo(ResolveSymbolOutcome.Variant.UNIQUE);
        assertThat(answer.unique().rank()).isOne();
        assertThat(answer.nextCallerPage()).isNull();
        assertThat(answer.callerPageRejected()).isFalse();
        var missing = new ResolveSymbolRequest("absent", "java.method", 1, "first");
        var none = service.resolve(missing, "g", CURRENT);
        assertThat(none.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(none.diagnostics()).extracting("code").contains("resolve.no_match");
        assertThat(none.callerPageRejected()).isFalse();
        assertThat(none.nextCallerPage()).isNull();
        var many = service(51, 0);
        assertThat(page(many, null, 51).candidates()).hasSize(50);
        assertThat(page(many, null, 0).candidates()).hasSize(10);
        many.setCandidateScanCapForTests(2);
        assertThat(page(many, null, 10).candidates()).hasSize(2);
        refused(page(many, "first", 10));
    }

    @Test
    void directSerializationOmitsInactiveFieldsAndRetainsActivePagingState() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var service = service(3, 0);
        var plain = new ResolveSymbolRequest("save", "java.method", 2);
        assertThat(json.readTree(json.writeValueAsBytes(plain)).has("callerPage")).isFalse();
        var legacy = json.readTree(json.writeValueAsBytes(service.resolve(plain, "g", CURRENT)));
        assertThat(legacy.has("nextCallerPage")).isFalse();
        assertThat(legacy.has("callerPageRejected")).isFalse();
        var request = request("first", 2);
        assertThat(json.readTree(json.writeValueAsBytes(request)).path("callerPage").asText()).isEqualTo("first");
        var first = json.readTree(json.writeValueAsBytes(service.resolve(request, "g", CURRENT)));
        assertThat(first.path("nextCallerPage").asText()).startsWith("p1.2.");
        assertThat(first.has("callerPageRejected")).isFalse();
        var stale = json.readTree(json.writeValueAsBytes(service.resolve(request, "g", GenerationFreshnessState.STALE)));
        assertThat(stale.path("callerPageRejected").asBoolean()).isTrue();
        assertThat(stale.has("nextCallerPage")).isFalse();
    }

    @Test
    void maximumPageSizeHasThreeDistinctTerminalAnswers() {
        var service = service(50, 0);
        var none = service.resolve(new ResolveSymbolRequest("absent", "java.method", 50, "first"), "g", CURRENT);
        var unique = page(service(1, 0), "first", 50);
        var exact = page(service, "first", 50);
        assertThat(none.variant()).isEqualTo(ResolveSymbolOutcome.Variant.NONE);
        assertThat(none.diagnostics()).extracting("code").contains("resolve.no_match");
        assertThat(unique.variant()).isEqualTo(ResolveSymbolOutcome.Variant.UNIQUE);
        assertThat(unique.unique().qualifiedName()).isEqualTo(qualified(0));
        assertThat(exact.variant()).isEqualTo(ResolveSymbolOutcome.Variant.CANDIDATES);
        assertThat(exact.candidates()).hasSize(50);
        for (int i = 0; i < 50; i++) {
            assertThat(exact.candidates().get(i).rank()).isEqualTo(i + 1);
            assertThat(exact.candidates().get(i).qualifiedName()).isEqualTo(qualified(i));
        }
        for (var terminal : List.of(none, unique, exact)) {
            assertThat(terminal.omittedCount()).isZero();
            assertThat(terminal.truncated()).isFalse();
            assertThat(terminal.callerPageRejected()).isFalse();
            assertThat(terminal.nextCallerPage()).isNull();
        }
    }

    @Test
    void incompleteLuceneScanNeverProducesAUsablePageEvenWhenTheWindowFits() {
        var search = new LuceneArtifactSearch();
        search.setResolveCollectorCapForTests(2);
        search.index(List.of(method(0), method(1), method(2)), "g");
        var service = new ResolveSymbolService(search);
        var page = page(service, "first", 1);
        refused(page);
        assertThat(page.diagnostics()).extracting("code").contains(ResolveDiagnosticCodes.CANDIDATE_SCAN_TRUNCATED);
        assertThat(page(service, null, 1).candidates()).hasSize(1);
    }
}
