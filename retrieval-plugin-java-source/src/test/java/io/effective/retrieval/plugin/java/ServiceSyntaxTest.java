package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.*;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import io.effective.retrieval.core.api.plugin.ServiceSyntax;
import io.effective.retrieval.core.api.plugin.ServiceSyntax.*;

class ServiceSyntaxTest {
    final ServiceSyntax syntax=new JavaSourceRetrievalPlugin();
    final JavaInvocationTest fixture=new JavaInvocationTest();
    final Predicate<String> types=Set.of("java.interface:p.Api","java.class:p.Run")::contains;

    Optional<Member> body(String s) {
        return inspect("package p;\nclass Run { private Api api;\n void run(){\n"+s+"\n }\n}",types);
    }
    Optional<Member> inspect(String s,Predicate<String> present) {
        return syntax.inspect(fixture.caller(),s,present);
    }
    @Test void exactMemberAndReceiver() {
        var info=body(" api.pay();").orElseThrow();
        assertThat(info.signature()).isEmpty();
        assertThat(info.concrete()).isTrue();
        assertThat(info.annotations()).isEmpty();
        assertThat(info.uses()).containsExactly(new Use("api","p.Api",2,"pay",4,6,false));
        assertThat(body(" this.api.pay();").orElseThrow().uses()).containsExactly(new Use("api","p.Api",2,"pay",4,11,false));
        assertThat(body(" api.miss();").orElseThrow().uses()).containsExactly(new Use("api","p.Api",2,"miss",4,6,false));
        assertThat(body(" api.pay(); api.other();").orElseThrow().uses()).isNotEmpty().allMatch(Use::ambiguous);
        assertThat(body(" other.api.pay();").orElseThrow().uses()).isEmpty();
        assertThat(body(" api.pay().value();").orElseThrow().uses()).containsExactly(new Use("api","p.Api",2,"pay",4,6,false));
        assertThat(body(" api.pay(); // api.pay();").orElseThrow().uses()).hasSize(1);
        assertThat(body(" /* api.pay(); */").orElseThrow().uses()).isEmpty();
        assertThat(body(" String s=\"api.pay();\";").orElseThrow().uses()).isEmpty();
    }
    @Test void shadowAndNestedBodies() {
        for(String s:List.of("Api api=null; api.pay();",
                "if (x instanceof Api api) api.pay();",
                "for(Api api:all) api.pay();",
                "try(Api api=open()){api.pay();}",
                "try{}catch(Exception api){api.pay();}",
                "items.forEach(api->api.pay());",
                "Runnable r=()->api.pay();",
                "class Inner{void f(){api.pay();}}",
                "Object o=new Object(){void f(){api.pay();}};")) {
            assertThat(body(s).stream().flatMap(row->row.uses().stream())).as(s).isEmpty();
        }
    }
    @Test void requireUniqueProductionOwnerAndSupportedShape() {
        String input="package p;\nclass Run { Api api;\n void run(){\n api.pay();\n }\n}";
        assertThat(inspect(input,x->false).orElseThrow().uses()).isEmpty();
        assertThat(inspect(input,x->true).orElseThrow().uses()).isEmpty();
        assertThat(inspect(input.replace("p;","p; import vendor.*;"),types).orElseThrow().uses()).isEmpty();
        assertThat(inspect(input.replace("p;","p; import vendor.Api;"),types).orElseThrow().uses())
                .containsExactly(new Use("api","vendor.Api",2,"pay",4,6,false));
        assertThat(inspect(input.replace("Api api","Api<Foo> api"),types).orElseThrow().uses()).isEmpty();
        assertThat(inspect(input.replace("Api api","Api api,api"),types).orElseThrow().uses()).isEmpty();
        assertThat(inspect(input.replace("Run","Fake"),types)).isEmpty();
        assertThat(inspect(input.replace("run","other"),types)).isEmpty();
        assertThat(inspect(input.replace("class Run","class Run<T>"),types)).isEmpty();
        assertThat(inspect(input.replace("void run","<T> void run"),types)).isEmpty();
        assertThat(inspect(input.replace("void run","static void run"),types)).isEmpty();
        assertThat(inspect(input.replace("void run","private void run"),types)).isEmpty();
        assertThat(inspect(input.replace("class Run","abstract class Run"),types).orElseThrow().concrete()).isFalse();
        assertThat(inspect(input.replace("class Run","interface Run"),types).orElseThrow().concrete()).isFalse();
        assertThat(inspect(input.replace("api.pay();",";").replace("void run","void bar"),types)).isEmpty();
        assertThat(inspect(input.replace("run()","run(String s)"),types)).isEmpty();
        assertThat(inspect(input.replace("void run","\nvoid run"),types)).isEmpty();
        assertThat(inspect(input+" class Other {}",types)).isEmpty();
    }
    @Test void signatureResolution() {
        for(String type:List.of("int","String","Api","User")) {
            String source="package p;import other.User;\nclass Run {\n void run("+type+" arg){\n ;\n }\n}";
            var a=fixture.method("java.method:p.Run#run("+type+")","run","java-source","artifacts-1",
                    List.of(fixture.evidence(3,5,"run")));
            var info=syntax.inspect(a,source,types).orElseThrow();
            String qualified=Map.of("int","int","String","java.lang.String","Api","p.Api","User","other.User").get(type);
            assertThat(info.signature()).containsExactly(qualified);
            assertThat(syntax.inspect(a,source.replace("arg","arg2"),types)).isPresent();
            if(type.equals("String"))
                assertThat(syntax.inspect(a,source,id->id.equals("java.class:p.String"))).isEmpty();
            if(type.equals("Api"))
                assertThat(syntax.inspect(a,source,x->false)).isEmpty();
            if(type.equals("User"))
                assertThat(syntax.inspect(a,source.replace("p;","p;import x.User;"),types)).isEmpty();
        }
    }
    @Test void annotationNamesWithoutArguments() {
        String input="package p;import one.Profile;\n@Profile(\"arg\") @two.Other class Run {\n @Override void run(){\n ;\n }\n}";
        var info=inspect(input,types).orElseThrow();
        assertThat(info.annotations()).containsExactly(new Marker("one.Profile",2),new Marker("two.Other",2));
        assertThat(info.toString()).doesNotContain("arg","Override");
        assertThat(inspect(input.replace("import one.Profile;",""),types).orElseThrow().annotations())
                .containsExactly(new Marker("two.Other",2));
    }
    @Test void distinguishNestedReceiversOnSameLine() {
        var nested=body(" api.pay(convert(item));").orElseThrow();
        assertThat(nested.uses()).containsExactly(new Use("api","p.Api",2,"pay",4,6,false));
        var other=body(" consume(api.pay());").orElseThrow();
        assertThat(other.uses()).containsExactly(new Use("api","p.Api",2,"pay",4,14,false));
        var duplicate=body(" api.pay(api.pay());").orElseThrow();
        assertThat(duplicate.uses()).isNotEmpty().allMatch(Use::ambiguous);
        assertThat(body(" api.pay(); other.pay();").orElseThrow().uses()).isNotEmpty().allMatch(Use::ambiguous);
        assertThat(body(" api.pay(); api.pay();").orElseThrow().uses()).isNotEmpty().allMatch(Use::ambiguous);
        String two="package p;\nclass Run { Api api; Api second;\n void run(){\n api.pay(second.map());\n }\n}";
        var info=inspect(two,types).orElseThrow();
        assertThat(info.uses()).containsExactly(new Use("api","p.Api",2,"pay",4,6,false),
                new Use("second","p.Api",2,"map",4,17,false));
        assertThat(inspect(two.replace("second.map()","second.pay()"),types).orElseThrow().uses()).isNotEmpty().allMatch(Use::ambiguous);
        assertThat(inspect(two.replace("second.map()","second.pay()").replace("api.pay","api.a"),types)
                .orElseThrow().uses()).hasSize(2);
    }
    @Test void bareAndQualifiedFieldAccessWithAndWithoutShadows() {
        String text="package p;\nclass Run { Api api;\n void run(){\n  api.pay();\n  this.api.pay(); }\n}";
        var both=inspect(text,types).orElseThrow();
        assertThat(both.uses()).hasSize(2);
        assertThat(both.uses()).extracting(Use::field).containsOnly("api");
        assertThat(both.uses()).extracting(Use::line).containsExactly(4,5);
        assertThat(both.uses()).noneMatch(Use::ambiguous);
        String shadow=text.replace("  api.pay();","  Api api=null; api.pay();");
        var one=inspect(shadow,types).orElseThrow();
        assertThat(one.uses()).hasSize(1);
        assertThat(one.uses().getFirst().line()).isEqualTo(5);
        assertThat(one.uses().getFirst().ambiguous()).isFalse();
        var repeated=body("api.findAll(); api.count();").orElseThrow();
        assertThat(repeated.uses()).hasSize(2);
        assertThat(repeated.uses()).allMatch(Use::ambiguous);
        assertThat(repeated.uses()).extracting(Use::operation).containsExactly("findAll","count");
        assertThat(repeated.uses().getFirst().column()).isLessThan(repeated.uses().getLast().column());
    }
}
