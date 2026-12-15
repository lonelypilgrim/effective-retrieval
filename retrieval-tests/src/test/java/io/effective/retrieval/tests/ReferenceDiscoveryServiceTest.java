package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.TestReferences;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.api.testing.Sequential;
import io.effective.retrieval.core.runtime.coverage.TestCoverageService;
import io.effective.retrieval.core.runtime.coverage.TestReferenceEvidence;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.recommendtests.RecommendationPayload;
import io.effective.retrieval.core.runtime.review.ReviewPacketWire;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

@Sequential
class ReferenceDiscoveryServiceTest {
    private static final String FLAG = "er.testReferences";
    private static final String ID = "java.class:a.Subject";
    private static final String SECOND = "java.class:a.Second";
    private static final String METHOD = "java.method:a.Subject#run()";
    private static final String TEST = "test.junit.method:b.Call#actual";
    private static final String MISSING = "java.class:a.Missing";
    private static final ReviewControls COVERAGE = controls(50,25,262144);
    private static final ReviewTarget TARGET = new ReviewTarget(ID,TargetKind.ARTIFACT_ID);
    private static final ReviewExecution ADVISORY = new ReviewExecution("advisory","local",List.of());
    private final String original = System.getProperty(FLAG);
    private RetrievalService service;
    @TempDir Path root;

    private static ReviewControls controls(int items, int cap, int bytes) {
        return new ReviewControls(List.of("coverage"),1,Confidence.HEURISTIC,items,bytes,cap);
    }

    private void write(String path, String content) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file,content);
    }

    @BeforeEach
    void prepare() throws IOException {
        System.clearProperty(FLAG);
        write("retrieval-profile.yml","sourceRoots:\n  java.source: [ main ]\n  java.test: [ checks ]\n");
        write("main/a/Subject.java","package a;\npublic class Subject {\n public static void run() {}\n}\n");
        write("main/a/Second.java","package a;\npublic class Second {}\n");
        String header = "package b;\nimport org.junit.jupiter.api.Test;\nimport a.Subject;\n";
        write("checks/b/Field.java",header+"class Field {\n Subject field;\n a.Second other;\n @Test void x() {}\n}\n");
        write("checks/b/Call.java",header+"class Call {\n @Test void actual() { Subject.run(); }\n}\n");
        write("checks/a/SubjectTest.java","package a;\nimport org.junit.jupiter.api.Test;\n"
                +"class SubjectTest {\n @Test void unrelatedScenario() {}\n}\n");
        service = RetrievalRuntimeFactory.localDefault().create(root);
        service.indexProject(root);
    }

    @AfterEach
    void release() {
        if (original == null) System.clearProperty(FLAG);
        else System.setProperty(FLAG, original);
        if (service != null) service.release();
    }

    private static void enable() {
        System.setProperty(FLAG,"true");
    }

    private ReviewPacket review(ReviewControls controls) {
        return review("test-reviewer",List.of(TARGET),controls,ReviewExecution.defaults());
    }

    private ReviewPacket review(String role, List<ReviewTarget> targets, ReviewControls controls,
                                ReviewExecution execution) {
        return service.assembleReviewContext(role,targets,List.of(),controls,execution,null);
    }

    @Test
    void addedWireProjectionNeverLeaksIntoRawModelsOrExecutorInput() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var before = review(COVERAGE);
        var recommendation = service.recommendTests(List.of(ID),true,10);
        var raw = mapper.valueToTree(before);
        var rawRecommendation = mapper.valueToTree(recommendation);
        assertThat(raw.has("testReferences")).isFalse();
        assertThat(rawRecommendation.has("testReferences")).isFalse();
        var prompt = mapper.writeValueAsString(before.deterministic());
        enable();
        var after = review(COVERAGE);
        assertThat(after.testReferences()).hasSize(1);
        assertThat(mapper.valueToTree(after).has("testReferences")).isFalse();
        assertThat(mapper.writeValueAsString(after.deterministic())).isEqualTo(prompt);
        var expected = mapper.valueToTree(ReviewPacketWire.toWire(after));
        assertThat(expected.at("/deterministic/targets/0/coverage/testReferences/items").size()).isEqualTo(2);
        var enriched = service.recommendTests(List.of(ID),true,10);
        assertThat(enriched.testReferences().items()).hasSize(2);
        assertThat(mapper.valueToTree(enriched).has("testReferences")).isFalse();
        assertThat(mapper.writeValueAsString(enriched)).isEqualTo(mapper.writeValueAsString(recommendation));
        assertThat(RecommendationPayload.toPayload(enriched)).containsKey("testReferences");
    }

    @Test
    void optionalEvidenceLeavesEveryCoverageFieldAndCallFirstOrderUntouched() {
        var before = service.getTestCoverage(ID);
        assertThat(before.testReferences()).isNull();
        assertThat(before.entries()).extracting(e -> e.evidence()).containsExactly("call-evidence","naming-only");
        assertThat(before.entries().getFirst().targetId()).isEqualTo(TEST);
        assertThat(before.notes().callEvidenceCount()).isOne();
        assertThat(before.notes().namingOnlyCount()).isOne();
        enable();
        var after = service.getTestCoverage(ID);
        assertThat(after.withTestReferences(null)).isEqualTo(before);
        var refs = after.testReferences();
        assertThat(refs).isNotNull();
        assertThat(refs.items()).extracting(TestReferences.Item::testClass).containsExactly("b.Call","b.Field");
        assertThat(refs.items()).allMatch(r -> r.subjectId().equals(ID));
        assertThat(after.withPageInfo(after.pageInfo())).isEqualTo(after);
        assertThat(after.withPackingEvidence(after.packingEvidence())).isEqualTo(after);
        assertThat(after.withCoverageSummary(after.coverageSummary())).isEqualTo(after);
        assertThat(service.getTestCoverage(ID)).isEqualTo(after);
        System.setProperty(FLAG,"no");
        assertThat(service.getTestCoverage(ID)).isEqualTo(before);
    }

    @Test
    void recommendationAddsClassPairsWithoutChangingTheLegacyDecisionOrTierCaps() {
        List<String> duplicate = List.of(ID,SECOND,ID,METHOD);
        var before = service.recommendTests(duplicate,true,1);
        assertThat(before.ok()).isTrue();
        assertThat(before.testReferences()).isNull();
        var expected = RecommendationPayload.toPayload(before);
        assertThat(expected).doesNotContainKey("testReferences");
        enable();
        var after = service.recommendTests(duplicate,true,1);
        assertThat(after.withTestReferences(null)).isEqualTo(before);
        assertThat(after.withPackingEvidence(after.packingEvidence())).isEqualTo(after);
        assertThat(after.withRecallDiagnostics(after.recallDiagnostics())).isEqualTo(after);
        assertThat(after.testReferences().items()).extracting(TestReferences.Item::subjectId)
                .containsExactly(SECOND,ID,ID);
        var payload = RecommendationPayload.toPayload(after);
        assertThat(payload.remove("testReferences")).isNotNull();
        assertThat(payload).isEqualTo(expected);
        assertThat(service.recommendTests(List.of(ID),false,1).testReferences())
                .isEqualTo(service.getTestCoverage(ID).testReferences());
        assertThat(service.recommendTests(duplicate,true,1)).isEqualTo(after);
    }

    @Test
    void referenceOnlySubjectRetainsZeroCallsAndUnchangedGap() {
        var before = service.getTestCoverage(SECOND);
        var rec = service.recommendTests(List.of(SECOND),true,5);
        var target = List.of(new ReviewTarget(SECOND,TargetKind.ARTIFACT_ID));
        var packet = review("test-reviewer",target,COVERAGE,null);
        assertThat(before.entries()).isEmpty();
        assertThat(rec.directEvidenceTests()).isEmpty();
        assertThat(packet.deterministic().targets().getFirst().coverage().coverageGap()).isTrue();
        enable();
        assertThat(service.getTestCoverage(SECOND).withTestReferences(null)).isEqualTo(before);
        assertThat(service.recommendTests(List.of(SECOND),true,5).withTestReferences(null)).isEqualTo(rec);
        var with = review("test-reviewer",target,COVERAGE,null);
        assertThat(with.deterministic()).isEqualTo(packet.deterministic());
        assertThat(with.testReferences().get(0).items()).singleElement()
                .satisfies(item -> assertThat(item.testClass()).isEqualTo("b.Field"));
    }

    @Test
    void methodOnlyTestsUnknownAndMissingCoverageStayUnchanged() {
        var structure = new ReviewControls(List.of("structure"),1,Confidence.EXACT,10,4096,5);
        var without = review(structure);
        var advisory = review("test-reviewer",List.of(TARGET),COVERAGE,ADVISORY);
        var byPath = List.of(new ReviewTarget("main/a/Subject.java",TargetKind.PATH));
        var path = review("test-reviewer",byPath,COVERAGE,null);
        var empty = service.recommendTests(List.of(),false,5);
        var method = service.getTestCoverage(METHOD);
        var test = service.getTestCoverage(TEST);
        var missing = service.getTestCoverage(MISSING);
        enable();
        assertThat(review(structure)).isEqualTo(without);
        assertThat(review("test-reviewer",List.of(TARGET),COVERAGE,ADVISORY)).isEqualTo(advisory);
        assertThat(review("test-reviewer",byPath,COVERAGE,null)).isEqualTo(path);
        assertThat(service.recommendTests(List.of(),false,5)).isEqualTo(empty);
        assertThat(service.getTestCoverage(METHOD)).isEqualTo(method);
        assertThat(service.getTestCoverage(TEST)).isEqualTo(test);
        assertThat(service.getTestCoverage(MISSING)).isEqualTo(missing);
        for (String id : List.of(METHOD,TEST,MISSING,"java.class:b.Call")) {
            assertThat(service.recommendTests(List.of(id),true,5).testReferences()).isNull();
            assertThat(review("test-reviewer",List.of(new ReviewTarget(id,TargetKind.ARTIFACT_ID)),
                    COVERAGE,null).testReferences()).isEmpty();
        }
        assertThat(review("unavailable",List.of(TARGET),COVERAGE,null).testReferences()).isEmpty();
    }

    @Test
    void reviewsRespectBothRemainingItemBudgetsAndExactSerializedSize() {
        var prior = review(COVERAGE);
        assertThat(prior.testReferences()).isEmpty();
        assertThat(prior.deterministic().targets().getFirst().coverage().coveringTests()).hasSize(2);
        enable();
        var full = review(COVERAGE);
        assertThat(full.deterministic()).isEqualTo(prior.deterministic());
        assertThat(full.testReferences().get(0)).isEqualTo(service.getTestCoverage(ID).testReferences());
        assertThat(full.meta().bounds().serializedByteSize()).isEqualTo(ReviewPacketWire.serializedWireSize(full))
                .isGreaterThan(prior.meta().bounds().serializedByteSize());
        assertThat(full.meta().truncated()).isEqualTo(prior.meta().truncated());
        assertThat(full.meta().cursor()).isEqualTo(prior.meta().cursor());
        assertThat(full).isEqualTo(review(COVERAGE));
        for (var settings : List.of(controls(3,25,262144),controls(50,3,262144))) {
            var one = review(settings);
            assertThat(one.deterministic()).isEqualTo(prior.deterministic());
            var prefix = one.testReferences().get(0);
            assertThat(prefix.items()).containsExactly(full.testReferences().get(0).items().getFirst());
            assertThat(prefix.partial()).isTrue();
            assertThat(one.meta().bounds().serializedByteSize()).isEqualTo(ReviewPacketWire.serializedWireSize(one));
        }
        var noSlots = review(controls(2,25,262144));
        assertThat(noSlots.deterministic()).isEqualTo(prior.deterministic());
        assertThat(noSlots.testReferences().get(0).partial()).isTrue();
        assertThat(noSlots.testReferences().get(0).items()).isEmpty();
        var clipped = review(controls(1,25,262144));
        assertThat(clipped.deterministic().targets().getFirst().coverage().coveringTests()).hasSize(1);
        assertThat(clipped.testReferences().get(0).items()).isEmpty();
        assertThat(clipped.meta().truncated()).isTrue();
    }

    @Test
    void registryPostureIsCountedWhenThePrimaryReviewIsTruncated() throws Exception {
        enable();
        var packet = review(controls(1,25,262144));
        assertThat(packet.meta().truncated()).isTrue();
        assertThat(packet.testReferences()).isNotEmpty();
        var registry = RetrievalRuntimeFactory.localDefault().edgeTypeRegistry();
        var payload = ReviewPacketWire.toWire(packet,registry);
        String text = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(payload);
        var parsed = new com.fasterxml.jackson.databind.ObjectMapper().readTree(text);
        assertThat(parsed.at("/completeness/posture").isTextual()).isTrue();
        assertThat(parsed.at("/meta/bounds/serializedByteSize").asInt())
                .isEqualTo(text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        assertThat(parsed.at("/deterministic/targets/0/coverage/testReferences/partial").asBoolean()).isTrue();
        assertThat(parsed.at("/deterministic/targets/0/coverage/coveringTests/0/artifactId").asText()).isEqualTo(TEST);
        assertThat(ReviewPacketWire.toWire(packet,registry)).isEqualTo(payload);
    }

    @Test
    void registryRecountsRowsEvenWhenOnlyAnotherSectionWasClipped() throws Exception {
        write("main/a/Second.java","package a;\npublic class Second { public static void run() {} }\n");
        write("checks/b/Heavy.java","package b;\nimport org.junit.jupiter.api.Test;\nimport a.Second;\n"
                + "class Heavy {\n @Test void a() { Second.run(); }\n @Test void b() { Second.run(); }\n"
                + " @Test void c() { Second.run(); }\n @Test void d() { Second.run(); }\n"
                + " @Test void e() { Second.run(); }\n}\n");
        service.indexProject(root);
        enable();
        var second = new ReviewTarget(SECOND,TargetKind.ARTIFACT_ID);
        var registry = RetrievalRuntimeFactory.localDefault().edgeTypeRegistry();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        for (var targets : List.of(List.of(second,TARGET),List.of(TARGET,second))) {
            var full = review("test-reviewer",targets,controls(50,4,9999),null);
            assertThat(full.meta().truncated()).isTrue();
            var expected = full.deterministic().targets();
            int slot = expected.getFirst().artifactId().equals(ID) ? 0 : 1;
            assertThat(full.testReferences().get(slot).items()).hasSize(2);
            assertThat(full.testReferences().get(1-slot).items()).isEmpty();
            String wire = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(
                    ReviewPacketWire.toWire(full,registry));
            int limit = wire.getBytes(java.nio.charset.StandardCharsets.UTF_8).length - 1;
            assertThat(limit).isBetween(1000,9999);
            var tight = review("test-reviewer",targets,controls(50,4,limit),null);
            assertThat(tight.deterministic()).isEqualTo(full.deterministic());
            assertThat(tight.testReferences().get(slot).items()).hasSize(2);
            String result = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(
                    ReviewPacketWire.toWire(tight,registry));
            var json = mapper.readTree(result);
            var refs = json.at("/deterministic/targets/"+slot+"/coverage/testReferences");
            assertThat(refs.path("items").size()).isEqualTo(1);
            assertThat(refs.path("partial").asBoolean()).isTrue();
            var first = full.testReferences().get(slot).items().getFirst();
            assertThat(refs.at("/items/0/linkId").asText()).isEqualTo(first.linkId());
            assertThat(refs.at("/items/0/lineStart").asInt()).isEqualTo(first.lineStart());
            assertThat(json.at("/deterministic/targets/"+(1-slot)+"/coverage/testReferences/partial")
                    .asBoolean()).isTrue();
            assertThat(json.at("/meta/bounds/serializedByteSize").asInt())
                    .isEqualTo(result.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                    .isLessThanOrEqualTo(limit);
        }
    }

    @Test
    void mergedProductionDeclarationsCannotSupportClassAttribution() throws IOException {
        write("other/a/Subject.java","package a;\npublic class Subject { public static void run() {} }\n");
        write("retrieval-profile.yml","sourceRoots:\n  java.source: [ main, other ]\n  java.test: [ checks ]\n");
        service.indexProject(root);
        var graph = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
        var subject = graph.artifact(ID).orElseThrow();
        assertThat(subject.fields().get("duplicateOccurrenceCount").toString()).isEqualTo("2");
        assertThat(subject.evidence()).hasSize(2);
        assertThat(graph.linksTo(ID)).anyMatch(l -> l.type().equals("references_type"));
        enable();
        assertThat(service.getTestCoverage(ID).testReferences()).isNull();
        assertThat(service.recommendTests(List.of(ID),true,5).testReferences()).isNull();
        assertThat(review(COVERAGE).testReferences()).isEmpty();
        assertThat(service.getTestCoverage(SECOND).testReferences().items()).hasSize(1);
    }

    @Test
    void reviewRespectsConfidenceBeforeChoosingClassWitnesses() throws IOException {
        write("checks/b/Loose.java","package b;\nimport org.junit.jupiter.api.Test;\nimport a.*;\n"
                + "class Loose {\n Subject field;\n @Test void check() {}\n}\n");
        service.indexProject(root);
        enable();
        var all = service.getTestCoverage(ID).testReferences().items();
        assertThat(all).extracting(TestReferences.Item::testClass).containsExactly("b.Call","b.Field","b.Loose");
        assertThat(all.getLast().confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(all.subList(0,2)).allMatch(r -> r.confidence() == Confidence.EXACT);
        for (Confidence threshold : Confidence.values()) {
            var controls = new ReviewControls(List.of("coverage"),1,threshold,50,262144,25);
            var refs = review(controls).testReferences().get(0);
            assertThat(refs.partial()).isFalse();
            assertThat(refs.items()).as(threshold.name()).isEqualTo(
                    threshold.weight() == 1 ? all.subList(0,2) : all);
        }
    }

    @Test
    void partialClassDiscoveryCannotLeakToMethodOrTestTargets() throws IOException {
        for (int i = 0; i < 51; ++i) {
            String name = "Ref" + i;
            write("checks/b/" + name + ".java", "package b;\nimport org.junit.jupiter.api.Test;\n"
                    + "import a.Subject;\nclass " + name + " {\n Subject field;\n @Test void check() {}\n}\n");
        }
        service.indexProject(root);
        var targets = List.of(TARGET, new ReviewTarget(METHOD,TargetKind.ARTIFACT_ID),
                new ReviewTarget("java.class:b.Call",TargetKind.ARTIFACT_ID));
        var original = review("test-reviewer",targets,COVERAGE,null);
        assertThat(original.deterministic().targets()).hasSize(3)
                .allMatch(t -> t.coverage() != null && "ok".equals(t.coverage().status()));
        enable();
        assertThat(service.getTestCoverage(ID).testReferences().partial()).isTrue();
        var actual = review("test-reviewer",targets,COVERAGE,null);
        assertThat(actual.deterministic()).isEqualTo(original.deterministic());
        assertThat(actual.testReferences()).hasSize(1);
        actual.testReferences().forEach((slot, refs) -> {
            assertThat(actual.deterministic().targets().get(slot).artifactId()).isEqualTo(ID);
            assertThat(refs.partial()).isTrue();
            assertThat(refs.items()).isNotEmpty().allMatch(r -> r.subjectId().equals(ID));
        });
    }

    @Test
    void unresolvedAndRepeatedInputsDoNotStealAnothersEvidence() {
        List<ReviewTarget> targets = List.of(new ReviewTarget(MISSING,TargetKind.ARTIFACT_ID),
                TARGET,new ReviewTarget(SECOND,TargetKind.ARTIFACT_ID),TARGET);
        var expected = review("code-reviewer",targets,COVERAGE,null);
        enable();
        var actual = review("code-reviewer",targets,COVERAGE,null);
        assertThat(actual.meta().unresolvedTargets()).isEqualTo(expected.meta().unresolvedTargets());
        assertThat(actual.deterministic()).isEqualTo(expected.deterministic());
        assertThat(actual.testReferences()).hasSize(2);
        actual.testReferences().forEach((i,refs) -> {
            String subject = actual.deterministic().targets().get(i).artifactId();
            assertThat(refs).isEqualTo(service.getTestCoverage(subject).testReferences());
            assertThat(refs.items()).allMatch(r -> r.subjectId().equals(subject));
        });
    }

    @Test
    void degradedGenerationAndActiveCheckingKeepEveryPrimaryDecision() throws Exception {
        var receipt = IndexingCoordinator.workspacePath(root).resolve("index-publication.json");
        byte[] original = Files.readAllBytes(receipt);
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var state = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(original);
        assertThat(state.path("phase").asText()).isEqualTo("COMPLETE");
        assertThat(state.path("degradedExtraction").asBoolean()).isFalse();
        enable();
        assertThat(service.getTestCoverage(ID).testReferences()).isNotNull();
        for (String kind : List.of("degraded","checking")) {
            var changed = state.deepCopy();
            if ("checking".equals(kind)) {
                changed.put("phase","CHECKING");
            } else {
                changed.put("degradedExtraction",true);
            }
            Files.write(receipt,json.writeValueAsBytes(changed));
            try {
                var status = GenerationPublication.inspect(root);
                assertThat(status.incomplete()).as(kind).isFalse();
                assertThat(status.allowsBootstrap()).as(kind).isFalse();
                System.clearProperty(FLAG);
                var expected = service.getTestCoverage(ID);
                var rec = service.recommendTests(List.of(ID),true,10);
                var packet = review(COVERAGE);
                enable();
                var coverage = service.getTestCoverage(ID);
                assertThat(coverage.testReferences()).as(kind).isNull();
                assertThat(coverage).isEqualTo(expected);
                assertThat(coverage.entries()).isNotEmpty();
                assertThat(coverage.notes().callEvidenceCount()).isOne();
                var actual = service.recommendTests(List.of(ID),true,10);
                assertThat(actual.testReferences()).isNull();
                assertThat(actual).isEqualTo(rec);
                assertThat(review(COVERAGE)).isEqualTo(packet);
                assertThat(review(COVERAGE).testReferences()).isEmpty();
            } finally {
                Files.write(receipt,original);
            }
            assertThat(service.getTestCoverage(ID).testReferences()).isNotNull();
        }
    }

    @Test
    void eachClassGetsOnlyItsOwnEvidenceWhenOtherTargetsUseTheBudget() {
        var second = new ReviewTarget(SECOND,TargetKind.ARTIFACT_ID);
        var targets = List.of(TARGET,second);
        var budget = controls(3,25,262144);
        var before = review("test-reviewer",targets,budget,null);
        enable();
        var packet = review("test-reviewer",targets,budget,null);
        assertThat(packet.deterministic()).isEqualTo(before.deterministic());
        assertThat(packet.testReferences().values()).hasSize(2);
        assertThat(packet.testReferences().values().stream().mapToInt(r -> r.items().size()).sum()).isOne();
        packet.testReferences().forEach((index,refs) -> {
            var t = packet.deterministic().targets().get(index);
            if (t.artifactId().equals(SECOND)) {
                assertThat(refs.partial()).isFalse();
                assertThat(refs.items()).singleElement().satisfies(item -> {
                    assertThat(item.subjectId()).isEqualTo(SECOND);
                    assertThat(item.testClass()).isEqualTo("b.Field");
                });
                assertThat(t.coverage().coverageGap()).isTrue();
            } else {
                assertThat(t.artifactId()).isEqualTo(ID);
                assertThat(refs.partial()).isTrue();
                assertThat(refs.items()).isEmpty();
                assertThat(t.coverage().callEvidenceCount()).isOne();
                assertThat(t.coverage().namingOnlyCount()).isOne();
                assertThat(t.coverage().coverageGap()).isFalse();
            }
        });
        var reversed = review("test-reviewer",targets.reversed(),budget,null);
        var result = reversed.testReferences().values().stream().flatMap(r -> r.items().stream()).toList();
        assertThat(result).extracting(TestReferences.Item::subjectId).containsExactly(SECOND);
    }

    @Test
    void defaultRolesDoNotIntroduceSectionsTheOriginalPacketOmitted() {
        for (String role : List.of("code-reviewer","test-reviewer","architecture-reviewer")) {
            System.clearProperty(FLAG);
            var before = review(role,List.of(TARGET),null,null);
            var t = before.deterministic().targets().getFirst();
            enable();
            var after = review(role,List.of(TARGET),null,null);
            assertThat(after.deterministic()).as(role).isEqualTo(before.deterministic());
            assertThat(after.meta().responseConfidence()).isEqualTo(before.meta().responseConfidence());
            assertThat(after.meta().diagnostics()).isEqualTo(before.meta().diagnostics());
            assertThat(after.meta().generation()).isEqualTo(before.meta().generation());
            assertThat(after.meta().resolvedTargets()).isEqualTo(before.meta().resolvedTargets());
            assertThat(after.advisory()).isNull();
            assertThat(after.fragments()).isNull();
            assertThat(after.fragmentManifest()).isNull();
            if (t.coverage() == null) {
                assertThat(after.testReferences()).isEmpty();
                assertThat(after).isEqualTo(before);
            } else {
                assertThat(after.testReferences().get(0)).isEqualTo(service.getTestCoverage(ID).testReferences());
                assertThat(after.meta().bounds().serializedByteSize())
                        .isEqualTo(ReviewPacketWire.serializedWireSize(after));
            }
        }
    }

    @Test
    void verifiedReadIsRequiredAndMismatchedSnapshotIsRejected() {
        var store = new GraphSnapshotStore();
        var manifests = new IndexingManifestStore();
        var graph = store.load(IndexingCoordinator.graphSnapshotPath(root));
        enable();
        assertThat(TestReferenceEvidence.forRequest(root,manifests,graph,List.of(ID))).isNull();
        assertThat(new TestCoverageService().coverage(root,ID,store,manifests).testReferences()).isNull();
        GenerationPublication.readVerified(root,() -> {
            assertThat(TestReferenceEvidence.forRequest(root,manifests,graph,List.of(ID))).isNotNull();
            assertThat(TestReferenceEvidence.forRequest(root,null,graph,List.of(ID))).isNull();
            assertThat(TestReferenceEvidence.forRequest(root,manifests,null,List.of(ID))).isNull();
            assertThat(TestReferenceEvidence.forRequest(root,manifests,graph,List.of())).isNull();
            var stale = store.build("other","other",List.of(),List.of());
            assertThat(TestReferenceEvidence.forRequest(root,manifests,stale,List.of(ID))).isNull();
            return true;
        });
    }
}
