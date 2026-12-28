package io.effective.retrieval.core.runtime.service;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.GraphSnapshotSchemaVersions;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;

/** One verified publication per session. Only this read model consumes the cache's raw evidence. */
final class IncomingEvidence {
    private static final ObjectMapper JSON = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final int MIB = 1024 * 1024;
    private static final Set<String> LINK_FIELDS = Set.of("sourcePath", "candidateCount", "candidateIds",
            "targetPrecision", "resolutionStrategy", "invocationForm", "targetResolution", "callKind");
    record FileProof(String hash, Set<String> ids, List<Link> raw) {}
    private record Key(Path root, String generation, String graphHash, String cacheHash) {}
    private record Publication(Key key, GraphSnapshot snapshot, Map<String, FileProof> files, Set<String> duplicates) {}
    private Publication cached;
    private Key accepted;
    private final int limit;

    IncomingEvidence() {
        this(6 * MIB - 128);
    }

    IncomingEvidence(int limit) {
        check(limit > 0 && limit <= 6 * MIB - 128);
        this.limit = limit;
    }

    synchronized void clear() {
        cached = null;
        accepted = null;
    }

    static String rootHash(Path root) {
        return FileFactCache.contentHash(root.toString().getBytes(StandardCharsets.UTF_8)).substring(7);
    }

    private static void check(boolean condition) {
        if (!condition) throw new IllegalArgumentException("evidence_unavailable");
    }

    byte[] readBound(Path root, GraphSnapshotStore store, RetrievalStatus status,
                     String expectedRoot, String generation, List<String> ids, String relation) {
        var state = GenerationPublication.inspect(root);
        check(rootHash(root).equals(expectedRoot) && state.reusable() && state.allowsBootstrap()
                && generation.equals(state.generation()) && generation.equals(status.artifactGenerationId())
                && generation.equals(status.graphGenerationId()) && "FRESH".equals(status.freshness()));
        return read(root, store, generation, ids, relation, GenerationPublication.hasPredecessor(root, generation));
    }

    synchronized byte[] read(Path root, GraphSnapshotStore store, String generation,
                             List<String> ids, String relation, boolean incremental) {
        try {
            boolean inventory = "inventory".equals(relation);
            check(!generation.isBlank() && ids.isEmpty() == inventory && ids.size() <= 800
                    && new HashSet<>(ids).size() == ids.size() && ids.stream().noneMatch(String::isBlank));
            check(inventory || relation == null || !relation.isBlank() && ids.size() == 1);
            load(root,store,generation);
            byte[] result;
            try {
                result = project(cached, ids, relation, incremental, true);
            } catch (ProjectionTooLarge overflow) {
                // Optional hashes must never displace a previously deliverable reference.
                result = project(cached, ids, relation, incremental, false);
            }
            accepted = cached.key;
            return result;
        } catch (Exception invalid) {
            cached = null;
            throw new IllegalArgumentException("evidence_unavailable");
        }
    }

    private void load(Path root, GraphSnapshotStore store, String generation) throws Exception {
        Path dir = root.resolve(".effective-retrieval");
        check(dir.toRealPath().equals(dir));
        Path graph = dir.resolve("graph-snapshot.json");
        Path facts = FileFactCache.cachePath(dir);
        Key key = new Key(root, generation, digest(graph), digest(facts));
        // Keep the accepted hashes even if a refusal evicts the decoded publication.
        if (accepted != null && root.equals(accepted.root) && generation.equals(accepted.generation)) {
            check(key.equals(accepted));
        }
        if (cached == null || !key.equals(cached.key)) {
            cached = null;
            long links = validateGraph(graph, generation);
            var duplicates=new HashSet<String>();
            var files = decodeFacts(parser(facts),generation,null,duplicates);
            // An ordinary cache can hold earlier bytes with matching mtime, size and headers.
            store.invalidate();
            GraphSnapshot snapshot = store.load(graph);
            // The ordinary loader drops dangling links and combines duplicate triples.
            check(snapshot.linkCount() == links);
            check(generation.equals(snapshot.artifactGenerationId()) && generation.equals(snapshot.graphGenerationId()));
            check(key.graphHash.equals(digest(graph)) && key.cacheHash.equals(digest(facts)));
            cached = new Publication(key, snapshot, files, duplicates);
        }
    }

    synchronized View typed(Path root,GraphSnapshotStore store,String generation,boolean incremental) {
        try {
            load(root,store,generation);
            accepted=cached.key;
            return new View(cached,incremental);
        } catch(Exception invalid) {
            cached=null;
            throw new IllegalArgumentException("evidence_unavailable");
        }
    }

    static final class View {
        static void claim(Set<String> ids,String id) {
            check(ids.add(id));
            if(ids.size()>20000) throw new LocalEmbeddings.Failure("input_limit");
        }
        Set<String> claimed(String kind) {
            var ids=new HashSet<String>();
            for(var file:pub.files.values()) for(String id:file.ids)
                if (id.startsWith(kind+":")) claim(ids,id);
            return ids;
        }
        List<Link> service(String id,String relation,boolean outgoing) {
            return traverse(id,relation,10_000,outgoing,false,true);
        }
        List<Link> service(String id,String relation,boolean outgoing,java.util.function.BooleanSupplier visit) {
            return traverse(id,relation,10_000,outgoing,false,true,visit);
        }
        private final Publication pub;
        private final boolean incremental;
        private View(Publication pub,boolean incremental) {
            this.pub=pub;
            this.incremental=incremental;
        }
        void require(Path root,String generation,FileVerification.Publication pin) {
            check(pub.key.equals(new Key(root,generation,pin.graph(),pin.facts())));
        }
        Iterable<Artifact> artifacts() { return pub.snapshot.artifacts(); }
        boolean contains(String id) { return pub.snapshot.artifact(id).isPresent(); }
        Artifact uniqueMethod(String id) {
            var method=artifact(id);
            check("java.method".equals(method.kind()) && !pub.duplicates.contains(id));
            String owner=method.qualifiedName().split("#",2)[0];
            check(!pub.duplicates.contains("java.class:"+owner) && !pub.duplicates.contains("java.interface:"+owner));
            return method;
        }
        Artifact artifact(String id) {
            Artifact a=pub.snapshot.artifact(id).orElseThrow(IllegalArgumentException::new);
            var proof=pub.files.get(a.sourceLocation());
            check(proof!=null && proof.ids.contains(id) && proof.hash.matches("sha256:[0-9a-f]{64}"));
            return a;
        }
        List<Link> siblings(String id) {
            return traverse(id,"same_method_as",10_000,false,true);
        }
        List<Link> incoming(String id,String relation) {
            return incoming(id,relation,10_000);
        }
        private List<Link> incoming(String id,String relation,long cap) {
            return traverse(id,relation,cap,false,false);
        }
        List<Link> outgoing(String id,String relation,boolean raw) {
            return traverse(id,relation,10_000,true,raw);
        }
        private List<Link> traverse(String id,String relation,long cap,boolean outgoing,boolean raw) {
            return traverse(id,relation,cap,outgoing,raw,false);
        }
        private List<Link> traverse(String id,String relation,long cap,boolean outgoing,boolean raw,boolean service) {
            return traverse(id,relation,cap,outgoing,raw,service,()->true);
        }
        private List<Link> traverse(String id,String relation,long cap,boolean outgoing,boolean raw,boolean service,
                                    java.util.function.BooleanSupplier visit) {
            var edges=new ArrayList<Link>();
            long visited=0, evidence=0;
            var links=(outgoing?pub.snapshot.linksFrom(id):pub.snapshot.linksTo(id)).iterator();
            while (links.hasNext()) {
                // Count all relations before materialization. Never deliver a partial adjacency list.
                if (!visit.getAsBoolean()) return List.of();
                Link edge=links.next();
                check(++visited<=10_000);
                if (!relation.equals(edge.type())) continue;
                check(id.equals(outgoing?edge.sourceId():edge.targetId()) && (evidence+=edge.evidence().size())<=cap);
                if (raw || !edge.generationId().equals(pub.key.generation)) {
                    check(raw || incremental || service && "graph-1".equals(edge.generationId()));
                    confirm(pub.files.get(artifact(edge.sourceId()).sourceLocation()),edge);
                }
                edges.add(edge);
            }
            return edges;
        }
    }

    static String digest(Path path) throws Exception {
        var file=SourceAccess.file(path);
        check(file.size()<=192L*MIB);
        var hash = MessageDigest.getInstance("SHA-256");
        try (var stream = new DigestInputStream(file.open(192L*MIB),hash)) {
            check(stream.transferTo(java.io.OutputStream.nullOutputStream()) == file.size());
        }
        return HexFormat.of().formatHex(hash.digest());
    }

    private static JsonParser parser(Path path) throws IOException {
        return parser(path, 512L * MIB);
    }

    static JsonParser parser(Path path, long limit) throws IOException {
        return parser(SourceAccess.file(path).open(192L*MIB),limit);
    }

    private static JsonParser parser(java.io.InputStream raw,long limit) throws IOException {
        try {
            return JSON.createParser(new FilterInputStream(new GZIPInputStream(raw, 65536)) {
                long remaining = limit;
                @Override public int read(byte[] b, int offset, int len) throws IOException {
                    int n = super.read(b, offset, len);
                    if (n > 0) check((remaining -= n) >= 0);
                    return n;
                }
                @Override public int read() throws IOException {
                    int value = super.read();
                    if (value >= 0) check(--remaining >= 0);
                    return value;
                }
            });
        } catch (Exception failure) {
            raw.close();
            throw failure;
        }
    }

    private static String canonical(JsonNode node, String field) {
        String value = node.required(field).textValue();
        check(value != null && !value.isBlank() && value.equals(value.trim()));
        return value;
    }

    // Check wire types before Jackson can coerce enum ordinals, numeric strings or fractional lines.
    // Materialize one record at a time, including on the raw-link corroboration path.
    private static String validateRecord(JsonNode row, boolean link) {
        String id = canonical(row, "id");
        canonical(row, "producer");
        canonical(row, "generationId");
        if (link) {
            canonical(row, "sourceId");
            canonical(row, "targetId");
            canonical(row, "type");
            canonical(row, "reason");
            Confidence.valueOf(canonical(row, "confidence"));
        } else {
            canonical(row, "kind");
            canonical(row, "name");
        }
        JsonNode evidence = row.required("evidence");
        check(evidence.isArray() && !evidence.isEmpty());
        for (var item : evidence) {
            canonical(item, "producer");
            canonical(item, "reason");
            Confidence.valueOf(canonical(item, "confidence"));
            if (item.hasNonNull("precision")) EvidencePrecision.valueOf(canonical(item, "precision"));
            if (item.hasNonNull("sourcePath")) check(item.get("sourcePath").isTextual());
            if (item.hasNonNull("snippet")) check(item.get("snippet").isTextual());
            for (String field : List.of("lineStart", "lineEnd")) {
                if (item.hasNonNull(field)) check(item.get(field).isInt());
            }
        }
        return id;
    }

    private static long validateGraph(Path graph, String generation) throws IOException {
        try (var p = parser(graph)) {
            check(p.nextToken() == JsonToken.START_OBJECT);
            long links = 0;
            var seen = new HashSet<String>();
            var required = new HashSet<>(List.of("schemaVersion", "artifactGenerationId", "graphGenerationId",
                    "artifacts", "links"));
            while (p.nextToken() == JsonToken.FIELD_NAME) {
                String field = p.currentName();
                required.remove(field);
                var token = p.nextToken();
                switch (field) {
                    case "schemaVersion" -> check(GraphSnapshotSchemaVersions.GRAPH_SNAPSHOT_V1.equals(p.getValueAsString()));
                    case "artifactGenerationId", "graphGenerationId" -> check(generation.equals(p.getValueAsString()));
                    case "links", "artifacts" -> {
                        check(token == JsonToken.START_ARRAY);
                        boolean link = field.equals("links");
                        while (p.nextToken() == JsonToken.START_OBJECT) {
                            String id = validateRecord(p.readValueAsTree(), link);
                            if (link) links++;
                            else check(seen.add(id));
                        }
                        check(p.currentToken() == JsonToken.END_ARRAY);
                    }
                    default -> p.skipChildren();
                }
            }
            check(required.isEmpty() && p.currentToken() == JsonToken.END_OBJECT && p.nextToken() == null);
            return links;
        }
    }

    static Map<String, FileProof> fileProofs(Path facts, String generation,
            java.util.function.BiConsumer<String,String> inventory) throws IOException {
        return decodeFacts(parser(facts),generation,inventory,null);
    }

    // Authenticate the exact stream read by the parser, including any compressed suffix.
    static Map<String,FileProof> verifiedFacts(Path path,String generation,
            java.util.function.BiConsumer<String,String> inventory,String expected) throws Exception {
        var digest=MessageDigest.getInstance("SHA-256");
        try (var input=new DigestInputStream(SourceAccess.file(path).open(192L*MIB),digest)) {
            var decoder=parser(new FilterInputStream(input) {
                @Override public void close() { /* outer scope owns the compressed stream */ }
            },512L*MIB);
            var facts=decodeFacts(decoder,generation,inventory,null);
            input.transferTo(OutputStream.nullOutputStream());
            check(HexFormat.of().formatHex(digest.digest()).equals(expected));
            return facts;
        }
    }

    private static Map<String,FileProof> decodeFacts(JsonParser parser,String generation,
            java.util.function.BiConsumer<String,String> inventory, Set<String> duplicates) throws IOException {
        var seen=new HashSet<String>();
        var files = new HashMap<String, FileProof>();
        try (var p = parser) {
            check(p.nextToken() == JsonToken.START_OBJECT);
            boolean header = false;
            boolean entries = false;
            while (p.nextToken() == JsonToken.FIELD_NAME) {
                String key = p.currentName();
                p.nextToken();
                if (key.equals("header")) {
                    JsonNode h = p.readValueAsTree();
                    check(generation.equals(h.path("ownerGenerationId").textValue())
                            && FileFactCache.CACHE_SCHEMA_VERSION.equals(h.path("cacheSchemaVersion").textValue()));
                    header = true;
                } else if (key.equals("entries")) {
                    entries = true;
                    check(p.currentToken() == JsonToken.START_OBJECT);
                    while (p.nextToken() == JsonToken.FIELD_NAME) {
                        String path = p.currentName();
                        check(p.nextToken() == JsonToken.START_OBJECT);
                        String hash = null;
                        Set<String> ids = Set.of();
                        List<Link> raw = List.of();
                        while (p.nextToken() == JsonToken.FIELD_NAME) {
                            String field = p.currentName();
                            p.nextToken();
                            if (inventory != null && !field.equals("contentHash")) {
                                p.skipChildren();
                                continue;
                            }
                            switch (field) {
                                case "contentHash" -> hash = p.getValueAsString();
                                case "artifactIds" -> {
                                    var claims=Arrays.asList(p.readValueAs(String[].class));
                                    if (duplicates!=null) for(String id:claims)
                                        if ((id.startsWith("java.method:") || id.startsWith("java.class:")
                                                || id.startsWith("java.interface:")) && !seen.add(id)) duplicates.add(id);
                                    ids=Set.copyOf(claims);
                                }
                                case "rawLinks" -> {
                                    check(p.currentToken() == JsonToken.START_ARRAY);
                                    raw = new ArrayList<>();
                                    while (p.nextToken() == JsonToken.START_OBJECT) {
                                        JsonNode record = p.readValueAsTree();
                                        validateRecord(record, true);
                                        if (!generation.equals(record.get("generationId").textValue())) {
                                            raw.add(JSON.treeToValue(record, Link.class));
                                        }
                                    }
                                    check(p.currentToken() == JsonToken.END_ARRAY);
                                }
                                default -> p.skipChildren();
                            }
                        }
                        if (inventory != null) inventory.accept(path, hash);
                        else files.put(path, new FileProof(hash, ids, raw));
                    }
                    check(p.currentToken() == JsonToken.END_OBJECT);
                } else p.skipChildren();
            }
            check(header && entries && p.currentToken() == JsonToken.END_OBJECT && p.nextToken() == null);
        }
        return files;
    }

    private static void confirm(FileProof file, Link edge) {
        Set<Evidence> remaining = new HashSet<>(edge.evidence());
        boolean representative = false;
        for (Link raw : file.raw) {
            if (!raw.sourceId().equals(edge.sourceId()) || !raw.targetId().equals(edge.targetId())
                    || !raw.type().equals(edge.type()) || !raw.producer().equals(edge.producer())
                    || !raw.generationId().equals(edge.generationId()) || raw.confidence() != edge.confidence()
                    || !raw.fields().equals(edge.fields())) continue;
            if (edge.id().equals(raw.id()) && edge.evidence().contains(raw.evidence().getFirst())) {
                representative = true;
            }
            remaining.removeAll(raw.evidence());
        }
        check(representative && remaining.isEmpty());
    }

    private record Location(String path, Integer line) {}
    // A plain IOException survives Jackson's mid-serialization exception wrapping.
    private static final class ProjectionTooLarge extends IOException {}

    private static List<?> references(List<Evidence> evidence, boolean includeHashes) {
        var repeated = new HashSet<Location>();
        if (includeHashes && evidence.size() > 1) {
            var seen = new HashSet<Location>();
            for (var e : evidence) {
                if (e.lineStart() == null || !e.lineStart().equals(e.lineEnd())) continue;
                var key = new Location(e.sourcePath(), e.lineStart());
                if (!seen.add(key)) repeated.add(key);
            }
        }
        return evidence.stream().map(e -> {
            var fields = new LinkedHashMap<String, Object>();
            fields.put("producer", e.producer());
            fields.put("sourcePath", e.sourcePath());
            fields.put("lineStart", e.lineStart());
            fields.put("lineEnd", e.lineEnd());
            fields.put("confidence", e.confidence());
            fields.put("precision", e.precision());
            if (!repeated.isEmpty() && e.lineStart() != null && e.lineStart().equals(e.lineEnd())
                    && repeated.contains(new Location(e.sourcePath(), e.lineStart()))
                    && e.snippet() != null && e.snippet().length() <= 256) {
                byte[] bytes = e.snippet().getBytes(StandardCharsets.UTF_8);
                if (bytes.length <= 256) fields.put("contentHash", FileFactCache.contentHash(bytes));
            }
            return fields;
        }).toList();
    }

    private static Map<String, Object> fields(Map<String, Object> input, Set<String> allowed) {
        var result = new TreeMap<String, Object>();
        for (String key : allowed) if (input.containsKey(key)) result.put(key, input.get(key));
        return result;
    }

    private byte[] project(Publication pub, List<String> ids, String relation, boolean incremental, boolean hashes)
            throws IOException {
        var selected = new LinkedHashSet<>(ids);
        var links = new ArrayList<Object>();
        var files = new TreeMap<String, String>();
        if ("inventory".equals(relation)) {
            for (var entry : pub.files.entrySet()) {
                String path = entry.getKey();
                if (!path.endsWith(".java")) continue;
                check(!path.startsWith("/") && !path.contains("\\") && !path.contains(":")
                        && !path.contains("//") && path.chars().noneMatch(Character::isISOControl));
                for (String part : path.split("/")) check(!part.equals(".") && !part.equals(".."));
                String hash = entry.getValue().hash;
                check(hash != null && hash.matches("sha256:[0-9a-f]{64}") && files.size() < 50_000);
                files.put(path, hash);
            }
        } else if (relation != null) {
            for (Link edge : new View(pub,incremental).incoming(ids.getFirst(),relation,Long.MAX_VALUE)) {
                selected.add(edge.sourceId());
                links.add(Map.of("id", edge.id(), "sourceId", edge.sourceId(), "targetId", edge.targetId(),
                        "type", edge.type(), "generationId", edge.generationId(), "confidence", edge.confidence(),
                        "producer", edge.producer(), "fields", fields(edge.fields(), LINK_FIELDS),
                        "evidence", references(edge.evidence(), hashes)));
            }
        }
        var artifacts = new ArrayList<Object>();
        for (String id : selected) {
            Artifact a = pub.snapshot.artifact(id).orElseThrow();
            var proof = pub.files.get(a.sourceLocation());
            check(proof.ids.contains(id) && proof.hash.matches("sha256:[0-9a-f]{64}"));
            files.put(a.sourceLocation(), proof.hash);
            artifacts.add(Map.of("id", a.id(), "kind", a.kind(), "name", a.name(), "qualifiedName", a.qualifiedName(),
                    "sourceLocation", a.sourceLocation(), "generationId", a.generationId(), "producer", a.producer(),
                    "fields", fields(a.fields(), Set.of("testScope")), "evidence", references(a.evidence(), false)));
        }
        var out = new ByteArrayOutputStream();
        var bounded = new OutputStream() {
            @Override public void write(int value) throws IOException {
                if (out.size() >= limit) throw new ProjectionTooLarge();
                out.write(value);
            }
            @Override public void write(byte[] bytes, int off, int len) throws IOException {
                if (len > limit - out.size()) throw new ProjectionTooLarge();
                out.write(bytes, off, len);
            }
        };
        JSON.writeValue(bounded, Map.of("rootHash", rootHash(pub.key.root), "generation", pub.key.generation,
                "digests", List.of(pub.key.graphHash, pub.key.cacheHash),
                "ids", ids, "links", links, "artifacts", artifacts, "files", files));
        return out.toByteArray();
    }
}
