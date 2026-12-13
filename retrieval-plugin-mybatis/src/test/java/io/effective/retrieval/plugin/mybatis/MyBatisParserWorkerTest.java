package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.plugin.IndexingAbort;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class MyBatisParserWorkerTest {
    private static final String ID = "mybatis.statement:sample.Mapper.read";
    private static final String PATH = "src/main/resources/Mapper.xml";
    private static final Evidence ORIGIN =
            new Evidence("mybatis", PATH, 3, 7, "sensitive content", "mapper declaration", Confidence.EXACT,
                    EvidencePrecision.EXACT_RANGE);

    @Test
    void queryDepthRejectionUsesTheDeterministicRouteBeforeParserAdmission() {
        AtomicInteger admitted = new AtomicInteger();
        MyBatisSqlAnalyzer analyzer = new MyBatisSqlAnalyzer(new MyBatisParserWorker(Duration.ofSeconds(1), parser -> {
            admitted.incrementAndGet();
            return MyBatisParserWorker.parseStatement(parser);
        }));
        String sql = "select (".repeat(10) + "select id from sales.nested" + ") from sales.outer_source".repeat(10);

        var first = analyzer.analyze(sql, "select", ID, ORIGIN);
        var second = analyzer.analyze(sql, "select", ID, ORIGIN);

        assertThat(admitted).hasValue(0);
        assertThat(first).isEqualTo(second);
        assertThat(first.reasons()).containsExactly("primary_limit");
        assertThat(first.references()).singleElement().satisfies(reference -> {
            assertThat(reference.identity().id()).isEqualTo(MyBatisSqlAnalysisTest.qualified("SALES", "OUTER_SOURCE"));
            assertThat(reference.direction()).isEqualTo("reads");
            assertThat(reference.fallback()).isTrue();
        });
    }

    @Test
    void callerCancellationAbortsBeforeAdmissionAndKeepsTheInterrupt() {
        AtomicInteger admitted = new AtomicInteger();
        MyBatisSqlAnalyzer analyzer = new MyBatisSqlAnalyzer(new MyBatisParserWorker(Duration.ofSeconds(1), parser -> {
            admitted.incrementAndGet();
            return MyBatisParserWorker.parseStatement(parser);
        }));

        Thread.currentThread().interrupt();
        try {
            assertAbort(catchThrowableOfType(IndexingAbort.class,
                    () -> analyzer.analyze("select 1", "select", ID, ORIGIN)), "cancelled");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            assertThat(admitted).hasValue(0);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void inFlightCancellationInterruptsWorkerAndAbortsWithoutReturningPartialAnalysis() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        MyBatisSqlAnalyzer analyzer = new MyBatisSqlAnalyzer(new MyBatisParserWorker(Duration.ofSeconds(5), parser -> {
            entered.countDown();
            try {
                new CountDownLatch(1).await();
                throw new AssertionError("The latch is only released by cancellation");
            } catch (InterruptedException failure) {
                interrupted.countDown();
                throw failure;
            }
        }));
        FutureTask<IndexingAbort> invocation = new FutureTask<>(() -> {
            IndexingAbort aborted = catchThrowableOfType(IndexingAbort.class,
                    () -> analyzer.analyze("select * from sales.orders", "select", ID, ORIGIN));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            return aborted;
        });
        Thread caller = Thread.ofVirtual().start(invocation);

        try {
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            caller.interrupt();

            assertAbort(invocation.get(2, TimeUnit.SECONDS), "cancelled");
            assertThat(interrupted.await(2, TimeUnit.SECONDS)).isTrue();
        } finally {
            caller.interrupt();
        }
    }

    @Test
    void ordinaryConcurrentCallsWaitForASlotAndCompleteWithoutRetry() throws Exception {
        CountDownLatch occupied = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        var worker = new MyBatisParserWorker(Duration.ofSeconds(3), parser -> {
            occupied.countDown();
            release.await();
            return MyBatisParserWorker.parseStatement(parser);
        });

        try (var callers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var first = callers.submit(() -> worker.parse("select 1", ID, ORIGIN));
            var second = callers.submit(() -> worker.parse("select 2", ID, ORIGIN));
            try {
                assertThat(occupied.await(1, TimeUnit.SECONDS)).isTrue();
                var third = callers.submit(() -> worker.parse("select 3", ID, ORIGIN));
                assertThat(org.assertj.core.api.Assertions.catchThrowable(
                        () -> third.get(100, TimeUnit.MILLISECONDS)))
                        .isInstanceOf(java.util.concurrent.TimeoutException.class);

                release.countDown();

                assertThat(first.get(1, TimeUnit.SECONDS).statement().toString()).isEqualTo("SELECT 1");
                assertThat(second.get(1, TimeUnit.SECONDS).statement().toString()).isEqualTo("SELECT 2");
                assertThat(third.get(1, TimeUnit.SECONDS).statement().toString()).isEqualTo("SELECT 3");
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void watchdogHoldsBothSlotsUntilTasksExitAndRequiresProcessRestartAtExhaustion() throws Exception {
        CountDownLatch entered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger admitted = new AtomicInteger();
        MyBatisSqlAnalyzer analyzer = new MyBatisSqlAnalyzer(new MyBatisParserWorker(
                Duration.ofMillis(250), parser -> {
                    admitted.incrementAndGet();
                    entered.countDown();
                    awaitWithoutInterrupt(release);
                    return MyBatisParserWorker.parseStatement(parser);
                }));

        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                assertAbort(catchThrowableOfType(IndexingAbort.class,
                        () -> analyzer.analyze("select * from sales.orders", "select", ID, ORIGIN)), "watchdog");
            }
            assertThat(entered.await(1, TimeUnit.SECONDS)).isTrue();
            IndexingAbort exhausted = catchThrowableOfType(IndexingAbort.class,
                    () -> analyzer.analyze("select 1", "select", ID, ORIGIN));
            assertAbort(exhausted, "worker_unavailable");
            assertThat(exhausted.diagnostic().recommendedAction()).contains("restart");
            assertThat(admitted).hasValue(2);
        } finally {
            release.countDown();
        }
    }

    @Test
    void unexpectedWorkerExceptionCannotSelectRegexFallbackOrExposeSql() {
        MyBatisSqlAnalyzer analyzer = new MyBatisSqlAnalyzer(new MyBatisParserWorker(Duration.ofSeconds(1), parser -> {
            throw new IllegalStateException("raw secret SQL");
        }));

        IndexingAbort abort = catchThrowableOfType(IndexingAbort.class,
                () -> analyzer.analyze("select * from sales.orders", "select", ID, ORIGIN));

        assertAbort(abort, "parser_infrastructure");
        assertThat(abort.diagnostic().toString()).doesNotContain("raw secret SQL", "select * from sales.orders");
    }

    @Test
    void anExplicitInputFailureStillAllowsHeuristicEvidence() {
        MyBatisSqlAnalyzer analyzer = new MyBatisSqlAnalyzer(new MyBatisParserWorker(Duration.ofSeconds(1), parser -> {
            throw new MyBatisParserWorker.InputFailure("parse_error");
        }));

        var result = analyzer.analyze("select * from sales.orders", "select", ID, ORIGIN);

        assertThat(result.reasons()).containsExactly("parse_error");
        assertThat(result.fallbackAttempted()).isTrue();
        assertThat(result.references()).singleElement().satisfies(ref -> {
            assertThat(ref.identity().id()).isEqualTo(MyBatisSqlAnalysisTest.qualified("SALES", "ORDERS"));
            assertThat(ref.fallbackReason()).isEqualTo("parse_error");
        });
    }

    @Test
    void cancellationSignaledFromWorkerCannotBecomeARecoverableInputFailure() {
        MyBatisSqlAnalyzer analyzer = new MyBatisSqlAnalyzer(new MyBatisParserWorker(Duration.ofSeconds(1), parser -> {
            throw new java.util.concurrent.CancellationException();
        }));

        assertAbort(catchThrowableOfType(IndexingAbort.class,
                () -> analyzer.analyze("select * from sales.orders", "select", ID, ORIGIN)), "cancelled");
    }

    @ParameterizedTest(name = "{0} rejects before parser admission")
    @MethodSource("preflightLimits")
    void eachStructuralLimitIsCheckedBeforeSubmittingTheParser(String label, String sql) {
        AtomicInteger admitted = new AtomicInteger();
        MyBatisSqlAnalyzer analyzer = new MyBatisSqlAnalyzer(new MyBatisParserWorker(Duration.ofSeconds(1), parser -> {
            admitted.incrementAndGet();
            return MyBatisParserWorker.parseStatement(parser);
        }));

        var result = analyzer.analyze(sql, "select", ID, ORIGIN);

        assertThat(admitted).as(label).hasValue(0);
        assertThat(result.reasons()).containsExactly("primary_limit");
        assertThat(result.references()).allSatisfy(ref -> assertThat(ref.fallbackReason()).isEqualTo("primary_limit"));
    }

    private static Stream<Arguments> preflightLimits() {
        return Stream.of(
                Arguments.of("UTF-8 bytes", "select '" + "雪".repeat(21_850) + "' from sales.orders"),
                Arguments.of("token count", "select 1" + " + 1".repeat(2_100) + " from sales.orders"),
                Arguments.of("parenthesis depth", "select " + "(".repeat(33) + "1" + ")".repeat(33)),
                Arguments.of("case depth", "select " + "case when 1=1 then ".repeat(33) + "1" + " end".repeat(33)),
                Arguments.of("query blocks", "select " + "(select 1), ".repeat(24) + "1"),
                Arguments.of("explicit joins", "select * from sales.orders" + " join sales.accounts on 1=1".repeat(33)),
                Arguments.of("comma joins", "select * from sales.orders" + ", sales.accounts".repeat(33)),
                Arguments.of("set operators", "select 1" + " union all select 1".repeat(17)));
    }

    @Test
    void fallbackBudgetCountsRepeatedCandidatesAcrossShapes() {
        MyBatisSqlAnalyzer analyzer = new MyBatisSqlAnalyzer();
        var budget = new MyBatisSqlAnalyzer.Budget();
        String sql = "select * from sales.orders o"
                + IntStream.range(0, 31).mapToObj(i -> " join sales.orders t" + i + " on 1=1")
                        .collect(java.util.stream.Collectors.joining())
                + " where details is json object";

        for (int shape = 0; shape < 4; shape++) {
            var result = analyzer.analyze(sql, "select", ID, ORIGIN, budget);
            assertThat(result.reasons()).containsExactly("parse_error");
            assertThat(result.references()).hasSize(32).allSatisfy(reference -> {
                assertThat(reference.identity().id()).isEqualTo(MyBatisSqlAnalysisTest.qualified("SALES", "ORDERS"));
                assertThat(reference.fallbackReason()).isEqualTo("parse_error");
            });
        }
        var exhausted = analyzer.analyze(sql, "select", ID, ORIGIN, budget);
        assertThat(exhausted.references()).isEmpty();
        assertThat(exhausted.reasons()).containsExactly("parse_error", "primary_limit");
    }

    @Test
    void exceedingDistinctReferenceBudgetStopsBothRoutesWithoutLosingPreviouslyAdmittedFacts() {
        MyBatisSqlAnalyzer analyzer = new MyBatisSqlAnalyzer();
        var budget = new MyBatisSqlAnalyzer.Budget();
        for (int shape = 0; shape < 16; shape++) {
            final int start = shape * 32;
            String sql = "select * from source.t" + start
                    + IntStream.rangeClosed(start + 1, start + 31).mapToObj(i -> ", source.t" + i)
                            .collect(java.util.stream.Collectors.joining());
            var result = analyzer.analyze(sql, "select", ID, ORIGIN, budget);
            assertThat(result.reasons()).isEmpty();
            assertThat(result.references()).extracting(ref -> ref.identity().id())
                    .containsExactlyElementsOf(IntStream.range(start, start + 32)
                            .mapToObj(i -> MyBatisSqlAnalysisTest.qualified("SOURCE", "T" + i)).toList());
        }

        var duplicate = analyzer.analyze("select 1 from source.t0", "select", ID, ORIGIN, budget);
        assertThat(duplicate.reasons()).isEmpty();
        assertThat(duplicate.references()).extracting(ref -> ref.identity().id())
                .containsExactly(MyBatisSqlAnalysisTest.qualified("SOURCE", "T0"));

        var overflow = analyzer.analyze("select 1 from source.overflow", "select", ID, ORIGIN, budget);
        assertThat(overflow.reasons()).containsExactly("primary_limit");
        assertThat(overflow.references()).isEmpty();
        assertThat(overflow.fallbackAttempted()).isFalse();

        var after = analyzer.analyze("select 1 from source.t0 where details is json object", "select", ID, ORIGIN, budget);
        assertThat(after.references()).isEmpty();
        assertThat(after.reasons()).containsExactly("primary_limit");
        assertThat(after.fallbackAttempted()).isFalse();
    }

    private static void assertAbort(IndexingAbort abort, String reason) {
        assertThat(abort).isNotNull();
        assertThat(abort.diagnostic().code()).isEqualTo("mybatis.sql_analysis_aborted");
        assertThat(abort.diagnostic().severity()).isEqualTo(DiagnosticSeverity.ERROR);
        assertThat(abort.diagnostic().affectedArtifactIds()).containsExactly(ID);
        assertThat(abort.diagnostic().sourceLocation()).isEqualTo(PATH);
        assertThat(abort.diagnostic().details()).containsEntry("reason", reason);
        assertThat(abort.diagnostic().evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.sourcePath()).isEqualTo(PATH);
            assertThat(evidence.lineStart()).isEqualTo(3);
            assertThat(evidence.lineEnd()).isEqualTo(7);
            assertThat(evidence.snippet()).isNull();
        });
    }

    private static void awaitWithoutInterrupt(CountDownLatch latch) {
        while (latch.getCount() > 0) {
            try {
                latch.await();
            } catch (InterruptedException ignored) {
                // A deliberately non-cooperative parser holds the slot after Future.cancel(true).
            }
        }
    }
}
