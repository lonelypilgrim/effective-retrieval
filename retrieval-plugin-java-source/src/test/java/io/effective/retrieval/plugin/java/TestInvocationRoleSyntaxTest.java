package io.effective.retrieval.plugin.java;

import static io.effective.retrieval.core.api.plugin.InvocationProvider.TestRole.*;
import static org.assertj.core.api.Assertions.assertThat;
import io.effective.retrieval.core.api.plugin.InvocationProvider;
import io.effective.retrieval.core.api.plugin.InvocationProvider.*;
import io.effective.retrieval.core.api.model.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class TestInvocationRoleSyntaxTest {
    static final String TEST="@org.junit.jupiter.api.Test";
    static final String MOCKITO="import org.mockito.Mockito;";
    static final String API="Api a = new Api(); ";
    static final String CALL="a.pay();";
    static final String FIELD="@org.mockito.Mock Api a;";
    final JavaInvocationTest fixture=new JavaInvocationTest();
    final InvocationProvider provider=fixture.provider.forRequest();
    String imports="";
    String members="";
    String annotation=TEST;
    String superclass="";
    boolean checked=true;

    String source(String body) {
        return "package p; "+imports+"\nclass Run "+superclass+" { "+members+"\n"
                +annotation+" void run() {\n"+body+"\n}\n}";
    }

    TestRole role(String body,int offset) {
        var token=new Token(0,4,body.codePointCount(0,offset)+1);
        var text=source(body);
        assertThat(provider.methodLine(fixture.caller(),text)).as(text).isEqualTo(3);
        return provider.testRole(fixture.caller(),text,fixture.target(),token,checked);
    }

    void expect(String body,TestRole expected) {
        assertThat(role(body,body.indexOf("pay"))).as(source(body)).isEqualTo(expected);
    }

    @Test void exactTokensOnlyAndSameProviderDifferentSource() {
        String body=API+"String s=\"😀\"; a.pay(); b.pay();";
        members="@org.mockito.Mock Api b;";
        assertThat(role(body,body.indexOf("pay"))).isEqualTo(EXERCISE);
        assertThat(role(body,body.lastIndexOf("pay"))).isEqualTo(ANNOTATION);
        assertThat(role(body,body.indexOf("pay")+1)).isEqualTo(UNKNOWN);
        assertThat(role(body,body.indexOf("pay")-1)).isEqualTo(UNKNOWN);
        assertThat(role(body,body.indexOf("new"))).isEqualTo(UNKNOWN);
        var caller=fixture.caller();
        var target=fixture.target();
        var text=source(API+CALL);
        var token=new Token(0,4,API.length()+3);
        assertThat(fixture.provider.testRole(caller,text,target,token,true)).isEqualTo(EXERCISE);
        assertThat(provider.testRole(caller,text,target,token,true)).isEqualTo(EXERCISE);
        assertThat(provider.testRole(caller,text,target,new Token(0,3,token.column()),true)).isEqualTo(UNKNOWN);
        assertThat(provider.testRole(caller,text,caller,token,true)).isEqualTo(UNKNOWN);
        assertThat(provider.testRole(caller,null,target,token,true)).isEqualTo(UNKNOWN);
        assertThat(provider.testRole(caller,text.replace("run()","other()"),target,token,true)).isEqualTo(UNKNOWN);
        assertThat(provider.testRole(caller,text,target,token,false)).isEqualTo(UNKNOWN);
        assertThat(provider.testRole(caller,text,target,token,true)).isEqualTo(EXERCISE);
    }

    @Test void absentCapabilityNeverPromotes() {
        InvocationProvider old=new InvocationProvider() {
            public int methodLine(Artifact method,String source) { return 3; }
            public List<Token> invocations(Artifact caller,String source,Artifact target,Link link) {
                return List.of(new Token(0,4,API.length()+3));
            }
        };
        var token=old.invocations(fixture.caller(),source(API+CALL),fixture.target(),null).getFirst();
        assertThat(old.forRequest().testRole(fixture.caller(),source(API+CALL),fixture.target(),token,true)).isEqualTo(UNKNOWN);
        assertThat(UNKNOWN.role()).isEqualTo("unknown");
        assertThat(UNKNOWN.reason()).isEqualTo("uncertain");
        assertThat(INTERACTION.role()).isEqualTo("interaction");
        assertThat(INTERACTION.reason()).isEqualTo("mockito_verify");
    }

    @Test void explicitOriginAndImmediateWrapperPrecedence() {
        members=FIELD;
        for(String prefix:List.of("org.mockito.Mockito.","Mockito.","")) {
            imports=switch(prefix) {
                case "" -> "import static org.mockito.Mockito.when; import static org.mockito.Mockito.verify;";
                case "Mockito." -> MOCKITO;
                default -> "";
            };
            expect(prefix+"when(a.pay());",STUB);
            expect(prefix+"verify(a).pay();",INTERACTION);
            expect(prefix+"when("+prefix+"verify(a).pay());",STUB);
            expect(prefix+"verify(a, times(2)).pay();",INTERACTION);
            expect(prefix+"when(other(a.pay()));",ANNOTATION);
            expect(prefix+"when(a.pay().next());",ANNOTATION);
            expect(prefix+"verify(a).next().pay();",UNKNOWN);
            expect(prefix+"when(a.pay(), other);",ANNOTATION);
            expect(prefix+"verify().pay();",UNKNOWN);
            expect(CALL,ANNOTATION);
        }
    }

    @Test void nestedExpressionsCannotBorrowProof() {
        imports=MOCKITO;
        String verify=API+"Mockito.verify(mock).pay(a.pay());";
        assertThat(role(verify,verify.indexOf("pay"))).isEqualTo(INTERACTION);
        assertThat(role(verify,verify.lastIndexOf("pay"))).isEqualTo(UNKNOWN);
        String when=API+"Mockito.when(mock.pay(a.pay()));";
        assertThat(role(when,when.indexOf("pay"))).isEqualTo(STUB);
        assertThat(role(when,when.lastIndexOf("pay"))).isEqualTo(UNKNOWN);
        expect(API+"Mockito.verify(a.pay()).next();",UNKNOWN);
        expect(API+"Mockito.verify(mock).save(a.pay());",UNKNOWN);
        expect(API+"Mockito.when(other(a.pay()));",UNKNOWN);
        expect(API+"when(a.pay());",UNKNOWN);
        expect(API+"fake.when(a.pay());",UNKNOWN);
        expect(API+"assertEquals(1,a.pay());",UNKNOWN);
        expect(API+"new Wrapper(a.pay());",UNKNOWN);
        expect(API+"Runnable r=()->a.pay();",UNKNOWN);
        expect(API+"a.pay().run();",UNKNOWN);
        expect(API+"if (ok) a.pay();",UNKNOWN);
    }

    @Test void rejectLookalikesAndAmbiguousStaticApi() {
        for(String name:List.of("when","verify","mock")) {
            String single="import static org.mockito.Mockito."+name+";";
            String other="import static custom.Other."+name+";";
            String body=switch(name) {
                case "when" -> "when(a.pay());";
                case "verify" -> "verify(a).pay();";
                default -> "Api a=mock(Api.class); "+CALL;
            };
            for(String bad:List.of("",other,single+other,single+single,"import static org.mockito.Mockito.*;")) {
                imports=bad;
                expect(body,UNKNOWN);
            }
            imports=single;
            members="Api "+name+"(Api x) { return x; }";
            expect(body,UNKNOWN);
            members="";
            superclass="extends Parent";
            expect(body,UNKNOWN);
            superclass="";
        }
        for(String bad:List.of("","import other.Mockito;",MOCKITO+"import other.Mockito;","import org.mockito.*;")) {
            imports=bad;
            expect("Mockito.when(a.pay());",UNKNOWN);
            expect("Mockito.verify(a).pay();",UNKNOWN);
            expect("Api a=Mockito.mock(Api.class); "+CALL,UNKNOWN);
        }
        imports=MOCKITO;
        for(String bad:List.of("Facade Mockito;","class Mockito {}","interface Mockito {}")) {
            members=bad;
            expect("Mockito.when(a.pay());",UNKNOWN);
            expect("Mockito.verify(a).pay();",UNKNOWN);
        }
        members="";
        expect("Facade Mockito=null; Mockito.when(a.pay());",UNKNOWN);
        expect("Facade org=null; org.mockito.Mockito.verify(a).pay();",UNKNOWN);
    }

    @Test void annotationOriginBindingAndShadowing() {
        members="@Mock Api a;";
        imports="import org.mockito.Mock;";
        expect(CALL,ANNOTATION);
        expect("this.a.pay();",ANNOTATION);
        expect("other.a.pay();",UNKNOWN);
        expect(API+CALL,UNKNOWN);
        expect("a=new Api(); "+CALL,UNKNOWN);
        for(String bad:List.of("","import other.Mock;","import org.mockito.*;",
                "import other.Mock; import org.mockito.Mock;","import static org.mockito.Mock;")) {
            imports=bad;
            expect(CALL,UNKNOWN);
        }
        imports="import org.mockito.Mock;";
        members="@interface Mock {} @Mock Api a;";
        expect(CALL,UNKNOWN);
        members="@other.Mock Api a;";
        expect(CALL,UNKNOWN);
        members=FIELD;
        imports="import custom.org;";
        expect(CALL,UNKNOWN);
        imports="";
        members="Api a = new Api();";
        expect(CALL,UNKNOWN);
        members="@org.mockito.InjectMocks Api a;";
        expect(CALL,UNKNOWN);
        members="@org.mockito.Spy Api a;";
        expect(CALL,UNKNOWN);
    }

    @Test void mockFactoryMustBeDirect() {
        imports=MOCKITO+"import static org.mockito.Mockito.mock;";
        for(String factory:List.of("mock","Mockito.mock","org.mockito.Mockito.mock")) {
            String binding="Api a = "+factory+"(Api.class);";
            expect(binding+CALL,FACTORY);
            expect(factory+"(Api.class).pay();",FACTORY);
            expect(factory+"(make()).pay();",UNKNOWN);
            expect(binding+"a=new Api(); "+CALL,UNKNOWN);
            expect(binding+"Api b=a; b.pay();",UNKNOWN);
            expect("Api a=wrap("+factory+"(Api.class)); "+CALL,UNKNOWN);
            expect("Api a="+factory+"(); "+CALL,UNKNOWN);
            members=binding;
            expect(CALL,FACTORY);
            members="";
        }
        expect("Api a=other.mock(Api.class); "+CALL,UNKNOWN);
        expect("Api a=Mockito.spy(new Api()); "+CALL,UNKNOWN);
        expect("Api a=Mockito.mockOther(Api.class); "+CALL,UNKNOWN);
    }

    @Test void declarationMustDominateAndNotEscape() {
        expect(API+CALL,EXERCISE);
        expect("final Api a=new Api(); "+CALL,EXERCISE);
        expect("var a=new Api(); "+CALL,EXERCISE);
        expect("new Api().pay();",EXERCISE);
        expect("new p.Api().pay();",EXERCISE);
        expect("new Api(other).pay();",EXERCISE);
        expect("new Other().pay();",UNKNOWN);
        expect("new other.Api().pay();",UNKNOWN);
        expect("new Api() {}.pay();",UNKNOWN);
        expect("Api a = new Api() {}; "+CALL,UNKNOWN);
        expect("Api a = new Other(); "+CALL,UNKNOWN);
        expect("Other a = new Api(); "+CALL,UNKNOWN);
        expect("Api a = make(); "+CALL,UNKNOWN);
        expect("Api a = flag ? new Api() : fake; "+CALL,UNKNOWN);
        expect("Api a; a=new Api(); "+CALL,UNKNOWN);
        expect("Api a; if(ok) a=new Api(); "+CALL,UNKNOWN);
        expect(API+"a=fake; "+CALL,UNKNOWN);
        expect(API+CALL+"a=fake;",UNKNOWN);
        expect(API+"(a)=fake; "+CALL,UNKNOWN);
        expect(API+"Api alias=a; alias.pay();",UNKNOWN);
        expect(API+"spy(a); "+CALL,UNKNOWN);
        expect(API+"Api alias=a; "+CALL,UNKNOWN);
        expect(API+"if(ok) { a=fake; } "+CALL,UNKNOWN);
        expect(API+"Runnable later=()->{ a=fake; }; "+CALL,UNKNOWN);
        expect(CALL+API,UNKNOWN);
        expect("{ "+API+"} "+CALL,UNKNOWN);
        expect("{ "+API+"} "+API+CALL,UNKNOWN);
        expect("if (x instanceof Api a) {} "+API+CALL,UNKNOWN);
        expect("@Spy "+API+CALL,UNKNOWN);
        expect("@InjectMocks "+API+CALL,UNKNOWN);
        expect("@Mock "+API+CALL,UNKNOWN);
        members="Api a;";
        expect(API+CALL,UNKNOWN);
        members="class Api {}";
        expect(API+CALL,UNKNOWN);
        members="";
        imports="import elsewhere.Api;";
        expect(API+CALL,UNKNOWN);
        imports="import p.Api; import elsewhere.Api;";
        expect(API+CALL,UNKNOWN);
        imports="import p.Api;";
        expect(API+CALL,EXERCISE);
    }

    @Test void identityAndLifecycleRemainIndependent() {
        imports="import org.junit.jupiter.api.Test;";
        annotation="@Test";
        expect(API+CALL,EXERCISE);
        checked=false;
        expect(API+CALL,UNKNOWN);
        imports="import other.Test;";
        checked=true;
        expect(API+CALL,UNKNOWN);
        imports="";
        for(String bad:List.of("@Test",TEST+"(42)",TEST+" <T>","@other.Test","@org.junit.Test","@Disabled "+TEST,
                TEST+" @org.junit.jupiter.api.BeforeEach","@org.junit.jupiter.params.ParameterizedTest")) {
            annotation=bad;
            expect(API+CALL,UNKNOWN);
        }
        checked=false;
        annotation="";
        expect(API+CALL,HELPER);
        members=FIELD;
        expect(CALL,ANNOTATION);
        for(String name:List.of("BeforeEach","BeforeAll","AfterEach","AfterAll")) {
            imports="import org.junit.jupiter.api."+name+";";
            annotation="@"+name;
            expect("new Api().pay();",SETUP);
            expect(CALL,ANNOTATION);
            annotation="@org.junit.jupiter.api."+name;
            expect("new Api().pay();",SETUP);
            annotation="@unrelated."+name;
            expect("new Api().pay();",UNKNOWN);
        }
    }

    @Test void constructionMethodReferencePreventsExercise() {
        imports=MOCKITO;
        String setup="java.util.function.Function<Class<Api>, AutoCloseable> f = Mockito::mockConstruction; "
                +"AutoCloseable handle = f.apply(Api.class); ";
        expect(setup+API+CALL,UNKNOWN);
        expect(setup+"new Api().pay();",UNKNOWN);
        expect("String text = \"Mockito::mockConstruction\"; new Api().pay();",EXERCISE);
    }

    @Test void constructionInterceptionPrecludesAnExerciseClaim() {
        expect("org.mockito.Mockito.mockConstruction(Api.class); new Api().pay();",UNKNOWN);
        imports=MOCKITO;
        expect("Mockito.mockConstructionWithAnswer(Api.class, answer); "+API+CALL,UNKNOWN);
        imports="import static org.mockito.Mockito.mockConstruction;";
        members="@org.junit.jupiter.api.BeforeEach void arrange() { mockConstruction(Api.class); }";
        expect(API+CALL,UNKNOWN);
        members="@org.mockito.Mock org.mockito.MockedConstruction<Api> mocked;";
        expect(API+CALL,UNKNOWN);
        members="";
        expect("String example = \"mockConstruction\"; new Api().pay();",EXERCISE);
    }

    @Test void foreignStaticWildcardWithExplicitMockitoImportsIsUncertain() {
        imports="import static org.mockito.Mockito.when; import static org.mockito.Mockito.verify;"
               +"import static org.mockito.Mockito.mock; import static other.Helpers.*;";
        expect("when(a.pay());",UNKNOWN);
        expect("verify(a).pay();",UNKNOWN);
        expect("Api a = mock(Api.class); a.pay();",UNKNOWN);
        imports="import custom.org;";
        expect(API+CALL,UNKNOWN);
    }
}
