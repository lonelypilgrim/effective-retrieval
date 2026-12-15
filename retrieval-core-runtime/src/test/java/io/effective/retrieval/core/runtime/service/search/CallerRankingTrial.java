package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.graph.snapshot.CallsFacetPolicy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Feature 543, experimental pre-page ordering. Deliberately absent from the distribution. */
public final class CallerRankingTrial {
    public record Result(List<RankedResult> rows, Map<String, Link> witnesses, String token,
                         String subject, String reason) {}

    private static final Set<String> TYPES = Set.of("java.class","java.interface","java.enum",
            "java.record","java.annotation");
    private static final Set<String> CALLABLE = Set.of("java.method","java.constructor");
    private final String generation;
    private final Map<String,Artifact> nodes = new HashMap<>();
    private final Map<String,List<String>> names = new HashMap<>();
    private final Map<String,List<String>> members = new HashMap<>();
    private final Map<String,List<Link>> calls = new HashMap<>();

    public CallerRankingTrial(String generation, Iterable<Artifact> artifacts, Iterable<Link> links) {
        this.generation = Objects.requireNonNull(generation);
        for (Artifact a : artifacts) {
            if (!TYPES.contains(a.kind()) && !CALLABLE.contains(a.kind())) continue;
            if (!Set.of("artifacts-1",generation).contains(a.generationId()) || nodes.put(a.id(),a) != null)
                throw new IllegalArgumentException("foreign or duplicate artifact");
            if (TYPES.contains(a.kind())) {
                register(names,a.name(),a.id(),2);
                register(names,a.qualifiedName(),a.id(),2);
            } else if ("java.method".equals(a.kind())) {
                register(names,a.name(),a.id(),2);
                register(names,signature(a),a.id(),2);
            }
        }
        for (Link link : links) {
            Artifact source = nodes.get(link.sourceId());
            Artifact target = nodes.get(link.targetId());
            if (target == null || !CALLABLE.contains(target.kind())) continue;
            if ("calls".equals(link.type())) {
                register(calls,target.id(),link,2049);
            } else if ("declares".equals(link.type()) && source != null && TYPES.contains(source.kind())
                    && strong(link.confidence()) && ("graph-1".equals(link.generationId())
                    || generation.equals(link.generationId()))) {
                var declared = members.computeIfAbsent(source.id(),unused -> new ArrayList<>());
                if (declared.size() <= 256 && !declared.contains(target.id())) declared.add(target.id());
            }
        }
    }

    private static <T> void register(Map<String,List<T>> map,String key,T value,int cap) {
        if (key == null || key.isBlank()) return;
        var entries = map.computeIfAbsent(key,unused -> new ArrayList<>());
        if (entries.size() < cap && (cap != 2 || !entries.contains(value))) entries.add(value);
    }

    private static String signature(Artifact a) {
        String q = a.qualifiedName();
        return q == null ? null : q.substring(q.lastIndexOf('#')+1);
    }

    private static boolean strong(Confidence c) {
        return c == Confidence.INFERRED || c == Confidence.EXACT;
    }

    private boolean proof(Link link) {
        Artifact caller = nodes.get(link.sourceId());
        if (caller == null || !CALLABLE.contains(caller.kind()) || !strong(link.confidence())
                || !generation.equals(link.generationId()) || !CallsFacetPolicy.keep(CallsFacetPolicy.defaults(),link)
                || !"direct".equals(link.fields().get("invocationForm"))
                || !"must".equals(link.fields().get("targetResolution"))
                || !"exact-member".equals(link.fields().get("targetPrecision"))) return false;
        return link.evidence().stream().anyMatch(e -> e.sourcePath() != null && !e.sourcePath().isBlank()
                && e.sourcePath().equals(caller.sourceLocation()) && strong(e.confidence())
                && (e.precision() == EvidencePrecision.EXACT_LINE || e.precision() == EvidencePrecision.EXACT_RANGE)
                && e.lineStart() != null && e.lineStart() > 0 && e.lineEnd() != null && e.lineEnd() >= e.lineStart());
    }

    private static Result skip(List<RankedResult> rows, String reason) {
        return new Result(rows,Map.of(),"","",reason);
    }

    public Result order(String query, String current, boolean eligible, List<RankedResult> rows) {
        if (!eligible || !generation.equals(current)) return skip(rows,"restricted");
        if (query == null || query.length() > 256 || !query.endsWith(" callers")) return skip(rows,"intent");
        if (rows.size() > 4096) return skip(rows,"rows");
        String text = query.substring(0,query.length()-8);
        String[] parts = text.split("[# ]",-1);
        if (parts.length > 2 || parts[0].isEmpty()) return skip(rows,"syntax");
        List<String> options = names.getOrDefault(parts[0],List.of());
        if (options.size() != 1) return skip(rows,options.isEmpty() ? "absent" : "ambiguous");
        String subject = options.getFirst();
        List<String> targets;
        if (TYPES.contains(nodes.get(subject).kind())) {
            targets = members.getOrDefault(subject,List.of());
            if (targets.size() > 256) return skip(rows,"members");
            if (parts.length == 2) {
                targets = targets.stream().filter(id -> parts[1].equals(nodes.get(id).name())
                        || parts[1].equals(signature(nodes.get(id)))).toList();
                if (targets.size() != 1) return skip(rows,targets.isEmpty() ? "absent" : "ambiguous");
                subject = targets.getFirst();
            }
        } else {
            if (parts.length != 1) return skip(rows,"syntax");
            targets = List.of(subject);
        }
        Map<String,Link> proofs = new HashMap<>();
        int seen = 0;
        for (String id : targets) {
            var edges = calls.getOrDefault(id,List.of());
            seen += edges.size();
            if (seen > 2048) return skip(rows,"fanout");
            for (var link : edges) {
                if (proof(link)) proofs.merge(link.sourceId(),link,(a,b) -> a.id().compareTo(b.id()) <= 0 ? a : b);
            }
        }
        var first = new ArrayList<RankedResult>();
        var rest = new ArrayList<RankedResult>();
        Map<String,Link> matched = new HashMap<>();
        for (var row : rows) {
            Link witness = proofs.get(row.artifactId());
            if (witness == null) rest.add(row);
            else {
                first.add(row);
                matched.put(row.artifactId(),witness);
            }
        }
        first.addAll(rest);
        var known = Map.copyOf(matched);
        if (first.equals(rows))
            return new Result(rows,known,"",subject,known.isEmpty() ? "no-match" : "stable");
        for (int i=0;i<first.size();i++) first.set(i,first.get(i).withRank(i+1));
        return new Result(List.copyOf(first),known,token(query,subject),subject,"moved");
    }

    private static String token(String query,String subject) {
        try {
            byte[] bytes = ("caller-trial-v1\0"+query+"\0"+subject).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
