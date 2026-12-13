package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.plugin.IndexingAbort;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.sf.jsqlparser.parser.CCJSqlParser;
import net.sf.jsqlparser.parser.CCJSqlParserConstants;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.parser.Node;
import net.sf.jsqlparser.parser.ParseException;
import net.sf.jsqlparser.parser.TokenMgrException;
import net.sf.jsqlparser.statement.Statement;

/** Keeps a non-cooperative parser from publishing results or consuming another worker slot. */
final class MyBatisParserWorker {
    static final MyBatisParserWorker SHARED = new MyBatisParserWorker(Duration.ofSeconds(10),
            MyBatisParserWorker::parseStatement);

    private final Semaphore slots = new Semaphore(2, true);
    private final Duration watchdog;
    private final ParseOperation operation;

    MyBatisParserWorker(Duration watchdog, ParseOperation operation) {
        this.watchdog = watchdog;
        this.operation = operation;
    }

    Parsed parse(String sql, String statementId, Evidence origin) {
        requireActive(statementId, origin);
        try {
            if (!slots.tryAcquire(watchdog.toNanos(), TimeUnit.NANOSECONDS)) {
                throw abort("worker_unavailable", statementId, origin);
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw abort("cancelled", statementId, origin);
        }

        CCJSqlParser parser;
        CompletableFuture<Parsed> task = new CompletableFuture<>();
        Thread worker;
        try {
            parser = CCJSqlParserUtil.newParser(sql)
                    .withAllowComplexParsing(false)
                    .withSquareBracketQuotation(true)
                    .withErrorRecovery(false)
                    .withUnsupportedStatements(false);
            worker = Thread.ofPlatform().daemon().name("er-mybatis-sql-parser").start(() -> {
                try {
                    task.complete(parseAndRelease(parser));
                } catch (Throwable failure) {
                    task.completeExceptionally(failure);
                }
            });
        } catch (RuntimeException failure) {
            slots.release();
            throw abort("parser_infrastructure", statementId, origin);
        }

        try {
            Parsed parsed = task.get(watchdog.toNanos(), TimeUnit.NANOSECONDS);
            requireActive(statementId, origin);
            if (parsed == null) {
                throw abort("parser_infrastructure", statementId, origin);
            }
            return parsed;
        } catch (TimeoutException failure) {
            parser.interrupted = true;
            worker.interrupt();
            throw abort("watchdog", statementId, origin);
        } catch (InterruptedException failure) {
            parser.interrupted = true;
            worker.interrupt();
            Thread.currentThread().interrupt();
            throw abort("cancelled", statementId, origin);
        } catch (CancellationException failure) {
            throw abort("cancelled", statementId, origin);
        } catch (ExecutionException failure) {
            requireActive(statementId, origin);
            switch (failure.getCause()) {
                case IndexingAbort abort -> throw abort;
                case ParseException ignored -> throw new InputFailure("parse_error");
                case TokenMgrException ignored -> throw new InputFailure("parse_error");
                case NumberFormatException ignored -> throw new InputFailure("parse_error");
                case InputFailure inputFailure -> throw inputFailure;
                case InterruptedException ignored -> throw abort("cancelled", statementId, origin);
                case CancellationException ignored -> throw abort("cancelled", statementId, origin);
                default -> throw abort("parser_infrastructure", statementId, origin);
            }
        }
    }

    private Parsed parseAndRelease(CCJSqlParser parser) throws Exception {
        try {
            return operation.parse(parser);
        } finally {
            slots.release();
        }
    }

    static void requireActive(String statementId, Evidence origin) {
        if (Thread.currentThread().isInterrupted()) {
            throw abort("cancelled", statementId, origin);
        }
    }

    static Parsed parseStatement(CCJSqlParser parser) throws ParseException {
        Statement statement = parser.Statement();
        if (statement == null || parser.getNextToken().kind != CCJSqlParserConstants.EOF) {
            throw new InputFailure("unsupported_sql");
        }
        return new Parsed(statement, parser.getASTRoot());
    }

    private static IndexingAbort abort(String reason, String statementId, Evidence origin) {
        String path = origin == null ? null : bounded(origin.sourcePath());
        String id = bounded(statementId);
        List<Evidence> evidence = origin == null ? List.of() : List.of(new Evidence("mybatis", path,
                origin.lineStart(), origin.lineEnd(), null, "Mapper declaration", Confidence.EXACT,
                origin.precision()));
        String action = switch (reason) {
            case "worker_unavailable" ->
                    "Retry after other indexing attempts finish. If parser workers are stuck, exclude the offending "
                            + "mapper file through the project profile, restart ER, and retry.";
            case "watchdog" ->
                    "Retry indexing or exclude the affected mapper file through the project profile.";
            default -> "Retry indexing.";
        };
        return new IndexingAbort(new Diagnostic("mybatis.sql_analysis_aborted", DiagnosticSeverity.ERROR,
                "MyBatis SQL analysis stopped the indexing attempt.", id == null ? List.of() : List.of(id),
                path, evidence, action, "pending", "mybatis", Map.of("reason", reason)));
    }

    private static String bounded(String text) {
        return text == null || text.length() <= 512 ? text : text.substring(0, 512);
    }

    @FunctionalInterface
    interface ParseOperation {
        Parsed parse(CCJSqlParser parser) throws Exception;
    }

    record Parsed(Statement statement, Node root) {
    }

    static final class InputFailure extends RuntimeException {
        InputFailure(String reason) {
            super(reason);
        }
    }
}
