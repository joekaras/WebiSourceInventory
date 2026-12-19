package webisourceinventory;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import webisourceinventory.Models.DataProviderRef;
import webisourceinventory.Models.RefreshResult;

/**
 * Stage 5: for each pair, copies the Oracle document and its Snowflake version into a scratch folder,
 * refreshes the two copies, then compares the data each provider returned, the values each report
 * displays, the colours it renders, its chart images and, with --pdf, its PDF.
 *
 * <p>Neither document of a pair is ever refreshed or saved. The guide is inconsistent on whether closing a
 * modified document discards or keeps the change (8.1.10), so every refresh is done on a copy.
 * Dry run unless --apply is given: a refresh runs the document's queries on both databases.
 */
public final class VerifyCommand {
    /** baseline_map.csv: one scratch copy per document. SourceId is the document that was copied (Oracle or Snowflake). */
    private static final List<String> BASELINE_HEADER = List.of("SourceId", "BaselineId", "FolderId", "CreatedUtc");

    private static final String USAGE = """
            Usage:
              java -jar webisourceinventory.jar verify --base-url http://server:6405/biprws --user NAME
                                         --target-folder-id ID
                                         [--pairs out/document_pairs.csv]
                                         [--auth secEnterprise] [--out DIR] [--apply] [--pdf]

              For every pair in --pairs: copies the Oracle document and its Snowflake version into
              --target-folder-id (a scratch folder), refreshes both copies with their previous prompt
              answers, and compares provider data, displayed cell values, report colours and chart images.
              The documents themselves are never refreshed or changed. Copies are reused on a re-run.
              --pairs   Written by the pair command. Default: document_pairs.csv in --out if it exists,
                        else stage 2's remap_results.csv (also accepted as --remap-results).
              --apply   Create the copies and run the refreshes. Without it only the plan is printed.
              --pdf     Also export every report tab as PDF from both and compare the page counts.
              Writes to --out: verify_summary.csv, verify_data.csv, verify_cells.csv, verify_cell_diffs.csv,
              verify_colours.csv, verify_charts.csv, verify_pdf.csv (each difference with a suggested fix),
              per pair the exports plus a side_by_side.html page under verify_html, and verify_html/index.html
              listing every pair, worst first.
            """;

    private VerifyCommand() {
    }

    private record ChartKey(String report, String elementId) {
    }

    private record ChartImage(String name, byte[] png) {
    }

    private record Export(String format, String text) {
    }

    private record Failure(String report, String what, String reason) {
    }

    /** Everything read from one refreshed document. Report-level maps are keyed by report name. */
    private static final class Refreshed {
        final RefreshResult refresh;

        /** Rows of each universe or free-hand SQL provider, by provider name. */
        final Map<String, List<String>> flows = new LinkedHashMap<>();

        final Map<String, DataProviderRef> providers = new LinkedHashMap<>();

        final Map<String, String> reportHtml = new LinkedHashMap<>();

        /** The report as displayed, with the format it was exported in: "csv" or "text". */
        final Map<String, Export> reportCells = new LinkedHashMap<>();

        final Map<String, byte[]> reportPdf = new LinkedHashMap<>();

        /** Chart images by (report name, element ID), with the chart's name. */
        final Map<ChartKey, ChartImage> charts = new LinkedHashMap<>();

        /** Exports the server refused. */
        final List<Failure> failed = new ArrayList<>();

        Refreshed(RefreshResult refresh) {
            this.refresh = refresh;
        }
    }

    /** A verdict and its explanation. */
    public record Verdict(String verdict, String detail) {
    }

    private record Counts(int different, int review) {
    }

    public static int run(String[] args) throws IOException {
        var a = Args.parse(args, false, "--apply", "--pdf");
        var apply = a.flag("apply");
        var pdf = a.flag("pdf");
        if (!a.all("base-url", "user", "target-folder-id") || !Args.isInt(a.get("target-folder-id"))) {
            System.err.print(USAGE);
            return 2;
        }

        var folderId = a.get("target-folder-id");
        var outDir = Path.of(a.get("out", "out"));
        var resultsPath = PairsFile.resolve(a.options, outDir);
        var baselinePath = outDir.resolve("baseline_map.csv");

        var pairs = PairsFile.read(resultsPath);
        var baselines = new HashMap<Integer, Integer>();
        if (Files.exists(baselinePath)) {
            for (var r : Cli.readCsv(baselinePath)) {
                baselines.putIfAbsent(Integer.parseInt(Text.trim(r.get("SourceId"))), Integer.parseInt(Text.trim(r.get("BaselineId"))));
            }
        }

        var toCopy = pairs.stream().flatMap(p -> java.util.stream.Stream.of(p.sourceId(), p.cloneId())).distinct().filter(id -> !baselines.containsKey(id)).count();
        System.out.println(pairs.size() + " pair(s) from " + resultsPath.getFileName() + " to verify; " + toCopy + " scratch copy(ies) to create in folder " + folderId + ".");
        if (!apply) {
            for (var p : pairs) {
                System.out.println("[DRY RUN] Oracle " + p.sourceId() + ": " + plan(baselines, p.sourceId()) + "; Snowflake " + p.cloneId() + ": "
                        + plan(baselines, p.cloneId()) + "; refresh both copies, compare");
            }

            System.out.println("Dry run: nothing was sent to the server. Add --apply to copy, refresh the copies and compare.");
            return 0;
        }

        if (pairs.isEmpty()) {
            return 0;
        }

        Files.createDirectories(outDir);
        var summary = new ArrayList<List<String>>();
        var dataRows = new ArrayList<List<String>>();
        var colourRows = new ArrayList<List<String>>();
        var cellRows = new ArrayList<List<String>>();
        var cellDiffRows = new ArrayList<List<String>>();
        var chartRows = new ArrayList<List<String>>();
        var pdfRows = new ArrayList<List<String>>();
        var index = new ArrayList<IndexPage.Entry>();

        Args.loggedOn(a.get("base-url"), a.get("user"), a.get("auth", "secEnterprise"), client -> {
            for (var p : pairs) {
                var sourceId = p.sourceId();
                var cloneId = p.cloneId();
                var sourceName = p.sourceName();
                var targetName = p.targetName();
                var result = new Verdict("NotCompared", "");
                var baselineId = 0;
                var cloneCopyId = 0;
                try {
                    baselineId = copy(client, baselines, baselinePath, folderId, sourceId, sourceName);
                    cloneCopyId = copy(client, baselines, baselinePath, folderId, cloneId, targetName);

                    var baseline = refreshAndRead(client, baselineId, pdf);
                    var clone = refreshAndRead(client, cloneCopyId, pdf);
                    result = compare(sourceId, cloneId, baseline, clone, outDir, dataRows, colourRows);
                    if (!result.verdict().equals("NotCompared")) {
                        var title = !sourceName.isEmpty() && !targetName.isEmpty()
                                ? sourceName + " (Oracle, " + sourceId + ") and " + targetName + " (Snowflake, " + cloneId + ")"
                                : "Document " + sourceId + " (Oracle) and " + cloneId + " (Snowflake)";
                        var output = compareOutput(sourceId, cloneId, title, baseline, clone, outDir, cellRows, cellDiffRows, chartRows, pdfRows);
                        result = merge(result.verdict(), result.detail(), output.different(), output.review());
                    }
                } catch (InterruptedIOException ex) {
                    throw ex;
                } catch (Exception ex) {
                    result = new Verdict("Error", ex.getMessage() == null ? ex.toString() : ex.getMessage());
                }

                System.out.println("[" + result.verdict().toUpperCase(Locale.ROOT) + "] " + (sourceName.isEmpty() ? "" : sourceName + " ") + "Oracle " + sourceId
                        + " / Snowflake " + cloneId + " (copies " + baselineId + ", " + cloneCopyId + "): " + result.detail());
                summary.add(Args.row(sourceId, baselineId, cloneId, cloneCopyId, sourceName, targetName, result.verdict(), result.detail()));
                var page = outDir.resolve("verify_html").resolve(String.valueOf(sourceId)).resolve("side_by_side.html");
                index.add(new IndexPage.Entry(sourceId, cloneId, sourceName, targetName, result.verdict(), result.detail(),
                        Files.exists(page) ? sourceId + "/side_by_side.html" : null));
            }

            return null;
        });

        Cli.writeCsv(outDir.resolve("verify_summary.csv"),
                List.of("SourceId", "BaselineId", "CloneId", "CloneCopyId", "SourceName", "TargetName", "Verdict", "Detail"), summary);
        Cli.writeCsv(outDir.resolve("verify_data.csv"),
                List.of("SourceId", "CloneId", "Provider", "Flow", "Result", "BaselineRows", "CloneRows", "OnlyInBaseline", "OnlyInClone", "Sample", "Type", "SameDataSource", "Suggestion"),
                dataRows.stream().map(r -> with(r, Suggestions.forData(r.get(4), r.get(9)))).toList());
        Cli.writeCsv(outDir.resolve("verify_colours.csv"),
                List.of("SourceId", "CloneId", "Report", "Check", "Item", "Baseline", "Clone", "Suggestion"),
                colourRows.stream().map(r -> with(r, Suggestions.forColour(r.get(3)))).toList());
        Cli.writeCsv(outDir.resolve("verify_cells.csv"),
                List.of("SourceId", "CloneId", "Report", "Format", "Result", "BaselineRows", "CloneRows", "DifferentRows", "OnlyInBaseline", "OnlyInClone", "DiffsTruncated", "Note"), cellRows);
        Cli.writeCsv(outDir.resolve("verify_cell_diffs.csv"),
                List.of("SourceId", "CloneId", "Report", "Kind", "Row", "Column", "Baseline", "Clone", "Suggestion"),
                cellDiffRows.stream().map(r -> with(r, Suggestions.forCell(r.get(3), r.get(6), r.get(7)))).toList());
        Cli.writeCsv(outDir.resolve("verify_charts.csv"),
                List.of("SourceId", "CloneId", "Report", "ElementId", "Chart", "Result", "Note", "Suggestion"),
                chartRows.stream().map(r -> with(r, r.get(5).equals("Differs") ? Suggestions.FOR_CHART : "")).toList());
        Cli.writeCsv(outDir.resolve("verify_pdf.csv"),
                List.of("SourceId", "CloneId", "Report", "Result", "BaselinePages", "ClonePages", "BaselineBytes", "CloneBytes", "Note", "Suggestion"),
                pdfRows.stream().map(r -> with(r, r.get(3).equals("PageCountDiffers") ? Suggestions.FOR_PDF : "")).toList());
        Files.createDirectories(outDir.resolve("verify_html"));
        Files.writeString(outDir.resolve("verify_html").resolve("index.html"), IndexPage.build("Oracle and Snowflake versions compared", index), StandardCharsets.UTF_8);
        System.out.println("Wrote verify_summary.csv, verify_data.csv, verify_cells.csv, verify_cell_diffs.csv, verify_colours.csv, verify_charts.csv, verify_pdf.csv and verify_html/index.html to "
                + outDir.toAbsolutePath().normalize());
        return summary.stream().anyMatch(s -> List.of("Different", "Error", "NotCompared").contains(s.get(6))) ? 1 : 0;
    }

    private static String plan(Map<Integer, Integer> baselines, int id) {
        var b = baselines.get(id);
        return b != null ? "reuse copy " + b : "copy";
    }

    /** One scratch copy per document, recorded as soon as it exists so a re-run reuses it. */
    private static int copy(RaylightClient client, Map<Integer, Integer> baselines, Path baselinePath, String folderId, int documentId, String name) throws IOException {
        var existing = baselines.get(documentId);
        if (existing != null) {
            return existing;
        }

        var copyId = Integer.parseInt(Text.trim(client.copyDocument(documentId, (name.isEmpty() ? String.valueOf(documentId) : name) + " (compare copy)", folderId)));
        baselines.put(documentId, copyId);
        Cli.appendCsvRow(baselinePath, BASELINE_HEADER, Args.row(documentId, copyId, folderId, Instant.now()));
        return copyId;
    }

    @FunctionalInterface
    private interface Export0 {
        void run() throws IOException;
    }

    /**
     * Refreshes one document and pulls every universe and free-hand SQL provider's rows, and every report
     * as HTML, as displayed values, as chart images and, when asked, as PDF. Always closes it.
     */
    private static Refreshed refreshAndRead(RaylightClient client, int documentId, boolean pdf) throws IOException {
        try {
            var read = new Refreshed(client.refreshWithPreviousAnswers(documentId));
            if (!read.refresh.refreshed()) {
                return read;
            }

            for (var dp : client.getDataProviders(documentId)) {
                if (!dp.dataSourceType().equals("unx") && !dp.dataSourceType().equals("fhsql")) {
                    continue;
                }

                var list = new ArrayList<String>();
                var count = client.getFlowCount(documentId, dp.id());
                for (var flow = 0; flow < count; flow++) {
                    list.add(client.getFlowCsv(documentId, dp.id(), flow));
                }

                read.flows.put(dp.name(), list); // Matched by name: the provider's ID may differ between the two documents.
                read.providers.put(dp.name(), dp);
            }

            for (var report : client.getReports(documentId)) {
                read.reportHtml.put(report.name(), client.exportReportHtml(documentId, report.id()));

                try {
                    read.reportCells.put(report.name(), new Export("csv", client.exportReportCsv(documentId, report.id())));
                } catch (InterruptedIOException ex) {
                    throw ex;
                } catch (IOException ex) {
                    tryExport(read, report.name(), "Cells", () -> read.reportCells.put(report.name(), new Export("text", client.exportReportText(documentId, report.id()))));
                }

                tryExport(read, report.name(), "Charts", () -> {
                    for (var chart : client.getElements(documentId, report, false)) {
                        if (!chart.type().equals("Visualization")) {
                            continue;
                        }

                        tryExport(read, report.name(), "Chart " + chart.id(), () ->
                                read.charts.put(new ChartKey(report.name(), chart.id()), new ChartImage(chart.name(), client.exportElementImage(documentId, report.id(), chart.id()))));
                    }
                });

                if (pdf) {
                    tryExport(read, report.name(), "Pdf", () -> read.reportPdf.put(report.name(), client.exportReportPdf(documentId, report.id())));
                }
            }

            return read;
        } finally {
            try {
                client.unload(documentId);
            } catch (Exception ex) {
                System.err.println("[WARN] Doc " + documentId + ": unload failed: " + ex.getMessage());
            }
        }
    }

    /** The exports after the HTML one are extra checks: one the server refuses is recorded, and the rest go on. */
    private static void tryExport(Refreshed read, String report, String what, Export0 export) throws IOException {
        try {
            export.run();
        } catch (InterruptedIOException ex) {
            throw ex;
        } catch (IOException ex) {
            read.failed.add(new Failure(report, what, ex.getMessage()));
        }
    }

    private static Verdict compare(int sourceId, int cloneId, Refreshed baseline, Refreshed clone, Path outDir,
                                   List<List<String>> dataRows, List<List<String>> colourRows) throws IOException {
        if (!baseline.refresh.refreshed() || !clone.refresh.refreshed()) {
            return new Verdict("NotCompared", !baseline.refresh.refreshed()
                    ? "baseline did not refresh: " + baseline.refresh.detail()
                    : "clone did not refresh: " + clone.refresh.detail());
        }

        var different = 0;
        var review = 0;

        if (!baseline.refresh.answers().equals(clone.refresh.answers())) {
            review++;
            colourRows.add(Args.row(sourceId, cloneId, "", "PromptAnswers", "not like-for-like", baseline.refresh.answers(), clone.refresh.answers()));
        }

        for (var provider : union(baseline.flows.keySet(), clone.flows.keySet())) {
            var b = baseline.flows.get(provider);
            var c = clone.flows.get(provider);
            var dp = baseline.providers.getOrDefault(provider, clone.providers.get(provider));
            var type = dp == null ? "" : dp.dataSourceType();

            // A provider that still runs on the original's data source proves nothing about the migration, even when
            // the rows match. For free-hand SQL that means it has not been migrated yet, so it counts as a review item.
            var bp = baseline.providers.get(provider);
            var cp = clone.providers.get(provider);
            var sameSource = bp != null && cp != null && bp.dataSourceId().equals(cp.dataSourceId());
            if (b == null || c == null || b.size() != c.size()) {
                different++;
                dataRows.add(Args.row(sourceId, cloneId, provider, "", "Different", "", "", "", "",
                        "provider or flow count differs: baseline " + (b == null ? "missing" : b.size()) + ", clone " + (c == null ? "missing" : c.size()),
                        type, sameSource ? "Y" : "N"));
                continue;
            }

            review += sameSource && type.equals("fhsql") ? 1 : 0;
            for (var flow = 0; flow < b.size(); flow++) {
                var r = FlowComparer.compare(b.get(flow), c.get(flow));
                different += r.result().equals("Different") ? 1 : 0;
                review += r.result().equals("PaddingOnly") || r.result().equals("FormatOnly") ? 1 : 0;
                dataRows.add(Args.row(sourceId, cloneId, provider, flow, r.result(), r.baselineRows(), r.cloneRows(),
                        r.onlyInBaseline(), r.onlyInClone(), r.sample(), type, sameSource ? "Y" : "N"));
            }
        }

        // Keep the rendered pages so a person can open the two side by side.
        var htmlDir = Files.createDirectories(outDir.resolve("verify_html").resolve(String.valueOf(sourceId)));
        for (var report : union(baseline.reportHtml.keySet(), clone.reportHtml.keySet())) {
            var b = baseline.reportHtml.get(report);
            var c = clone.reportHtml.get(report);
            var safe = Cli.safeFileName(report);
            if (b != null) {
                Files.writeString(htmlDir.resolve(safe + ".baseline.html"), b, StandardCharsets.UTF_8);
            }

            if (c != null) {
                Files.writeString(htmlDir.resolve(safe + ".clone.html"), c, StandardCharsets.UTF_8);
            }

            if (b == null || c == null) {
                different++;
                colourRows.add(Args.row(sourceId, cloneId, report, "Report", "missing on one side", b == null ? "missing" : "present", c == null ? "missing" : "present"));
                continue;
            }

            var before = ColourHistogram.count(b);
            var after = ColourHistogram.count(c);
            for (var colour : union(before.keySet(), after.keySet())) {
                var x = before.getOrDefault(colour, 0);
                var y = after.getOrDefault(colour, 0);
                if (!x.equals(y)) {
                    different++;
                    colourRows.add(Args.row(sourceId, cloneId, report, "ColourUse", colour, x, y));
                }
            }

            if (before.isEmpty() && after.isEmpty()) {
                review++;
                colourRows.add(Args.row(sourceId, cloneId, report, "ColourUse", "no colours found in either export; colours were not actually compared", "0", "0"));
            }

            if (!ColourHistogram.visibleText(b).equals(ColourHistogram.visibleText(c))) {
                review++;
                colourRows.add(Args.row(sourceId, cloneId, report, "Text", "visible text differs", "", ""));
            }
        }

        return different > 0 ? new Verdict("Different", different + " difference(s), " + review + " to review")
                : review > 0 ? new Verdict("Review", review + " item(s) to review")
                : new Verdict("Match", "data and colours match");
    }

    /**
     * Compares what each report displays: cell values, chart images and, when exported, PDF page counts.
     * Saves every export, and writes side_by_side.html next to the HTML exports. Returns how many
     * differences and how many items to review it found.
     */
    private static Counts compareOutput(int sourceId, int cloneId, String title, Refreshed baseline, Refreshed clone, Path outDir,
                                        List<List<String>> cellRows, List<List<String>> cellDiffRows, List<List<String>> chartRows, List<List<String>> pdfRows) throws IOException {
        var different = 0;
        var review = 0;
        var dir = Files.createDirectories(outDir.resolve("verify_html").resolve(String.valueOf(sourceId)));

        var pages = new ArrayList<SideBySidePage.Report>();
        for (var report : union(baseline.reportHtml.keySet(), clone.reportHtml.keySet())) {
            var safe = Cli.safeFileName(report);

            // Displayed values.
            var b = baseline.reportCells.get(report);
            var c = clone.reportCells.get(report);
            if (b != null && c != null && b.format().equals(c.format())) {
                var extension = b.format().equals("csv") ? "csv" : "txt";
                Files.writeString(dir.resolve(safe + ".baseline." + extension), b.text(), StandardCharsets.UTF_8);
                Files.writeString(dir.resolve(safe + ".clone." + extension), c.text(), StandardCharsets.UTF_8);
                var r = ReportCellComparer.compare(ReportCellComparer.parseRows(b.text(), b.format()), ReportCellComparer.parseRows(c.text(), c.format()));
                different += r.result().equals("Different") ? 1 : 0;
                review += r.result().equals("PaddingOnly") || r.result().equals("OrderOnly") ? 1 : 0;
                cellRows.add(Args.row(sourceId, cloneId, report, b.format(), r.result(), r.baselineRows(), r.cloneRows(), r.differentRows(),
                        r.onlyInBaseline(), r.onlyInClone(), r.truncated() ? "Y" : "N", ""));
                for (var d : r.diffs()) {
                    cellDiffRows.add(Args.row(sourceId, cloneId, report, d.kind(), d.row(), d.column() == 0 ? "" : d.column(), d.baselineValue(), d.cloneValue()));
                }
            } else {
                review++;
                var note = b == null ? "baseline: " + reason(baseline, report, "Cells")
                        : c == null ? "clone: " + reason(clone, report, "Cells")
                        : "the two sides were exported in different formats";
                cellRows.add(Args.row(sourceId, cloneId, report, "", "NotCompared", "", "", "", "", "", "", note));
            }

            // Chart images: the same data drawn by the same server should give the same bytes.
            var charts = new ArrayList<SideBySidePage.Chart>();
            var keys = new TreeSet<String>();
            baseline.charts.keySet().stream().filter(k -> k.report().equals(report)).forEach(k -> keys.add(k.elementId()));
            clone.charts.keySet().stream().filter(k -> k.report().equals(report)).forEach(k -> keys.add(k.elementId()));
            for (var elementId : keys) {
                var key = new ChartKey(report, elementId);
                var before = baseline.charts.get(key);
                var after = clone.charts.get(key);
                var name = before != null ? before.name() : after.name();
                if (before == null || after == null) {
                    review++;
                    chartRows.add(Args.row(sourceId, cloneId, report, elementId, name, "NotCompared",
                            (before != null ? "clone: " : "baseline: ") + reason(before != null ? clone : baseline, report, "Chart " + elementId)));
                    continue;
                }

                var stem = safe + ".chart_" + Cli.safeFileName(elementId);
                Files.write(dir.resolve(stem + ".baseline.png"), before.png());
                Files.write(dir.resolve(stem + ".clone.png"), after.png());
                var same = Arrays.equals(before.png(), after.png());
                review += same ? 0 : 1;
                chartRows.add(Args.row(sourceId, cloneId, report, elementId, name, same ? "Identical" : "Differs", same ? "" : "open the two images; side_by_side.html shows them together"));
                charts.add(new SideBySidePage.Chart(name.isEmpty() ? elementId : name, stem + ".baseline.png", stem + ".clone.png", same));
            }

            for (var side : List.of(baseline, clone)) {
                for (var failure : side.failed) {
                    if (failure.report().equals(report) && failure.what().equals("Charts")) {
                        review++;
                        chartRows.add(Args.row(sourceId, cloneId, report, "", "", "NotCompared", (side == baseline ? "baseline: " : "clone: ") + failure.reason()));
                    }
                }
            }

            // PDF: saved for the eye; only the page count is compared.
            var pdfBefore = baseline.reportPdf.get(report);
            var pdfAfter = clone.reportPdf.get(report);
            if (pdfBefore != null) {
                Files.write(dir.resolve(safe + ".baseline.pdf"), pdfBefore);
            }

            if (pdfAfter != null) {
                Files.write(dir.resolve(safe + ".clone.pdf"), pdfAfter);
            }

            var failedPdf = java.util.stream.Stream.concat(baseline.failed.stream(), clone.failed.stream())
                    .anyMatch(f -> f.report().equals(report) && f.what().equals("Pdf"));
            if (pdfBefore != null && pdfAfter != null) {
                var before = PdfInfo.pageCount(pdfBefore);
                var after = PdfInfo.pageCount(pdfAfter);
                var result = before == null || after == null ? "PagesNotCounted" : before.equals(after) ? "SamePageCount" : "PageCountDiffers";
                review += result.equals("SamePageCount") ? 0 : 1;
                pdfRows.add(Args.row(sourceId, cloneId, report, result, before, after,
                        pdfBefore.length, pdfAfter.length, "page count only; compare the look in side_by_side.html"));
            } else if (pdfBefore != null || pdfAfter != null || failedPdf) {
                review++;
                pdfRows.add(Args.row(sourceId, cloneId, report, "NotCompared", "", "", "", "",
                        pdfBefore == null ? "baseline: " + reason(baseline, report, "Pdf") : "clone: " + reason(clone, report, "Pdf")));
            }

            pages.add(new SideBySidePage.Report(report,
                    baseline.reportHtml.containsKey(report) ? safe + ".baseline.html" : null,
                    clone.reportHtml.containsKey(report) ? safe + ".clone.html" : null,
                    pdfBefore != null ? safe + ".baseline.pdf" : null,
                    pdfAfter != null ? safe + ".clone.pdf" : null,
                    charts));
        }

        Files.writeString(dir.resolve("side_by_side.html"), SideBySidePage.build(title, pages), StandardCharsets.UTF_8);
        return new Counts(different, review);
    }

    private static String reason(Refreshed side, String report, String what) {
        return side.failed.stream().filter(f -> f.report().equals(report) && f.what().equals(what)).map(Failure::reason).findFirst().orElse("not exported");
    }

    /** Folds the output comparison into the verdict from the data and colour comparison. */
    public static Verdict merge(String verdict, String detail, int different, int review) {
        if (different == 0 && review == 0) {
            return verdict.equals("Match") ? new Verdict("Match", "data, displayed values and colours match") : new Verdict(verdict, detail);
        }

        var extra = "displayed output: " + different + " difference(s), " + review + " to review";
        return verdict.equals("Different") || different > 0
                ? new Verdict("Different", verdict.equals("Match") ? extra : detail + "; " + extra)
                : new Verdict("Review", verdict.equals("Match") ? extra : detail + "; " + extra);
    }

    private static List<String> union(java.util.Set<String> a, java.util.Set<String> b) {
        var result = new TreeSet<>(a);
        result.addAll(b);
        return List.copyOf(result);
    }

    private static List<String> with(List<String> row, String extra) {
        var list = new ArrayList<>(row);
        list.add(extra);
        return list;
    }
}
