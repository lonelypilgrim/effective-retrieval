package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;
import io.effective.retrieval.core.api.plugin.ServiceSyntax.Use;
import org.junit.jupiter.api.Test;

class QualifiedOperationTest {
    final JavaInvocationTest f=new JavaInvocationTest();
    final JavaSourceRetrievalPlugin plugin=new JavaSourceRetrievalPlugin();
    static final String SOURCE="""
        package p;
        class Run {
            void run() {
                this.api.pay(
                    2);
            }
            Api api;
        }
        """;
    static final Use USE=new Use("api","p.Api",7,"pay",4,18,false);
    private boolean match(String source,Use use,int first,int last,String snippet) {
        var method=f.method(JavaInvocationTest.ID,"run","java-source","artifacts-1",
                java.util.List.of(f.evidence(3,6,"run")));
        var evidence=f.evidence(first,last,snippet);
        return plugin.qualifiedObservation(method,source,use,evidence);
    }
    @Test void operationAndCoordinatesMatchExactly() {
        String text="this.api.pay(2)";
        assertThat(match(SOURCE,USE,4,5,text)).isTrue();
        assertThat(match(SOURCE,USE,4,4,text)).isFalse();
        assertThat(match(SOURCE,USE,3,5,text)).isFalse();
        assertThat(match(SOURCE,USE,4,6,text)).isFalse();
        assertThat(match(SOURCE,USE,5,5,text)).isFalse();
        assertThat(match(SOURCE,USE,4,5,"api.pay(2)")).isFalse();
        assertThat(match(SOURCE,USE,4,5,"this.api.pay(3)")).isFalse();
        assertThat(match(SOURCE,USE,4,5,"this.api.pay(")).isFalse();
        assertThat(match(SOURCE,USE,4,5,"this.api.other(2)")).isFalse();
        assertThat(match(SOURCE,USE,4,5,"this.api.pay(2);")).isFalse();
        assertThat(match(SOURCE.replace("this.api","that.api"),USE,4,5,text)).isFalse();
        assertThat(match(SOURCE.replace("this.api","this.foo"),USE,4,5,"this.foo.pay(2)")).isFalse();
        assertThat(match(SOURCE.replace("this.api","this.api /*x*/"),USE,4,5,text)).isFalse();
        assertThat(match(SOURCE,USE,4,5,null)).isFalse();
    }
    @Test void overlappingCallsAndIndirectReceivers() {
        String text="this.api.pay(2)";
        assertThat(match(SOURCE.replace("2);","helper());"),USE,4,5,"this.api.pay(helper())")).isFalse();
        assertThat(match(SOURCE.replace("2);","2); close();"),USE,4,5,text)).isFalse();
        assertThat(match(SOURCE.replace("this.api","Run.this.api"),USE,4,5,"Run.this.api.pay(2)")).isFalse();
        assertThat(match(SOURCE.replace("this.api","(this.api)"),USE,4,5,"(this.api).pay(2)")).isFalse();
        assertThat(match(SOURCE.replace("this.api","super.api"),USE,4,5,"super.api.pay(2)")).isFalse();
        assertThat(match(SOURCE.replace("2);","2); // close()"),USE,4,5,text)).isFalse();
        var wrongFile=new io.effective.retrieval.core.api.model.Evidence("java-source","other/Run.java",4,5,text,
                "reason",JavaInvocationTest.INFERRED,JavaInvocationTest.RANGE);
        var method=f.method(JavaInvocationTest.ID,"run","java-source","artifacts-1",
                java.util.List.of(f.evidence(3,6,"run")));
        assertThat(plugin.qualifiedObservation(method,SOURCE,USE,wrongFile)).isFalse();
    }
    @Test void typedUseIsMandatory() {
        String text="this.api.pay(2)";
        assertThat(match(SOURCE,new Use("other","p.Api",7,"pay",4,18,false),4,5,text)).isFalse();
        assertThat(match(SOURCE,new Use("api","p.Api",7,"run",4,18,false),4,5,text)).isFalse();
        assertThat(match(SOURCE,new Use("api","p.Api",7,"pay",5,18,false),4,5,text)).isFalse();
        assertThat(match(SOURCE,new Use("api","p.Api",7,"pay",4,17,false),4,5,text)).isFalse();
        assertThat(match(SOURCE,new Use("api","p.Api",7,"pay",4,18,true),4,5,text)).isFalse();
        assertThat(match(SOURCE.replace("run()","other()"),USE,4,5,text)).isFalse();
        assertThat(match(SOURCE.replace("pay","p\\u0061y"),USE,4,5,text)).isFalse();
    }
}
