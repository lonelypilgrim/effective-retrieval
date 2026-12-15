package io.effective.retrieval.plugin.properties;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LogicalPropertySafetyTest {
    private static final String CANARY = "syntheticOpaqueTail";
    @TempDir Path project;

    private ExtractionContext context;

    private Path write(String name, String content) throws IOException {
        Path path = project.resolve("src/main/resources").resolve(name + ".properties");
        Files.createDirectories(path.getParent());
        return Files.writeString(path, content, StandardCharsets.ISO_8859_1);
    }

    private List<Artifact> extract(String... patterns) {
        var settings = patterns.length == 0 ? Map.<String,Object>of()
                : Map.<String,Object>of("properties",Map.of("redactKeyPatterns",List.of(patterns)));
        var profile = new ProjectProfile("test",project,List.of(),List.of(),settings,List.of(),Map.of(),"test");
        context = new ExtractionContext(profile, q -> { throw new AssertionError("unexpected lookup"); });
        return new PropertiesRetrievalPlugin().artifactExtractors().getFirst().extract(project,context);
    }

    private void safe(List<Artifact> facts) {
        assertThat(facts.stream().noneMatch(f -> f.toString().contains(CANARY))).isTrue();
        assertThat(context.diagnostics().toString().contains(CANARY)).isFalse();
        var links = new LinkContext(context.projectProfile(),q -> { throw new AssertionError("unexpected lookup"); },facts,LinkExtractionScope.PROJECT_WIDE);
        var all = new PropertiesRetrievalPlugin().linkExtractors().stream()
                .flatMap(extractor -> extractor.extract(links).stream()).toList();
        assertThat(all.toString().contains(CANARY)).isFalse();
        assertThat(all).isEmpty();
    }

    private void protectedAt(Artifact a, String key, int line) {
        assertThat(a.name()).isEqualTo(key);
        assertThat(a.id()).isEqualTo("config.property:" + key);
        assertThat(a.searchableText()).isEqualTo(key + " [REDACTED]");
        assertThat(a.fields()).containsEntry("value","[REDACTED]")
                .containsEntry("role", PropertyRoleClassifier.ROLE_RUNTIME_CONFIG);
        assertThat(a.evidence()).singleElement().satisfies(e -> {
            assertThat(e.snippet()).isEqualTo(key);
            assertThat(e.lineStart()).isEqualTo(line);
            assertThat(e.lineEnd()).isEqualTo(line);
        });
    }

    @Test
    void aPhysicalTailNeverBecomesADeclarationOrASqlFact() throws Exception {
        write("key","password=\\\n   " + CANARY + "=SELECT * FROM " + CANARY + "\\\n"
                + "\t" + CANARY + "\nordinary=shown\n");
        var facts = extract();
        safe(facts);
        assertThat(facts).hasSize(2);
        protectedAt(facts.getFirst(),"password",1);
        assertThat(facts.getLast().searchableText()).isEqualTo("ordinary shown");
        assertThat(facts.getLast().evidence().getFirst().lineStart()).isEqualTo(4);
    }

    @Test
    void whitespaceAndEscapedKeysUseTheLogicalKeyForProtection() throws Exception {
        write("key","pass\\u0077ord : " + CANARY + "\napi.key\t" + CANARY + "\n"
                + "to\\\r\n  ken=" + CANARY + "\r\nkey\\:secret=" + CANARY + "\r\n");
        var facts = extract();
        safe(facts);
        assertThat(facts).hasSize(4);
        protectedAt(facts.get(0),"password",1);
        protectedAt(facts.get(1),"api.key",2);
        protectedAt(facts.get(2),"token",3);
        protectedAt(facts.get(3),"key:secret",5);
    }

    @Test
    void customProtectionCannotLeakThroughDerivedVersionRisk() throws Exception {
        write("java","java.version=1.8.0_" + CANARY + "\nmaven.compiler.source 11\n"
                + "build.key:ordinary\n");
        var facts = extract("^java\\.version$","^maven\\.compiler\\.source$");
        safe(facts);
        assertThat(facts).extracting(Artifact::kind).containsOnly("config.property");
        assertThat(facts).hasSize(3);
        protectedAt(facts.get(0),"java.version",1);
        protectedAt(facts.get(1),"maven.compiler.source",2);
        assertThat(facts.getLast().searchableText()).isEqualTo("build.key ordinary");
    }

    @Test
    void physicalCommentsEvenSlashesAndTrailingWhitespaceCannotConsumeTheNextKey() throws Exception {
        write("controls","  # ignored\\\n!ignored\\\npassword=x\\\\\nflag\n"
                + "plain : header\\\n   tail\nslash=x\\ \nneighbor=shown\n");
        var facts = extract();
        assertThat(facts).extracting(Artifact::name)
                .containsExactly("password","flag","plain","slash","neighbor");
        protectedAt(facts.getFirst(),"password",3);
        assertThat(facts.get(1).fields()).containsEntry("value","");
        assertThat(facts.get(2).fields()).containsEntry("value","headertail");
        assertThat(facts.get(2).evidence().getFirst().lineStart()).isEqualTo(5);
        assertThat(facts.getLast().evidence().getFirst().lineStart()).isEqualTo(8);
    }

    @Test
    void malformedEscapesDiscardTheWholeRecordWithoutEchoingIt() throws Exception {
        write("bad","pass\\u00xxword=\\\n " + CANARY + "\nvisible=yes\n");
        var facts = extract();
        safe(facts);
        assertThat(facts).singleElement().satisfies(a -> {
            assertThat(a.searchableText()).isEqualTo("visible yes");
            assertThat(a.evidence().getFirst().lineStart()).isEqualTo(3);
        });
        assertThat(context.diagnostics()).singleElement()
                .satisfies(d -> assertThat(d.code()).isEqualTo("properties.malformed"));
    }

    @Test
    void ordinaryHighBytesSurviveTheSameByteMappingAsPropertiesLoad() throws Exception {
        String key = "title." + (char) 0xe4 + (char) 0xb8 + (char) 0x96;
        Path path = write("bytes", key + "=notice\n" + key + ".password=" + CANARY + "\n");
        var jdk = new java.util.Properties();
        try (var in = Files.newInputStream(path)) {
            jdk.load(in);
        }
        var facts = extract();
        safe(facts);
        assertThat(facts).extracting(Artifact::name)
                .containsExactlyInAnyOrderElementsOf(jdk.stringPropertyNames());
        assertThat(facts.getFirst().id()).isEqualTo("config.property:" + key);
        assertThat(facts.getFirst().fields()).containsEntry("value", "notice");
        protectedAt(facts.getLast(), key + ".password", 2);
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void aCommentAfterAnEmptyContinuationCannotSwallowTheNextDeclaration() throws Exception {
        write("blank"," \\\n  # harmless \\\npassword=" + CANARY
                + "\n\\\n\\\n! note \\\napi.key=" + CANARY
                + "\nordinary=first\\\n#second\n");
        var facts = extract();
        safe(facts);
        assertThat(facts).hasSize(3);
        protectedAt(facts.get(0),"password",3);
        protectedAt(facts.get(1),"api.key",7);
        assertThat(facts.getLast().searchableText()).isEqualTo("ordinary first#second");
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void previousProtectedSpellingStillProtectsAWhitespaceSeparatedValue() throws Exception {
        write("multi","db password=" + CANARY + "\nremote\tapi.key:" + CANARY
                + "\nordinary label=shown\n");
        var facts = extract();
        safe(facts);
        assertThat(facts).hasSize(3);
        protectedAt(facts.get(0),"db",1);
        protectedAt(facts.get(1),"remote",2);
        assertThat(facts.getLast().searchableText()).isEqualTo("ordinary label=shown");
    }

    @Test
    void customLegacyNameAndEscapedSeparatorCannotExposePriorProtectedText() throws Exception {
        write("prior","legacy name : " + CANARY + "\nticket\\=" + CANARY
                + "=extra\npassword=visible\n");
        var facts = extract("^legacy name$", "^ticket\\\\$");
        safe(facts);
        assertThat(facts).hasSize(2);
        protectedAt(facts.getFirst(),"legacy",1);
        assertThat(facts.getLast().searchableText()).isEqualTo("password visible");
        assertThat(context.diagnostics()).singleElement()
                .satisfies(d -> assertThat(d.code()).isEqualTo("properties.malformed"));
    }

    @Test
    void onlyPropertiesWhitespaceCanIntroduceACommentBeforeAContinuation() throws Exception {
        StringBuilder input = new StringBuilder();
        var expected = new java.util.HashSet<String>();
        for (int c = 0; c <= 0x1f; c++) {
            if (c == '\t' || c == '\f' || c == '\n' || c == '\r') continue;
            for (String prefix : List.of("#password", "!password")) {
                String key = (char) c + prefix;
                input.append(" \t").append(key).append("=\\\n ").append(CANARY).append("\n");
                expected.add(key);
            }
        }
        var path = write("controls", input + "\t\f #comment\\\nordinary=ok\n");
        var jdk = new java.util.Properties();
        try (var in = Files.newInputStream(path)) {
            jdk.load(in);
        }
        assertThat(jdk.stringPropertyNames()).containsAll(expected).hasSize(expected.size()+1);
        for (var key : expected) assertThat(CANARY.equals(jdk.getProperty(key))).isTrue();
        var facts = extract();
        safe(facts);
        assertThat(facts).singleElement().satisfies(a -> {
            assertThat(a.searchableText()).isEqualTo("ordinary ok");
            assertThat(a.evidence().getFirst().lineStart()).isEqualTo(expected.size()*2+2);
        });
        assertThat(context.diagnostics()).isNotEmpty();
    }

    @Test
    void riskSuppressionIsLocalToOneFileSoEitherFileCanBeReused() throws Exception {
        var first = write("a","java.version=8\njava.version=7\n");
        write("b","java.version=11\n");
        var risks = extract().stream().filter(a -> a.kind().equals(MigrationRiskFields.KIND)).toList();
        assertThat(risks).extracting(Artifact::sourceLocation)
                .containsExactly("src/main/resources/a.properties","src/main/resources/b.properties");
        assertThat(risks.getFirst().id()).isEqualTo(risks.getLast().id());
        assertThat(risks.getFirst().fields().get(MigrationRiskFields.DETAIL).toString()).contains("majorVersion=8");
        assertThat(risks.getLast().fields().get(MigrationRiskFields.DETAIL).toString()).contains("majorVersion=11");
        Files.writeString(first,"other.key=stable\n");
        assertThat(extract().stream().filter(a -> a.kind().equals(MigrationRiskFields.KIND)).toList())
                .containsExactly(risks.getLast());
    }
}
