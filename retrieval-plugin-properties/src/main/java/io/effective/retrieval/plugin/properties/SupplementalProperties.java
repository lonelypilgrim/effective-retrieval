package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.IndexingAbort;
import io.effective.retrieval.core.api.plugin.sdk.PrunedDirectoryNames;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/** A nonrecursive supplement. The same bounded inventory precedes both cache reuse and content reads. */
final class SupplementalProperties {
    static final String LIMITED = "properties.discovery_limited";
    static final String FAILED = "properties.discovery_changed";
    private static final int MAX_BYTES = 256 * 1024;
    private static final int MAX_FILES = 128;
    private static final String WEB = "src/main/webapp/WEB-INF";
    private static final LinkOption NO_LINKS = LinkOption.NOFOLLOW_LINKS;
    private final Map<String,Integer> limits = new TreeMap<>();
    private final TreeMap<String,Boolean> candidates = new TreeMap<>();

    private static boolean enabled(ProjectProfile profile) {
        return profile != null && profile.profileAbsent() && profile.projectRoot() != null
                && profile.pluginSettings().isEmpty();
    }

    static String fingerprint(ProjectProfile profile) {
        return enabled(profile) ? new SupplementalProperties().scan(profile,null,null,null,List.of()) : "";
    }

    static void extract(Path root, ExtractionContext context, List<Path> roots, Predicate<String> accept,
                        BiConsumer<String,List<String>> consume) {
        if (context == null || !enabled(context.projectProfile()) || context.indexInputFingerprint().isEmpty()) return;
        var profile = context.projectProfile();
        if (!root.toAbsolutePath().normalize().equals(profile.projectRoot().toAbsolutePath().normalize())) throw abort();
        new SupplementalProperties().scan(profile, context, accept, consume, roots);
    }

    private String scan(ProjectProfile profile, ExtractionContext context, Predicate<String> accept,
                        BiConsumer<String,List<String>> consume, List<Path> roots) {
        Path base = profile.projectRoot().toAbsolutePath().normalize();
        try (var dir = Files.newDirectoryStream(base)) {
            if (dir instanceof SecureDirectoryStream<Path> secure) {
                collect(secure, base, "");
                collect(secure, base, "conf");
                collect(secure, base, WEB);
                for (String module : modules(profile)) collect(secure, base, module + "/" + WEB);
            } else {
                limited("unsupportedFilesystem");
            }
            String fingerprint = digest();
            if (context == null) return fingerprint;
            if (!fingerprint.equals(context.indexInputFingerprint())) throw abort();
            for (var entry : candidates.entrySet()) {
                Path relative = base.getFileSystem().getPath(entry.getKey());
                if (roots.stream().anyMatch(base.resolve(relative)::startsWith)) continue;
                if (entry.getValue()) {
                    limited("bytes");
                    continue;
                }
                int prior = context.diagnostics().size();
                if (!accept.test(entry.getKey())) {
                    if (context.diagnostics().size() != prior) throw abort();
                    continue;
                }
                var secure = (SecureDirectoryStream<Path>) dir;
                read(secure, relative, 0, consume);
            }
            // A content-derived aggregate warning depends on unchanged files too. Recompute it
            // on the next edit until all inputs fit. Metadata-only limits are checked on every run.
            if (limits.containsKey("lines")) context.recordProjectInputDependence();
            if (!limits.isEmpty()) {
                context.emit(new Diagnostic(LIMITED, DiagnosticSeverity.WARN,
                        "Supplemental properties discovery was limited.", List.of(), null, List.of(),
                        "Configure explicit resource roots for omitted locations.", profile.profileHash(),
                        "properties", Map.of("limits",Map.copyOf(limits))));
            }
            return fingerprint;
        } catch (IOException | DirectoryIteratorException | SecurityException ex) {
            throw abort();
        }
    }

    private List<String> modules(ProjectProfile profile) {
        var main = profile.sourceRoots().getOrDefault("resource.main",List.of());
        var java = profile.sourceRoots().getOrDefault("java.source",List.of());
        if ((long) main.size() + java.size() > 2048) {
            limited("roots");
            return List.of();
        }
        var names = new TreeSet<String>();
        for (String root : main) module(names,root,"/src/main/resources");
        for (String root : java) module(names,root,"/src/main/java");
        if (names.size() > 64) limited("modules");
        return names.stream().limit(64).toList();
    }

    private static void module(Set<String> names, String root, String suffix) {
        if (!root.endsWith(suffix) || root.startsWith("/") || root.contains("\\") || root.contains(":")) return;
        String name = root.substring(0,root.length()-suffix.length());
        String[] parts = name.split("/",-1);
        if (parts.length > 64) return;
        for (String part : parts) {
            if (part.isBlank() || PrunedDirectoryNames.isPruned(part) || part.equals("generated")
                    || part.equals("generated-sources") || part.chars().anyMatch(Character::isISOControl)) return;
        }
        names.add(name);
    }

    private void collect(SecureDirectoryStream<Path> root, Path base, String name) throws IOException {
        Path relative = base.getFileSystem().getPath(name);
        collect(root, relative, name.isEmpty() ? relative.getNameCount() : 0);
    }

    private void collect(SecureDirectoryStream<Path> dir, Path path, int depth) throws IOException {
        if (depth < path.getNameCount()) {
            Path part = path.getName(depth);
            try {
                if (!attributes(dir,part).isDirectory()) return;
            } catch (NoSuchFileException absent) {
                return;
            }
            try (var child = dir.newDirectoryStream(part,NO_LINKS)) {
                collect(child,path,depth+1);
            }
            return;
        }
        var names = new ArrayList<Path>();
        int count = 0;
        for (Path item : dir) {
            if (++count > 4096) {
                limited("directoryEntries");
                return;
            }
            String name = item.getFileName().toString();
            if (!name.startsWith(".") && name.endsWith(".properties") && !name.contains("\\")
                    && !name.contains(":") && name.chars().noneMatch(Character::isISOControl)) {
                names.add(item.getFileName());
            }
        }
        for (Path leaf : names) {
            BasicFileAttributes attr = attributes(dir,leaf);
            if (!attr.isRegularFile()) continue;
            String key = path.resolve(leaf).toString();
            candidates.put(key, attr.size() > MAX_BYTES);
            if (candidates.size() > MAX_FILES) {
                candidates.pollLastEntry();
                limited("files");
            }
        }
    }

    private static BasicFileAttributes attributes(SecureDirectoryStream<Path> dir, Path part) throws IOException {
        return dir.getFileAttributeView(part,BasicFileAttributeView.class,NO_LINKS).readAttributes();
    }

    private void read(SecureDirectoryStream<Path> dir, Path path, int depth,
                      BiConsumer<String,List<String>> consume) throws IOException {
        Path part = path.getName(depth);
        if (depth + 1 < path.getNameCount()) {
            try (var child = dir.newDirectoryStream(part,NO_LINKS)) {
                read(child,path,depth+1,consume);
            }
            return;
        }
        if (!attributes(dir,part).isRegularFile()) throw abort();
        try (var channel = dir.newByteChannel(part,Set.of(StandardOpenOption.READ,NO_LINKS))) {
            byte[] bytes = Channels.newInputStream(channel).readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw abort();
            var lines = new String(bytes,StandardCharsets.ISO_8859_1).lines().limit(513).toList();
            if (lines.size() > 512) limited("lines");
            else consume.accept(path.toString(), lines);
        }
    }

    private void limited(String reason) {
        limits.merge(reason,1,Integer::sum);
    }

    private String digest() {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(limits.toString().getBytes(StandardCharsets.UTF_8));
            candidates.forEach((path, large) -> {
                digest.update((byte) 0);
                digest.update(path.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) (large ? 1 : 2));
            });
            return "direct-v1:" + HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static IndexingAbort abort() {
        return new IndexingAbort(new Diagnostic(FAILED, DiagnosticSeverity.ERROR,
                "Could not verify supplemental property inputs.", List.of(), null, List.of(),
                "Check directory access and retry indexing on a stable project.", "artifacts-1",
                "properties", Map.of()));
    }
}
