package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Feature 157 (FR-001, D1): the per-file fact cache persisted at
 * {@code <workspace>/.effective-retrieval/fact-cache.json.gz} alongside the manifest/snapshot.
 *
 * <p>KEY = project-root-relative path; VALUE = the materialized artifacts + raw (pre-dangling-drop)
 * links a file produced + its producer plugin ids + its emitted artifact ids + the SHA-256 of the
 * file's content at extraction time. Storing whole artifacts lets the incremental path reload
 * unchanged files WITHOUT re-extraction (the snapshot drops {@code searchableText}, so it cannot
 * re-materialize artifacts; D1).
 *
 * <p>The HEADER carries the cache schema version, the Lucene index schema version, the active
 * plugin-id set, and the from-scratch {@link ProfileInputHash}. A header mismatch on load forces a
 * full-rebuild fallback (D10). The cache is written by BOTH the full and incremental paths (FR-001).
 *
 * <p>Persistence mirrors {@link io.effective.retrieval.graph.snapshot.GraphSnapshotStore}: gzip +
 * temp file + ATOMIC_MOVE (with a non-atomic-FS fallback). {@link GZIPOutputStream} writes a fixed
 * header (MTIME=0) and Deflate is deterministic, so identical input ⇒ identical bytes.
 */
public final class FileFactCache {

    // Feature 252 (FR-005): per-class JUL logger for swallowed temp-cleanup diagnostics. JUL defaults to
    // stderr (no ConsoleHandler/stdout sink) so MCP stdio JSON-RPC framing is not corrupted (FR-009).
    private static final java.util.logging.Logger LOG =
            java.util.logging.Logger.getLogger(FileFactCache.class.getName());

    /**
     * The current fact-cache format version (bumped if the on-disk record shape changes). Feature 163
     * bumped 157.1 → 163.1 to add the persisted resolution-key reverse index; a pre-163 cache mismatches
     * the header and forces a one-time full rebuild via {@code cache_schema_mismatch} (waiver-acceptable).
     */
    public static final String CACHE_SCHEMA_VERSION = "173.1";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** Feature 173 (lever b): the streaming JSON factory for the token-level cache loader. */
    private static final JsonFactory STREAM_FACTORY = new JsonFactory();

    private FileFactCache() {
    }

    /** The fact-cache header (FR-001/FR-009): the keys that gate incremental engagement. */
    public record CacheHeader(
            String cacheSchemaVersion,
            String indexSchemaVersion,
            List<String> activePluginIds,
            String profileInputHash,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            String ownerGenerationId,
            // Feature 517 (FR-011): the plugins whose extraction in this generation read another project file
            // (an annotation constant folded from it, or a name no file bound). The next run drops them from
            // the per-file-safe set and from type-domain snapshot reuse. Absent (any older cache) reads as empty.
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
            List<String> crossFileProducerIds
    ) {
        public CacheHeader(String cacheSchemaVersion, String indexSchemaVersion,
                List<String> activePluginIds, String profileInputHash) {
            this(cacheSchemaVersion, indexSchemaVersion, activePluginIds, profileInputHash, null, List.of());
        }

        public CacheHeader(String cacheSchemaVersion, String indexSchemaVersion,
                List<String> activePluginIds, String profileInputHash, String ownerGenerationId) {
            this(cacheSchemaVersion, indexSchemaVersion, activePluginIds, profileInputHash, ownerGenerationId,
                    List.of());
        }

        public CacheHeader {
            activePluginIds = activePluginIds == null ? List.of() : List.copyOf(activePluginIds);
            crossFileProducerIds = crossFileProducerIds == null ? List.of()
                    : List.copyOf(new java.util.TreeSet<>(crossFileProducerIds));
        }
    }

    /** One indexed file's facts (FR-001). */
    public record FileFactEntry(
            String contentHash,
            List<Artifact> materializedArtifacts,
            List<Link> rawLinks,
            List<String> producerPluginIds,
            List<String> artifactIds
    ) {
        public FileFactEntry {
            materializedArtifacts = materializedArtifacts == null ? List.of() : List.copyOf(materializedArtifacts);
            rawLinks = rawLinks == null ? List.of() : List.copyOf(rawLinks);
            producerPluginIds = producerPluginIds == null ? List.of() : List.copyOf(producerPluginIds);
            artifactIds = artifactIds == null ? List.of() : List.copyOf(artifactIds);
        }
    }

    /**
     * Feature 164 (FR-002/FR-004/FR-012): an UNSAFE plugin's COMPLETE prior-run extraction output, keyed
     * by producer plugin id, persisted so a no-type-domain-change incremental run can reuse it wholesale
     * (skip re-extraction).
     *
     * <ul>
     *   <li>{@code artifacts} — the plugin's complete PRE-dedup (post-role) artifact list, sourced from
     *       {@code rawArtifacts} grouped by {@link Artifact#producer()}. Storing the pre-dedup raw list is
     *       the completeness hinge (FR-004): it includes library-resolved logical-name artifacts (no
     *       on-disk file) the per-file fact cache deliberately drops AND artifacts a full rebuild would
     *       dedup-merge into another file's survivor.</li>
     *   <li>{@code diagnostics} — the plugin's prior-run extraction diagnostics, reused (re-stamped to the
     *       current run's generationId by the coordinator) so a skipped plugin's manifest diagnostics
     *       equal a full rebuild's (FR-012).</li>
     * </ul>
     */
    public record PluginExtractionSnapshot(
            List<Artifact> artifacts,
            List<Diagnostic> diagnostics
    ) {
        public PluginExtractionSnapshot {
            artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
            diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
        }
    }

    /**
     * The whole cache: header + per-relpath entries + the indexes and signatures later features added.
     *
     * <p>Feature 356 removed feature 157's target-id reverse-index component. It was never read, and
     * the bounded-relink follow-on its javadoc reserved it for shipped as feature 163 against
     * {@link ResolutionKeyIndex} instead — keyed on resolution keys, because an id-touch-keyed closure
     * is unsound for that purpose. Its absence is tolerated by both readers rather than versioned:
     * {@code CACHE_SCHEMA_VERSION} deliberately did NOT move, so an existing cache keeps working and a
     * rollback keeps working, and {@code FactCachePreRemovalFixtureTest} pins both directions.
     * The removed name is deliberately not written here: SC-006 makes a source grep for it the binding
     * form of "all of it is gone", and a comment that mentions it defeats that check for no gain.
     *
     * <p>Feature 164: {@code unsafePluginSnapshots} carries each skip-eligible unsafe plugin's complete
     * prior-run artifact+diagnostic output (keyed by producer plugin id) for wholesale reuse on a
     * no-type-domain-change incremental run.
     */
    public record CacheContents(
            CacheHeader header,
            Map<String, FileFactEntry> entries,
            Map<String, List<String>> resolutionKeyIndex,
            List<String> boundedLinkTypes,
            Map<String, PluginExtractionSnapshot> unsafePluginSnapshots,
            Map<String, String> committedContentFingerprints,
            // Feature 173 (lever a): the prior run's persisted snapshot-body digest (basis for the
            // "union unchanged" body-skip decision). Empty/absent → conservative full body re-serialize.
            String committedSnapshotSignature,
            // Feature 173 (rider c): the prior run's persisted clustering-projection digest (present only
            // when clustering was enabled). Empty/absent → conservative re-cluster.
            String clusteringProjectionSignature
    ) {
        public CacheContents {
            entries = entries == null ? Map.of() : Map.copyOf(entries);
            resolutionKeyIndex = resolutionKeyIndex == null ? Map.of() : Map.copyOf(resolutionKeyIndex);
            boundedLinkTypes = boundedLinkTypes == null ? List.of() : List.copyOf(boundedLinkTypes);
            unsafePluginSnapshots = unsafePluginSnapshots == null
                    ? Map.of() : Map.copyOf(unsafePluginSnapshots);
            committedContentFingerprints = committedContentFingerprints == null
                    ? Map.of() : Map.copyOf(committedContentFingerprints);
            committedSnapshotSignature = committedSnapshotSignature == null ? "" : committedSnapshotSignature;
            clusteringProjectionSignature = clusteringProjectionSignature == null
                    ? "" : clusteringProjectionSignature;
        }

        /**
         * Back-compat constructor (pre-164 call shape, 5-arg): later-feature maps/signatures default to
         * empty. Used by the {@link #of} convenience and any caller that does not source them.
         */
        public CacheContents(
                CacheHeader header,
                Map<String, FileFactEntry> entries,
                Map<String, List<String>> resolutionKeyIndex,
                List<String> boundedLinkTypes
        ) {
            this(header, entries, resolutionKeyIndex, boundedLinkTypes, Map.of(), Map.of(),
                    "", "");
        }

        /** Feature 164 call shape (6-arg): later-feature maps/signatures default to empty. */
        public CacheContents(
                CacheHeader header,
                Map<String, FileFactEntry> entries,
                Map<String, List<String>> resolutionKeyIndex,
                List<String> boundedLinkTypes,
                Map<String, PluginExtractionSnapshot> unsafePluginSnapshots
        ) {
            this(header, entries, resolutionKeyIndex, boundedLinkTypes,
                    unsafePluginSnapshots, Map.of(), "", "");
        }

        /** Feature 165 call shape (7-arg): the 173 signatures default to empty. */
        public CacheContents(
                CacheHeader header,
                Map<String, FileFactEntry> entries,
                Map<String, List<String>> resolutionKeyIndex,
                List<String> boundedLinkTypes,
                Map<String, PluginExtractionSnapshot> unsafePluginSnapshots,
                Map<String, String> committedContentFingerprints
        ) {
            this(header, entries, resolutionKeyIndex, boundedLinkTypes,
                    unsafePluginSnapshots, committedContentFingerprints, "", "");
        }
    }

    public static Path cachePath(Path workspace) {
        return workspace.resolve("fact-cache.json.gz");
    }

    /**
     * Feature 251 (FR-004/FR-011): a header-ONLY peek that returns the persisted
     * {@link CacheHeader#profileInputHash()} for {@code workspace} WITHOUT ever DESERIALIZING the cache
     * {@code entries} into objects. Mirrors {@link #loadStreaming}'s token-stream reader and is
     * FIELD-ORDER-AGNOSTIC — it locates the {@code header} object wherever it appears and
     * {@code skipChildren()}s every other top-level field, so {@code entries} is never materialized.
     * Cost note: {@link #save} writes {@code header} FIRST, so on the normal/supported path the read
     * stops right after the header and is bounded by header size. On the adversarial path where
     * {@code entries} precedes {@code header}, {@code skipChildren()} must still SCAN (token-walk, not
     * deserialize) the preceding subtree, so raw I/O can be proportional to cache size there — but the
     * expensive {@code FileFactEntry} object materialization is avoided on every path.
     *
     * <p>Fail-soft (R-1/R-2): returns {@link Optional#empty()} — and NEVER throws — for an absent cache
     * file, a corrupt/truncated gzip or JSON, a missing/unreadable header, or a null/blank
     * {@code profileInputHash}. A non-blank value is returned VERBATIM (no {@code "sha256:"} format
     * validation — FR-010).
     */
    public static Optional<String> peekProfileInputHash(Path workspace) {
        return peekHeader(workspace).map(CacheHeader::profileInputHash).filter(value -> !value.isBlank());
    }

    static Optional<CacheHeader> peekHeader(Path workspace) {
        Path file = cachePath(workspace);
        try (InputStream raw = Files.newInputStream(file);
                InputStream in = new GZIPInputStream(raw);
                JsonParser parser = STREAM_FACTORY.createParser(in)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return Optional.empty();
            }
            for (JsonToken token; (token = parser.nextToken()) == JsonToken.FIELD_NAME;) {
                String field = parser.currentName();
                parser.nextToken();
                if ("header".equals(field)) {
                    return Optional.ofNullable(MAPPER.readValue(parser, CacheHeader.class));
                }
                parser.skipChildren();
            }
        } catch (IOException | RuntimeException ex) {
            return Optional.empty();
        }
        return Optional.empty();
    }

    /** SHA-256 of raw file bytes, {@code "sha256:" + hex} — the {@link GenerationFreshnessService} form. */
    public static String contentHash(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return "sha256:" + HexFormat.of().formatHex(digest.digest(bytes == null ? new byte[0] : bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** SHA-256 of a file's content on disk; empty Optional if the file cannot be read. */
    public static Optional<String> contentHash(Path file) {
        try {
            return Optional.of(contentHash(Files.readAllBytes(file)));
        } catch (IOException ex) {
            return Optional.empty();
        }
    }

    /**
     * Loads the cache from {@code workspace}. Returns empty when the cache is absent, unreadable, or
     * corrupt (each of which drives a full-rebuild fallback — D10). The header is NOT validated here;
     * the caller compares the header against the current run's inputs (so a mismatch yields a NAMED
     * diagnostic rather than a silent empty).
     */
    public static Optional<CacheContents> load(Path workspace) {
        Path file = cachePath(workspace);
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try (InputStream raw = Files.newInputStream(file);
                InputStream in = new GZIPInputStream(raw)) {
            JsonNode root = MAPPER.readTree(in);
            if (root == null || !root.isObject()) {
                return Optional.empty();
            }
            JsonNode headerNode = root.get("header");
            if (headerNode == null || !headerNode.isObject()) {
                return Optional.empty();
            }
            CacheHeader header = MAPPER.convertValue(headerNode, CacheHeader.class);
            Map<String, FileFactEntry> entries = new LinkedHashMap<>();
            JsonNode entriesNode = root.get("entries");
            if (entriesNode != null && entriesNode.isObject()) {
                var fieldNames = entriesNode.fieldNames();
                while (fieldNames.hasNext()) {
                    String relpath = fieldNames.next();
                    entries.put(relpath, readEntry(entriesNode.get(relpath)));
                }
            }
            Map<String, List<String>> resolutionKeyIndex = root.has("resolutionKeyIndex")
                    ? MAPPER.convertValue(root.get("resolutionKeyIndex"),
                            new TypeReference<Map<String, List<String>>>() {})
                    : Map.of();
            List<String> boundedLinkTypes = root.has("boundedLinkTypes")
                    ? MAPPER.convertValue(root.get("boundedLinkTypes"), new TypeReference<List<String>>() {})
                    : List.of();
            // Feature 164: the per-plugin complete-artifact snapshots (absent/null in a pre-164 cache →
            // empty map → every unsafe plugin re-extracts, no skip; the bumped CACHE_SCHEMA_VERSION makes a
            // pre-164 cache mismatch the header and force a full rebuild anyway, so this is belt-and-braces).
            Map<String, PluginExtractionSnapshot> unsafePluginSnapshots =
                    root.has("unsafePluginSnapshots") && root.get("unsafePluginSnapshots").isObject()
                            ? MAPPER.convertValue(root.get("unsafePluginSnapshots"),
                                    new TypeReference<Map<String, PluginExtractionSnapshot>>() {})
                            : Map.of();
            // Feature 165 (T003): the persisted per-id committed content fingerprints (id → hash). Absent
            // or null (pre-165 cache, or a node that omitted it) → empty map → the incremental run takes
            // the conservative full-union fallback (FR-007). The bumped CACHE_SCHEMA_VERSION also makes a
            // pre-165 cache mismatch the header and force a full rebuild anyway (belt-and-braces).
            Map<String, String> committedContentFingerprints =
                    root.has("committedContentFingerprints") && root.get("committedContentFingerprints").isObject()
                            ? MAPPER.convertValue(root.get("committedContentFingerprints"),
                                    new TypeReference<Map<String, String>>() {})
                            : Map.of();
            // Feature 173 (lever a / rider c, O3): the two new persisted signatures. Absent / null /
            // non-textual (pre-173 cache, or a node that omitted it) → empty string → the conservative
            // full body re-serialize (lever a) / re-cluster (rider c) fallback. NEVER a crash. The bumped
            // CACHE_SCHEMA_VERSION also makes a pre-173 cache mismatch the header and force a full rebuild
            // anyway (belt-and-braces).
            String committedSnapshotSignature =
                    root.has("committedSnapshotSignature") && root.get("committedSnapshotSignature").isTextual()
                            ? root.get("committedSnapshotSignature").asText()
                            : "";
            String clusteringProjectionSignature =
                    root.has("clusteringProjectionSignature")
                            && root.get("clusteringProjectionSignature").isTextual()
                            ? root.get("clusteringProjectionSignature").asText()
                            : "";
            return Optional.of(new CacheContents(header, entries, resolutionKeyIndex,
                    boundedLinkTypes, unsafePluginSnapshots, committedContentFingerprints,
                    committedSnapshotSignature, clusteringProjectionSignature));
        } catch (IOException | RuntimeException ex) {
            // Corrupt/truncated gzip, schema drift, or an unreadable record → treat as no cache.
            return Optional.empty();
        }
    }

    /**
     * Feature 173 (lever b, Seam B / FR-X4): the structured, deterministic signal of how eagerly the
     * streaming load materialized per-file {@code materializedArtifacts}. {@code materializedEntryCount}
     * = entries whose materialized array was deserialized; {@code skippedEntryCount} = entries whose
     * materialized array was {@code skipChildren()}'d; {@code treeBuildAvoided} = true when the streaming
     * token loader ran (false on the eager {@link #load} fallback).
     */
    public static final class LoadSeam {
        public int materializedEntryCount;
        public int skippedEntryCount;
        public boolean treeBuildAvoided;
        public boolean streamingLoadUsed;
    }

    /**
     * Feature 173 (lever b, FR-B1 / Q3 approach y): a streaming {@link JsonParser} token loader that
     * AVOIDS the full {@code readTree} tree build and {@code skipChildren()}s the {@code materializedArtifacts}
     * array for any UNCHANGED-file entry with NO safe producer ({@code producerPluginIds ∩ safeProducers == ∅}).
     *
     * <p>CHANGED-FILE CARVE-OUT (C2 / FR-X5): for any entry whose relpath ∈ {@code forceMaterializeFiles}
     * the materialized array is materialized UNCONDITIONALLY (independent of the safe-producer test),
     * because 163's bounded-relink closure reads it for every changed file. Skipping a changed,
     * no-safe-producer entry would starve that closure.
     *
     * <p>Observationally equivalent to {@link #load} (FR-B2): a skipped entry's {@code materializedArtifacts}
     * is left EMPTY, and such an entry is — by construction — only ever an UNCHANGED file owned solely by
     * unsafe producers, whose materialized artifacts the incremental reload loop filters out anyway
     * (its {@code Artifact.producer()} is not in {@code safeProducers}). Falls back to the full eager
     * {@link #load} on ANY ambiguity (FR-B5).
     */
    public static Optional<CacheContents> loadStreaming(Path workspace, Set<String> safeProducers,
            Set<String> forceMaterializeFiles, LoadSeam seam) {
        Path file = cachePath(workspace);
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        Set<String> safe = safeProducers == null ? Set.of() : safeProducers;
        Set<String> force = forceMaterializeFiles == null ? Set.of() : forceMaterializeFiles;
        try (InputStream raw = Files.newInputStream(file);
                InputStream in = new GZIPInputStream(raw);
                JsonParser parser = STREAM_FACTORY.createParser(in)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return load(workspace); // not the expected shape → conservative eager fallback (FR-B5).
            }
            CacheHeader header = null;
            Map<String, FileFactEntry> entries = new LinkedHashMap<>();
            Map<String, List<String>> resolutionKeyIndex = Map.of();
            List<String> boundedLinkTypes = List.of();
            Map<String, PluginExtractionSnapshot> unsafePluginSnapshots = Map.of();
            Map<String, String> committedContentFingerprints = Map.of();
            String committedSnapshotSignature = "";
            String clusteringProjectionSignature = "";

            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                parser.nextToken();
                switch (field) {
                    case "header" -> header = MAPPER.readValue(parser, CacheHeader.class);
                    case "entries" -> readEntriesStreaming(parser, entries, safe, force, seam);
                    case "resolutionKeyIndex" -> resolutionKeyIndex = MAPPER.readValue(parser,
                            new TypeReference<Map<String, List<String>>>() {});
                    case "boundedLinkTypes" -> boundedLinkTypes = MAPPER.readValue(parser,
                            new TypeReference<List<String>>() {});
                    case "unsafePluginSnapshots" -> unsafePluginSnapshots = MAPPER.readValue(parser,
                            new TypeReference<Map<String, PluginExtractionSnapshot>>() {});
                    case "committedContentFingerprints" -> committedContentFingerprints = MAPPER.readValue(
                            parser, new TypeReference<Map<String, String>>() {});
                    case "committedSnapshotSignature" -> committedSnapshotSignature =
                            parser.getValueAsString("");
                    case "clusteringProjectionSignature" -> clusteringProjectionSignature =
                            parser.getValueAsString("");
                    default -> parser.skipChildren();
                }
            }
            if (header == null) {
                return load(workspace); // missing header → eager fallback (FR-B5).
            }
            seam.treeBuildAvoided = true;
            seam.streamingLoadUsed = true;
            return Optional.of(new CacheContents(header, entries, resolutionKeyIndex,
                    boundedLinkTypes, unsafePluginSnapshots, committedContentFingerprints,
                    committedSnapshotSignature, clusteringProjectionSignature));
        } catch (IOException | RuntimeException ex) {
            // ANY ambiguity / corruption → conservative eager fallback (FR-B5); never a partial union.
            return load(workspace);
        }
    }

    private static void readEntriesStreaming(JsonParser parser, Map<String, FileFactEntry> entries,
            Set<String> safeProducers, Set<String> forceMaterializeFiles, LoadSeam seam) throws IOException {
        if (parser.currentToken() != JsonToken.START_OBJECT) {
            parser.skipChildren();
            return;
        }
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String relpath = parser.currentName();
            parser.nextToken(); // START_OBJECT of the entry
            entries.put(relpath, readEntryStreaming(parser, relpath, safeProducers,
                    forceMaterializeFiles, seam));
        }
    }

    private static FileFactEntry readEntryStreaming(JsonParser parser, String relpath,
            Set<String> safeProducers, Set<String> forceMaterializeFiles, LoadSeam seam) throws IOException {
        String contentHash = null;
        List<String> producerPluginIds = List.of();
        List<String> artifactIds = List.of();
        List<Link> rawLinks = List.of();
        List<Artifact> materializedArtifacts = List.of();
        boolean materializedSkipped = false;
        // The save layout (orderedEntry) emits producerPluginIds BEFORE materializedArtifacts, so the
        // producer set is known when materializedArtifacts is reached.
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String field = parser.currentName();
            parser.nextToken();
            switch (field) {
                case "contentHash" -> contentHash = parser.getValueAsString(null);
                case "producerPluginIds" -> producerPluginIds = MAPPER.readValue(parser,
                        new TypeReference<List<String>>() {});
                case "artifactIds" -> artifactIds = MAPPER.readValue(parser,
                        new TypeReference<List<String>>() {});
                case "rawLinks" -> rawLinks = MAPPER.readValue(parser,
                        new TypeReference<List<Link>>() {});
                case "materializedArtifacts" -> {
                    boolean force = forceMaterializeFiles.contains(relpath);
                    boolean anySafe = producerPluginIds.stream().anyMatch(safeProducers::contains);
                    if (!force && !anySafe) {
                        // Skip-eligible: no safe producer AND not a changed file → skipChildren(), no
                        // materialization, no tree node, no tree-build cost (FR-B1).
                        parser.skipChildren();
                        materializedSkipped = true;
                    } else {
                        materializedArtifacts = MAPPER.readValue(parser,
                                new TypeReference<List<Artifact>>() {});
                    }
                }
                default -> parser.skipChildren();
            }
        }
        if (materializedSkipped) {
            seam.skippedEntryCount++;
        } else {
            seam.materializedEntryCount++;
        }
        return new FileFactEntry(contentHash, materializedArtifacts, rawLinks, producerPluginIds,
                artifactIds);
    }

    private static FileFactEntry readEntry(JsonNode node) {
        String contentHash = node.path("contentHash").asText(null);
        List<Artifact> artifacts = node.has("materializedArtifacts")
                ? MAPPER.convertValue(node.get("materializedArtifacts"), new TypeReference<List<Artifact>>() {})
                : List.of();
        List<Link> rawLinks = node.has("rawLinks")
                ? MAPPER.convertValue(node.get("rawLinks"), new TypeReference<List<Link>>() {})
                : List.of();
        List<String> producerPluginIds = node.has("producerPluginIds")
                ? MAPPER.convertValue(node.get("producerPluginIds"), new TypeReference<List<String>>() {})
                : List.of();
        List<String> artifactIds = node.has("artifactIds")
                ? MAPPER.convertValue(node.get("artifactIds"), new TypeReference<List<String>>() {})
                : List.of();
        return new FileFactEntry(contentHash, artifacts, rawLinks, producerPluginIds, artifactIds);
    }

    /**
     * Feature 173 (lever b): an ordered JSON projection of a {@link FileFactEntry} with the skip-decision
     * keys FIRST and {@code materializedArtifacts} LAST, so the streaming loader can {@code skipChildren()}
     * the materialized array once it has seen {@code producerPluginIds}.
     */
    private static Map<String, Object> orderedEntry(FileFactEntry entry) {
        Map<String, Object> ordered = new LinkedHashMap<>();
        ordered.put("contentHash", entry.contentHash());
        ordered.put("producerPluginIds", entry.producerPluginIds());
        ordered.put("artifactIds", entry.artifactIds());
        ordered.put("rawLinks", entry.rawLinks());
        ordered.put("materializedArtifacts", entry.materializedArtifacts());
        return ordered;
    }

    /**
     * Feature 271: assembles the ordered root projection serialized by {@link #save}. Extracted from
     * {@code save} so the streaming write ({@link #writeCacheTo}) and the byte-identity test share the
     * EXACT same key order. Top-level key order and the per-entry {@link #orderedEntry} layout are part
     * of the on-disk contract (the latter gates {@code loadStreaming}'s {@code skipChildren()}).
     */
    static Map<String, Object> buildRoot(CacheContents contents) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("header", contents.header());
        // Feature 173 (lever b): persist each entry with the skip-decision keys (contentHash,
        // producerPluginIds, artifactIds, rawLinks) BEFORE materializedArtifacts, so the streaming
        // loader can decide whether to skipChildren() the (potentially large) materializedArtifacts
        // array WITHOUT having to buffer it — the producer set is already known when it is reached.
        Map<String, Object> orderedEntries = new LinkedHashMap<>();
        for (Map.Entry<String, FileFactEntry> e : contents.entries().entrySet()) {
            orderedEntries.put(e.getKey(), orderedEntry(e.getValue()));
        }
        root.put("entries", orderedEntries);
        root.put("resolutionKeyIndex", contents.resolutionKeyIndex());
        root.put("boundedLinkTypes", contents.boundedLinkTypes());
        // Feature 164: persist the per-plugin complete-artifact snapshots (Artifact/Diagnostic are
        // records the MAPPER already round-trips, so the value codec is free).
        root.put("unsafePluginSnapshots", contents.unsafePluginSnapshots());
        // Feature 165 (T003): persist the per-id committed content fingerprints (id → hash) so the
        // next run can diff the changed write-set without re-reading the prior artifacts.
        root.put("committedContentFingerprints", contents.committedContentFingerprints());
        // Feature 173: persist the snapshot-body digest (lever a) and the clustering-projection digest
        // (rider c; empty string when clustering disabled) so the next run can diff them.
        root.put("committedSnapshotSignature", contents.committedSnapshotSignature());
        root.put("clusteringProjectionSignature", contents.clusteringProjectionSignature());
        return root;
    }

    /**
     * Feature 271 (FR-001): STREAMS the root projection straight into {@code out} via a
     * {@link JsonGenerator}, so the full serialized cache is never materialized as a single in-heap
     * {@code byte[]} (the prior {@code writeValueAsBytes} did). Only the (already-resident)
     * {@link CacheContents} graph plus the generator's fixed ~8 KB buffer are live during the write.
     *
     * <p>{@code AUTO_CLOSE_TARGET} is DISABLED so closing the generator flushes but does NOT close the
     * caller-owned {@code out}: ownership of finishing/closing the gzip stream (and writing its trailer
     * exactly once, FR-006) stays with {@link #save}'s try-with-resources. Output is byte-identical to
     * the old buffered path — identical uncompressed bytes feed a deterministic Deflate (MTIME=0,
     * {@code syncFlush=false} ⇒ no extra flush markers).
     */
    static void writeCacheTo(OutputStream out, CacheContents contents) throws IOException {
        Map<String, Object> root = buildRoot(contents);
        try (com.fasterxml.jackson.core.JsonGenerator gen = MAPPER.getFactory().createGenerator(out)
                .disable(com.fasterxml.jackson.core.JsonGenerator.Feature.AUTO_CLOSE_TARGET)) {
            MAPPER.writeValue(gen, root);
        }
    }

    /**
     * Saves the cache to {@code workspace} via gzip + temp + ATOMIC_MOVE (D1/D7). Never clears the
     * prior cache before the replacement is durable. Feature 271: the serialized JSON is STREAMED into
     * the gzip stream ({@link #writeCacheTo}) rather than buffered into a whole-cache {@code byte[]}.
     */
    public static void save(Path workspace, CacheContents contents) {
        save(workspace, contents, java.util.function.Function.identity());
    }

    /**
     * Feature 357 (FR-002): {@link #save} with the temp-file sink wrapped, so a test can force a
     * mid-write {@link IOException} and assert the FR-005 crash-safety contract (prior cache intact,
     * temp cleaned, {@link IndexingException} mapping).
     *
     * <p><strong>This is a PARAMETER and not a static field, and that is the whole point.</strong>
     * Feature 271 implemented the same seam as a {@code static volatile}. The suite runs with JUnit
     * class-level parallelism, so between the moment one test installed a throwing sink and the moment
     * it restored the identity one, ANY other test class saving a cache in the same JVM received the
     * throwing sink — and that was observed, not theorised. Restoring in {@code @AfterEach} did not
     * help and could not: the defect is the window, not the cleanup. Passing the wrapper as an
     * argument deletes the window rather than narrowing it. {@link #loadStreaming}'s {@code LoadSeam}
     * had this right already; this is {@code save} catching up to its sibling.
     */
    static void save(Path workspace, CacheContents contents,
            java.util.function.Function<OutputStream, OutputStream> sinkWrapper) {
        Path file = cachePath(workspace);
        Path tempPath = null;
        try {
            Files.createDirectories(workspace);
            tempPath = file.resolveSibling(file.getFileName() + ".tmp."
                    + ProcessHandle.current().pid() + "-" + System.nanoTime());
            // Feature 271: BufferedOutputStream (fixed, cache-size-independent) preserves gzip write
            // throughput now that the deflate sink receives many small generator-chunked writes instead
            // of one whole-array write. The try-with-resources finishes + closes the gzip stream exactly
            // once (valid trailer, FR-006); writeCacheTo never closes it (AUTO_CLOSE_TARGET disabled).
            try (OutputStream out = new LevelGzipOutputStream(
                    new java.io.BufferedOutputStream(sinkWrapper.apply(
                            Files.newOutputStream(tempPath))))) {
                writeCacheTo(out, contents);
            }
            moveAtomically(tempPath, file);
            tempPath = null;
        } catch (IOException ex) {
            throw new IndexingException("Unable to save fact cache " + file, ex);
        } finally {
            if (tempPath != null) {
                try {
                    Files.deleteIfExists(tempPath);
                } catch (IOException ex) {
                    // Best-effort cleanup.
                    // Feature 252 (site 6, FINE/FR-006): log the swallowed temp-delete failure at FINE.
                    LOG.log(java.util.logging.Level.FINE,
                            "fact cache temp cleanup failed for " + tempPath, ex);
                }
            }
        }
    }

    /**
     * Feature 502 (FR-004): deflate level for the fact cache. Level 3 is the knee of zlib's curve: about 70%
     * less deflate time than the default 6, about 25% larger files. Readers inflate any level.
     */
    static final int GZIP_LEVEL = 3;

    /** Feature 502: the JDK writer, framing unchanged, at {@link #GZIP_LEVEL} (set before any input). */
    private static final class LevelGzipOutputStream extends GZIPOutputStream {
        LevelGzipOutputStream(OutputStream sink) throws IOException {
            super(sink);
            def.setLevel(GZIP_LEVEL);
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            System.err.println("fact_cache.atomic_rename_unavailable: " + target
                    + " (filesystem does not support ATOMIC_MOVE; falling back to non-atomic rename)");
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Convenience: builds an immutable {@link CacheContents} from mutable working maps. */
    public static CacheContents of(CacheHeader header, Map<String, FileFactEntry> entries,
            Map<String, List<String>> resolutionKeyIndex, List<String> boundedLinkTypes) {
        return new CacheContents(header,
                new LinkedHashMap<>(entries == null ? Map.of() : entries),
                new LinkedHashMap<>(resolutionKeyIndex == null ? Map.of() : resolutionKeyIndex),
                boundedLinkTypes == null ? List.of() : List.copyOf(boundedLinkTypes));
    }
}
