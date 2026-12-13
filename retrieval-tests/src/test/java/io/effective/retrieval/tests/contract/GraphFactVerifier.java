package io.effective.retrieval.tests.contract;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

final class GraphFactVerifier {
    private final GraphSnapshot snapshot;

    private GraphFactVerifier(GraphSnapshot snapshot) {
        this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
    }

    static GraphFactVerifier of(GraphSnapshot snapshot) {
        return new GraphFactVerifier(snapshot);
    }

    static ArtifactExpectation artifact(String id) {
        return new ArtifactExpectation(id);
    }

    static LinkExpectation link(String sourceId, String targetId, String type) {
        return new LinkExpectation(sourceId, targetId, type);
    }

    void assertArtifact(String label, ArtifactExpectation expected) {
        Artifact artifact = snapshot.artifact(expected.id)
                .orElseThrow(() -> failure(label, "artifact " + expected.id + " must exist"));
        List<String> failures = new ArrayList<>();
        check(label, failures, "kind", expected.kind, artifact.kind());
        check(label, failures, "producer", expected.producer, artifact.producer());
        check(label, failures, "generationId", expected.generationId, artifact.generationId());
        checkEvidence(label, failures, expected.evidence, artifact.evidence());
        failIfAny(label, failures);
    }

    void assertNoArtifact(String label, String artifactId) {
        if (snapshot.artifact(artifactId).isPresent()) {
            throw failure(label, "artifact " + artifactId + " must be absent");
        }
    }

    void assertLink(String label, LinkExpectation expected) {
        List<Link> matches = links(expected.sourceId, expected.targetId, expected.type);
        if (matches.isEmpty()) {
            throw failure(label, "link " + expected.sourceId + " -" + expected.type + "-> "
                    + expected.targetId + " must exist");
        }
        if (matches.size() > 1) {
            throw failure(label, "duplicate link matches for " + expected.sourceId + " -" + expected.type
                    + "-> " + expected.targetId + ": " + matches.stream().map(Link::id).toList());
        }
        Link link = matches.getFirst();
        List<String> failures = new ArrayList<>();
        check(label, failures, "producer", expected.producer, link.producer());
        check(label, failures, "generationId", expected.generationId, link.generationId());
        check(label, failures, "confidence", expected.confidence, link.confidence());
        checkEvidence(label, failures, expected.evidence, link.evidence());
        failIfAny(label, failures);
    }

    void assertNoLink(String label, String sourceId, String targetId, String type) {
        List<Link> matches = links(sourceId, targetId, type);
        if (!matches.isEmpty()) {
            throw failure(label, "link " + sourceId + " -" + type + "-> " + targetId
                    + " must be absent; found " + matches.stream().map(Link::id).toList());
        }
    }

    private List<Link> links(String sourceId, String targetId, String type) {
        List<Link> matches = new ArrayList<>();
        for (Link link : snapshot.linksUnboundedScan()) {
            if (link.sourceId().equals(sourceId)
                    && link.targetId().equals(targetId)
                    && link.type().equals(type)) {
                matches.add(link);
            }
        }
        return matches;
    }

    private static void check(String label, List<String> failures, String field, Object expected, Object actual) {
        if (expected != null && !expected.equals(actual)) {
            failures.add(label + " " + field + " expected <" + expected + "> but was <" + actual + ">");
        }
    }

    private static void checkEvidence(String label, List<String> failures, EvidenceExpectation expected,
            List<Evidence> actual) {
        if (expected == null) {
            return;
        }
        List<Evidence> candidates = actual.stream()
                .filter(evidence -> expected.sourcePath.equals(evidence.sourcePath()))
                .toList();
        if (candidates.isEmpty()) {
            failures.add(label + " evidence sourcePath expected <" + expected.sourcePath
                    + "> but was <" + actual.stream().map(Evidence::sourcePath).toList() + ">");
            return;
        }
        boolean matched = candidates.stream().anyMatch(evidence -> matches(expected, evidence));
        if (!matched) {
            failures.add(label + " evidence expected <" + expected + "> but candidates were <"
                    + candidates.stream().map(GraphFactVerifier::describeEvidence).toList() + ">");
        }
    }

    private static boolean matches(EvidenceExpectation expected, Evidence actual) {
        return (expected.confidence == null || expected.confidence.equals(actual.confidence()))
                && (expected.lineStart == null || expected.lineStart.equals(actual.lineStart()))
                && (expected.lineEnd == null || expected.lineEnd.equals(actual.lineEnd()));
    }

    private static String describeEvidence(Evidence evidence) {
        return evidence.sourcePath() + ":" + evidence.lineStart() + "-" + evidence.lineEnd()
                + "@" + evidence.confidence();
    }

    private static void failIfAny(String label, List<String> failures) {
        if (!failures.isEmpty()) {
            throw failure(label, String.join("; ", failures));
        }
    }

    private static AssertionError failure(String label, String message) {
        return new AssertionError(label + ": " + message);
    }

    static final class ArtifactExpectation {
        private final String id;
        private String kind;
        private String producer;
        private String generationId;
        private EvidenceExpectation evidence;

        private ArtifactExpectation(String id) {
            this.id = Objects.requireNonNull(id, "id");
        }

        ArtifactExpectation kind(String value) {
            this.kind = value;
            return this;
        }

        ArtifactExpectation producer(String value) {
            this.producer = value;
            return this;
        }

        ArtifactExpectation generationId(String value) {
            this.generationId = value;
            return this;
        }

        ArtifactExpectation confidence(Confidence value) {
            evidence = evidence == null ? new EvidenceExpectation(null, null, null, value) : evidence.confidence(value);
            return this;
        }

        ArtifactExpectation evidence(String sourcePath, Integer lineStart, Integer lineEnd) {
            Confidence confidence = evidence == null ? null : evidence.confidence;
            evidence = new EvidenceExpectation(sourcePath, lineStart, lineEnd, confidence);
            return this;
        }

        ArtifactExpectation evidencePathOnly(String sourcePath) {
            Confidence confidence = evidence == null ? null : evidence.confidence;
            evidence = new EvidenceExpectation(sourcePath, null, null, confidence);
            return this;
        }
    }

    static final class LinkExpectation {
        private final String sourceId;
        private final String targetId;
        private final String type;
        private String producer;
        private String generationId;
        private Confidence confidence;
        private EvidenceExpectation evidence;

        private LinkExpectation(String sourceId, String targetId, String type) {
            this.sourceId = Objects.requireNonNull(sourceId, "sourceId");
            this.targetId = Objects.requireNonNull(targetId, "targetId");
            this.type = Objects.requireNonNull(type, "type");
        }

        LinkExpectation producer(String value) {
            this.producer = value;
            return this;
        }

        LinkExpectation generationId(String value) {
            this.generationId = value;
            return this;
        }

        LinkExpectation confidence(Confidence value) {
            this.confidence = value;
            evidence = evidence == null ? null : evidence.confidence(value);
            return this;
        }

        LinkExpectation evidence(String sourcePath, Integer lineStart, Integer lineEnd) {
            Confidence evidenceConfidence = evidence == null ? confidence : evidence.confidence;
            evidence = new EvidenceExpectation(sourcePath, lineStart, lineEnd, evidenceConfidence);
            return this;
        }
    }

    private record EvidenceExpectation(
            String sourcePath,
            Integer lineStart,
            Integer lineEnd,
            Confidence confidence
    ) {
        EvidenceExpectation confidence(Confidence value) {
            return new EvidenceExpectation(sourcePath, lineStart, lineEnd, value);
        }
    }
}
