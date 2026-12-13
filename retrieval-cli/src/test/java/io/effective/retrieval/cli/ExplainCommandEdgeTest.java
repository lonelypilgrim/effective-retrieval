package io.effective.retrieval.cli;

import io.effective.retrieval.cli.commands.ExplainCommand;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ExplainCommandEdgeTest {
    @Test
    void legacyConstructorDefaultsCursorAndFilters() {
        ExplainCommand command = new ExplainCommand("artifact:Entry", 5, 0.4, 7, 8192);

        var query = command.toQuery();

        assertThat(query.entryArtifactId()).isEqualTo("artifact:Entry");
        assertThat(query.controls().maxDepth()).isEqualTo(5);
        assertThat(query.controls().maxHops()).isEqualTo(5);
        assertThat(query.controls().minScore()).isEqualTo(0.4);
        assertThat(query.controls().maxResults()).isEqualTo(7);
        assertThat(query.controls().maxResponseSize()).isEqualTo(8192);
        assertThat(query.cursor()).isNull();
        assertThat(query.allowedArtifactKinds()).isEmpty();
        assertThat(query.controls().allowedLinkTypes()).isEmpty();
    }

    @Test
    void nullFilterSetsBecomeEmptySets() {
        ExplainCommand command = new ExplainCommand("artifact:Entry", 4, 0.25, 10, 32768,
                null, null, null);

        var query = command.toQuery();

        assertThat(query.controls().allowedLinkTypes()).isEmpty();
        assertThat(query.allowedArtifactKinds()).isEmpty();
    }

    @Test
    void preservesExplicitCursorAndFilterSets() {
        ExplainCommand command = new ExplainCommand("artifact:Entry", 4, 0.25, 10, 32768,
                "cursor-2", Set.of("reads", "calls"), Set.of("db.table"));

        var query = command.toQuery();

        assertThat(query.cursor()).isEqualTo("cursor-2");
        assertThat(query.controls().allowedLinkTypes()).containsExactlyInAnyOrder("reads", "calls");
        assertThat(query.allowedArtifactKinds()).containsExactly("db.table");
    }
}
