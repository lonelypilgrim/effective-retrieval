package io.effective.retrieval.core.api.contract;

public record TruncationInfo(int droppedResults, String reason) {
    public static TruncationInfo none() {
        return new TruncationInfo(0, null);
    }
}
