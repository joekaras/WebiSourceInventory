namespace WebiSourceInventory;

/// <summary>
/// Stage 5: refreshes a baseline copy of the original (still on the source universe) and the remapped
/// clone, then compares the data each provider returned, the values each report displays, the colours
/// it renders, its chart images and, with --pdf, its PDF.
///
/// The original itself is never refreshed. The guide is inconsistent on whether closing a modified
/// document discards or keeps the change (8.1.10), so the refresh is done on a second copy instead.
/// Dry run unless --apply is given: a refresh runs the document's queries on both databases.
/// </summary>
public static class VerifyCommand
{
    private static readonly string[] BaselineHeader = ["SourceId", "BaselineId", "FolderId", "CreatedUtc"];

    /// <summary>Everything read from one refreshed document. Report-level dictionaries are keyed by report name.</summary>
    private sealed class Refreshed
    {
        public required RefreshResult Refresh { get; init; }

        /// <summary>Rows of each universe or free-hand SQL provider, by provider name.</summary>
        public Dictionary<string, List<string>> Flows { get; } = [];

        public Dictionary<string, DataProviderRef> Providers { get; } = [];

        public Dictionary<string, string> ReportHtml { get; } = [];

        /// <summary>The report as displayed, with the format it was exported in: "csv" or "text".</summary>
        public Dictionary<string, (string Format, string Export)> ReportCells { get; } = [];

        public Dictionary<string, byte[]> ReportPdf { get; } = [];

        /// <summary>Chart images by (report name, element ID), with the chart's name.</summary>
        public Dictionary<(string Report, string ElementId), (string Name, byte[] Png)> Charts { get; } = [];

        /// <summary>Exports the server refused, as (report name, what, reason).</summary>
        public List<(string Report, string What, string Reason)> Failed { get; } = [];
    }

    public static async Task<int> RunAsync(string[] args)
    {
        var apply = args.Contains("--apply", StringComparer.OrdinalIgnoreCase);
        var pdf = args.Contains("--pdf", StringComparer.OrdinalIgnoreCase);
        var map = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        var rest = args.Where(a => !a.Equals("--apply", StringComparison.OrdinalIgnoreCase) && !a.Equals("--pdf", StringComparison.OrdinalIgnoreCase)).ToArray();
        for (var i = 0; i + 1 < rest.Length; i += 2)
        {
            map[rest[i].TrimStart('-')] = rest[i + 1];
        }

        if (rest.Length % 2 != 0
            || !map.TryGetValue("base-url", out var baseUrl)
            || !map.TryGetValue("user", out var user)
            || !map.TryGetValue("target-folder-id", out var folderId)
            || !int.TryParse(folderId, out _))
        {
            Console.Error.WriteLine(
                """
                Usage:
                  WebiSourceInventory verify --base-url http://server:6405/biprws --user NAME
                                             --target-folder-id ID
                                             [--remap-results out/remap_results.csv]
                                             [--auth secEnterprise] [--out DIR] [--apply] [--pdf]

                  For every clone marked Remapped: copies the original into --target-folder-id as a baseline,
                  refreshes the baseline and the clone with their previous prompt answers, and compares
                  provider data, displayed cell values, report colours and chart images. The original is
                  never refreshed.
                  --apply   Create the baseline copies and run the refreshes. Without it only the plan is printed.
                  --pdf     Also export every report tab as PDF from both and compare the page counts.
                  Writes to --out: verify_summary.csv, verify_data.csv, verify_cells.csv, verify_cell_diffs.csv,
                  verify_colours.csv, verify_charts.csv, verify_pdf.csv, and per document the exports plus a
                  side_by_side.html page under verify_html.
                """);
            return 2;
        }

        var outDir = map.GetValueOrDefault("out", "out");
        var resultsPath = map.GetValueOrDefault("remap-results", Path.Combine(outDir, "remap_results.csv"));
        var baselinePath = Path.Combine(outDir, "baseline_map.csv");

        var pairs = Cli.ReadCsv(resultsPath)
            .Where(r => r.GetValueOrDefault("Status") == "Remapped")
            .Select(r => (SourceId: int.Parse(r["SourceId"]), CloneId: int.Parse(r["CloneId"])))
            .Distinct().ToList();
        var baselines = File.Exists(baselinePath)
            ? Cli.ReadCsv(baselinePath).GroupBy(r => r["SourceId"]).ToDictionary(g => int.Parse(g.Key), g => int.Parse(g.First()["BaselineId"]))
            : [];

        Console.WriteLine($"{pairs.Count} remapped clone(s) to verify; {pairs.Count(p => !baselines.ContainsKey(p.SourceId))} baseline copy(ies) to create in folder {folderId}.");
        if (!apply)
        {
            foreach (var (sourceId, cloneId) in pairs)
            {
                Console.WriteLine($"[DRY RUN] source {sourceId}: " +
                                  (baselines.TryGetValue(sourceId, out var b) ? $"reuse baseline {b}" : "copy to a new baseline") +
                                  $", refresh it and clone {cloneId}, compare");
            }

            Console.WriteLine("Dry run: nothing was sent to the server. Add --apply to copy, refresh and compare.");
            return 0;
        }

        if (pairs.Count == 0)
        {
            return 0;
        }

        var password = Environment.GetEnvironmentVariable("BO_PASSWORD") ?? Cli.PromptPassword();
        using var cts = new CancellationTokenSource();
        Console.CancelKeyPress += (_, e) => { e.Cancel = true; cts.Cancel(); };

        using var client = new RaylightClient(baseUrl);
        await client.LogonAsync(user, password, map.GetValueOrDefault("auth", "secEnterprise"), cts.Token);

        Directory.CreateDirectory(outDir);
        var summary = new List<string[]>();
        var dataRows = new List<string[]>();
        var colourRows = new List<string[]>();
        var cellRows = new List<string[]>();
        var cellDiffRows = new List<string[]>();
        var chartRows = new List<string[]>();
        var pdfRows = new List<string[]>();
        try
        {
            foreach (var (sourceId, cloneId) in pairs)
            {
                cts.Token.ThrowIfCancellationRequested();
                var verdict = "NotCompared";
                var detail = string.Empty;
                var baselineId = 0;
                try
                {
                    if (!baselines.TryGetValue(sourceId, out baselineId))
                    {
                        baselineId = int.Parse(await client.CopyDocumentAsync(sourceId, $"{sourceId} (baseline)", folderId, cts.Token));
                        baselines[sourceId] = baselineId;
                        Cli.AppendCsvRow(baselinePath, BaselineHeader, [sourceId.ToString(), baselineId.ToString(), folderId, DateTime.UtcNow.ToString("o")]);
                    }

                    var baseline = await RefreshAndReadAsync(client, baselineId, pdf, cts.Token);
                    var clone = await RefreshAndReadAsync(client, cloneId, pdf, cts.Token);
                    (verdict, detail) = Compare(sourceId, cloneId, baseline, clone, outDir, dataRows, colourRows);
                    if (verdict != "NotCompared")
                    {
                        var (different, review) = CompareOutput(sourceId, cloneId, baseline, clone, outDir, cellRows, cellDiffRows, chartRows, pdfRows);
                        (verdict, detail) = Merge(verdict, detail, different, review);
                    }
                }
                catch (OperationCanceledException)
                {
                    throw;
                }
                catch (Exception ex)
                {
                    verdict = "Error";
                    detail = ex.Message;
                }

                Console.WriteLine($"[{verdict.ToUpperInvariant()}] clone {cloneId} (source {sourceId}, baseline {baselineId}): {detail}");
                summary.Add([sourceId.ToString(), baselineId.ToString(), cloneId.ToString(), verdict, detail]);
            }
        }
        finally
        {
            try { await client.LogoffAsync(); }
            catch (Exception ex) { Console.Error.WriteLine($"[WARN] Logoff failed: {ex.Message}"); }
        }

        Cli.WriteCsv(Path.Combine(outDir, "verify_summary.csv"), ["SourceId", "BaselineId", "CloneId", "Verdict", "Detail"], summary);
        Cli.WriteCsv(Path.Combine(outDir, "verify_data.csv"),
            ["SourceId", "CloneId", "Provider", "Flow", "Result", "BaselineRows", "CloneRows", "OnlyInBaseline", "OnlyInClone", "Sample", "Type", "SameDataSource"], dataRows);
        Cli.WriteCsv(Path.Combine(outDir, "verify_colours.csv"),
            ["SourceId", "CloneId", "Report", "Check", "Item", "Baseline", "Clone"], colourRows);
        Cli.WriteCsv(Path.Combine(outDir, "verify_cells.csv"),
            ["SourceId", "CloneId", "Report", "Format", "Result", "BaselineRows", "CloneRows", "DifferentRows", "OnlyInBaseline", "OnlyInClone", "DiffsTruncated", "Note"], cellRows);
        Cli.WriteCsv(Path.Combine(outDir, "verify_cell_diffs.csv"),
            ["SourceId", "CloneId", "Report", "Kind", "Row", "Column", "Baseline", "Clone"], cellDiffRows);
        Cli.WriteCsv(Path.Combine(outDir, "verify_charts.csv"),
            ["SourceId", "CloneId", "Report", "ElementId", "Chart", "Result", "Note"], chartRows);
        Cli.WriteCsv(Path.Combine(outDir, "verify_pdf.csv"),
            ["SourceId", "CloneId", "Report", "Result", "BaselinePages", "ClonePages", "BaselineBytes", "CloneBytes", "Note"], pdfRows);
        Console.WriteLine($"Wrote verify_summary.csv, verify_data.csv, verify_cells.csv, verify_cell_diffs.csv, verify_colours.csv, verify_charts.csv and verify_pdf.csv to {Path.GetFullPath(outDir)}");
        return summary.Any(s => s[3] is "Different" or "Error" or "NotCompared") ? 1 : 0;
    }

    /// <summary>
    /// Refreshes one document and pulls every universe and free-hand SQL provider's rows, and every report
    /// as HTML, as displayed values, as chart images and, when asked, as PDF. Always closes it.
    /// </summary>
    private static async Task<Refreshed> RefreshAndReadAsync(RaylightClient client, int documentId, bool pdf, CancellationToken ct)
    {
        try
        {
            var read = new Refreshed { Refresh = await client.RefreshWithPreviousAnswersAsync(documentId, ct) };
            if (!read.Refresh.Refreshed)
            {
                return read;
            }

            foreach (var dp in (await client.GetDataProvidersAsync(documentId, ct)).Where(dp => dp.DataSourceType is "unx" or "fhsql"))
            {
                var list = new List<string>();
                var count = await client.GetFlowCountAsync(documentId, dp.Id, ct);
                for (var flow = 0; flow < count; flow++)
                {
                    list.Add(await client.GetFlowCsvAsync(documentId, dp.Id, flow, ct));
                }

                read.Flows[dp.Name] = list; // Matched by name: the provider's ID may differ between the two documents.
                read.Providers[dp.Name] = dp;
            }

            foreach (var report in await client.GetReportsAsync(documentId, ct))
            {
                read.ReportHtml[report.Name] = await client.ExportReportHtmlAsync(documentId, report.Id, ct);

                // The exports below are extra checks: one the server refuses is recorded, and the rest go on.
                async Task TryAsync(string what, Func<Task> export)
                {
                    try { await export(); }
                    catch (HttpRequestException ex) { read.Failed.Add((report.Name, what, ex.Message)); }
                }

                try
                {
                    read.ReportCells[report.Name] = ("csv", await client.ExportReportCsvAsync(documentId, report.Id, ct));
                }
                catch (HttpRequestException)
                {
                    await TryAsync("Cells", async () => read.ReportCells[report.Name] = ("text", await client.ExportReportTextAsync(documentId, report.Id, ct)));
                }

                await TryAsync("Charts", async () =>
                {
                    foreach (var chart in (await client.GetElementsAsync(documentId, report, allInfo: false, ct)).Where(e => e.Type == "Visualization"))
                    {
                        await TryAsync($"Chart {chart.Id}", async () =>
                            read.Charts[(report.Name, chart.Id)] = (chart.Name, await client.ExportElementImageAsync(documentId, report.Id, chart.Id, ct)));
                    }
                });

                if (pdf)
                {
                    await TryAsync("Pdf", async () => read.ReportPdf[report.Name] = await client.ExportReportPdfAsync(documentId, report.Id, ct));
                }
            }

            return read;
        }
        finally
        {
            try { await client.UnloadAsync(documentId); }
            catch (Exception ex) { Console.Error.WriteLine($"[WARN] Doc {documentId}: unload failed: {ex.Message}"); }
        }
    }

    private static (string Verdict, string Detail) Compare(
        int sourceId, int cloneId, Refreshed baseline, Refreshed clone, string outDir, List<string[]> dataRows, List<string[]> colourRows)
    {
        if (!baseline.Refresh.Refreshed || !clone.Refresh.Refreshed)
        {
            return ("NotCompared", !baseline.Refresh.Refreshed
                ? "baseline did not refresh: " + baseline.Refresh.Detail
                : "clone did not refresh: " + clone.Refresh.Detail);
        }

        var different = 0;
        var review = 0;
        string[] Ids() => [sourceId.ToString(), cloneId.ToString()];

        if (baseline.Refresh.Answers != clone.Refresh.Answers)
        {
            review++;
            colourRows.Add([.. Ids(), "", "PromptAnswers", "not like-for-like", baseline.Refresh.Answers, clone.Refresh.Answers]);
        }

        foreach (var provider in baseline.Flows.Keys.Union(clone.Flows.Keys).Order())
        {
            baseline.Flows.TryGetValue(provider, out var b);
            clone.Flows.TryGetValue(provider, out var c);
            var type = (baseline.Providers.GetValueOrDefault(provider) ?? clone.Providers.GetValueOrDefault(provider))?.DataSourceType ?? string.Empty;

            // A provider that still runs on the original's data source proves nothing about the migration, even when
            // the rows match. For free-hand SQL that means it has not been migrated yet, so it counts as a review item.
            var sameSource = baseline.Providers.TryGetValue(provider, out var bp) && clone.Providers.TryGetValue(provider, out var cp) && bp.DataSourceId == cp.DataSourceId;
            if (b is null || c is null || b.Count != c.Count)
            {
                different++;
                dataRows.Add([.. Ids(), provider, "", "Different", "", "", "", "", $"provider or flow count differs: baseline {b?.Count.ToString() ?? "missing"}, clone {c?.Count.ToString() ?? "missing"}", type, sameSource ? "Y" : "N"]);
                continue;
            }

            review += sameSource && type == "fhsql" ? 1 : 0;
            for (var flow = 0; flow < b.Count; flow++)
            {
                var r = FlowComparer.Compare(b[flow], c[flow]);
                different += r.Result == "Different" ? 1 : 0;
                review += r.Result is "PaddingOnly" or "FormatOnly" ? 1 : 0;
                dataRows.Add([.. Ids(), provider, flow.ToString(), r.Result, r.BaselineRows.ToString(), r.CloneRows.ToString(),
                    r.OnlyInBaseline.ToString(), r.OnlyInClone.ToString(), r.Sample, type, sameSource ? "Y" : "N"]);
            }
        }

        // Keep the rendered pages so a person can open the two side by side.
        var htmlDir = Path.Combine(outDir, "verify_html", sourceId.ToString());
        Directory.CreateDirectory(htmlDir);
        foreach (var report in baseline.ReportHtml.Keys.Union(clone.ReportHtml.Keys).Order())
        {
            baseline.ReportHtml.TryGetValue(report, out var b);
            clone.ReportHtml.TryGetValue(report, out var c);
            var safe = Cli.SafeFileName(report);
            if (b is not null) { File.WriteAllText(Path.Combine(htmlDir, $"{safe}.baseline.html"), b); }
            if (c is not null) { File.WriteAllText(Path.Combine(htmlDir, $"{safe}.clone.html"), c); }

            if (b is null || c is null)
            {
                different++;
                colourRows.Add([.. Ids(), report, "Report", "missing on one side", b is null ? "missing" : "present", c is null ? "missing" : "present"]);
                continue;
            }

            var before = ColourHistogram.Count(b);
            var after = ColourHistogram.Count(c);
            foreach (var colour in before.Keys.Union(after.Keys).Order())
            {
                var x = before.GetValueOrDefault(colour);
                var y = after.GetValueOrDefault(colour);
                if (x != y)
                {
                    different++;
                    colourRows.Add([.. Ids(), report, "ColourUse", colour, x.ToString(), y.ToString()]);
                }
            }

            if (before.Count == 0 && after.Count == 0)
            {
                review++;
                colourRows.Add([.. Ids(), report, "ColourUse", "no colours found in either export; colours were not actually compared", "0", "0"]);
            }

            if (ColourHistogram.VisibleText(b) != ColourHistogram.VisibleText(c))
            {
                review++;
                colourRows.Add([.. Ids(), report, "Text", "visible text differs", "", ""]);
            }
        }

        return different > 0 ? ("Different", $"{different} difference(s), {review} to review")
            : review > 0 ? ("Review", $"{review} item(s) to review")
            : ("Match", "data and colours match");
    }

    /// <summary>
    /// Compares what each report displays: cell values, chart images and, when exported, PDF page counts.
    /// Saves every export, and writes side_by_side.html next to the HTML exports. Returns how many
    /// differences and how many items to review it found.
    /// </summary>
    private static (int Different, int Review) CompareOutput(
        int sourceId, int cloneId, Refreshed baseline, Refreshed clone, string outDir,
        List<string[]> cellRows, List<string[]> cellDiffRows, List<string[]> chartRows, List<string[]> pdfRows)
    {
        var different = 0;
        var review = 0;
        string[] Ids() => [sourceId.ToString(), cloneId.ToString()];
        var dir = Directory.CreateDirectory(Path.Combine(outDir, "verify_html", sourceId.ToString())).FullName;
        string Reason(Refreshed side, string report, string what) =>
            side.Failed.Where(f => f.Report == report && f.What == what).Select(f => f.Reason).FirstOrDefault() ?? "not exported";

        var pages = new List<SideBySideReport>();
        foreach (var report in baseline.ReportHtml.Keys.Union(clone.ReportHtml.Keys).Order())
        {
            var safe = Cli.SafeFileName(report);

            // Displayed values.
            if (baseline.ReportCells.TryGetValue(report, out var b) && clone.ReportCells.TryGetValue(report, out var c) && b.Format == c.Format)
            {
                var extension = b.Format == "csv" ? "csv" : "txt";
                File.WriteAllText(Path.Combine(dir, $"{safe}.baseline.{extension}"), b.Export);
                File.WriteAllText(Path.Combine(dir, $"{safe}.clone.{extension}"), c.Export);
                var r = ReportCellComparer.Compare(ReportCellComparer.ParseRows(b.Export, b.Format), ReportCellComparer.ParseRows(c.Export, c.Format));
                different += r.Result == "Different" ? 1 : 0;
                review += r.Result is "PaddingOnly" or "OrderOnly" ? 1 : 0;
                cellRows.Add([.. Ids(), report, b.Format, r.Result, r.BaselineRows.ToString(), r.CloneRows.ToString(), r.DifferentRows.ToString(),
                    r.OnlyInBaseline.ToString(), r.OnlyInClone.ToString(), r.Truncated ? "Y" : "N", string.Empty]);
                cellDiffRows.AddRange(r.Diffs.Select(d => (string[])[.. Ids(), report, d.Kind, d.Row.ToString(), d.Column == 0 ? string.Empty : d.Column.ToString(), d.BaselineValue, d.CloneValue]));
            }
            else
            {
                review++;
                var note = !baseline.ReportCells.ContainsKey(report) ? "baseline: " + Reason(baseline, report, "Cells")
                    : !clone.ReportCells.ContainsKey(report) ? "clone: " + Reason(clone, report, "Cells")
                    : "the two sides were exported in different formats";
                cellRows.Add([.. Ids(), report, string.Empty, "NotCompared", "", "", "", "", "", "", note]);
            }

            // Chart images: the same data drawn by the same server should give the same bytes.
            var charts = new List<(string Name, string Baseline, string Clone, bool Same)>();
            foreach (var key in baseline.Charts.Keys.Union(clone.Charts.Keys).Where(k => k.Report == report).OrderBy(k => k.ElementId, StringComparer.Ordinal))
            {
                var hasBaseline = baseline.Charts.TryGetValue(key, out var before);
                var hasClone = clone.Charts.TryGetValue(key, out var after);
                var name = hasBaseline ? before.Name : after.Name;
                if (!hasBaseline || !hasClone)
                {
                    review++;
                    chartRows.Add([.. Ids(), report, key.ElementId, name, "NotCompared", (hasBaseline ? "clone: " : "baseline: ") + Reason(hasBaseline ? clone : baseline, report, $"Chart {key.ElementId}")]);
                    continue;
                }

                var stem = $"{safe}.chart_{Cli.SafeFileName(key.ElementId)}";
                File.WriteAllBytes(Path.Combine(dir, stem + ".baseline.png"), before.Png);
                File.WriteAllBytes(Path.Combine(dir, stem + ".clone.png"), after.Png);
                var same = before.Png.AsSpan().SequenceEqual(after.Png);
                review += same ? 0 : 1;
                chartRows.Add([.. Ids(), report, key.ElementId, name, same ? "Identical" : "Differs", same ? string.Empty : "open the two images; side_by_side.html shows them together"]);
                charts.Add((name.Length > 0 ? name : key.ElementId, stem + ".baseline.png", stem + ".clone.png", same));
            }

            foreach (var side in new[] { baseline, clone })
            {
                foreach (var failure in side.Failed.Where(f => f.Report == report && f.What == "Charts"))
                {
                    review++;
                    chartRows.Add([.. Ids(), report, string.Empty, string.Empty, "NotCompared", (side == baseline ? "baseline: " : "clone: ") + failure.Reason]);
                }
            }

            // PDF: saved for the eye; only the page count is compared.
            var hasBaselinePdf = baseline.ReportPdf.TryGetValue(report, out var pdfBefore);
            var hasClonePdf = clone.ReportPdf.TryGetValue(report, out var pdfAfter);
            if (hasBaselinePdf) { File.WriteAllBytes(Path.Combine(dir, $"{safe}.baseline.pdf"), pdfBefore!); }
            if (hasClonePdf) { File.WriteAllBytes(Path.Combine(dir, $"{safe}.clone.pdf"), pdfAfter!); }
            var failedPdf = baseline.Failed.Concat(clone.Failed).Any(f => f.Report == report && f.What == "Pdf");
            if (hasBaselinePdf && hasClonePdf)
            {
                var before = PdfInfo.PageCount(pdfBefore!);
                var after = PdfInfo.PageCount(pdfAfter!);
                var result = before is null || after is null ? "PagesNotCounted" : before == after ? "SamePageCount" : "PageCountDiffers";
                review += result == "SamePageCount" ? 0 : 1;
                pdfRows.Add([.. Ids(), report, result, before?.ToString() ?? string.Empty, after?.ToString() ?? string.Empty,
                    pdfBefore!.Length.ToString(), pdfAfter!.Length.ToString(), "page count only; compare the look in side_by_side.html"]);
            }
            else if (hasBaselinePdf || hasClonePdf || failedPdf)
            {
                review++;
                pdfRows.Add([.. Ids(), report, "NotCompared", "", "", "", "",
                    !hasBaselinePdf ? "baseline: " + Reason(baseline, report, "Pdf") : "clone: " + Reason(clone, report, "Pdf")]);
            }

            pages.Add(new SideBySideReport(report,
                baseline.ReportHtml.ContainsKey(report) ? $"{safe}.baseline.html" : null,
                clone.ReportHtml.ContainsKey(report) ? $"{safe}.clone.html" : null,
                hasBaselinePdf ? $"{safe}.baseline.pdf" : null,
                hasClonePdf ? $"{safe}.clone.pdf" : null,
                charts));
        }

        File.WriteAllText(Path.Combine(dir, "side_by_side.html"), SideBySidePage.Build($"Document {sourceId}: baseline and clone {cloneId}", pages));
        return (different, review);
    }

    /// <summary>Folds the output comparison into the verdict from the data and colour comparison.</summary>
    public static (string Verdict, string Detail) Merge(string verdict, string detail, int different, int review)
    {
        if (different == 0 && review == 0)
        {
            return verdict == "Match" ? ("Match", "data, displayed values and colours match") : (verdict, detail);
        }

        var extra = $"displayed output: {different} difference(s), {review} to review";
        return verdict == "Different" || different > 0 ? ("Different", verdict == "Match" ? extra : $"{detail}; {extra}")
            : ("Review", verdict == "Match" ? extra : $"{detail}; {extra}");
    }
}
