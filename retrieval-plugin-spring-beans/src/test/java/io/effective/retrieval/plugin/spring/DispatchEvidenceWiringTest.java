package io.effective.retrieval.plugin.spring;

import static org.assertj.core.api.Assertions.assertThat;
import io.effective.retrieval.core.api.plugin.ServiceSyntax.Wiring;
import org.junit.jupiter.api.Test;

class DispatchEvidenceWiringTest {
    final Wiring wiring=new SpringBeansRetrievalPlugin();
    @Test void exactMarkerAndLiteralAnnotationRequiredTogether() {
        var match=wiring.injection().orElseThrow();
        String base="org.springframework.beans.factory.annotation.";
        assertThat(match.test(base+"Autowired",base+"Qualifier")).isTrue();
        assertThat(match.test(base+"Qualifier",base+"Autowired")).isFalse();
        assertThat(match.test(base+"Autowired",base+"Autowired")).isFalse();
        assertThat(match.test(base+"Qualifier",base+"Qualifier")).isFalse();
        for(String name:java.util.List.of("Autowired","javax.inject.Inject","org.example.Autowired",
                base+"autowired",base+"Primary",base+"Autowired.Inner","")) {
            assertThat(match.test(name,base+"Qualifier")).as(name).isFalse();
        }
        for(String name:java.util.List.of("Qualifier","javax.inject.Named",base+"qualifier",
                "other.Qualifier",base+"Qualifier.Inner","")) {
            assertThat(match.test(base+"Autowired",name)).as(name).isFalse();
        }
        assertThat(wiring.marker(base+"Autowired")).isEmpty();
        assertThat(wiring.marker(base+"Qualifier")).contains("Qualifier");
        Wiring old=name->java.util.Optional.of(name);
        assertThat(old.injection()).isEmpty();
    }
}
