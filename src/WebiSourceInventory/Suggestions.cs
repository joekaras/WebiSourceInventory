using System.Globalization;

namespace WebiSourceInventory;

/// <summary>
/// A short suggestion for how to fix each kind of difference between the Oracle and Snowflake versions of a
/// document. Advice for the report only: the tool never applies it. Pure: no I/O.
/// </summary>
public static class Suggestions
{
    /// <summary>The Snowflake way to write each piece of Oracle syntax that <see cref="OracleSqlScanner"/> reports, by token.</summary>
    public static readonly IReadOnlyDictionary<string, string> ForSqlToken = new Dictionary<string, string>(StringComparer.Ordinal)
    {
        ["ROWNUM"] = "replace ROWNUM with LIMIT n, or ROW_NUMBER() OVER (ORDER BY ...) in a subquery",
        ["ROWID"] = "remove ROWID; use the table's key columns instead",
        ["SYSDATE"] = "use CURRENT_DATE (date) or CURRENT_TIMESTAMP (local time); Snowflake's SYSDATE() is UTC",
        ["SYSTIMESTAMP"] = "use CURRENT_TIMESTAMP()",
        ["DBMS_/UTL_ package"] = "replace the Oracle package call with Snowflake SQL or move the logic into the universe",
        ["SYS_CONTEXT/USERENV"] = "use CURRENT_USER(), CURRENT_ROLE() or CURRENT_SESSION(), or a BO variable such as @Variable('BOUSER')",
        ["WM_CONCAT/LENGTHB/SUBSTRB/INSTRB/NLSSORT"] = "use LISTAGG for WM_CONCAT, OCTET_LENGTH for LENGTHB, SUBSTR/POSITION for the byte versions, COLLATE for NLSSORT",
        ["@dblink"] = "remove the database link; query the table in the Snowflake database and schema where it now lives",
        ["||"] = "if a value can be NULL, use CONCAT_WS or wrap each operand in COALESCE(x, '') to keep Oracle's result",
        ["''"] = "compare with IS NULL as well as = '', or use NULLIF(x, '') so empty strings and NULLs behave as in Oracle",
        ["(+)"] = "rewrite as an ANSI LEFT/RIGHT OUTER JOIN",
        ["CONNECT BY"] = "check the result; a recursive WITH clause is the portable rewrite",
        ["TO_CHAR/TO_DATE/TO_NUMBER/TO_TIMESTAMP"] = "check each format model against Snowflake's (for example 'DD-MON-YY' works, 'J' and 'SSSSS' do not)",
    };

    /// <summary>The suggestion for one finding from inspect.</summary>
    public static string For(Finding finding)
    {
        var detail = finding.Detail;
        if (finding.Area is "Sql" or "FreeHandSql")
        {
            var tokens = ForSqlToken.Where(t => detail.Contains(t.Key + " (", StringComparison.Ordinal)).Select(t => $"{t.Key}: {t.Value}").ToList();
            if (detail.StartsWith("still on connection", StringComparison.Ordinal))
            {
                tokens.Insert(0, "point this free-hand SQL at the Snowflake connection and rewrite it for Snowflake");
            }
            else if (detail.StartsWith("custom (hand-edited) SQL", StringComparison.Ordinal))
            {
                tokens.Insert(0, "compare it with the SQL the Snowflake universe generates (turn custom SQL off in a copy); keep custom SQL only if needed");
            }

            if (tokens.Count > 0) { return string.Join("; ", tokens); }
        }

        return (finding.Area, finding.Severity) switch
        {
            ("Object", _) when detail.StartsWith("in the original", StringComparison.Ordinal) =>
                "the object is missing from the Snowflake universe or was renamed; add it to the universe or map the query to its new name",
            ("Object", _) => "the object's data type or qualification differs in the Snowflake universe; align the universe object (for example a CHAR/VARCHAR or NUMBER/FLOAT column) or adjust formulas that rely on the type",
            ("Variable", _) when detail.Contains("CHAR", StringComparison.Ordinal) =>
                "Oracle CHAR values were padded with spaces; wrap the object in Trim() or trim it in the Snowflake universe",
            ("Variable", _) when detail.Contains("trailing spaces", StringComparison.Ordinal) =>
                "the literal has trailing spaces that matched Oracle CHAR padding; remove them or compare with Trim()",
            ("Variable", _) when detail.StartsWith("in the original", StringComparison.Ordinal) => "recreate the variable in the Snowflake version",
            ("Variable", _) => "copy the original formula, or check why the type changed (usually an object whose data type changed)",
            ("Alerter", _) when detail.Contains("CHAR", StringComparison.Ordinal) =>
                "the condition compares a former CHAR value; use Trim() in the condition or trim in the universe",
            ("Alerter", _) when detail.Contains("no longer bound", StringComparison.Ordinal) =>
                "rebind the alerter condition to the object or variable in the Snowflake version",
            ("Alerter", "Info") => string.Empty,
            ("Alerter", _) => "recreate or correct the conditional formatting rule so it matches the original",
            ("Palette", _) => "reapply the custom palette in the Snowflake version",
            ("Report", _) => "the report tab is missing; copy it from the Oracle version",
            ("Element", _) => "recreate the block, chart or cell so it matches the original",
            ("Colour", _) => "reapply the original colours to this element",
            (_, "Review") when detail == "same content, in a different order" =>
                "usually harmless; check that sorts and section order look the same in side_by_side.html",
            ("Layout", _) => "compare the two files in inspect_layout with a diff tool and fix the block, sort, break or format that differs",
            ("Formula", _) => "copy the cell formula from the Oracle version, or check the object it uses",
            (_, "High" or "Review") => "compare the lines for this item in inspect_details.csv and make the Snowflake version match the original",
            _ => string.Empty,
        };
    }

    /// <summary>The suggestion for one provider's data comparison in verify (verify_data.csv).</summary>
    public static string ForData(string result, string sample) => result switch
    {
        "PaddingOnly" => "values differ only by trailing spaces: Oracle CHAR columns are padded, Snowflake's are not; trim in the universe or ignore",
        "FormatOnly" => "values differ only in how they are written (number or date format, letter case); check the data types of those columns",
        "Different" when sample.StartsWith("columns differ", StringComparison.Ordinal) =>
            "the query returns different columns; compare the query panels and the universe objects",
        "Different" when sample.StartsWith("provider or flow count", StringComparison.Ordinal) =>
            "a query is missing or split differently; compare the query panels",
        "Different" => "rows differ: check that both databases were loaded from the same snapshot, then compare the SQL in inspect_sql for joins, filters and NULL handling",
        _ => string.Empty,
    };

    /// <summary>The suggestion for one displayed value that differs (verify_cell_diffs.csv), from the two values.</summary>
    public static string ForCell(string kind, string baseline, string clone)
    {
        if (kind == "Order") { return "same values in a different order: the sort differs; set an explicit sort on the block or the query"; }
        if (kind is "BaselineOnly" or "CloneOnly") { return "row only on one side: check filters, joins and NULL handling in the SQL, and that the data matches"; }

        if (baseline.TrimEnd() == clone.TrimEnd()) { return "trailing spaces only: former Oracle CHAR column; trim in the universe or with Trim()"; }
        if (baseline.Trim().Length > 0 && clone.Trim().Length == 0) { return "empty in Snowflake: check NULL handling (Oracle treats '' as NULL) and the join"; }
        if (string.Equals(baseline, clone, StringComparison.OrdinalIgnoreCase)) { return "letter case only: check the source data or an UPPER/LOWER in the SQL; Snowflake compares text case-sensitively"; }

        if (TryNumber(baseline, out var x) && TryNumber(clone, out var y))
        {
            var scale = Math.Max(Math.Abs(x), Math.Abs(y));
            return scale > 0 && Math.Abs(x - y) / scale < 1e-6
                ? "rounding only: the column's precision differs (NUMBER(p,s) vs FLOAT); match the Snowflake column type or round in the object"
                : "numbers differ: check aggregation, joins (duplicated rows) and NULL handling in the SQL";
        }

        if (TryDate(baseline, out var d1) && TryDate(clone, out var d2))
        {
            var hours = Math.Abs((d1 - d2).TotalHours);
            return d1.Date == d2.Date && d1.TimeOfDay != d2.TimeOfDay || hours is > 0 and <= 24 && Math.Abs(hours - Math.Round(hours)) < 1e-9
                ? "time shifted: time zone difference (Oracle DATE vs Snowflake TIMESTAMP_LTZ/TZ or a UTC SYSDATE()); use TIMESTAMP_NTZ or set the session time zone"
                : "dates differ: check the date column's type and any TO_DATE/TRUNC in the SQL";
        }

        return "values differ: open both versions in side_by_side.html and trace the column back to its object and SQL";
    }

    /// <summary>The suggestion for a row of verify_colours.csv.</summary>
    public static string ForColour(string check) => check switch
    {
        "ColourUse" => "a colour is used a different number of times: usually an alerter whose condition now evaluates differently (check the data and CHAR padding), or formatting that was lost",
        "Text" => "the visible text differs; see the cell comparison for the values",
        "Report" => "the report tab is missing on one side",
        "PromptAnswers" => "the two refreshes used different prompt answers; answer the prompts the same way to compare like for like",
        _ => string.Empty,
    };

    /// <summary>The suggestion for a chart that differs (verify_charts.csv).</summary>
    public const string ForChart = "look at the two images in side_by_side.html; if the data matches, check the chart's colours, sort and axis format";

    /// <summary>The suggestion for a PDF page count that differs (verify_pdf.csv).</summary>
    public const string ForPdf = "more or fewer pages: more or fewer rows, wider values (padding, number format) or a changed page setup; compare the two PDFs";

    private static bool TryNumber(string value, out double number) =>
        double.TryParse(value.Trim().Replace(",", string.Empty, StringComparison.Ordinal).TrimEnd('%'), NumberStyles.Float, CultureInfo.InvariantCulture, out number);

    private static bool TryDate(string value, out DateTime date) =>
        DateTime.TryParse(value.Trim(), CultureInfo.InvariantCulture, DateTimeStyles.None, out date);
}
