using System.IO.Compression;
using System.Net;
using System.Text;
using System.Text.RegularExpressions;

namespace WebiSourceInventory;

/// <summary>One difference between two exported reports. Kind is Cell, Row, Order, BaselineOnly or CloneOnly. Row and Column count from 1; Column is 0 for a whole row.</summary>
public sealed record CellDiff(string Kind, int Row, int Column, string BaselineValue, string CloneValue);

/// <summary>Result of comparing the displayed values of one report tab.</summary>
/// <param name="Result">Identical, PaddingOnly, OrderOnly or Different.</param>
/// <param name="Truncated">True when there were more differences than <see cref="ReportCellComparer.DiffLimit"/>.</param>
public sealed record CellComparison(
    string Result, int BaselineRows, int CloneRows, int DifferentRows, int OnlyInBaseline, int OnlyInClone,
    IReadOnlyList<CellDiff> Diffs, bool Truncated);

/// <summary>
/// Compares two exports of the same report tab cell by cell, in display order: what a reader sees,
/// including variables, totals and breaks. Unlike the provider rows, the order matters here, because
/// the report sorts its own rows.
/// </summary>
public static class ReportCellComparer
{
    public const int DiffLimit = 200;

    /// <summary>Splits an export into rows of cells. Format is "csv" (comma-separated, double-quoted) or "text" (tab-separated lines).</summary>
    public static List<List<string>> ParseRows(string export, string format)
    {
        var rows = format == "csv"
            ? Cli.ParseDelimited(export, ',')
            : export.TrimStart('\uFEFF').Split('\n').Select(line => line.TrimEnd('\r').Split('\t').ToList()).ToList();
        while (rows.Count > 0 && rows[^1].All(cell => cell.Length == 0))
        {
            rows.RemoveAt(rows.Count - 1);
        }

        return rows;
    }

    public static CellComparison Compare(IReadOnlyList<List<string>> baseline, IReadOnlyList<List<string>> clone)
    {
        if (SameRows(baseline, clone, trim: false))
        {
            return new CellComparison("Identical", baseline.Count, clone.Count, 0, 0, 0, [], false);
        }

        if (SameRows(baseline, clone, trim: true))
        {
            return new CellComparison("PaddingOnly", baseline.Count, clone.Count, 0, 0, 0, [], false);
        }

        // Which rows have no partner on the other side, whatever their position.
        var unmatched = new Dictionary<string, int>(StringComparer.Ordinal);
        foreach (var row in baseline)
        {
            unmatched[Key(row)] = unmatched.GetValueOrDefault(Key(row)) + 1;
        }

        var cloneOnly = new List<int>();
        for (var i = 0; i < clone.Count; i++)
        {
            if (unmatched.TryGetValue(Key(clone[i]), out var n) && n > 0) { unmatched[Key(clone[i])] = n - 1; }
            else { cloneOnly.Add(i); }
        }

        var baselineOnly = new List<int>();
        for (var i = 0; i < baseline.Count; i++)
        {
            if (unmatched.TryGetValue(Key(baseline[i]), out var n) && n > 0)
            {
                baselineOnly.Add(i);
                unmatched[Key(baseline[i])] = n - 1;
            }
        }

        var diffs = new List<CellDiff>();
        if (baselineOnly.Count == 0 && cloneOnly.Count == 0)
        {
            var first = Enumerable.Range(0, baseline.Count).First(i => Key(baseline[i]) != Key(clone[i]));
            diffs.Add(new CellDiff("Order", first + 1, 0, Show(baseline[first]), Show(clone[first])));
            return new CellComparison("OrderOnly", baseline.Count, clone.Count, 0, 0, 0, diffs, false);
        }

        var differentRows = 0;
        var total = 0;
        void Add(CellDiff diff)
        {
            total++;
            if (diffs.Count < DiffLimit) { diffs.Add(diff); }
        }

        if (baseline.Count == clone.Count)
        {
            // Same number of rows: report the cells that changed, row by row.
            for (var i = 0; i < baseline.Count; i++)
            {
                if (Key(baseline[i]) == Key(clone[i]))
                {
                    continue;
                }

                differentRows++;
                if (baseline[i].Count != clone[i].Count)
                {
                    Add(new CellDiff("Row", i + 1, 0, Show(baseline[i]), Show(clone[i])));
                    continue;
                }

                for (var j = 0; j < baseline[i].Count; j++)
                {
                    if (baseline[i][j].TrimEnd(' ') != clone[i][j].TrimEnd(' '))
                    {
                        Add(new CellDiff("Cell", i + 1, j + 1, baseline[i][j], clone[i][j]));
                    }
                }
            }
        }
        else
        {
            // Rows were added or dropped, so positions no longer line up: list the rows without a partner.
            differentRows = baselineOnly.Count + cloneOnly.Count;
            baselineOnly.ForEach(i => Add(new CellDiff("BaselineOnly", i + 1, 0, Show(baseline[i]), string.Empty)));
            cloneOnly.ForEach(i => Add(new CellDiff("CloneOnly", i + 1, 0, string.Empty, Show(clone[i]))));
        }

        return new CellComparison("Different", baseline.Count, clone.Count, differentRows, baselineOnly.Count, cloneOnly.Count, diffs, total > diffs.Count);
    }

    private static bool SameRows(IReadOnlyList<List<string>> a, IReadOnlyList<List<string>> b, bool trim) =>
        a.Count == b.Count && a.Zip(b).All(pair => pair.First.Count == pair.Second.Count
            && pair.First.Zip(pair.Second).All(cells => trim ? cells.First.TrimEnd(' ') == cells.Second.TrimEnd(' ') : cells.First == cells.Second));

    /// <summary>A row with trailing spaces ignored, so the CHAR to VARCHAR difference alone never counts as a changed row.</summary>
    private static string Key(List<string> row) => string.Join('\u001f', row.Select(cell => cell.TrimEnd(' ')));

    private static string Show(List<string> row)
    {
        var text = string.Join(" | ", row);
        return text.Length > 300 ? text[..300] + "..." : text;
    }
}

/// <summary>Reads the one fact about a PDF that needs no PDF library: how many pages it has.</summary>
public static partial class PdfInfo
{
    /// <summary>Number of pages, or null when the bytes are not a PDF or no page object was found.</summary>
    public static int? PageCount(byte[] pdf)
    {
        var text = Encoding.Latin1.GetString(pdf);
        if (!text.StartsWith("%PDF", StringComparison.Ordinal))
        {
            return null;
        }

        var pages = PageObject().Matches(text).Count;
        if (pages > 0)
        {
            return pages;
        }

        // Newer PDFs keep their objects inside compressed streams.
        foreach (Match stream in StreamBody().Matches(text))
        {
            try
            {
                using var inflater = new ZLibStream(new MemoryStream(Encoding.Latin1.GetBytes(stream.Groups[1].Value)), CompressionMode.Decompress);
                using var inflated = new MemoryStream();
                inflater.CopyTo(inflated);
                pages += PageObject().Matches(Encoding.Latin1.GetString(inflated.ToArray())).Count;
            }
            catch (InvalidDataException)
            {
                // Not a deflate stream (an image, a font): it cannot hold page objects.
            }
        }

        return pages > 0 ? pages : null;
    }

    [GeneratedRegex(@"/Type\s*/Page(?![A-Za-z])")]
    private static partial Regex PageObject();

    [GeneratedRegex(@"stream\r?\n(.*?)\r?\nendstream", RegexOptions.Singleline)]
    private static partial Regex StreamBody();
}

/// <summary>One report tab on the side-by-side page: file names relative to the page, null when that file was not produced.</summary>
public sealed record SideBySideReport(
    string Name, string? BaselineHtml, string? CloneHtml, string? BaselinePdf, string? ClonePdf,
    IReadOnlyList<(string Name, string Baseline, string Clone, bool Same)> Charts);

/// <summary>Builds a page that shows the baseline (Oracle) and the clone (Snowflake) next to each other.</summary>
public static class SideBySidePage
{
    public static string Build(string title, IEnumerable<SideBySideReport> reports)
    {
        var html = new StringBuilder();
        html.Append("<!doctype html>\n<html><head><meta charset=\"utf-8\"><title>").Append(Text(title)).Append("</title>\n<style>")
            .Append("body{font-family:Segoe UI,Arial,sans-serif;margin:16px}h2{margin-top:32px;border-top:2px solid #999;padding-top:12px}")
            .Append(".pair{display:flex;gap:8px;margin-bottom:12px}.pair>div{flex:1;min-width:0}")
            .Append("iframe{width:100%;height:75vh;border:1px solid #999}img{max-width:100%;border:1px solid #999}")
            .Append(".label{font-weight:600;margin:4px 0}.differs{color:#b00020}")
            .Append("</style></head><body>\n<h1>").Append(Text(title)).Append("</h1>\n");

        foreach (var report in reports)
        {
            html.Append("<h2>").Append(Text(report.Name)).Append("</h2>\n");
            Pair(html, "Report", Frame(report.BaselineHtml), Frame(report.CloneHtml), same: null);
            if (report.BaselinePdf is not null || report.ClonePdf is not null)
            {
                Pair(html, "PDF", Frame(report.BaselinePdf), Frame(report.ClonePdf), same: null);
            }

            foreach (var chart in report.Charts)
            {
                Pair(html, "Chart " + chart.Name, Image(chart.Baseline), Image(chart.Clone), chart.Same);
            }
        }

        return html.Append("</body></html>\n").ToString();
    }

    private static void Pair(StringBuilder html, string what, string baseline, string clone, bool? same)
    {
        var verdict = same switch { true => " (identical image)", false => " <span class=\"differs\">(image differs)</span>", null => string.Empty };
        html.Append("<div class=\"pair\"><div><div class=\"label\">").Append(Text(what)).Append(": baseline (Oracle)").Append(verdict).Append("</div>").Append(baseline)
            .Append("</div><div><div class=\"label\">").Append(Text(what)).Append(": clone (Snowflake)").Append(verdict).Append("</div>").Append(clone).Append("</div></div>\n");
    }

    private static string Frame(string? file) => file is null ? "<p>not available</p>" : $"<iframe src=\"{Link(file)}\"></iframe>";

    private static string Image(string file) => $"<img src=\"{Link(file)}\" alt=\"\">";

    private static string Text(string value) => WebUtility.HtmlEncode(value);

    /// <summary>A relative link with each path segment URL-encoded, then HTML-encoded for the attribute.</summary>
    private static string Link(string file) => WebUtility.HtmlEncode(string.Join("/", file.Split('/').Select(s => s == ".." ? s : Uri.EscapeDataString(s))));
}

/// <summary>One line of the index page: a compared pair, its verdict and where its side-by-side page is.</summary>
public sealed record IndexEntry(int SourceId, int CloneId, string SourceName, string TargetName, string Verdict, string Detail, string? Page);

/// <summary>Builds verify_html/index.html: every compared pair, worst first, linking to its side_by_side.html.</summary>
public static class IndexPage
{
    /// <summary>Most serious first: Error, Different, NotCompared, Review, Match.</summary>
    public static int Rank(string verdict) => verdict switch
    {
        "Error" => 0, "Different" => 1, "NotCompared" => 2, "Review" => 3, "Match" => 4, _ => 5,
    };

    public static string Build(string title, IEnumerable<IndexEntry> entries)
    {
        var list = entries.OrderBy(e => Rank(e.Verdict)).ThenBy(e => e.SourceName, StringComparer.Ordinal).ThenBy(e => e.SourceId).ToList();
        var html = new StringBuilder();
        html.Append("<!doctype html>\n<html><head><meta charset=\"utf-8\"><title>").Append(Text(title)).Append("</title>\n<style>")
            .Append("body{font-family:Segoe UI,Arial,sans-serif;margin:16px}table{border-collapse:collapse}td,th{border:1px solid #bbb;padding:4px 8px;text-align:left;vertical-align:top}")
            .Append(".Error,.Different{color:#b00020;font-weight:600}.NotCompared,.Review{color:#8a5a00}.Match{color:#1b5e20}")
            .Append("</style></head><body>\n<h1>").Append(Text(title)).Append("</h1>\n<p>")
            .Append(string.Join(", ", list.GroupBy(e => e.Verdict).OrderBy(g => Rank(g.Key)).Select(g => $"{g.Count()} {Text(g.Key)}")))
            .Append("</p>\n<table><tr><th>Verdict</th><th>Oracle document</th><th>Snowflake document</th><th>Detail</th><th></th></tr>\n");
        foreach (var e in list)
        {
            html.Append("<tr><td class=\"").Append(Text(e.Verdict)).Append("\">").Append(Text(e.Verdict)).Append("</td><td>")
                .Append(Text(Label(e.SourceName, e.SourceId))).Append("</td><td>").Append(Text(Label(e.TargetName, e.CloneId))).Append("</td><td>")
                .Append(Text(e.Detail)).Append("</td><td>")
                .Append(e.Page is null ? string.Empty : $"<a href=\"{Link(e.Page)}\">side by side</a>").Append("</td></tr>\n");
        }

        return html.Append("</table></body></html>\n").ToString();
    }

    private static string Label(string name, int id) => name.Length > 0 ? $"{name} ({id})" : id.ToString();

    private static string Text(string value) => WebUtility.HtmlEncode(value);

    private static string Link(string file) => WebUtility.HtmlEncode(string.Join("/", file.Split('/').Select(Uri.EscapeDataString)));
}
