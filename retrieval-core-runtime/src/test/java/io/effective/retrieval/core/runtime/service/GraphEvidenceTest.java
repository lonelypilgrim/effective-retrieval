package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.*;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GraphEvidenceTest {
    @TempDir Path temp;
    Path root,file;
    String generation;
    AgentProject project;
    AgentReferences refs;
    @BeforeEach void start() throws Exception {
        root=temp.toRealPath();
        file=Files.writeString(root.resolve("A.java"),"class A {}");
        Files.writeString(root.resolve("pom.xml"),"<project/>");
        index();
    }
    private void index() throws Exception {
        var runtime=RetrievalRuntimeFactory.withPlugins(List.of()).create(root);
        try { runtime.indexProject(root); } finally { runtime.release(); }
        generation=GenerationPublication.inspect(root).generation();
        project=new AgentProject(root,p->new RetrievalStatus(generation,generation,"FRESH",
                List.of(),"SUCCEEDED",p.toString(),null,null,null,null,null,null,null),
                Map.of(),List.of("find_callers"),name->name.endsWith(".java"),name->name.endsWith(".xml"));
        refs=new AgentReferences(new AgentLookup(project,null,null),null,true,true,System::nanoTime);
        assertThat(generation).isNotBlank();
        assertThat(project.publication()).isEqualTo(generation);
    }
    private Map<String,Object> answer(AgentReferences.Producer action) {
        return refs.graph(Map.of("verification","sites"),8192,action);
    }
    private void unavailable(Map<String,Object> result) {
        assertThat(result).containsOnlyKeys("status","error","next");
        assertThat(result).containsEntry("status","error").containsEntry("error","evidence_unavailable");
        assertThat(result.toString()).doesNotContain("A.java","secret","class A","sourceRef");
        assertThat(refs.size()).isZero();
    }

    @Test void loadOnlyConsumedFilesOnceAndWithholdNewGrants() throws Exception {
        Files.writeString(root.resolve("Other.java"),"not recorded");
        var page=answer((tree,pending)->{
            assertThat(tree.generation()).isEqualTo(generation);
            assertThat(tree.sources()).isEmpty();
            var text=tree.required("A.java");
            assertThat(text).isEqualTo("class A {}");
            assertThat(tree.required("A.java")).isSameAs(text);
            var row=new HashMap<String,Object>();
            pending.attach(row,new AgentReferences.Anchor("A.java",1,"declaration","id",1));
            assertThat(pending.mark()).isZero();
            assertThat(row).isEmpty();
            Files.writeString(root.resolve("Other.java"),"class Other {}");
            return Map.of("status","verified","verifiedCount",1,"generation",tree.generation());
        });
        assertThat(page).containsEntry("verification","sites").containsEntry("checkedCount",1);
        assertThat(page).containsEntry("status","checked_sites");
        assertThat(page).containsEntry("currentComplete","unknown").containsEntry("indexedComplete",false);
        assertThat(page).doesNotContainKeys("sourceRef","verifiedCount");
        assertThat(refs.size()).isZero();
        unavailable(answer((tree,pending)->Map.of("text",tree.required("Other.java"))));
    }

    @Test void neverReleaseAValidatedPrefixIfAnotherFileChanged() throws Exception {
        var second=Files.writeString(root.resolve("B.java"),"class B {}");
        index();
        var result=answer((tree,pending)->{
            var a=tree.required("A.java");
            var b=tree.required("B.java");
            assertThat(a).isEqualTo("class A {}");
            assertThat(b).isEqualTo("class B {}");
            Files.writeString(second,"class C {}");
            assertThat(tree.required("B.java")).isSameAs(b);
            return Map.of("status","verified","data",List.of(a,b));
        });
        unavailable(result);
        assertThat(result.toString()).doesNotContain("class B","class C");
        unavailable(answer((tree,pending)->Map.of("data",tree.required("B.java"))));
    }

    @Test void replacedFileWithMatchingBytesStillInvalidatesTheResponse() {
        unavailable(answer((tree,pending)->{
            var before=tree.required("A.java");
            Files.move(file,root.resolve("old"));
            Files.writeString(file,before);
            assertThat(Files.isSameFile(file,root.resolve("old"))).isFalse();
            return Map.of("text",before);
        }));
        assertThat(answer((tree,pending)->Map.of("text",tree.required("A.java"))))
                .containsEntry("text","class A {}");
    }

    @Test void changedPublicationSuppressesRenderedBytesEvenWithSameGeneration() {
        unavailable(answer((tree,pending)->{
            var source=tree.required("A.java");
            var graph=root.resolve(".effective-retrieval/graph-snapshot.json");
            Files.writeString(graph," ",StandardOpenOption.APPEND);
            return Map.of("text",source);
        }));
    }

    @Test void indexedObservationCannotAccidentallyConsumeWorkingText() throws Exception {
        assertThatThrownBy(()->GraphEvidence.checked(project,"indexed",tree->tree.required("A.java")))
                .isInstanceOf(IllegalArgumentException.class);
        String a=GraphEvidence.checked(project,"indexed",ReferenceTree::pin);
        String b=GraphEvidence.checked(project,"sites",ReferenceTree::pin);
        assertThat(a).isNotEqualTo(b);
        assertThat(a).startsWith("sha256:");
        Files.delete(file);
        String stable=GraphEvidence.checked(project,"indexed",ReferenceTree::pin);
        assertThat(stable).isEqualTo(a);
        unavailable(answer((tree,pending)->Map.of("text",tree.required("A.java"))));
    }

    @ParameterizedTest @ValueSource(strings={"../bad.java","/absolute.java","A.java:alternate","./A.java","A.java/","A.txt"})
    void refuseBadPaths(String path) throws Exception {
        unavailable(answer((tree,pending)->Map.of("text",tree.required(path))));
    }

    @Test void invalidInputNeverReturnsAnUnsafePrefix() throws Exception {
        for (byte[] bytes:List.of(new byte[0],new byte[]{(byte)0xff},"secret\0".getBytes(),new byte[(2<<20)+1])) {
            Files.write(file,bytes);
            index();
            unavailable(answer((tree,pending)->Map.of("text",tree.required("A.java"))));
        }
    }

    @Test void enforceTotalBytesOncePerDistinctSource() throws Exception {
        var data="x".repeat(2<<20).getBytes();
        var hash=FileFactCache.contentHash(data);
        var inputs=new LinkedHashMap<String,String>();
        for(int i=0;i<17;i++) {
            String name=i+".java";
            Files.write(root.resolve(name),data);
            inputs.put(name,hash);
        }
        index();
        var ok=answer((tree,pending)->{
            for (int i=0;i<16;i++) {
                String text=tree.required(i+".java");
                assertThat(text.length()).isEqualTo(2<<20);
                assertThat(tree.required(i+".java")).isSameAs(text);
            }
            return Map.of("count",16);
        });
        assertThat(ok).containsEntry("count",16);
        unavailable(answer((tree,pending)->{
            for(String path:inputs.keySet()) tree.required(path);
            return Map.of("count",17);
        }));
    }

    @Test void moreThanFiftyThousandPublishedFactsCanServeOneSource() throws Exception {
        var cache=root.resolve("large.gz");
        var hash=FileFactCache.contentHash(Files.readAllBytes(file));
        try(var out=new java.util.zip.GZIPOutputStream(Files.newOutputStream(cache));
            var json=new com.fasterxml.jackson.core.JsonFactory().createGenerator(out)) {
            json.writeStartObject();
            json.writeObjectFieldStart("header");
            json.writeStringField("ownerGenerationId",generation);
            json.writeStringField("cacheSchemaVersion",FileFactCache.CACHE_SCHEMA_VERSION);
            json.writeEndObject();
            json.writeObjectFieldStart("entries");
            for(int i=0;i<=50_000;i++) {
                json.writeObjectFieldStart(i==50_000 ? "A.java" : "Ignored"+i+".java");
                json.writeStringField("contentHash",hash);
                json.writeEndObject();
            }
            json.writeEndObject();
            json.writeEndObject();
        }
        var evidence=new GraphEvidence(project);
        evidence.inventory(cache,generation);
        assertThat(evidence.read("A.java")).isEqualTo("class A {}");
        assertThatThrownBy(()->evidence.read("Ignored1.java")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new GraphEvidence(project).inventory(cache,"wrong")).isInstanceOf(Exception.class);
    }

    @Test void explicitServiceFieldsCountTowardsFixedLimit() {
        for(String mode:List.of("strict","sites")) {
            var args=Map.<String,Object>of("verification",mode);
            for(boolean two:List.of(false,true)) {
                var page=new ServicePage("/a","GET",false,generation);
                if(two) page.candidates.add(Map.of("keep","yes"));
                page.candidates.add(Map.of("last",""));
                int room=32768-AgentLookup.size(page.finish("candidates"));
                page.candidates.set(page.candidates.size()-1,Map.of("last","X".repeat(room)));
                assertThat(AgentLookup.size(page.finish("candidates"))).isEqualTo(32768);
                var result=page.finish("candidates",args);
                assertThat(AgentLookup.size(result)).isLessThanOrEqualTo(32768);
                if(two) {
                    assertThat(result).containsEntry("limits",Set.of("bytes")).containsEntry("verification",mode);
                    assertThat(page.candidates).containsExactly(Map.of("keep","yes"));
                } else {
                    assertThat(result).containsEntry("error","response_limit");
                    assertThat(result).doesNotContainKey("candidates");
                }
            }
        }
    }
    @Test void indexedSelectorRequiresOwnerNameAndParameterSlots() {
        for (String parameters:List.of("","int","int,String[]","T...","Map<String, ? extends T>")) {
            for(String owner:List.of("A","a.b.C","a.A$Nested","δοκιμή.Κ")) {
                String id="java.method:"+owner+"#pay("+parameters+")";
                var request=Map.<String,Object>of("name","pay","id",id,"verification","indexed");
                assertThat(GraphEvidence.valid(request,true)).as(id).isTrue();
                assertThat(GraphEvidence.valid(request,false)).isFalse();
            }
        }
        for(String p:List.of("  ","int,  "," ,int","int,,long","int, ,long","int, ,long")) {
            var request=Map.<String,Object>of("name","pay","id","java.method:A#pay("+p+")","verification","indexed");
            assertThat(GraphEvidence.valid(request,true)).as(p).isFalse();
        }
    }
    @Test void errorAndCompletenessMetadataAreIndependent() {
        var options=Map.<String,Object>of("verification","sites");
        var error=AgentLookup.overflow();
        assertThat(GraphEvidence.describe(options,error)).isSameAs(error);
        var data=new HashMap<String,Object>();
        data.put("target",Map.of("id","target"));
        data.put("truncated",false);
        data.put("unresolvedCount",0);
        data.put("sites",List.of());
        assertThat(GraphEvidence.describe(Map.of(),data)).isSameAs(data);
        assertThat(GraphEvidence.describe(options,data)).containsEntry("indexedComplete",true);
        for(var key:List.of("excludedSourceTexts","unresolvedCount","truncated")) {
            var incomplete=new HashMap<>(data);
            incomplete.put(key,key.equals("truncated")?true:1);
            assertThat(GraphEvidence.describe(options,incomplete)).containsEntry("indexedComplete",false);
        }
        var cursor=Map.<String,Object>of("verification","strict","cursor","seen");
        assertThat(GraphEvidence.describe(cursor,data)).containsEntry("indexedComplete",false);
        assertThat(GraphEvidence.describe(cursor,data)).containsEntry("currentComplete","unknown");
        assertThat(GraphEvidence.describe(cursor,data)).containsEntry("resolution","indexed");
    }

    @org.junit.jupiter.api.condition.EnabledOnOs(value=org.junit.jupiter.api.condition.OS.LINUX,architectures={"amd64","x86_64"})
    @Test void swallowedLoaderFailureStillRejectsPendingReferences() throws Exception {
        var result=refs.verified(4096,(tree,pending)->{
            var page=new HashMap<String,Object>();
            assertThat(tree.sources()).isEmpty();
            assertThat(tree.excluded()).isZero();
            assertThat(tree.required("A.java")).isEqualTo("class A {}");
            pending.attach(page,new AgentReferences.Anchor("A.java",1,"declaration","id",1));
            assertThat(page).containsKey("sourceRef");
            assertThatThrownBy(()->tree.required("absent.java")).isInstanceOf(IllegalArgumentException.class);
            page.put("status","verified");
            return page;
        });
        unavailable(result);
        assertThat(refs.size()).isZero();
    }
    @org.junit.jupiter.api.condition.EnabledOnOs(value=org.junit.jupiter.api.condition.OS.LINUX,architectures={"amd64","x86_64"})
    @Test void fullObservationDoesNotRetainUnselectedTextOrExpireEarly() throws Exception {
        var leak=new java.util.concurrent.atomic.AtomicReference<ReferenceTree>();
        var page=refs.verified(4096,(tree,pending)->{
            leak.set(tree);
            assertThat(tree.sources()).isEmpty();
            assertThat(tree.excluded()).isZero();
            var text=tree.required("A.java");
            assertThat(text).isEqualTo("class A {}");
            assertThat(tree.required("A.java")).isSameAs(text);
            return Map.of("status","ok");
        });
        assertThat(page).containsEntry("status","ok");
        assertThatThrownBy(()->leak.get().required("A.java")).isInstanceOf(IllegalArgumentException.class);
        assertThat(leak.get().sources()).isEmpty();
        unavailable(refs.verified(4096,(tree,pending)->{
            leak.set(tree);
            assertThat(tree.required("A.java")).isEqualTo("class A {}");
            throw new java.io.IOException("stopped");
        }));
        assertThatThrownBy(()->leak.get().required("A.java")).isInstanceOf(IllegalArgumentException.class);
    }
    @org.junit.jupiter.api.condition.EnabledOnOs(value=org.junit.jupiter.api.condition.OS.LINUX,architectures={"amd64","x86_64"})
    @Test void fullScanDetectsGrowthBeforeReopenAndAfterMaterialization() throws Exception {
        for(boolean first:List.of(true,false)) {
            Files.writeString(file,"class A {}");
            var entered=new java.util.concurrent.atomic.AtomicBoolean();
            var answer=refs.verified(4096,(tree,pending)->{
                entered.set(true);
                if(first) assertThat(tree.required("A.java")).isEqualTo("class A {}");
                Files.writeString(file,"x".repeat((2<<20)+1),StandardOpenOption.APPEND);
                return Map.of("text",tree.required("A.java"));
            });
            assertThat(entered.get()).isTrue();
            unavailable(answer);
        }
    }

    @org.junit.jupiter.api.condition.EnabledOnOs(value=org.junit.jupiter.api.condition.OS.LINUX,architectures={"amd64","x86_64"})
    @Test void firstAndSecondInventoryDetectNewOrDisappearingFiles() throws Exception {
        var ok=refs.verified(4096,(tree,pending)->Map.of("source",tree.required("A.java")));
        assertThat(ok).containsEntry("source","class A {}");
        var extra=root.resolve("Extra.java");
        for(boolean add:List.of(true,false)) {
            var observed=new java.util.concurrent.atomic.AtomicBoolean();
            var answer=refs.verified(4096,(tree,pending)->{
                observed.set(true);
                assertThat(tree.sources()).isEmpty();
                String text=tree.required("A.java");
                if(add) Files.writeString(extra,"class Extra {}");
                else Files.delete(file);
                return Map.of("text",text);
            });
            assertThat(observed.get()).isTrue();
            unavailable(answer);
            if(add) Files.delete(extra);
        }
        var refused=refs.verified(4096,(tree,pending)->{
            fail("missing source reached producer");
            return Map.of();
        });
        unavailable(refused);
    }
    @org.junit.jupiter.api.condition.EnabledOnOs(value=org.junit.jupiter.api.condition.OS.LINUX,architectures={"amd64","x86_64"})
    @Test void fullVerificationAdmitsLargeInventoryWhileRetainingOnlyOneSelection() throws Exception {
        var marker="x".repeat(1<<20);
        for(int i=0;i<33;i++) Files.writeString(root.resolve("Extra"+i+".java"),"//"+marker);
        index();
        var retained=new java.util.concurrent.atomic.AtomicReference<SelectedSources>();
        var response=refs.verified(4096,(tree,pending)->{
            var selection=(SelectedSources)tree.loader();
            retained.set(selection);
            assertThat(tree.excluded()).isZero();
            assertThat(selection.used()).isZero();
            assertThat(tree.unsupportedWindows()).hasSize(33);
            String answer=tree.required("A.java");
            assertThat(selection.used()).isEqualTo("class A {}".length());
            assertThat(tree.sources()).isEmpty();
            return Map.of("source",answer);
        });
        assertThat(response).containsEntry("source","class A {}");
        assertThat(retained.get().used()).isZero();
        var p=root.resolve("Extra1.java");
        var time=Files.getLastModifiedTime(p);
        Files.writeString(p,"//y"+marker.substring(1));
        Files.setLastModifiedTime(p,time);
        unavailable(refs.verified(4096,(tree,pending)->Map.of("status","no_sites")));
    }

    @Test @org.junit.jupiter.api.condition.EnabledOnOs(value=org.junit.jupiter.api.condition.OS.LINUX,architectures={"amd64","x86_64"})
    void selectedReadsRemainIndependentFromFullInventoryReuse() throws Exception {
        for(int i=0;i<3;i++) {
            var observed=ReferenceTree.checked(project,null,tree->{
                var selection=(SelectedSources)tree.loader();
                assertThat(selection.used()).isZero();
                assertThat(tree.required("A.java")).isEqualTo("class A {}");
                assertThat(tree.required("A.java")).isEqualTo("class A {}");
                assertThat(selection.used()).isEqualTo(10);
                return tree.pin();
            });
            assertThat(observed).startsWith("sha256:");
            assertThat(project.history.size()).isOne();
            assertThat(project.history.decodes()).isEqualTo(i==0?1:0);
        }
        var original=project;
        for(int i=0;i<8;i++) Files.writeString(file,"class A { int x="+i+"; }");
        index();
        assertThat(project.history.size()).isZero();
        String text=ReferenceTree.checked(original,null,t->t.required("A.java"));
        assertThat(text).isEqualTo("class A { int x=7; }");
        assertThat(original.history.dirty()).isOne();
        assertThat(original.history.decodes()).isOne();
        assertThat(project.history.size()).isZero();
        assertThatThrownBy(()->ReferenceTree.checked(original,null,t->{
            Files.writeString(file,"class A { int x=8; }");
            return "suppress";
        })).isInstanceOf(Exception.class);
        assertThat(original.history.size()).isZero();
        assertThatThrownBy(()->ReferenceTree.checked(original,null,t->"suppressed"))
                .isInstanceOf(Exception.class);
        assertThat(original.history.size()).isZero();
    }

    @Test @org.junit.jupiter.api.condition.EnabledOnOs(value=org.junit.jupiter.api.condition.OS.LINUX,architectures={"amd64","x86_64"})
    void staleHashForIdenticalStampRefusesEntirePairBeforeProducerThenRetriesCold() throws Exception {
        try(var guard=new LinuxSourceGuard();
            var dir=guard.root(root);
            var item=guard.child(dir,"A.java",false);
            var batch=project.history.begin()) {
            var bytes="class B {}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            var fake=batch.read("A.java",item.stamp(),new java.io.ByteArrayInputStream(bytes),new StreamedSource());
            assertThat(fake.hash()).isNotEqualTo(FileFactCache.contentHash(Files.readAllBytes(file)));
            batch.nextPass();
            batch.commit();
        }
        assertThat(project.history.size()).isOne();
        unavailable(refs.verified(4096,(tree,pending)->{
            fail("digest mismatch reached producer");
            return Map.of();
        }));
        assertThat(project.history.size()).isZero();
        var success=refs.verified(4096,(tree,pending)->Map.of("text",tree.required("A.java")));
        assertThat(success).containsOnlyKeys("text").containsEntry("text","class A {}");
        assertThat(project.history.decodes()).isOne();
        assertThat(project.history.dirty()).isOne();
    }
    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(value=org.junit.jupiter.api.condition.OS.LINUX,
            architectures={"amd64","x86_64"})
    void impactOverflowNeverCommitsAPendingDeclaration() throws Exception {
        try(var files=Files.walk(root)) {
            for(Path path:files.toList()) Files.setPosixFilePermissions(path,
                    java.nio.file.attribute.PosixFilePermissions.fromString(
                            Files.isDirectory(path)?"rwx------":"rw-------"));
        }
        var captured=new ArrayList<String>();
        for(boolean oversized:List.of(true,false)) {
            var response=refs.graph(Map.of("verification","strict"),6144,(tree,pending)->{
                var target=new HashMap<String,Object>(Map.of("id","java.class:A","path","A.java","line",1));
                pending.attach(target,new AgentReferences.Anchor("A.java",1,"declaration","java.class:A",1));
                assertThat(pending.mark()).isOne();
                captured.add((String)target.get("sourceRef"));
                var impact=new ServiceImpact();
                if (oversized) impact.rows.add(Map.of("body","x".repeat(6144)));
                return impact.finish(Map.of("verification","strict"),tree.generation(),target);
            });
            if (oversized) {
                assertThat(response).containsEntry("error","response_limit").doesNotContainKeys("target","generation");
                assertThat(refs.size()).isZero();
                assertThat(refs.cite(Map.of("ref",captured.getFirst(),"role","declaration")))
                        .containsEntry("error","stale_reference");
            } else {
                assertThat(response).containsEntry("status","no_candidates");
                assertThat(refs.size()).isOne();
                assertThat(captured).hasSize(2).doesNotHaveDuplicates();
                assertThat(refs.cite(Map.of("ref",captured.getLast(),"role","declaration")))
                        .containsEntry("status","citation").containsEntry("snippet","class A {}");
            }
        }
    }
}
