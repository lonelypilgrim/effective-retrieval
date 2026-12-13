package io.effective.retrieval.core.api.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.platform.launcher.LauncherSessionListener;

/**
 * ROADMAP #148 — the bootstrap's contract, asserted in the module that OWNS it.
 *
 * <p>{@code retrieval-index-lucene}'s {@code LuceneClassInitBootstrapTest} covers the case where
 * Lucene is present. This covers the two things only this module can: that the bootstrap is a
 * silent no-op when Lucene is absent (true for ~30 of this reactor's modules, and a bootstrap that
 * threw there would take out test runs it has no business touching), and that the
 * {@code META-INF/services} registration in this module's own resources actually names this class.
 */
class LuceneClassInitBootstrapContractTest {

    private static final String SERVICE_RESOURCE =
            "META-INF/services/org.junit.platform.launcher.LauncherSessionListener";

    @Test
    void theBootstrapRanEvenThoughThisModuleHasNoLucene() {
        assertThat(LuceneClassInitBootstrap.executed())
                .as("the launcher must discover the listener in every module, not only Lucene ones")
                .isTrue();
    }

    @Test
    void aModuleWithoutLuceneInitialisesNothingAndDoesNotFail() {
        // retrieval-core-api is the contract layer and deliberately does not depend on Lucene, so
        // every Class.forName here misses. Reaching this assertion at all is the real claim: the
        // bootstrap swallowed five ClassNotFoundExceptions rather than failing the session.
        assertThat(LuceneClassInitBootstrap.loadedCount())
                .as("no Lucene on this classpath, so nothing should have initialised")
                .isZero();
    }

    @Test
    void theServiceFileNamesExactlyThisListener() throws IOException {
        // The registration is the fragile half of #148 and it fails SILENTLY — a typo, a rename or
        // a packaging step that drops META-INF/services leaves every test green while the deadlock
        // hazard is fully restored. Assert the file's content, not merely that ServiceLoader found
        // something, so a rename of the class is caught here rather than months later as a hang.
        String content;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(SERVICE_RESOURCE)) {
            assertThat(in).as("%s must be packaged in this module", SERVICE_RESOURCE).isNotNull();
            content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }

        List<String> declared = content.lines()
                .map(String::trim)
                .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                .toList();

        assertThat(declared).containsExactly(LuceneClassInitBootstrap.class.getName());
    }

    @Test
    void serviceLoaderActuallyDiscoversTheListener() {
        // Stronger than reading the file above, and deliberately kept alongside it: this exercises
        // the REAL discovery mechanism, so it also catches the ways a valid-looking service file
        // still fails — a class that is not public, has no no-arg constructor, or does not
        // implement the interface. The file test then says WHICH name is wrong when this one fails.
        List<String> providers = java.util.stream.StreamSupport.stream(
                        java.util.ServiceLoader.load(LauncherSessionListener.class).spliterator(), false)
                .map(listener -> listener.getClass().getName())
                .toList();

        assertThat(providers).contains(LuceneClassInitBootstrap.class.getName());
    }

    @Test
    void theRosterStillNamesBothMembersOfTheInitialisationCycle() {
        // The deadlock is between these two specifically. A future Lucene upgrade that renames
        // either one would silently reduce the bootstrap to initialising classes that were never
        // the problem; the index-lucene test catches the count, this catches the identity.
        assertThat(LuceneClassInitBootstrap.classNames())
                .contains("org.apache.lucene.index.IndexWriter",
                        "org.apache.lucene.index.ConcurrentMergeScheduler")
                .doesNotHaveDuplicates();
    }

    /** A class whose static initialiser fails — stands in for "Lucene is here but broken". */
    static final class BrokenClinit {
        static {
            if (true) {
                throw new IllegalStateException("deliberately broken static initialiser");
            }
        }
    }

    @Test
    void anAbsentClassIsSkippedButABrokenStaticInitialiserFailsFast() {
        // The distinction the diff gate asked for. Absent must be tolerated (most of the reactor
        // has no Lucene); PRESENT-BUT-BROKEN must not be, because swallowing it leaves the build
        // with a short loadedCount, executed=true and the deadlock hazard quietly restored — a
        // late racy failure instead of an immediate attributable one.
        assertThat(LuceneClassInitBootstrap.initialise(new String[] {"no.such.Class"}))
                .as("a class that is simply absent must be skipped, not fatal")
                .isZero();

        assertThatThrownBy(() ->
                LuceneClassInitBootstrap.initialise(new String[] {BrokenClinit.class.getName()}))
                .as("a class whose <clinit> throws must fail the session, naming itself")
                .isInstanceOf(ExceptionInInitializerError.class)
                .hasRootCauseInstanceOf(IllegalStateException.class);
    }

    @Test
    void theBootstrapIsIdempotentSoARepeatSessionCannotUndoIt() {
        int before = LuceneClassInitBootstrap.loadedCount();

        new LuceneClassInitBootstrap().launcherSessionOpened(null);

        // The argument is unused by design; re-running must neither throw nor change the outcome.
        assertThat(LuceneClassInitBootstrap.executed()).isTrue();
        assertThat(LuceneClassInitBootstrap.loadedCount()).isEqualTo(before);
    }
}
