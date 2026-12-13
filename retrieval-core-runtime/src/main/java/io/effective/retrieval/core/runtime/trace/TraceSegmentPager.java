package io.effective.retrieval.core.runtime.trace;

import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.PageInfo;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 169 (research.md Q2) — pages a fixed, ordered list of materialized segments with ONE
 * segment-aware offset cursor. Each segment is independently id-sorted before paging, and segments are
 * ordered, so their concatenation is a total order: resuming at {@code (segment, offset)} continues with
 * zero duplicates and zero omissions across the segment boundary. A page draws up to {@code maxResults}
 * items starting at the cursor position, rolling into later segments when the current one is exhausted.
 */
final class TraceSegmentPager {

    private TraceSegmentPager() {
    }

    record Page(List<List<Integer>> includedIndexesPerSegment, ContinuationMetadata continuation,
                boolean truncated, PageInfo pageInfo) {
    }

    /**
     * @param segmentSizes per-segment item counts in segment order
     * @param startSegment cursor start segment
     * @param startOffset  cursor start offset within {@code startSegment}
     * @param maxResults   page size cap (&gt; 0)
     * @param generationId index generation, encoded into the continuation cursor
     * @param byteEstimate deterministic structural byte estimate for the returned page
     */
    static Page page(List<Integer> segmentSizes, int startSegment, int startOffset, int maxResults,
                     String generationId, int byteEstimate) {
        int total = segmentSizes.stream().mapToInt(Integer::intValue).sum();
        List<List<Integer>> included = new ArrayList<>();
        for (int i = 0; i < segmentSizes.size(); i++) {
            included.add(new ArrayList<>());
        }

        int remaining = maxResults;
        int segment = Math.max(0, startSegment);
        int offset = Math.max(0, startOffset);
        int returned = 0;
        int nextSegment = segment;
        int nextOffset = offset;
        boolean exhausted = true;

        // Count how many items precede the cursor position (already-emitted on prior pages).
        int precedingEmitted = precedingItems(segmentSizes, segment, offset);

        for (int s = segment; s < segmentSizes.size(); s++) {
            int size = segmentSizes.get(s);
            int from = (s == segment) ? Math.min(offset, size) : 0;
            int i = from;
            while (i < size && remaining > 0) {
                included.get(s).add(i);
                i++;
                remaining--;
                returned++;
            }
            if (i < size) {
                // This segment still has items beyond the page: stop here.
                nextSegment = s;
                nextOffset = i;
                exhausted = false;
                break;
            }
            // Segment fully consumed; roll to the next segment at offset 0.
            nextSegment = s + 1;
            nextOffset = 0;
            if (remaining == 0 && i == size) {
                // Page filled exactly at a segment boundary; more may remain in later segments.
                if (hasMore(segmentSizes, nextSegment, 0)) {
                    exhausted = false;
                }
                break;
            }
        }

        boolean hasMore = !exhausted && hasMore(segmentSizes, nextSegment, nextOffset);
        boolean truncated = hasMore;
        ContinuationMetadata continuation = null;
        String cursorToken = null;
        if (hasMore) {
            cursorToken = TraceSegmentCursorCodec.encode(
                    new TraceSegmentCursor(nextSegment, nextOffset, generationId));
            continuation = new ContinuationMetadata(cursorToken, precedingEmitted + returned, null,
                    List.of(), true, List.of());
        }
        // 083 omittedCount = total - nextOffset (cursor-retrievable remainder).
        int globalNextOffset = precedingEmitted + returned;
        int omitted = Math.max(0, total - globalNextOffset);
        PageInfo pageInfo = new PageInfo(total, returned, hasMore, omitted, cursorToken, byteEstimate,
                ResponseTokens.tokens(byteEstimate));
        return new Page(included, continuation, truncated, pageInfo);
    }

    /** Rows in the ordered sections before the cursor position (segment, offset); 524 uses it for the WARN offset. */
    static int precedingItems(List<Integer> segmentSizes, int segment, int offset) {
        int count = 0;
        for (int s = 0; s < segment && s < segmentSizes.size(); s++) {
            count += segmentSizes.get(s);
        }
        if (segment < segmentSizes.size()) {
            count += Math.min(offset, segmentSizes.get(segment));
        }
        return count;
    }

    private static boolean hasMore(List<Integer> segmentSizes, int segment, int offset) {
        if (segment >= segmentSizes.size()) {
            return false;
        }
        if (offset < segmentSizes.get(segment)) {
            return true;
        }
        for (int s = segment + 1; s < segmentSizes.size(); s++) {
            if (segmentSizes.get(s) > 0) {
                return true;
            }
        }
        return false;
    }

    /** ceil(byteEstimate / 4). */
    static final class ResponseTokens {
        private ResponseTokens() {
        }

        static int tokens(int byteEstimate) {
            return (byteEstimate + 3) / 4;
        }
    }
}
