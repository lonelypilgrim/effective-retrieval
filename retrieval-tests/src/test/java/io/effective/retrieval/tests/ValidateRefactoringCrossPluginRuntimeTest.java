package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.validate.Finding;
import io.effective.retrieval.core.runtime.validate.Severity;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import io.effective.retrieval.core.runtime.validate.ValidationResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 151 gate-4 #1 (4b-#1) — the ONE real-extractor cross-plugin hardening test. It drives the REAL
 * {@link IndexingCoordinator} + the full ServiceLoader plugin set over a tiny multi-framework fixture, then
 * invokes {@link RetrievalService#validateRefactoring} over the REAL persisted snapshot, asserting that the
 * read model surfaces findings at the EXTRACTOR-emitted confidence for two framework domains the openmrs-core
 * corpus does NOT carry:
 *
 * <ul>
 *   <li><b>MyBatis</b> {@code class.implements_statement} — the mapper namespace matches a Java class FQN,
 *       so the mybatis plugin emits an EXACT {@code java.class → mybatis.statement} link; a class delete
 *       surfaces it as a BREAKING {@code mybatis.mapper} finding at EXACT confidence.</li>
 *   <li><b>Struts</b> {@code bean.backs_action} via the INFERRED tier-2 by-name fallback — the action's
 *       {@code name} matches a Spring bean id while its {@code type} matches NO bean className, so the struts
 *       plugin emits an INFERRED {@code struts.action → spring.bean} link; a bean delete surfaces it as a
 *       BREAKING {@code struts.action} finding carrying the extractor's INFERRED confidence.</li>
 * </ul>
 *
 * <p>This closes the gate-4 review gap: the in-repo {@code InMemoryGraphSnapshot} fixtures pin the read-model
 * traversal directions, but only a real cross-plugin index proves the extractor-emitted link shapes
 * (direction + confidence) match what the read model reads.
 */
class ValidateRefactoringCrossPluginRuntimeTest {

    @TempDir
    Path projectRoot;

    private RetrievalService indexAndLoad() throws Exception {
        // MyBatis: a Java CLASS whose FQN == the mapper namespace, so class.implements_statement resolves EXACT
        // (the extractor matches the namespace against java.class ids, ArtifactIds.javaClass(namespace)).
        write("src/main/java/com/acme/DocumentDao.java",
                "package com.acme;\npublic class DocumentDao { }\n");
        write("src/main/resources/mappers/DocumentMapper.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\" "
                        + "\"http://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n"
                        + "<mapper namespace=\"com.acme.DocumentDao\">\n"
                        + "  <select id=\"all\" resultType=\"java.util.Map\">SELECT id FROM DOCUMENT</select>\n"
                        + "</mapper>\n");

        // Spring + Struts: a bean id "documentHandler" whose class is com.acme.DocumentService; the Struts
        // action's TYPE (com.acme.LegacyAction) matches NO bean className, but its NAME ("documentHandler")
        // matches the bean id — forcing the INFERRED tier-2 by-name fallback (NOT the EXACT className tier).
        write("src/main/java/com/acme/DocumentService.java",
                "package com.acme;\npublic class DocumentService { public void handle() { } }\n");
        write("src/main/resources/applicationContext.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<beans xmlns=\"http://www.springframework.org/schema/beans\"\n"
                        + "       xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"\n"
                        + "       xsi:schemaLocation=\"http://www.springframework.org/schema/beans "
                        + "http://www.springframework.org/schema/beans/spring-beans.xsd\">\n"
                        + "  <bean id=\"documentHandler\" class=\"com.acme.DocumentService\"/>\n"
                        + "</beans>\n");
        write("src/main/resources/struts-config.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<!DOCTYPE struts-config PUBLIC "
                        + "\"-//Apache Software Foundation//DTD Struts Configuration 1.2//EN\" "
                        + "\"http://struts.apache.org/dtds/struts-config_1_2.dtd\">\n"
                        + "<struts-config>\n"
                        + "  <action-mappings>\n"
                        + "    <action path=\"/doc\" type=\"com.acme.LegacyAction\" name=\"documentHandler\"/>\n"
                        + "  </action-mappings>\n"
                        + "</struts-config>\n");

        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);
        return service;
    }

    @Test
    void mybatisClassImplementsStatementSurfacesAtExactConfidenceViaTheRealIndex() throws Exception {
        RetrievalService service = indexAndLoad();

        ValidationResult result = service.validateRefactoring("java.class:com.acme.DocumentDao", "delete",
                null, null, null, true);

        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_OK);
        List<Finding> mybatis = result.findings().stream()
                .filter(f -> f.domain().equals(Domains.MYBATIS_MAPPER)).toList();
        assertThat(mybatis).as("real mybatis class.implements_statement finding").isNotEmpty();
        assertThat(mybatis).allSatisfy(f -> {
            assertThat(f.severity()).isEqualTo(Severity.BREAKING);
            assertThat(f.confidence()).isEqualTo("EXACT");
            assertThat(f.linkType()).isEqualTo("class.implements_statement");
            assertThat(f.dependentId()).startsWith("mybatis.statement:com.acme.DocumentDao");
        });
        // A domain that produced a finding is CHECKED, not advisory not-present-in-index.
        assertThat(result.uncheckedDomains()).doesNotContain("mybatis.mapper.not-present-in-index");
    }

    @Test
    void strutsByNameInferredBeanBacksActionSurfacesAtInferredConfidenceViaTheRealIndex() throws Exception {
        RetrievalService service = indexAndLoad();

        ValidationResult result = service.validateRefactoring("spring.bean:documentHandler", "delete",
                null, null, null, true);

        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_OK);
        List<Finding> struts = result.findings().stream()
                .filter(f -> f.domain().equals(Domains.STRUTS_ACTION)).toList();
        assertThat(struts).as("real struts INFERRED bean.backs_action finding").isNotEmpty();
        assertThat(struts).allSatisfy(f -> {
            assertThat(f.severity()).isEqualTo(Severity.BREAKING);
            // The struts tier-2 by-name fallback emits INFERRED — the read model carries it through verbatim.
            assertThat(f.confidence()).isEqualTo("INFERRED");
            assertThat(f.linkType()).isEqualTo("bean.backs_action");
            // The struts action id is struts.action:<relativePath>:<line> (path/line addressed).
            assertThat(f.dependentId()).startsWith("struts.action:").contains("struts-config.xml");
        });
        assertThat(result.uncheckedDomains()).doesNotContain("struts.action.not-present-in-index");
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
