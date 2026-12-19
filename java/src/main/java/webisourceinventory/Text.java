package webisourceinventory;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Small string helpers that behave like the .NET methods the C# version of this tool uses. */
public final class Text {
    private Text() {
    }

    /** True for any Unicode white space, including the no-break space (as .NET's char.IsWhiteSpace). */
    public static boolean isWhiteSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    /** Removes leading and trailing white space of any kind. */
    public static String trim(String s) {
        var start = 0;
        var end = s.length();
        while (start < end && isWhiteSpace(s.charAt(start))) {
            start++;
        }

        while (end > start && isWhiteSpace(s.charAt(end - 1))) {
            end--;
        }

        return s.substring(start, end);
    }

    /** Removes trailing white space of any kind. */
    public static String trimEnd(String s) {
        var end = s.length();
        while (end > 0 && isWhiteSpace(s.charAt(end - 1))) {
            end--;
        }

        return s.substring(0, end);
    }

    /** Removes trailing occurrences of one character, for example only spaces (the CHAR padding). */
    public static String trimEnd(String s, char c) {
        var end = s.length();
        while (end > 0 && s.charAt(end - 1) == c) {
            end--;
        }

        return s.substring(0, end);
    }

    public static boolean isNullOrWhiteSpace(String s) {
        return s == null || trim(s).isEmpty();
    }

    /** The text cut to a length, with "..." when it was longer. */
    public static String clip(String text, int length) {
        return text.length() > length ? text.substring(0, length) + "..." : text;
    }

    /** HTML-encodes &lt; &gt; &amp; " and ', the characters that matter in text and attribute values. */
    public static String htmlEncode(String value) {
        var sb = new StringBuilder(value.length());
        for (var i = 0; i < value.length(); i++) {
            var c = value.charAt(i);
            switch (c) {
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '&' -> sb.append("&amp;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }

        return sb.toString();
    }

    private static final Pattern ENTITY = Pattern.compile("&(#[0-9]+|#[xX][0-9a-fA-F]+|[A-Za-z][A-Za-z0-9]*);");

    private static final Map<String, String> NAMED_ENTITIES = Map.ofEntries(
            Map.entry("amp", "&"), Map.entry("lt", "<"), Map.entry("gt", ">"), Map.entry("quot", "\""), Map.entry("apos", "'"),
            Map.entry("nbsp", "\u00A0"), Map.entry("copy", "\u00A9"), Map.entry("reg", "\u00AE"), Map.entry("euro", "\u20AC"),
            Map.entry("pound", "\u00A3"), Map.entry("yen", "\u00A5"), Map.entry("cent", "\u00A2"), Map.entry("deg", "\u00B0"),
            Map.entry("ndash", "\u2013"), Map.entry("mdash", "\u2014"), Map.entry("hellip", "\u2026"), Map.entry("laquo", "\u00AB"),
            Map.entry("raquo", "\u00BB"), Map.entry("lsquo", "\u2018"), Map.entry("rsquo", "\u2019"), Map.entry("ldquo", "\u201C"),
            Map.entry("rdquo", "\u201D"), Map.entry("middot", "\u00B7"), Map.entry("times", "\u00D7"), Map.entry("divide", "\u00F7"),
            Map.entry("plusmn", "\u00B1"), Map.entry("sect", "\u00A7"), Map.entry("para", "\u00B6"), Map.entry("trade", "\u2122"));

    /** Decodes numeric character references and the common named entities. Unknown entities are left as written. */
    public static String htmlDecode(String value) {
        if (value.indexOf('&') < 0) {
            return value;
        }

        Matcher m = ENTITY.matcher(value);
        var sb = new StringBuilder();
        while (m.find()) {
            var name = m.group(1);
            String replacement;
            try {
                if (name.startsWith("#x") || name.startsWith("#X")) {
                    replacement = new String(Character.toChars(Integer.parseInt(name.substring(2), 16)));
                } else if (name.startsWith("#")) {
                    replacement = new String(Character.toChars(Integer.parseInt(name.substring(1))));
                } else {
                    replacement = NAMED_ENTITIES.getOrDefault(name, m.group());
                }
            } catch (IllegalArgumentException ex) {
                replacement = m.group();
            }

            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }

        m.appendTail(sb);
        return sb.toString();
    }

    /** Percent-encodes everything but the RFC 3986 unreserved characters, as .NET's Uri.EscapeDataString. */
    public static String escapeDataString(String value) {
        var sb = new StringBuilder();
        for (var b : value.getBytes(StandardCharsets.UTF_8)) {
            var c = (char) (b & 0xff);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == '~') {
                sb.append(c);
            } else {
                sb.append('%').append(Character.toUpperCase(Character.forDigit((b >> 4) & 0xf, 16)))
                        .append(Character.toUpperCase(Character.forDigit(b & 0xf, 16)));
            }
        }

        return sb.toString();
    }
}
