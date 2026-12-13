package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.module.SimpleModule;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

public class IndexingManifestStore {
    // Feature 495 (plan D2): untyped values (Diagnostic.details) bind frozen, so a memoized manifest shared across
    // requests is unmodifiable at every depth. Deserialization only: save's serialization is unaffected.
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .registerModule(new SimpleModule("frozen-untyped-495").addDeserializer(Object.class,
                    new FrozenUntypedDeserializer()));

    private static final String LOAD_FAILURE = "Unable to load indexing manifest ";
    private static final String GENERATION_FAILURE = "Unable to read indexing manifest generation ";

    private final ManifestMemo memo;

    public IndexingManifestStore() {
        this(ManifestMemo.SHARED);
    }

    IndexingManifestStore(ManifestMemo memo) {
        this.memo = memo;
    }

    public void save(Path file, IndexingManifest manifest) {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tempFile = file.resolveSibling(file.getFileName() + "." + java.util.UUID.randomUUID() + ".tmp");
            MAPPER.writeValue(tempFile.toFile(), manifest);
            moveAtomically(tempFile, file);
        } catch (IOException ex) {
            throw new IndexingException("Unable to save indexing manifest " + file, ex);
        }
    }

    /**
     * Feature 495 (FR-001..FR-003): reads the WHOLE file on every call, and binds it only when its bytes differ
     * from the bytes that last bound successfully at this path; identical bytes return that (deep-frozen) result.
     * A failure is never memoized, so a bad file fails again on every call. A file larger than the memo's entry
     * bound is never read into memory: it takes the pre-feature streaming bind (diff gate r1, Opus Important).
     */
    public Optional<IndexingManifest> load(Path file) {
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        if (overEntryBound(file, LOAD_FAILURE)) {
            try {
                return Optional.of(MAPPER.readValue(file.toFile(), IndexingManifest.class));
            } catch (IOException ex) {
                throw new IndexingException(LOAD_FAILURE + file, ex);
            }
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (IOException ex) {
            throw new IndexingException(LOAD_FAILURE + file, ex);
        }
        IndexingManifest memoized = memo.manifestFor(file, bytes);
        if (memoized != null) {
            return Optional.of(memoized);
        }
        IndexingManifest bound = bind(bytes, file);
        memo.putManifest(file, bytes, bound);
        return Optional.of(bound);
    }

    private static IndexingManifest bind(byte[] bytes, Path file) {
        try {
            return MAPPER.readValue(bytes, IndexingManifest.class);
        } catch (IOException ex) {
            throw new IndexingException(LOAD_FAILURE + file, ex);
        }
    }

    /**
     * Feature 451 (NEW-02): the manifest's top-level {@code generationId}, streamed, never binding the
     * document -- inspection needs nothing else, and binding cost is linear in manifest size (feature 450).
     * The WHOLE document is still walked on every call, so a truncated or trailing-garbage file fails closed;
     * the generation rule is the record constructor's (present, non-blank). Unlike {@link #load} this does NOT
     * check the rest of the schema (unknown properties, the other constructor checks): disclosed in spec 451.
     *
     * @return the generation, or {@code null} only when the file is absent
     * @throws IndexingException on any malformed content or I/O failure
     */
    public String generationId(Path file) {
        if (!Files.exists(file)) {
            return null;
        }
        if (overEntryBound(file, GENERATION_FAILURE)) {
            // Feature 451's stream from the file itself: memory stays O(buffer), whatever the file's size.
            try (JsonParser parser = MAPPER.getFactory().createParser(file.toFile())) {
                return streamGenerationId(parser, file);
            } catch (IOException ex) {
                throw new IndexingException(GENERATION_FAILURE + file, ex);
            }
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (IOException ex) {
            throw new IndexingException(GENERATION_FAILURE + file, ex);
        }
        String memoized = memo.generationFor(file, bytes);
        if (memoized != null) {
            return memoized;
        }
        String generation = parseGenerationId(bytes, file);
        memo.putGeneration(file, bytes, generation);
        return generation;
    }

    /** Feature 451's streaming reader over the bytes {@link #generationId} read. */
    private static String parseGenerationId(byte[] bytes, Path file) {
        try (JsonParser parser = MAPPER.getFactory().createParser(bytes)) {
            return streamGenerationId(parser, file);
        } catch (IOException ex) {
            throw new IndexingException(GENERATION_FAILURE + file, ex);
        }
    }

    /** Feature 451's streaming reader, unchanged: walks the whole document, keeps only the top-level id. */
    private static String streamGenerationId(JsonParser parser, Path file) throws IOException {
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
    }

    /**
     * True when the file is larger than the memo would retain. Size only picks the path; it is never a memo key,
     * and a file that changes size between this stat and the read is still read and compared byte for byte.
     */
    private boolean overEntryBound(Path file, String failure) {
        try {
            return Files.size(file) > memo.maxEntryBytes();
        } catch (IOException ex) {
            throw new IndexingException(failure + file, ex);
        }
    }

    private static IndexingException malformed(Path file, String reason) {
        return new IndexingException("Malformed indexing manifest " + file + ": " + reason, null);
    }

    private void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
