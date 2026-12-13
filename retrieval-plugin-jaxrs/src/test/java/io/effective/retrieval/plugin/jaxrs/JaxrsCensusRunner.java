package io.effective.retrieval.plugin.jaxrs;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 350 — renders {@link JaxrsCensus} over the local corpora into
 * {@code specs/350-jaxrs-route-extraction/measurements/premise-census.md}.
 *
 * <p>Run from the repository root:
 * <pre>
 * ./mvnw -q -pl retrieval-plugin-jaxrs -o test-compile
 * java -cp "$(cat retrieval-plugin-jaxrs/target/cp.txt):retrieval-plugin-jaxrs/target/classes:retrieval-plugin-jaxrs/target/test-classes" \
 *      io.effective.retrieval.plugin.jaxrs.JaxrsCensusRunner ~/projects/samples &gt; census.out
 * </pre>
 *
 * <p><b>Write the output to an ABSOLUTE path.</b> Feature 348 lost a census because surefire's
 * working directory is the MODULE, not the repository root, so a relative {@code census.out}
 * reported success while writing nowhere anyone looked.
 */
public final class JaxrsCensusRunner {

    /** The five JAX-RS corpora named in the spec, plus three deliberate non-JAX-RS controls. */
    private static final List<String> JAXRS_CORPORA =
            List.of("killbill", "fineract", "syncope", "cxf", "nifi");
    private static final List<String> CONTROLS =
            List.of("openmrs-core", "shopizer", "BroadleafCommerce");

    /**
     * Corpora swept to size the feature's reach beyond the five the ROADMAP row names, and to find
     * genuine zero-JAX-RS controls. This list is how `druid` (55 roots) and `karaf` (3 roots) were
     * caught being proposed as "controls" — both carry real JAX-RS, so asserting inventory
     * invariance against them would have been asserting it against a corpus the feature changes.
     */
    private static final List<String> SWEEP = List.of(
            "druid", "karaf", "keycloak", "graylog2-server", "james-project", "pulsar",
            "activemq-artemis", "shardingsphere", "sonarqube", "jenkins", "debezium",
            "strimzi-kafka-operator", "skywalking", "pinpoint", "camel", "alfresco-community-repo",
            "sakai", "roller", "opencms-core", "gerrit", "dhis2-core", "ofbiz-framework");

    private JaxrsCensusRunner() {
    }

    public static void main(String[] args) {
        Path samples = Path.of(args.length > 0 ? args[0] : System.getProperty("user.home") + "/projects/samples");
        List<JaxrsCensus.CorpusCensus> jaxrs = measure(samples, JAXRS_CORPORA);
        List<JaxrsCensus.CorpusCensus> controls = measure(samples, CONTROLS);
        System.out.println(render(jaxrs, controls));
        if (args.length > 1 && "--sweep".equals(args[1])) {
            System.out.println("\n## Reach sweep — corpora beyond the five the row names\n");
            System.out.println("| Corpus | class roots | interface roots | predicted endpoints |");
            System.out.println("|---|--:|--:|--:|");
            for (var c : measure(samples, SWEEP)) {
                System.out.printf("| `%s` | %d | %d | %d |%n", c.corpus(), c.classRoots(),
                        c.interfaceRoots(), c.predictedDistinctIds());
            }
        }
    }

    private static List<JaxrsCensus.CorpusCensus> measure(Path samples, List<String> corpora) {
        List<JaxrsCensus.CorpusCensus> results = new ArrayList<>();
        for (String corpus : corpora) {
            Path root = samples.resolve(corpus);
            if (!Files.isDirectory(root)) {
                System.err.println("MISSING corpus: " + root);
                continue;
            }
            results.add(JaxrsCensus.measure(corpus, root));
        }
        return results;
    }

    static String render(List<JaxrsCensus.CorpusCensus> jaxrs, List<JaxrsCensus.CorpusCensus> controls) {
        StringBuilder out = new StringBuilder();
        out.append("## Roots and predicted endpoints\n\n");
        out.append("| Corpus | files walked | files parsed | class roots | interface roots "
                + "| designator methods | **predicted DISTINCT ids** |\n");
        out.append("|---|--:|--:|--:|--:|--:|--:|\n");
        for (var c : jaxrs) {
            out.append(String.format("| `%s` | %d | %d | %d | %d | %d | **%d** |%n", c.corpus(),
                    c.filesWalked(), c.filesParsed(), c.classRoots(), c.interfaceRoots(),
                    c.designatorMethods(), c.predictedDistinctIds()));
        }
        out.append("\nThe last column is what SC-002 compares against, because a minted artifact id "
                + "is `jaxrs.endpoint:<FQN>#<signature>` and two files declaring the same FQN produce "
                + "one artifact. Where it differs from `designator methods` the corpus duplicates a "
                + "type across directories — on CXF, 11 root FQNs repeat across 30 directories and "
                + "collapse 35 ids (13 repeat in all, across 32 directories; two produce no "
                + "duplicated id).\n");
        out.append("\n## Template derivability — what ROADMAP #189 is worth, per corpus\n\n");
        out.append("| Corpus | type paths derivable | type paths NOT | method paths derivable "
                + "| method paths NOT |\n|---|--:|--:|--:|--:|\n");
        for (var c : jaxrs) {
            out.append(String.format("| `%s` | %d | %d | %d | %d |%n", c.corpus(),
                    c.derivableTypePaths(), c.nonDerivableTypePaths(),
                    c.derivableMethodPaths(), c.nonDerivableMethodPaths()));
        }
        out.append("\n## Populations v1 deliberately does not mint\n\n");
        out.append("| Corpus | sub-resource locators | multi-designator methods | inheritance conflicts "
                + "| custom designator decls | custom designator usages | cross-file inheritance "
                + "candidates (upper bound) |\n|---|--:|--:|--:|--:|--:|--:|\n");
        for (var c : jaxrs) {
            out.append(String.format("| `%s` | %d | %d | %d | %d | %d | %d |%n", c.corpus(),
                    c.locators(), c.multiDesignatorMethods(), c.inheritanceConflicts(),
                    c.customDesignatorDeclarations(), c.customDesignatorUsages(),
                    c.crossFileInheritanceCandidates()));
        }
        out.append("\n## `@ApplicationPath`\n\n| Corpus | declarations | non-derivable |\n|---|--:|--:|\n");
        for (var c : jaxrs) {
            out.append(String.format("| `%s` | %d | %d |%n", c.corpus(),
                    c.applicationPathDeclarations(), c.nonDerivableApplicationPaths()));
        }
        out.append("\n## `@Path` value shapes\n\n| Corpus | shape | count |\n|---|---|--:|\n");
        for (var c : jaxrs) {
            c.pathValueShapes().forEach((shape, count) ->
                    out.append(String.format("| `%s` | %s | %d |%n", c.corpus(), shape, count)));
        }
        out.append("\n## Non-JAX-RS controls — every figure MUST be zero\n\n");
        out.append("| Corpus | files parsed | roots | predicted endpoints |\n|---|--:|--:|--:|\n");
        for (var c : controls) {
            out.append(String.format("| `%s` | %d | %d | %d |%n", c.corpus(), c.filesParsed(),
                    c.classRoots() + c.interfaceRoots(), c.predictedDistinctIds()));
        }
        return out.toString();
    }
}
