package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.mcp.AsyncIndexReleaseFixture;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 350 (TQ-007.12, RC-003) — MCP↔CLI parity for a JAX-RS route, over a REAL index.
 *
 * <p>This is the strongest test in the feature: it writes a source tree, indexes it through both
 * facades, and compares what each returns. Everything in between is real — plugin discovery through
 * {@code ServiceLoader}, the needle gate, the qualification model, minting, link extraction,
 * {@code entrypointKinds()} registration and the boundary read model. A defect anywhere in that
 * chain shows up here and in no unit test.
 */
class JaxrsMcpCliParityTest {

    @TempDir
    Path projectRoot;

    private void write(String relativePath, String content) throws Exception {
        Path file = projectRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private void writeFixture() throws Exception {
        write("src/main/java/com/x/AccountResource.java", """
                package com.x;

                import jakarta.ws.rs.GET;
                import jakarta.ws.rs.Path;

                @Path("/accounts")
                public class AccountResource {
                    @GET
                    @Path("/{id}")
                    public String getAccount(String id) {
                        return new AccountService().find(id);
                    }
                }
                """);
        write("src/main/java/com/x/AccountService.java", """
                package com.x;

                public class AccountService {
                    public String find(String id) {
                        return id;
                    }
                }
                """);
    }

    @Test
    @DisplayName("TQ-007.12 — MCP and CLI return the same trace for the same JAX-RS route")
    void mcpAndCliReturnTheSameJaxrsRouteTrace() throws Exception {
        writeFixture();
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        cli.index(projectRoot);
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        io.effective.retrieval.core.api.model.RetrievalStatus submitted = mcp.indexProject(projectRoot);
        // Feature 358 (ROADMAP #222, FR-002): indexProject is ASYNC -- it submits to a daemon
        // pool and returns. Without this release the job keeps writing
        // <projectRoot>/.effective-retrieval while JUnit deletes the @TempDir, which surfaces as
        // "Failed to close extension context" against an unrelated test class.
        AsyncIndexReleaseFixture.awaitTerminal(mcp, projectRoot, submitted.jobId());

        EntrypointTraceResult cliTrace = cli.traceFromEntrypoint("/accounts/{id}", null,
                RetrievalControls.defaults(), null);
        EntrypointTraceResult mcpTrace = mcp.traceFromEntrypoint("/accounts/{id}", null,
                RetrievalControls.defaults(), null);

        String endpointId = "jaxrs.endpoint:com.x.AccountResource#getAccount(String)";
        EntrypointCandidate cliRoute = cliTrace.candidates().stream()
                .filter(c -> c.artifactId().equals(endpointId)).findFirst().orElseThrow(() ->
                        new AssertionError("CLI returned no jaxrs.endpoint candidate for /accounts/{id}; "
                                + "candidates were " + cliTrace.candidates()));
        EntrypointCandidate mcpRoute = mcpTrace.candidates().stream()
                .filter(c -> c.artifactId().equals(endpointId)).findFirst().orElseThrow();

        // The handler resolves over the plugin-OWNED bridge on both surfaces — end to end, from a
        // real source file through a real index.
        assertThat(mcpRoute.handler().artifactId()).isEqualTo(cliRoute.handler().artifactId())
                .isEqualTo("java.method:com.x.AccountResource#getAccount(String)");
        assertThat(mcpRoute.handler().linkType()).isEqualTo(cliRoute.handler().linkType())
                .isEqualTo("jaxrs.endpoint.handled_by");
        assertThat(cliRoute.httpMethods()).containsExactly("GET");

        // RC-003: the FULL candidate set and diagnostic codes are equivalent across both facades.
        assertThat(mcpTrace.candidates().stream().map(EntrypointCandidate::artifactId).sorted().toList())
                .isEqualTo(cliTrace.candidates().stream().map(EntrypointCandidate::artifactId).sorted()
                        .toList());
        assertThat(mcpTrace.envelope().diagnostics().stream().map(Diagnostic::code).sorted().toList())
                .isEqualTo(cliTrace.envelope().diagnostics().stream().map(Diagnostic::code).sorted()
                        .toList());
    }

    @Test
    @DisplayName("end to end — the forward walk continues through `calls` from the handler method")
    void theForwardWalkContinuesThroughCallsFromTheHandlerMethod() throws Exception {
        writeFixture();
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        cli.index(projectRoot);

        EntrypointTraceResult trace = cli.traceFromEntrypoint("/accounts/{id}", null,
                RetrievalControls.defaults(), null);

        // This is the whole point of declaring a single-hop handler chain rather than SELF: the
        // outgoing edges live on the java.method, so the walk has to get THERE before it can
        // continue at all. It reaches the callee's TYPE here rather than its method — on this
        // minimal fixture `new AccountService().find(id)` resolves to a class-level edge — and that
        // is a call-resolution property, not this feature's. What this feature owns is that the walk
        // got past the endpoint into Java at all, which is exactly what an empty list would deny.
        assertThat(trace.downstreamCalls()).extracting(h -> h.artifactId())
                .contains("java.class:com.x.AccountService");
    }
}
