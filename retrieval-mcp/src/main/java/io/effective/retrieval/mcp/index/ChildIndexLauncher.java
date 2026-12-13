package io.effective.retrieval.mcp.index;

import com.sun.management.HotSpotDiagnosticMXBean;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Feature 532 (plan D3, D8-D11): builds, starts, waits for and reaps the reindex child. The only class in
 * {@code retrieval-mcp/src/main} that starts a process (D12).
 */
public final class ChildIndexLauncher {
    public static final String MAIN_CLASS = "io.effective.retrieval.mcp.index.IndexChildMain";
    public static final String CHILD_DIRECTORY = "index-child";
    public static final String OOM_MARKER = "java.lang.OutOfMemoryError";
    static final int HEAP_PERCENTAGE = 50;
    /** The long form of {@code -Xmx}; the JVM takes the last maximum-heap term of either spelling. */
    private static final String MAX_HEAP_SIZE = "-XX:MaxHeapSize=";
    static final int LOG_TAIL_BYTES = 64 * 1024;
    static final long DESTROY_GRACE_SECONDS = 10;
    private static final List<String> HEAP_FLAGS = List.of("UseCompactObjectHeaders", "UseStringDeduplication");
    /** Feature 368 sizes the SERVER through these; inherited, they would size the child with the server's heap. */
    private static final List<String> STRIPPED_ENVIRONMENT =
            List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS");

    private final IndexIsolationConfig config;
    private final String mainClass;
    private final Path javaHome;
    private final String classPath;
    private final Map<String, String> environment;
    private final List<String> inputArguments;
    private final Predicate<String> flagKnown;
    private final long physicalMemoryBytes;
    private final Consumer<ProcessHandle> startObserver;

    /**
     * The seam every test uses: each value production reads from the server JVM is passed in.
     *
     * @param flagKnown whether the server JVM accepts a {@code -XX} flag name (same binary as the child)
     */
    public ChildIndexLauncher(IndexIsolationConfig config, String mainClass, Path javaHome, String classPath,
            Map<String, String> environment, List<String> inputArguments, Predicate<String> flagKnown,
            long physicalMemoryBytes) {
        this(config, mainClass, javaHome, classPath, environment, inputArguments, flagKnown, physicalMemoryBytes,
                handle -> { });
    }

    private ChildIndexLauncher(IndexIsolationConfig config, String mainClass, Path javaHome, String classPath,
            Map<String, String> environment, List<String> inputArguments, Predicate<String> flagKnown,
            long physicalMemoryBytes, Consumer<ProcessHandle> startObserver) {
        this.config = java.util.Objects.requireNonNull(config, "config");
        this.mainClass = java.util.Objects.requireNonNull(mainClass, "mainClass");
        this.javaHome = java.util.Objects.requireNonNull(javaHome, "javaHome");
        this.classPath = java.util.Objects.requireNonNull(classPath, "classPath");
        this.environment = Map.copyOf(environment);
        this.inputArguments = List.copyOf(inputArguments);
        this.flagKnown = java.util.Objects.requireNonNull(flagKnown, "flagKnown");
        this.physicalMemoryBytes = physicalMemoryBytes;
        this.startObserver = java.util.Objects.requireNonNull(startObserver, "startObserver");
    }

    /** The server JVM's own values: {@code java.home}, {@code java.class.path}, environment, input arguments. */
    public static ChildIndexLauncher production(IndexIsolationConfig config) {
        return new ChildIndexLauncher(config, MAIN_CLASS, Path.of(System.getProperty("java.home")),
                System.getProperty("java.class.path"), System.getenv(),
                ManagementFactory.getRuntimeMXBean().getInputArguments(), ChildIndexLauncher::serverKnowsFlag,
                physicalMemoryBytes());
    }

    /** The server and the child run the same {@code java} binary, so the server JVM answers for the child. */
    static boolean serverKnowsFlag(String name) {
        try {
            ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class).getVMOption(name);
            return true;
        } catch (IllegalArgumentException | NullPointerException ex) {
            return false;
        }
    }

    private static long physicalMemoryBytes() {
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            return os.getTotalMemorySize();
        }
        return -1;
    }

    /** Test seam: observe the started child (its PID), for faults injected from outside. */
    public ChildIndexLauncher withStartObserver(Consumer<ProcessHandle> observer) {
        return new ChildIndexLauncher(config, mainClass, javaHome, classPath, environment, inputArguments,
                flagKnown, physicalMemoryBytes, observer);
    }

    public IndexIsolationConfig config() {
        return config;
    }

    /** The exact argument vector, environment and reported heap for one job (plan D3, D10). */
    public Command command(Path projectRoot, String jobId, boolean force) {
        Path root = projectRoot.toAbsolutePath().normalize();
        List<String> operator = config.javaOptions();
        List<String> argv = new ArrayList<>();
        argv.add(javaBinary().toString());
        boolean operatorSetsMaximum = operator.stream().anyMatch(ChildIndexLauncher::setsMaximumHeap);
        if (!operatorSetsMaximum) {
            argv.add("-XX:MaxRAMPercentage=" + HEAP_PERCENTAGE);
        }
        for (String flag : HEAP_FLAGS) {
            boolean operatorSetsIt = operator.stream()
                    .anyMatch(token -> token.equals("-XX:+" + flag) || token.equals("-XX:-" + flag));
            if (!operatorSetsIt && flagKnown.test(flag)) {
                argv.add("-XX:+" + flag);
            }
        }
        argv.add("-XX:+ExitOnOutOfMemoryError");
        argv.addAll(operator);
        inputArguments.stream().filter(ChildIndexLauncher::forwarded).forEach(argv::add);
        argv.addAll(List.of("-cp", classPath, mainClass, "--project-root", root.toString(), "--job-id", jobId,
                "--result", resultPath(root, jobId).toString()));
        if (force) {
            argv.add("--force");
        }
        Map<String, String> childEnvironment = new LinkedHashMap<>(environment);
        STRIPPED_ENVIRONMENT.forEach(childEnvironment::remove);
        return new Command(argv, childEnvironment, childMaxHeap(operator));
    }

    /** Starts the child, waits within the budget, reaps it and reports what happened. Never throws for a death. */
    public ChildExit launch(Path projectRoot, String jobId, boolean force) {
        long started = System.nanoTime();
        Path root = projectRoot.toAbsolutePath().normalize();
        Command command = command(root, jobId, force);
        Path log = logPath(root, jobId);
        String childLog = root.relativize(log).toString().replace(java.io.File.separatorChar, '/');
        int timeout = config.timeoutSeconds();
        String refusal = launchRefusal();
        if (refusal != null) {
            return notLaunched(refusal, started, timeout, command, childLog);
        }
        try {
            clearChildDirectory(root);
        } catch (IOException ex) {
            return notLaunched("the child directory could not be prepared", started, timeout, command, childLog);
        }
        ProcessBuilder builder = new ProcessBuilder(command.argv())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.to(log.toFile()));
        builder.environment().clear();
        builder.environment().putAll(command.environment());
        Process process;
        try {
            process = builder.start();
        } catch (IOException | RuntimeException ex) {
            return notLaunched("the process could not be started", started, timeout, command, childLog);
        }
        Thread shutdownHook = new Thread(process::destroy, "index-child-shutdown");
        registerShutdownHook(shutdownHook);
        boolean timedOut = false;
        boolean serverDestroyed = false;
        int status;
        try {
            startObserver.accept(process.toHandle());
            boolean interrupted = false;
            boolean exited;
            try {
                exited = process.waitFor(timeout, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                // The coordinator is closing: stop the child rather than leave it writing behind a dead job.
                interrupted = true;
                exited = false;
            }
            if (!exited) {
                timedOut = !interrupted;
                serverDestroyed = true;
                process.destroy();
                if (!waitUninterruptibly(process, DESTROY_GRACE_SECONDS)) {
                    process.destroyForcibly();
                    waitUninterruptibly(process, Long.MAX_VALUE);
                }
            }
            status = process.exitValue();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        } finally {
            unregisterShutdownHook(shutdownHook);
            closeQuietly(process);
        }
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        return new ChildExit(true, null, timedOut, serverDestroyed, status, elapsed, logTailHasMarker(log),
                IndexChildResult.read(resultPath(root, jobId), jobId), timeout, command.childMaxHeap(), childLog);
    }

    private Path javaBinary() {
        return javaHome.resolve("bin").resolve("java");
    }

    /** D8 rule 2: what would make the start fail, found before any JVM is started. {@code null} when none. */
    private String launchRefusal() {
        Path binary = javaBinary();
        if (!Files.isRegularFile(binary) || !Files.isExecutable(binary)) {
            return "the java binary is not an executable file";
        }
        for (String entry : classPath.split(java.io.File.pathSeparator)) {
            if (entry.isEmpty()) {
                continue;
            }
            Path path = entry.endsWith("*") ? Path.of(entry.substring(0, entry.length() - 1)) : Path.of(entry);
            if (!Files.exists(path)) {
                return "a class-path entry does not exist";
            }
        }
        return null;
    }

    private ChildExit notLaunched(String reason, long started, int timeout, Command command, String childLog) {
        return new ChildExit(false, reason, false, false, -1,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started), false, IndexChildResult.Read.absent(),
                timeout, command.childMaxHeap(), childLog);
    }

    /** D11: files from earlier jobs of this root go before a new child starts. Runs under the job's writer lock. */
    private static void clearChildDirectory(Path root) throws IOException {
        Path directory = childDirectory(root);
        Files.createDirectories(directory);
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.toList()) {
                if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    Files.deleteIfExists(file);
                }
            }
        }
    }

    private static boolean logTailHasMarker(Path log) {
        try (FileChannel channel = FileChannel.open(log, StandardOpenOption.READ)) {
            long size = channel.size();
            long from = Math.max(0, size - LOG_TAIL_BYTES);
            ByteBuffer buffer = ByteBuffer.allocate((int) (size - from));
            while (buffer.hasRemaining() && channel.read(buffer, from + buffer.position()) >= 0) {
                // read the tail fully
            }
            return new String(buffer.array(), 0, buffer.position(), StandardCharsets.ISO_8859_1).contains(OOM_MARKER);
        } catch (IOException ex) {
            return false;
        }
    }

    private static boolean waitUninterruptibly(Process process, long seconds) {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    if (seconds == Long.MAX_VALUE) {
                        process.waitFor();
                        return true;
                    }
                    return process.waitFor(seconds, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void registerShutdownHook(Thread hook) {
        try {
            Runtime.getRuntime().addShutdownHook(hook);
        } catch (IllegalStateException ex) {
            // the server is already shutting down; the stdin pipe still ends the child
        }
    }

    private static void unregisterShutdownHook(Thread hook) {
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException ex) {
            // shutting down: the hook is running or ran; nothing to undo
        }
    }

    /** Closing our end of stdin only after the child is reaped, so the parent watch (D5) never ends a live job. */
    private static void closeQuietly(Process process) {
        try {
            process.getOutputStream().close();
        } catch (IOException ex) {
            // the child is gone; its pipe may already be broken
        }
    }

    private static boolean setsMaximumHeap(String token) {
        return token.startsWith("-Xmx") || token.startsWith(MAX_HEAP_SIZE) || token.startsWith("-XX:MaxRAM");
    }

    private static boolean forwarded(String argument) {
        return argument.startsWith("-D") || argument.startsWith("--enable-native-access")
                || argument.startsWith("--add-modules");
    }

    /** D10: the heap the arguments give the child, computed, never measured. */
    private ChildMaxHeap childMaxHeap(List<String> operator) {
        Long xmx = null;
        Double percentage = null;
        boolean otherMaximum = false;
        for (String token : operator) {
            if (token.startsWith("-Xmx")) {
                xmx = parseSize(token.substring(4));
            } else if (token.startsWith(MAX_HEAP_SIZE)) {
                xmx = parseSize(token.substring(MAX_HEAP_SIZE.length()));
            } else if (token.startsWith("-XX:MaxRAMPercentage=")) {
                percentage = parsePercentage(token.substring("-XX:MaxRAMPercentage=".length()));
            } else if (token.startsWith("-XX:MaxRAM")) {
                otherMaximum = true;
            }
        }
        if (xmx != null) {
            return new ChildMaxHeap(xmx, ChildMaxHeap.OPERATOR);
        }
        if (percentage != null) {
            return new ChildMaxHeap(percentOfMemory(percentage), ChildMaxHeap.OPERATOR);
        }
        if (otherMaximum) {
            return new ChildMaxHeap(-1, ChildMaxHeap.OPERATOR);
        }
        return new ChildMaxHeap(percentOfMemory(HEAP_PERCENTAGE), ChildMaxHeap.PERCENTAGE);
    }

    private long percentOfMemory(double percentage) {
        if (physicalMemoryBytes <= 0 || percentage < 0) {
            return -1;
        }
        if (percentage == Math.rint(percentage)) {
            return physicalMemoryBytes * (long) percentage / 100;
        }
        return (long) (physicalMemoryBytes * percentage / 100);
    }

    private static Double parsePercentage(String value) {
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException ex) {
            return -1.0;
        }
    }

    /** {@code -Xmx} sizes: digits with an optional k, m, g or t suffix (any case). {@code -1} when unparsable. */
    static long parseSize(String value) {
        if (value.isEmpty()) {
            return -1;
        }
        char unit = Character.toLowerCase(value.charAt(value.length() - 1));
        long multiplier = switch (unit) {
            case 'k' -> 1024L;
            case 'm' -> 1024L * 1024;
            case 'g' -> 1024L * 1024 * 1024;
            case 't' -> 1024L * 1024 * 1024 * 1024;
            default -> 1L;
        };
        String digits = multiplier == 1L ? value : value.substring(0, value.length() - 1);
        try {
            return Math.multiplyExact(Long.parseLong(digits), multiplier);
        } catch (NumberFormatException | ArithmeticException ex) {
            return -1;
        }
    }

    public static Path childDirectory(Path projectRoot) {
        return IndexingCoordinator.workspacePath(projectRoot.toAbsolutePath().normalize()).resolve(CHILD_DIRECTORY);
    }

    public static Path resultPath(Path projectRoot, String jobId) {
        return childDirectory(projectRoot).resolve(jobId + ".result.json");
    }

    public static Path logPath(Path projectRoot, String jobId) {
        return childDirectory(projectRoot).resolve(jobId + ".log");
    }

    /** One job's launch: the argument vector, the child's environment and the heap the launcher reports. */
    public record Command(List<String> argv, Map<String, String> environment, ChildMaxHeap childMaxHeap) {
        public Command {
            argv = List.copyOf(argv);
            environment = Map.copyOf(environment);
        }
    }
}
