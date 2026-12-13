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
 * Feature 151 — drives the REAL {@link IndexingCoordinator} + ServiceLoader plugin set over a SYNTHETIC
 * enterprise-shaped fixture, then invokes {@link RetrievalService#validateRefactoring} over the REAL persisted
 * snapshot: a method delete surfaces its callers + covering tests; a class delete surfaces the caller class;
 * the error/never-SAFE paths flow through the real service.
 */
class ValidateRefactoringServiceRuntimeTest {

    @TempDir
    Path projectRoot;

    private static final String SUBJECT_METHOD = "java.method:com.acme.OrderServiceImpl#save(Order)";
    private static final String SUBJECT_TYPE = "java.class:com.acme.OrderServiceImpl";
    private static final String CALLER = "java.method:com.acme.OrderController#create(Order)";

    private RetrievalService indexAndLoad() throws Exception {
        write("src/main/java/com/acme/Order.java",
                "package com.acme;\npublic class Order { public long id; }\n");
        write("src/main/java/com/acme/OrderDao.java",
                "package com.acme;\npublic class OrderDao { public void persist(Order o) { } }\n");
        write("src/main/java/com/acme/OrderServiceImpl.java",
                "package com.acme;\npublic class OrderServiceImpl {\n"
                        + "  private final OrderDao dao = new OrderDao();\n"
                        + "  public void save(Order o) { dao.persist(o); }\n}\n");
        write("src/main/java/com/acme/OrderController.java",
                "package com.acme;\npublic class OrderController {\n"
                        + "  private final OrderServiceImpl service = new OrderServiceImpl();\n"
                        + "  public void create(Order o) { service.save(o); }\n}\n");
        write("src/test/java/com/acme/OrderServiceImplTest.java",
                "package com.acme;\nimport org.junit.jupiter.api.Test;\n"
                        + "class OrderServiceImplTest {\n"
                        + "  @Test void save() { new OrderServiceImpl().save(new Order()); }\n}\n");
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);
        return service;
    }

    @Test
    void methodDeleteSurfacesCallersAsReviewFindingsViaTheRealService() throws Exception {
        RetrievalService service = indexAndLoad();

        ValidationResult result = service.validateRefactoring(SUBJECT_METHOD, "delete", null, null, null, true);

        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_OK);
        assertThat(result.subject().id()).isEqualTo(SUBJECT_METHOD);
        List<Finding> callers = result.findings().stream()
                .filter(f -> f.domain().equals(Domains.JAVA_CALLER)).toList();
        assertThat(callers).extracting(Finding::dependentId).contains(CALLER);
        assertThat(callers).allSatisfy(f -> assertThat(f.severity()).isEqualTo(Severity.REVIEW));
        // method-level tests are BREAKING per the matrix.
        assertThat(result.findings()).filteredOn(f -> f.domain().equals(Domains.JUNIT_CALLER))
                .allSatisfy(f -> assertThat(f.severity()).isEqualTo(Severity.BREAKING));
    }

    @Test
    void classDeleteSurfacesCallerClassThroughTheRealService() throws Exception {
        RetrievalService service = indexAndLoad();
        ValidationResult result = service.validateRefactoring(SUBJECT_TYPE, "delete", null, null, null, true);
        assertThat(result.status()).isEqualTo(ValidationResult.STATUS_OK);
        // OrderController calls OrderServiceImpl.save → a class-targeted/caller finding surfaces.
        assertThat(result.findings()).isNotEmpty();
        assertThat(result.uncheckedDomains()).contains("reflection", "mybatis.mapper.not-present-in-index");
    }

    @Test
    void unsupportedKindUnknownIdAndUnsupportedChangeTypeNeverSafeThroughTheRealService() throws Exception {
        RetrievalService service = indexAndLoad();

        ValidationResult field = service.validateRefactoring("java.field:com.acme.Order#id", "delete",
                null, null, null, true);
        assertThat(field.status()).isEqualTo(ValidationResult.STATUS_UNSUPPORTED_KIND);
        assertThat(field.safe()).isFalse();

        // Unknown SUBJECT on a PRESENT index → subject_not_found (feature 235 FR-003b:
        // distinct from the true null-snapshot not_indexed, avoiding a "run index" loop trap).
        ValidationResult unknown = service.validateRefactoring("java.class:com.acme.Absent", "delete",
                null, null, null, true);
        assertThat(unknown.status()).isEqualTo(ValidationResult.STATUS_SUBJECT_NOT_FOUND);

        ValidationResult badChange = service.validateRefactoring(SUBJECT_TYPE, "signature-change",
                null, null, null, true);
        assertThat(badChange.status()).isEqualTo(ValidationResult.STATUS_UNSUPPORTED_CHANGE_TYPE);

        ValidationResult unknownChange = service.validateRefactoring(SUBJECT_TYPE, "frobnicate",
                null, null, null, true);
        assertThat(unknownChange.status()).isEqualTo(ValidationResult.STATUS_UNSUPPORTED_CHANGE_TYPE);
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
