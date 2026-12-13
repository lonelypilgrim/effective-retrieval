package io.effective.retrieval.tests.fixtures;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.IncrementalCapabilities;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.CoverageCensus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.receipts.ReceiptSet;
import io.effective.retrieval.core.runtime.index.receipts.ReceiptSummary;
import io.effective.retrieval.core.runtime.index.receipts.SkipReceiptSidecar;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Feature 533 (T019 to T023): a project whose every skip is known in advance, indexed by three fixture plugins.
 *
 * <ul>
 *   <li>{@link #ALPHA}: per-file-safe, domain {@code *.alpha}. A file's first word decides: {@code OK} and
 *       {@code SHARED} produce an artifact; {@code BIG} is {@code alpha.file_too_large}; {@code BAD} and
 *       {@code BOTH} are {@code alpha.parse_failure}, budgeted at one sample, so the manifest keeps one of them;
 *       {@code NOREAD} is {@code alpha.read_failure} (path in {@code sourceLocation} only); {@code EMPTY}
 *       produces nothing; {@code PATHLESS} emits a parse failure with no path.</li>
 *   <li>{@link #BETA}: re-extracts every file (not per-file-safe), domain {@code *.beta}, {@code shared.alpha},
 *       {@code both.alpha}. It produces from {@code *.beta}, skips {@code shared.alpha} as {@code beta.parse_error}
 *       and {@code both.alpha} as {@code beta.file_too_large}.</li>
 *   <li>{@link #GAMMA}: declares no file patterns, so its domain is undetermined; it produces nothing.</li>
 * </ul>
 * {@link #factoryWithLinkSkip()} adds a link extractor to {@link #BETA} that emits one pathless
 * {@code beta.parse_failure} on every run: the link phase runs even when feature 164 reuses BETA's extraction.
 * {@code skipme/} is excluded by the profile.
 */
public final class ReceiptFixtures {

    public static final String ALPHA = "rcpt-alpha";
    public static final String BETA = "rcpt-beta";
    public static final String GAMMA = "rcpt-gamma";

    /** The tree: path to first word. */
    public static final Map<String, String> TREE = Map.ofEntries(
            Map.entry("src/ok1.alpha", "OK"),
            Map.entry("src/big.alpha", "BIG"),
            Map.entry("src/bad1.alpha", "BAD"),
            Map.entry("src/bad2.alpha", "BAD"),
            Map.entry("src/bad3.alpha", "BAD"),
            Map.entry("src/noread.alpha", "NOREAD"),
            Map.entry("src/empty.alpha", "EMPTY"),
            Map.entry("src/shared.alpha", "SHARED"),
            Map.entry("src/both.alpha", "BOTH"),
            Map.entry("src/pathless.alpha", "PATHLESS"),
            Map.entry("src/thing.beta", "OK"),
            Map.entry("notes.txt", "nothing claims this"),
            Map.entry("skipme/hidden.alpha", "BAD"));

    private ReceiptFixtures() {
    }

    public static RetrievalRuntimeFactory factory() {
        return RetrievalRuntimeFactory.withPlugins(List.of(alpha(), beta(false), gamma()));
    }

    /** {@link #factory()}, with BETA's link extractor emitting one pathless skip per run. */
    public static RetrievalRuntimeFactory factoryWithLinkSkip() {
        return RetrievalRuntimeFactory.withPlugins(List.of(alpha(), beta(true), gamma()));
    }

    /** Writes the tree under {@code root}. */
    public static Path tree(Path root) {
        try {
            for (Map.Entry<String, String> file : TREE.entrySet()) {
                write(root, file.getKey(), file.getValue());
            }
            write(root, "retrieval-profile.yml", "exclude:\n  - \"skipme/**\"\n");
            return root;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    public static void write(Path root, String relative, String body) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, body + "\n", StandardCharsets.UTF_8);
    }

    /** One index run on a fresh service; {@code force} makes it a full rebuild. */
    public static RetrievalStatus index(Path root, boolean force) {
        return index(root, force, factory());
    }

    /** {@link #index(Path, boolean)} with another plugin set. */
    public static RetrievalStatus index(Path root, boolean force, RetrievalRuntimeFactory factory) {
        RetrievalService service = factory.create(root);
        try {
            return force ? service.indexProjectForced(root) : service.indexProject(root);
        } finally {
            service.release();
        }
    }

    public static IndexingManifest manifest(Path root) {
        return new IndexingManifestStore().load(IndexingCoordinator.manifestPath(root)).orElseThrow();
    }

    public static ReceiptSummary summary(Path root) {
        CoverageCensus census = manifest(root).coverageCensus();
        return census == null ? null : census.receiptSummary();
    }

    /** The published set, read through the digest the census names. */
    public static Optional<ReceiptSet> receipts(Path root) {
        ReceiptSummary summary = summary(root);
        if (summary == null || !summary.available()) {
            return Optional.empty();
        }
        return SkipReceiptSidecar.read(IndexingCoordinator.workspacePath(root), summary.sidecarSha256());
    }

    // ---- plugins ----

    private static PluginDescriptor descriptor(String id, List<String> capabilities, List<String> patterns) {
        List<PluginConfigKey> schema = patterns == null ? List.of()
                : List.of(new PluginConfigKey("filePatterns", "list<string>", patterns, "fixture type domain"));
        return new PluginDescriptor(id, "0.1.0", List.of(), List.of(), List.of("rcpt.file"), List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), capabilities, schema);
    }

    private static RetrievalPlugin alpha() {
        PluginDescriptor descriptor = descriptor(ALPHA, List.of(IncrementalCapabilities.PER_FILE_SAFE),
                List.of("*.alpha"));
        ArtifactExtractor extractor = (root, context) -> {
            context.budgetDiagnostics("alpha.parse_failure", 1);
            List<Artifact> out = new ArrayList<>();
            for (String path : files(root, context, ".alpha")) {
                switch (firstWord(root, path)) {
                    case "OK", "SHARED" -> out.add(artifact(ALPHA, path));
                    case "BIG" -> context.emit(skip("alpha.file_too_large", null, path(path, "size", 999)));
                    case "BAD", "BOTH" -> context.emitBudgeted(skip("alpha.parse_failure", path, path(path)));
                    case "NOREAD" -> context.emit(skip("alpha.read_failure", path, Map.of()));
                    case "PATHLESS" -> context.emitBudgeted(skip("alpha.parse_failure", null, Map.of()));
                    default -> { }
                }
            }
            return out;
        };
        return plugin(descriptor, extractor);
    }

    private static RetrievalPlugin beta(boolean linkSkip) {
        PluginDescriptor descriptor = descriptor(BETA, List.of(), List.of("*.beta", "shared.alpha", "both.alpha"));
        ArtifactExtractor extractor = (root, context) -> {
            List<Artifact> out = new ArrayList<>();
            for (String path : files(root, context, ".beta")) {
                out.add(artifact(BETA, path));
            }
            for (String path : files(root, context, ".alpha")) {
                if (path.endsWith("/shared.alpha")) {
                    context.emit(skip("beta.parse_error", path, path(path)));
                } else if (path.endsWith("/both.alpha")) {
                    context.emit(skip("beta.file_too_large", path, path(path)));
                }
            }
            return out;
        };
        LinkExtractor links = context -> {
            context.emit(skip("beta.parse_failure", null, Map.of()));
            return List.of();
        };
        return plugin(descriptor, extractor, linkSkip ? List.of(links) : List.of());
    }

    private static RetrievalPlugin gamma() {
        return plugin(descriptor(GAMMA, List.of(), null), (root, context) -> List.of());
    }

    private static RetrievalPlugin plugin(PluginDescriptor descriptor, ArtifactExtractor extractor) {
        return plugin(descriptor, extractor, List.of());
    }

    private static RetrievalPlugin plugin(PluginDescriptor descriptor, ArtifactExtractor extractor,
            List<LinkExtractor> linkExtractors) {
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return descriptor;
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of(extractor);
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return linkExtractors;
            }
        };
    }

    private static List<String> files(Path root, ExtractionContext context, String suffix) {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().endsWith(suffix))
                    .filter(file -> context.accepts(root, file))
                    .map(file -> root.relativize(file).toString().replace('\\', '/'))
                    .sorted(Comparator.naturalOrder())
                    .toList();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static String firstWord(Path root, String path) {
        try {
            String body = Files.readString(root.resolve(path), StandardCharsets.UTF_8).strip();
            int space = body.indexOf(' ');
            return space < 0 ? body : body.substring(0, space);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static Map<String, Object> path(String path, Object... extra) {
        Map<String, Object> details = new HashMap<>();
        details.put("path", path);
        for (int i = 0; i + 1 < extra.length; i += 2) {
            details.put(String.valueOf(extra[i]), extra[i + 1]);
        }
        return details;
    }

    private static Diagnostic skip(String code, String sourceLocation, Map<String, Object> details) {
        return new Diagnostic(code, DiagnosticSeverity.WARN, "fixture skip " + code, List.of(), sourceLocation,
                List.of(), "Fix the file.", "fixture", "fixture", details);
    }

    private static Artifact artifact(String plugin, String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        Evidence evidence = new Evidence(plugin, path, 1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact("rcpt.file:" + plugin + ":" + path, "rcpt.file", "app", name, path, "summary " + name,
                name, path + ":L1-L1", Map.of(), plugin, "fixture-generation", List.of(evidence));
    }
}
