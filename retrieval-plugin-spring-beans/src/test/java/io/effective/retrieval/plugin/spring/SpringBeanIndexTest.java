package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SpringBeanIndexTest {
    @Test
    void resolvesBeansByExactJavaTypeAndQualifierAliasesWithoutChoosingDuplicates() {
        Artifact orderRepository = SpringLinkTestFixtures.springBean("spring.bean:orderRepository",
                "orderRepository", "com.acme.OrderRepository",
                Map.of("aliases", List.of("ordersDao")));
        Artifact cachedRepository = SpringLinkTestFixtures.springBean("spring.bean:cachedOrderRepository",
                "cachedOrderRepository", "com.acme.OrderRepository", Map.of());
        Artifact invoiceRepository = SpringLinkTestFixtures.springBean("spring.bean:invoiceRepository",
                "invoiceRepository", "com.acme.InvoiceRepository", Map.of());

        SpringBeanIndex index = SpringBeanIndex.from(List.of(
                orderRepository,
                cachedRepository,
                invoiceRepository,
                SpringLinkTestFixtures.javaClass("com.acme.OrderRepository"),
                SpringLinkTestFixtures.javaClass("com.acme.InvoiceRepository")));

        assertThat(index.resolveType("com.acme.InvoiceRepository").candidateIds())
                .containsExactly("spring.bean:invoiceRepository");
        assertThat(index.resolveType("com.acme.OrderRepository").candidateIds())
                .containsExactly("spring.bean:cachedOrderRepository", "spring.bean:orderRepository");
        assertThat(index.resolveQualifier("ordersDao").candidateIds()).containsExactly("spring.bean:orderRepository");
        assertThat(index.javaTargetFor(orderRepository).map(Artifact::id))
                .contains("java.class:com.acme.OrderRepository");
    }

    @Test
    void reportsAmbiguousQualifierWhenAliasAndCanonicalNameCollide() {
        Artifact canonical = SpringLinkTestFixtures.springBean("spring.bean:shared", "shared",
                "com.acme.Shared", Map.of());
        Artifact alias = SpringLinkTestFixtures.springBean("spring.bean:other", "other",
                "com.acme.Other", Map.of("aliases", List.of("shared")));

        SpringBeanIndex index = SpringBeanIndex.from(List.of(canonical, alias));

        assertThat(index.resolveQualifier("shared").candidateIds())
                .containsExactly("spring.bean:other", "spring.bean:shared");
        assertThat(index.resolveQualifier("missing").candidateIds()).isEmpty();
    }
}
