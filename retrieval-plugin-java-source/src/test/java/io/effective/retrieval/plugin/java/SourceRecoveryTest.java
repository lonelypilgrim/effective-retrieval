package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.*;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.InvocationProvider;
import io.effective.retrieval.core.api.plugin.InvocationProvider.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SourceRecoveryTest {
    final InvocationProvider syntax=new JavaSourceRetrievalPlugin().forRequest();
    static final String PORT="package p; public interface Port { void pay(); }";
    static final String API="package p; public class Api implements Port { public void pay() {} }";
    static final String FIELD="Port port;";
    static final String CALL="port.pay();";
    static final String BASE="package p; class Run { Port port; void run() { port.pay(); } }";
    static final Set<String> TYPES=Set.of("java.interface:p.Port","java.class:p.Api","java.class:p.Run");
    final Artifact port=method("p.Port","pay","",1,1);
    final Artifact api=method("p.Api","pay","",1,1);
    final Artifact run=method("p.Run","run","",1,1);

    Artifact method(String owner,String name,String types,int first,int last) {
        String path=owner.replace('.','/')+".java";
        String qualified=owner+"#"+name+"("+types+")";
        var evidence=new Evidence("java-source",path,first,last,name,"declaration",Confidence.EXACT,EvidencePrecision.EXACT_RANGE);
        return new Artifact("java.method:"+qualified,"java.method","root",name,qualified,"summary","",path,
                Map.of("testScope",false,"containingType",owner),"java-source","artifacts-1",List.of(evidence));
    }

    List<Observation> recover(Artifact caller,String source) {
        return syntax.recover(Map.of(caller,source),Map.of(port,PORT,api,API),TYPES::contains);
    }

    List<Observation> body(String fields,String body) {
        return recover(run,"package p; class Run { "+fields+" void run() { "+body+" } }");
    }

    @Test void exactNameTokensAcrossLinesCommentsAndSupplementaryText() {
        String first="  String text=\"port.pay(); 😀\"; port.pay(); port.pay();";
        String second="  this.port /* pay() */ . pay();";
        var caller=method("p.Run","run","",2,5);
        String source="package p; class Run { Port port;\n void run() {\n"+first+"\n"+second+"\n } }";
        var result=recover(caller,source);
        assertThat(result).hasSize(3);
        assertThat(result).extracting(Observation::caller).containsOnly(caller);
        assertThat(result).extracting(Observation::callee).containsOnly(port);
        var tokens=result.stream().map(Observation::token).toList();
        assertThat(tokens).extracting(Token::line).containsExactly(3,3,4);
        int left=first.indexOf("pay",first.indexOf(';',first.indexOf("😀")));
        int right=first.lastIndexOf("pay");
        assertThat(tokens).extracting(Token::column).containsExactly(first.codePointCount(0,left)+1,
                first.codePointCount(0,right)+1,second.lastIndexOf("pay")+1);
        assertThat(recover(caller,source)).isEqualTo(result);
    }

    @Test void explicitImportSelectsOnlyTheDeclaredProductionType() {
        var caller=method("q.Run","run","Port,Api",1,1);
        String source="package q; import p.Port; import p.Api; class Run { "+
                "void run(final Port port, Api impl) { impl.pay(); port.pay(); } }";
        var result=recover(caller,source);
        assertThat(result).hasSize(2);
        assertThat(result.get(0).callee()).isEqualTo(api);
        assertThat(result.get(0).token().column()).isEqualTo(source.indexOf("pay")+1);
        assertThat(result.get(1).callee()).isEqualTo(port);
        assertThat(result.get(1).token().column()).isEqualTo(source.lastIndexOf("pay")+1);
        assertThat(recover(caller,source.replace("import p.Port;",""))).extracting(Observation::callee).containsExactly(api);
        assertThat(recover(caller,source.replace("import p.Api;","import other.Api;")))
                .extracting(Observation::callee).containsExactly(port);
    }

    @Test void onlySelectedTargetsAndExactNameSpelling() {
        String src=BASE.replace(FIELD,"Api api; Port port;").replace(CALL,"api.pay(); port.pay(); port.pаy();");
        assertThat(syntax.recover(Map.of(run,src),Map.of(port,PORT),TYPES::contains))
                .extracting(Observation::callee).containsExactly(port);
        assertThat(syntax.recover(Map.of(run,src),Map.of(api,API),TYPES::contains))
                .extracting(Observation::callee).containsExactly(api);
        assertThat(body("Port pоrt;",CALL)).isEmpty();
        assertThat(body("Other pоrt; Port port;","pоrt.pay();")).isEmpty();
        assertThat(body("Pоrt port;",CALL)).isEmpty();
        assertThat(body(FIELD,"port.pаy();")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings={
            "Other port;", "static Port port;", "Port[] port;", "Port<String> port;", "p.Port port;",
            "Port port; Other port;", "Port port; Port port;", "Port port; class Port {}",
            "Port port; interface Port {}", "Port port; record Port(int key) {}",
            "Port port; enum Port { VALUE }", "Port port; @interface Port {}"
    })
    void competingOrUnsupportedFields(String fields) {
        assertThat(body(fields,CALL)).isEmpty();
        assertThat(body(fields,"this.port.pay();")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings={
            "import other.Port;", "import other.*;", "import p.*;", "import static other.Type.Port;",
            "import p.Port; import other.Port;", "import p.Port; import p.Port;",
            "import p.Port; import static other.Type.*;"
    })
    void uncertainImport(String imports) {
        assertThat(recover(run,BASE.replace("class Run",imports+" class Run"))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings={
            "Other port=null; port.pay();", "Port port=null; this.port.pay();",
            "for(Other port:items) port.pay();", "for(int port=0;port<2;port++) this.port.pay();",
            "try {} catch(Exception port) { port.pay(); }",
            "if (value instanceof Other port) port.pay();", "if (value instanceof Other port) this.port.pay();",
            "Runnable r=()->port.pay();", "runLater(port -> port.pay());",
            "Object o=new Object() { void nested() { port.pay(); } };",
            "Object o=new Object() { { port.pay(); } };",
            "class Nested { void nested() { port.pay(); } }",
            "record Local(Port port) { void nested() { port.pay(); } }",
            "Port copy=port; copy.pay();", "var copy=port; copy.pay();", "new Api().pay();",
            "lookup().pay();", "outer.port.pay();", "Run.this.port.pay();", "((Port) port).pay();",
            "(port).pay();", "port.<String>pay();", "pay();", "Port.pay();", "port.pay(1);",
            "String ignored=\"port.pay();\"; /* port.pay(); */", "Runnable r=port::pay;"
    })
    void refuseShadowsCapturesAndExpressionsOutsideDirectSyntax(String expression) {
        assertThat(body(FIELD,expression)).isEmpty();
    }

    @Test void competingFieldAndParameterOrParameterAndCatch() {
        var parameter=method("p.Run","run","Port",1,1);
        String src=BASE.replace("run()","run(Port port)");
        assertThat(recover(parameter,src)).isEmpty();
        assertThat(recover(parameter,src.replace(CALL,"this.port.pay();"))).isEmpty();
        String simple=src.replace(FIELD,"");
        assertThat(recover(parameter,simple)).hasSize(1);
        assertThat(recover(parameter,simple.replace(CALL,"this.port.pay();"))).isEmpty();
        assertThat(recover(parameter,simple.replace(CALL,"try {} catch(Exception port) { port.pay(); }"))).isEmpty();
        assertThat(recover(parameter,simple.replace(CALL,"Port port=null; port.pay();"))).isEmpty();
        var varargs=method("p.Run","run","Port...",1,1);
        assertThat(recover(varargs,simple.replace("Port port","Port... port"))).isEmpty();
    }

    @Test void unsupportedAncestryAndStaticOrGenericMethods() {
        for(String type:List.of("Run<T>","Run<Port>","Run extends Base","Run implements Handler"))
            assertThat(recover(run,BASE.replace("class Run","class "+type))).as(type).isEmpty();
        for(String modifier:List.of("static","<Port>","<T>"))
            assertThat(recover(run,BASE.replace("void run",modifier+" void run"))).as(modifier).isEmpty();
        assertThat(recover(run,BASE.replace("class Run","abstract class Run"))).isEmpty();
        assertThat(recover(run,BASE.replace("void run()","void run(int i) {} void run()"))).isEmpty();
        assertThat(recover(run,BASE + " class Port {}")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings={
            "public static void pay() {}", "private void pay() {}", "protected void pay() {}",
            "void pay() {}", "public int pay() { return 1; }", "public <T> void pay() {}",
            "public void pay() {} public void pay(int x) {}", "public native void pay();"
    })
    void ambiguousOrNonPublicClassTarget(String declaration) {
        String src=BASE.replace(FIELD,"Api port;");
        var result=syntax.recover(Map.of(run,src),Map.of(api,API.replace("public void pay() {}",declaration)),TYPES::contains);
        assertThat(result).isEmpty();
    }

    @Test void onlyZeroArgumentPublicInstanceContract() {
        for(String declaration:List.of("static void pay() {}","private void pay() {}","int pay();",
                "void pay(); void pay(int n);","<T> void pay();"))
            assertThat(syntax.recover(Map.of(run,BASE),Map.of(port,PORT.replace("void pay();",declaration)),TYPES::contains))
                    .as(declaration).isEmpty();
        var one=method("p.Port","pay","int",1,1);
        assertThat(syntax.recover(Map.of(run,BASE),Map.of(one,PORT.replace("pay()","pay(int n)")),TYPES::contains)).isEmpty();
        for(String type:List.of("Port<T>","Port extends Parent"))
            assertThat(syntax.recover(Map.of(run,BASE),Map.of(port,PORT.replace("Port",type)),TYPES::contains)).isEmpty();
    }

    @Test void invalidDeclarationEvidenceIsAtomicEvenForUnusedTarget() {
        for(String bad:List.of(BASE+" class Run {}",BASE.replace("Run","Other"),BASE.replace("run()","run(int n)"),
                BASE.replace("void run()","void run() {} void run()"),BASE.replace("package p","package q"),
                BASE.replace("void run","\nvoid run"),BASE.replace(CALL,CALL+"\n"),"not java"))
            assertThatThrownBy(()->recover(run,bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->syntax.recover(Map.of(run,BASE),Map.of(port,PORT,api,API.replace("pay","other")),TYPES::contains))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->syntax.recover(Map.of(run,BASE),Map.of(port,PORT+PORT.substring(10)),TYPES::contains))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void allInvocationsIncludingUnrelatedNestedCallsConsumeWork() {
        assertThat(body(FIELD,CALL.repeat(128))).hasSize(128);
        assertThat(body(FIELD,"log(x());".repeat(63)+"other();"+CALL)).hasSize(1);
        assertThatThrownBy(()->body(FIELD,"log(x());".repeat(64)+CALL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->body(FIELD,CALL.repeat(129))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->body("Other port;",CALL.repeat(129))).isInstanceOf(IllegalArgumentException.class);
        assertThat(recover(run,BASE.replace(FIELD,FIELD+" void other() { "+CALL.repeat(129)+" }"))).hasSize(1);
    }

    @Test void parserTokenCeilingAppliesToCallerAndUnusedTarget() {
        String padded=pad(BASE);
        assertThat(recover(run,padded)).hasSize(1);
        assertThatThrownBy(()->recover(run,padded+" ")).isInstanceOf(IllegalArgumentException.class);
        String target=pad(API);
        assertThat(syntax.recover(Map.of(run,BASE),Map.of(api,target,port,PORT),TYPES::contains)).hasSize(1);
        assertThatThrownBy(()->syntax.recover(Map.of(run,BASE),Map.of(api,target+" ",port,PORT),TYPES::contains))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void stopInsideSpecialTokensBeforeReadingMalformedTail() {
        String poison="`";
        for(String gap:List.of(" ".repeat(65536),"/*x*/".repeat(65536),"\t".repeat(65536))) {
            String source=BASE.replace(CALL,gap+poison);
            assertThatThrownBy(()->recover(run,source))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("token_limit");
        }
        assertThatThrownBy(()->recover(run,BASE.replace(CALL,poison)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid_method");
    }

    @Test void rejectExcessBeforeMatchingEitherDeclaration() {
        String wrongCaller=pad(BASE).replace("run()","missing()")+" ";
        assertThatThrownBy(()->recover(run,wrongCaller))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("token_limit");
        String wrongTarget=pad(API).replace("pay()","missing()")+" ";
        assertThatThrownBy(()->syntax.recover(Map.of(run,BASE),Map.of(api,wrongTarget),TYPES::contains))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("token_limit");
    }

    @Test void countRegularTokensAndEofBeforeParsingBrokenSyntax() {
        String broken=";".repeat(65535);
        assertThatThrownBy(()->recover(run,broken))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid_method");
        assertThatThrownBy(()->recover(run,broken+";"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("token_limit");
    }

    @Test void preflightMatchesJava17TokensInsideAndOutsideLiterals() {
        String code="int x=switch (1) { default -> { yield 8 >>> 1; } };"+
                "String s=\"\"\"\n"+" /* text */ ".repeat(6000)+"\n\"\"\";\n"+CALL;
        String source=BASE.replace(CALL,code);
        var caller=method("p.Run","run","",1,4);
        String padded=pad(source);
        var result=recover(caller,padded);
        assertThat(result).extracting(Observation::callee).containsExactly(port);
        assertThat(result.getFirst().token().line()).isEqualTo(4);
        assertThatThrownBy(()->recover(caller,padded+"/*extra*/"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("token_limit");
    }

    @Test void translatedSourceCannotExposeAnUnchargedWhitespaceRun() {
        String gap=" ".repeat(65536);
        String rawComment="/* "+gap+" */";
        assertThat(body(FIELD,rawComment+CALL)).extracting(Observation::callee).containsExactly(port);
        String escapedEnd="/* \\u002a/"+gap+"/* */";
        assertThatThrownBy(()->body(FIELD,escapedEnd+CALL))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("token_limit");
        assertThat(recover(run,BASE+"/* \\u0061 */")).isEmpty();
    }

    @Test void lexerFailureOnUnusedTargetStillRefusesTheWholeBatch() {
        String invalid=API+" /* unfinished";
        assertThatThrownBy(()->syntax.recover(Map.of(run,BASE),Map.of(port,PORT,api,invalid),TYPES::contains))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid_method");
        assertThat(recover(run,BASE)).extracting(Observation::callee).containsExactly(port);
    }

    @Test void invocationLimitCountsIgnoredLambdaCallsBeforeEligibility() {
        String lambda="Runnable ignored=()->{"+"other();".repeat(127)+"};";
        assertThat(body(FIELD,lambda+CALL)).extracting(Observation::callee).containsExactly(port);
        assertThatThrownBy(()->body(FIELD,lambda+CALL+"other();"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invocation_limit");
        String unsupported=BASE.replace("Run","Run implements Handler").replace(CALL,CALL.repeat(129));
        assertThatThrownBy(()->recover(run,unsupported))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invocation_limit");
    }

    String pad(String source) {
        int remaining=65536;
        for(var token:JavaDeclarationAnchor.parse(source).getTokenRange().orElseThrow()) remaining--;
        return source+" ".repeat(remaining);
    }

    @Test void exactTypeKindAndAccessibilityRequiredEvenWithAnImport() {
        var caller=method("q.Run","run","",1,1);
        String imported=BASE.replace("package p;","package q; import p.Port;");
        assertThat(recover(caller,imported)).hasSize(1);
        assertThat(syntax.recover(Map.of(caller,imported),Map.of(port,PORT.replace("public ","")),TYPES::contains)).isEmpty();
        assertThat(syntax.recover(Map.of(caller,imported),Map.of(port,PORT),id->false)).isEmpty();
        for(String kind:List.of("java.enum","java.annotation","java.record","java.class")) {
            var types=new HashSet<>(TYPES);
            types.add(kind+":p.Port");
            assertThat(syntax.recover(Map.of(caller,imported),Map.of(port,PORT),types::contains)).as(kind).isEmpty();
            assertThat(syntax.recover(Map.of(run,BASE),Map.of(port,PORT),types::contains)).as(kind).isEmpty();
        }
    }

    @Test void invocationBudgetStillAppliesToUnsupportedCaller() {
        String many=BASE.replace(CALL,"log();".repeat(129));
        for(String src:List.of(many.replace("void run","static void run"),many.replace("Run","Run<T>"),
                many.replace("class Run","class Run extends Base")))
            assertThatThrownBy(()->recover(run,src)).isInstanceOf(IllegalArgumentException.class);
    }
}
