package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.recommendtests.Tier;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 086 (AC-012, FR-016) — drives the REAL {@link IndexingCoordinator} + ServiceLoader plugin set over
 * a SYNTHETIC enterprise-shaped fixture, then invokes {@code assembleFixContext} over the REAL persisted
 * snapshot. Asserts the assembled packet by EXACT ids: subject, callers (the controller method that calls the
 * subject), callees (the DAO method the subject calls), the covering test, and the likely-change files.
 */
class FixContextRuntimeTest {

    @TempDir
    Path projectRoot;

    private static final String SUBJECT = "java.method:com.acme.OrderServiceImpl#save(Order)";
    private static final String SUBJECT_TYPE = "java.class:com.acme.OrderServiceImpl";
    private static final String CALLER = "java.method:com.acme.OrderController#create(Order)";
    private static final String CALLEE = "java.method:com.acme.OrderDao#persist(Order)";

    private void writeFixture(boolean direct) throws Exception {
        write("src/main/java/com/acme/Order.java",
                "package com.acme;\npublic class Order { public long id; }\n");
        write("src/main/java/com/acme/OrderDao.java",
                "package com.acme;\npublic class OrderDao {\n"
                        + "  public void persist(Order o) { }\n}\n");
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
                        + "  @Test void save() { " + (direct ? "new OrderServiceImpl().save(new Order());" : "") + " }\n}\n");
    }

    private RetrievalService indexAndLoad(boolean direct) throws Exception {
        writeFixture(direct);
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        service.loadStoredIndex(projectRoot);
        return service;
    }

    @Test
    void assembleFixContextOverTheRealCoordinatorReportsExactChangeContext() throws Exception {
        RetrievalService service = indexAndLoad(true);

        FixContextPacket packet = service.assembleFixContext(SUBJECT);

        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        assertThat(packet.subject().id()).isEqualTo(SUBJECT);
        assertThat(packet.subject().name()).isEqualTo("save");
        assertThat(packet.subject().containingTypeId()).isEqualTo(SUBJECT_TYPE);
        assertThat(packet.subject().confidence()).isEqualTo("EXACT");

        // Caller: the controller method that calls save(Order).
        assertThat(packet.callers().neighbors()).extracting(Neighbor::targetId).contains(CALLER);
        // Callee: the DAO method save(Order) calls.
        assertThat(packet.callees().neighbors()).extracting(Neighbor::targetId).contains(CALLEE);

        // The direct invocation on a new receiver now provides method-level coverage.
        assertThat(packet.coverage()).isNull();
        assertThat(packet.testView()).isNotNull();
        assertThat(packet.testView().status()).isEqualTo("ok");
        assertThat(packet.testView().directEvidenceTests())
                .extracting(t -> t.testId()).contains("test.junit.method:com.acme.OrderServiceImplTest#save");
        assertThat(packet.testView().mandatoryTests()).singleElement().satisfies(test -> {
            assertThat(test.testId()).isEqualTo("test.junit.method:com.acme.OrderServiceImplTest#save");
            assertThat(test.tier()).isEqualTo(Tier.CALL_EVIDENCE);
        });
        assertThat(packet.testView().coverageGap()).isFalse();

        // likely-change files include the subject's own file + the callee's file (project-relative).
        assertThat(packet.likelyChangeFiles().paths())
                .contains("src/main/java/com/acme/OrderServiceImpl.java",
                        "src/main/java/com/acme/OrderDao.java");
        // do-not-touch files include the caller's file (changing the subject risks breaking it).
        assertThat(packet.doNotTouchFiles().paths())
                .contains("src/main/java/com/acme/OrderController.java");
    }

    @Test
    void matchingNamesAloneStillLeaveAMethodCoverageGap() throws Exception {
        FixContextPacket packet = indexAndLoad(false).assembleFixContext(SUBJECT);
        assertThat(packet.testView().status()).isEqualTo("ok");
        assertThat(packet.testView().directEvidenceTests()).extracting(t -> t.testId())
                .contains("test.junit.method:com.acme.OrderServiceImplTest#save");
        assertThat(packet.testView().mandatoryTests()).isEmpty();
        assertThat(packet.testView().coverageGap()).isTrue();
    }

    @Test
    void unsupportedKindAndNotIndexedFlowThroughTheRealService() throws Exception {
        RetrievalService service = indexAndLoad(true);

        // Feature 266: java.class now RESOLVES (a roll-up packet). A java.field subject is the still-unsupported
        // probe through the real service (v1 supports java.method + java.class).
        FixContextPacket unsupported = service.assembleFixContext("java.field:com.acme.Order#id");
        assertThat(unsupported.status()).isEqualTo(FixContextPacket.STATUS_UNSUPPORTED_KIND);
        assertThat(unsupported.recoveryHint()).contains("java.method");
        assertThat(unsupported.recoveryHint()).contains("java.class");

        // And the java.class subject now resolves to a well-formed (non-error) roll-up packet.
        FixContextPacket classRollup = service.assembleFixContext(SUBJECT_TYPE);
        assertThat(classRollup.status()).isEqualTo(FixContextPacket.STATUS_OK);
        assertThat(classRollup.subject().kind()).isEqualTo("java.class");

        // An unknown SUBJECT on a PRESENT index → subject_not_found envelope (feature 235 FR-003b:
        // distinct from the true null-snapshot not_indexed, avoiding a "run index" loop trap).
        FixContextPacket unknown = service.assembleFixContext("java.method:com.acme.Absent#nope()");
        assertThat(unknown.status()).isEqualTo(FixContextPacket.STATUS_SUBJECT_NOT_FOUND);
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
