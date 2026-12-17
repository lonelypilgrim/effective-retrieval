package io.effective.retrieval.core.runtime.index;

import java.nio.file.Path;
import static org.assertj.core.api.Assertions.assertThat;

/** Exercise the real no-op receipt transitions independently of incremental planner choices. */
public final class NoOpPublication {
    private NoOpPublication() {}
    public static void complete(Path root) {
        var initial=GenerationPublication.inspect(root);
        var workspace=IndexingCoordinator.workspacePath(root);
        var checking=GenerationPublication.beginChecking(workspace,initial);
        assertThat(checking).isNotNull();
        assertThat(GenerationPublication.inspect(root).checking()).isTrue();
        GenerationPublication.completeCheck(workspace,checking);
        var refreshed=GenerationPublication.inspect(root);
        assertThat(refreshed.generation()).isEqualTo(initial.generation());
        assertThat(refreshed.epoch()).isNotEqualTo(initial.epoch());
        assertThat(refreshed.servingEpoch()).isEqualTo(initial.servingEpoch());
        assertThat(refreshed.reusable()).isTrue();
    }
}
