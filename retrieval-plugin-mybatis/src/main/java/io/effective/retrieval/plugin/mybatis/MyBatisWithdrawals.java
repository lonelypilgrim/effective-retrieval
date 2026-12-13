package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RebindingContext;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class MyBatisWithdrawals {
    private MyBatisWithdrawals() {
    }

    static Set<String> verify(List<Artifact> current, RebindingContext context) {
        MyBatisLineage.Run run = context.runState().get(MyBatisAnalysis.RUN_SLOT);
        if (run == null || context.priorGeneration().isEmpty()) {
            return Set.of();
        }
        Map<String, Artifact> live = new HashMap<>();
        current.forEach(artifact -> live.put(artifact.id(), artifact));
        Map<String, Map<String, Link>> currentLinks = new HashMap<>();
        run.directionalLinks().forEach(link ->
                currentLinks.computeIfAbsent(link.sourceId(), key -> new HashMap<>()).put(link.id(), link));
        Map<String, Set<String>> shadows = context.runState().get(MyBatisAnalysis.JAVA_SHADOWS);
        if (shadows == null) {
            shadows = Map.of();
        }

        Set<String> missingTables = new HashSet<>();
        Set<String> oldStatements = new LinkedHashSet<>();
        for (String id : context.priorArtifactIds()) {
            if (id.startsWith("db.table:") && !live.containsKey(id)) {
                missingTables.add(id);
            } else if (id.startsWith("mybatis.statement:")) {
                oldStatements.add(id);
            }
        }
        if (missingTables.isEmpty() && shadows.isEmpty()) {
            return Set.of();
        }

        Set<String> withdrawnStatements = new LinkedHashSet<>();
        Set<String> provenTables = new LinkedHashSet<>();
        Set<String> unprovenTables = new HashSet<>();
        boolean completeLookup = true;
        Map<String, List<Link>> legacy = new HashMap<>();
        for (String id : oldStatements) {
            var exact = context.priorArtifact(id).filter(old -> owned(old, "mybatis.statement"));
            if (exact.isEmpty()) {
                completeLookup = false;
                continue;
            }
            Artifact old = exact.orElseThrow();
            Artifact replacement = live.get(id);
            boolean shadowed = replacement == null && old.fields().containsKey("mybatis.declaringType")
                    && shadows.getOrDefault(id, Set.of()).stream().anyMatch(context.changedPaths()::contains);
            if (shadowed) {
                withdrawnStatements.add(id);
            }
            if (missingTables.isEmpty()) {
                continue;
            }
            var oldLinks = context.priorOutgoing(id);
            if (oldLinks.isEmpty()) {
                completeLookup = false;
                continue;
            }
            var outgoing = currentLinks.getOrDefault(id, Map.of());
            var priorLinks = oldLinks.orElseThrow();
            var script = priorLinks.stream().anyMatch(link ->
                    missingTables.contains(link.targetId()) && !outgoing.containsKey(link.id()))
                    ? MyBatisScriptWithdrawal.inspect(old, replacement) : null;
            for (Link link : priorLinks) {
                if (!missingTables.contains(link.targetId()) || !"mybatis".equals(link.producer())
                        || !Set.of("reads", "writes").contains(link.type())) {
                    continue;
                }
                boolean lost = !outgoing.containsKey(link.id());
                if (lost && (shadowed || sourceChanged(old, replacement, link, context)
                        || ambiguousInclude(replacement, link, context) || legacyLiteral(old, replacement, link)
                        || MyBatisDialectWithdrawal.proves(old, replacement, link)
                        || script != null && script.proves(link, outgoing)
                        || MyBatisGuardWithdrawal.unchanged(old, replacement) && MyBatisGuardWithdrawal.proves(old,
                        replacement, link, legacy.computeIfAbsent(id, run.legacyLinks())))) {
                    provenTables.add(link.targetId());
                } else {
                    unprovenTables.add(link.targetId());
                }
            }
        }
        if (completeLookup) {
            provenTables.removeAll(unprovenTables);
            for (String id : provenTables) {
                if (context.priorArtifact(id).filter(old -> owned(old, "db.table")).isPresent()) {
                    withdrawnStatements.add(id);
                }
            }
        }
        return withdrawnStatements;
    }

    private static boolean owned(Artifact artifact, String kind) {
        return kind.equals(artifact.kind()) && "mybatis".equals(artifact.producer())
                && artifact.evidence().stream().allMatch(evidence -> "mybatis".equals(evidence.producer()));
    }

    private static boolean sourceChanged(Artifact old, Artifact replacement, Link oldLink, RebindingContext context) {
        if (!old.fields().containsKey(MyBatisAnalysis.FIELD) || replacement == null
                || !(replacement.fields().get(MyBatisAnalysis.FIELD) instanceof Map<?, ?> analysis)
                || !"COMPLETE".equals(analysis.get("coverage"))) {
            return false;
        }
        return oldLink.evidence().stream().anyMatch(e -> context.changedPaths().contains(e.sourcePath()))
                || old.evidence().stream().anyMatch(e -> context.changedPaths().contains(e.sourcePath()))
                || oldLink.fields().get(MyBatisAnalysis.FIELD) instanceof Map<?, ?> dependency
                && dependency.get("sourceInputs") instanceof List<?> paths
                && paths.stream().anyMatch(path -> path instanceof String input && context.changedPaths().contains(input));
    }

    private static boolean ambiguousInclude(Artifact replacement, Link oldLink, RebindingContext context) {
        if (replacement == null || !(replacement.fields().get(MyBatisAnalysis.FIELD) instanceof Map<?, ?> next)
                || !(next.get("issues") instanceof List<?> issues)
                || !(oldLink.fields().get(MyBatisAnalysis.FIELD) instanceof Map<?, ?> prior)
                || !(prior.get("support") instanceof List<?> support) || support.isEmpty()
                || !(prior.get("omittedSupportCount") instanceof Number omitted) || omitted.intValue() != 0) {
            return false;
        }
        return support.stream().allMatch(sample -> sample instanceof Map<?, ?> witness
                && "JSQLPARSER".equals(witness.get("provenance"))
                && witness.get("evidence") instanceof Map<?, ?> evidence
                && witness.get("conditions") instanceof List<?> conditions
                && conditions.stream().anyMatch(condition -> condition instanceof Map<?, ?> include
                && issues.stream().anyMatch(issue -> issue instanceof Map<?, ?> ambiguity
                && supersedesInclude(include, evidence, ambiguity, context.changedPaths()))));
    }

    private static boolean supersedesInclude(Map<?, ?> include, Map<?, ?> evidence, Map<?, ?> issue,
            Set<String> changed) {
        if (!"include".equals(include.get("kind")) || !"ambiguous".equals(issue.get("detail"))
                || Boolean.TRUE.equals(issue.get("candidatePathsTruncated"))
                || !(include.get("includeKey") instanceof String key) || !key.equals(issue.get("includeKey"))
                || !(include.get("fragmentPath") instanceof String path) || !path.equals(evidence.get("path"))
                || !(issue.get("candidatePaths") instanceof List<?> paths) || !paths.contains(path)
                || !(evidence.get("lineStart") instanceof Number start) || !(evidence.get("lineEnd") instanceof Number end)
                || !(include.get("fragmentLineStart") instanceof Number fragmentStart)
                || !(include.get("fragmentLineEnd") instanceof Number fragmentEnd)) {
            return false;
        }
        return start.intValue() >= fragmentStart.intValue() && end.intValue() <= fragmentEnd.intValue()
                && paths.stream().anyMatch(p -> p instanceof String candidate
                && !path.equals(candidate) && changed.contains(candidate));
    }

    private static boolean legacyLiteral(Artifact old, Artifact replacement, Link link) {
        if (replacement == null || old.fields().containsKey(MyBatisAnalysis.FIELD)
                || !(old.fields().get("sql") instanceof String sql)
                || replacement.evidence().stream().noneMatch(e -> old.sourceLocation().equals(e.sourcePath()))) {
            return false;
        }
        try {
            return MyBatisSqlAnalyzer.invalidatesLegacyLiteralReference(sql,
                    DatabaseTableIdentity.parse(link.targetId(), "sql"), link.type());
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
