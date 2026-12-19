using System.Text;

namespace WebiSourceInventory;

/// <summary>Console and CSV helpers shared by the inventory and clone commands.</summary>
public static class Cli
{
    public static void WriteCsv(string path, string[] header, IEnumerable<string[]> rows)
    {
        using var writer = new StreamWriter(path, append: false, new UTF8Encoding(encoderShouldEmitUTF8Identifier: true));
        writer.WriteLine(string.Join(",", header));
        foreach (var row in rows)
        {
            writer.WriteLine(string.Join(",", row.Select(Escape)));
        }
    }

    /// <summary>Appends one row, writing the header first if the file is new. Flushed per call so a crash loses nothing.</summary>
    public static void AppendCsvRow(string path, string[] header, string[] row)
    {
        var isNew = !File.Exists(path);
        using var writer = new StreamWriter(path, append: true, new UTF8Encoding(encoderShouldEmitUTF8Identifier: isNew));
        if (isNew)
        {
            writer.WriteLine(string.Join(",", header));
        }

        writer.WriteLine(string.Join(",", row.Select(Escape)));
    }

    /// <summary>Reads a CSV written by this tool into one dictionary per row, keyed by header name.</summary>
    public static List<Dictionary<string, string>> ReadCsv(string path)
    {
        var records = ParseDelimited(File.ReadAllText(path, Encoding.UTF8), ',');
        if (records.Count == 0)
        {
            return [];
        }

        var header = records[0];
        return records.Skip(1)
            .Where(r => r.Count > 1 || r[0].Length > 0)
            .Select(r => header.Select((name, i) => (name, value: i < r.Count ? Unguard(r[i]) : string.Empty))
                .ToDictionary(x => x.name, x => x.value))
            .ToList();
    }

    /// <summary>A report or provider name made safe for a file name: anything but a letter or digit becomes an underscore.</summary>
    public static string SafeFileName(string name) => string.Concat(name.Select(ch => char.IsLetterOrDigit(ch) ? ch : '_'));

    public static string PromptPassword()
    {
        Console.Error.Write("Password: ");
        var sb = new StringBuilder();
        while (true)
        {
            var key = Console.ReadKey(intercept: true);
            if (key.Key == ConsoleKey.Enter) { break; }
            if (key.Key == ConsoleKey.Backspace) { if (sb.Length > 0) { sb.Length--; } continue; }
            if (!char.IsControl(key.KeyChar)) { sb.Append(key.KeyChar); }
        }

        Console.Error.WriteLine();
        return sb.ToString();
    }

    private static bool IsFormulaLead(char c) => c is '=' or '+' or '-' or '@';

    private static string Escape(string value)
    {
        // Neutralise spreadsheet formula injection from document/object names, then quote.
        if (value.Length > 0 && IsFormulaLead(value[0]))
        {
            value = "'" + value;
        }

        return value.IndexOfAny([',', '"', '\r', '\n']) >= 0 ? "\"" + value.Replace("\"", "\"\"") + "\"" : value;
    }

    /// <summary>Reverses the formula-injection guard added by <see cref="Escape"/>.</summary>
    private static string Unguard(string value) =>
        value.Length > 1 && value[0] == '\'' && IsFormulaLead(value[1]) ? value[1..] : value;

    /// <summary>Parses quoted, delimiter-separated text into records. Quoted fields may contain the delimiter and newlines.</summary>
    public static List<List<string>> ParseDelimited(string text, char delimiter)
    {
        var records = new List<List<string>>();
        var record = new List<string>();
        var field = new StringBuilder();
        var quoted = false;
        text = text.TrimStart('﻿');

        for (var i = 0; i < text.Length; i++)
        {
            var c = text[i];
            if (quoted)
            {
                if (c == '"' && i + 1 < text.Length && text[i + 1] == '"') { field.Append('"'); i++; }
                else if (c == '"') { quoted = false; }
                else { field.Append(c); }
            }
            else if (c == '"') { quoted = true; }
            else if (c == delimiter) { record.Add(field.ToString()); field.Clear(); }
            else if (c == '\n')
            {
                record.Add(field.ToString()); field.Clear();
                records.Add(record); record = [];
            }
            else if (c != '\r') { field.Append(c); }
        }

        if (field.Length > 0 || record.Count > 0)
        {
            record.Add(field.ToString());
            records.Add(record);
        }

        return records;
    }
}
