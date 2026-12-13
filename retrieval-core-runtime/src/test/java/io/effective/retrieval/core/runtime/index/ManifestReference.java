package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Feature 495 (T003, plan D4): the PRE-feature manifest read functions, the test oracle for the memoized store.
 * {@code load} and {@code generationId} (with {@code malformed}) are copied verbatim from
 * {@code IndexingManifestStore} at the merge-base {@code 37d096897}; only {@code public} became {@code static} and
 * the mapper is this class's own, configured exactly as the store's was (no deserializer module), so the
 * reference binds from a {@code File} into ordinary mutable untyped values -- the behaviour the memo must equal.
 */
final class ManifestReference {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);

    private ManifestReference() {
    }

    static Optional<IndexingManifest> load(Path file) {
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(MAPPER.readValue(file.toFile(), IndexingManifest.class));
        } catch (IOException ex) {
            throw new IndexingException("Unable to load indexing manifest " + file, ex);
        }
    }

    static String generationId(Path file) {
        if (!Files.exists(file)) {
            return null;
        }
        try (JsonParser parser = MAPPER.getFactory().createParser(file.toFile())) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw malformed(file, "root is not an object");
            }
            String generation = null;
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String name = parser.currentName();
                JsonToken value = parser.nextToken();
                if ("generationId".equals(name)) {
                    if (value != JsonToken.VALUE_STRING) {
                        throw malformed(file, "generationId is not a string");
                    }
                    if (generation != null) {
                        throw malformed(file, "generationId is repeated"); // the record bind rejects it too
                    }
                    generation = parser.getText();
                } else {
                    parser.skipChildren();
                }
            }
            if (parser.currentToken() != JsonToken.END_OBJECT || parser.nextToken() != null) {
                throw malformed(file, "unclosed object or trailing content");
            }
            if (generation == null || generation.isBlank()) {
                throw malformed(file, "generationId is required");
            }
            return generation;
        } catch (IOException ex) {
            throw new IndexingException("Unable to read indexing manifest generation " + file, ex);
        }
    }

    private static IndexingException malformed(Path file, String reason) {
        return new IndexingException("Malformed indexing manifest " + file + ": " + reason, null);
    }

}
