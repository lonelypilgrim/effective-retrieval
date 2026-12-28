package io.effective.retrieval.plugin.spring;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.List;
import org.junit.jupiter.api.Test;

class ServiceChangeTest {
    private final SpringBeansRetrievalPlugin plugin=new SpringBeansRetrievalPlugin();

    @Test void onlyResolvedMvcMethodMappings() {
        io.effective.retrieval.core.api.plugin.ServiceSyntax.Mapping mapping=plugin;
        String mvc="org.springframework.web.bind.annotation.";
        for(String name:List.of("RequestMapping","GetMapping","PostMapping","DeleteMapping","PutMapping","PatchMapping")) {
            assertThat(mapping.supports(mvc+name)).as(name).isTrue();
            assertThat(mapping.supports(name)).isFalse();
            assertThat(mapping.supports("other."+name)).isFalse();
        }
        for(String extra:List.of("RestController","ExceptionHandler","GetMapping.Other","HeadMapping","getMapping","")) {
            assertThat(mapping.supports(mvc+extra)).as(extra).isFalse();
        }
    }
}
