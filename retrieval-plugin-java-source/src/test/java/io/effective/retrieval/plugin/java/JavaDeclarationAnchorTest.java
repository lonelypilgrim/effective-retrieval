package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import io.effective.retrieval.core.api.plugin.DeclarationAnchorProvider;

class JavaDeclarationAnchorTest {
    private final DeclarationAnchorProvider provider=new JavaSourceRetrievalPlugin();
    private int line(String text,String member,int start) {
        return provider.declarationLine("java.method:"+member,text,start);
    }

    @Test void exactOverloadedMethodTokenInsteadOfLeadingAnnotation() {
        String text="""
                package p;
                class A {
                    /** doc with pay() */
                    @Deprecated
                    public
                    void
                    pay(int x) {}
                    public void pay() {}
                    void pay(String... items) {}
                }
                """;
        assertThat(line(text,"p.A#pay(int)",4)).isEqualTo(7);
        assertThat(line(text,"p.A#pay(int)",3)).isZero();
        assertThat(line(text,"p.A#pay(int)",5)).isZero();
        assertThat(line(text,"p.A#pay(int)",7)).isZero();
        assertThat(line(text,"p.A#pay()",8)).isEqualTo(8);
        assertThat(line(text,"p.A#pay()",4)).isZero();
        assertThat(line(text,"p.A#pay(int)",8)).isZero();
        assertThat(line(text,"p.A#pay(String...)",9)).isEqualTo(9);
        assertThat(line(text,"p.A#pay(String[])",9)).isZero();
        assertThat(line(text,"p.A#pay(String)",9)).isZero();
        assertThat(line(text,"p.A#pay",8)).isZero();
        assertThat(line(text,"A#pay()",8)).isZero();
        assertThat(line(text,"p.A.pay()",8)).isZero();
        assertThat(line(text,"p.A#Pay()",8)).isZero();
        assertThat(line(text,"p.A#missing()",8)).isZero();
        assertThat(provider.declarationLine("java.constructor:p.A#pay()",text,8)).isZero();
        assertThat(provider.declarationLine("java.class:p.A",text,2)).isZero();
        assertThat(provider.declarationLine("java.method:p.A#pay(int)",text,0)).isZero();
    }

    @Test void scopeAndTypeNamesAreExact() {
        String text="""
                package p;
                interface Api { void send(); }
                class App {
                    void send() {}
                    record N(int x) {
                        void send() {}
                        void copy(java.util.List<String> x, byte[] y) {}
                    }
                }
                enum E { HERE; void send() {} }
                """;
        assertThat(line(text,"p.Api#send()",2)).isEqualTo(2);
        assertThat(line(text,"p.App#send()",4)).isEqualTo(4);
        assertThat(line(text,"p.App.N#send()",6)).isEqualTo(6);
        assertThat(line(text,"p.App.N#copy(java.util.List<String>,byte[])",7)).isEqualTo(7);
        assertThat(line(text,"p.App.N#copy(java.util.List,byte[])",7)).isZero();
        assertThat(line(text,"p.E#send()",10)).isEqualTo(10);
        assertThat(line(text,"p.Api#send()",4)).isZero();
        assertThat(line(text,"p.App#send()",6)).isZero();
        assertThat(line(text,"p.App.N#send()",4)).isZero();
        assertThat(line(text,"p.N#send()",6)).isZero();
        assertThat(line(text,"p.App$N#send()",6)).isZero();
        assertThat(line(text,"p.App.N#x()",5)).isZero();
        assertThat(line("class A { void send() {} }","A#send()",1)).isOne();
    }

    @Test void noLexicalOrAmbiguousRecovery() {
        var duplicate="class A {\nvoid send() {}\nvoid send() {}\n}";
        assertThat(line(duplicate,"A#send()",2)).isZero();
        assertThat(line(duplicate,"A#send()",3)).isZero();
        assertThat(line("class A { /* void send() {} */ }","A#send()",1)).isZero();
        assertThat(line("class A { String s=\"send()\"; }","A#send()",1)).isZero();
        assertThat(line("class A { void other() { send(); } }","A#send()",1)).isZero();
        assertThat(line("class A { void send() {","A#send()",1)).isZero();
        assertThat(line("class A { void outer(){ class B { void send(){} } } }","A.B#send()",1)).isZero();
        assertThat(line("class A { Object o=new Object(){ void send(){} }; }","A#send()",1)).isZero();
        assertThat(line("class A { A() {} }","A#A()",1)).isZero();
        assertThat(line("","A#send()",1)).isZero();
    }
}
