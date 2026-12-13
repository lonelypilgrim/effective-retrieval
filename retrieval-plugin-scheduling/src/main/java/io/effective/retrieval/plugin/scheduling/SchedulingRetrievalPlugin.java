package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;

/**
 * Feature 158 — the scheduling plugin (the 17th in the roster). A single
 * {@link ScheduledMethodArtifactExtractor} mints two {@code role.entry} artifact kinds
 * ({@code scheduling.scheduled_method} for Spring {@code @Scheduled}, {@code scheduling.quartz_job} for
 * concrete Quartz job classes); a {@link SchedulingLinkExtractor} derives the one link type
 * ({@code scheduling.runs}) from the artifact snapshot via its OWN in-memory {@link SchedulingMethodIndex}
 * (NO runtime plugin→plugin dependency); a {@link SchedulingRoleClassifier} anchors {@code role.entry}.
 *
 * <p>Core MUST NOT depend on this plugin: the {@code get_architecture} "Scheduled Entrypoints" section
 * consumes the {@code scheduling.*} kinds as registered KIND STRINGS only.
 */
public class SchedulingRetrievalPlugin implements RetrievalPlugin {

    static final String PLUGIN_ID = "scheduling";

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            PLUGIN_ID, "0.1.0",
            List.of(), List.of(),
            List.of(ScheduledMethodArtifactExtractor.KIND_SCHEDULED_METHOD,
                    ScheduledMethodArtifactExtractor.KIND_QUARTZ_JOB),
            List.of(SchedulingLinkExtractor.LINK_TYPE),
            SchedulingDiagnosticCodes.all(),
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of("scheduling.entrypoints",
                    // Feature 162 (FR-005/D4): PER_FILE_SAFE — the sole artifact extractor threads
                    // context::accepts; @Scheduled/Quartz entrypoints derive from each Java file's own
                    // annotations.
                    io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE),
            List.of(new PluginConfigKey("filePatterns", "list<string>",
                    List.of("*.java"),
                    "File NAME glob patterns for the Java source the recognizers parse (default: *.java). "
                            + "Java source roots are governed by the standard project source-root resolution; "
                            + "this is a documented default, not a hard-coded layout.")));

    private final ScheduledMethodArtifactExtractor artifactExtractor = new ScheduledMethodArtifactExtractor();
    private final SchedulingLinkExtractor linkExtractor = new SchedulingLinkExtractor();
    private final SchedulingRoleClassifier roleClassifier = new SchedulingRoleClassifier();

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> {
            // FR-008/FR-010: placeholder-schedule honesty fires during artifact extraction; register its
            // budget (cap 10) on THIS context and route the diagnostic through the budgeted sink.
            context.budgetDiagnostics(SchedulingDiagnosticCodes.CRON_PLACEHOLDER_UNRESOLVED,
                    SchedulingDiagnosticCodes.SAMPLE_LIMIT);
            return artifactExtractor.extract(projectRoot, context.projectProfile(), context::accepts,
                    context::emitBudgeted, io.effective.retrieval.javaparse.ParseService.forRun(context));
        });
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(context -> {
            context.budgetDiagnostics(SchedulingDiagnosticCodes.TARGET_UNRESOLVED,
                    SchedulingDiagnosticCodes.SAMPLE_LIMIT);
            context.budgetDiagnostics(SchedulingDiagnosticCodes.TARGET_AMBIGUOUS,
                    SchedulingDiagnosticCodes.SAMPLE_LIMIT);
            context.budgetDiagnostics(SchedulingDiagnosticCodes.CRON_PLACEHOLDER_UNRESOLVED,
                    SchedulingDiagnosticCodes.SAMPLE_LIMIT);
            return linkExtractor.extract(context.artifacts(), context::emitBudgeted);
        });
    }

    @Override
    public List<RoleClassifier> roleClassifiers() {
        return List.of(roleClassifier);
    }

    /**
     * Feature 249 (FR-005, L-2): the scheduling plugin owns BOTH scheduling entrypoint kinds. Each
     * resolves its handler via the single-hop {@code scheduling.runs} link this plugin mints (replacing
     * the old {@code startsWith("scheduling.")} prefix special case with an explicit two-kind enumeration
     * — byte-identical because exactly these two {@code scheduling.*} kinds exist).
     */
    @Override
    public List<EntrypointKindDeclaration> entrypointKinds() {
        return List.of(
                new EntrypointKindDeclaration(ScheduledMethodArtifactExtractor.KIND_SCHEDULED_METHOD,
                        List.of(SchedulingLinkExtractor.LINK_TYPE)),
                new EntrypointKindDeclaration(ScheduledMethodArtifactExtractor.KIND_QUARTZ_JOB,
                        List.of(SchedulingLinkExtractor.LINK_TYPE)));
    }

    @Override
    public String summarize(Artifact artifact) {
        if (ScheduledMethodArtifactExtractor.KIND_SCHEDULED_METHOD.equals(artifact.kind())) {
            Object scheduleKind = artifact.fields().get("scheduleKind");
            return "Scheduled " + scheduleKind + " " + renderSchedule(artifact)
                    + " → " + artifact.fields().get("targetType") + "#" + artifact.fields().get("targetMethod");
        }
        if (ScheduledMethodArtifactExtractor.KIND_QUARTZ_JOB.equals(artifact.kind())) {
            return "Quartz job " + artifact.fields().get("jobClass");
        }
        return artifact.summary();
    }

    private static String renderSchedule(Artifact artifact) {
        String cron = string(artifact, "cronExpression");
        if (!cron.isBlank()) {
            return cron;
        }
        String fixedRate = string(artifact, "fixedRate");
        if (!fixedRate.isBlank()) {
            return "fixedRate=" + fixedRate;
        }
        String fixedDelay = string(artifact, "fixedDelay");
        if (!fixedDelay.isBlank()) {
            return "fixedDelay=" + fixedDelay;
        }
        return "unknown";
    }

    private static String string(Artifact artifact, String key) {
        Object value = artifact.fields().get(key);
        return value == null ? "" : String.valueOf(value);
    }
}
