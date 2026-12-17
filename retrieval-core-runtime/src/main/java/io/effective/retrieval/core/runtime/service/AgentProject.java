package io.effective.retrieval.core.runtime.service;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.IOException;
import java.nio.file.Files;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/** One local agent root. Published state and working-file observations are independent. */
public final class AgentProject {
    private final Path root;
    private final Function<Path, RetrievalStatus> bind;
    private final Map<String, String> plugins;
    private final List<String> tools;
    private final Predicate<String> source, config;
    private final String identity;
    private boolean invalid;
    final SourceHistory history=new SourceHistory();

    public AgentProject(Path root, Function<Path, RetrievalStatus> bind, Map<String, String> plugins,
                        List<String> tools, Predicate<String> source, Predicate<String> config) {
        this.root = root;
        this.bind = bind;
        this.plugins = Map.copyOf(plugins);
        this.tools = List.copyOf(tools);
        this.source = source;
        this.config = config;
        this.identity = fingerprint();
        if (identity == null) throw new IllegalArgumentException("Invalid agent project directory");
    }

    private String fingerprint() {
        try {
            return FileFactCache.contentHash(SourceAccess.identity(root).getBytes(UTF_8)).substring(7);
        } catch (IOException | RuntimeException unavailable) {
            return null;
        }
    }

    public synchronized boolean valid() {
        invalid |= !identity.equals(fingerprint());
        if (invalid) history.clear();
        return !invalid;
    }

    String identity() { return identity; }
    boolean source(String name) { return source.test(name); }
    String publication() {
        return Objects.requireNonNull((String) project(Map.of()).get("generation"));
    }

    public Path root() {
        if (!valid()) throw new IllegalStateException("project_unavailable");
        return root;
    }

    public synchronized Map<String, Object> project(Map<String, Object> args) {
        return project(args,false);
    }
    public synchronized Map<String, Object> project(Map<String, Object> args,boolean behavior) {
        return project(args,behavior,false);
    }

    public synchronized Map<String,Object> project(Map<String,Object> args,boolean behavior,boolean suppressed) {
        if (!valid()) return Map.of("error", "project_unavailable");
        boolean deep = Boolean.TRUE.equals(args.get("health"));
        Object prior = args.get("baseline");
        if (!args.isEmpty() && (!deep || !Set.of("health","baseline").containsAll(args.keySet())
                || args.containsKey("baseline") && !observation(prior))) return Map.of("error", "invalid_request");
        var result = inspect(deep, prior, behavior || suppressed);
        if (!result.containsKey("error")) result.put("capabilities", AgentCapabilities.probe(root).report(tools,behavior,suppressed));
        if (!valid()) return Map.of("error", "project_unavailable");
        return ResponseJson.toJson(result).getBytes(UTF_8).length <= 65536
                ? result : Map.of("error", "response_too_large");
    }

    private static boolean observation(Object prior) {
        return prior instanceof Map<?,?> m && m.size() == 3
                && m.get("generation") instanceof String id && !id.isBlank() && id.length() <= 256
                && m.get("root") instanceof String r && r.matches("[a-f0-9]{64}")
                && m.get("config") instanceof String c && c.matches("[a-f0-9]{64}");
    }

    private Map<String,Object> inspect(boolean deep, Object prior, boolean behavior) {
        var result = new LinkedHashMap<String,Object>();
        result.put("root", root.toString());
        result.put("build", Objects.requireNonNullElse(getClass().getPackage().getImplementationVersion(), "development"));
        result.put("tools", tools);
        result.put("plugins", new java.util.TreeMap<>(plugins));
        result.put("model", behavior ? "qwen_configured" : "unconfigured");
        result.put("freshness", "UNKNOWN");
        if (deep) result.put("health", Map.of("status", "unavailable"));
        var workspace = IndexingCoordinator.workspacePath(root);
        try {
            if (Files.notExists(workspace, NOFOLLOW_LINKS)) result.put("freshness", "MISSING");
            else if (safeWorkspace(workspace)) {
                var state = GenerationPublication.inspect(root);
                if (state.degradedExtraction()) result.put("degradedExtraction", true);
                String gen = state.generation();
                if (gen == null && !state.incomplete()) result.put("freshness", "MISSING");
                if (gen != null && state.reusable() && state.allowsBootstrap()) {
                    var manifest = new IndexingManifestStore().load(IndexingCoordinator.manifestPath(root)).orElseThrow();
                    boolean compatible = manifest.pluginStatuses().size() == plugins.size()
                            && plugins.entrySet().stream().allMatch(installed -> manifest.pluginStatuses().stream()
                            .anyMatch(record -> installed.getKey().equals(record.pluginId())
                                    && installed.getValue().equals(record.version())));
                    if (!compatible) {
                        if (safeWorkspace(workspace) && state.equals(GenerationPublication.inspect(root)))
                            result.put("freshness","STALE");
                        return prior == null ? result : Map.of("error","baseline_unavailable");
                    }
                    var status = bind.apply(root);
                    boolean matches = root.toString().equals(status.projectRoot())
                            && gen.equals(status.artifactGenerationId()) && gen.equals(status.graphGenerationId());
                    boolean fresh = matches && "SUCCEEDED".equals(status.state()) && "FRESH".equals(status.freshness());
                    var health = fresh && deep ? health(workspace, gen, status) : null;
                    if (safeWorkspace(workspace) && state.equals(GenerationPublication.inspect(root))) {
                        if (matches && "STALE".equals(status.freshness())) result.put("freshness", "STALE");
                        if (fresh) {
                            result.put("degradedExtraction", false);
                            result.put("generation", gen);
                            result.put("freshness", "FRESH");
                            if (health != null) result.put("health", health);
                            if (prior instanceof Map<?,?> baseline && health != null && health.containsKey("observation")) {
                                if (!gen.equals(baseline.get("generation")) || !identity.equals(baseline.get("root")))
                                    return Map.of("error", "invalid_baseline");
                                health.put("configChanged", !baseline.equals(health.get("observation")));
                                return result;
                            }
                        }
                    }
                }
            }
        } catch (RuntimeException unavailable) {
            result.put("freshness", "UNKNOWN");
            result.remove("generation");
            if (deep) result.put("health", Map.of("status", "unavailable"));
        }
        return prior == null ? result : Map.of("error", "baseline_unavailable");
    }

    private boolean safeWorkspace(Path workspace) {
        if (!Files.isDirectory(workspace, NOFOLLOW_LINKS)) return false;
        for (String name : List.of("index-publication.json", "index-manifest.json", "fact-cache.json.gz", "graph-snapshot.json")) {
            var path = workspace.resolve(name);
            if (!Files.notExists(path, NOFOLLOW_LINKS) && !regular(path)) return false;
        }
        Path lucene = workspace.resolve("lucene");
        if (Files.notExists(lucene, NOFOLLOW_LINKS)) return true;
        if (!Files.isDirectory(lucene, NOFOLLOW_LINKS)) return false;
        Path artifacts = lucene.resolve("artifacts");
        if (!Files.isDirectory(artifacts, NOFOLLOW_LINKS)) return false;
        try (var entries = Files.newDirectoryStream(artifacts)) {
            int count = 0;
            for (var file : entries) if (++count > 50000 || !regular(file)) return false;
            return true;
        } catch (IOException unavailable) {
            return false;
        }
    }

    private static boolean regular(Path file) {
        try {
            SourceAccess.file(file);
            return true;
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }

    private Map<String,Object> health(Path workspace, String gen, RetrievalStatus status) {
        if (status.completeness() != null && status.completeness().partialWalk())
            return Map.of("status", "incomplete");
        try {
            return AgentInventory.compare(root, workspace, gen, identity, source, config);
        } catch (Exception failure) {
            return Map.of("status", "incomplete");
        }
    }
}
