package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Feature 519 — the corpus census for local and anonymous-body types. Gated on a system property, so a normal
 * build never touches a corpus. It runs the production java-source extractor and every java-source link
 * extractor over each corpus and writes, per corpus, a summary plus two sorted TSVs (the scoped artifacts and
 * the links that touch one), so a base and a head run can be diffed line by line.
 *
 * <p>Pass {@code census519.out} as an ABSOLUTE directory: Surefire runs in the module directory.
 *
 * <pre>{@code
 * ./mvnw -q -pl retrieval-plugin-java-source test -Dtest=LocalTypeCensusRunner -Djacoco.skip=true \
 *   -Dcensus519.roots="$HOME/projects/samples/shopizer,$HOME/projects/samples/killbill" \
 *   -Dcensus519.out=$PWD/out/census-head
 * }</pre>
 */
class LocalTypeCensusRunner {

    private static final Set<String> TYPE_KINDS = Set.of(
            "java.class", "java.interface", "java.enum", "java.record", "java.annotation");

    @Test
    @EnabledIfSystemProperty(named = "census519.roots", matches = ".+")
    void writeCensus() throws IOException {
        Path out = Path.of(System.getProperty("census519.out", "census519"));
        Files.createDirectories(out);
        StringBuilder summary = new StringBuilder("corpus\ttypes\tscopedTypes\tscopedArtifacts\t"
                + "dupIdGroups\tdupGroupsWithScoped\tdupScopedSameFile\tdupScopedCrossFile\t"
                + "links\tlinksTouchingScoped\tdanglingTargets\n");
        for (String root : System.getProperty("census519.roots").split(",")) {
            Path path = Path.of(root.trim());
            if (!Files.isDirectory(path)) {
                throw new IllegalStateException("corpus root does not exist: " + path);
            }
            String corpus = path.getFileName().toString();
            summary.append(census(corpus, path, out)).append('\n');
        }
        Files.writeString(out.resolve("summary.tsv"), summary.toString());
    }

    private static String census(String corpus, Path root, Path out) throws IOException {
        Map<String, List<String>> sourceRoots = new LinkedHashMap<>();
        List<String> main = new ArrayList<>();
        List<String> test = new ArrayList<>();
        try (var walk = Files.walk(root, 12)) {
            walk.filter(Files::isDirectory).forEach(dir -> {
                String relative = root.relativize(dir).toString();
                if (relative.endsWith("src/main/java")) {
                    main.add(relative);
                } else if (relative.endsWith("src/test/java")) {
                    test.add(relative);
                }
            });
        }
        sourceRoots.put("java.source", List.copyOf(main));
        sourceRoots.put("java.test", List.copyOf(test));
        ProjectProfile profile = new ProjectProfile(corpus, root, List.of(), List.of("target/**"), Map.of(),
                List.of(), sourceRoots, "census519");
        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(root, profile, p -> true).artifacts();
        if (artifacts.isEmpty()) {
            throw new IllegalStateException("false zero: no artifacts from " + corpus);
        }
        LinkContext context = new LinkContext(profile, query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        List<Link> links = new ArrayList<>();
        for (LinkExtractor extractor : new JavaSourceRetrievalPlugin().linkExtractors()) {
            links.addAll(extractor.extract(context));
        }

        Set<String> ids = new HashSet<>();
        Set<String> scopedIds = new HashSet<>();
        Map<String, List<Artifact>> byId = new TreeMap<>();
        int types = 0;
        int scopedTypes = 0;
        TreeSet<String> scopedRows = new TreeSet<>();
        for (Artifact artifact : artifacts) {
            ids.add(artifact.id());
            byId.computeIfAbsent(artifact.id(), unused -> new ArrayList<>()).add(artifact);
            boolean scoped = Boolean.TRUE.equals(artifact.fields().get(JavaArtifactFields.LOCAL_TYPE));
            if (TYPE_KINDS.contains(artifact.kind())) {
                types++;
                if (scoped) {
                    scopedTypes++;
                }
            }
            if (scoped) {
                scopedIds.add(artifact.id());
                scopedRows.add(artifact.kind() + "\t" + artifact.id() + "\t" + artifact.qualifiedName() + "\t"
                        + file(artifact));
            }
        }
        int dupGroups = 0;
        int dupScoped = 0;
        int dupSameFile = 0;
        int dupCrossFile = 0;
        TreeSet<String> dupRows = new TreeSet<>();
        for (Map.Entry<String, List<Artifact>> entry : byId.entrySet()) {
            if (entry.getValue().size() < 2) {
                continue;
            }
            dupGroups++;
            if (entry.getValue().stream().noneMatch(a -> scopedIds.contains(a.id())
                    && Boolean.TRUE.equals(a.fields().get(JavaArtifactFields.LOCAL_TYPE)))) {
                continue;
            }
            dupScoped++;
            Set<String> files = new TreeSet<>();
            entry.getValue().forEach(a -> files.add(file(a)));
            if (files.size() == 1) {
                dupSameFile++;
            } else {
                dupCrossFile++;
            }
            dupRows.add(entry.getKey() + "\t" + entry.getValue().size() + "\t" + String.join(",", files));
        }
        int touching = 0;
        int dangling = 0;
        TreeSet<String> linkRows = new TreeSet<>();
        TreeSet<String> otherLinkRows = new TreeSet<>();
        Map<String, Integer> touchingByType = new TreeMap<>();
        for (Link link : links) {
            if (!ids.contains(link.targetId()) && link.targetId().startsWith("java.")) {
                dangling++;
            }
            String row = link.type() + "\t" + link.sourceId() + "\t" + link.targetId();
            if (scopedIds.contains(link.sourceId()) || scopedIds.contains(link.targetId())) {
                touching++;
                touchingByType.merge(link.type(), 1, Integer::sum);
                linkRows.add(row);
            } else {
                otherLinkRows.add(row);
            }
        }
        TreeSet<String> otherIds = new TreeSet<>();
        for (Artifact artifact : artifacts) {
            if (!Boolean.TRUE.equals(artifact.fields().get(JavaArtifactFields.LOCAL_TYPE))) {
                otherIds.add(artifact.id());
            }
        }
        Files.write(out.resolve(corpus + ".scoped.tsv"), scopedRows);
        Files.write(out.resolve(corpus + ".dups.tsv"), dupRows);
        Files.write(out.resolve(corpus + ".links.tsv"), linkRows);
        Files.write(out.resolve(corpus + ".nonlocal-ids.tsv"), otherIds);
        Files.write(out.resolve(corpus + ".nonlocal-links.tsv"), otherLinkRows);
        Files.writeString(out.resolve(corpus + ".touching-by-type.txt"), touchingByType.toString() + "\n");
        return corpus + "\t" + types + "\t" + scopedTypes + "\t" + scopedIds.size() + "\t" + dupGroups + "\t"
                + dupScoped + "\t" + dupSameFile + "\t" + dupCrossFile + "\t" + links.size() + "\t" + touching
                + "\t" + dangling;
    }

    private static String file(Artifact artifact) {
        String location = artifact.sourceLocation();
        if (location == null) {
            return "";
        }
        int colon = location.indexOf(':');
        return colon < 0 ? location : location.substring(0, colon);
    }
}
