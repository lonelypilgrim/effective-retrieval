package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.*;
import org.junit.jupiter.api.Test;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.InvocationProvider;
import io.effective.retrieval.core.api.plugin.InvocationProvider.Token;

class JavaInvocationTest {
    static final String PATH="p/Run.java";
    static final String PRODUCER="java-source";
    static final String TARGET="java.method:p.Api#pay()";
    static final String ID="java.method:p.Run#run()";
    static final String LINE="        api.pay();";
    static final String CALL="api.pay()";
    static final Confidence INFERRED=Confidence.INFERRED;
    static final Confidence EXACT=Confidence.EXACT;
    static final EvidencePrecision RANGE=EvidencePrecision.EXACT_RANGE;
    final InvocationProvider provider=new JavaSourceRetrievalPlugin();
    String source(String body) {
        return "package p;\nclass Run {\n    void run() {\n"+body+"\n    }\n}\n";
    }
    Evidence evidence(int start,int end,String snippet) {
        return new Evidence(PRODUCER,PATH,start,end,snippet,"reason",INFERRED,RANGE);
    }
    Artifact method(String id,String name,String producer,String generation,List<Evidence> evidence) {
        return new Artifact(id,"java.method","root",name,id.substring("java.method:".length()),"summary","",PATH,
                Map.of("testScope",false),producer,generation,evidence);
    }
    Artifact caller() {
        return method(ID,"run",PRODUCER,"artifacts-1",List.of(evidence(3,5,"run")));
    }
    Artifact target() {
        return method(TARGET,"pay",PRODUCER,"artifacts-1",List.of(evidence(3,5,"pay")));
    }
    Map<String,Object> fields() {
        var f=new HashMap<String,Object>();
        f.put("sourcePath",PATH);
        f.put("candidateCount",1);
        f.put("candidateIds",List.of(TARGET));
        f.put("targetResolution","must");
        f.put("invocationForm","direct");
        f.put("callKind","method");
        f.put("targetPrecision","exact-member");
        f.put("resolutionStrategy","exact-member");
        return f;
    }
    Link edge(Map<String,Object> fields,Confidence confidence,Evidence... refs) {
        return new Link("direct",ID,TARGET,"calls",confidence,"reason",fields,PRODUCER,"p1",List.of(refs));
    }
    Evidence occurrence() {
        return evidence(4,4,CALL);
    }
    List<Token> verify(String body,Link link) {
        return provider.invocations(caller(),source(body),target(),link);
    }
    List<Token> check(String body,Evidence... refs) {
        return verify(body,edge(fields(),INFERRED,refs));
    }
    @Test void exactParserIdentity() {
        String text=source(LINE);
        assertThat(provider.methodLine(caller(),text)).isEqualTo(3);
        assertThat(provider.methodLine(caller(),text.replace("run()","run(int n)"))).isZero();
        assertThat(provider.methodLine(caller(),text.replace("class Run","class Skip"))).isZero();
        assertThat(provider.methodLine(caller(),text.replace("package p","package pp"))).isZero();
        assertThat(provider.methodLine(caller(),text.replace(LINE,""))).isEqualTo(3);
        assertThat(provider.methodLine(caller(),text.replace(LINE,"\n"+LINE))).isZero();
        assertThat(provider.methodLine(caller(),text.replace(LINE,"!"))).isZero();
        assertThat(provider.methodLine(caller(),text.replace("    }","    } void run(){ }"))).isZero();
        assertThat(provider.methodLine(target(),text)).isZero();
        var declaration=evidence(3,5,"run");
        assertThat(provider.methodLine(method(ID,"other",PRODUCER,"artifacts-1",List.of(declaration)),text)).isZero();
        assertThat(provider.methodLine(method(ID,"run","alien","artifacts-1",List.of(declaration)),text)).isZero();
        assertThat(provider.methodLine(method(ID,"run",PRODUCER,"p1",List.of(declaration)),text)).isZero();
        assertThat(provider.methodLine(method(ID,"run",PRODUCER,"artifacts-1",List.of(evidence(2,5,"run"))),text)).isZero();
        assertThat(provider.methodLine(method(ID,"run",PRODUCER,"artifacts-1",List.of(evidence(3,6,"run"))),text)).isZero();
        assertThat(provider.methodLine(method(ID,"run",PRODUCER,"artifacts-1",List.of(declaration,evidence(2,4,"run"))),text)).isZero();
        var other=new Evidence(PRODUCER,"other.java",3,5,"run","reason",INFERRED,RANGE);
        assertThat(provider.methodLine(method(ID,"run",PRODUCER,"artifacts-1",List.of(other)),text)).isZero();
    }
    @Test void codePointColumnAndParserOnly() {
        assertThat(check(LINE,occurrence())).containsExactly(new Token(0,4,13));
        String prefix="/*🎯 pay() */ \t";
        assertThat(check(prefix+LINE,occurrence())).containsExactly(new Token(0,4,13+prefix.codePointCount(0,prefix.length())));
        assertThat(check("String ignored=\"api.pay()\";",occurrence())).isEmpty();
        assertThat(check("// api.pay()",occurrence())).isEmpty();
        assertThat(check("api.payout();",occurrence())).isEmpty();
        assertThat(check("Runnable r=api::pay;",occurrence())).isEmpty();
        assertThat(check("class Nested { void go() { api.pay(); } }",occurrence())).isEmpty();
        assertThat(check("Object o=new Object(){ void go() { api.pay(); }};",occurrence())).isEmpty();
        assertThat(check("if (",occurrence())).isEmpty();
        assertThat(check(LINE,evidence(2,4,CALL))).isEmpty();
        assertThat(check(LINE,evidence(4,6,CALL))).isEmpty();
        assertThat(check(LINE,evidence(3,3,CALL))).isEmpty();
        assertThat(check(LINE,evidence(3,5,CALL))).isEmpty();
    }
    @Test void directedEvidenceAndCandidateIdentity() {
        var one=edge(fields(),INFERRED,occurrence());
        assertThat(provider.invocations(target(),source(LINE),caller(),one)).isEmpty();
        assertThat(provider.invocations(caller(),source(LINE),caller(),one)).isEmpty();
        assertThat(verify(LINE,new Link("x",TARGET,ID,"calls",INFERRED,"r",fields(),PRODUCER,"p1",one.evidence()))).isEmpty();
        assertThat(verify(LINE,new Link("x",ID,TARGET,"reads",INFERRED,"r",fields(),PRODUCER,"p1",one.evidence()))).isEmpty();
        assertThat(verify(LINE,new Link("x",ID,TARGET,"calls",INFERRED,"r",fields(),"other","p1",one.evidence()))).isEmpty();
        for(String key:List.of("callKind","sourcePath","targetResolution","invocationForm","candidateIds","candidateCount")) {
            var f=fields();
            f.remove(key);
            assertThat(verify(LINE,edge(f,INFERRED,occurrence()))).as(key).isEmpty();
            f.put(key,"wrong");
            assertThat(verify(LINE,edge(f,INFERRED,occurrence()))).as(key).isEmpty();
        }
        var f=fields();
        f.put("candidateIds",List.of(ID));
        assertThat(verify(LINE,edge(f,EXACT,occurrence()))).isEmpty();
        f.put("candidateIds",List.of(TARGET,ID));
        assertThat(verify(LINE,edge(f,EXACT,occurrence()))).isEmpty();
        f.put("candidateCount",2);
        assertThat(verify(LINE,edge(f,INFERRED,occurrence()))).isEmpty();
        f=fields();
        f.put("invocationForm","method-ref");
        assertThat(verify(LINE,edge(f,INFERRED,occurrence()))).isEmpty();
        f=fields();
        f.put("targetResolution","may");
        assertThat(verify(LINE,edge(f,INFERRED,occurrence()))).isEmpty();
        f=fields();
        f.put("callKind","constructor");
        assertThat(verify(LINE,edge(f,INFERRED,occurrence()))).isEmpty();
        f=fields();
        f.put("candidateCount",1.0);
        assertThat(verify(LINE,edge(f,INFERRED,occurrence()))).isEmpty();
    }
    @Test void checksEachEvidenceRatherThanPromotingTheEdge() {
        var weak=new Evidence(PRODUCER,PATH,4,4,CALL,"r",Confidence.HEURISTIC,RANGE);
        var wrong=new Evidence("other",PATH,4,4,CALL,"r",INFERRED,RANGE);
        var foreign=new Evidence(PRODUCER,"elsewhere",4,4,CALL,"r",INFERRED,RANGE);
        var unknown=new Evidence(PRODUCER,PATH,null,null,CALL,"r",INFERRED,EvidencePrecision.FILE_LEVEL);
        var file=new Evidence(PRODUCER,PATH,4,4,CALL,"r",INFERRED,EvidencePrecision.FILE_LEVEL);
        assertThat(check(LINE,weak)).isEmpty();
        assertThat(check(LINE,wrong)).isEmpty();
        assertThat(check(LINE,foreign)).isEmpty();
        assertThat(check(LINE,unknown)).isEmpty();
        assertThat(check(LINE,file)).isEmpty();
        assertThat(check(LINE,weak,occurrence(),unknown)).containsExactly(new Token(1,4,13));
        assertThat(verify(LINE,edge(fields(),Confidence.HEURISTIC,occurrence()))).isEmpty();
        assertThat(verify(LINE,edge(fields(),Confidence.MANUAL,occurrence()))).isEmpty();
        assertThat(verify(LINE,edge(fields(),EXACT,occurrence()))).containsExactly(new Token(0,4,13));
    }
    @Test void bytecodeAdmissionHasDistinctConfidenceAndCardinality() {
        for(String lane:List.of("bytecode-confirmed","bytecode-minted")) {
            var f=fields();
            var expected=lane.endsWith("minted")?INFERRED:EXACT;
            f.put("targetPrecision",lane);
            assertThat(verify(LINE,edge(f,expected,occurrence()))).isEmpty();
            f.put("resolutionStrategy",lane);
            assertThat(verify(LINE,edge(f,expected,occurrence()))).isEmpty();
            f.put("candidateCount",0);
            assertThat(verify(LINE,edge(f,expected,occurrence()))).isEmpty();
            f.put("candidateIds",List.of());
            assertThat(verify(LINE,edge(f,expected,occurrence()))).containsExactly(new Token(0,4,13));
            assertThat(verify(LINE,edge(f,expected==EXACT?INFERRED:EXACT,occurrence()))).isEmpty();
            f.put("targetPrecision","exact-member");
            assertThat(verify(LINE,edge(f,expected,occurrence()))).isEmpty();
            f.remove("targetPrecision");
            assertThat(verify(LINE,edge(f,expected,occurrence()))).isEmpty();
        }
    }
    @Test void sameLineRequiresBijectiveSimpleExpressions() {
        String text="x.pay(); y.pay();";
        var x=evidence(4,4,"x.pay()");
        var y=evidence(4,4,"y.pay()");
        assertThat(check(text,y,x)).containsExactlyInAnyOrder(new Token(0,4,12),new Token(1,4,3));
        assertThat(check(text,x)).isEmpty();
        assertThat(check(text,y)).isEmpty();
        assertThat(check(text,x,x)).isEmpty();
        assertThat(check(text,x,y,y)).isEmpty();
        assertThat(check(text,x,occurrence())).isEmpty();
        assertThat(check("x.pay(); x.pay();",x,x)).isEmpty();
        assertThat(check("x.pay(); y.pay(1);",x,y)).isEmpty();
        assertThat(check("x.pay(); y.pay(1);",x,evidence(4,4,"y.pay(1)"))).isEmpty();
        assertThat(check("x.pay(); a.y.pay();",x,y)).isEmpty();
        assertThat(check("x.pay(); this.pay();",x,evidence(4,4,"this.pay()"))).isEmpty();
        assertThat(check("x.pay(); y . pay();",x,y)).isEmpty();
        assertThat(verify(text,edge(fields(),EXACT,x,y))).isEmpty();
        var f=fields();
        f.put("resolutionStrategy","fallback");
        assertThat(verify(text,edge(f,INFERRED,x,y))).isEmpty();
        var weak=new Evidence(PRODUCER,PATH,4,4,"x.pay()","r",Confidence.HEURISTIC,RANGE);
        assertThat(check(text,weak,y)).isEmpty();
    }

    @Test void eachRequestHasAnIsolatedParserAndReusesOnlyItsOwnState() {
        var first=provider.forRequest();
        var second=provider.forRequest();
        assertThat(first).isNotSameAs(second).isNotSameAs(provider);
        assertThat(first.forRequest()).isSameAs(first);
        assertThat(second.forRequest()).isSameAs(second);
        var edge=edge(fields(),INFERRED,occurrence());
        String original=source(LINE);
        String shifted=source("     "+LINE);
        assertThat(first.methodLine(caller(),original)).isEqualTo(3);
        assertThat(second.methodLine(caller(),shifted)).isEqualTo(3);
        assertThat(first.invocations(caller(),original,target(),edge)).containsExactly(new Token(0,4,13));
        assertThat(second.invocations(caller(),shifted,target(),edge)).containsExactly(new Token(0,4,18));
        assertThat(first.invocations(caller(),shifted,target(),edge)).containsExactly(new Token(0,4,18));
        assertThat(first.invocations(caller(),source("///"),target(),edge)).isEmpty();
        assertThat(first.methodLine(caller(),"class Broken{")).isZero();
        assertThat(second.invocations(caller(),original,target(),edge)).containsExactly(new Token(0,4,13));
        assertThat(first.invocations(caller(),original,target(),edge)).containsExactly(new Token(0,4,13));
    }

    @Test void unicodeEscapesCannotManufactureCallsOrDisplaceTheirPhysicalColumns() {
        String unicode="\\"+"u";
        String hidden="/* "+unicode+"002a/ // */ "+LINE;
        assertThat(check(hidden,occurrence())).isEmpty();
        assertThat(check(hidden.replace(unicode,unicode+"uu"),occurrence())).isEmpty();
        String text="String s=\""+unicode+"003c\"; "+LINE;
        assertThat(check(text,occurrence())).containsExactly(new Token(0,4,text.indexOf("pay")+1));
        String shifted="String s=\"🎯"+unicode+"003c\"; "+LINE;
        assertThat(check(shifted,occurrence())).containsExactly(new Token(0,4,shifted.codePointCount(0,shifted.indexOf("pay"))+1));
        String comment="// "+unicode+"000a "+LINE;
        assertThat(check(comment,occurrence())).isEmpty();
        String escapedName=source(LINE).replace("run()",unicode+"0072un()");
        assertThat(provider.methodLine(caller(),escapedName)).isZero();
        assertThat(provider.methodLine(caller(),source(text))).isEqualTo(3);
    }

    @Test void nestedConstructionDoesNotBorrowEnclosingProof() {
        String constructor="class Nested { Nested() { api.pay(); } }";
        String initializer="Object o=new Object(){ { api.pay(); } };";
        String field="Object o=new Object(){ Object f=api.pay(); };";
        assertThat(check(constructor,occurrence())).isEmpty();
        assertThat(check(initializer,occurrence())).isEmpty();
        assertThat(check(field,occurrence())).isEmpty();
        String outside=initializer+" "+LINE;
        assertThat(check(outside,occurrence())).isEmpty();
    }

    @Test void escapedDelimitersCannotSwapReceiverAtAnotherColumn() {
        String esc="\\"+"u";
        String raw="/* "+esc+"002a/ x.pay(); /* */ "+LINE;
        assertThat(check(raw,occurrence())).isEmpty();
        // The raw extractor rejects this multi-u literal, so there is no original proof to pair.
        assertThat(check("String v=\"" + esc + "uuu003c\"; "+LINE,occurrence())).isEmpty();
        String unchanged="String s=\""+esc+"003c\"; "+LINE;
        var providerForRead=provider.forRequest();
        var edge=edge(fields(),INFERRED,occurrence());
        assertThat(providerForRead.invocations(caller(),source(unchanged),target(),edge)).hasSize(1);
        assertThat(providerForRead.invocations(caller(),source(raw),target(),edge)).isEmpty();
        assertThat(providerForRead.invocations(caller(),source(LINE),target(),edge)).containsExactly(new Token(0,4,13));
        assertThat(providerForRead.invocations(caller(),source(unchanged),target(),edge)).hasSize(1);
    }

    @Test void unchangedLinesKeepPhysicalColumnsAfterAnEscapedSurrogatePair() {
        String esc="\\"+"u";
        String unicode=esc+"D800"+esc+"DF00";
        String text="package p;\nclass Run { // "+unicode.repeat(8)+"\n    void run() {\n"+LINE+"\n    }\n}\n";
        var verified=provider.forRequest();
        var proof=edge(fields(),INFERRED,occurrence());
        assertThat(verified.methodLine(caller(),text)).isEqualTo(3);
        assertThat(verified.invocations(caller(),text,target(),proof)).containsExactly(new Token(0,4,13));
        for(String prefix:List.of(esc+"003c",unicode,unicode.repeat(4),"\\"+esc+"003c",
                "α"+esc+"0041",esc+"0041"+esc+"0041")) {
            String line="String s=\""+prefix+"\"; "+LINE;
            String input=text.replace(LINE,line);
            int expected=line.codePointCount(0,line.indexOf("pay"))+1;
            assertThat(verified.methodLine(caller(),input)).as(prefix).isEqualTo(3);
            assertThat(verified.invocations(caller(),input,target(),proof)).as(prefix).containsExactly(new Token(0,4,expected));
        }
    }

    @Test void unicodeSourceChecksEveryPhysicalOffsetWithAndWithoutEscapes() {
        String escape="\\"+"u";
        for(String raw:List.of("hello","\\t","😃",escape+"003c","\\"+escape+"000a",escape+"uuu005D",
                escape+"D800"+escape+"DF00",escape+"0000")) {
            var line="  "+raw+"  pay();";
            var decoded=JavaUnicodeSource.translate(line);
            assertThat(decoded).doesNotContain("\n");
            assertThat(decoded).endsWith("  pay();");
            var map=JavaUnicodeSource.columns(line,decoded);
            int at=decoded.indexOf("pay");
            int physical=line.indexOf("pay");
            assertThat(map[at]).isEqualTo(physical);
            assertThat(map[at+1]).isEqualTo(physical+1);
            assertThat(map[at+2]).isEqualTo(physical+2);
            assertThat(map[0]).isZero();
            assertThat(map[1]).isEqualTo(1);
            assertThat(map[decoded.length()-1]).isEqualTo(line.length()-1);
        }
    }

    @Test void refuseUnreconcilableTextAndTranslatedPhysicalLineChanges() {
        String escape="\\"+"u";
        assertThat(JavaUnicodeSource.columns("word","sword")).isNull();
        assertThat(JavaUnicodeSource.columns("word","wor")).isNull();
        assertThat(JavaUnicodeSource.columns("word","words")).isNull();
        assertThat(JavaUnicodeSource.columns(escape+"0011","z")).isNull();
        assertThat(JavaUnicodeSource.columns(escape+"00","a")).isNull();
        assertThat(JavaUnicodeSource.columns("a"+escape+"u002a","a*")).containsExactly(0,1);
        assertThat(JavaDeclarationAnchor.parse(source("// "+escape+"000a "+LINE))).isNull();
        assertThat(JavaDeclarationAnchor.parse(source("// "+escape+"000D "+LINE))).isNull();
        assertThat(JavaDeclarationAnchor.parse(source("// "+escape+"000A "+LINE))).isNull();
        assertThat(JavaDeclarationAnchor.parse(source("// "+escape+"000d "+LINE))).isNull();
        assertThat(JavaDeclarationAnchor.parse(source("// "+escape+"005c "+LINE))).isNull();
        assertThat(provider.methodLine(caller(),source("String v=\""+escape+"003c\";"))).isEqualTo(3);
        assertThat(provider.methodLine(caller(),source("String v=;"))).isZero();
        assertThat(provider.methodLine(caller(),source("String v=\""+escape+"0022\";"))).isZero();
    }

    @Test void changedBindingsAndMalformedInputInvalidateTheWholeDeclaration() {
        String esc="\\"+"u";
        String mutate="/* "+esc+"002a/ Other api = new Other(); // */ Api api = new Api();";
        String changed=source(LINE).replace("class Run {","class Run { "+mutate);
        var verified=provider.forRequest();
        var proof=edge(fields(),INFERRED,occurrence());
        assertThat(verified.methodLine(caller(),changed)).isZero();
        assertThat(verified.invocations(caller(),changed,target(),proof)).isEmpty();
        assertThat(JavaDeclarationAnchor.line(ID,changed,3)).isZero();
        for(String bad:List.of(esc+"12",esc+"ZZZZ",esc+"u000G",esc+"u",esc+"006")) {
            String text=source(LINE+" // "+bad);
            assertThat(JavaDeclarationAnchor.parse(text)).as(bad).isNull();
            assertThat(verified.methodLine(caller(),text)).isZero();
            assertThat(verified.invocations(caller(),text,target(),proof)).isEmpty();
        }
        String changedLiteral=source(LINE+" int i="+esc+"0031;");
        assertThat(verified.methodLine(caller(),changedLiteral)).isZero();
        assertThat(verified.invocations(caller(),changedLiteral,target(),proof)).isEmpty();
        String escaped="String s=\""+esc+"003c\";";
        assertThat(check(escaped+LINE,occurrence())).hasSize(1);
        String a=source(LINE+" char x='"+esc+"0041';");
        assertThat(verified.methodLine(caller(),a)).isEqualTo(3);
        assertThat(verified.invocations(caller(),a,target(),proof)).containsExactly(new Token(0,4,13));
    }

    @Test void nestedCandidatesDoNotTransferToAnOuterCompetitor() {
        String nested="Object o=new Object(){ { api.pay(); } }; ";
        assertThat(check(nested+"other.pay();",occurrence())).isEmpty();
        assertThat(check(nested+LINE,occurrence())).isEmpty();
        assertThat(check(nested+"other.pay();",occurrence(),evidence(4,4,"other.pay()"))).isEmpty();
        assertThat(check("other.pay(); "+nested,occurrence())).isEmpty();
        assertThat(check("class N { N() { api.pay(); } } other.pay();",occurrence())).isEmpty();
    }
}
