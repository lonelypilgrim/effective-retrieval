package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.*;
import java.util.function.Predicate;
import io.effective.retrieval.core.api.plugin.ServiceSyntax;
import org.junit.jupiter.api.Test;

class DispatchEvidenceSyntaxTest {
    final ServiceSyntax syntax=new JavaSourceRetrievalPlugin();
    final JavaInvocationTest fixture=new JavaInvocationTest();
    final Predicate<String> indexed=Set.of("java.interface:p.Api","java.class:p.Run")::contains;
    final String code="package p;\nclass Run implements Api {\n public void run(){\n }\n}\n";

    boolean direct(String source,String port,Predicate<String> types) {
        var method=fixture.method(JavaInvocationTest.ID,"run","java-source","artifacts-1",
                List.of(fixture.evidence(3,4,"run")));
        return syntax.dispatch().orElseThrow().matches(method,source,port,types);
    }

    @Test void simpleClassRequiresActualDeclaredPort() {
        assertThat(direct(code,"p.Api",indexed)).isTrue();
        assertThat(direct(code,"p.Other",indexed)).isFalse();
        assertThat(direct(code,"p.Api",x->false)).isFalse();
        assertThat(direct(code,"p.Api",x->true)).isFalse();
        assertThat(direct(code.replace("implements Api","extends Api"),"p.Api",indexed)).isFalse();
        assertThat(direct(code.replace("implements Api","implements Other, Api"),"p.Api",indexed)).isTrue();
        assertThat(direct(code.replace("implements Api","implements Api, Api"),"p.Api",indexed)).isFalse();
        assertThat(direct(code.replace("implements Api","implements Api<X>"),"p.Api",indexed)).isFalse();
        assertThat(direct(code.replace("class Run","class Run<T>"),"p.Api",indexed)).isFalse();
        assertThat(direct(code.replace("class Run","abstract class Run"),"p.Api",indexed)).isFalse();
        assertThat(direct(code.replace("class Run","class Other"),"p.Api",indexed)).isFalse();
        assertThat(direct(code.replace("package p","package other"),"p.Api",indexed)).isFalse();
        assertThat(direct(code.replace("class Run","class Run { class Inner"),"p.Api",indexed)).isFalse();
        assertThat(direct(code.replace("public",""),"p.Api",indexed)).isFalse();
        assertThat(direct(code.replace("public","public static"),"p.Api",indexed)).isFalse();
        assertThat(direct(code.replace("public","public <T>"),"p.Api",indexed)).isFalse();
        assertThat(direct(code.replace("void","int"),"p.Api",indexed)).isFalse();
        assertThat(direct(code.replace("run()","run(int n)"),"p.Api",indexed)).isFalse();
        assertThat(direct(code.replace(" }"," } void run(int n){}"),"p.Api",indexed)).isFalse();
        assertThat(direct("\n"+code,"p.Api",indexed)).isFalse();
    }

    @Test void explicitImportMustBindThePort() {
        String imported=code.replace("p;","p; import q.Api;");
        var types=Set.of("java.interface:q.Api","java.class:p.Run");
        assertThat(direct(imported,"q.Api",types::contains)).isTrue();
        assertThat(direct(imported,"p.Api",indexed)).isFalse();
        for(String extra:List.of("import q.Api;","import x.Api;","import static x.Api;","import x.*;")) {
            String conflicting=imported.replace("p;","p; "+extra);
            assertThat(direct(conflicting,"q.Api",types::contains)).as(extra).isFalse();
        }
        assertThat(direct(code.replace("p;","p; import q.*;"),"p.Api",indexed)).isFalse();
        assertThat(direct(code.replace("p;","p; import static q.Api;"),"p.Api",indexed)).isFalse();
    }

    @Test void interfaceRequiresUniquePublicInstanceSignature() {
        var api=fixture.method(JavaInvocationTest.ID,"run","java-source","artifacts-1",
                List.of(fixture.evidence(3,3,"run")));
        var dispatch=syntax.dispatch().orElseThrow();
        String port="package p;\ninterface Run {\n void run();\n}";
        var types=Set.of("java.interface:p.Run");
        assertThat(dispatch.matches(api,port,"",types::contains)).isTrue();
        assertThat(dispatch.matches(api,port.replace("void","public abstract void"),"",types::contains)).isTrue();
        assertThat(dispatch.matches(api,port,"p.Api",types::contains)).isFalse();
        for(String declaration:List.of("private void run(){}","static void run(){}","<T> void run();",
                "void run(int x);","String run();","void run(); void run(int x);","void run(); void run();")) {
            String bad=port.replace("void run();",declaration);
            assertThat(dispatch.matches(api,bad,"",types::contains)).as(declaration).isFalse();
        }
        assertThat(dispatch.matches(api,port.replace("Run","Run<T>"),"",types::contains)).isFalse();
        assertThat(dispatch.matches(api,port.replace("interface","abstract class"),"",types::contains)).isFalse();
    }
}
