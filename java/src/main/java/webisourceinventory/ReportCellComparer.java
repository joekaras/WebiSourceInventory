package webisourceinventory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Compares two exports of the same report tab cell by cell, in display order: what a reader sees,
 * including variables, totals and breaks. Unlike the provider rows, the order matters here, because
 * the report sorts its own rows.
 */
public final class ReportCellComparer {
    public static final int DIFF_LIMIT = 200;

    private ReportCellComparer() {
    }

    /** One difference between two exported reports. Kind is Cell, Row, Order, BaselineOnly or CloneOnly. Row and Column count from 1; Column is 0 for a whole row. */
    public record CellDiff(String kind, int row, int column, String baselineValue, String cloneValue) {
    }

    /**
     * Result of comparing the displayed values of one report tab. Result is Identical, PaddingOnly, OrderOnly
     * or Different. Truncated is true when there were more differences than {@link #DIFF_LIMIT}.
     */
    public record CellComparison(
            String result, int baselineRows, int cloneRows, int differentRows, int onlyInBaseline, int onlyInClone,
            List<CellDiff> diffs, boolean truncated) {
    }

    /** Splits an export into rows of cells. Format is "csv" (comma-separated, double-quoted) or "text" (tab-separated lines). */
    public static List<List<String>> parseRows(String export, String format) {
        List<List<String>> rows;
        if (format.equals("csv")) {
            rows = Cli.parseDelimited(export, ',');
        } else {
            var text = export.startsWith("\uFEFF") ? export.substring(1) : export;
            rows = new ArrayList<>();
            for (var line : text.split("\n", -1)) {
                rows.add(new ArrayList<>(Arrays.asList(Text.trimEnd(line, '\r').split("\t", -1))));
            }
        }

        rows = new ArrayList<>(rows);
        while (!rows.isEmpty() && rows.get(rows.size() - 1).stream().allMatch(String::isEmpty)) {
            rows.remove(rows.size() - 1);
        }

        return rows;
    }

    public static CellComparison compare(List<List<String>> baseline, List<List<String>> clone) {
        if (sameRows(baseline, clone, false)) {
            return new CellComparison("Identical", baseline.size(), clone.size(), 0, 0, 0, List.of(), false);
        }

        if (sameRows(baseline, clone, true)) {
            return new CellComparison("PaddingOnly", baseline.size(), clone.size(), 0, 0, 0, List.of(), false);
        }

        // Which rows have no partner on the other side, whatever their position.
        var unmatched = new HashMap<String, Integer>();
        for (var row : baseline) {
            unmatched.merge(key(row), 1, Integer::sum);
        }

        var cloneOnly = new ArrayList<Integer>();
        for (var i = 0; i < clone.size(); i++) {
            var k = key(clone.get(i));
            var n = unmatched.getOrDefault(k, 0);
            if (n > 0) {
                unmatched.put(k, n - 1);
            } else {
                cloneOnly.add(i);
            }
        }

        var baselineOnly = new ArrayList<Integer>();
        for (var i = 0; i < baseline.size(); i++) {
            var k = key(baseline.get(i));
            var n = unmatched.getOrDefault(k, 0);
            if (n > 0) {
                baselineOnly.add(i);
                unmatched.put(k, n - 1);
            }
        }

        var diffs = new ArrayList<CellDiff>();
        if (baselineOnly.isEmpty() && cloneOnly.isEmpty()) {
            var first = 0;
            while (key(baseline.get(first)).equals(key(clone.get(first)))) {
                first++;
            }

            diffs.add(new CellDiff("Order", first + 1, 0, show(baseline.get(first)), show(clone.get(first))));
            return new CellComparison("OrderOnly", baseline.size(), clone.size(), 0, 0, 0, diffs, false);
        }

        var differentRows = 0;
        var total = new int[1];
        java.util.function.Consumer<CellDiff> add = diff -> {
            total[0]++;
            if (diffs.size() < DIFF_LIMIT) {
                diffs.add(diff);
            }
        };

        if (baseline.size() == clone.size()) {
            // Same number of rows: report the cells that changed, row by row.
            for (var i = 0; i < baseline.size(); i++) {
                var b = baseline.get(i);
                var c = clone.get(i);
                if (key(b).equals(key(c))) {
                    continue;
                }

                differentRows++;
                if (b.size() != c.size()) {
                    add.accept(new CellDiff("Row", i + 1, 0, show(b), show(c)));
                    continue;
                }

                for (var j = 0; j < b.size(); j++) {
                    if (!Text.trimEnd(b.get(j), ' ').equals(Text.trimEnd(c.get(j), ' '))) {
                        add.accept(new CellDiff("Cell", i + 1, j + 1, b.get(j), c.get(j)));
                    }
                }
            }
        } else {
            // Rows were added or dropped, so positions no longer line up: list the rows without a partner.
            differentRows = baselineOnly.size() + cloneOnly.size();
            baselineOnly.forEach(i -> add.accept(new CellDiff("BaselineOnly", i + 1, 0, show(baseline.get(i)), "")));
            cloneOnly.forEach(i -> add.accept(new CellDiff("CloneOnly", i + 1, 0, "", show(clone.get(i)))));
        }

        return new CellComparison("Different", baseline.size(), clone.size(), differentRows, baselineOnly.size(), cloneOnly.size(), diffs, total[0] > diffs.size());
    }

    private static boolean sameRows(List<List<String>> a, List<List<String>> b, boolean trim) {
        if (a.size() != b.size()) {
            return false;
        }

        for (var i = 0; i < a.size(); i++) {
            var x = a.get(i);
            var y = b.get(i);
            if (x.size() != y.size()) {
                return false;
            }

            for (var j = 0; j < x.size(); j++) {
                var same = trim ? Text.trimEnd(x.get(j), ' ').equals(Text.trimEnd(y.get(j), ' ')) : x.get(j).equals(y.get(j));
                if (!same) {
                    return false;
                }
            }
        }

        return true;
    }

    /** A row with trailing spaces ignored, so the CHAR to VARCHAR difference alone never counts as a changed row. */
    private static String key(List<String> row) {
        return row.stream().map(cell -> Text.trimEnd(cell, ' ')).collect(Collectors.joining("\u001f"));
    }

    private static String show(List<String> row) {
        return Text.clip(String.join(" | ", row), 300);
    }
}
