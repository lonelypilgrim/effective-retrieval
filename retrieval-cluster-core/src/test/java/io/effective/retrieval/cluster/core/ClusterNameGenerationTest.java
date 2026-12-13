package io.effective.retrieval.cluster.core;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ClusterNameGenerationTest {

    private final ClusterNameGenerator generator = new ClusterNameGenerator();

    // Test 1: Struts URL → name derived from URL
    @Test
    void strutsActionUrlProducesNameFromUrl() {
        List<String> entrypointIds = List.of("struts.action:/orders/approve");
        Map<String, String> kinds = Map.of("struts.action:/orders/approve", "struts.action");

        String name = generator.generate(entrypointIds, kinds);

        assertNotNull(name);
        assertFalse(name.isBlank(), "Name should not be blank");
        assertEquals("Orders Approve", name);
    }

    // Test 2: No Struts, has FTL template → name from template
    @Test
    void ftlTemplateProducesNameFromFilename() {
        List<String> entrypointIds = List.of("ftl.template:customer-search.ftl");
        Map<String, String> kinds = Map.of("ftl.template:customer-search.ftl", "ftl.template");

        String name = generator.generate(entrypointIds, kinds);

        assertNotNull(name);
        assertFalse(name.isBlank(), "Name should not be blank");
        assertEquals("Customer Search", name);
    }

    // Test 3: No Struts, no template, has spring.bean service → name from bean
    @Test
    void springBeanProducesNameFromBeanName() {
        List<String> entrypointIds = List.of("spring.bean:invoiceService");
        Map<String, String> kinds = Map.of("spring.bean:invoiceService", "spring.bean");

        String name = generator.generate(entrypointIds, kinds);

        assertNotNull(name);
        assertFalse(name.isBlank(), "Name should not be blank");
        assertEquals("InvoiceService", name);
    }

    // Test 4: No anchors → name not null/blank (falls back)
    @Test
    void javaClassFallbackProducesNonBlankName() {
        List<String> entrypointIds = List.of("java.class:com.example.SomeClass");
        Map<String, String> kinds = Map.of("java.class:com.example.SomeClass", "java.class");

        String name = generator.generate(entrypointIds, kinds);

        assertNotNull(name);
        assertFalse(name.isBlank(), "Name should not be blank for java.class fallback");
        assertEquals("SomeClass", name);
    }
}
