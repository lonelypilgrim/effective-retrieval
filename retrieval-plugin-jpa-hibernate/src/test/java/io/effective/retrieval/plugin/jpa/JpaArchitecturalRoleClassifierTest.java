package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JpaArchitecturalRoleClassifierTest {
    private final JpaArchitecturalRoleClassifier classifier = new JpaArchitecturalRoleClassifier();

    @Test
    void classifiesJpaEntitiesAndEntityTableLinksAsDataStores() {
        Artifact entity = artifact("jpa.entity:com.acme.Order", "jpa.entity", Map.of("table", "ORDERS"));
        Link mapsTo = link(entity.id(), "db.table:catalog=@missing;schema=@missing;table=u:ORDERS", "maps_to");

        assertThat(classifier.classify(RoleClassificationContext.forArtifact(profile(), entity, "gen-1")).role())
                .isEqualTo(ArchitecturalRole.DATA_STORE);
        assertThat(classifier.classify(RoleClassificationContext.forLink(profile(), mapsTo, entity, null, "gen-1"))
                .role()).isEqualTo(ArchitecturalRole.DATA_STORE);
    }

    @Test
    void returnsNoRoleForRelationshipOrSchemaOnlyInference() {
        Link relationship = link("jpa.entity:Order", "jpa.entity:Customer", "relationship");

        assertThat(classifier.classify(RoleClassificationContext.forLink(profile(), relationship, null, null,
                "gen-1")).role()).isNull();
    }

    private ProjectProfile profile() {
        return new ProjectProfile("default", Path.of("."), List.of(), List.of(), Map.of(), List.of(), Map.of(),
                "gen-1");
    }

    private Artifact artifact(String id, String kind, Map<String, Object> fields) {
        return new Artifact(id, kind, "orders", id.substring(id.indexOf(':') + 1), id, "summary",
                id, "src/Order.java", fields, "jpa-hibernate", "gen-1",
                List.of(evidence()));
    }

    private Link link(String sourceId, String targetId, String type) {
        return new Link(sourceId + ":" + type + ":" + targetId, sourceId, targetId, type, Confidence.EXACT,
                type, Map.of(), "jpa-hibernate", "gen-1", List.of(evidence()));
    }

    private Evidence evidence() {
        return new Evidence("jpa-hibernate", "src/Order.java", 1, 2, "Order", "fixture", Confidence.EXACT);
    }
}
