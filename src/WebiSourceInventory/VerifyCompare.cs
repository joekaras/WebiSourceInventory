using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;

namespace WebiSourceInventory;

/// <summary>Result of comparing one data provider flow between the baseline and the clone.</summary>
/// <param name="Result">Identical, PaddingOnly, FormatOnly or Different.</param>
public sealed record FlowComparison(string Result, int BaselineRows, int CloneRows, int OnlyInBaseline, int OnlyInClone, string Sample);

/// <summary>
/// Compares two flows as unordered sets of rows, because Oracle and Snowflake need not return rows
/// in the same order. Three levels are tried, from strict to lenient:
/// exact; ignoring trailing spaces (the CHAR padding difference); also ignoring number formatting.
/// </summary>
public static class FlowComparer
{
    private const int SampleRowLimit = 200_000;

    public static FlowComparison Compare(string baselineCsv, string cloneCsv)
    {
        var baseline = Cli.ParseDelimited(baselineCsv, ';');
        var clone = Cli.ParseDelimited(cloneCsv, ';');
        var baselineRows = Math.Max(0, baseline.Count - 1); // First record is the header.
        var cloneRows = Math.Max(0, clone.Count - 1);

        if (baseline.Count > 0 && clone.Count > 0 && !baseline[0].SequenceEqual(clone[0]))
        {
            return new FlowComparison("Different", baselineRows, cloneRows, 0, 0,
                $"columns differ. Baseline: {string.Join(";", baseline[0])} Clone: {string.Join(";", clone[0])}");
        }

        foreach (var (level, result) in new[] { (0, "Identical"), (1, "PaddingOnly"), (2, "FormatOnly") })
        {
            if (baselineRows == cloneRows && Digest(baseline, level) == Digest(clone, level))
            {
                return new FlowComparison(result, baselineRows, cloneRows, 0, 0, string.Empty);
            }
        }

        // Different even at the most lenient level. Count and sample the rows that have no partner.
        if (baselineRows > SampleRowLimit || cloneRows > SampleRowLimit)
        {
            return new FlowComparison("Different", baselineRows, cloneRows, -1, -1, "too many rows to sample");
        }

        var counts = new Dictionary<string, int>();
        foreach (var row in baseline.Skip(1))
        {
            var key = Key(row, 2);
            counts[key] = counts.GetValueOrDefault(key) + 1;
        }

        foreach (var row in clone.Skip(1))
        {
            var key = Key(row, 2);
            counts[key] = counts.GetValueOrDefault(key) - 1;
        }

        var onlyBaseline = counts.Values.Where(v => v > 0).Sum();
        var onlyClone = -counts.Values.Where(v => v < 0).Sum();
        var sample = counts.Where(kv => kv.Value != 0).Select(kv => (kv.Value > 0 ? "baseline only: " : "clone only: ") + kv.Key.Replace('\u001f', ';')).FirstOrDefault() ?? string.Empty;
        return new FlowComparison("Different", baselineRows, cloneRows, onlyBaseline, onlyClone, sample.Length > 200 ? sample[..200] + "..." : sample);
    }

    /// <summary>Order-independent digest of all data rows: the sum of each row's hash.</summary>
    private static UInt128 Digest(List<List<string>> records, int level)
    {
        UInt128 sum = 0;
        foreach (var row in records.Skip(1))
        {
            var hash = SHA256.HashData(Encoding.UTF8.GetBytes(Key(row, level)));
            sum += new UInt128(BitConverter.ToUInt64(hash, 0), BitConverter.ToUInt64(hash, 8));
        }

        return sum;
    }

    private static string Key(List<string> row, int level) => string.Join('\u001f', row.Select(cell => Normalise(cell, level)));

    private static string Normalise(string cell, int level)
    {
        if (level == 0)
        {
            return cell;
        }

        cell = cell.TrimEnd(' ');
        return level == 2 && decimal.TryParse(cell, NumberStyles.Float, CultureInfo.InvariantCulture, out var number)
            ? number.ToString("G29", CultureInfo.InvariantCulture)
            : cell;
    }
}

/// <summary>
/// Counts how often each colour is used in a rendered HTML report: inline style attributes, plus
/// class attributes expanded through the page's own CSS rules. The counts do not depend on the
/// generated class names, so two exports of the same report can be compared.
/// </summary>
public static partial class ColourHistogram
{
    public static Dictionary<string, int> Count(string html)
    {
        var histogram = new Dictionary<string, int>();
        void Add(string colour, int n = 1) => histogram[colour] = histogram.GetValueOrDefault(colour) + n;

        // CSS class -> colours it sets.
        var classColours = new Dictionary<string, List<string>>();
        foreach (Match block in StyleBlock().Matches(html))
        {
            foreach (Match rule in CssRule().Matches(block.Groups[1].Value))
            {
                var colours = Colours(rule.Groups[2].Value);
                if (colours.Count == 0)
                {
                    continue;
                }

                foreach (Match cls in CssClass().Matches(rule.Groups[1].Value))
                {
                    if (!classColours.TryGetValue(cls.Groups[1].Value, out var list))
                    {
                        classColours[cls.Groups[1].Value] = list = [];
                    }

                    list.AddRange(colours);
                }
            }
        }

        var body = StyleBlock().Replace(html, string.Empty);
        foreach (Match attribute in ClassAttribute().Matches(body))
        {
            foreach (var name in attribute.Groups[2].Value.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries))
            {
                if (classColours.TryGetValue(name, out var colours))
                {
                    colours.ForEach(c => Add(c));
                }
            }
        }

        foreach (Match attribute in StyleAttribute().Matches(body))
        {
            Colours(attribute.Groups[2].Value).ForEach(c => Add(c));
        }

        return histogram;
    }

    /// <summary>Visible text of the page with tags, scripts and styles removed and whitespace collapsed.</summary>
    public static string VisibleText(string html)
    {
        var text = ScriptOrStyle().Replace(html, " ");
        text = Tag().Replace(text, " ");
        return Whitespace().Replace(System.Net.WebUtility.HtmlDecode(text), " ").Trim();
    }

    private static List<string> Colours(string css) =>
        ColourToken().Matches(css).Select(m => Whitespace().Replace(m.Value, string.Empty).ToLowerInvariant()).ToList();

    [GeneratedRegex(@"<style\b[^>]*>(.*?)</style>", RegexOptions.IgnoreCase | RegexOptions.Singleline)]
    private static partial Regex StyleBlock();

    [GeneratedRegex(@"([^{}]+)\{([^{}]*)\}")]
    private static partial Regex CssRule();

    [GeneratedRegex(@"\.([A-Za-z_][\w-]*)")]
    private static partial Regex CssClass();

    [GeneratedRegex(@"\bclass\s*=\s*([""'])(.*?)\1", RegexOptions.IgnoreCase | RegexOptions.Singleline)]
    private static partial Regex ClassAttribute();

    [GeneratedRegex(@"\bstyle\s*=\s*([""'])(.*?)\1", RegexOptions.IgnoreCase | RegexOptions.Singleline)]
    private static partial Regex StyleAttribute();

    [GeneratedRegex(@"#[0-9a-fA-F]{6}\b|#[0-9a-fA-F]{3}\b|rgba?\([^)]*\)", RegexOptions.IgnoreCase)]
    private static partial Regex ColourToken();

    [GeneratedRegex(@"<(script|style)\b[^>]*>.*?</\1>", RegexOptions.IgnoreCase | RegexOptions.Singleline)]
    private static partial Regex ScriptOrStyle();

    [GeneratedRegex(@"<[^>]+>")]
    private static partial Regex Tag();

    [GeneratedRegex(@"\s+")]
    private static partial Regex Whitespace();
}
