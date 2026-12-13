package io.effective.retrieval.mcp.render;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.EntityRepositoryMapper;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import io.effective.retrieval.core.runtime.trace.TraceHop;
import java.util.List;

/**
 * Feature 169 — renders {@link TableTraceResult} to markdown/plain (FR-017). Both sections always render
 * (each may be honestly empty WITH a diagnostic); every hop renders producer/source/confidence with
 * INFERRED/HEURISTIC marked advisory.
 */
public final class TraceFromTableRenderer {

    private final ResponseFormat format;

    public TraceFromTableRenderer(ResponseFormat format) {
        this.format = format == null ? ResponseFormat.MARKDOWN : format;
    }

    public String render(TableTraceResult result) {
        if (result == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        out.append("# trace_from_table — ").append(result.envelope().subject());
        out.append(" — freshness=").append(result.envelope().freshnessState()).append("\n\n");

        out.append("## Statement readers/writers (")
                .append(result.statementReadersWriters().size()).append(")\n");
        if (result.statementReadersWriters().isEmpty()) {
            out.append("- (honestly empty)\n");
        }
        for (StatementReaderWriter row : result.statementReadersWriters()) {
            out.append("- [").append(row.access()).append("] ").append(hop(row.statement())).append('\n');
            if (row.mapperType() != null) {
                out.append("    mapper: ").append(hop(row.mapperType()))
                        .append(omitted(row.omittedMapperTypes(), "mapper type(s)")).append('\n');
            }
        }
        out.append('\n');

        out.append("## Entity/repository mappers (")
                .append(result.entityRepositoryMappers().size()).append(")\n");
        if (result.entityRepositoryMappers().isEmpty()) {
            out.append("- (honestly empty)\n");
        }
        for (EntityRepositoryMapper row : result.entityRepositoryMappers()) {
            out.append("- ").append(hop(row.entity())).append('\n');
            if (row.repository() != null) {
                out.append("    repository: ").append(hop(row.repository()))
                        .append(omitted(row.omittedRepositories(), "repository(ies)")).append('\n');
            }
        }
        out.append('\n');

        out.append("## Tests (").append(result.tests().size()).append(")\n");
        if (result.tests().isEmpty()) {
            out.append("- (best-effort; honestly empty)\n");
        }
        for (TraceHop hop : result.tests()) {
            out.append("- ").append(hop(hop)).append('\n');
        }
        out.append('\n');

        diagnostics(out, result.envelope().diagnostics());
        cursor(out, result.envelope().continuation() == null ? null
                : result.envelope().continuation().cursor());
        return out.toString();
    }

    private String hop(TraceHop hop) {
        StringBuilder b = new StringBuilder();
        b.append(hop.artifactId());
        if (hop.linkType() != null) {
            b.append(" via [").append(hop.linkType()).append(']');
        }
        b.append(" (").append(hop.confidence());
        if (hop.advisory()) {
            b.append(", advisory");
        }
        b.append(", producer=").append(hop.producer());
        if (hop.sourcePath() != null && !hop.sourcePath().isBlank()) {
            b.append(", ").append(hop.sourcePath());
            if (hop.sourceLine() != null) {
                b.append(':').append(hop.sourceLine());
            }
        }
        b.append(')');
        return b.toString();
    }

    /** Feature 447 (GPH-16): the listed association is one of several; empty when it is the only one. */
    private static String omitted(int count, String noun) {
        return count > 0 ? " (+" + count + " more " + noun + " not listed)" : "";
    }

    private void diagnostics(StringBuilder out, List<Diagnostic> diagnostics) {
        if (diagnostics.isEmpty()) {
            return;
        }
        out.append("## Diagnostics\n");
        for (Diagnostic d : diagnostics) {
            out.append("- ").append(d.code()).append(": ").append(d.message()).append('\n');
        }
        out.append('\n');
    }

    private void cursor(StringBuilder out, String cursor) {
        if (cursor != null && !cursor.isBlank()) {
            String hint = format == ResponseFormat.PLAIN ? "Next:" : "💡 Next:";
            out.append(hint).append(" continue with cursor=").append(cursor).append('\n');
        }
    }
}
