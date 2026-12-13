package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.output.MethodTrace;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordingFile;

/**
 * Feature 454 (plan D1): the indexing-pass fixtures shared by the always-on pin and the opt-in measurement. It
 * builds a sync {@link RetrievalService} over the shipped plugin set, discovers file-walk sites from
 * {@code Files::walk} stacks, and applies the incremental edit shapes.
 */
final class IndexingPassHarness {

    /** The traced filter whose stacks name the walk sites. */
    static final String WALK = "java.nio.file.Files::walk";
    /** The only route into {@code IndexingCoordinator.lookup}'s linear filter (spec R3). */
    static final String LOOKUP = "io.effective.retrieval.core.api.plugin.ExtractionContext::artifactLookup";
    /** Index storage, not source discovery: reported but kept out of the R1 sum. */
    static final String CLEAR_DIRECTORY = "io.effective.retrieval.index.lucene.LuceneArtifactSearch::clearDirectory";
    private static final Pattern PLUGIN_DEPENDENCY = Pattern.compile("<artifactId>(retrieval-plugin-[^<]+)</artifactId>");
    private static final Pattern LAMBDA = Pattern.compile("lambda\\$(.+)\\$\\d+");

    private IndexingPassHarness() {
    }

    /** {@code er.reactor.root} when set, else the parent of the module directory surefire runs in. */
    static Path reactorRoot() throws Exception {
        String configured = System.getProperty("er.reactor.root");
        Path root = (configured == null || configured.isBlank() ? Path.of("..") : Path.of(configured)).toRealPath();
        if (!Files.isRegularFile(root.resolve("retrieval-distribution/pom.xml"))) {
            throw new AssertionError("not the reactor root (no retrieval-distribution/pom.xml): " + root);
        }
        return root;
    }

    static List<RetrievalPlugin> plugins() {
        return ServiceLoader.load(RetrievalPlugin.class).stream().map(ServiceLoader.Provider::get).toList();
    }

    static List<String> pluginIds() {
        return plugins().stream().map(p -> p.descriptor().id()).sorted().toList();
    }

    /** The distinct {@code retrieval-plugin-*} modules the shipped distribution depends on. */
    static TreeSet<String> distributionPluginModules(Path reactor) throws Exception {
        Matcher m = PLUGIN_DEPENDENCY.matcher(Files.readString(reactor.resolve("retrieval-distribution/pom.xml")));
        TreeSet<String> modules = new TreeSet<>();
        while (m.find()) {
            modules.add(m.group(1));
        }
        return modules;
    }

    static RetrievalService service(Path root) {
        return RetrievalRuntimeFactory.withPlugins(plugins()).create(root);
    }

    /**
     * {@code walks}: outermost calling-thread {@code Files.walk} calls (the one-argument overload delegates to the
     * depth overload, so a raw JFR count would double it); {@code events}: the raw {@code Files::walk} events;
     * {@code sites}: outermost walks per first project frame; {@code unattributed}: walks with no project frame.
     */
    record WalkSites(long walks, long events, Map<String, Long> sites, long unattributed) {
        /** The sites as {@code MethodTrace} filters. */
        List<String> filters() {
            return List.copyOf(sites.keySet());
        }
    }

    /** One discovery pass: traces {@code Files::walk} with stacks and groups each call by its first project frame. */
    static WalkSites walkSites(Path scratch, MethodTrace.Action action) throws Exception {
        long self = Thread.currentThread().threadId();
        Path dump = Files.createTempFile(scratch, "walk", ".jfr");
        List<RecordedEvent> events;
        try {
            try (Recording recording = new Recording()) {
                recording.enable("jdk.MethodTrace").with("filter", WALK).withStackTrace().withoutThreshold();
                recording.start();
                action.run();
                recording.stop();
                recording.dump(dump);
            }
            events = RecordingFile.readAllEvents(dump);
        } finally {
            Files.deleteIfExists(dump);
        }
        List<RecordedEvent> mine = events.stream()
                .filter(e -> e.getEventType().getName().equals("jdk.MethodTrace"))
                .filter(e -> e.getThread() != null && e.getThread().getJavaThreadId() == self)
                .filter(IndexingPassHarness::isFilesWalk)
                .sorted(Comparator.comparing(RecordedEvent::getStartTime)
                        .thenComparing(RecordedEvent::getEndTime, Comparator.reverseOrder()))
                .toList();
        long walks = 0;
        long unattributed = 0;
        Instant outerEnd = Instant.MIN;
        Map<String, Long> sites = new TreeMap<>();
        for (RecordedEvent event : mine) {
            if (event.getStartTime().isBefore(outerEnd) && !event.getEndTime().isAfter(outerEnd)) {
                continue; // within the previous outermost walk: the one-argument overload's delegation
            }
            outerEnd = event.getEndTime();
            walks++;
            String site = firstProjectSite(event);
            if (site.startsWith("<")) {
                unattributed++;
            }
            sites.merge(site, 1L, Long::sum);
        }
        return new WalkSites(walks, mine.size(), sites, unattributed);
    }

    /** Outermost-window collapse is applied to these events, which must all be {@code Files.walk}. */
    private static boolean isFilesWalk(RecordedEvent event) {
        RecordedMethod method = event.getValue("method");
        return method != null && method.getName().equals("walk")
                && method.getType().getName().equals("java.nio.file.Files");
    }

    private static String firstProjectSite(RecordedEvent event) {
        if (event.getStackTrace() == null) {
            return "<no-stack>";
        }
        for (RecordedFrame frame : event.getStackTrace().getFrames()) {
            String type = frame.getMethod().getType().getName();
            if (type.startsWith("io.effective.retrieval.")) {
                return site(type, frame.getMethod().getName());
            }
        }
        return "<none>";
    }

    /** {@code fqcn::method}, with a lambda frame mapped to the method that encloses it. */
    static String site(String type, String method) {
        Matcher lambda = LAMBDA.matcher(method);
        return type + "::" + (lambda.matches() ? lambda.group(1) : method);
    }

    /** Shape (i): a trailing comment that differs per {@code k}, so the content always changes. */
    static void comment(Path file, String base, int k) throws Exception {
        Files.writeString(file, base + "// edit " + k + "\n");
    }

    /** Shapes (ii)/(iii): {@code n} top-level classes whose simple names are unique for each {@code k}. */
    static void addTypes(Path file, String base, int n, int k) throws Exception {
        StringBuilder out = new StringBuilder(base);
        for (int i = 0; i < n; i++) {
            out.append("\nfinal class Er454Added").append(k).append('_').append(i).append(" {\n}\n");
        }
        Files.writeString(file, out.toString());
    }
}
