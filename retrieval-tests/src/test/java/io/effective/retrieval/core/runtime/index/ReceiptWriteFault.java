package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.tests.fixtures.ReceiptFixtures;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/** Exercise a real forced rebuild through a failing sidecar sink on just this instance. */
public final class ReceiptWriteFault {
    private ReceiptWriteFault() {}

    public static RetrievalStatus publish(Path root) {
        var service = ReceiptFixtures.factory().create(root);
        var failed = new AtomicBoolean();
        try {
            service.coordinator().receiptSink = output -> new FilterOutputStream(output) {
                @Override
                public void close() throws IOException {
                    super.close();
                    if (failed.compareAndSet(false, true)) {
                        throw new IOException("cannot flush private path " + root);
                    }
                }
            };
            var status = service.indexProjectForced(root);
            assertThat(failed).isTrue();
            assertThat(status.freshness()).isEqualTo("FRESH");
            assertThat(status.artifactGenerationId()).isEqualTo(GenerationPublication.inspect(root).generation());
            assertThat(status.diagnostics().toString()).doesNotContain("cannot flush private path");
            return status;
        } finally {
            service.release();
        }
    }
}
