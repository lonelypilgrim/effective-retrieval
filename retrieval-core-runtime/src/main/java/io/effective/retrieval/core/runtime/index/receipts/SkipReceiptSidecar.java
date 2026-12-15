package io.effective.retrieval.core.runtime.index.receipts;

import com.fasterxml.jackson.core.JsonEncoding;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.effective.retrieval.core.api.plugin.skip.SkipCategory;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Feature 533 (T017, D8, data model): the receipts sidecar, {@code <workspace>/coverage-receipts.json.gz}.
 *
 * <p>Written by a streaming generator to a temp file in the workspace and moved into place, before the manifest
 * that names its digest. Read only through {@link #read}, which hashes the file's bytes and refuses a file whose
 * sha256 is not the one the census recorded: a missing, truncated or altered sidecar reads as unavailable, never as
 * a shorter set. The same set always produces the same bytes.
 */
public final class SkipReceiptSidecar {

    public static final String FILE_NAME = "coverage-receipts.json.gz";

    /** Only optional storage I/O at a safe destination may degrade attribution. */
    public static final class StorageFailure extends UncheckedIOException {
        private StorageFailure(IOException cause) {
            super("Could not store skip receipts", cause);
        }
    }

    /** Writes only: sorted keys, so a details map's iteration order never reaches the bytes. */
    static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    private static final TypeReference<LinkedHashMap<String, Object>> DETAILS = new TypeReference<>() {
    };

    private SkipReceiptSidecar() {
    }

    public static Path path(Path workspace) {
        return workspace.resolve(FILE_NAME);
    }

    /** Writes {@code set} and returns the sha256 of the bytes written. */
    public static String write(Path workspace, ReceiptSet set) {
        return write(workspace, set, Function.identity());
    }

    public static String write(Path workspace, ReceiptSet set, Function<OutputStream, OutputStream> sink) {
        Path target = path(workspace);
        Path temp = null;
        try {
            Files.createDirectories(workspace);
            requireSafeTarget(target);
            temp = Files.createTempFile(workspace, "coverage-receipts", ".tmp");
            MessageDigest digest = sha256();
            try (OutputStream file = Files.newOutputStream(temp);
                 DigestOutputStream digesting = new DigestOutputStream(sink.apply(file), digest);
                 GZIPOutputStream gzip = new GZIPOutputStream(digesting)) {
                writeJson(gzip, set);
            }
            requireSafeTarget(target);
            move(temp, target);
            temp = null;
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException ex) {
            if (!safeTarget(target)) {
                throw new UncheckedIOException("could not write " + target, ex);
            }
            throw new StorageFailure(ex);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException cleanup) {
                    throw new UncheckedIOException("could not remove the receipts temp file " + temp, cleanup);
                }
            }
        }
    }

    // A serializer may itself throw a plain IOException. Only an exception observed at the byte
    // sink is a storage error. The outer try-with-resources owns gzip flush and close.
    private static void writeJson(OutputStream gzip, ReceiptSet set) throws IOException {
        class Sink extends OutputStream {
            IOException failedWrite;

            @Override
            public void write(int b) throws IOException {
                write(new byte[] {(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                try {
                    gzip.write(b, off, len);
                } catch (IOException ex) {
                    // JsonGenerator.close may retry a buffered write after the first failure.
                    if (failedWrite == null) {
                        failedWrite = ex;
                    }
                    throw ex;
                }
            }
        }
        Sink bytes = new Sink();
        try (JsonGenerator json = MAPPER.getFactory().createGenerator(bytes, JsonEncoding.UTF8)) {
            writeSet(json, set);
        } catch (IOException ex) {
            if (ex == bytes.failedWrite) {
                throw ex;
            }
            throw new UncheckedIOException("could not serialize skip receipts", ex);
        }
    }

    private static boolean safeTarget(Path target) {
        return Files.isDirectory(target.getParent(), LinkOption.NOFOLLOW_LINKS)
                && (Files.notExists(target, LinkOption.NOFOLLOW_LINKS)
                || Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS));
    }

    private static void requireSafeTarget(Path target) {
        if (!safeTarget(target)) {
            throw new UncheckedIOException(new IOException("Unsafe receipts destination"));
        }
    }

    /** Removes a sidecar left by an earlier generation, when this one publishes none. */
    public static void delete(Path workspace) {
        try {
            requireSafeTarget(path(workspace));
            Files.deleteIfExists(path(workspace));
        } catch (IOException ex) {
            throw new UncheckedIOException("could not remove " + path(workspace), ex);
        }
    }

    /**
     * The set the sidecar holds, when its bytes hash to {@code expectedSha256}. Empty when the file is missing, its
     * digest differs, or it does not parse.
     */
    public static Optional<ReceiptSet> read(Path workspace, String expectedSha256) {
        if (expectedSha256 == null || !Files.isRegularFile(path(workspace), LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        try {
            byte[] bytes = Files.readAllBytes(path(workspace));
            if (!HexFormat.of().formatHex(sha256().digest(bytes)).equals(expectedSha256)) {
                return Optional.empty();
            }
            try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
                return Optional.of(parse(MAPPER.readTree(gzip)));
            }
        } catch (IOException | RuntimeException ex) {
            return Optional.empty();
        }
    }

    /** Normalises emitted details to the form a read-back yields, so a set compares equal across the round trip. */
    static Map<String, Object> normalise(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return Map.of();
        }
        try {
            return MAPPER.readValue(MAPPER.writeValueAsBytes(details), DETAILS);
        } catch (IOException | RuntimeException ex) {
            Map<String, Object> fallback = new TreeMap<>();
            details.forEach((key, value) -> fallback.put(String.valueOf(key), String.valueOf(value)));
            return fallback;
        }
    }

    private static void writeSet(JsonGenerator json, ReceiptSet set) throws IOException {
        List<String> plugins = set.plugins();
        Map<String, Integer> index = new LinkedHashMap<>();
        for (int i = 0; i < plugins.size(); i++) {
            index.put(plugins.get(i), i);
        }
        json.writeStartObject();
        json.writeNumberField("schemaVersion", ReceiptSummary.SCHEMA_VERSION);
        json.writeArrayFieldStart("plugins");
        for (String plugin : plugins) {
            json.writeString(plugin);
        }
        json.writeEndArray();
        json.writeArrayFieldStart("undeterminedDomainPlugins");
        for (String plugin : set.undeterminedDomainPlugins()) {
            json.writeNumber(index.get(plugin));
        }
        json.writeEndArray();
        if (!set.inputSuffixes().isEmpty()) {
            json.writeFieldName("inputSuffixes");
            MAPPER.writeValue(json, set.inputSuffixes());
        }
        json.writeArrayFieldStart("inventory");
        for (Map.Entry<String, ReceiptSet.InventoryRow> row : set.inventory().entrySet()) {
            json.writeStartObject();
            json.writeStringField("p", row.getKey());
            writeIndices(json, "produced", row.getValue().producedBy(), index);
            writeIndices(json, "matched", row.getValue().matchedBy(), index);
            json.writeEndObject();
        }
        json.writeEndArray();
        json.writeArrayFieldStart("receipts");
        for (SkipReceipt receipt : set.receipts()) {
            json.writeStartObject();
            json.writeStringField("p", receipt.path());
            json.writeNumberField("plugin", index.get(receipt.pluginId()));
            json.writeStringField("code", receipt.code());
            json.writeStringField("category", receipt.category().wire());
            json.writeFieldName("details");
            MAPPER.writeValue(json, new TreeMap<>(receipt.details()));
            json.writeEndObject();
        }
        json.writeEndArray();
        json.writeObjectFieldStart("unattributed");
        for (Map.Entry<SkipCategory, Long> total : set.unattributedTotals().entrySet()) {
            json.writeNumberField(total.getKey().wire(), total.getValue());
        }
        json.writeEndObject();
        writeCounts(json, "unattributedByPlugin", set.unattributedByPlugin());
        // The link phase's share, written only when there is one, so a set without it keeps its bytes.
        if (!set.linkUnattributedByPlugin().isEmpty()) {
            writeCounts(json, "linkUnattributedByPlugin", set.linkUnattributedByPlugin());
        }
        json.writeEndObject();
    }

    private static void writeCounts(JsonGenerator json, String field, Map<String, Map<SkipCategory, Long>> counts)
            throws IOException {
        json.writeObjectFieldStart(field);
        for (Map.Entry<String, Map<SkipCategory, Long>> plugin : counts.entrySet()) {
            json.writeObjectFieldStart(plugin.getKey());
            for (Map.Entry<SkipCategory, Long> count : plugin.getValue().entrySet()) {
                json.writeNumberField(count.getKey().wire(), count.getValue());
            }
            json.writeEndObject();
        }
        json.writeEndObject();
    }

    private static void writeIndices(JsonGenerator json, String field, java.util.SortedSet<String> ids,
            Map<String, Integer> index) throws IOException {
        json.writeArrayFieldStart(field);
        for (String id : ids) {
            json.writeNumber(index.get(id));
        }
        json.writeEndArray();
    }

    private static ReceiptSet parse(JsonNode root) {
        if (root.path("schemaVersion").asInt(-1) != ReceiptSummary.SCHEMA_VERSION) {
            throw new IllegalArgumentException("unknown receipts schema");
        }
        List<String> plugins = new ArrayList<>();
        root.path("plugins").forEach(node -> plugins.add(node.textValue()));
        TreeSet<String> undetermined = new TreeSet<>();
        root.path("undeterminedDomainPlugins").forEach(node -> undetermined.add(plugins.get(node.intValue())));
        TreeMap<String, ReceiptSet.InventoryRow> inventory = new TreeMap<>();
        for (JsonNode row : root.path("inventory")) {
            inventory.put(row.path("p").textValue(), new ReceiptSet.InventoryRow(
                    ids(row.path("produced"), plugins), ids(row.path("matched"), plugins)));
        }
        List<SkipReceipt> receipts = new ArrayList<>();
        for (JsonNode receipt : root.path("receipts")) {
            receipts.add(new SkipReceipt(plugins.get(receipt.path("plugin").intValue()), receipt.path("p").textValue(),
                    receipt.path("code").textValue(), category(receipt.path("category").textValue()),
                    MAPPER.convertValue(receipt.path("details"), DETAILS)));
        }
        return new ReceiptSet(undetermined, inventory, receipts, counts(root.path("unattributedByPlugin")),
                counts(root.path("linkUnattributedByPlugin")), suffixes(root.path("inputSuffixes")));
    }

    private static Map<String, Set<String>> suffixes(JsonNode node) {
        Map<String, Set<String>> declarations = new TreeMap<>();
        for (var item : node.properties()) {
            if (item.getValue().isArray()) {
                Set<String> values = new java.util.HashSet<>();
                // A non-string yields null and invalidates the whole declaration in ReceiptSet.
                item.getValue().forEach(value -> values.add(value.textValue()));
                declarations.put(item.getKey(), values);
            }
        }
        return declarations;
    }

    private static Map<String, Map<SkipCategory, Long>> counts(JsonNode node) {
        Map<String, Map<SkipCategory, Long>> out = new TreeMap<>();
        node.properties().forEach(plugin -> {
            EnumMap<SkipCategory, Long> counts = new EnumMap<>(SkipCategory.class);
            plugin.getValue().properties().forEach(count ->
                    counts.put(category(count.getKey()), count.getValue().longValue()));
            out.put(plugin.getKey(), counts);
        });
        return out;
    }

    private static TreeSet<String> ids(JsonNode array, List<String> plugins) {
        TreeSet<String> ids = new TreeSet<>();
        array.forEach(node -> ids.add(plugins.get(node.intValue())));
        return ids;
    }

    private static SkipCategory category(String wire) {
        return SkipCategory.valueOf(wire.toUpperCase(java.util.Locale.ROOT));
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void move(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
