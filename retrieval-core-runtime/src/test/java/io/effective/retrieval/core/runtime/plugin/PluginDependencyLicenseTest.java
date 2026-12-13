package io.effective.retrieval.core.runtime.plugin;

import io.effective.retrieval.core.api.model.DependencyLicenseStatus;
import io.effective.retrieval.core.api.model.DependencyLicenseRecord;
import io.effective.retrieval.core.api.model.DependencyLicenseReport;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PluginDependencyLicenseTest {
    @Test
    void pluginDependenciesUseEnterpriseFriendlyLicensePolicy() {
        DependencyLicenseReport report = new DependencyLicenseReport(List.of(
                new DependencyLicenseRecord("plugin:ok", "runtime", "MIT", "MIT",
                        DependencyLicenseStatus.ALLOWED, List.of()),
                new DependencyLicenseRecord("plugin:bad", "runtime", "EPL", "EPL",
                        DependencyLicenseStatus.REJECTED, List.of())), false);

        assertThat(report.dependencies())
                .extracting(record -> record.coordinates() + ":" + record.status())
                .containsExactly("plugin:ok:" + DependencyLicenseStatus.ALLOWED,
                        "plugin:bad:" + DependencyLicenseStatus.REJECTED);
    }
}
