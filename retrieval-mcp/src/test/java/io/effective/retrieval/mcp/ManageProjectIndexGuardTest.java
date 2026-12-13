package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.SnapshotTestFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 194 (US1 on the MCP surface; enumeration items 6/7/16): synchronous structured refusal
 * through the REAL {@code manage_project_index} handler, the T5/Q2 no-residue probe (refusal →
 * inspect = NOT_INDEXED + no {@code .effective-retrieval} on disk, no success-shaped job state),
 * MCP+CLI refusal-code parity, the sync-ctor facade mode (refusal/WARN shape ONLY — plan-critique
 * IP-2: never assert forced-rebuild semantics there), the D4 terminal-state WARN ride, and the
 * preserved blank-root/force invalid_parameters envelopes.
 */
class ManageProjectIndexGuardTest {

    @TempDir
    Path tempDir;

    // ---------------------------------------------------------------
    // Real-handler refusals (gateway seam) + no-residue probe (T5/Q2)
    // ---------------------------------------------------------------

    @Test
    @SuppressWarnings("unchecked")
    void reindexOnANonExistentRootRefusesSynchronouslyThroughTheRealHandler() throws Exception {
        McpToolGateway gateway = gateway();
        Path missing = tempDir.resolve("no-such");

        Map<String, Object> payload = (Map<String, Object>) gateway.invoke("manage_project_index",
                // async-index-release-exempt: the root does not exist. ProjectRootGuard.evaluate runs
                // SYNCHRONOUSLY before asyncCoordinator.submit and returns a Refusal with zero disk and
                // job-store residue, so no job is ever created and nothing can write into the @TempDir.
                Map.of("action", "reindex", "projectRoot", missing.toString()));
        McpEntrypointFixture.StatusMap status = new McpEntrypointFixture.StatusMap(payload);

        assertThat(status.freshness()).isEqualTo("FAILED");
        assertThat(status.state()).as("no ACCEPTED/RUNNING async shape").isNotIn("ACCEPTED", "RUNNING");
        assertThat(status.jobId()).as("no job was created").isNull();
        assertThat(diagnosticCodes(payload)).containsExactly(IndexDiagnosticCodes.ROOT_NOT_FOUND);
        assertThat(Files.exists(missing)).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void refusedRootLeavesNoJobStoreResidueAndNoWorkspaceOnDisk() throws Exception {
        // T5/Q2: refusal → immediate inspect on the SAME root → NOT_INDEXED (coordinator status
        // falls through to index.not_indexed), no SUCCEEDED residue, no .effective-retrieval.
        McpToolGateway gateway = gateway();
        Path empty = Files.createDirectories(tempDir.resolve("vacant"));
        TreeSet<String> before = listingOf(empty);

        Map<String, Object> refusal = (Map<String, Object>) gateway.invoke("manage_project_index",
                // async-index-release-exempt: this test EXISTS to assert that a refusal leaves no job-store
                // residue and no workspace on disk -- i.e. that no job was created. If a job were created the
                // test would fail on its own assertions long before the @TempDir mattered.
                Map.of("action", "reindex", "projectRoot", empty.toString()));
        assertThat(diagnosticCodes(refusal)).containsExactly(IndexDiagnosticCodes.ROOT_EMPTY_DIR);

        Map<String, Object> inspect = (Map<String, Object>) gateway.invoke("manage_project_index",
                Map.of("action", "inspect", "projectRoot", empty.toString()));
        McpEntrypointFixture.StatusMap inspected = new McpEntrypointFixture.StatusMap(inspect);
        assertThat(inspected.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(inspected.state()).isNotIn("ACCEPTED", "RUNNING", "SUCCEEDED");
        assertThat(listingOf(empty)).isEqualTo(before);
        assertThat(Files.exists(empty.resolve(".effective-retrieval"))).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void suspiciousAndFileRootsRefuseWithTheirExactCodesAndForceStaysInert() throws Exception {
        McpToolGateway gateway = gateway();
        Path flagDir = Files.createDirectories(tempDir.resolve("--project-root="));
        Files.writeString(flagDir.resolve("f.txt"), "x");
        Path file = Files.writeString(tempDir.resolve("plain.txt"), "x");

        Map<String, Object> suspicious = (Map<String, Object>) gateway.invoke("manage_project_index",
                // async-index-release-exempt: every root here is refused by ProjectRootGuard (suspicious path,
                // regular file) before submit, and the test asserts the exact refusal codes. No job is created,
                // and `force` is asserted inert precisely because it cannot bypass the guard.
                Map.of("action", "reindex", "projectRoot", flagDir.toString(), "force", true));
        assertThat(diagnosticCodes(suspicious)).containsExactly(IndexDiagnosticCodes.ROOT_SUSPICIOUS);

        // async-index-release-exempt: the root is a regular FILE, refused by ProjectRootGuard
        // before submit. The assertion below pins the exact refusal code; no job is created.
        Map<String, Object> notDir = (Map<String, Object>) gateway.invoke("manage_project_index",
                Map.of("action", "reindex", "projectRoot", file.toString(), "force", true));
        assertThat(diagnosticCodes(notDir)).containsExactly(IndexDiagnosticCodes.ROOT_NOT_FOUND);
    }

    // ---------------------------------------------------------------
    // D4 — guard WARNs ride the TERMINAL job state and later inspect
    // ---------------------------------------------------------------

    @Test
    @SuppressWarnings("unchecked")
    void forcedEmptyDirReindexSucceedsAndCarriesBothWarnsOnTheTerminalState() throws Exception {
        McpToolGateway gateway = gateway();
        Path empty = Files.createDirectories(tempDir.resolve("forced-empty"));

        gateway.invoke("manage_project_index",
                Map.of("action", "reindex", "projectRoot", empty.toString(), "force", true));

        long deadline = System.currentTimeMillis() + 30_000;
        Map<String, Object> inspect;
        McpEntrypointFixture.StatusMap inspected;
        do {
            Thread.sleep(50);
            inspect = (Map<String, Object>) gateway.invoke("manage_project_index",
                    Map.of("action", "inspect", "projectRoot", empty.toString(), "verbose", true));
            inspected = new McpEntrypointFixture.StatusMap(inspect);
        } while (!"FRESH".equals(inspected.freshness()) && System.currentTimeMillis() < deadline);

        assertThat(inspected.freshness()).isEqualTo("FRESH");
        assertThat(diagnosticCodes(inspect))
                .as("guard WARNs ride the terminal SUCCEEDED state (D4)")
                .containsSubsequence(IndexDiagnosticCodes.ROOT_EMPTY_DIR,
                        IndexDiagnosticCodes.ROOT_NO_PROJECT_MARKERS);
    }

    // (MCP+CLI parity — enumeration item 7 — lives in the CLI module's IndexGuardCliTest:
    // retrieval-cli depends on retrieval-mcp, not vice versa.)

    // ---------------------------------------------------------------
    // Sync-ctor facade mode (IP-2: refusal/WARN shape ONLY)
    // ---------------------------------------------------------------

    @Test
    void syncCtorFacadeModeRefusesIdenticallyBeforeAnyServiceCall() throws Exception {
        // IP-2: the sync branch drops `force` (pre-existing) — this test pins ONLY the
        // refusal shape, never forced-rebuild semantics.
        McpRetrievalFacade syncFacade = new McpRetrievalFacade(new RetrievalService());
        Path missing = tempDir.resolve("sync-missing");
        Path empty = Files.createDirectories(tempDir.resolve("sync-empty"));

        RetrievalStatus notFound = syncFacade.indexProject(missing);
        assertThat(notFound.freshness()).isEqualTo("FAILED");
        assertThat(notFound.diagnostics().getFirst().code())
                .isEqualTo(IndexDiagnosticCodes.ROOT_NOT_FOUND);

        RetrievalStatus emptyRefusal = syncFacade.indexProject(empty, false, 300);
        assertThat(emptyRefusal.freshness()).isEqualTo("FAILED");
        assertThat(emptyRefusal.diagnostics().getFirst().code())
                .isEqualTo(IndexDiagnosticCodes.ROOT_EMPTY_DIR);
        assertThat(Files.exists(empty.resolve(".effective-retrieval"))).isFalse();
    }

    // ---------------------------------------------------------------
    // Preserved existing surface checks (FR-002 blank-root pins)
    // ---------------------------------------------------------------

    @Test
    @SuppressWarnings("unchecked")
    void blankRootAndMisplacedForceKeepTheirInvalidParametersEnvelopesVerbatim() throws Exception {
        McpToolGateway gateway = gateway();

        Map<String, Object> blankRoot = (Map<String, Object>) gateway.invoke("manage_project_index",
                // async-index-release-exempt: a blank root and a misplaced `force` are rejected as
                // invalid_parameters by the handler before any coordinator call, so no job is created.
                Map.of("action", "reindex"));
        assertThat(blankRoot.get("error")).isEqualTo("invalid_parameters");
        assertThat(String.valueOf(blankRoot.get("message")))
                .isEqualTo("action=reindex requires projectRoot.");

        Map<String, Object> misplacedForce = (Map<String, Object>) gateway.invoke(
                "manage_project_index", Map.of("action", "inspect", "force", true));
        assertThat(misplacedForce.get("error")).isEqualTo("invalid_parameters");
        assertThat(String.valueOf(misplacedForce.get("message")))
                .isEqualTo("force is only valid with action=reindex.");
    }

    // ---------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------

    private static McpToolGateway gateway() throws Exception {
        return McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin())),
                true);
    }

    @SuppressWarnings("unchecked")
    private static List<String> diagnosticCodes(Map<String, Object> payload) {
        Object diagnostics = payload.get("diagnostics");
        if (diagnostics == null) {
            return List.of();
        }
        return ((List<Map<String, Object>>) diagnostics).stream()
                .map(d -> String.valueOf(d.get("code")))
                .toList();
    }

    private static TreeSet<String> listingOf(Path root) throws Exception {
        try (Stream<Path> walk = Files.walk(root)) {
            TreeSet<String> listing = new TreeSet<>();
            walk.forEach(p -> listing.add(root.relativize(p).toString()));
            return listing;
        }
    }

    // Diagnostic/DiagnosticSeverity imported for severity pins on the facade-level statuses.
    @Test
    void facadeRefusalDiagnosticIsASingleErrorEntry() {
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin())));
        // async-index-release-exempt: the root does not exist, and ProjectRootGuard.evaluate runs
        // SYNCHRONOUSLY before asyncCoordinator.submit -- a Refusal returns FAILED with zero disk
        // and job-store residue, so no job is ever created and nothing can write into tempDir.
        // Feature 358: the guard cannot tell statically that this root is refused at runtime.
        RetrievalStatus status = mcp.indexProject(tempDir.resolve("absent"), false, 300);
        assertThat(status.diagnostics()).hasSize(1);
        Diagnostic diagnostic = status.diagnostics().getFirst();
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.ERROR);
        assertThat(diagnostic.code()).isEqualTo(IndexDiagnosticCodes.ROOT_NOT_FOUND);
    }
}
