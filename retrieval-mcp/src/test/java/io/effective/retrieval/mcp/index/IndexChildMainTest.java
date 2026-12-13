package io.effective.retrieval.mcp.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.index.IndexWriterLock;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Feature 532 (contract "Child exit codes"): the real child's argument contract and its exits, 64 (usage),
 * 70 (delegation refused), 71 (the parent is gone) and 0 (a result file written).
 */
@Timeout(180)
class IndexChildMainTest {
    private static final String CLASS_PATH =
            System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    private static final String JOB = "index-job-00000000-0000-0000-0000-000000000001";

    @TempDir
    Path root;

    static Stream<Arguments> refusedArguments() {
        return Stream.of(
                Arguments.of((Object) new String[] {}),
                Arguments.of((Object) new String[] {"--project-root"}),
                Arguments.of((Object) new String[] {"--project-root", "/r", "--job-id", "j"}),
                Arguments.of((Object) new String[] {"--project-root", "/r", "--job-id", "j", "--result"}),
                Arguments.of((Object) new String[] {"--job-id", "j", "--result", "/x"}),
                Arguments.of((Object) new String[] {"--project-root", "/r", "--job-id", "j", "--result", "/x",
                        "--verbose"}),
                Arguments.of((Object) new String[] {"--force"}));
    }

    @ParameterizedTest
    @MethodSource("refusedArguments")
    void anIncompleteOrUnknownArgumentListIsRefused(String[] args) {
        assertThat(IndexChildMain.Arguments.parse(args)).isNull();
    }

    @Test
    void theLauncherArgvParsesToAnAbsoluteNormalizedRoot() {
        IndexChildMain.Arguments forced = IndexChildMain.Arguments.parse(new String[] {"--project-root",
                "some/../project", "--job-id", JOB, "--result", "/x/r.json", "--force"});
        IndexChildMain.Arguments plain = IndexChildMain.Arguments.parse(new String[] {"--result", "/x/r.json",
                "--job-id", JOB, "--project-root", "/abs/project"});

        assertThat(forced).isEqualTo(new IndexChildMain.Arguments(Path.of("project").toAbsolutePath().normalize(),
                JOB, Path.of("/x/r.json"), true));
        assertThat(plain).isEqualTo(new IndexChildMain.Arguments(Path.of("/abs/project"), JOB,
                Path.of("/x/r.json"), false));
    }

    @Test
    void withNoServerHoldingTheWriterLockTheChildIsRefusedAndWritesNothing() throws Exception {
        writeProject();
        Path result = root.resolve("result.json");

        int status = IndexChildMain.run(new IndexChildMain.Arguments(root, JOB, result, false));

        assertThat(status).isEqualTo(IndexChildMain.EXIT_DELEGATION_REFUSED);
        assertThat(result).doesNotExist();
    }

    @Test
    void aMalformedCommandLineExitsWithUsage() throws Exception {
        Process child = start(List.of("--project-root", root.toString()), false);

        String output = new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(child.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(child.exitValue()).isEqualTo(64);
        assertThat(output).contains("usage: IndexChildMain");
    }

    @Test
    void aChildWhoseServerIsGoneHaltsWithoutAResult() throws Exception {
        writeProject();
        Path result = root.resolve("result.json");
        try (IndexWriterLock.LockHandle server = new IndexWriterLock().tryAcquireForIndex(root).orElseThrow()) {
            Process child = start(arguments(result), true);

            assertThat(child.waitFor(60, TimeUnit.SECONDS)).isTrue();
            assertThat(child.exitValue()).isEqualTo(IndexChildMain.EXIT_PARENT_GONE);
            assertThat(result).doesNotExist();
        }
    }

    /** One child per project: with a server and a first child holding their locks, a second child is refused. */
    @Test
    void aSecondChildIsRefusedWhileTheFirstHoldsTheChildLock() throws Exception {
        writeProject();
        Path result = root.resolve("result.json");
        Process server = holder(HoldMainLockMain.class);
        try {
            Process firstChild = holder(HoldChildLockMain.class);
            try {
                int status = IndexChildMain.run(new IndexChildMain.Arguments(root, JOB, result, true));

                assertThat(status).isEqualTo(IndexChildMain.EXIT_DELEGATION_REFUSED);
                assertThat(result).doesNotExist();
                assertThat(firstChild.isAlive()).as("the first child keeps its lock").isTrue();
            } finally {
                firstChild.getOutputStream().close();
                assertThat(firstChild.waitFor(60, TimeUnit.SECONDS)).isTrue();
            }
        } finally {
            server.getOutputStream().close();
            assertThat(server.waitFor(60, TimeUnit.SECONDS)).isTrue();
        }
    }

    /** Starts a lock holder and waits until it reports {@code held}. */
    private Process holder(Class<?> main) throws Exception {
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", CLASS_PATH, main.getName(), root.toString()).redirectErrorStream(true).start();
        String held = new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream(),
                StandardCharsets.UTF_8)).readLine();
        assertThat(held).as(main.getSimpleName()).isEqualTo("held");
        return process;
    }

    /** In this JVM, so coverage sees it: another process holds the main lock, as the server would. */
    @Test
    void aDelegatedRunIndexesAndWritesACompletedResult() throws Exception {
        writeProject();
        Path result = root.resolve("result.json");
        Process server = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", CLASS_PATH, HoldMainLockMain.class.getName(), root.toString())
                .redirectErrorStream(true).start();
        try {
            String held = new java.io.BufferedReader(new java.io.InputStreamReader(server.getInputStream(),
                    StandardCharsets.UTF_8)).readLine();
            assertThat(held).isEqualTo("held");

            int status = IndexChildMain.run(new IndexChildMain.Arguments(root, JOB, result, true));

            assertThat(status).isZero();
        } finally {
            server.getOutputStream().close();
            assertThat(server.waitFor(60, TimeUnit.SECONDS)).isTrue();
        }
        IndexChildResult.Read read = IndexChildResult.read(result, JOB);
        assertThat(read.state()).isEqualTo(IndexChildResult.Read.State.READABLE);
        assertThat(read.result().outcome()).isEqualTo(IndexChildResult.Outcome.COMPLETED);
        assertThat(read.result().artifactGenerationId()).startsWith("generation-");
        assertThat(read.result().refreshSucceeded()).isTrue();
        assertThat(new IndexWriterLock().tryAcquireForIndex(root)).as("both locks free after the run")
                .hasValueSatisfying(IndexWriterLock.LockHandle::close);
    }

    @Test
    void theParentWatchIgnoresWhatItReadsAndKeepsWatching() throws Exception {
        CountDownLatch read = new CountDownLatch(1);
        IndexChildMain.watchParent(new InputStream() {
            private boolean first = true;

            @Override
            public int read() {
                if (first) {
                    first = false;
                    read.countDown();
                    return 'x';
                }
                while (true) { // never EOF: an EOF here would halt the test JVM
                    try {
                        Thread.sleep(Long.MAX_VALUE);
                    } catch (InterruptedException ignored) {
                        // keep blocking
                    }
                }
            }
        });

        assertThat(read.await(10, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(200);
        assertThat(Thread.getAllStackTraces().keySet()).anySatisfy(thread -> {
            assertThat(thread.getName()).isEqualTo("index-child-parent-watch");
            assertThat(thread.isDaemon()).isTrue();
            assertThat(thread.isAlive()).isTrue();
        });
    }

    /** Holds the main writer lock for {@code args[0]}, as the server's job does, until stdin reaches EOF. */
    static final class HoldMainLockMain {
        public static void main(String[] args) throws Exception {
            try (IndexWriterLock.LockHandle handle = new IndexWriterLock().tryAcquireForIndex(Path.of(args[0]))
                    .orElseThrow()) {
                System.out.println("held");
                System.out.flush();
                System.in.transferTo(java.io.OutputStream.nullOutputStream());
            }
        }
    }

    /** A first child: takes the delegated lock (another process must hold the main lock) until stdin ends. */
    static final class HoldChildLockMain {
        public static void main(String[] args) throws Exception {
            try (IndexWriterLock.LockHandle handle = new IndexWriterLock().acquireDelegated(Path.of(args[0]))
                    .orElseThrow()) {
                System.out.println("held");
                System.out.flush();
                System.in.transferTo(java.io.OutputStream.nullOutputStream());
            }
        }
    }

    private List<String> arguments(Path result) {
        return List.of("--project-root", root.toString(), "--job-id", JOB, "--result", result.toString());
    }

    private Process start(List<String> args, boolean stdinAtEof) throws Exception {
        List<String> argv = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", CLASS_PATH, IndexChildMain.class.getName()));
        argv.addAll(args);
        ProcessBuilder builder = new ProcessBuilder(argv).redirectErrorStream(true);
        if (stdinAtEof) {
            builder.redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")));
        }
        return builder.start();
    }

    private void writeProject() throws Exception {
        Files.createDirectories(root.resolve("src/main/java/a"));
        Files.writeString(root.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion></project>\n");
        Files.writeString(root.resolve("src/main/java/a/Alpha.java"),
                "package a;\n\npublic class Alpha {\n    public int one() {\n        return 1;\n    }\n}\n");
    }
}
