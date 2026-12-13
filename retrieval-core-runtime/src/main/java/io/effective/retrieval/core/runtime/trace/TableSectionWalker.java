package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.Access;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.EntityRepositoryMapper;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.StatementReaderWriter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Feature 169 (FR-012) — walks a table's TWO opposite-direction sections.
 *
 * <ul>
 *   <li><b>(a) MyBatis statement readers/writers — FORWARD.</b> {@code table.read_by}/
 *       {@code table.written_by} are minted source=table→statement, so the readers/writers are
 *       {@code linksFrom(table)} (NOT {@code findImpacted}). Each reached {@code mybatis.statement}
 *       resolves to its mapper TYPE ({@code java.class}/{@code java.interface}) via the REVERSE
 *       {@code class.implements_statement} hop ({@code neighborsIn(statement)}). No statement→method
 *       link exists (C2).</li>
 *   <li><b>(b) JPA entity/repository mappers — REVERSE, bounded FIXED depth-2.</b> {@code maps_to} is
 *       source=entity→table (so the entity is {@code linksTo(table)} at depth 1) and
 *       {@code repository_for_entity} is source=repo→entity (so the repository is {@code linksTo(entity)}
 *       at depth 2). This is a direct reverse-{@code linksTo} walk whose depth is STRUCTURALLY bounded to
 *       2 by the two link types it follows — it does NOT call {@code findImpacted} (a generic unbounded
 *       impact walk would over-reach past the entity/repository frontier; the fixed 2-hop reverse here is
 *       inherently bounded — FR-012(b)/FR-020).</li>
 * </ul>
 *
 * <p>{@code reversePaths} is BANNED. Each section is honest-empty when its idiom is absent.
 */
public final class TableSectionWalker {

    private final GraphSnapshot snapshot;
    private final TraceHopFactory hops;
    private final Function<String, Optional<Artifact>> lookup;

    public TableSectionWalker(GraphSnapshot snapshot, Function<String, Optional<Artifact>> lookup) {
        this.snapshot = snapshot;
        this.lookup = lookup;
        this.hops = new TraceHopFactory(lookup);
    }

    /** FORWARD: statement readers/writers + their mapper TYPE. Ordered by (access, statement.artifactId). */
    public List<StatementReaderWriter> myBatisSection(String tableId) {
        List<StatementReaderWriter> rows = new ArrayList<>();
        for (Link link : snapshot.linksFrom(tableId)) {
            Access access;
            if ("table.read_by".equals(link.type())) {
                access = Access.READ;
            } else if ("table.written_by".equals(link.type())) {
                access = Access.WRITE;
            } else {
                continue;
            }
            TraceHop statement = hops.fromLink(link.targetId(), link);
            Selection mapperType = lowestSource(link.targetId(), "class.implements_statement");
            rows.add(new StatementReaderWriter(statement, access, mapperType.hop(), mapperType.omitted()));
        }
        rows.sort(Comparator.comparing((StatementReaderWriter r) -> r.access().name())
                .thenComparing(r -> r.statement().artifactId()));
        return rows;
    }

    /**
     * REVERSE, FIXED depth-2: jpa.entity via {@code maps_to} reversed (depth 1) + springdata.repository
     * via {@code repository_for_entity} reversed (depth 2). The walk follows exactly those two reverse
     * link types, so it is structurally bounded to the entity/repository frontier and never descends
     * deeper (anything reachable only past depth 2 is excluded — JpaSectionDepthBoundTest).
     */
    public List<EntityRepositoryMapper> jpaSection(String tableId) {
        List<EntityRepositoryMapper> rows = new ArrayList<>();
        // Depth 1: reverse neighbors of the table that are jpa.entity via maps_to.
        for (Link link : sortedLinksTo(tableId)) {
            if (!"maps_to".equals(link.type())) {
                continue;
            }
            Artifact entity = lookup.apply(link.sourceId()).orElse(null);
            if (entity == null || !"jpa.entity".equals(entity.kind())) {
                continue;
            }
            TraceHop entityHop = hops.fromLink(link.sourceId(), link);
            // Depth 2: the repository reverse-mapped to this entity (repository_for_entity reversed).
            Selection repository = lowestSource(link.sourceId(), "repository_for_entity");
            rows.add(new EntityRepositoryMapper(entityHop, repository.hop(), repository.omitted()));
        }
        rows.sort(Comparator.comparing(r -> r.entity().artifactId()));
        return rows;
    }

    /** The listed association (or null) and how many OTHER distinct qualifying sources it stands for. */
    private record Selection(TraceHop hop, int omitted) {
    }

    /**
     * The lowest-id source of {@code linkType} into {@code targetId}. Both table idioms point their
     * association AT the row subject -- class.implements_statement is TYPE -> statement and
     * repository_for_entity is repo -> entity -- so the candidates are neighborsIn(target). Feature 447
     * (GPH-16): ONE predicate decides both the selection and the omission count, so the two cannot drift.
     */
    private Selection lowestSource(String targetId, String linkType) {
        Link best = null;
        Set<String> sources = new HashSet<>();
        for (Link link : sortedLinksTo(targetId)) {
            if (linkType.equals(link.type())) {
                sources.add(link.sourceId());
                if (best == null || link.sourceId().compareTo(best.sourceId()) < 0) {
                    best = link;
                }
            }
        }
        return best == null ? new Selection(null, 0)
                : new Selection(hops.fromLink(best.sourceId(), best), sources.size() - 1);
    }

    private List<Link> sortedLinksTo(String targetId) {
        List<Link> links = new ArrayList<>();
        for (Link link : snapshot.linksTo(targetId)) {
            links.add(link);
        }
        links.sort(Comparator.comparing(Link::sourceId).thenComparing(Link::type));
        return links;
    }
}
