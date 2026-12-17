package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.plugin.ServiceSyntax.Wiring;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class ServiceMappingTest {
    final Wiring wiring=new SpringBeansRetrievalPlugin();
    @Test void qualifiedNamesOnly() {
        String prefix="org.springframework.";
        assertThat(wiring.marker(prefix+"context.annotation.Primary")).contains("Primary");
        assertThat(wiring.marker(prefix+"context.annotation.Profile")).contains("Profile");
        assertThat(wiring.marker(prefix+"beans.factory.annotation.Qualifier")).contains("Qualifier");
        assertThat(wiring.marker(prefix+"boot.autoconfigure.condition.ConditionalOnProperty")).contains("ConditionalOnProperty");
        assertThat(wiring.marker("Profile")).isEmpty();
        assertThat(wiring.marker("other.Profile")).isEmpty();
        assertThat(wiring.marker("Profile(Secret)")).isEmpty();
        assertThat(wiring.marker(prefix+"context.annotation.PrimaryTest")).isEmpty();
        assertThat(wiring.marker(prefix+"context.annotation.Qualifier")).isEmpty();
        assertThat(wiring.marker(prefix+"context.annotation.Conditional")).isEmpty();
        assertThat(wiring.marker(prefix+"beans.factory.annotation.Autowired")).isEmpty();
    }
}
