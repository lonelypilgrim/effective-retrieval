package io.effective.retrieval.core.runtime.service;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import io.effective.retrieval.core.runtime.index.FileFactCache;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;

/** Advisory bounded observations. Never authorizes a subsequent source read. */
final class AgentInventory {
    private static final int MAX_FILE = 2 << 20;
    private final Map<String,String> files = new TreeMap<>(), settings = new TreeMap<>();
    private final Map<String,Integer> modules = new TreeMap<>();
    private int entries, bytes;

    private static void require(boolean value) {
        if (!value) throw new IllegalArgumentException("inventory_incomplete");
    }

    static boolean excluded(String part) {
        return part.startsWith(".") || Set.of("out","target","node_modules","build").contains(part);
    }

    private void walk(Path root, Path dir, int depth, Predicate<String> source, Predicate<String> config)
            throws IOException {
        require(depth <= 32);
        try (var children = Files.newDirectoryStream(dir)) {
            for (Path file : children) {
                require(++entries <= 50000);
                String name = file.getFileName().toString();
                if (excluded(name)) continue;
                require(!name.contains("\\") && name.chars().noneMatch(Character::isISOControl));
                var info = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS);
                if (info.isDirectory()) {
                    walk(root, file, depth + 1, source, config);
                    continue;
                }
                require(info.isRegularFile());
                boolean selected = source.test(name);
                if (!selected && !config.test(name)) continue;
                require(info.size() <= MAX_FILE && (bytes += (int)info.size()) <= (64 << 20)
                        && Files.getAttribute(file, "unix:nlink", NOFOLLOW_LINKS).equals(1));
                String path = root.relativize(file).toString();
                try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
                    byte[] content = input.readNBytes((int)info.size()+1);
                    require(content.length == info.size());
                    (selected ? files : settings).put(path, FileFactCache.contentHash(content));
                }
                if (selected) {
                    int cut = path.startsWith("src/") ? 0 : path.indexOf("/src/");
                    if (cut < 0) cut = path.lastIndexOf('/');
                    modules.merge(cut <= 0 ? "." : path.substring(0,cut), 1, Integer::sum);
                    require(modules.size() <= 64);
                }
            }
        }
    }

    static Map<String,String> published(Path workspace, String generation, Predicate<String> source) throws Exception {
        Path cache = FileFactCache.cachePath(workspace);
        var hashes = new TreeMap<String,String>();
        var digest = IncomingEvidence.digest(cache);
        IncomingEvidence.fileProofs(cache, generation, (path, hash) -> {
            boolean skip = false;
            for (String part : path.split("/", -1)) {
                require(!part.isEmpty() && !part.equals(".") && !part.equals("..") && !part.contains("\\")
                        && !part.contains(":") && part.chars().noneMatch(Character::isISOControl));
                skip |= excluded(part);
            }
            if (skip || !source.test(path.substring(path.lastIndexOf('/')+1))) return;
            require(hash != null && hash.matches("sha256:[0-9a-f]{64}") && hashes.size() < 50000);
            hashes.put(path,hash);
        });
        require(digest.equals(IncomingEvidence.digest(cache)));
        return hashes;
    }

    static Map<String,Object> compare(Path root, Path workspace, String generation, String identity,
                                      Predicate<String> source, Predicate<String> config) throws Exception {
        var first = new AgentInventory();
        first.walk(root, root, 0, source, config);
        var recorded = published(workspace,generation,source);
        var second = new AgentInventory();
        second.walk(root, root, 0, source, config);
        require(first.files.equals(second.files) && first.settings.equals(second.settings));
        int added = 0, changed = 0;
        for (var entry : first.files.entrySet()) {
            String value = recorded.remove(entry.getKey());
            if (value == null) added++;
            else if (!value.equals(entry.getValue())) changed++;
        }
        var result = new LinkedHashMap<String,Object>();
        result.put("status", added + changed + recorded.size() == 0 ? "current" : "changed");
        result.put("added", added);
        result.put("changed", changed);
        result.put("removed", recorded.size());
        result.put("modules", first.modules);
        String digest = FileFactCache.contentHash(new com.fasterxml.jackson.databind.ObjectMapper()
                .writeValueAsBytes(first.settings)).substring(7);
        result.put("observation", Map.of("root", identity, "generation", generation, "config", digest));
        return result;
    }
}
