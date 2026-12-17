package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.plugin.*;
import io.effective.retrieval.core.api.model.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EmbeddingDocumentsTest {
    static final String KIND="java.method",OWNER="fixture",FILE="a/Api.java",Q="p.Api#read()";
    static final String ID=KIND+":"+Q;
    static final String SOURCE="class Api {\n    void read(){\n        return;\n    }\n}\n";
    final ReferenceTree tree=new ReferenceTree("g","secret",Map.of(FILE,SOURCE));
    record Provider(String owner,String kind,String declared) implements RetrievalPlugin,EmbeddingProjection {
        public PluginDescriptor descriptor() {
            return new PluginDescriptor(owner,"0.1.0",List.of(),List.of(),List.of(declared),
                    List.of(),List.of(),List.of(),List.of(),List.of());
        }
        public Optional<EmbeddingProjection> embedding(){return Optional.of(this);}
        public String revision(){return "revision";}
        public String prepare(Artifact a,String body,String generation) {
            assertThat(generation).isEqualTo("g");
            return body;
        }
    }
    final Provider plugin=new Provider(OWNER,KIND,KIND);
    final EmbeddingDocuments provider=EmbeddingDocuments.select(List.of(plugin),KIND);
    Evidence e(String owner,String path,int start,int end) {
        return new Evidence(owner,path,start,end,"private","reason",Confidence.EXACT,EvidencePrecision.EXACT_RANGE);
    }
    final Evidence proof=e(OWNER,FILE,2,4);
    Artifact row(String id,String owner,String q,String file,Evidence... evidence) {
        return new Artifact(id,KIND,"root","read",q,"private","private",file,Map.of("token","private"),
                owner,"artifacts-1",List.of(evidence));
    }
    Artifact row(Evidence... evidence) {return row(ID,OWNER,Q,FILE,evidence);}
    final Artifact method=row(proof);
    EmbeddingDocuments.Inventory project(Artifact... rows) {
        return provider.project(tree,List.of(rows),Set.of(ID));
    }
    @Test void onePreparationPerUniqueMethod() {
        var inventory=project(method);
        assertThat(inventory.excluded()).isEmpty();
        assertThat(inventory.documents()).hasSize(1);
        var item=inventory.documents().getFirst();
        assertThat(item.id()).isEqualTo(ID);
        assertThat(item.path()).isEqualTo(FILE);
        assertThat(item.start()).isEqualTo(2);
        assertThat(item.end()).isEqualTo(4);
        assertThat(item.text()).isEqualTo("    void read(){\n        return;\n    }");
        assertThat(item.text()).doesNotContain("private","class Api","token");
        assertThat(item.toString()).doesNotContain(FILE,ID,"return;");
        assertThat(inventory.toString()).doesNotContain(FILE,ID,"return;");
        assertThat(provider.owner()).isEqualTo(OWNER);
        assertThat(provider.projection()).isSameAs(plugin);
        assertThat(project(row(proof,proof))).isEqualTo(inventory);
        assertThat(project(row(proof,e(OWNER,FILE,2,3))).documents()).isEmpty();
        assertThat(project(row(proof,e(OWNER,FILE,2,3))).excluded()).containsExactly(ID);
        assertThat(project(row(e(OWNER,FILE,3,3))).documents().getFirst().text()).isEqualTo("        return;");
        assertThat(project(row(e(OWNER,FILE,1,6))).documents().getFirst().text()).isEqualTo(SOURCE);
    }
    @Test void rejectConflictingClaimsAndUnexpectedOwners() {
        var wrongKind=new Provider(OWNER,"other.kind",KIND);
        var wrongOwner=new Provider("other",KIND,KIND);
        var undeclared=new Provider(OWNER,KIND,"other.kind");
        assertThrows(IllegalArgumentException.class,()->EmbeddingDocuments.select(List.of(),KIND));
        assertThrows(IllegalArgumentException.class,()->EmbeddingDocuments.select(List.of(plugin),"other.kind"));
        assertThrows(IllegalArgumentException.class,()->EmbeddingDocuments.select(List.of(undeclared),KIND));
        assertThrows(IllegalArgumentException.class,()->EmbeddingDocuments.select(List.of(plugin,plugin),KIND));
        assertThrows(IllegalArgumentException.class,()->EmbeddingDocuments.select(List.of(plugin,wrongOwner),KIND));
        assertThrows(IllegalArgumentException.class,()->EmbeddingDocuments.select(List.of(wrongOwner,plugin),KIND));
        assertThat(EmbeddingDocuments.select(List.of(wrongKind,plugin),KIND)).isEqualTo(provider);
        assertThrows(IllegalArgumentException.class,()->project(row(ID,"other",Q,FILE,proof)));
        assertThrows(IllegalArgumentException.class,()->project(row(ID,OWNER,Q+"2",FILE,proof)));
        assertThrows(IllegalArgumentException.class,()->project(row(ID,OWNER,Q,"other.java",proof)));
        assertThrows(IllegalArgumentException.class,()->project(row(e("other",FILE,2,4))));
        assertThrows(IllegalArgumentException.class,()->project(row(e(OWNER,"b.java",2,4))));
        assertThrows(IllegalArgumentException.class,()->project(row(e(OWNER,FILE,1,7))));
        assertThrows(IllegalArgumentException.class,()->project(row(proof,e(OWNER,FILE,2,9))));
        assertThrows(IllegalArgumentException.class,()->project());
        assertThrows(IllegalArgumentException.class,()->project(method,method));
        assertThrows(IllegalArgumentException.class,()->provider.project(tree,List.of(method),Set.of()));
        assertThrows(IllegalArgumentException.class,()->provider.project(tree,List.of(method),Set.of(ID,ID+"2")));
        assertThrows(IllegalArgumentException.class,()->provider.project(tree,List.of(method),Set.of(ID+"2")));
    }
    @Test void overloadOrderAndCoordinates() {
        String q="p.Api#read(int)";
        var other=row(KIND+":"+q,OWNER,q,FILE,e(OWNER,FILE,3,4));
        var ids=Set.of(ID,other.id());
        var rows=List.of(other,method);
        var a=provider.project(tree,rows,ids);
        var b=provider.project(tree,rows.reversed(),ids);
        assertThat(a).isEqualTo(b);
        assertThat(a.documents()).hasSize(2);
        assertThat(a.documents().getFirst().id()).isEqualTo(ID);
        assertThat(a.documents().getLast().id()).isEqualTo(other.id());
        assertThat(a.documents().getLast().start()).isEqualTo(3);
        assertThat(a.documents().getLast().text()).isEqualTo("        return;\n    }");
        assertThat(a.excluded()).isEmpty();
        assertThrows(UnsupportedOperationException.class,()->a.documents().clear());
        assertThrows(UnsupportedOperationException.class,()->a.excluded().add("x"));
        assertThrows(IllegalArgumentException.class,()->provider.project(tree,List.of(method,other),Set.of(ID)));
    }

    @Test void conflictingRangesCannotConcealInvalidMetadataAmongValidRows() {
        String q="p.Api#read(int)";
        var other=row(KIND+":"+q,OWNER,q,FILE,proof,e(OWNER,FILE,3,4));
        var checked=new ArrayList<String>();
        var projection=new EmbeddingProjection() {
            public String kind() {return KIND;}
            public String revision() {return "proof";}
            public String prepare(Artifact a,String body,String generation) {
                checked.add(a.id());
                if(!a.id().equals(ID)) throw new IllegalArgumentException("wrong generation");
                return body;
            }
        };
        var strict=new EmbeddingDocuments(OWNER,projection);
        assertThrows(IllegalArgumentException.class,()->strict.project(tree,List.of(method,other),Set.of(ID,other.id())));
        assertThat(checked).containsExactly(ID,other.id());
        checked.clear();
        assertThrows(IllegalArgumentException.class,()->strict.project(tree,List.of(other,method),Set.of(ID,other.id())));
        assertThat(checked).containsExactly(other.id());
    }
    @Test void distinguishClaimCapFromDuplicates() {
        var ids=new HashSet<String>();
        for(int i=0;i<20000;i++) IncomingEvidence.View.claim(ids,KIND+":"+i);
        assertThat(ids).hasSize(20000);
        assertThrows(IllegalArgumentException.class,()->IncomingEvidence.View.claim(ids,KIND+":0"));
        assertThat(ids).hasSize(20000);
        var fail=assertThrows(LocalEmbeddings.Failure.class,()->IncomingEvidence.View.claim(ids,KIND+":20000"));
        assertThat(fail.getMessage()).isEqualTo("input_limit");
        assertThat(fail.getCause()).isNull();
    }
}
