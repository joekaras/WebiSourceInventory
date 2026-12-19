package webisourceinventory;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Console and CSV helpers shared by every command. */
public final class Cli {
    private static final String NEWLINE = System.lineSeparator();

    private Cli() {
    }

    /** Writes a CSV file with a UTF-8 byte order mark, so that Excel opens it with the right encoding. */
    public static void writeCsv(Path path, List<String> header, Iterable<List<String>> rows) {
        var text = new StringBuilder("\uFEFF");
        text.append(String.join(",", header)).append(NEWLINE);
        for (var row : rows) {
            appendRow(text, row);
        }

        try {
            Files.writeString(path, text, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** Appends one row, writing the header first if the file is new. Written per call so a crash loses nothing. */
    public static void appendCsvRow(Path path, List<String> header, List<String> row) {
        var isNew = !Files.exists(path);
        var text = new StringBuilder();
        if (isNew) {
            text.append('\uFEFF').append(String.join(",", header)).append(NEWLINE);
        }

        appendRow(text, row);
        try {
            Files.writeString(path, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** Reads a CSV written by this tool into one map per row, keyed by header name, in column order. */
    public static List<Map<String, String>> readCsv(Path path) {
        String text;
        try {
            text = Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }

        var records = parseDelimited(text, ',');
        var result = new ArrayList<Map<String, String>>();
        if (records.isEmpty()) {
            return result;
        }

        var header = records.get(0);
        for (var r : records.subList(1, records.size())) {
            if (r.size() <= 1 && r.get(0).isEmpty()) {
                continue;
            }

            var row = new LinkedHashMap<String, String>();
            for (var i = 0; i < header.size(); i++) {
                row.put(header.get(i), i < r.size() ? unguard(r.get(i)) : "");
            }

            result.add(row);
        }

        return result;
    }

    /** A report or provider name made safe for a file name: anything but a letter or digit becomes an underscore. */
    public static String safeFileName(String name) {
        var sb = new StringBuilder(name.length());
        for (var i = 0; i < name.length(); i++) {
            var ch = name.charAt(i);
            sb.append(Character.isLetterOrDigit(ch) ? ch : '_');
        }

        return sb.toString();
    }

    /** The password from BO_PASSWORD, otherwise prompted for with masked input. Never a command-line argument. */
    public static String password() {
        var fromEnvironment = System.getenv("BO_PASSWORD");
        return fromEnvironment != null ? fromEnvironment : promptPassword();
    }

    public static String promptPassword() {
        Console console = System.console();
        if (console != null) {
            var chars = console.readPassword("Password: ");
            return chars == null ? "" : new String(chars);
        }

        // No terminal (input is redirected): read one line, unmasked, because there is no way to mask it.
        System.err.print("Password: ");
        try {
            var line = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine();
            return line == null ? "" : line;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static boolean isFormulaLead(char c) {
        return c == '=' || c == '+' || c == '-' || c == '@';
    }

    private static void appendRow(StringBuilder text, List<String> row) {
        for (var i = 0; i < row.size(); i++) {
            if (i > 0) {
                text.append(',');
            }

            text.append(escape(row.get(i)));
        }

        text.append(NEWLINE);
    }

    private static String escape(String value) {
        if (value == null) {
            value = "";
        }

        // Neutralise spreadsheet formula injection from document/object names, then quote.
        if (!value.isEmpty() && isFormulaLead(value.charAt(0))) {
            value = "'" + value;
        }

        var needsQuotes = value.indexOf(',') >= 0 || value.indexOf('"') >= 0 || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0;
        return needsQuotes ? "\"" + value.replace("\"", "\"\"") + "\"" : value;
    }

    /** Reverses the formula-injection guard added by {@link #escape}. */
    private static String unguard(String value) {
        return value.length() > 1 && value.charAt(0) == '\'' && isFormulaLead(value.charAt(1)) ? value.substring(1) : value;
    }

    /** Parses quoted, delimiter-separated text into records. Quoted fields may contain the delimiter and newlines. */
    public static List<List<String>> parseDelimited(String text, char delimiter) {
        var records = new ArrayList<List<String>>();
        var record = new ArrayList<String>();
        var field = new StringBuilder();
        var quoted = false;
        var start = 0;
        while (start < text.length() && text.charAt(start) == '\uFEFF') {
            start++;
        }

        for (var i = start; i < text.length(); i++) {
            var c = text.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    field.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    field.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == delimiter) {
                record.add(field.toString());
                field.setLength(0);
            } else if (c == '\n') {
                record.add(field.toString());
                field.setLength(0);
                records.add(record);
                record = new ArrayList<>();
            } else if (c != '\r') {
                field.append(c);
            }
        }

        if (field.length() > 0 || !record.isEmpty()) {
            record.add(field.toString());
            records.add(record);
        }

        return records;
    }
}
