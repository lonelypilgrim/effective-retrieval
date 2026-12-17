package io.effective.retrieval.plugin.jaxrs;

import java.util.*;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.EmbeddingProjection;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EmbeddingProjectionTest {
    final EmbeddingProjection projection=new JaxrsRetrievalPlugin().embedding().orElseThrow();
    Map<String,Object> facts(String verb,String method) {
        return new HashMap<>(Map.of("handlerType","demo.Invoices","handlerMethod",method,"inheritedFrom","",
                "urlPatterns",List.of("/invoices/{id}"),"httpMethods",List.of(verb),"private_marker","private"));
    }
    Artifact endpoint(String method, Map<String,Object> facts) {
        var e=new Evidence("jaxrs","Web.java",2,4,"private","reason",Confidence.EXACT,EvidencePrecision.EXACT_RANGE);
        String q="demo.Invoices#"+method+"()";
        return new Artifact("jaxrs.endpoint:"+q,"jaxrs.endpoint","root","private",q,"private","private","Web.java",
                facts,"jaxrs","g",List.of(e));
    }
    String prepare(Map<String,Object> fields) {
        return projection.prepare(endpoint("show",fields),"private_marker","g");
    }
    @Test void onlyWhitelistedFacts() {
        assertThat(projection.kind()).isEqualTo("jaxrs.endpoint");
        assertThat(projection.revision()).isEqualTo("endpoint-v1");
        var get=facts("GET","show");
        assertThat(prepare(get)).isEqualTo("GET /invoices/{id} demo.Invoices.show");
        var cancel=endpoint("cancel",facts("DELETE","cancel"));
        assertThat(projection.prepare(cancel,"private_marker","g")).isEqualTo("DELETE /invoices/{id} demo.Invoices.cancel");
        get.put("derivedHttpMethods",List.of("HEAD"));
        get.put("auth","private");
        assertThat(prepare(get)).doesNotContain("private_marker","HEAD","private","Web.java","auth");
        get.put("httpMethods",List.of("GET","POST"));
        get.put("urlPatterns",List.of("/a","/b"));
        assertThat(prepare(get)).isEqualTo("GET POST /a /b demo.Invoices.show");
        assertThrows(IllegalArgumentException.class,()->projection.prepare(cancel,"body","other"));
    }
    @Test void rejectInheritedMalformedOrAmbiguousMetadata() {
        for(String key:List.of("httpMethods","urlPatterns")) {
            for(Object bad:List.of(1,true,"x",List.of(),List.of(""),List.of("x",false))) {
                var fields=facts("GET","show");
                fields.put(key,bad);
                assertThrows(IllegalArgumentException.class,()->prepare(fields));
            }
        }
        for(String field:List.of("handlerType","handlerMethod","inheritedFrom","httpMethods","urlPatterns")) {
            var bad=facts("GET","show");
            bad.remove(field);
            assertThrows(IllegalArgumentException.class,()->prepare(bad));
        }
        var inherited=facts("GET","show");
        inherited.put("inheritedFrom","other.Class");
        assertThrows(IllegalArgumentException.class,()->prepare(inherited));
        assertThrows(IllegalArgumentException.class,()->prepare(facts("GET","cancel")));
    }
}
