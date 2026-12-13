package io.effective.retrieval.cli;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;

public final class CliEntrypointFixture {
    private CliEntrypointFixture() {
    }

    public static CapturingFacade facade() {
        return new CapturingFacade();
    }

    public static final class CapturingFacade extends RetrievalCliFacade {
        String query;
        String kind;
        String module;
        String cursor;
        Path projectRoot;
        RetrievalControls controls;
        int searchCalls;
        int statusCalls;
        int indexCalls;
        RetrievalStatus status = new RetrievalStatus("artifacts-1", "graph-1", "fresh", List.of());

        public CapturingFacade() {
            super(new RetrievalService());
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchForAgent(
                String query,
                String kindFilter,
                String moduleFilter,
                RetrievalControls controls
        ) {
            this.query = query;
            this.kind = kindFilter;
            this.module = moduleFilter;
            this.controls = controls;
            this.searchCalls++;
            return response();
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchForAgent(
                String query,
                String kindFilter,
                String moduleFilter,
                RetrievalControls controls,
                String cursor
        ) {
            this.cursor = cursor;
            return searchForAgent(query, kindFilter, moduleFilter, controls);
        }

        @Override
        public RetrievalStatus status() {
            this.statusCalls++;
            return status;
        }

        // Feature 174 (Fix 1): the CLI index command now routes through index(Path, boolean force); override
        // the 2-arg method so the capture works for both the plain and --force routes (and records force).
        boolean indexForced;

        @Override
        public RetrievalStatus index(Path projectRoot, boolean force) {
            this.projectRoot = projectRoot;
            this.indexForced = force;
            this.indexCalls++;
            return new RetrievalStatus("artifacts-indexed", "graph-indexed", "fresh", List.of());
        }

        private AgentNavigationResponse<RankedResult> response() {
            RankedResult result = new RankedResult("java.class:OrderService", "java.class:OrderService",
                    "OrderService", "example.OrderService", MatchPhase.EXACT, 1, 1.0,
                    List.of("qualifiedName"), "src/OrderService.java:L1-L20", true,
                    "Exact artifact match", Confidence.EXACT);
            return new AgentNavigationResponse<>("generation-1", List.of(result), "1 ranked result(s)",
                    List.of(result.artifactId()), false, 512, null, List.of(),
                    ResponseConfidenceCalculator.fromRankedResults(List.of(result)));
        }
    }
}
