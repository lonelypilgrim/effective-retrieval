package io.effective.retrieval.coverage;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds small synthetic JaCoCo aggregate documents.
 *
 * <p>Hand-written rather than captured from a real run on purpose: a fixture cut from the reactor
 * would drift with the reactor and would encode 1,430 classes to test one rule. These are the
 * smallest documents that exhibit each behaviour, and the shape they exhibit — packages nested
 * under a {@code <group>} per module — is the shape {@code report-aggregate} actually emits.
 */
final class CoverageXmlFixtures {

    private CoverageXmlFixtures() {}

    /** One class element, with whatever counters are given. */
    record Cls(String vmName, int lineMissed, int lineCovered, Integer branchMissed, Integer branchCovered) {

        static Cls line(String vmName, int missed, int covered) {
            return new Cls(vmName, missed, covered, null, null);
        }

        static Cls of(String vmName, int lineMissed, int lineCovered, int branchMissed, int branchCovered) {
            return new Cls(vmName, lineMissed, lineCovered, branchMissed, branchCovered);
        }
    }

    /** One module's contribution: a group name (the artifactId) and its classes. */
    record Group(String artifactId, List<Cls> classes) {}

    /** An aggregate document with the given groups. */
    static String aggregate(Group... groups) {
        StringBuilder xml = new StringBuilder()
                .append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
                .append("<report name=\"Test Aggregate\">\n");
        for (Group group : groups) {
            xml.append("  <group name=\"").append(group.artifactId()).append("\">\n")
                    .append("    <package name=\"io/effective/test\">\n");
            for (Cls cls : group.classes()) {
                xml.append("      <class name=\"").append(cls.vmName())
                        .append("\" sourcefilename=\"X.java\">\n")
                        .append("        <counter type=\"LINE\" missed=\"").append(cls.lineMissed())
                        .append("\" covered=\"").append(cls.lineCovered()).append("\"/>\n");
                if (cls.branchMissed() != null) {
                    xml.append("        <counter type=\"BRANCH\" missed=\"").append(cls.branchMissed())
                            .append("\" covered=\"").append(cls.branchCovered()).append("\"/>\n");
                }
                xml.append("      </class>\n");
            }
            xml.append("    </package>\n  </group>\n");
        }
        return xml.append("</report>\n").toString();
    }

    /** An aggregate whose packages sit at the top level with no groups — a degraded report. */
    static String aggregateWithoutGroups(List<Cls> classes) {
        StringBuilder xml = new StringBuilder()
                .append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<report name=\"Test Aggregate\">\n  <package name=\"io/effective/test\">\n");
        for (Cls cls : classes) {
            xml.append("    <class name=\"").append(cls.vmName()).append("\">\n")
                    .append("      <counter type=\"LINE\" missed=\"").append(cls.lineMissed())
                    .append("\" covered=\"").append(cls.lineCovered()).append("\"/>\n")
                    .append("    </class>\n");
        }
        return xml.append("  </package>\n</report>\n").toString();
    }

    /** The exclusion-list lines for a well-formed file with the given entries. */
    static List<String> exclusions(String... entries) {
        List<String> lines = new ArrayList<>();
        lines.add(ClassCoverageExclusions.HEADER);
        lines.addAll(List.of(entries));
        return lines;
    }
}
