package io.effective.retrieval.core.api.testing;

import org.junit.platform.launcher.LauncherSession;
import org.junit.platform.launcher.LauncherSessionListener;

/**
 * ROADMAP #148 — forces Lucene's static initializers to run ONCE, single-threaded, before any test
 * class starts.
 *
 * <h2>The bug this exists to prevent</h2>
 *
 * Lucene's static-initializer graph contains a cycle:
 *
 * <pre>
 *   ConcurrentMergeScheduler.&lt;clinit&gt;  ->  TestSecrets.&lt;clinit&gt;  ->  needs IndexWriter initialized
 *   IndexWriter.&lt;clinit&gt;                                          ->  needs ConcurrentMergeScheduler
 * </pre>
 *
 * <p>A cycle is harmless on ONE thread — the JVM lets a thread re-enter a class it is already
 * initializing. It is a <b>deadlock</b> on two: thread A holds the {@code ConcurrentMergeScheduler}
 * initialization monitor and blocks waiting for {@code IndexWriter}; thread B holds
 * {@code IndexWriter}'s and blocks waiting for {@code ConcurrentMergeScheduler}'s. Neither can
 * proceed and neither can be interrupted — class-initialization monitors are not interruptible and
 * do not participate in {@code Thread.interrupt()}.
 *
 * <p>This build runs test <b>classes</b> concurrently
 * ({@code junit.jupiter.execution.parallel.mode.classes.default=concurrent}), so two test classes
 * entering Lucene from two different entry points at a cold JVM is exactly the two-thread case.
 *
 * <p><b>Observed 2026-08-12:</b> {@code retrieval-index-lucene}'s fork sat for 48 minutes with zero
 * output, 16 workers queued behind the two deadlocked threads, and would never have finished.
 * {@code jstack} reported <b>no</b> deadlock — it detects monitor deadlocks, not class-init cycles,
 * so the only visible symptom was silence.
 *
 * <h2>Why a listener, and why this one</h2>
 *
 * A {@link LauncherSessionListener} runs once per launcher session, on the launching thread, before
 * any engine is asked to execute anything. That is the only hook that is guaranteed to be
 * single-threaded and to precede the parallel executor.
 *
 * <p>Per-class static initializers on the production entry points were rejected: they would close
 * the race only for threads entering through <em>that</em> class, and the deadlock needs two
 * <em>different</em> entry points (the observed pair was {@code LuceneArtifactSearch.writer} and
 * {@code LuceneClusterIndex.index}). They would also put a test-only concern into production code.
 *
 * <h2>Reflection on purpose</h2>
 *
 * {@code retrieval-core-api} does not depend on Lucene, and must not: this module is the contract
 * layer. Loading by name keeps that boundary intact and makes the bootstrap a silent no-op in the
 * many modules whose tests never touch Lucene.
 */
public final class LuceneClassInitBootstrap implements LauncherSessionListener {

    /**
     * The cycle members, plus the two config classes every writer path constructs. Initializing
     * {@code IndexWriter} alone would pull the rest in transitively, but naming them is what makes
     * this list reviewable against a future Lucene upgrade that moves the cycle.
     */
    private static final String[] CLASSES = {
        "org.apache.lucene.index.IndexWriter",
        "org.apache.lucene.index.ConcurrentMergeScheduler",
        "org.apache.lucene.internal.tests.TestSecrets",
        "org.apache.lucene.index.LiveIndexWriterConfig",
        "org.apache.lucene.index.IndexWriterConfig",
    };

    /**
     * Whether the bootstrap actually ran in this JVM. The registration — a
     * {@code META-INF/services} file discovered by the JUnit Platform launcher — is the fragile
     * part of this fix, far more so than the four lines of loading below, so it is observable and
     * {@code LuceneClassInitBootstrapTest} asserts it.
     */
    private static volatile boolean executed;

    /** Class names that were absent (module has no Lucene) — empty when Lucene is on the path. */
    private static volatile int loadedCount;

    @Override
    public void launcherSessionOpened(LauncherSession session) {
        loadedCount = initialise(CLASSES);
        executed = true;
    }

    /**
     * Initialises every named class that is present, and returns how many there were.
     *
     * <p><b>Absent is tolerated; BROKEN is not.</b> An earlier version caught {@code LinkageError}
     * wholesale, which swallowed {@code ExceptionInInitializerError} — a Lucene that is on the
     * classpath but cannot initialise. That turned a fast, attributable bootstrap failure into a
     * short {@code loadedCount} plus {@code executed == true}, i.e. right back into the racy,
     * late, hard-to-attribute failure this class exists to remove, and only
     * {@code retrieval-index-lucene} would have noticed the count. (Cursor diff gate, Important.)
     *
     * <p>So the catch is narrow and deliberate:
     *
     * <ul>
     *   <li>{@link ClassNotFoundException} and {@link NoClassDefFoundError} mean <em>not available
     *       here</em> — the normal case in the ~30 modules without Lucene, and the case for a
     *       module carrying only part of Lucene. Skipped silently.
     *   <li>Anything else — notably {@link ExceptionInInitializerError} — means the class IS here
     *       and its static initialiser FAILED. That is a real build problem and it propagates,
     *       failing the session immediately with the offending class named.
     * </ul>
     *
     * <p>Package-private and roster-parameterised so the fail-fast contract above is testable
     * without a broken Lucene.
     */
    static int initialise(String[] classNames) {
        int loaded = 0;
        for (String className : classNames) {
            try {
                // initialize=true is the entire point: the one-arg Class.forName would resolve the
                // class WITHOUT running <clinit> and fix nothing.
                Class.forName(className, true, LuceneClassInitBootstrap.class.getClassLoader());
                loaded++;
            } catch (ClassNotFoundException | NoClassDefFoundError absent) {
                // Not on this module's classpath. Expected, and the reason this is a no-op almost
                // everywhere in the reactor.
            }
        }
        return loaded;
    }

    /** True once {@link #launcherSessionOpened} has run in this JVM. */
    public static boolean executed() {
        return executed;
    }

    /** How many of {@link #CLASSES} were present and initialized; 0 in non-Lucene modules. */
    public static int loadedCount() {
        return loadedCount;
    }

    /** The class names this bootstrap initializes, in order. */
    public static java.util.List<String> classNames() {
        return java.util.List.of(CLASSES);
    }
}
