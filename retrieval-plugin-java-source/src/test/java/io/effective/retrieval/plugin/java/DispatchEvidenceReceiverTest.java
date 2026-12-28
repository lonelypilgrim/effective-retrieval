package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;
import io.effective.retrieval.core.api.plugin.ServiceSyntax;
import java.util.*;
import org.junit.jupiter.api.Test;

class DispatchEvidenceReceiverTest {
    final ServiceSyntax.Dispatch syntax=new JavaSourceRetrievalPlugin().dispatch().orElseThrow();
    final JavaInvocationTest fixture=new JavaInvocationTest();
    final String source="""
            package p; import x.Inject; import x.Hint;
            class Run { @Inject @Hint("q") Api api;
                void run(){
                    api.pay();
                }
            }
            """;
    Optional<ServiceSyntax.Receiver> receiver(String code,int line,int col) {
        return syntax.receiver(fixture.caller(),code,"p.Api","pay",line,col,Set.of("java.interface:p.Api")::contains);
    }
    Optional<ServiceSyntax.Receiver> receiver(String code) { return receiver(code,4,13); }

    @Test void annotationNamesAndLiteralBelongToTheExactReceiver() {
        var field=new ServiceSyntax.Receiver("api",2,"x.Inject","x.Hint","q");
        assertThat(receiver(source)).contains(field);
        assertThat(receiver(source,4,14)).isEmpty();
        assertThat(receiver(source,3,13)).isEmpty();
        assertThat(receiver(source.replace("pay()","get()"))).isEmpty();
        assertThat(receiver(source.replace("api.pay","this.api.pay"),4,18)).contains(field);
        assertThat(receiver(source.replace("@Inject","@x.Inject").replace("@Hint","@x.Hint"))).contains(field);
        assertThat(receiver(source.replace("@Inject @Hint(\"q\")","@Hint(\"q\") @Inject"))).contains(field);
        assertThat(receiver(source.replace("Api api","Api another; Api api"))).isEmpty();
        assertThat(receiver(source.replace("Api api","Api api; Api api"))).isEmpty();
        assertThat(receiver(source.replace("Api api","Other api"))).isEmpty();
        assertThat(receiver(source.replace("Api api","Api[] api"))).isEmpty();
        assertThat(receiver(source.replace("Api api","Api api, other"))).isEmpty();
        assertThat(receiver(source.replace("Api api","static Api api"))).isEmpty();
        assertThat(receiver(source.replace("Api api","Api api=null"))).isEmpty();
        assertThat(receiver(source.replace("class Run","class Run<Api>"))).isEmpty();
        assertThat(receiver(source.replace("void run","<Api> void run"))).isEmpty();
        assertThat(receiver(source.replace("void run","static void run"))).isEmpty();
        assertThat(receiver(source.replace("class Run","class Run extends Parent"))).isEmpty();
        assertThat(receiver(source.replace("Api api;","Api api; class Hint {}"))).isEmpty();
    }

    @Test void shadowAndReassignmentCannotProduceHints() {
        for(String binding:List.of("Api api=null;","if(o instanceof Api api){}","for(Api api:items){}",
                "try(Api api=open()){}","try{}catch(Exception api){}","list.forEach(api->api.pay());",
                "api=other;","this.api=other;")) {
            assertThat(receiver(source.replace("run(){","run(){ "+binding))).as(binding).isEmpty();
        }
        String prefix="        ";
        for(String call:List.of("other.api.pay();","alias.pay();","(api).pay();","get().pay();",
                "Runnable r=()->api.pay();","new X(){void f(){api.pay();}};","class Local{void f(){api.pay();}}")) {
            int col=prefix.length()+call.indexOf("pay")+1;
            assertThat(receiver(source.replace("api.pay();",call),4,col)).as(call).isEmpty();
        }
    }

    @Test void explicitImportsAndSimpleLiteralsOnly() {
        for(String extra:List.of("import other.Hint;","import static x.Hint;","import x.*;",
                "import other.Inject;","import x.Inject;","import other.Api;")) {
            assertThat(receiver(source.replace("package p;","package p; "+extra))).as(extra).isEmpty();
        }
        assertThat(receiver(source.replace("import x.Hint;",""))).isEmpty();
        assertThat(receiver(source.replace("import x.Inject;",""))).isEmpty();
        assertThat(receiver(source.replace("@Inject","@Inject @Other"))).isEmpty();
        assertThat(receiver(source.replace("@Inject","@Inject @Inject"))).isEmpty();
        assertThat(receiver(source.replace("@Inject","@Hint(\"b\") @Inject"))).isEmpty();
        for(String literal:List.of("\"\"","\"x y\"","\"x/y\"","\"a\"+\"b\"","CONST","\"a\\141\"",
                "\"a\\nb\"","\"α\"","\""+ "a".repeat(65)+"\"")) {
            assertThat(receiver(source.replace("\"q\"",literal))).as(literal).isEmpty();
        }
        String longest="a_B.9-"+"x".repeat(58);
        assertThat(receiver(source.replace("\"q\"","\""+longest+"\"")).orElseThrow().qualifier()).isEqualTo(longest);
    }

    @Test void samePackageTypeCanShadowQualifiedAnnotationPrefix() {
        String qualified = source.replace("@Inject","@org.example.Inject").replace("@Hint","@org.example.Hint");
        assertThat(receiver(qualified)).isPresent();
        for (String kind : List.of("java.class","java.interface","java.record","java.enum","java.annotation")) {
            var ids = Set.of("java.interface:p.Api", kind + ":p.org");
            assertThat(syntax.receiver(fixture.caller(),qualified,"p.Api","pay",4,13,ids::contains))
                    .as(kind).isEmpty();
        }
        assertThat(syntax.receiver(fixture.caller(),qualified,"p.Api","pay",4,13,
                Set.of("java.interface:p.Api","java.class:other.org")::contains)).isPresent();
    }
}
