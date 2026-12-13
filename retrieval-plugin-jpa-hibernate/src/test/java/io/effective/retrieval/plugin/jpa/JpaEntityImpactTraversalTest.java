package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.graph.snapshot.ImpactTraversalResult;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 202 (T013, SC-001) — the headline fix proven end-to-end: with the references_entity edge in a real
 * graph snapshot, {@code findImpacted} (the engine behind {@code impact jpa.entity:X}, which follows INCOMING
 * edges) returns the referencing class as a dependent — no longer 0 (the row-075 regression).
 */
class JpaEntityImpactTraversalTest {

    @TempDir
    Path projectRoot;

    @Test
    void impactOnEntityReturnsReferencingClassAsDependent() throws IOException {
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/model/PatientIdentifier.java",
                "package com.x.model;\n"
                        + "import javax.persistence.Entity;\n"
                        + "@Entity\n"
                        + "public class PatientIdentifier {}\n");
        JpaUsageFixtureArtifacts.write(projectRoot, "com/x/dao/HibernatePatientDAO.java",
                "package com.x.dao;\n"
                        + "import com.x.model.PatientIdentifier;\n"
                        + "import java.util.List;\n"
                        + "public class HibernatePatientDAO {\n"
                        + "    public List<PatientIdentifier> getPatientIdentifiers() { return null; }\n"
                        + "}\n");

        List<Artifact> artifacts = JpaUsageFixtureArtifacts.snapshot(projectRoot);
        List<Link> links = new JpaEntityUsageLinkExtractor()
                .extract(JpaUsageFixtureArtifacts.linkContext(projectRoot));
        assertThat(links).hasSize(1);

        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-art", "gen-graph", artifacts, links);
        ImpactTraversalResult result = new GraphTraversalService()
                .findImpacted(snapshot, "jpa.entity:com.x.model.PatientIdentifier", 5);

        assertThat(result.hops()).extracting(ImpactHop::artifactId)
                .containsExactly("java.class:com.x.dao.HibernatePatientDAO");
        assertThat(result.hops()).extracting(ImpactHop::linkType)
                .containsExactly("references_entity");
    }
}
