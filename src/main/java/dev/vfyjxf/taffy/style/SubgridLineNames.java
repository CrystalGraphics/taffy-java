package dev.vfyjxf.taffy.style;

import java.util.ArrayList;
import java.util.List;

/**
 * CrystalGUI: the line names after {@code subgrid}, as in {@code grid-template-columns: subgrid [name] [price] [end]}.
 *
 * <pre>{@code
 * // subgrid
 * style.gridTemplateColumnsSubgrid = SubgridLineNames.NONE;
 *
 * // subgrid [start] repeat(auto-fill, [offer]) [end]
 * style.gridTemplateColumnsSubgrid = new SubgridLineNames(List.of(
 *     SubgridLineNames.once(List.of("start")),
 *     new SubgridLineNames.Part(SubgridLineNames.AUTO_FILL, List.of(List.of("offer"))),
 *     SubgridLineNames.once(List.of("end"))));
 * }</pre>
 *
 * <p>Names past the subgrid's last line are ignored. {@code auto-fill} is accepted once.</p>
 */
public record SubgridLineNames(List<Part> parts) {

    /** {@link Part#count()} of {@code repeat(auto-fill, ...)}: as many as the subgrid's lines leave room for. */
    public static final int AUTO_FILL = 0;

    /** {@code subgrid} on its own. */
    public static final SubgridLineNames NONE = new SubgridLineNames(List.of());

    /** Some lines' names, repeated {@code count} times. A line with no name has an empty set. */
    public record Part(int count, List<List<String>> lines) {
        public Part {
            lines = List.copyOf(lines);
        }
    }

    public SubgridLineNames {
        parts = List.copyOf(parts);
    }

    /** One line's names. */
    public static Part once(List<String> names) {
        return new Part(1, List.of(names));
    }

    /** How many lines the names give without what {@code auto-fill} adds. */
    private int fixedLines() {
        int lines = 0;
        for (Part part : parts) lines += part.count * part.lines.size();
        return lines;
    }

    /** The tracks a subgrid spans when its placement doesn't say: the ones between its named lines, and at least one. */
    public int automaticSpan() {
        return Math.max(1, fixedLines() - 1);
    }

    /** The names of each line of a subgrid of {@code span} tracks; shorter than its lines when the rest have none. */
    public List<List<String>> lines(int span) {
        if (parts.isEmpty()) return List.of();
        int room = span + 1 - fixedLines();
        List<List<String>> out = new ArrayList<>(span + 1);
        for (Part part : parts) {
            int times = part.count == AUTO_FILL ? Math.max(0, room / part.lines.size()) : part.count;
            for (int i = 0; i < times; i++) {
                for (List<String> names : part.lines) {
                    if (out.size() > span) return out;
                    out.add(names);
                }
            }
        }
        return out;
    }
}
