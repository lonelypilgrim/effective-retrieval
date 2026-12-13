package contract;

import fixtures.ContractStabilityFixtures;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.Comparator;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ContractDiagnosticCodeSetTest {
    @Test
    void publicDiagnosticCodeSetStaysStable() {
        var snapshot = ContractStabilityFixtures.representativeDiagnostics().stream()
                .sorted(Comparator.comparing(Diagnostic::code))
                .map(diagnostic -> ContractSnapshotSupport.orderedMap(
                        "code", diagnostic.code(),
                        "severity", diagnostic.severity().name(),
                        "producer", diagnostic.producer()))
                .toList();

        ContractSnapshotSupport.assertSnapshot("diagnostic code set", """
                [
                  {
                    code: "db.table.legacy_resolved",
                    producer: "contract-fixture",
                    severity: "INFO"
                  },
                  {
                    code: "flow.no_downstream_flow",
                    producer: "contract-fixture",
                    severity: "INFO"
                  },
                  {
                    code: "io.parse_failure",
                    producer: "contract-fixture",
                    severity: "ERROR"
                  },
                  {
                    code: "java.unresolved_project_reference",
                    producer: "contract-fixture",
                    severity: "WARN"
                  },
                  {
                    code: "jpa.schema_qualified_table_deferred",
                    producer: "contract-fixture",
                    severity: "INFO"
                  },
                  {
                    code: "mybatis.dynamic_sql_unresolved",
                    producer: "contract-fixture",
                    severity: "WARN"
                  },
                  {
                    code: "profile.source_root_missing",
                    producer: "contract-fixture",
                    severity: "WARN"
                  },
                  {
                    code: "search.too_many_results",
                    producer: "contract-fixture",
                    severity: "INFO"
                  },
                  {
                    code: "spring.injection_ambiguous",
                    producer: "contract-fixture",
                    severity: "WARN"
                  }
                ]
                """, snapshot);
    }
}
