// CrystalGUI: flex-wrap: balance, ported from Taffy (MIT), src/compute/flexbox.rs, mod balance
package dev.vfyjxf.taffy.tree;

import java.util.Arrays;

/**
 * Splits items, in order, into lines so that the sum of the squared line lengths is least, which evens the lines out.
 * It makes as few lines as greedy wrapping would, or the minimum asked for where that's more.
 *
 * <pre>{@code
 * // four items of 30 with room for 100: two lines of two, not three and one
 * int[] counts = FlexBalancer.lineCounts(new float[] {30, 30, 30, 30}, 100f, 0f, 1);
 * }</pre>
 *
 * A line may be longer than the limit only when it holds one item. Runs in O(lines * items * log items).
 */
final class FlexBalancer {

    private static final double NONE = Double.POSITIVE_INFINITY;

    private final double[] sums;
    private final boolean[] zero;
    private final double gap, limit;

    private FlexBalancer(float[] sizes, float limit, float gap) {
        this.gap = clamp(gap);
        this.limit = limit;
        sums = new double[sizes.length];
        zero = new boolean[sizes.length];
        double sum = 0;
        for (int i = 0; i < sizes.length; i++) {
            double size = clamp(sizes[i]);
            sum += size + this.gap;
            sums[i] = sum;
            zero[i] = size == 0;
        }
    }

    private static double clamp(float value) {
        return value > 0f ? Math.min(value, Float.MAX_VALUE) : 0d;
    }

    /**
     * How many items each line takes.
     *
     * @param sizes    each item's outer main size; at least one
     * @param limit    a line's greatest length, or {@link Float#POSITIVE_INFINITY}
     * @param minLines the fewest lines to make, as far as there are items
     */
    static int[] lineCounts(float[] sizes, float limit, float gap, int minLines) {
        return new FlexBalancer(sizes, limit, gap).counts(minLines);
    }

    private int[] counts(int minLines) {
        int count = sums.length;
        int[] greedy = greedyFrom();
        int lines = Math.max(greedy[0], Math.min(Math.max(minLines, 1), count));
        int[] counts = new int[lines];
        if (lines == count) {
            Arrays.fill(counts, 1);
            return counts;
        }

        int[] fitEnds = fitEnds();
        // a line never ends right before a zero-sized item: it stays with what it follows
        int[] ends = new int[count - 1];
        int endCount = 0;
        for (int end = 0; end < count - 1; end++) {
            if (!zero[end + 1]) ends[endCount++] = end;
        }

        double[] previous = new double[count];
        double[] current = new double[count];
        for (int start = 0; start < count; start++) previous[start] = cost(start, count - 1);
        Arrays.fill(current, NONE);
        int[] best = new int[(lines - 1) * count];
        for (int line = 2; line <= lines; line++) {
            int maxEnd = count - line;
            int first = 0;
            while (first < maxEnd && greedy[first] > line) current[first++] = NONE;
            int high = upTo(ends, 0, endCount, maxEnd + 1);
            fill(new Row(previous, current, best, (line - 2) * count, fitEnds, ends, maxEnd), first, maxEnd, 0, high);
            double[] swap = previous;
            previous = current;
            current = swap;
        }

        int start = 0, at = 0;
        for (int line = lines; line >= 2; line--) {
            int end = best[(line - 2) * count + start];
            counts[at++] = end - start + 1;
            start = end + 1;
        }
        counts[at] = count - start;
        return counts;
    }

    private record Row(double[] previous, double[] current, int[] best, int bestAt, int[] fitEnds, int[] ends, int maxEnd) {}

    /** The best first line for every start in the range, its end rising with the start: divide and conquer. */
    private void fill(Row row, int startLow, int startHigh, int low, int high) {
        if (startLow > startHigh) return;
        int start = startLow + (startHigh - startLow) / 2;

        int firstColumn = upTo(row.ends, low, high, start);
        double minCost = NONE;
        int minColumn = -1;
        for (int column = firstColumn; column < high; column++) {
            int end = row.ends[column];
            double line = cost(start, end);
            if (line == NONE) break;
            double total = line + row.previous[end + 1];
            if (total <= minCost) {
                minCost = total;
                minColumn = column;
            }
        }

        int minEnd = minColumn < 0 ? -1 : row.ends[minColumn];
        int zeroEnd = Math.min(row.fitEnds[start], row.maxEnd);
        if (zero[zeroEnd + 1]) {
            double total = cost(start, zeroEnd) + row.previous[zeroEnd + 1];
            if (total < minCost || total == minCost && minEnd < zeroEnd) {
                minCost = total;
                minEnd = zeroEnd;
            }
        }
        row.current[start] = minCost;
        row.best[row.bestAt + start] = minEnd < 0 ? start : minEnd;

        if (start > startLow) fill(row, startLow, start - 1, low, minColumn < 0 ? high : minColumn + 1);
        if (start < startHigh) fill(row, start + 1, startHigh, minColumn < 0 ? firstColumn : minColumn, high);
    }

    /** The first place in {@code from..to}, whose values rise, holding {@code value} or more. */
    private static int upTo(int[] values, int from, int to, int value) {
        int at = Arrays.binarySearch(values, from, to, value);
        return at < 0 ? -at - 1 : at;
    }

    private double length(int start, int end) {
        return sums[end] - (start == 0 ? 0 : sums[start - 1]) - gap;
    }

    private double cost(int start, int end) {
        double length = length(start, end);
        if (end > start && length > limit) return NONE;
        return length * length;
    }

    /** For each start, the lines greedy wrapping makes from there on. */
    private int[] greedyFrom() {
        int count = sums.length;
        int[] lines = new int[count + 1];
        int end = count;
        for (int start = count - 1; start >= 0; start--) {
            while (end > start + 1 && length(start, end - 1) > limit) end--;
            lines[start] = 1 + lines[end];
        }
        return lines;
    }

    /** For each start, the last item a line from there can reach. */
    private int[] fitEnds() {
        int count = sums.length;
        int[] ends = new int[count];
        int end = 0;
        for (int start = 0; start < count; start++) {
            end = Math.max(end, start);
            while (end + 1 < count && length(start, end + 1) <= limit) end++;
            ends[start] = end;
        }
        return ends;
    }
}
