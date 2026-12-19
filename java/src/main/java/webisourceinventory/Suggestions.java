package webisourceinventory;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import webisourceinventory.Models.Finding;

/**
 * A short suggestion for how to fix each kind of difference between the Oracle and Snowflake versions of a
 * document. Advice for the report only: the tool never applies it. Pure: no I/O.
 */
public final class Suggestions {
    private Suggestions() {
    }

    /** The Snowflake way to write each piece of Oracle syntax that {@link OracleSqlScanner} reports, by token. */
    public static final Map<String, String> FOR_SQL_TOKEN;

    static {
        var map = new LinkedHashMap<String, String>();
        map.put("ROWNUM", "replace ROWNUM with LIMIT n, or ROW_NUMBER() OVER (ORDER BY ...) in a subquery");
        map.put("ROWID", "remove ROWID; use the table's key columns instead");
        map.put("SYSDATE", "use CURRENT_DATE (date) or CURRENT_TIMESTAMP (local time); Snowflake's SYSDATE() is UTC");
        map.put("SYSTIMESTAMP", "use CURRENT_TIMESTAMP()");
        map.put("DBMS_/UTL_ package", "replace the Oracle package call with Snowflake SQL or move the logic into the universe");
        map.put("SYS_CONTEXT/USERENV", "use CURRENT_USER(), CURRENT_ROLE() or CURRENT_SESSION(), or a BO variable such as @Variable('BOUSER')");
        map.put("WM_CONCAT/LENGTHB/SUBSTRB/INSTRB/NLSSORT", "use LISTAGG for WM_CONCAT, OCTET_LENGTH for LENGTHB, SUBSTR/POSITION for the byte versions, COLLATE for NLSSORT");
        map.put("@dblink", "remove the database link; query the table in the Snowflake database and schema where it now lives");
        map.put("||", "if a value can be NULL, use CONCAT_WS or wrap each operand in COALESCE(x, '') to keep Oracle's result");
        map.put("''", "compare with IS NULL as well as = '', or use NULLIF(x, '') so empty strings and NULLs behave as in Oracle");
        map.put("(+)", "rewrite as an ANSI LEFT/RIGHT OUTER JOIN");
        map.put("CONNECT BY", "check the result; a recursive WITH clause is the portable rewrite");
        map.put("TO_CHAR/TO_DATE/TO_NUMBER/TO_TIMESTAMP", "check each format model against Snowflake's (for example 'DD-MON-YY' works, 'J' and 'SSSSS' do not)");
        FOR_SQL_TOKEN = java.util.Collections.unmodifiableMap(map);
    }

    /** The suggestion for one finding from inspect. */
    public static String forFinding(Finding finding) {
        var detail = finding.detail();
        var area = finding.area();
        var severity = finding.severity();
        if (area.equals("Sql") || area.equals("FreeHandSql")) {
            var tokens = new ArrayList<String>();
            for (var t : FOR_SQL_TOKEN.entrySet()) {
                if (detail.contains(t.getKey() + " (")) {
                    tokens.add(t.getKey() + ": " + t.getValue());
                }
            }

            if (detail.startsWith("still on connection")) {
                tokens.add(0, "point this free-hand SQL at the Snowflake connection and rewrite it for Snowflake");
            } else if (detail.startsWith("custom (hand-edited) SQL")) {
                tokens.add(0, "compare it with the SQL the Snowflake universe generates (turn custom SQL off in a copy); keep custom SQL only if needed");
            }

            if (!tokens.isEmpty()) {
                return String.join("; ", tokens);
            }
        }

        switch (area) {
            case "Object":
                return detail.startsWith("in the original")
                        ? "the object is missing from the Snowflake universe or was renamed; add it to the universe or map the query to its new name"
                        : "the object's data type or qualification differs in the Snowflake universe; align the universe object (for example a CHAR/VARCHAR or NUMBER/FLOAT column) or adjust formulas that rely on the type";
            case "Variable":
                if (detail.contains("CHAR")) {
                    return "Oracle CHAR values were padded with spaces; wrap the object in Trim() or trim it in the Snowflake universe";
                }

                if (detail.contains("trailing spaces")) {
                    return "the literal has trailing spaces that matched Oracle CHAR padding; remove them or compare with Trim()";
                }

                if (detail.startsWith("in the original")) {
                    return "recreate the variable in the Snowflake version";
                }

                return "copy the original formula, or check why the type changed (usually an object whose data type changed)";
            case "Alerter":
                if (detail.contains("CHAR")) {
                    return "the condition compares a former CHAR value; use Trim() in the condition or trim in the universe";
                }

                if (detail.contains("no longer bound")) {
                    return "rebind the alerter condition to the object or variable in the Snowflake version";
                }

                if (severity.equals("Info")) {
                    return "";
                }

                return "recreate or correct the conditional formatting rule so it matches the original";
            case "Palette":
                return "reapply the custom palette in the Snowflake version";
            case "Report":
                return "the report tab is missing; copy it from the Oracle version";
            case "Element":
                return "recreate the block, chart or cell so it matches the original";
            case "Colour":
                return "reapply the original colours to this element";
            default:
                break;
        }

        if (severity.equals("Review") && detail.equals("same content, in a different order")) {
            return "usually harmless; check that sorts and section order look the same in side_by_side.html";
        }

        if (area.equals("Layout")) {
            return "compare the two files in inspect_layout with a diff tool and fix the block, sort, break or format that differs";
        }

        if (area.equals("Formula")) {
            return "copy the cell formula from the Oracle version, or check the object it uses";
        }

        if (severity.equals("High") || severity.equals("Review")) {
            return "compare the lines for this item in inspect_details.csv and make the Snowflake version match the original";
        }

        return "";
    }

    /** The suggestion for one provider's data comparison in verify (verify_data.csv). */
    public static String forData(String result, String sample) {
        return switch (result) {
            case "PaddingOnly" -> "values differ only by trailing spaces: Oracle CHAR columns are padded, Snowflake's are not; trim in the universe or ignore";
            case "FormatOnly" -> "values differ only in how they are written (number or date format, letter case); check the data types of those columns";
            case "Different" -> sample.startsWith("columns differ")
                    ? "the query returns different columns; compare the query panels and the universe objects"
                    : sample.startsWith("provider or flow count")
                    ? "a query is missing or split differently; compare the query panels"
                    : "rows differ: check that both databases were loaded from the same snapshot, then compare the SQL in inspect_sql for joins, filters and NULL handling";
            default -> "";
        };
    }

    /** The suggestion for one displayed value that differs (verify_cell_diffs.csv), from the two values. */
    public static String forCell(String kind, String baseline, String clone) {
        if (kind.equals("Order")) {
            return "same values in a different order: the sort differs; set an explicit sort on the block or the query";
        }

        if (kind.equals("BaselineOnly") || kind.equals("CloneOnly")) {
            return "row only on one side: check filters, joins and NULL handling in the SQL, and that the data matches";
        }

        if (Text.trimEnd(baseline).equals(Text.trimEnd(clone))) {
            return "trailing spaces only: former Oracle CHAR column; trim in the universe or with Trim()";
        }

        if (!Text.trim(baseline).isEmpty() && Text.trim(clone).isEmpty()) {
            return "empty in Snowflake: check NULL handling (Oracle treats '' as NULL) and the join";
        }

        if (baseline.equalsIgnoreCase(clone)) {
            return "letter case only: check the source data or an UPPER/LOWER in the SQL; Snowflake compares text case-sensitively";
        }

        var x = tryNumber(baseline);
        var y = tryNumber(clone);
        if (x != null && y != null) {
            var scale = Math.max(Math.abs(x), Math.abs(y));
            return scale > 0 && Math.abs(x - y) / scale < 1e-6
                    ? "rounding only: the column's precision differs (NUMBER(p,s) vs FLOAT); match the Snowflake column type or round in the object"
                    : "numbers differ: check aggregation, joins (duplicated rows) and NULL handling in the SQL";
        }

        var d1 = tryDate(baseline);
        var d2 = tryDate(clone);
        if (d1 != null && d2 != null) {
            var hours = Math.abs(Duration.between(d2, d1).toNanos() / 3_600_000_000_000d);
            var sameDayOtherTime = d1.toLocalDate().equals(d2.toLocalDate()) && !d1.toLocalTime().equals(d2.toLocalTime());
            var wholeHours = hours > 0 && hours <= 24 && Math.abs(hours - Math.rint(hours)) < 1e-9;
            return sameDayOtherTime || wholeHours
                    ? "time shifted: time zone difference (Oracle DATE vs Snowflake TIMESTAMP_LTZ/TZ or a UTC SYSDATE()); use TIMESTAMP_NTZ or set the session time zone"
                    : "dates differ: check the date column's type and any TO_DATE/TRUNC in the SQL";
        }

        return "values differ: open both versions in side_by_side.html and trace the column back to its object and SQL";
    }

    /** The suggestion for a row of verify_colours.csv. */
    public static String forColour(String check) {
        return switch (check) {
            case "ColourUse" -> "a colour is used a different number of times: usually an alerter whose condition now evaluates differently (check the data and CHAR padding), or formatting that was lost";
            case "Text" -> "the visible text differs; see the cell comparison for the values";
            case "Report" -> "the report tab is missing on one side";
            case "PromptAnswers" -> "the two refreshes used different prompt answers; answer the prompts the same way to compare like for like";
            default -> "";
        };
    }

    /** The suggestion for a chart that differs (verify_charts.csv). */
    public static final String FOR_CHART = "look at the two images in side_by_side.html; if the data matches, check the chart's colours, sort and axis format";

    /** The suggestion for a PDF page count that differs (verify_pdf.csv). */
    public static final String FOR_PDF = "more or fewer pages: more or fewer rows, wider values (padding, number format) or a changed page setup; compare the two PDFs";

    private static final Pattern NUMBER = Pattern.compile("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?");

    /** A number as .NET's double.TryParse reads it with the invariant culture, after removing thousands separators and a trailing %. */
    static Double tryNumber(String value) {
        var v = Text.trimEnd(Text.trim(value).replace(",", ""), '%');
        v = Text.trim(v);
        if (!NUMBER.matcher(v).matches()) {
            return null;
        }

        try {
            return Double.parseDouble(v);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static final List<DateTimeFormatter> DATE_TIMES = List.of(
            pattern("yyyy-MM-dd HH:mm[:ss][.SSS]"),
            pattern("yyyy-MM-dd'T'HH:mm[:ss][.SSS]"),
            pattern("yyyy/MM/dd HH:mm[:ss]"),
            pattern("M/d/yyyy H:mm[:ss]"),
            pattern("M/d/yyyy h:mm[:ss] a"),
            pattern("d MMM yyyy HH:mm[:ss]"),
            pattern("MMM d, yyyy h:mm[:ss] a"),
            pattern("MMMM d, yyyy h:mm[:ss] a"));

    private static final List<DateTimeFormatter> DATES = List.of(
            pattern("yyyy-MM-dd"),
            pattern("yyyy/MM/dd"),
            pattern("M/d/yyyy"),
            pattern("d MMM yyyy"),
            pattern("d MMMM yyyy"),
            pattern("MMM d, yyyy"),
            pattern("MMMM d, yyyy"),
            pattern("EEEE, MMMM d, yyyy"));

    private static DateTimeFormatter pattern(String p) {
        return new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(p).toFormatter(Locale.ROOT);
    }

    /**
     * A date or date-time in one of the common invariant forms (ISO, US month/day/year, "18 Dec 2026",
     * "December 18, 2026"). Narrower than .NET's DateTime.TryParse, which the C# version uses.
     */
    static LocalDateTime tryDate(String value) {
        var v = Text.trim(value);
        if (v.isEmpty()) {
            return null;
        }

        for (var f : DATE_TIMES) {
            try {
                TemporalAccessor t = f.parse(v);
                return LocalDateTime.of(LocalDate.from(t), java.time.LocalTime.from(t));
            } catch (DateTimeParseException ex) {
                // Try the next form.
            }
        }

        for (var f : DATES) {
            try {
                return LocalDate.from(f.parse(v)).atStartOfDay();
            } catch (DateTimeParseException ex) {
                // Try the next form.
            }
        }

        return null;
    }
}
