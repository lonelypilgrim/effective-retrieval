package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.Path;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.ServiceSyntax;
import java.util.*;
import java.util.function.Predicate;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DispatchEvidenceProviderTest {
    @Test void legacyInvocationOnlyProviderCannotExplain(@TempDir Path root) throws Exception {
        var service=new ServiceChangeTest();
        service.root=root;
        service.setup();
        service.contract("Port");
        service.publish();
        var legacy=service.page();
        assertThat(legacy).containsEntry("status","no_sites");
        service.f.args.put("explainDispatch",true);
        service.refuses("evidence_unavailable");
        service.f.args.remove("explainDispatch");
        assertThat(service.page()).isEqualTo(legacy);
    }

    static class Syntax extends VerifiedEvidenceTest.Probe implements ServiceSyntax {
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("java-source","1",List.of(),List.of(),
                    List.of("java.method","java.interface","java.class","spring.endpoint"),
                    List.of("calls","implements","overrides"),List.of(),List.of(),List.of(),List.of());
        }
        public int methodLine(Artifact method,String source) {
            assertThat(source).contains("void save()");
            return 2;
        }
        public Optional<Member> inspect(Artifact method,String source,Predicate<String> exists) {
            throw new AssertionError("Cannot substitute receiver facts for a signature");
        }
        public Optional<Dispatch> dispatch() {
            return Optional.of(new Dispatch() {
                public boolean matches(Artifact method,String source,String port,Predicate<String> indexed) { return true; }
                public Optional<Receiver> receiver(Artifact method,String source,String port,String op,int line,int column,
                                                   Predicate<String> indexed) { throw new AssertionError("no sites"); }
            });
        }
    }

    static class Both extends Syntax implements ServiceSyntax.Wiring {
        public Optional<java.util.function.BiPredicate<String,String>> injection() { return Optional.of((a,b)->false); }
        public Optional<String> marker(String name) { return Optional.empty(); }
    }

    ServiceChangeTest setup(Path root,Syntax provider) throws Exception {
        var service=new ServiceChangeTest();
        service.root=root;
        service.setup();
        service.agent=service.f.agent(provider,service.f.base.refs);
        service.f.args.put("explainDispatch",true);
        return service;
    }

    @Test void javaOnlyCannotClaimEmptyEvidence(@TempDir Path root) throws Exception {
        var service=setup(root,new Syntax());
        service.publish();
        service.refuses("evidence_unavailable");
        service.f.args.remove("explainDispatch");
        assertThat(service.page()).containsEntry("roleCount",0);
    }

    Artifact type(ServiceChangeTest service,String name) {
        return service.f.methods.stream().filter(a->a.qualifiedName().equals("p."+name)).findFirst().orElseThrow();
    }

    @Test void rejectNoncanonicalMembershipsAndUnpublishedDeclarations(@TempDir Path root) throws Exception {
        var s=setup(root,new Both());
        s.contract("Port");
        var api=type(s,"Port");
        var owner=type(s,"A");
        var missing=s.declare("Missing","java.class",false);
        s.f.methods.remove(missing);
        s.declare("Inferred","java.class",false);
        s.declare("Forged","java.class",false);
        s.declare("Valid","java.class",false);
        s.declare("Bad","java.interface",false);
        s.declare("Weak","java.interface",false);
        for(String name:List.of("Missing","Inferred","Forged","Valid")) {
            var candidate=type(s,name);
            String id=candidate.id()+":implements:"+api.id();
            s.edge(name.equals("Forged")?"invented":id,candidate,api,"implements",
                    name.equals("Inferred")?Confidence.INFERRED:Confidence.EXACT,1);
        }
        s.edge("invented-api",owner,type(s,"Bad"),"implements",Confidence.EXACT,1);
        var weak=type(s,"Weak");
        s.edge(owner.id()+":implements:"+weak.id(),owner,weak,"implements",Confidence.INFERRED,1);
        s.publish();
        var result=s.page();
        assertThat(result).containsEntry("skippedInterfaceCount",2).containsEntry("skippedImplementationCount",3);
        assertThat(s.values(result,"contracts","override")).containsExactly("bridge-Port");
        assertThat(s.values(result,"contracts","alternatives")).containsExactly(List.of(Map.of(
                "id","java.method:p.Valid#save()","line",2,"path","Valid.java",
                "implementsEdge","java.class:p.Valid:implements:java.interface:p.Port")));
    }

    @ParameterizedTest @ValueSource(ints={10000,10001})
    void unrelatedAdjacenciesShareOneVisitBudget(int count,@TempDir Path root) throws Exception {
        var s=setup(root,new Both());
        s.contract("Port");
        var owner=type(s,"A");
        var api=type(s,"Port");
        for(int i=0;i<count;i++) {
            var node=i%2==0?owner:api;
            s.edge("edge"+i,node,node,"unrelated"+i,Confidence.EXACT,1);
        }
        s.publish();
        if (count==10000) {
            var result=s.page();
            assertThat(result).containsEntry("skippedInterfaceCount",0).containsEntry("skippedImplementationCount",0);
            assertThat(s.values(result,"contracts","alternatives")).containsExactly(List.of());
        } else s.refuses("evidence_unavailable");
    }

    @Test void oldWiringProviderWithoutNewCapabilityRefuses(@TempDir Path root) throws Exception {
        class Old extends Syntax implements ServiceSyntax.Wiring {
            public Optional<String> marker(String name) { return Optional.of(name); }
        }
        var s=setup(root,new Old());
        s.contract("Port");
        s.publish();
        s.refuses("evidence_unavailable");
        s.f.args.remove("explainDispatch");
        assertThat(s.values(s.page(),"contracts","id")).containsExactly("java.method:p.Port#save()");
    }

    @Test void methodAndOwnerPathMustAgree(@TempDir Path root) throws Exception {
        var s=setup(root,new Both());
        s.contract("Port");
        var api=type(s,"Port");
        var other=s.declare("Other","java.class",false);
        var candidate=type(s,"Other");
        s.f.methods.remove(other);
        s.add("java.method","save",other.qualifiedName(),"A.java",other.fields(),2);
        s.edge(candidate.id()+":implements:"+api.id(),candidate,api,"implements",Confidence.EXACT,1);
        s.publish();
        var result=s.page();
        assertThat(result).containsEntry("skippedImplementationCount",1);
        assertThat(s.values(result,"contracts","alternatives")).containsExactly(List.of());
    }
}
