package webisourceinventory;

import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Collectors;

/** Builds verify_html/index.html: every compared pair, worst first, linking to its side_by_side.html. */
public final class IndexPage {
    private IndexPage() {
    }

    /** One line of the index page: a compared pair, its verdict and where its side-by-side page is (null when none). */
    public record Entry(int sourceId, int cloneId, String sourceName, String targetName, String verdict, String detail, String page) {
    }

    /** Most serious first: Error, Different, NotCompared, Review, Match. */
    public static int rank(String verdict) {
        return switch (verdict) {
            case "Error" -> 0;
            case "Different" -> 1;
            case "NotCompared" -> 2;
            case "Review" -> 3;
            case "Match" -> 4;
            default -> 5;
        };
    }

    public static String build(String title, List<Entry> entries) {
        var list = entries.stream()
                .sorted(Comparator.comparingInt((Entry e) -> rank(e.verdict())).thenComparing(Entry::sourceName).thenComparingInt(Entry::sourceId))
                .toList();

        var counts = new LinkedHashMap<String, Integer>();
        list.forEach(e -> counts.merge(e.verdict(), 1, Integer::sum));
        var summary = counts.entrySet().stream()
                .sorted(Comparator.comparingInt(kv -> rank(kv.getKey())))
                .map(kv -> kv.getValue() + " " + text(kv.getKey()))
                .collect(Collectors.joining(", "));

        var html = new StringBuilder();
        html.append("<!doctype html>\n<html><head><meta charset=\"utf-8\"><title>").append(text(title)).append("</title>\n<style>")
                .append("body{font-family:Segoe UI,Arial,sans-serif;margin:16px}table{border-collapse:collapse}td,th{border:1px solid #bbb;padding:4px 8px;text-align:left;vertical-align:top}")
                .append(".Error,.Different{color:#b00020;font-weight:600}.NotCompared,.Review{color:#8a5a00}.Match{color:#1b5e20}")
                .append("</style></head><body>\n<h1>").append(text(title)).append("</h1>\n<p>")
                .append(summary)
                .append("</p>\n<table><tr><th>Verdict</th><th>Oracle document</th><th>Snowflake document</th><th>Detail</th><th></th></tr>\n");
        for (var e : list) {
            html.append("<tr><td class=\"").append(text(e.verdict())).append("\">").append(text(e.verdict())).append("</td><td>")
                    .append(text(label(e.sourceName(), e.sourceId()))).append("</td><td>").append(text(label(e.targetName(), e.cloneId()))).append("</td><td>")
                    .append(text(e.detail())).append("</td><td>")
                    .append(e.page() == null ? "" : "<a href=\"" + link(e.page()) + "\">side by side</a>").append("</td></tr>\n");
        }

        return html.append("</table></body></html>\n").toString();
    }

    private static String label(String name, int id) {
        return name.isEmpty() ? String.valueOf(id) : name + " (" + id + ")";
    }

    private static String text(String value) {
        return Text.htmlEncode(value);
    }

    private static String link(String file) {
        return Text.htmlEncode(Arrays.stream(file.split("/", -1)).map(Text::escapeDataString).collect(Collectors.joining("/")));
    }
}
