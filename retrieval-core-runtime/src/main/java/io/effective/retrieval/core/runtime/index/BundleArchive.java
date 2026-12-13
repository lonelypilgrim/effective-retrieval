package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.GraphSnapshotSchemaVersions;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

import static io.effective.retrieval.core.runtime.index.BundleDigest.BUNDLE_MANIFEST_ENTRY;
import static io.effective.retrieval.core.runtime.index.BundleDigest.GRAPH_SNAPSHOT_ENTRY;
import static io.effective.retrieval.core.runtime.index.BundleDigest.INDEX_MANIFEST_ENTRY;
import static io.effective.retrieval.core.runtime.index.SnapshotDiagnosticCodes.*;

final class BundleArchive {
    static final String LUCENE = "lucene/artifacts/";
    static final String FOREIGN_LOCK = LUCENE + "write.lock";
    /** Feature 533 (D11): the optional skip-receipts member, declared last when present. */
    static final String RECEIPTS = io.effective.retrieval.core.runtime.index.receipts.SkipReceiptSidecar.FILE_NAME;
    private static final Set<String> MARKERS = Set.of("lucene/", LUCENE);
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    private static final JsonFactory GRAPH_JSON = JsonFactory.builder()
            .disable(JsonFactory.Feature.CANONICALIZE_FIELD_NAMES).build();

    private BundleArchive() {}

    static Verified stage(Path sourcePath, Path parent, SnapshotBundleStore.SourceOpener source, BundleLimits limits)
            throws IOException {
        Path scratch = parent == null ? Files.createTempDirectory("snapshot-verify-")
                : Files.createTempDirectory(parent, "import-tmp-");
        try {
            Path archive = scratch.resolve("acquired.zip");
            Path payload = Files.createDirectory(scratch.resolve("payload"));
            try (var in = openSource(source, sourcePath); var out = Files.newOutputStream(archive)) {
                transfer(in, out, null, new Counter("raw ZIP bytes", limits.rawBytes()));
            }
            Set<String> members = extract(archive, payload, limits);
            Files.delete(archive);
            BundleManifest manifest;
            try {
                manifest = JSON.readValue(payload.resolve(BUNDLE_MANIFEST_ENTRY).toFile(), BundleManifest.class);
            } catch (IOException | RuntimeException failure) {
                throw new Failure(BUNDLE_INCOMPLETE, "Cannot parse the bundle manifest.", failure);
            }
            if (manifest == null) {
                throw malformed();
            }
            if (!BundleManifest.ENVELOPE_VERSION.equals(manifest.envelopeVersion())) {
                throw new Failure(VERSION_UNSUPPORTED, "Expected bundle envelope " + BundleManifest.ENVELOPE_VERSION + ".");
            }
            List<String> ordered = checkDeclared(manifest.members(), members, limits);
            if (!BundleDigest.digestStaged(payload, ordered).equals(manifest.sha256())) {
                throw new Failure(INTEGRITY_FAILED, "Bundle digest does not match its declared payload.");
            }
            IndexingManifest index = validateServing(payload, limits);
            if (!index.generationId().equals(manifest.generationId())) {
                throw generation(null);
            }
            return new Verified(scratch, payload, manifest, degraded(index), Files.size(payload.resolve(GRAPH_SNAPSHOT_ENTRY)));
        } catch (IOException | RuntimeException | Error failure) {
            try {
                SnapshotBundleStore.deleteRecursive(scratch);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static InputStream openSource(SnapshotBundleStore.SourceOpener opener, Path path) throws Failure {
        try {
            return new FilterInputStream(opener.open(path)) {
                @Override public int read(byte[] bytes, int offset, int count) throws IOException {
                    try {
                        return super.read(bytes, offset, count);
                    } catch (IOException failure) {
                        throw unreadableSource(failure);
                    }
                }

                @Override public void close() throws IOException {
                    try {
                        super.close();
                    } catch (IOException failure) {
                        throw unreadableSource(failure);
                    }
                }
            };
        } catch (IOException failure) {
            throw unreadableSource(failure);
        }
    }

    private static Failure unreadableSource(IOException cause) {
        return new Failure(BUNDLE_INCOMPLETE, "Cannot read the snapshot bundle source.", cause);
    }

    private static Set<String> extract(Path archive, Path payload, BundleLimits limits) throws IOException {
        try {
            BundleZipDirectory.check(archive, limits);
            Map<String, ZipEntry> expected = centralEntries(archive, limits);
            var total = new Counter("total expanded bytes", limits.totalBytes());
            var members = new HashSet<String>();
            try (var zip = new ZipInputStream(new BufferedInputStream(Files.newInputStream(archive)))) {
                for (ZipEntry local; (local = zip.getNextEntry()) != null;) {
                    String name = local.getName();
                    ZipEntry central = expected.remove(name);
                    if (central == null || central.getMethod() != local.getMethod()
                            || central.isDirectory() != local.isDirectory()) {
                        throw malformed();
                    }
                    Counter member = new Counter("member expanded bytes", limits.memberBytes());
                    Counter specific = metadataCounter(name, limits);
                    if (local.isDirectory() || FOREIGN_LOCK.equals(name)) {
                        transfer(zip, OutputStream.nullOutputStream(), null, member, total, specific);
                        if (local.isDirectory() && member.used() != 0) {
                            throw unsafe();
                        }
                    } else {
                        Path file = payload.resolve(name);
                        Files.createDirectories(file.getParent());
                        try (var out = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                            transfer(zip, out, null, member, total, specific);
                        } catch (FileAlreadyExistsException collision) {
                            throw unsafe();
                        }
                        members.add(name);
                    }
                    if (central.getSize() != member.used() || central.getCrc() != local.getCrc()
                            || central.getCompressedSize() != local.getCompressedSize()) {
                        throw malformed();
                    }
                }
            }
            if (!expected.isEmpty()) {
                throw malformed();
            }
            return members;
        } catch (ZipException | EOFException | IllegalArgumentException failure) {
            throw new Failure(BUNDLE_INCOMPLETE, "Cannot read the ZIP directory or payload.", failure);
        }
    }

    private static Map<String, ZipEntry> centralEntries(Path archive, BundleLimits limits) throws IOException {
        var entries = new HashMap<String, ZipEntry>();
        var destinations = new HashSet<String>();
        var total = new Counter("total expanded bytes", limits.totalBytes());
        try (var zip = new ZipFile(archive.toFile())) {
            var directory = zip.entries();
            while (directory.hasMoreElements()) {
                ZipEntry entry = directory.nextElement();
                String name = entry.getName();
                checkName(name, limits);
                String destination = portable(name);
                if (!destinations.add(destination) || entries.put(name, entry) != null) {
                    throw unsafe();
                }
                if (entry.isDirectory() && !MARKERS.contains(name)) {
                    throw unsafe();
                }
                long size = entry.getSize();
                if (size < 0 || entry.getCompressedSize() < 0) {
                    throw malformed();
                }
                limit("member expanded bytes", size, limits.memberBytes());
                total.add(size);
                Counter specific = metadataCounter(name, limits);
                if (specific != null) {
                    specific.add(size);
                }
            }
        }
        if (entries.values().stream().anyMatch(entry -> !entry.isDirectory()
                && !payloadName(entry.getName()) && !BUNDLE_MANIFEST_ENTRY.equals(entry.getName())
                && !FOREIGN_LOCK.equals(entry.getName()))) {
            throw inventory();
        }
        if (!entries.containsKey(BUNDLE_MANIFEST_ENTRY) || !entries.containsKey(GRAPH_SNAPSHOT_ENTRY)
                || !entries.containsKey(INDEX_MANIFEST_ENTRY)
                || entries.keySet().stream().noneMatch(BundleArchive::luceneMember)) {
            throw new Failure(BUNDLE_INCOMPLETE, "Bundle is missing a required serving file or manifest.");
        }
        return entries;
    }

    static void checkName(String name, BundleLimits limits) throws IOException {
        limit("member name bytes", name.getBytes(StandardCharsets.UTF_8).length, limits.nameBytes());
        String folded = Normalizer.normalize(name, Normalizer.Form.NFKC);
        if (folded.chars().anyMatch(c -> c < 32 || c == '\\' || c == ':') || folded.startsWith("/")
                || folded.isEmpty() || folded.contains("//")) {
            throw unsafe();
        }
        if (!FOREIGN_LOCK.equals(name) && FOREIGN_LOCK.equalsIgnoreCase(folded)) {
            throw unsafe();
        }
        for (String segment : folded.split("/")) {
            if (segment.equals(".") || segment.equals("..") || segment.endsWith(".") || segment.endsWith(" ")) {
                throw unsafe();
            }
        }
        if (name.startsWith(LUCENE) && !name.equals(LUCENE)
                && folded.indexOf('/', LUCENE.length()) >= 0) {
            throw unsafe();
        }
    }

    static String portable(String name) {
        String normalized = Normalizer.normalize(name, Normalizer.Form.NFKC).toUpperCase(Locale.ROOT);
        return normalized.endsWith("/") ? normalized.substring(0, normalized.length() - 1) : normalized;
    }

    private static boolean luceneMember(String name) {
        return name.startsWith(LUCENE) && name.length() > LUCENE.length()
                && name.indexOf('/', LUCENE.length()) < 0 && !FOREIGN_LOCK.equals(name);
    }

    private static boolean payloadName(String name) {
        return name.equals(GRAPH_SNAPSHOT_ENTRY) || name.equals(INDEX_MANIFEST_ENTRY) || name.equals(RECEIPTS)
                || luceneMember(name);
    }

    /**
     * Feature 533 (D11): whether {@code directory} holds a receipts sidecar that the index manifest's census names
     * by digest. Anything else (no summary, an unavailable one, a missing or different file) is not exported, and
     * on import is not installed: it would read as unavailable either way.
     */
    static boolean receiptsVerify(Path directory, IndexingManifest index) {
        var census = index.coverageCensus();
        var summary = census == null ? null : census.receiptSummary();
        return summary != null && summary.available()
                && io.effective.retrieval.core.runtime.index.receipts.SkipReceiptSidecar
                        .read(directory, summary.sidecarSha256()).isPresent();
    }

    private static List<String> checkDeclared(List<String> declared, Set<String> actual, BundleLimits limits)
            throws IOException {
        var names = new HashSet<String>();
        for (String name : declared) {
            try {
                checkName(name, limits);
            } catch (Failure failure) {
                if (failure.code.equals(BUNDLE_LIMIT_EXCEEDED)) {
                    throw failure;
                }
                throw inventory();
            }
            if (!payloadName(name) || !names.add(name)) {
                throw inventory();
            }
        }
        if (!actual.remove(BUNDLE_MANIFEST_ENTRY) || !actual.equals(names)) {
            throw inventory();
        }
        var ordered = new ArrayList<>(names.stream().filter(BundleArchive::luceneMember).sorted().toList());
        ordered.add(GRAPH_SNAPSHOT_ENTRY);
        ordered.add(INDEX_MANIFEST_ENTRY);
        if (names.contains(RECEIPTS)) {
            ordered.add(RECEIPTS);
        }
        return ordered;
    }

    static IndexingManifest validateServing(Path payload, BundleLimits limits) throws IOException {
        var indexPath = payload.resolve(INDEX_MANIFEST_ENTRY);
        limit("index manifest bytes", Files.size(indexPath), limits.indexManifestBytes());
        try {
            var index = JSON.readValue(indexPath.toFile(), IndexingManifest.class);
            String id = index == null ? null : index.generationId();
            if (id == null || id.isBlank() || !LuceneArtifactSearch.bundleCommitGeneration(payload).filter(id::equals).isPresent()) {
                throw generation(null);
            }
            Path graph = payload.resolve(GRAPH_SNAPSHOT_ENTRY);
            checkGraph(graph, id, limits);
            if (GraphSnapshotStore.peekGenerations(graph).filter(ids ->
                    id.equals(ids.artifactGenerationId()) && id.equals(ids.graphGenerationId())).isEmpty()) {
                throw generation(null);
            }
            return index;
        } catch (Failure failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            throw generation(failure);
        }
    }

    static boolean degraded(IndexingManifest index) {
        return index.diagnostics().stream()
                .anyMatch(diagnostic -> IndexDiagnosticCodes.ARTIFACT_EXTRACTION_INCOMPLETE.equals(diagnostic.code()));
    }

    private static void checkGraph(Path graph, String generation, BundleLimits limits) throws IOException {
        try (var raw = new BufferedInputStream(Files.newInputStream(graph))) {
            raw.mark(2);
            boolean gzip = raw.read() == 0x1f && raw.read() == 0x8b;
            raw.reset();
            var extent = new Counter("decoded graph bytes", limits.graphBytes());
            try (var in = new FilterInputStream(gzip ? new GZIPInputStream(raw) : raw) {
                @Override public int read(byte[] bytes, int from, int length) throws IOException {
                    int count = super.read(bytes, from, extent.readSize(length));
                    if (count > 0) {
                        extent.add(count);
                    }
                    return count;
                }
                @Override public int read() throws IOException {
                    int value = super.read();
                    if (value >= 0) {
                        extent.add(1);
                    }
                    return value;
                }
            }; var parser = GRAPH_JSON.createParser(in)) {
                // Only the fixed header keys matter for identity. The graph body is parsed without materializing it.
                if (parser.nextToken() != JsonToken.START_OBJECT) {
                    throw generation(null);
                }
                var identity = new HashMap<String, String>();
                while (parser.nextToken() == JsonToken.FIELD_NAME) {
                    String field = parser.currentName();
                    var token = parser.nextToken();
                    if ("schemaVersion".equals(field) || "artifactGenerationId".equals(field)
                            || "graphGenerationId".equals(field)) {
                        if (token != JsonToken.VALUE_STRING || identity.put(field, parser.getText()) != null) {
                            throw generation(null);
                        }
                    } else if ("artifacts".equals(field) || "links".equals(field)) {
                        checkGraphRows(parser);
                    } else {
                        parser.skipChildren();
                    }
                }
                if (parser.currentToken() != JsonToken.END_OBJECT || parser.nextToken() != null
                        || !GraphSnapshotSchemaVersions.GRAPH_SNAPSHOT_V1.equals(identity.get("schemaVersion"))
                        || !generation.equals(identity.get("artifactGenerationId"))
                        || !generation.equals(identity.get("graphGenerationId"))) {
                    throw generation(null);
                }
            }
        }
    }

    private static void checkGraphRows(JsonParser parser) throws IOException {
        if (parser.currentToken() != JsonToken.START_ARRAY) {
            throw generation(null);
        }
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            if (parser.currentToken() != JsonToken.START_OBJECT) {
                throw generation(null);
            }
            parser.skipChildren();
        }
    }

    static Counter metadataCounter(String name, BundleLimits limits) {
        return switch (name) {
            case BUNDLE_MANIFEST_ENTRY -> new Counter("bundle manifest bytes", limits.bundleManifestBytes());
            case INDEX_MANIFEST_ENTRY -> new Counter("index manifest bytes", limits.indexManifestBytes());
            default -> null;
        };
    }

    static void transfer(InputStream in, OutputStream out, MessageDigest digest, Counter... budgets) throws IOException {
        byte[] buffer = new byte[8192];
        for (;;) {
            int allowed = buffer.length;
            for (Counter budget : budgets) {
                if (budget != null) {
                    allowed = budget.readSize(allowed);
                }
            }
            int n = in.read(buffer, 0, allowed);
            if (n < 0) {
                return;
            }
            for (Counter budget : budgets) {
                if (budget != null) {
                    budget.add(n);
                }
            }
            if (digest != null) {
                digest.update(buffer, 0, n);
            }
            out.write(buffer, 0, n);
        }
    }

    static final class Counter {
        private final String category;
        private final long maximum;
        private long used;

        Counter(String category, long maximum) {
            this.category = category;
            this.maximum = maximum;
        }

        long used() { return used; }

        int readSize(int requested) {
            long remaining = maximum - used;
            return remaining >= requested ? requested : (int) remaining + 1;
        }

        void add(long bytes) throws Failure {
            if (bytes > maximum - used) {
                limit(category, Math.addExact(used, bytes), maximum);
            }
            used += bytes;
        }
    }

    static void limit(String category, long observed, long maximum) throws Failure {
        if (observed > maximum) {
            throw new Failure(BUNDLE_LIMIT_EXCEEDED, category + " limit exceeded: "
                    + observed + " observed, maximum " + maximum + ".");
        }
    }

    static Failure malformed() {
        return new Failure(BUNDLE_INCOMPLETE, "ZIP directory and payload do not describe a complete bundle.");
    }

    static Failure unsafe() {
        return new Failure(UNSAFE_ENTRY, "Bundle contains an unsafe or colliding entry.");
    }

    private static Failure inventory() {
        return new Failure(INTEGRITY_FAILED, "Declared bundle members do not match the archive payload.");
    }

    private static Failure generation(Throwable cause) {
        return new Failure(GENERATION_INCOHERENT, "Cannot verify a common bundle, Lucene, graph and manifest generation.", cause);
    }

    static final class Failure extends IOException {
        final String code;

        Failure(String code, String message) { this(code, message, null); }

        Failure(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }
    }

    record Verified(Path scratch, Path payload, BundleManifest manifest, boolean degraded, long graphBytes)
            implements AutoCloseable {
        @Override public void close() throws IOException {
            SnapshotBundleStore.deleteRecursive(scratch);
        }
    }
}
