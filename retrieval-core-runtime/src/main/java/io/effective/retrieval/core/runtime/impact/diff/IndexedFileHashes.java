package io.effective.retrieval.core.runtime.impact.diff;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import io.effective.retrieval.core.runtime.index.FileFactCache;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.zip.GZIPInputStream;

/**
 * Feature 531 (plan R5): the indexed content hash of every file, read from the fact cache's {@code contentHash}
 * (SHA-256 of the file's bytes at extraction) by a streaming scan that skips every other entry field.
 */
public final class IndexedFileHashes {

    private static final JsonFactory FACTORY = new JsonFactory();

    private IndexedFileHashes() {
    }

    /**
     * The hashes and the generation that wrote them (the cache header's {@code ownerGenerationId}, {@code null} when
     * the header names none), read in one pass so the two can never come from different files.
     */
    public record Indexed(String ownerGenerationId, Map<String, String> hashes) {
    }

    /** Path → content hash, or empty when the cache is missing or unreadable. */
    public static Optional<Map<String, String>> scan(Path workspace) {
        return scanWithOwner(workspace).map(Indexed::hashes);
    }

    /** As {@link #scan}, with the owning generation from the cache header. */
    public static Optional<Indexed> scanWithOwner(Path workspace) {
        Path file = FileFactCache.cachePath(workspace);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try (InputStream raw = Files.newInputStream(file);
                InputStream in = new GZIPInputStream(raw);
                JsonParser parser = FACTORY.createParser(in)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return Optional.empty();
            }
            Map<String, String> hashes = null;
            String owner = null;
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String field = parser.currentName();
                parser.nextToken();
                if ("entries".equals(field) && parser.currentToken() == JsonToken.START_OBJECT) {
                    hashes = entries(parser);
                } else if ("header".equals(field) && parser.currentToken() == JsonToken.START_OBJECT) {
                    owner = owner(parser);
                } else {
                    parser.skipChildren();
                }
            }
            String ownerGenerationId = owner;
            return Optional.ofNullable(hashes).map(h -> new Indexed(ownerGenerationId, Map.copyOf(h)));
        } catch (IOException | RuntimeException ex) {
            return Optional.empty();
        }
    }

    private static String owner(JsonParser parser) throws IOException {
        String owner = null;
        while (parser.nextToken() == JsonToken.FIELD_NAME) {
            String field = parser.currentName();
            parser.nextToken();
            if ("ownerGenerationId".equals(field) && parser.currentToken() == JsonToken.VALUE_STRING) {
                owner = parser.getText();
            } else {
                parser.skipChildren();
            }
        }
        return owner;
    }

    private static Map<String, String> entries(JsonParser parser) throws IOException {
        Map<String, String> hashes = new HashMap<>();
        while (parser.nextToken() == JsonToken.FIELD_NAME) {
            String path = parser.currentName();
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                parser.skipChildren();
                continue;
            }
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String field = parser.currentName();
                parser.nextToken();
                if ("contentHash".equals(field) && parser.currentToken() == JsonToken.VALUE_STRING) {
                    hashes.put(path, parser.getText());
                } else {
                    parser.skipChildren();
                }
            }
        }
        return hashes;
    }
}
