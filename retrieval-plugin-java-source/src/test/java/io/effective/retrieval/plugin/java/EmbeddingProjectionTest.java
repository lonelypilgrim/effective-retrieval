package io.effective.retrieval.plugin.java;

import java.util.*;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.EmbeddingProjection;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EmbeddingProjectionTest {
    final EmbeddingProjection projection=new JavaSourceRetrievalPlugin().embedding().orElseThrow();
    final JavaInvocationTest fixture=new JavaInvocationTest();
    String prepare(String id,String name,String generation,String body) {
        var method=fixture.method(id,name,"java-source",generation,List.of(fixture.evidence(3,5,"not input")));
        return projection.prepare(method,body,"generation-id");
    }
    @Test void exactPreviousSourceRepresentation() {
        assertThat(projection.kind()).isEqualTo("java.method");
        assertThat(projection.revision()).isEqualTo("source-v1");
        String body="    void run(){\n        api.pay();\n    }";
        String actual=prepare(JavaInvocationTest.ID,"run","artifacts-1",body+"  \n");
        assertThat(actual).isEqualTo("p/Run.java:Run.run()\nclass Run:\n"+body);
        assertThat(actual).doesNotContain("not input","summary","generation-id","java-source","root");
        assertThat(prepare(JavaInvocationTest.ID,"run","artifacts-1",body)).isEqualTo(actual);
        String alt=prepare("java.method:p.Run#run(int)","run","artifacts-1","    void run(int x) {}");
        assertThat(alt).isEqualTo("p/Run.java:Run.run()\nclass Run:\n    void run(int x) {}");
        assertThat(alt).isNotEqualTo(actual);
        assertThat(prepare("java.method:p.Parent.Run#run()","run","artifacts-1",body)).isEqualTo(actual);
        assertThat(prepare("java.method:p.X#run()","run","artifacts-1",body)).contains("X.run()\nclass X:");
        assertThat(prepare(JavaInvocationTest.ID,"run","artifacts-1","    日本語 🚀  ")).endsWith("\n    日本語 🚀");
    }
    @Test void invalidInputsReject() {
        for(String bad:List.of("generation-id","artifacts-2","other"))
            assertThrows(IllegalArgumentException.class,()->prepare(JavaInvocationTest.ID,"run",bad,"body"));
        for(String bad:List.of("java.method:p.X","java.method:#run()","java.method:p.X#runner()","java.method:p.X#run"))
            assertThrows(IllegalArgumentException.class,()->prepare(bad,"run","artifacts-1","body"));
        for(String empty:List.of(""," \t","   \n  "))
            assertThrows(IllegalArgumentException.class,()->prepare(JavaInvocationTest.ID,"run","artifacts-1",empty));
    }

    @Test void compactPreservesPackageAndOverloadOnly() {
        for(String signature:List.of("p.Run#run()","p.Run#run(int)","p.Outer.Run#run(java.util.List)")) {
            var method=fixture.method("java.method:"+signature,"run","java-source","artifacts-1",
                    List.of(fixture.evidence(3,5,"not input")));
            assertThat(projection.compact(method)).isEqualTo("p/Run.java\n"+signature);
            assertThat(projection.compact(method)).doesNotContain("java.method:","not input","artifacts-1");
            assertThat(projection.compact(method)).doesNotContain("summary","root","java-source");
        }
    }
}
