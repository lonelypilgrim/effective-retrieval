package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.ManifestStatusReader;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs(OS.LINUX)
class VerifiedEvidenceProfileTest {
    private static final ObjectMapper JSON=new ObjectMapper();

    @Test void fiveIndependentOwnersAndControls(@TempDir Path temp) throws Exception {
        var root=temp.toRealPath();
        Files.writeString(root.resolve("pom.xml"),"<project/>");
        var dir=Files.createDirectories(root.resolve("src/main/java/p"));
        Files.writeString(dir.resolve("Api.java"),"""
                package p;
                class Api {
                    static void run() {}
                }
                """);
        Files.writeString(dir.resolve("JobController.java"),"""
                package p;
                class JobController {
                    void invoke() {
                        Api.run();
                        Api.run();
                    }
                }
                """);
        var factory=RetrievalRuntimeFactory.localDefault();
        var runtime=factory.create(root);
        try {
            assertThat(runtime.indexProject(root).freshness()).isEqualTo("FRESH");
            var generation=GenerationPublication.inspect(root).generation();
            Map<String,Object> request=Map.of("name","run","id","java.method:p.Api#run()",
                    "generation",generation,"verification","sites","evidenceRole","controller");
            var trials=new ArrayList<Map<String,Map<String,Long>>>();
            int completed=0;
            try {
                for(int i=0;i<5;i++) {
                    var measurements=new LinkedHashMap<String,Map<String,Long>>();
                    trials.add(measurements);
                    var reader=new ManifestStatusReader();
                    var project=new AgentProject(root,p->reader.manifestDerived(p,null,null).orElseThrow(),
                            factory.pluginVersions(),List.of("find_callers"),path->path.endsWith(".java"),path->path.endsWith(".xml"));
                    assertThat(project.project(Map.of())).containsEntry("generation",generation);
                    var owner=new Owner(project,factory);
                    var cold=owner.read(request,measurements,"cold");
                    var repeat=owner.read(request,measurements,"repeat");
                    var control=new Owner(project,factory).read(request,measurements,"control");
                    assertThat(repeat).isEqualTo(cold).isEqualTo(control);
                    assertThat(cold).containsEntry("roleCount",2).containsEntry("unresolvedCount",0)
                            .containsEntry("status","checked_sites").containsEntry("generation",generation);
                    var rows=(List<?>)cold.get("sites");
                    assertThat(rows.stream().map(row->((Map<?,?>)row).get("line")).toList()).isEqualTo(List.of(4,5));
                    for(var row:rows) assertThat(((Map<?,?>)row).get("column")).isEqualTo(13);
                    for(String stage:List.of("cold","repeat","control")) {
                        var work=measurements.get(stage);
                        boolean warm=stage.equals("repeat");
                        assertThat(work).containsEntry("before",2L).containsEntry("after",2L)
                                .containsEntry("decodes",warm?0L:1L).containsEntry("inventoryHits",warm?1L:0L)
                                .containsEntry("declarations",warm?0L:1L).containsEntry("methodHits",warm?1L:0L)
                                .containsEntry("invocations",warm?0L:1L).containsEntry("edgeHits",warm?1L:0L);
                        for(String key:List.of("beforeNs","afterNs","elapsedNs"))
                            assertThat(work.get(key)).as(key).isPositive();
                        for(String key:List.of("inventoryHitNs","methodHitNs","edgeHitNs")) {
                            if (warm) assertThat(work.get(key)).as(key).isPositive();
                            else assertThat(work.get(key)).as(key).isZero();
                        }
                        for(String key:List.of("decodeNs","declarationNs","invocationNs")) {
                            if (warm) assertThat(work.get(key)).as(key).isZero();
                            else assertThat(work.get(key)).as(key).isPositive();
                        }
                    }
                    completed++;
                }
            } catch (Exception | AssertionError failure) {
                System.out.println("VERIFIED_EVIDENCE_FAILED "+JSON.writeValueAsString(Map.of(
                        "trials",trials,"successful",completed,"failed",trials.size()-completed)));
                throw failure;
            }
            var medians=new LinkedHashMap<String,Map<String,Long>>();
            for(String stage:trials.getFirst().keySet()) {
                var median=new TreeMap<String,Long>();
                for(String metric:trials.getFirst().get(stage).keySet()) {
                    var samples=trials.stream().map(t->t.get(stage).get(metric)).sorted().toList();
                    assertThat(samples).hasSize(5);
                    median.put(metric,samples.get(2));
                }
                medians.put(stage,median);
            }
            System.out.println("VERIFIED_EVIDENCE "+JSON.writeValueAsString(Map.of(
                    "trials",trials,"medians",medians,"successful",completed,"failed",trials.size()-completed)));
        } finally {
            runtime.release();
        }
    }

    private static final class Owner {
        final AgentReferences refs;
        final AgentCallers callers;
        Owner(AgentProject project,RetrievalRuntimeFactory factory) {
            refs=new AgentReferences(new AgentLookup(project,null,null),null,true,true,System::nanoTime);
            callers=new AgentCallers(project,factory,refs);
        }
        Map<String,Object> read(Map<String,Object> request,Map<String,Map<String,Long>> measurements,String stage) {
            long start=System.nanoTime();
            var page=callers.callers(request);
            long elapsed=System.nanoTime()-start;
            assertThat(page).as(stage).doesNotContainKeys("error","metrics","sourceRef","fileRef");
            assertThat(refs.size()).isZero();
            var work=refs.evidenceWork();
            var metrics=new TreeMap<String,Long>();
            JSON.valueToTree(work).properties().forEach(entry->{
                assertThat(entry.getValue().isIntegralNumber()).isTrue();
                metrics.put(entry.getKey(),entry.getValue().longValue());
            });
            metrics.put("elapsedNs",elapsed);
            measurements.put(stage,metrics);
            return page;
        }
    }
}
