package io.effective.retrieval.graph.snapshot;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.GraphSnapshotSchemaVersions;
import io.effective.retrieval.core.api.model.Link;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class GraphSnapshotStore {

    /**
     * Feature 383 (FR-004): release any parsed snapshot this store is holding.
     *
     * <p>A no-op here by design — the base store parses per call and retains nothing, so it has
     * nothing to give back. {@link CachingGraphSnapshotStore} overrides it because it does.
     * Declaring it on the base lets {@code RetrievalService.release()} call it through the field's
     * declared type instead of testing {@code instanceof} on a decorator it should not know about.
     *
     * <p>Calling this is always safe and always idempotent: it discards cached state, never
     * on-disk state, and a later {@code load} simply re-parses.
     */
    public void invalidate() {
        // Nothing retained.
    }
    /**
     * Feature 173 (C1, prerequisite for lever a): the snapshot serialization {@link ObjectMapper} is
     * configured with {@link SerializationFeature#ORDER_MAP_ENTRIES_BY_KEYS} so {@code Artifact.fields}
     * / {@code Link.fields} ({@code Map.copyOf}, whose iteration order is non-deterministic ACROSS JVM
     * starts via the JDK {@code ImmutableCollections.SALT32L} re-seed) serialize in SORTED-KEY order.
     * This mirrors {@code ArtifactContentFingerprint}'s {@code TreeMap} discipline and makes the
     * full-rebuild on-disk snapshot byte-deterministic across JVMs (a genuine determinism improvement),
     * AND makes the lever-(a) signature — hashed over these CANONICAL serialized bytes — JVM-stable.
     */
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    private static final JsonFactory JSON_FACTORY = new JsonFactory();

    /**
     * Feature 173 (C1 / Q2 option ii): a fixed sentinel substituted for {@code generationId} when
     * computing the lever-(a) per-artifact / per-link signature, so the 165 provenance generation id
     * (the SOLE byte-identity exclusion, FR-X3) does not perturb the signature.
     */
    public static final String SIGNATURE_GENERATION_SENTINEL = "\0sig-gen\0";

    /**
     * Feature 173 (C1 / Q2 option ii): serialize a single {@link Artifact} through the SAME canonical
     * (sorted-map-entries) {@link ObjectMapper} the snapshot body uses, with {@code generationId}
     * normalized to {@link #SIGNATURE_GENERATION_SENTINEL}. The returned bytes are provably equal to
     * "the canonical snapshot body bytes for this artifact, modulo generationId" on ANY JVM, so a
     * sha256 over them flips on every served-field change except provenance generationId.
     */
    public static byte[] canonicalArtifactBytes(Artifact artifact) {
        Artifact normalized = new Artifact(artifact.id(), artifact.kind(), artifact.module(),
                artifact.name(), artifact.qualifiedName(), artifact.summary(), artifact.searchableText(),
                artifact.sourceLocation(), artifact.fields(), artifact.producer(),
                SIGNATURE_GENERATION_SENTINEL, artifact.evidence());
        try {
            return MAPPER.writeValueAsBytes(normalized);
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to canonical-serialize artifact " + artifact.id(), ex);
        }
    }

    /**
     * Feature 173 (C1 / Q2 option ii): serialize a single {@link Link} through the canonical mapper
     * with {@code generationId} normalized. Covers id, sourceId, targetId, type, confidence, reason,
     * fields, producer, evidence — every serialized link field except provenance generationId.
     */
    public static byte[] canonicalLinkBytes(Link link) {
        Link normalized = new Link(link.id(), link.sourceId(), link.targetId(), link.type(),
                link.confidence(), link.reason(), link.fields(), link.producer(),
                SIGNATURE_GENERATION_SENTINEL, link.evidence());
        try {
            return MAPPER.writeValueAsBytes(normalized);
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to canonical-serialize link " + link.id(), ex);
        }
    }

    /**
     * Feature 054 T025 (FR-009): accepts {@link Collection} rather than
     * {@link List}. Feature 055 T016: thin wrapper over
     * {@link InMemoryGraphSnapshot.Builder}. Returns an interface-typed
     * {@link GraphSnapshot} per FR-001.
     *
     * <p>Builder's {@code addLink} performs the {@code Link.merge} dedup
     * via the key {@code sourceId + "|" + type + "|" + targetId} — verbatim
     * from 054 (per data-model.md §Builder + critique Q3 / FR-013).
     */
    public GraphSnapshot build(String artifactGenerationId, String graphGenerationId,
                                Collection<Artifact> artifacts, Collection<Link> links) {
        return InMemoryGraphSnapshot.builder()
                .artifactGenerationId(artifactGenerationId)
                .graphGenerationId(graphGenerationId)
                .addArtifacts(artifacts)
                .addLinks(links)
                .build();
    }

    /**
     * Feature 054 T026 (FR-011, FR-008a, SC-007, SC-010) + Feature 055
     * T016 (FR-014): streaming {@link JsonGenerator}-based save with
     * atomic rename. Iterates exclusively via the {@link GraphSnapshot}
     * interface — no downcast to {@link InMemoryGraphSnapshot} or
     * implementation internals (audit-tested by
     * {@code GraphSnapshotLinksUnboundedScanCallSiteAuditTest} ensures the
     * {@code linksUnboundedScan()} call here is on a save path, not a
     * retrieval-call path).
     *
     * <p>Adjacency emission rules per FR-013 / SC-004 (byte-identical to
     * 054 output for the same logical input):
     * <ul>
     *   <li>Artifact iteration order = {@link GraphSnapshot#artifacts()}
     *       order (Builder insertion order, post-dedup).</li>
     *   <li>Isolated artifacts (no incident edges in that direction) are
     *       OMITTED from the adjacency JSON.</li>
     *   <li>Per-source neighbor lists are in
     *       {@link GraphSnapshot#neighborsOut(String)} /
     *       {@link GraphSnapshot#neighborsIn(String)} order (CSR insertion
     *       order = Builder addLink order, post {@code Link.merge}).</li>
     * </ul>
     */
    public void save(Path file, GraphSnapshot snapshot) {
        // Feature 173 (lever a): serialize the body ONCE into an in-memory gzip buffer, retain it keyed
        // by the per-JVM digest, and write header(member) || body(member) as a multi-member gzip stream.
        // A union-unchanged incremental run can then re-stamp ONLY the tiny header member and reuse the
        // cached body member — no O(corpus) writeObject. The on-disk bytes are byte-identical to a
        // single-member write because GZIPInputStream transparently concatenates members on load.
        byte[] bodyGz = serializeBodyMember(snapshot);
        writeMembers(file, headerMember(snapshot), bodyGz);
        lastBodyMember = new BodyMemberCache(file.toAbsolutePath(), snapshot.schemaVersion(), bodyGz);
    }

    /**
     * Feature 173 (lever a / FR-A1/A3/A5): body-skip save — re-stamp ONLY the header generation fields
     * (to {@code snapshot}'s current generation) and reuse the prior body bytes (retained in-memory from
     * the prior {@link #save} in this JVM), writing {@code header || body} via the same atomic temp +
     * {@code Files.move} path (so {@code size}/{@code mtime} change and the warm
     * {@code CachingGraphSnapshotStore} cache invalidates).
     *
     * <p>Cold/fresh-JVM fall-back (C1): if no in-memory body buffer is available for this file (no prior
     * {@code save} this JVM), this falls back to a FULL canonical {@link #save} — correctness-safe
     * (byte-identical to a full rebuild via the canonical mapper), just no SC-001 win that run.
     *
     * @return {@code true} iff the body was REUSED (no re-serialize); {@code false} iff it fell back to
     *     a full canonical save.
     */
    public boolean saveReusingBody(Path file, GraphSnapshot snapshot) {
        BodyMemberCache cache = lastBodyMember;
        if (cache == null
                || !cache.file().equals(file.toAbsolutePath())
                || !cache.schemaVersion().equals(snapshot.schemaVersion())) {
            // No reusable in-memory body for this file (cold/fresh JVM, or first save) → full save.
            save(file, snapshot);
            return false;
        }
        writeMembers(file, headerMember(snapshot), cache.bodyGz());
        return true;
    }

    /** Feature 173: gzip-compress the header member: {@code {"schemaVersion":...,...,} } (NO closing brace). */
    private byte[] headerMember(GraphSnapshot snapshot) {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (JsonGenerator gen = JSON_FACTORY.createGenerator(gzip(raw),
                com.fasterxml.jackson.core.JsonEncoding.UTF8)) {
            gen.setCodec(MAPPER);
            // Emit the opening "{" and the three header fields, then flush WITHOUT closing the object.
            // The body member supplies the remaining fields + the closing "}".
            gen.writeRaw("{");
            gen.writeRaw("\"schemaVersion\":");
            gen.writeString(snapshot.schemaVersion());
            gen.writeRaw(",\"artifactGenerationId\":");
            gen.writeString(snapshot.artifactGenerationId());
            gen.writeRaw(",\"graphGenerationId\":");
            gen.writeString(snapshot.graphGenerationId());
            gen.writeRaw(",");
            gen.flush();
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to serialize snapshot header", ex);
        }
        return raw.toByteArray();
    }

    /** Feature 173: gzip-compress the body member: the artifacts/links/adjacency fields + closing "}". */
    private byte[] serializeBodyMember(GraphSnapshot snapshot) {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (JsonGenerator gen = JSON_FACTORY.createGenerator(gzip(raw),
                com.fasterxml.jackson.core.JsonEncoding.UTF8)) {
            gen.setCodec(MAPPER);
            // The header member already emitted {"schemaVersion":...,...,} (with a trailing comma and NO
            // closing brace). The body member continues with the remaining fields. The generator's
            // root context has not seen the "{", so manage the field names manually via writeRaw to keep
            // the byte stream identical to writeSnapshot's continuation.
            gen.writeRaw("\"artifacts\":");
            gen.writeStartArray();
            for (Artifact artifact : snapshot.artifacts()) {
                gen.writeObject(artifact);
            }
            gen.writeEndArray();
            gen.writeRaw(",\"links\":");
            gen.writeStartArray();
            for (Link link : snapshot.linksUnboundedScan()) {
                gen.writeObject(link);
            }
            gen.writeEndArray();
            gen.writeRaw(",");
            writeAdjacencyRaw(gen, "forwardAdjacency", snapshot, true);
            gen.writeRaw(",");
            writeAdjacencyRaw(gen, "reverseAdjacency", snapshot, false);
            gen.writeRaw("}");
            gen.flush();
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to serialize snapshot body", ex);
        }
        return raw.toByteArray();
    }

    /**
     * Feature 502 (FR-004): deflate level for both snapshot members. Level 3 is the knee of zlib's curve
     * (level 4 switches to the slower lazy-match strategy): about 70% less deflate time than the default
     * 6, about 25% larger files. Readers inflate any level, so old and new files stay interchangeable.
     */
    static final int GZIP_LEVEL = 3;

    private static OutputStream gzip(OutputStream sink) {
        try {
            return new LevelGzipOutputStream(sink);
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to open gzip stream", ex);
        }
    }

    /** Feature 502: the JDK writer, framing unchanged, at {@link #GZIP_LEVEL} (set before any input). */
    private static final class LevelGzipOutputStream extends java.util.zip.GZIPOutputStream {
        LevelGzipOutputStream(OutputStream sink) throws IOException {
            super(sink);
            def.setLevel(GZIP_LEVEL);
        }
    }

    /** Feature 173: write two pre-gzipped members concatenated, atomically. */
    private void writeMembers(Path file, byte[] headerGz, byte[] bodyGz) {
        Path absolute = file.toAbsolutePath();
        Path parent = absolute.getParent();
        Path tempPath = null;
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            tempPath = absolute.resolveSibling(absolute.getFileName() + ".tmp."
                    + ProcessHandle.current().pid() + "-" + System.nanoTime());
            try (OutputStream out = new java.io.BufferedOutputStream(Files.newOutputStream(tempPath))) {
                out.write(headerGz);
                out.write(bodyGz);
            }
            try {
                Files.move(tempPath, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                System.err.println("graph_snapshot.atomic_rename_unavailable: " + file
                        + " (filesystem does not support ATOMIC_MOVE; falling back to non-atomic rename)");
                Files.move(tempPath, file, StandardCopyOption.REPLACE_EXISTING);
            }
            tempPath = null;
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to save graph snapshot " + file, ex);
        } finally {
            if (tempPath != null) {
                try {
                    Files.deleteIfExists(tempPath);
                } catch (IOException ignored) {
                    // Best-effort cleanup.
                }
            }
        }
    }

    /** Feature 173: per-JVM retained body member from the most recent {@link #save} (lever-a reuse). */
    private volatile BodyMemberCache lastBodyMember;

    private record BodyMemberCache(Path file, String schemaVersion, byte[] bodyGz) {
    }

    private void writeAdjacencyRaw(JsonGenerator gen, String fieldName, GraphSnapshot snapshot,
            boolean outgoing) throws IOException {
        gen.writeRaw("\"" + fieldName + "\":");
        gen.writeStartObject();
        for (Artifact artifact : snapshot.artifacts()) {
            String id = artifact.id();
            Iterable<String> neighbors = outgoing ? snapshot.neighborsOut(id) : snapshot.neighborsIn(id);
            boolean hasAny = neighbors.iterator().hasNext();
            if (!hasAny) {
                continue;
            }
            gen.writeArrayFieldStart(id);
            for (String neighbor : neighbors) {
                gen.writeString(neighbor);
            }
            gen.writeEndArray();
        }
        gen.writeEndObject();
    }

    public record Generations(String artifactGenerationId, String graphGenerationId) {
    }

    /** The generation header precedes the graph body in the persisted snapshot format. */
    public static java.util.Optional<Generations> peekGenerations(Path file) {
        try (InputStream raw = new java.io.BufferedInputStream(Files.newInputStream(file));
                InputStream in = maybeGunzip(raw);
                JsonParser parser = JSON_FACTORY.createParser(in)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return java.util.Optional.empty();
            }
            String artifact = null;
            String graph = null;
            boolean schema = false;
            for (int fields = 0; fields < 8 && parser.nextToken() == JsonToken.FIELD_NAME; fields++) {
                String field = parser.currentName();
                if (parser.nextToken() != JsonToken.VALUE_STRING) {
                    break;
                }
                switch (field) {
                    case "schemaVersion" -> schema = GraphSnapshotSchemaVersions.GRAPH_SNAPSHOT_V1.equals(parser.getText());
                    case "artifactGenerationId" -> artifact = parser.getText();
                    case "graphGenerationId" -> graph = parser.getText();
                    default -> { }
                }
                if (schema && artifact != null && graph != null) {
                    return java.util.Optional.of(new Generations(artifact, graph));
                }
            }
        } catch (IOException | RuntimeException ex) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.empty();
    }

    /**
     * Feature 054 T016 + Feature 055 T016 (FR-001..FR-005, FR-008b,
     * FR-013, FR-015, FR-018): streaming {@link JsonParser} load that
     * constructs an {@link InMemoryGraphSnapshot} via
     * {@link InMemoryGraphSnapshot.Builder}.
     *
     * <p>Schema-version check (FR-018 / SC-003): any
     * {@code schemaVersion} not equal to
     * {@link GraphSnapshotSchemaVersions#GRAPH_SNAPSHOT_V1} throws
     * {@link GraphSnapshotLoadException}.
     *
     * <p>{@code forwardAdjacency} and {@code reverseAdjacency} entries in
     * the JSON are CONSUMED but DISCARDED: the Builder rebuilds adjacency
     * from {@code addLink} calls. For files written by 054 or 055 (where
     * adjacency JSON is always consistent with the {@code links} array),
     * the loaded snapshot is value-equivalent regardless. Files manually
     * crafted with deliberately inconsistent adjacency JSON (per pre-054
     * {@code MigrationFixtures}) will see Builder-derived adjacency, not
     * the JSON adjacency.
     */
    public GraphSnapshot load(Path file) {
        // Feature 138: auto-detect the on-disk format by the gzip magic bytes (0x1f 0x8b). A 138 snapshot
        // is gzip-framed; a pre-138 (or hand-written) snapshot is plain JSON — both load. GZIPInputStream
        // construction + parse are inside the try/catch so a corrupt/truncated gzip body also raises
        // GraphSnapshotLoadException (error contract unchanged).
        try (InputStream raw = new java.io.BufferedInputStream(Files.newInputStream(file));
                InputStream in = maybeGunzip(raw);
                JsonParser parser = JSON_FACTORY.createParser(in)) {
            return parseSnapshot(parser, file);
        } catch (IOException ex) {
            throw new GraphSnapshotLoadException(
                    "Unable to load graph snapshot " + file + ": " + ex.getMessage(), ex);
        }
    }

    /** Feature 138: peek the leading bytes; wrap in GZIPInputStream on the gzip magic, else read plain. */
    private static InputStream maybeGunzip(InputStream raw) throws IOException {
        raw.mark(2);
        int b0 = raw.read();
        int b1 = raw.read();
        raw.reset();
        boolean gzip = b0 == 0x1f && b1 == 0x8b;
        return gzip ? new java.util.zip.GZIPInputStream(raw) : raw;
    }

    private GraphSnapshot parseSnapshot(JsonParser parser, Path file) throws IOException {
        if (parser.nextToken() != JsonToken.START_OBJECT) {
            throw new GraphSnapshotLoadException(
                    "Unable to load graph snapshot " + file + ": expected JSON object at root");
        }

        Map<String, String> idIntern = new HashMap<>(1 << 17);
        Set<String> seenArtifactIds = new HashSet<>(1 << 17);
        InMemoryGraphSnapshot.Builder builder = InMemoryGraphSnapshot.builder();
        String schemaVersion = null;

        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String fieldName = parser.currentName();
            parser.nextToken();
            switch (fieldName) {
                case "schemaVersion" -> {
                    schemaVersion = parser.getValueAsString();
                    if (schemaVersion == null
                            || !GraphSnapshotSchemaVersions.GRAPH_SNAPSHOT_V1.equals(schemaVersion)) {
                        throw new GraphSnapshotLoadException(
                                "Unable to load graph snapshot " + file + ": expected schemaVersion="
                                        + GraphSnapshotSchemaVersions.GRAPH_SNAPSHOT_V1
                                        + " but was " + schemaVersion);
                    }
                }
                case "artifactGenerationId" -> builder.artifactGenerationId(parser.getValueAsString());
                case "graphGenerationId" -> builder.graphGenerationId(parser.getValueAsString());
                case "artifacts" -> readArtifacts(parser, file, idIntern, seenArtifactIds, builder);
                case "links" -> readLinks(parser, file, idIntern, builder);
                // Adjacency entries: consumed but discarded (Builder rebuilds
                // adjacency from addLink calls per Pass 3/4 in
                // InMemoryGraphSnapshot constructor).
                case "forwardAdjacency", "reverseAdjacency" -> parser.skipChildren();
                default -> parser.skipChildren();
            }
        }

        if (schemaVersion == null) {
            throw new GraphSnapshotLoadException(
                    "Unable to load graph snapshot " + file + ": schemaVersion is required");
        }

        return builder.build();
    }

    private void readArtifacts(JsonParser parser, Path file, Map<String, String> idIntern,
                                Set<String> seenIds, InMemoryGraphSnapshot.Builder builder) throws IOException {
        expectArrayStart(parser, file, "artifacts");
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            Artifact artifact = readArtifact(parser, file, idIntern, seenIds);
            if (artifact == null) {
                continue;
            }
            builder.addArtifact(artifact);
        }
    }

    private Artifact readArtifact(JsonParser parser, Path file,
                                   Map<String, String> idIntern, Set<String> seenIds) throws IOException {
        if (parser.currentToken() != JsonToken.START_OBJECT) {
            throw new GraphSnapshotLoadException(
                    "Unable to load graph snapshot " + file + ": expected JSON object inside artifacts array");
        }
        String id = null;
        String kind = null;
        String module = null;
        String name = null;
        String qualifiedName = null;
        String summary = null;
        String sourceLocation = null;
        Map<String, Object> fields = Map.of();
        String producer = null;
        String generationId = null;
        List<Evidence> evidence = List.of();
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String fieldName = parser.currentName();
            parser.nextToken();
            switch (fieldName) {
                case "id" -> id = parser.getValueAsString();
                case "kind" -> kind = parser.getValueAsString();
                case "module" -> module = parser.getValueAsString();
                case "name" -> name = parser.getValueAsString();
                case "qualifiedName" -> qualifiedName = parser.getValueAsString();
                case "summary" -> summary = parser.getValueAsString();
                case "searchableText" -> parser.skipChildren(); // FR-004: drop.
                case "sourceLocation" -> sourceLocation = parser.getValueAsString();
                case "fields" -> fields = MAPPER.readValue(parser, new TypeReference<Map<String, Object>>() {});
                case "producer" -> producer = parser.getValueAsString();
                case "generationId" -> generationId = parser.getValueAsString();
                case "evidence" -> evidence = MAPPER.readValue(parser, new TypeReference<List<Evidence>>() {});
                default -> parser.skipChildren();
            }
        }
        if (id == null || id.isBlank()) {
            throw new GraphSnapshotLoadException(
                    "Unable to load graph snapshot " + file + ": artifact id is required");
        }
        if (!seenIds.add(id)) {
            System.err.println("graph_snapshot.duplicate_artifact_id: " + id
                    + " (first-wins; subsequent duplicate skipped)");
            return null;
        }
        String internedId = intern(idIntern, id);
        try {
            return new Artifact(internedId, kind, module, name, qualifiedName, summary, "",
                    sourceLocation, fields, producer, generationId, evidence);
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new GraphSnapshotLoadException(
                    "Unable to load graph snapshot " + file + ": invalid artifact " + id + " — " + ex.getMessage(),
                    ex);
        }
    }

    private String intern(Map<String, String> intern, String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        String existing = intern.get(id);
        if (existing != null) {
            return existing;
        }
        intern.put(id, id);
        return id;
    }

    private void readLinks(JsonParser parser, Path file, Map<String, String> idIntern,
                            InMemoryGraphSnapshot.Builder builder) throws IOException {
        expectArrayStart(parser, file, "links");
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            Link link = readLink(parser, file, idIntern);
            if (link != null) {
                builder.addLink(link);
            }
        }
    }

    private Link readLink(JsonParser parser, Path file, Map<String, String> idIntern) throws IOException {
        if (parser.currentToken() != JsonToken.START_OBJECT) {
            throw new GraphSnapshotLoadException(
                    "Unable to load graph snapshot " + file + ": expected JSON object inside links array");
        }
        String id = null;
        String sourceId = null;
        String targetId = null;
        String type = null;
        Confidence confidence = null;
        // Feature 439: the FIRST invalid confidence is kept and never cleared by a later valid
        // duplicate key; it is reported after the loop, once the link id (which may follow) is known.
        String invalidConfidence = null;
        boolean confidenceMissing = false;
        String reason = null;
        Map<String, Object> fields = Map.of();
        String producer = null;
        String generationId = null;
        List<Evidence> evidence = List.of();
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String fieldName = parser.currentName();
            parser.nextToken();
            switch (fieldName) {
                case "id" -> id = parser.getValueAsString();
                case "sourceId" -> sourceId = parser.getValueAsString();
                case "targetId" -> targetId = parser.getValueAsString();
                case "type" -> type = parser.getValueAsString();
                case "confidence" -> {
                    String raw = confidenceText(parser);
                    Confidence parsed = raw == null ? null : parseConfidence(raw);
                    if (parsed == null && invalidConfidence == null && !confidenceMissing) {
                        if (raw == null) {
                            confidenceMissing = true;
                        } else {
                            invalidConfidence = raw;
                        }
                    }
                    confidence = parsed;
                }
                case "reason" -> reason = parser.getValueAsString();
                case "fields" -> fields = MAPPER.readValue(parser, new TypeReference<Map<String, Object>>() {});
                case "producer" -> producer = parser.getValueAsString();
                case "generationId" -> generationId = parser.getValueAsString();
                case "evidence" -> evidence = MAPPER.readValue(parser, new TypeReference<List<Evidence>>() {});
                default -> parser.skipChildren();
            }
        }
        if (invalidConfidence != null || confidenceMissing || confidence == null) {
            throw new GraphSnapshotLoadException("Unable to load graph snapshot " + file + ": invalid link "
                    + label(id) + " — " + (invalidConfidence != null
                            ? "unknown confidence '" + invalidConfidence + "'" : "confidence is required"));
        }
        try {
            return new Link(id, intern(idIntern, sourceId), intern(idIntern, targetId), type,
                    confidence, reason, fields, producer, generationId, evidence);
        } catch (IllegalArgumentException | NullPointerException ex) {
            // Feature 439: the records reject null evidence, null evidence elements and null field
            // values with an NPE, which used to escape the load contract unlocated.
            throw new GraphSnapshotLoadException("Unable to load graph snapshot " + file + ": invalid link "
                    + label(id) + " — " + ex.getMessage(), ex);
        }
    }

    /**
     * Feature 439: the raw text of a {@code confidence} value, or null for JSON null. A structure is
     * CONSUMED and reported by its shape — {@code getValueAsString} would return null for it without
     * advancing, leaving its nested keys to be misread as fields of the enclosing link.
     */
    private static String confidenceText(JsonParser parser) throws IOException {
        JsonToken token = parser.currentToken();
        if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
            parser.skipChildren();
            return token == JsonToken.START_OBJECT ? "<object>" : "<array>";
        }
        return token == JsonToken.VALUE_NULL ? null : parser.getValueAsString();
    }

    /** Case-sensitive enum name, or null when it names no {@link Confidence}. */
    private static Confidence parseConfidence(String raw) {
        try {
            return Confidence.valueOf(raw);
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    private static String label(String id) {
        return id == null || id.isBlank() ? "<unknown id>" : id;
    }

    private void expectArrayStart(JsonParser parser, Path file, String name) throws IOException {
        if (parser.currentToken() != JsonToken.START_ARRAY) {
            throw new GraphSnapshotLoadException(
                    "Unable to load graph snapshot " + file + ": expected JSON array for " + name);
        }
    }
}
