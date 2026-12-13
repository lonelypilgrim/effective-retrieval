package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 316 (FR-011/FR-011a, SC-004): connect-time status must be readable WITHOUT binding the
 * active project and WITHOUT opening the Lucene/graph snapshot.
 *
 * <p>ROADMAP #93 recommended wiring the no-arg {@code indexStatus()} into {@code initialize}. That
 * overload calls {@code ensureAutoBound()}, which constructs a {@code RetrievalService} and calls
 * {@code loadStoredIndex(root)} — a full snapshot load — so following the row would pay a Lucene
 * load on every connect to a fresh (unbound) server.
 *
 * <p>The observable used here is the facade's constructed-service count: constructing a service is
 * the step {@code ensureAutoBound} takes immediately before loading, so a differential between the
 * two entrypoints pins the behaviour rather than the implementation.
 */
class ConnectTimeIndexStatusTest {

    private static McpRetrievalFacade facadeBoundTo(Path root) {
        McpRetrievalFacade facade =
                McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        facade.setAutoBindEnvForTest(root::toString);
        return facade;
    }

    /** A root that auto-bind would consider resolvable, so the two paths genuinely diverge. */
    private static Path resolvableRoot(Path tempDir) throws IOException {
        Files.createDirectories(tempDir.resolve(".effective-retrieval"));
        return tempDir;
    }

    @Test
    void connect_time_status_constructs_no_service_and_binds_nothing(@TempDir Path tempDir)
            throws IOException {
        McpRetrievalFacade facade = facadeBoundTo(resolvableRoot(tempDir));

        RetrievalStatus status = facade.connectTimeIndexStatus();

        assertThat(status).as("a connect-time read must produce a status, not an exception").isNotNull();
        assertThat(facade.boundServiceCountForTest())
                .as("SC-004: no RetrievalService constructed, therefore no snapshot load")
                .isZero();
        assertThat(facade.activeProjectRootForTest())
                .as("SC-004: saying hello must not bind the active project")
                .isNull();
    }

    @Test
    void the_auto_binding_entrypoint_does_construct_a_service_which_is_why_it_cannot_be_used(
            @TempDir Path tempDir) throws IOException {
        // The differential half. Without this, "connect-time constructs nothing" could be true
        // merely because the fixture is unbindable, and the test would prove nothing about the
        // difference between the two entrypoints.
        McpRetrievalFacade facade = facadeBoundTo(resolvableRoot(tempDir));

        facade.indexStatus();

        assertThat(facade.boundServiceCountForTest())
                .as("indexStatus() auto-binds: this is exactly why FR-011 forbids it at connect")
                .isPositive();
    }

    @Test
    void connect_time_status_with_no_resolvable_root_reports_unbound_rather_than_null() {
        // Contract behaviour 1. Returning null here would render class 1 ("state unavailable")
        // instead of class 2 ("NOT READY — no project is bound"), a materially less actionable
        // message: unavailable carries no remediation at all.
        McpRetrievalFacade facade =
                McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        facade.setAutoBindEnvForTest(() -> null);
        facade.setAutoBindCandidatesForTest(java.util.List::of);

        RetrievalStatus status = facade.connectTimeIndexStatus();

        assertThat(status).isNotNull();
        assertThat(status.projectRoot())
                .as("class 2 requires a blank root; a named root would render class 5 instead")
                .isNull();
        assertThat(AgentInstructions.classify(status))
                .as("exactly UNBOUND — accepting NOT_INDEXED here would false-green FR-011b, "
                        + "because only class 2 carries the 'right now' qualifier")
                .isEqualTo(AgentInstructions.StateClass.UNBOUND);
        String text = AgentInstructions.text(status);
        assertThat(text).contains(AgentInstructions.RIGHT_NOW);
        assertThat(text).contains(AgentInstructions.REMEDIATION);
        assertThat(text).doesNotContain(AgentInstructions.REMEDIATION_FORCE);
        assertThat(facade.boundServiceCountForTest()).isZero();
    }

    @Test
    void the_embedded_single_service_arm_also_binds_nothing() {
        // The asyncCoordinator == null arm takes a different path (currentService().status()), so
        // SC-004 must be proven there too rather than assumed from the coordinator-backed arm.
        McpRetrievalFacade embedded = new McpRetrievalFacade(
                new io.effective.retrieval.core.runtime.service.RetrievalService());

        RetrievalStatus status = embedded.connectTimeIndexStatus();

        assertThat(status).as("embedded mode still reports a status rather than throwing").isNotNull();
        assertThat(embedded.boundServiceCountForTest()).isZero();
        assertThat(embedded.activeProjectRootForTest()).isNull();
        assertThat(AgentInstructions.text(status)).isNotBlank();
    }

    @Test
    void the_production_facade_never_takes_the_embedded_arm() {
        // The embedded arm is only reachable through the public single-service constructor. If
        // withRuntimeFactory ever stopped wiring a coordinator, the connect path would silently
        // change shape, so the distinction is pinned rather than assumed.
        McpRetrievalFacade production =
                McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());

        assertThat(production.hasAsyncCoordinatorForTest())
                .as("the production connect path must use the manifest-derived composition")
                .isTrue();
    }

    @Test
    void a_resolvable_root_without_an_index_is_named_not_indexed_rather_than_reported_unbound(
            @TempDir Path tempDir) throws IOException {
        // Contract behaviour 2: the two are different messages. "Unbound" tells the agent no
        // project is selected; "NOT_INDEXED at <root>" tells it which root to index.
        McpRetrievalFacade facade = facadeBoundTo(resolvableRoot(tempDir));

        RetrievalStatus status = facade.connectTimeIndexStatus();

        assertThat(status).isNotNull();
        // NOT_READY alone proves nothing here: the unbound class emits it too, so a regression that
        // skipped root resolution entirely and always returned notIndexedStatus() would stay green
        // while violating FR-011a and telling the agent to index a generic `<project-root>` instead
        // of naming the one it resolved. The root itself is the assertion that has teeth.
        assertThat(status.projectRoot())
                .as("FR-011a: the root must be RESOLVED (without binding), not left blank")
                .isEqualTo(resolvableRoot(tempDir).toString());
        assertThat(AgentInstructions.classify(status))
                .isEqualTo(AgentInstructions.StateClass.NOT_INDEXED_STATE);
        String text = AgentInstructions.text(status);
        assertThat(text).contains(AgentInstructions.NOT_READY);
        assertThat(text).contains(tempDir.toString());
        assertThat(text).doesNotContain(AgentInstructions.RIGHT_NOW);
        assertThat(facade.boundServiceCountForTest()).isZero();
    }

    @Test
    void the_production_gateway_wires_the_connect_time_reader_and_not_the_auto_binding_one(
            @TempDir Path tempDir) throws IOException {
        // T033c. The facade tests above and the injected-supplier frame tests both stay green with
        // a WRONG wire; only driving the real gatewayForTier proves which method is attached.
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.localDefault();
        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(factory);
        facade.setAutoBindEnvForTest(resolvableRoot(tempDir)::toString);

        McpToolGateway gateway = McpServerMain.gatewayForTier(false, facade, factory);
        RetrievalStatus served = gateway.statusOrNull();

        assertThat(facade.boundServiceCountForTest())
                .as("SC-004 end-to-end: connect through the production gateway must not bind or load")
                .isZero();
        assertThat(AgentInstructions.text(served)).contains("get_code_fragment");
    }
}
