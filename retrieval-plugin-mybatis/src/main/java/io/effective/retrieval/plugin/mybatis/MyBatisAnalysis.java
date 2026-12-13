package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.util.List;
import java.util.Map;

final class MyBatisAnalysis {
    static final String FIELD = "mybatis.analysis";
    static final String RUN_SLOT = "mybatis.lineage";
    static final String JAVA_SHADOWS = "mybatis.java-shadows";
    static final String HOLE = "__ER_MYBATIS_HOLE__";

    private MyBatisAnalysis() {
    }

    record Origin(String path, int startLine, int endLine, EvidencePrecision precision) {
        static Origin of(io.effective.retrieval.javaparse.constant.SourceOrigin origin) {
            return new Origin(origin.path(), origin.startLine(), origin.endLine(), origin.precision());
        }

        Evidence evidence(Confidence confidence, String reason) {
            return new Evidence("mybatis", path, startLine, endLine, "", reason, confidence, precision);
        }

        Map<String, Object> fields() {
            return Map.of("path", path, "lineStart", startLine, "lineEnd", endLine,
                    "precision", precision.name());
        }
    }

    /**
     * A parsed mapper node. {@code tagEndLine} is the line on which the node's start tag ends
     * (feature 504): the origin's start line is the start tag's opening '<', and a start-tag-only
     * citation (the mapper declaration) spans the two.
     */
    record Node(String tag, String text, Map<String, String> attributes, List<Node> children, Origin origin,
                int tagEndLine) {
        Node {
            attributes = Map.copyOf(attributes);
            children = List.copyOf(children);
        }

        Node(String tag, String text, Map<String, String> attributes, List<Node> children, Origin origin) {
            this(tag, text, attributes, children, origin, origin == null ? 0 : origin.startLine());
        }
    }

    record Declaration(String namespace, String name, String kind, String databaseId, String canonicalOwner,
                       Origin origin, Node sql, String sourceSql, String unresolvedReason,
                       Map<String, Object> provider, List<String> bindingInputPaths, List<String> selectorInputPaths,
                       List<KeyQuery> keyQueries) {
        Declaration {
            provider = provider == null ? Map.of() : Map.copyOf(provider);
            bindingInputPaths = List.copyOf(bindingInputPaths);
            selectorInputPaths = List.copyOf(selectorInputPaths);
            keyQueries = List.copyOf(keyQueries);
        }

        Declaration(String namespace, String name, String kind, String databaseId, String canonicalOwner,
                Origin origin, Node sql, String sourceSql, String unresolvedReason, Map<String, Object> provider,
                List<String> bindingInputPaths, List<String> selectorInputPaths) {
            this(namespace, name, kind, databaseId, canonicalOwner, origin, sql, sourceSql, unresolvedReason,
                    provider, bindingInputPaths, selectorInputPaths, List.of());
        }

        Declaration withKeyQueries(List<KeyQuery> keys) {
            return new Declaration(namespace, name, kind, databaseId, canonicalOwner, origin, sql, sourceSql,
                    unresolvedReason, provider, bindingInputPaths, selectorInputPaths, keys);
        }

        Declaration(String namespace, String name, String kind, String databaseId, String canonicalOwner,
                Origin origin, Node sql, String sourceSql, String unresolvedReason, Map<String, Object> provider) {
            this(namespace, name, kind, databaseId, canonicalOwner, origin, sql, sourceSql, unresolvedReason,
                    provider, List.of(), List.of());
        }

        String id() {
            return ArtifactIds.myBatisStatement(namespace, name);
        }
    }

    record KeyQuery(Declaration sql, String order) {
    }

    record Fragment(String namespace, String name, String databaseId, Node body) {
    }

    record Mapper(String namespace, Origin origin, int tagEndLine) {
    }

    record Inputs(List<Declaration> declarations, List<Fragment> fragments, List<Mapper> mappers) {
        Inputs {
            declarations = List.copyOf(declarations);
            fragments = List.copyOf(fragments);
            mappers = List.copyOf(mappers);
        }
    }

    record Segment(int start, int end, Origin origin) {
    }

    record Variant(String sql, List<Segment> segments, List<Map<String, Object>> conditions,
                   boolean noMapping, boolean unresolved) {
        Variant {
            segments = List.copyOf(segments);
            conditions = List.copyOf(conditions);
        }

        List<String> additionalInputPaths(int start, int end, Origin evidence) {
            return segments.stream().filter(s -> s.start() < end && start < s.end())
                    .map(s -> s.origin().path()).filter(path -> !path.equals(evidence.path()))
                    .distinct().toList();
        }

        Origin originFor(int start, int end, Origin enclosing) {
            return segments.stream().filter(s -> s.start() <= start && s.end() >= end)
                    .map(Segment::origin).findFirst()
                    .orElseGet(() -> new Origin(enclosing.path(), enclosing.startLine(), enclosing.endLine(),
                            EvidencePrecision.PARTIAL_LINE));
        }
    }

    record Expansion(List<Variant> variants, List<String> reasons) {
        Expansion {
            variants = List.copyOf(variants);
            reasons = List.copyOf(reasons);
        }
    }
}
