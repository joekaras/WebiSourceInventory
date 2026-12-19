package webisourceinventory;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/** Builds a page that shows the baseline (Oracle) and the clone (Snowflake) next to each other. */
public final class SideBySidePage {
    private SideBySidePage() {
    }

    /** One chart on the page: its name, the two image files, and whether their bytes are identical. */
    public record Chart(String name, String baselineImage, String cloneImage, boolean same) {
    }

    /** One report tab on the side-by-side page: file names relative to the page, null when that file was not produced. */
    public record Report(String name, String baselineHtml, String cloneHtml, String baselinePdf, String clonePdf, List<Chart> charts) {
    }

    public static String build(String title, List<Report> reports) {
        var html = new StringBuilder();
        html.append("<!doctype html>\n<html><head><meta charset=\"utf-8\"><title>").append(text(title)).append("</title>\n<style>")
                .append("body{font-family:Segoe UI,Arial,sans-serif;margin:16px}h2{margin-top:32px;border-top:2px solid #999;padding-top:12px}")
                .append(".pair{display:flex;gap:8px;margin-bottom:12px}.pair>div{flex:1;min-width:0}")
                .append("iframe{width:100%;height:75vh;border:1px solid #999}img{max-width:100%;border:1px solid #999}")
                .append(".label{font-weight:600;margin:4px 0}.differs{color:#b00020}")
                .append("</style></head><body>\n<h1>").append(text(title)).append("</h1>\n");

        for (var report : reports) {
            html.append("<h2>").append(text(report.name())).append("</h2>\n");
            pair(html, "Report", frame(report.baselineHtml()), frame(report.cloneHtml()), null);
            if (report.baselinePdf() != null || report.clonePdf() != null) {
                pair(html, "PDF", frame(report.baselinePdf()), frame(report.clonePdf()), null);
            }

            for (var chart : report.charts()) {
                pair(html, "Chart " + chart.name(), image(chart.baselineImage()), image(chart.cloneImage()), chart.same());
            }
        }

        return html.append("</body></html>\n").toString();
    }

    private static void pair(StringBuilder html, String what, String baseline, String clone, Boolean same) {
        var verdict = same == null ? "" : same ? " (identical image)" : " <span class=\"differs\">(image differs)</span>";
        html.append("<div class=\"pair\"><div><div class=\"label\">").append(text(what)).append(": baseline (Oracle)").append(verdict).append("</div>").append(baseline)
                .append("</div><div><div class=\"label\">").append(text(what)).append(": clone (Snowflake)").append(verdict).append("</div>").append(clone).append("</div></div>\n");
    }

    private static String frame(String file) {
        return file == null ? "<p>not available</p>" : "<iframe src=\"" + link(file) + "\"></iframe>";
    }

    private static String image(String file) {
        return "<img src=\"" + link(file) + "\" alt=\"\">";
    }

    private static String text(String value) {
        return Text.htmlEncode(value);
    }

    /** A relative link with each path segment URL-encoded, then HTML-encoded for the attribute. */
    private static String link(String file) {
        return Text.htmlEncode(Arrays.stream(file.split("/", -1)).map(s -> s.equals("..") ? s : Text.escapeDataString(s)).collect(Collectors.joining("/")));
    }
}
