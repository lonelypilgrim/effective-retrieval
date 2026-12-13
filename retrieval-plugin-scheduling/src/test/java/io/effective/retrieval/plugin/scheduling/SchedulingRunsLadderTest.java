package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T046 (US3, TQ-005 item 9, SC-004) — the {@code scheduling.runs} resolution ladder honesty tiers, driven
 * with synthetic artifact lists for precise tier control:
 *
 * <ul>
 *   <li>method-absent-but-class-indexed → INFERRED {@code scheduling.runs → java.class:<FQCN>} (no false
 *       EXACT, no diagnostic);</li>
 *   <li>class-absent → NO link + exactly ONE {@code scheduling.target_unresolved} (INFO) with
 *       {@code entrypointId}/{@code targetType}/{@code targetMethod} details;</li>
 *   <li>an un-indexed Quartz job falls back identically.</li>
 * </ul>
 *
 * Asserts ZERO false EXACT links across every tier.
 */
class SchedulingRunsLadderTest {

    private static Artifact scheduledMethod(String fqcn, String method) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("targetType", fqcn);
        fields.put("targetMethod", method);
        fields.put(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);
        String id = "scheduling.scheduled_method:" + fqcn + "#" + method + "()";
        return artifact(id, "scheduling.scheduled_method", fqcn + "#" + method + "()", fields);
    }

    private static Artifact quartzJob(String fqcn) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("jobClass", fqcn);
        fields.put("executeMethod", "execute");
        fields.put("scheduleKind", "unknown");
        fields.put(ArchitecturalRole.FIELD, ArchitecturalRole.ENTRY);
        return artifact("scheduling.quartz_job:" + fqcn, "scheduling.quartz_job", fqcn, fields);
    }

    private static Artifact javaClass(String fqcn) {
        return artifact("java.class:" + fqcn, "java.class", fqcn, Map.of());
    }

    private static Artifact javaMethod(String fqcn, String signature) {
        return artifact("java.method:" + fqcn + "#" + signature, "java.method", fqcn + "#" + signature, Map.of());
    }

    private static Artifact artifact(String id, String kind, String qualifiedName, Map<String, Object> fields) {
        Evidence evidence = new Evidence("scheduling", "src/main/java/Synthetic.java", 1, 1, "",
                "synthetic", Confidence.EXACT);
        return new Artifact(id, kind, "root", qualifiedName, qualifiedName, id, id, "src/main/java/Synthetic.java",
                fields, "scheduling", "graph-1", List.of(evidence));
    }

    @Test
    void methodAbsentButClassIndexedFallsBackToInferredJavaClass() {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(scheduledMethod("com.acme.Present", "run"));
        artifacts.add(javaClass("com.acme.Present")); // class indexed, but NO java.method for run(...)

        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = new SchedulingLinkExtractor().extract(artifacts, diagnostics::add);

        assertThat(links).hasSize(1);
        Link link = links.get(0);
        assertThat(link.targetId()).isEqualTo("java.class:com.acme.Present");
        assertThat(link.confidence().name()).isEqualTo("INFERRED");
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void classAbsentEmitsNoLinkAndOneTargetUnresolved() {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(scheduledMethod("com.acme.Missing", "run")); // neither method nor class indexed

        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = new SchedulingLinkExtractor().extract(artifacts, diagnostics::add);

        assertThat(links).isEmpty();
        List<Diagnostic> unresolved = diagnostics.stream()
                .filter(d -> d.code().equals("scheduling.target_unresolved"))
                .toList();
        assertThat(unresolved).hasSize(1);
        assertThat(unresolved.get(0).severity().name()).isEqualTo("INFO");
        assertThat(unresolved.get(0).details())
                .containsEntry("entrypointId", "scheduling.scheduled_method:com.acme.Missing#run()")
                .containsEntry("targetType", "com.acme.Missing")
                .containsEntry("targetMethod", "run");
    }

    @Test
    void unIndexedQuartzJobFallsBackIdentically() {
        // class indexed, execute method absent → INFERRED java.class
        List<Artifact> inferred = new ArrayList<>();
        inferred.add(quartzJob("com.acme.ExternalJob"));
        inferred.add(javaClass("com.acme.ExternalJob"));
        List<Diagnostic> d1 = new ArrayList<>();
        List<Link> links1 = new SchedulingLinkExtractor().extract(inferred, d1::add);
        assertThat(links1).hasSize(1);
        assertThat(links1.get(0).targetId()).isEqualTo("java.class:com.acme.ExternalJob");
        assertThat(links1.get(0).confidence().name()).isEqualTo("INFERRED");
        assertThat(d1).isEmpty();

        // neither class nor execute method indexed → no link + target_unresolved
        List<Artifact> unresolved = new ArrayList<>();
        unresolved.add(quartzJob("com.acme.Vanished"));
        List<Diagnostic> d2 = new ArrayList<>();
        List<Link> links2 = new SchedulingLinkExtractor().extract(unresolved, d2::add);
        assertThat(links2).isEmpty();
        assertThat(d2.stream().filter(d -> d.code().equals("scheduling.target_unresolved")).count())
                .isEqualTo(1);
    }

    @Test
    void zeroFalseExactLinksAcrossTiers() {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(scheduledMethod("com.acme.Present", "run"));
        artifacts.add(javaClass("com.acme.Present"));
        artifacts.add(scheduledMethod("com.acme.Missing", "run"));
        artifacts.add(quartzJob("com.acme.Vanished"));

        List<Link> links = new SchedulingLinkExtractor().extract(artifacts, d -> { });
        assertThat(links).noneSatisfy(l -> assertThat(l.confidence().name()).isEqualTo("EXACT"));
    }

    @Test
    void singleExactMethodResolvesExact() {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(scheduledMethod("com.acme.Present", "run"));
        artifacts.add(javaMethod("com.acme.Present", "run()"));

        List<Link> links = new SchedulingLinkExtractor().extract(artifacts, d -> { });
        assertThat(links).hasSize(1);
        assertThat(links.get(0).confidence().name()).isEqualTo("EXACT");
        assertThat(links.get(0).targetId()).isEqualTo("java.method:com.acme.Present#run()");
    }
}
