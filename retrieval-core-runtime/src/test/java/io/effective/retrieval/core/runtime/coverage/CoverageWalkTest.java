package io.effective.retrieval.core.runtime.coverage;

import static io.effective.retrieval.core.api.model.Confidence.EXACT;
import static io.effective.retrieval.core.api.model.Confidence.HEURISTIC;
import static io.effective.retrieval.core.api.model.Confidence.INFERRED;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;
import org.junit.jupiter.api.Test;

class CoverageWalkTest {
    static final String OWNER = "java.class:demo.Subject";
    static final String METHOD = "java.method:demo.Subject#run()";
    static final String TEST = "test.junit.method";
    static final String PROJECT = "/isolated/a";
    static final TestCoverageReadModel MODEL = new TestCoverageReadModel();
    static final ToIntFunction<TestCoverageView> BYTES =
            v -> ResponseJson.toJsonRaw(v).getBytes(StandardCharsets.UTF_8).length;

    static String id(int i) {
        return String.format(Locale.ROOT, TEST + ":demo.Example#case%05d", i);
    }

    static GraphSnapshot graph(int count) {
        var b = CoverageFixtures.builder().add(METHOD, "java.method", "run")
                .add(OWNER, "java.class", "Subject").declares(OWNER, METHOD);
        for (int i = count - 1; i >= 0; i--) {
            b.add(id(i), TEST, "case" + i).calls(id(i), METHOD, INFERRED);
        }
        return b.buildNoUnboundedScan();
    }

    static TestCoverageView page(GraphSnapshot graph, String subject, String project,
                                 String cursor, ToIntFunction<TestCoverageView> size) {
        return MODEL.page(graph, subject, List.of(), IndexStateSignal.UNKNOWN, project,
                new CoveragePageRequest(cursor, size));
    }

    static TestCoverageView read(GraphSnapshot graph, String subject, String cursor) {
        return page(graph, subject, PROJECT, cursor, BYTES);
    }

    private List<CoverageEntry> walk(GraphSnapshot graph, String subject, int total) {
        var seen = new ArrayList<CoverageEntry>();
        var tokens = new HashSet<String>();
        var first = read(graph, subject, null);
        String token = null;
        do {
            var current = read(graph, subject, token);
            assertThat(read(graph, subject, token)).isEqualTo(current);
            assertThat(current.status()).isEqualTo("ok");
            assertThat(current.subjectId()).isEqualTo(subject);
            assertThat(current.coverageSummary()).isEqualTo(first.coverageSummary());
            if (total > 0) assertThat(current.coverageSummary().total()).isEqualTo(total);
            else assertThat(current.coverageSummary()).isNull();
            var info = current.pageInfo();
            assertThat(info.total()).isEqualTo(total);
            assertThat(info.returned()).isEqualTo(Math.min(100, total - seen.size()));
            assertThat(current.entries()).hasSize(info.returned());
            assertThat(current.notes().callEvidenceCount() + current.notes().namingOnlyCount())
                    .isEqualTo(info.returned());
            seen.addAll(current.entries());
            int left = total - seen.size();
            assertThat(current.truncated()).isEqualTo(left > 0);
            assertThat(current.omittedCount()).isEqualTo(left);
            assertThat(info.omittedCount()).isEqualTo(left);
            assertThat(info.hasMore()).isEqualTo(left > 0);
            token = info.cursor();
            if (left > 0) {
                assertThat(token).isNotBlank().hasSizeLessThanOrEqualTo(128);
                assertThat(tokens.add(token)).isTrue();
                assertThat(current.followupHandle()).isEqualTo(subject + "@after=" + seen.getLast().targetId());
                assertThat(current.packingEvidence().kept()).isEqualTo(info.returned());
                assertThat(current.packingEvidence().dropped()).isEqualTo(left);
                assertThat(current.packingEvidence().byteTrimmed()).isZero();
            } else {
                assertThat(token).isNull();
                assertThat(current.followupHandle()).isNull();
                assertThat(current.packingEvidence()).isNull();
            }
        } while (token != null);
        assertThat(seen).extracting(CoverageEntry::targetId).doesNotHaveDuplicates();
        return seen;
    }

    @Test
    void exactBoundariesPreserveEveryTargetAndConfidenceInBothClassAndMethodViews() {
        for (int count : List.of(0, 1, 99, 100, 101, 173, 200, 301)) {
            var graph = graph(count);
            var expected = new ArrayList<CoverageEntry>();
            for (int i = 0; i < count; i++) {
                expected.add(new CoverageEntry(id(i), TEST, "case" + i, "call-evidence", "INFERRED", false));
            }
            for (String subject : List.of(METHOD, OWNER)) {
                assertThat(walk(graph, subject, count)).containsExactlyElementsOf(expected);
                var first = read(graph, subject, null);
                var legacy = MODEL.coverage(graph, subject);
                assertThat(first.entries()).isEqualTo(legacy.entries());
                assertThat(first.notes()).isEqualTo(legacy.notes());
                assertThat(first.packingEvidence()).isEqualTo(legacy.packingEvidence());
                assertThat(first.diagnostics()).isEqualTo(legacy.diagnostics());
                assertThat(first.coverageSummary()).isEqualTo(legacy.coverageSummary());
                assertThat(first.direction()).isEqualTo("covered_by");
                if (count <= 100) assertThat(first).isEqualTo(legacy);
            }
        }
    }

    @Test
    void deduplicatesSiblingCallsAndClassNamingBeforeCuttingTheSuffix() {
        String sibling = "java.method:demo.Example#case00000()";
        String other = "java.method:demo.Subject#other()";
        var b = CoverageFixtures.builder().add(METHOD, "java.method", "run")
                .add(other, "java.method", "other").add(OWNER, "java.class", "Subject")
                .declares(OWNER, METHOD).declares(OWNER, other).add(sibling, "java.method", "case0")
                .rawLink(CoverageFixtures.link(id(0), sibling, "same_method_as", EXACT))
                .calls(sibling, METHOD, EXACT).calls(sibling, other, EXACT);
        for (int i = 0; i < 107; i++) {
            b.add(id(i), TEST, "case" + i).tests(id(i), OWNER, HEURISTIC);
            if (i > 0 && i < 100) b.calls(id(i), METHOD, INFERRED);
        }
        var g = b.buildNoUnboundedScan();
        var rows = walk(g, OWNER, 107);
        var first = read(g, OWNER, null);
        assertThat(first.notes().callEvidenceCount()).isEqualTo(100);
        assertThat(first.notes().droppedRedundantNaming()).isEqualTo(100);
        assertThat(first.packingEvidence().scoreBasis()).isEqualTo("confidence");
        var tail = read(g, OWNER, first.pageInfo().cursor());
        assertThat(tail.notes().callEvidenceCount()).isZero();
        assertThat(tail.notes().namingOnlyCount()).isEqualTo(7);
        assertThat(tail.notes().droppedRedundantNaming()).isEqualTo(100);
        assertThat(tail.diagnostics()).isEmpty();
        for (int i = 0; i < rows.size(); i++) {
            assertThat(rows.get(i).targetId()).isEqualTo(id(i));
            assertThat(rows.get(i).evidence()).isEqualTo(i < 100 ? "call-evidence" : "naming-only");
            assertThat(rows.get(i).confidence()).isEqualTo(i == 0 ? "EXACT" : i < 100 ? "INFERRED" : "HEURISTIC");
        }
    }

    @Test
    void reverseWalkKeepsInterfaceAmbiguityAndMemberPriority() {
        String type = "java.interface:demo.Port";
        String sibling = "java.method:demo.T#test()";
        var b = CoverageFixtures.builder().add(type, "java.interface", "Port")
                .add(sibling, "java.method", "test").add(id(0), TEST, "test")
                .rawLink(CoverageFixtures.link(id(0), sibling, "same_method_as", EXACT));
        var expected = new ArrayList<CoverageEntry>();
        for (int i = 0; i < 202; i++) {
            String name = String.format(Locale.ROOT, "m%03d", i);
            String member = "java.method:demo.Port#" + name + "()";
            b.add(member, "java.method", name).declares(type, member)
                    .calls(sibling, member, EXACT).tests(id(0), member, HEURISTIC);
            expected.add(new CoverageEntry(member, "java.method", name, "call-evidence", "EXACT", true));
        }
        var g = b.buildNoUnboundedScan();
        assertThat(walk(g, id(0), 202)).containsExactlyElementsOf(expected);
        var head = read(g, id(0), null);
        assertThat(head.direction()).isEqualTo("covers");
        var middle = read(g, id(0), head.pageInfo().cursor());
        assertThat(middle.notes().interfaceAmbiguityCount()).isEqualTo(202);
        assertThat(middle.notes().droppedRedundantNaming()).isEqualTo(202);
        assertThat(middle.entries().getFirst()).isEqualTo(expected.get(100));
        assertThat(middle.packingEvidence().topDropped()).hasSize(2);
    }
}
