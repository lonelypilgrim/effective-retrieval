package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult.EntrypointCandidate;
import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.Access;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.EntityRepositoryMapper;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import io.effective.retrieval.core.runtime.trace.TraceHop;
import io.effective.retrieval.core.runtime.trace.TraceResponseConfidence;
import io.effective.retrieval.core.runtime.trace.TraceResponseEnvelope;
import java.util.List;

/** Feature 169 — fixed trace read-models for the MCP tool/renderer contract tests. */
public final class TraceToolTestSupport {

    private TraceToolTestSupport() {
    }

    public static EntrypointTraceResult entrypointResult() {
        TraceHop handler = new TraceHop("java.method:UsersController.get", "java.method",
                "spring.endpoint.handled_by", "spring-mvc", "src/main/java/UsersController.java", 21, 28,
                "endpoint handled by method", Confidence.EXACT);
        TraceHop downstream = new TraceHop("java.method:UserService.find", "java.method", "calls",
                "java-calls", "src/main/java/UserService.java", 12, null, "calls", Confidence.EXACT);
        EntrypointCandidate candidate = new EntrypointCandidate("spring.endpoint:UsersController.get",
                "spring.endpoint", "/users/{id}", 1, "1 literal segment(s), 1 path-variable(s), 0 wildcard(s)",
                List.of("GET"), handler, null);
        Diagnostic diag = new Diagnostic("entrypoint.no_persistence_hop", DiagnosticSeverity.INFO,
                "No persistence hop reached from the entrypoint; use trace_from_table.", List.of(), null,
                List.of(), "Use trace_from_table.", "gen-1", "core-runtime");
        TraceResponseEnvelope envelope = new TraceResponseEnvelope("/users/{id}", 8, 20, null, false,
                TraceResponseConfidence.from(List.of(handler, downstream)), GenerationFreshnessState.CURRENT,
                List.of(diag), null);
        return new EntrypointTraceResult(envelope, List.of(candidate), List.of(downstream), List.of(),
                List.of());
    }

    public static TableTraceResult tableResult() {
        TraceHop statement = new TraceHop("mybatis.statement:OrderMapper.selectById", "mybatis.statement",
                "table.read_by", "sql-schema", "src/main/resources/OrderMapper.xml", 3, null, "reads table",
                Confidence.INFERRED);
        TraceHop mapper = new TraceHop("java.interface:OrderMapper", "java.interface",
                "class.implements_statement", "mybatis", "src/main/java/OrderMapper.java", 5, null,
                "implements statement", Confidence.EXACT);
        TraceHop entity = new TraceHop("jpa.entity:Order", "jpa.entity", "maps_to", "jpa-hibernate",
                "src/main/java/Order.java", 10, null, "maps to table", Confidence.EXACT);
        TraceHop repo = new TraceHop("springdata.repository:OrderRepository", "springdata.repository",
                "repository_for_entity", "spring-data-jpa", "src/main/java/OrderRepository.java", 4, null,
                "repository for entity", Confidence.EXACT);
        StatementReaderWriter reader = new StatementReaderWriter(statement, Access.READ, mapper);
        EntityRepositoryMapper mapperRow = new EntityRepositoryMapper(entity, repo);
        Diagnostic diag = new Diagnostic("table.no_covering_tests", DiagnosticSeverity.INFO,
                "No covering tests found (best-effort).", List.of(), null, List.of(),
                "Inspect the trace request.", "gen-1", "core-runtime");
        TraceResponseEnvelope envelope = new TraceResponseEnvelope("db.table:public.orders", 8, 20, null,
                false, TraceResponseConfidence.from(List.of(statement, mapper, entity, repo)),
                GenerationFreshnessState.CURRENT, List.of(diag), null);
        return new TableTraceResult(envelope, List.of(reader), List.of(mapperRow), List.of());
    }
}
