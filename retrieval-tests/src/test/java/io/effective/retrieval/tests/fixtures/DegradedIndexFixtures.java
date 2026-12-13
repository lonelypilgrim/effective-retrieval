package io.effective.retrieval.tests.fixtures;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.StructuralPlausibilityRule;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

/**
 * Feature 533 (T007): one real index or import run per degraded state, each with its expected freshness and exact
 * cause list as data.
 *
 * <p>Every state is reached by the code paths a user reaches it by: a real index run, a real export and import, or a
 * real run followed by the on-disk damage the state describes (a deleted Lucene directory, a stripped census, a graph
 * snapshot from an older generation). No status is built by hand. The US1, US2 and US3 tests take their degraded
 * inputs from here, so every surface is checked against the same states.
 */
public final class DegradedIndexFixtures {

    public static final String PLUGIN = "degraded-fixture";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * The states. {@code producing} is what the producing command (index or import) returns, or null when the state
     * comes from damage after a clean run; {@code served} is what {@code status()} of a freshly bound service
     * reports, which is what search reads (FR-010). The cause list is the exact {@code DegradationCauses} list of
     * every degraded one of the two.
     *
     * <p>Three HEAD facts the fixtures pin (evidence/premise.md): a deleted Lucene directory and a graph snapshot
     * from an older generation are both caught by the publication check before {@code index.partial_index} or
     * {@code chain.generation_drift} can be emitted, so both serve {@code STALE}; and a bound service over an
     * {@code INCOMPATIBLE} workspace reports {@code STALE} from {@code status()} (the CLI and MCP index-state
     * surfaces name {@code INCOMPATIBLE}). None of those is degraded.
     */
    public enum Kind {
        CLEAN("FRESH", "FRESH"),
        EXTRACTION_INCOMPLETE("PARTIAL", "PARTIAL", "index.artifact_extraction_incomplete"),
        IMPLAUSIBLE("PARTIAL", "PARTIAL", "index.implausible_histogram"),
        COVERAGE_VIOLATION("INVALID", "INVALID", "index.coverage_violation"),
        CENSUS_MISSING(null, "INVALID", "index.census_missing"),
        DEGRADED_IMPORT("PARTIAL", "PARTIAL", "index.artifact_extraction_incomplete"),
        FAILED_INDEX("FAILED", "FRESH"),
        FAILED_IMPORT("FAILED", "FRESH"),
        GRAPH_MISSING(null, "STALE"),
        LUCENE_MISSING(null, "STALE"),
        GRAPH_DRIFT(null, "STALE"),
        INCOMPATIBLE(null, "STALE"),
        NOT_INDEXED(null, "NOT_INDEXED");

        private final String producing;
        private final String served;
        private final List<String> causes;

        Kind(String producing, String served, String... causes) {
            this.producing = producing;
            this.served = served;
            this.causes = List.of(causes);
        }

        /** The producing command's state, or null when no producing command reaches this state. */
        public String producing() {
            return producing;
        }

        public String served() {
            return served;
        }

        /** The exact {@code DegradationCauses} list of a degraded state; empty otherwise. */
        public List<String> causes() {
            return causes;
        }

        public boolean degraded() {
            return !causes.isEmpty();
        }
    }

    /**
     * A prepared project.
     *
     * @param root the project root
     * @param factory a runtime factory over the fixture plugin, for binding fresh services and surfaces
     * @param producing the status the producing command returned (index, or import); null when the state comes
     *                  from damage after a clean run
     * @param bundle the bundle a snapshot fixture imported, or null
     */
    public record Prepared(Path root, RetrievalRuntimeFactory factory, RetrievalStatus producing, Path bundle) {

        /** A freshly bound service, as a new MCP server or CLI invocation would see the project. */
        public RetrievalService bind() {
            RetrievalService service = factory.create(root);
            service.loadStoredIndex(root);
            return service;
        }
    }

    private DegradedIndexFixtures() {
    }

    /** Prepares {@code kind} under {@code dir} (a fresh, empty directory). */
    public static Prepared prepare(Kind kind, Path dir) {
        try {
            return switch (kind) {
                case CLEAN -> indexed(dir, new Knobs(false, false, "src"));
                case EXTRACTION_INCOMPLETE -> indexed(dir, new Knobs(true, false, "src"));
                case IMPLAUSIBLE -> indexed(dir, new Knobs(false, true, "src"));
                case COVERAGE_VIOLATION -> indexed(dir, new Knobs(false, false, "nowhere"));
                case GRAPH_DRIFT -> drift(dir);
                case LUCENE_MISSING -> damaged(dir, root -> deleteRecursive(
                        IndexingCoordinator.workspacePath(root).resolve("lucene")));
                case CENSUS_MISSING -> damaged(dir, CoverageFixtures::dropCensusKeepingMarker);
                case GRAPH_MISSING -> damaged(dir, root -> Files.delete(IndexingCoordinator.graphSnapshotPath(root)));
                case INCOMPATIBLE -> damaged(dir, DegradedIndexFixtures::tamperFingerprint);
                case DEGRADED_IMPORT -> imported(dir, true);
                case FAILED_IMPORT -> corruptImport(dir);
                case FAILED_INDEX -> failedOverPrior(dir);
                case NOT_INDEXED -> notIndexed(dir);
            };
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /**
     * A project set up so that the NEXT index run reaches {@code kind}'s producing state: the same setup as
     * {@link #prepare}, minus that final run. For {@code FAILED_INDEX} the prior clean generation is published and
     * the failure is armed. The caller runs the index command itself (the CLI matrix, T008).
     */
    public static Prepared prepareForIndex(Kind kind, Path dir) {
        try {
            Knobs knobs = switch (kind) {
                case CLEAN -> new Knobs(false, false, "src");
                case EXTRACTION_INCOMPLETE -> new Knobs(true, false, "src");
                case IMPLAUSIBLE -> new Knobs(false, true, "src");
                case COVERAGE_VIOLATION -> new Knobs(false, false, "nowhere");
                case FAILED_INDEX -> new Knobs(false, false, "src");
                default -> throw new IllegalArgumentException(kind + " is not produced by an index run");
            };
            Path root = project(dir.resolve("project"));
            RetrievalRuntimeFactory factory = factory(knobs);
            if (kind == Kind.FAILED_INDEX) {
                RetrievalService service = factory.create(root);
                try {
                    service.indexProject(root);
                } finally {
                    service.release();
                }
                knobs.fail().set(true);
                writeJava(root, "src/app/Gamma.java");
            }
            return new Prepared(root, factory, null, null);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /**
     * A target project and a bundle such that importing the bundle reaches {@code kind}'s producing state:
     * {@code CLEAN} (a clean bundle into a fresh project), {@code DEGRADED_IMPORT} or {@code FAILED_IMPORT}. The
     * caller runs the import command itself.
     */
    public static Prepared prepareForImport(Kind kind, Path dir) {
        try {
            return switch (kind) {
                case CLEAN, DEGRADED_IMPORT -> {
                    Prepared source = indexed(dir.resolve("source"), new Knobs(kind == Kind.DEGRADED_IMPORT, false,
                            "src"));
                    Path bundle = dir.resolve("snapshot.bundle");
                    RetrievalService exporter = source.factory().create(source.root());
                    try {
                        exporter.loadStoredIndex(source.root());
                        requireNotFailed(exporter.exportSnapshot(bundle), "export");
                    } finally {
                        exporter.release();
                    }
                    Path target = project(dir.resolve("target"));
                    yield new Prepared(target, factory(new Knobs(false, false, "src")), null, bundle);
                }
                case FAILED_IMPORT -> {
                    Prepared clean = indexed(dir, new Knobs(false, false, "src"));
                    Path bundle = dir.resolve("corrupt.bundle");
                    Files.writeString(bundle, "this is not a snapshot bundle");
                    yield new Prepared(clean.root(), clean.factory(), null, bundle);
                }
                default -> throw new IllegalArgumentException(kind + " is not produced by an import");
            };
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    // ---- producers ----

    private static Prepared indexed(Path dir, Knobs knobs) throws IOException {
        Path root = project(dir.resolve("project"));
        RetrievalRuntimeFactory factory = factory(knobs);
        RetrievalService service = factory.create(root);
        try {
            return new Prepared(root, factory, service.indexProject(root), null);
        } finally {
            service.release();
        }
    }

    private static Prepared damaged(Path dir, Damage damage) throws IOException {
        Prepared clean = indexed(dir, new Knobs(false, false, "src"));
        damage.apply(clean.root());
        return new Prepared(clean.root(), clean.factory(), null, null);
    }

    /** Two real generations, then the older generation's graph snapshot put back beside the newer Lucene index. */
    private static Prepared drift(Path dir) throws IOException {
        Knobs knobs = new Knobs(false, false, "src");
        Path root = project(dir.resolve("project"));
        RetrievalRuntimeFactory factory = factory(knobs);
        Path graph = IndexingCoordinator.graphSnapshotPath(root);
        Path older = dir.resolve("older-graph");
        RetrievalService service = factory.create(root);
        try {
            service.indexProject(root);
            Files.copy(graph, older);
            writeJava(root, "src/app/Gamma.java");
            service.indexProject(root);
        } finally {
            service.release();
        }
        Files.copy(older, graph, StandardCopyOption.REPLACE_EXISTING);
        return new Prepared(root, factory, null, null);
    }

    private static Prepared imported(Path dir, boolean degradedSource) throws IOException {
        Prepared source = indexed(dir.resolve("source"), new Knobs(degradedSource, false, "src"));
        Path bundle = dir.resolve("snapshot.bundle");
        RetrievalService exporter = source.factory().create(source.root());
        try {
            exporter.loadStoredIndex(source.root());
            requireNotFailed(exporter.exportSnapshot(bundle), "export");
        } finally {
            exporter.release();
        }
        Path target = project(dir.resolve("target"));
        RetrievalRuntimeFactory factory = factory(new Knobs(false, false, "src"));
        RetrievalService importer = factory.create(target);
        try {
            return new Prepared(target, factory, importer.importSnapshot(bundle, true), bundle);
        } finally {
            importer.release();
        }
    }

    /** A clean generation, then an import of a file that is not a bundle. The clean generation keeps serving. */
    private static Prepared corruptImport(Path dir) throws IOException {
        Prepared clean = indexed(dir, new Knobs(false, false, "src"));
        Path bundle = dir.resolve("corrupt.bundle");
        Files.writeString(bundle, "this is not a snapshot bundle");
        RetrievalService importer = clean.factory().create(clean.root());
        try {
            return new Prepared(clean.root(), clean.factory(), importer.importSnapshot(bundle, true), bundle);
        } finally {
            importer.release();
        }
    }

    /**
     * A clean generation, then a run whose extractor fails. Publication refuses it
     * ({@code index.artifact_extraction_refused}) and the prior generation keeps serving.
     */
    private static Prepared failedOverPrior(Path dir) throws IOException {
        Knobs knobs = new Knobs(false, false, "src");
        Path root = project(dir.resolve("project"));
        RetrievalRuntimeFactory factory = factory(knobs);
        RetrievalService service = factory.create(root);
        try {
            service.indexProject(root);
            knobs.fail().set(true);
            writeJava(root, "src/app/Gamma.java");
            RetrievalStatus failed = service.indexProject(root);
            knobs.fail().set(false);
            return new Prepared(root, factory, failed, null);
        } finally {
            service.release();
        }
    }

    private static Prepared notIndexed(Path dir) throws IOException {
        Path root = project(dir.resolve("project"));
        return new Prepared(root, factory(new Knobs(false, false, "src")), null, null);
    }

    // ---- the fixture plugin ----

    /**
     * @param fail when set, the plugin's second artifact extractor throws
     * @param implausibleRule declare a plausibility rule (one {@code java.class} needs a {@code calls} link) that the
     *                        link-free output breaks
     * @param readSubdirectory where the first extractor reads {@code .java} files; a directory with none of them
     *                         gives a matched domain with nothing produced
     */
    record Knobs(AtomicBoolean fail, boolean implausibleRule, String readSubdirectory) {
        Knobs(boolean fail, boolean implausibleRule, String readSubdirectory) {
            this(new AtomicBoolean(fail), implausibleRule, readSubdirectory);
        }
    }

    public static RetrievalRuntimeFactory factory(Knobs knobs) {
        return RetrievalRuntimeFactory.withPlugins(List.of(plugin(knobs)));
    }

    /** The clean plugin, for surfaces that bind their own factory. */
    public static RetrievalPlugin cleanPlugin() {
        return plugin(new Knobs(false, false, "src"));
    }

    private static RetrievalPlugin plugin(Knobs knobs) {
        PluginDescriptor descriptor = new PluginDescriptor(PLUGIN, "0.1.0", List.of(), List.of(),
                List.of("java.class"), List.of("calls"), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(),
                List.of(new PluginConfigKey("filePatterns", "list<string>", List.of("*.java"),
                        "File NAME globs this fixture plugin declares as its type domain.")));
        ArtifactExtractor reading = (root, context) -> emitFrom(root, knobs.readSubdirectory());
        ArtifactExtractor failing = (root, context) -> {
            if (knobs.fail().get()) {
                throw new IllegalStateException("fixture: controlled incomplete extraction");
            }
            return List.of();
        };
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return descriptor;
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of(reading, failing);
            }

            @Override
            public List<StructuralPlausibilityRule> structuralPlausibilityRules() {
                return knobs.implausibleRule() ? List.of(new StructuralPlausibilityRule("java.class", 1, "calls"))
                        : List.of();
            }
        };
    }

    private static List<Artifact> emitFrom(Path root, String readSubdirectory) {
        Path scope = root.resolve(readSubdirectory);
        if (!Files.isDirectory(scope)) {
            return List.of();
        }
        List<Artifact> artifacts = new ArrayList<>();
        try (Stream<Path> tree = Files.walk(scope)) {
            for (Path file : tree.filter(Files::isRegularFile).sorted(Comparator.naturalOrder()).toList()) {
                if (file.getFileName().toString().endsWith(".java")) {
                    artifacts.add(artifact(root.relativize(file).toString().replace('\\', '/')));
                }
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return artifacts;
    }

    private static Artifact artifact(String relativePath) {
        String simpleName = relativePath.substring(relativePath.lastIndexOf('/') + 1).replace(".java", "");
        Evidence evidence = new Evidence(PLUGIN, relativePath, 1, 1, simpleName, "fixture", Confidence.EXACT);
        return new Artifact("java.class:app." + simpleName, "java.class", "app", simpleName, "app." + simpleName,
                "summary " + simpleName, simpleName + " search", relativePath + ":L1-L1", Map.of(), PLUGIN,
                "fixture-generation", List.of(evidence));
    }

    // ---- files ----

    private static Path project(Path root) throws IOException {
        Files.createDirectories(root);
        Files.writeString(root.resolve("pom.xml"), "<project><artifactId>degraded-fixture</artifactId></project>");
        writeJava(root, "src/app/Alpha.java");
        writeJava(root, "src/app/Beta.java");
        return root;
    }

    private static void writeJava(Path root, String relativePath) throws IOException {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        String simpleName = file.getFileName().toString().replace(".java", "");
        Files.writeString(file, "package app; public class " + simpleName + " {}");
    }

    private static void tamperFingerprint(Path root) throws IOException {
        Path file = IndexingCoordinator.manifestPath(root);
        ObjectNode node = (ObjectNode) MAPPER.readTree(file.toFile());
        node.put("engineIndexSchemaVersion", "1");
        node.put("luceneMajorMinor", "10.1");
        node.put("producerBuild", "effective-retrieval/1");
        Files.writeString(file, MAPPER.writeValueAsString(node));
    }

    private static void requireNotFailed(RetrievalStatus status, String step) {
        if ("FAILED".equals(status.freshness())) {
            throw new IllegalStateException("fixture " + step + " failed: " + status.diagnostics());
        }
    }

    private static void deleteRecursive(Path path) throws IOException {
        if (!Files.exists(path)) {
            return;
        }
        try (Stream<Path> tree = Files.walk(path)) {
            for (Path p : tree.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(p);
            }
        }
    }

    @FunctionalInterface
    private interface Damage {
        void apply(Path root) throws IOException;
    }
}
