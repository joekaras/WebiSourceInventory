package webisourceinventory;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Looks for Oracle syntax in SQL that is meant to run on Snowflake. Pattern matching only, not a parser:
 * a hit is a prompt to read the statement, and a clean result does not prove the statement is valid.
 * Comments and the contents of string literals are ignored.
 */
public final class OracleSqlScanner {
    private OracleSqlScanner() {
    }

    /**
     * One piece of Oracle syntax found in a SQL statement.
     * Unsupported: Snowflake does not accept it as written. Otherwise it runs but may behave differently.
     */
    public record SqlHit(String token, boolean unsupported, String why) {
    }

    private static final int CI = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS;

    private static final Pattern ROW_NUM = Pattern.compile("\\bROWNUM\\b", CI);
    private static final Pattern ROW_ID = Pattern.compile("\\bROWID\\b", CI);
    private static final Pattern BARE_SYSDATE = Pattern.compile("\\bSYSDATE\\b(?!\\s*\\()", CI);
    private static final Pattern BARE_SYSTIMESTAMP = Pattern.compile("\\bSYSTIMESTAMP\\b(?!\\s*\\()", CI);
    private static final Pattern ORACLE_PACKAGE = Pattern.compile("\\b(DBMS|UTL)_\\w+\\s*\\.", CI);
    private static final Pattern SESSION_FUNCTION = Pattern.compile("\\b(SYS_CONTEXT|USERENV)\\s*\\(", CI);
    private static final Pattern ORACLE_ONLY_FUNCTION = Pattern.compile("\\b(WM_CONCAT|LENGTHB|SUBSTRB|INSTRB|NLSSORT)\\s*\\(", CI);

    // table@link, but not a Web Intelligence function such as @Prompt(...) or @Variable(...).
    private static final Pattern DATABASE_LINK = Pattern.compile("(?<=[\\w\"])@(?!\\w+\\s*\\()[A-Za-z_]\\w*", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern CONCATENATION = Pattern.compile("\\|\\|");
    private static final Pattern OUTER_JOIN_MARKER = Pattern.compile("\\(\\s*\\+\\s*\\)");
    private static final Pattern CONNECT_BY = Pattern.compile("\\bCONNECT\\s+BY\\b", CI);
    private static final Pattern FORMAT_FUNCTION = Pattern.compile("\\b(TO_CHAR|TO_DATE|TO_NUMBER|TO_TIMESTAMP)\\s*\\(", CI);

    public static List<SqlHit> scan(String sql) {
        var stripped = strip(sql);
        var code = stripped.code;
        var hits = new ArrayList<SqlHit>();

        // Not accepted by Snowflake as written.
        add(hits, ROW_NUM.matcher(code).find(), "ROWNUM", true, "no equivalent; use ROW_NUMBER() or LIMIT");
        add(hits, ROW_ID.matcher(code).find(), "ROWID", true, "no equivalent");
        add(hits, BARE_SYSDATE.matcher(code).find(), "SYSDATE", true, "Snowflake needs SYSDATE() with parentheses and returns a UTC timestamp, not a local date");
        add(hits, BARE_SYSTIMESTAMP.matcher(code).find(), "SYSTIMESTAMP", true, "Snowflake needs SYSTIMESTAMP() with parentheses");
        add(hits, ORACLE_PACKAGE.matcher(code).find(), "DBMS_/UTL_ package", true, "Oracle package");
        add(hits, SESSION_FUNCTION.matcher(code).find(), "SYS_CONTEXT/USERENV", true, "Oracle session function");
        add(hits, ORACLE_ONLY_FUNCTION.matcher(code).find(), "WM_CONCAT/LENGTHB/SUBSTRB/INSTRB/NLSSORT", true, "Oracle-only function");
        add(hits, DATABASE_LINK.matcher(code).find(), "@dblink", true, "database links do not exist");

        // Accepted, but the result can differ.
        add(hits, CONCATENATION.matcher(code).find(), "||", false, "a NULL operand makes the whole result NULL; Oracle treats it as empty");
        add(hits, stripped.hasEmptyLiteral, "''", false, "Oracle treats an empty string as NULL; Snowflake does not");
        add(hits, OUTER_JOIN_MARKER.matcher(code).find(), "(+)", false, "accepted only with restrictions; an ANSI join is safer");
        add(hits, CONNECT_BY.matcher(code).find(), "CONNECT BY", false, "supported with differences; check the result");
        add(hits, FORMAT_FUNCTION.matcher(code).find(), "TO_CHAR/TO_DATE/TO_NUMBER/TO_TIMESTAMP", false, "check the format model; not every Oracle format element exists");
        return hits;
    }

    /** Hits as one line of text, for example "ROWNUM (no equivalent...); || (...)". */
    public static String describe(List<SqlHit> hits) {
        return hits.stream().map(h -> h.token() + " (" + h.why() + ")").collect(Collectors.joining("; "));
    }

    private static void add(List<SqlHit> hits, boolean found, String token, boolean unsupported, String why) {
        if (found) {
            hits.add(new SqlHit(token, unsupported, why));
        }
    }

    private record Stripped(String code, boolean hasEmptyLiteral) {
    }

    /**
     * Removes comments and blanks out string literals so that their contents cannot match a pattern.
     * Also reports whether any literal was the empty string.
     */
    private static Stripped strip(String sql) {
        var code = new StringBuilder(sql.length());
        var hasEmptyLiteral = false;
        for (var i = 0; i < sql.length(); i++) {
            var c = sql.charAt(i);
            if (c == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-') {
                while (i < sql.length() && sql.charAt(i) != '\n') {
                    i++;
                }

                code.append('\n');
            } else if (c == '/' && i + 1 < sql.length() && sql.charAt(i + 1) == '*') {
                var end = sql.indexOf("*/", i + 2);
                i = end < 0 ? sql.length() : end + 1;
                code.append(' ');
            } else if (c == '\'') {
                var length = 0;
                for (i++; i < sql.length(); i++) {
                    if (sql.charAt(i) != '\'') {
                        length++;
                    } else if (i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
                        length++;
                        i++; // A doubled quote is one quote character.
                    } else {
                        break;
                    }
                }

                hasEmptyLiteral |= length == 0;
                code.append("'S'");
            } else {
                code.append(c);
            }
        }

        return new Stripped(code.toString(), hasEmptyLiteral);
    }
}
