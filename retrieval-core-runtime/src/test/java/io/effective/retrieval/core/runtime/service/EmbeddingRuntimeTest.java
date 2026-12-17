package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Failure;
import io.effective.retrieval.core.runtime.service.LocalEmbeddings.Vector;

class EmbeddingRuntimeTest {
    @TempDir Path temp;
    private final List<String> calls=new ArrayList<>();
    private final Vector vector=new Vector(2,new float[]{1,0});
    private String fault="";
    private void step(String name) {
        calls.add(name);
        if(name.equals(fault)) throw new Failure("unavailable");
    }
    private final EmbeddingRuntime.Session session=new EmbeddingRuntime.Session() {
        public void context() {step("context");}
        public int count(String value) {
            assertThat(value).isEqualTo("input");
            step("count");
            return 2;
        }
        public List<Vector> documents(List<String> docs,List<Integer> lengths) {
            assertThat(docs).containsExactly("input");
            assertThat(lengths).containsExactly(2);
            step("documents");
            return List.of(vector);
        }
        public List<Vector> encode(List<String> docs,List<String> queries) {
            assertThat(docs).containsExactly("input");
            assertThat(queries).containsExactly("question");
            step("encode");
            return List.of(vector,vector);
        }
    };
    private BehaviorEncoder encoder() {
        return new BehaviorEncoder(()->{
            step("start");
            return new BehaviorEncoder.Worker() {
                public void alive(){step("alive");}
                public EmbeddingRuntime.Session protocol(){return session;}
                public void close(){step("close");}
            };
        });
    }

    @Test void isolatedWorkerRunsOnlyForMeasuredOrEncodedInputs() {
        try(var unused=encoder()) {
            assertThat(calls).isEmpty();
        }
        assertThat(calls).isEmpty();
        try(var owned=encoder()) {
            assertThat(owned.count("input")).isEqualTo(2);
            assertThat(owned.encode(List.of("input"),List.of(2))).containsExactly(vector);
            assertThat(owned.infer(List.of("input"),List.of("question"))).containsExactly(vector,vector);
            assertThat(calls).doesNotContain("close");
        }
        assertThat(calls).containsExactly("start","context","count","alive","documents","alive","encode","alive","close");
    }

    @Test void failuresInSessionAndFinalWorkerCheckWithholdVectorsAndClose() {
        for(String event:List.of("start","context","encode","alive","close")) {
            calls.clear();
            fault=event;
            assertThatThrownBy(()->{
                try(var owned=encoder()) {
                    owned.infer(List.of("input"),List.of("question"));
                }
            }).isInstanceOf(Failure.class).hasMessage("unavailable").hasNoCause();
            assertThat(calls.getFirst()).isEqualTo("start");
            if(event.equals("start")) assertThat(calls).containsExactly("start");
            else assertThat(calls).endsWith("close").doesNotHaveDuplicates();
            if(event.equals("context")) assertThat(calls).doesNotContain("encode");
            if(event.equals("encode")) assertThat(calls).doesNotContain("alive");
        }
    }

    @Test void neitherCancellationNorBadInputCanStartNativeWork() {
        var count=new AtomicInteger();
        try(var encoder=new BehaviorEncoder((Runnable)()->{
            count.incrementAndGet();
            throw new Failure("cancelled");
        })) {
            assertThatThrownBy(()->encoder.infer(List.of(),List.of("question")))
                    .isInstanceOf(Failure.class).hasMessage("cancelled");
        }
        assertThat(count.get()).isOne();
        var root=temp.toAbsolutePath();
        var home=root.resolve("not-created");
        var env=Map.of("ER_BEHAVIOR_HOME",home.toString(),"EFFECTIVE_RETRIEVAL_ROOT",root.toString());
        for(String bad:List.of("{}", "{", "[]", "{\"query\":true}", "{\"query\":\"  \"}")) {
            var result=BehaviorCommand.run(new String[]{"query",bad},env::get);
            assertThat(result).containsEntry("error","invalid_request");
            assertThat(result.toString()).doesNotContain(root.toString());
            assertThat(home).doesNotExist();
        }
        for(String command:List.of("unknown","query","purge-now","model")) {
            var result=BehaviorCommand.run(new String[]{command},env::get);
            assertThat(result).containsOnlyKeys("error").containsEntry("error","invalid_request");
            assertThat(home).doesNotExist();
        }
    }

    @Test void explicitUnsupportedSelectionIsClosedAndNeverFallsBack() {
        assertThat(EmbeddingRuntime.class.isSealed()).isTrue();
        assertThat(EmbeddingRuntime.class.getPermittedSubclasses()).hasSize(1);
        assertThatThrownBy(()->EmbeddingRuntime.select(false))
                .isInstanceOf(Failure.class).hasMessage("platform_unavailable").hasNoCause();
        if(LinuxSourceGuard.supported()) {
            assertThat(EmbeddingRuntime.current()).isSameAs(EmbeddingRuntime.select(true));
            assertThat(System.getProperty("os.name")).isEqualTo("Linux");
            assertThat(System.getProperty("os.arch")).isIn("amd64","x86_64");
        } else {
            assertThatThrownBy(EmbeddingRuntime::current).hasMessage("platform_unavailable");
        }
    }

    @Test void fixedSpacesStayCompatibleWithoutLoadingAssets() {
        var provider=new EmbeddingDocumentsTest().provider;
        var projection=provider.projection();
        var old="qwen:last:1024:unit-f32-v1:"+QwenWorker.ASSETS;
        var descriptor=io.effective.retrieval.core.runtime.output.ResponseJson.toJsonRaw(
                List.of(provider.owner(),projection.kind(),projection.revision()));
        assertThat(LocalEmbeddings.querySpace()).isEqualTo(LocalEmbeddings.hash(old+"\0query\0"+QwenProtocol.PREFIX));
        assertThat(LocalEmbeddings.documentSpace(provider)).isEqualTo(LocalEmbeddings.hash(old+"\0document\0"+descriptor));
        assertThat(LocalEmbeddings.documentSpace(provider)).isNotEqualTo(LocalEmbeddings.querySpace());
        assertThat(calls).isEmpty();
    }

    @Test void closedWorkerCannotRestartOrResumeAfterFailedContext() {
        var unused=encoder();
        unused.close();
        assertThatThrownBy(()->unused.count("input")).hasMessage("unavailable");
        assertThat(calls).isEmpty();
        fault="context";
        var failed=encoder();
        assertThatThrownBy(()->failed.count("input")).hasMessage("unavailable");
        assertThatThrownBy(()->failed.count("input")).hasMessage("unavailable");
        failed.close();
        failed.close();
        assertThat(calls).containsExactly("start","context","close");
        calls.clear();
        fault="";
        var done=encoder();
        assertThat(done.count("input")).isEqualTo(2);
        done.close();
        done.close();
        assertThatThrownBy(()->done.encode(List.of("input"),List.of(2))).hasMessage("unavailable");
        assertThat(calls).containsExactly("start","context","count","alive","close");
    }

    @Test void revokedHandshakeKeepsItsCodeIfCleanupAlsoThrows() {
        var closes=new AtomicInteger();
        var owned=new BehaviorEncoder(()->new BehaviorEncoder.Worker() {
            public EmbeddingRuntime.Session protocol() {throw new Failure("revoked");}
            public void alive() {throw new AssertionError("failed handshake");}
            public void close() {
                closes.incrementAndGet();
                throw new Failure("unavailable");
            }
        });
        try(owned) {
            assertThatThrownBy(()->owned.count("input")).isInstanceOf(Failure.class).hasMessage("revoked");
            assertThatThrownBy(()->owned.count("input")).hasMessage("unavailable");
        }
        assertThat(closes.get()).isOne();
    }

    @Test void queryFieldErrorsKeepRecoveryInstructionsWithoutOpeningStorage() {
        var home=temp.resolve("missing");
        var env=Map.of("ER_BEHAVIOR_HOME",home.toString(),"EFFECTIVE_RETRIEVAL_ROOT",temp.toString());
        var error=BehaviorCommand.run(new String[]{"query","{}"},env::get);
        assertThat(error).containsOnlyKeys("status","error","next");
        assertThat(error).containsEntry("status","error").containsEntry("error","invalid_request");
        assertThat(error.get("next").toString()).contains("literal");
        assertThat(home).doesNotExist();
    }
}
