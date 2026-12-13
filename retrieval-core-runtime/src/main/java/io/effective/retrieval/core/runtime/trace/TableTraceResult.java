package io.effective.retrieval.core.runtime.trace;

import java.util.List;

/**
 * Feature 169 (Capability 2) — the composed {@code trace_from_table} read-model (data-model.md). Two
 * opposite-direction sections + a best-effort tests tail. Segment order for the cursor:
 * {@code statementReadersWriters → entityRepositoryMappers → tests}.
 *
 * @param envelope                the shared bounded/resumable container
 * @param statementReadersWriters MyBatis idiom, reached FORWARD via linksFrom(table); may be empty
 * @param entityRepositoryMappers JPA idiom, reached REVERSE via a fixed depth-2 linksTo(table) walk; may be empty
 * @param tests                   BEST-EFFORT covering tests for the reached subjects; often empty
 */
public record TableTraceResult(
        TraceResponseEnvelope envelope,
        List<StatementReaderWriter> statementReadersWriters,
        List<EntityRepositoryMapper> entityRepositoryMappers,
        List<TraceHop> tests
) {
    public TableTraceResult {
        statementReadersWriters = List.copyOf(statementReadersWriters == null ? List.of()
                : statementReadersWriters);
        entityRepositoryMappers = List.copyOf(entityRepositoryMappers == null ? List.of()
                : entityRepositoryMappers);
        tests = List.copyOf(tests == null ? List.of() : tests);
    }

    /** READ / WRITE access derived from the link type that reached the statement. */
    public enum Access { READ, WRITE }

    /**
     * A MyBatis statement reader/writer reached FORWARD from the table; {@code mapperType} is the mapper
     * java.class/java.interface reached via the reverse {@code class.implements_statement} hop (EXACT).
     * No statement→method hop exists (C2). Feature 447 (GPH-16): {@code mapperType} is the LOWEST-id
     * qualifying type; {@code omittedMapperTypes} counts the other distinct qualifying types not listed.
     */
    public record StatementReaderWriter(TraceHop statement, Access access, TraceHop mapperType,
                                        int omittedMapperTypes) {
        public StatementReaderWriter {
            if (omittedMapperTypes < 0) {
                throw new IllegalArgumentException("omittedMapperTypes must be >= 0: " + omittedMapperTypes);
            }
        }

        /** The pre-447 shape: no secondary mapper type omitted. */
        public StatementReaderWriter(TraceHop statement, Access access, TraceHop mapperType) {
            this(statement, access, mapperType, 0);
        }
    }

    /**
     * A JPA entity/repository mapper reached REVERSE from the table; {@code repository} is null when no
     * repository exists for the entity. Feature 447 (GPH-16): {@code repository} is the LOWEST-id qualifying
     * repository; {@code omittedRepositories} counts the other distinct qualifying repositories not listed.
     */
    public record EntityRepositoryMapper(TraceHop entity, TraceHop repository, int omittedRepositories) {
        public EntityRepositoryMapper {
            if (omittedRepositories < 0) {
                throw new IllegalArgumentException("omittedRepositories must be >= 0: " + omittedRepositories);
            }
        }

        /** The pre-447 shape: no secondary repository omitted. */
        public EntityRepositoryMapper(TraceHop entity, TraceHop repository) {
            this(entity, repository, 0);
        }
    }
}
