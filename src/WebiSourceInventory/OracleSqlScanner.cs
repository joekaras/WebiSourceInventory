using System.Text;
using System.Text.RegularExpressions;

namespace WebiSourceInventory;

/// <summary>
/// One piece of Oracle syntax found in a SQL statement.
/// Unsupported: Snowflake does not accept it as written. Otherwise it runs but may behave differently.
/// </summary>
public sealed record SqlHit(string Token, bool Unsupported, string Why);

/// <summary>
/// Looks for Oracle syntax in SQL that is meant to run on Snowflake. Pattern matching only, not a parser:
/// a hit is a prompt to read the statement, and a clean result does not prove the statement is valid.
/// Comments and the contents of string literals are ignored.
/// </summary>
public static partial class OracleSqlScanner
{
    public static List<SqlHit> Scan(string sql)
    {
        var (code, hasEmptyLiteral) = Strip(sql);
        var hits = new List<SqlHit>();
        void Add(bool found, string token, bool unsupported, string why)
        {
            if (found)
            {
                hits.Add(new SqlHit(token, unsupported, why));
            }
        }

        // Not accepted by Snowflake as written.
        Add(RowNum().IsMatch(code), "ROWNUM", true, "no equivalent; use ROW_NUMBER() or LIMIT");
        Add(RowId().IsMatch(code), "ROWID", true, "no equivalent");
        Add(BareSysdate().IsMatch(code), "SYSDATE", true, "Snowflake needs SYSDATE() with parentheses and returns a UTC timestamp, not a local date");
        Add(BareSystimestamp().IsMatch(code), "SYSTIMESTAMP", true, "Snowflake needs SYSTIMESTAMP() with parentheses");
        Add(OraclePackage().IsMatch(code), "DBMS_/UTL_ package", true, "Oracle package");
        Add(SessionFunction().IsMatch(code), "SYS_CONTEXT/USERENV", true, "Oracle session function");
        Add(OracleOnlyFunction().IsMatch(code), "WM_CONCAT/LENGTHB/SUBSTRB/INSTRB/NLSSORT", true, "Oracle-only function");
        Add(DatabaseLink().IsMatch(code), "@dblink", true, "database links do not exist");

        // Accepted, but the result can differ.
        Add(Concatenation().IsMatch(code), "||", false, "a NULL operand makes the whole result NULL; Oracle treats it as empty");
        Add(hasEmptyLiteral, "''", false, "Oracle treats an empty string as NULL; Snowflake does not");
        Add(OuterJoinMarker().IsMatch(code), "(+)", false, "accepted only with restrictions; an ANSI join is safer");
        Add(ConnectBy().IsMatch(code), "CONNECT BY", false, "supported with differences; check the result");
        Add(FormatFunction().IsMatch(code), "TO_CHAR/TO_DATE/TO_NUMBER/TO_TIMESTAMP", false, "check the format model; not every Oracle format element exists");
        return hits;
    }

    /// <summary>Hits as one line of text, for example "ROWNUM (no equivalent...); || (...)".</summary>
    public static string Describe(IEnumerable<SqlHit> hits) => string.Join("; ", hits.Select(h => $"{h.Token} ({h.Why})"));

    /// <summary>
    /// Removes comments and blanks out string literals so that their contents cannot match a pattern.
    /// Also reports whether any literal was the empty string.
    /// </summary>
    private static (string Code, bool HasEmptyLiteral) Strip(string sql)
    {
        var code = new StringBuilder(sql.Length);
        var hasEmptyLiteral = false;
        for (var i = 0; i < sql.Length; i++)
        {
            var c = sql[i];
            if (c == '-' && i + 1 < sql.Length && sql[i + 1] == '-')
            {
                while (i < sql.Length && sql[i] != '\n') { i++; }
                code.Append('\n');
            }
            else if (c == '/' && i + 1 < sql.Length && sql[i + 1] == '*')
            {
                var end = sql.IndexOf("*/", i + 2, StringComparison.Ordinal);
                i = end < 0 ? sql.Length : end + 1;
                code.Append(' ');
            }
            else if (c == '\'')
            {
                var length = 0;
                for (i++; i < sql.Length; i++)
                {
                    if (sql[i] != '\'') { length++; }
                    else if (i + 1 < sql.Length && sql[i + 1] == '\'') { length++; i++; } // A doubled quote is one quote character.
                    else { break; }
                }

                hasEmptyLiteral |= length == 0;
                code.Append("'S'");
            }
            else
            {
                code.Append(c);
            }
        }

        return (code.ToString(), hasEmptyLiteral);
    }

    [GeneratedRegex(@"\bROWNUM\b", RegexOptions.IgnoreCase)]
    private static partial Regex RowNum();

    [GeneratedRegex(@"\bROWID\b", RegexOptions.IgnoreCase)]
    private static partial Regex RowId();

    [GeneratedRegex(@"\bSYSDATE\b(?!\s*\()", RegexOptions.IgnoreCase)]
    private static partial Regex BareSysdate();

    [GeneratedRegex(@"\bSYSTIMESTAMP\b(?!\s*\()", RegexOptions.IgnoreCase)]
    private static partial Regex BareSystimestamp();

    [GeneratedRegex(@"\b(DBMS|UTL)_\w+\s*\.", RegexOptions.IgnoreCase)]
    private static partial Regex OraclePackage();

    [GeneratedRegex(@"\b(SYS_CONTEXT|USERENV)\s*\(", RegexOptions.IgnoreCase)]
    private static partial Regex SessionFunction();

    [GeneratedRegex(@"\b(WM_CONCAT|LENGTHB|SUBSTRB|INSTRB|NLSSORT)\s*\(", RegexOptions.IgnoreCase)]
    private static partial Regex OracleOnlyFunction();

    // table@link, but not a Web Intelligence function such as @Prompt(...) or @Variable(...).
    [GeneratedRegex(@"(?<=[\w""])@(?!\w+\s*\()[A-Za-z_]\w*")]
    private static partial Regex DatabaseLink();

    [GeneratedRegex(@"\|\|")]
    private static partial Regex Concatenation();

    [GeneratedRegex(@"\(\s*\+\s*\)")]
    private static partial Regex OuterJoinMarker();

    [GeneratedRegex(@"\bCONNECT\s+BY\b", RegexOptions.IgnoreCase)]
    private static partial Regex ConnectBy();

    [GeneratedRegex(@"\b(TO_CHAR|TO_DATE|TO_NUMBER|TO_TIMESTAMP)\s*\(", RegexOptions.IgnoreCase)]
    private static partial Regex FormatFunction();
}
