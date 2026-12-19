package webisourceinventory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Counts how often each colour is used in a rendered HTML report: inline style attributes, plus
 * class attributes expanded through the page's own CSS rules. The counts do not depend on the
 * generated class names, so two exports of the same report can be compared.
 */
public final class ColourHistogram {
    private static final int U = Pattern.UNICODE_CHARACTER_CLASS;
    private static final int IS = Pattern.CASE_INSENSITIVE | Pattern.DOTALL | U;

    private static final Pattern STYLE_BLOCK = Pattern.compile("<style\\b[^>]*>(.*?)</style>", IS);
    private static final Pattern CSS_RULE = Pattern.compile("([^{}]+)\\{([^{}]*)\\}", U);
    private static final Pattern CSS_CLASS = Pattern.compile("\\.([A-Za-z_][\\w-]*)", U);
    private static final Pattern CLASS_ATTRIBUTE = Pattern.compile("\\bclass\\s*=\\s*([\"'])(.*?)\\1", IS);
    private static final Pattern STYLE_ATTRIBUTE = Pattern.compile("\\bstyle\\s*=\\s*([\"'])(.*?)\\1", IS);
    private static final Pattern COLOUR_TOKEN = Pattern.compile("#[0-9a-fA-F]{6}\\b|#[0-9a-fA-F]{3}\\b|rgba?\\([^)]*\\)", Pattern.CASE_INSENSITIVE | U);
    private static final Pattern SCRIPT_OR_STYLE = Pattern.compile("<(script|style)\\b[^>]*>.*?</\\1>", IS);
    private static final Pattern TAG = Pattern.compile("<[^>]+>");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", U);

    private ColourHistogram() {
    }

    public static Map<String, Integer> count(String html) {
        var histogram = new HashMap<String, Integer>();

        // CSS class -> colours it sets.
        var classColours = new HashMap<String, List<String>>();
        var blocks = STYLE_BLOCK.matcher(html);
        while (blocks.find()) {
            var rules = CSS_RULE.matcher(blocks.group(1));
            while (rules.find()) {
                var colours = colours(rules.group(2));
                if (colours.isEmpty()) {
                    continue;
                }

                var classes = CSS_CLASS.matcher(rules.group(1));
                while (classes.find()) {
                    classColours.computeIfAbsent(classes.group(1), k -> new ArrayList<>()).addAll(colours);
                }
            }
        }

        var body = STYLE_BLOCK.matcher(html).replaceAll("");
        var classAttributes = CLASS_ATTRIBUTE.matcher(body);
        while (classAttributes.find()) {
            for (var name : Text.trim(classAttributes.group(2)).split("\\s+")) {
                var colours = classColours.get(name);
                if (colours != null) {
                    colours.forEach(c -> histogram.merge(c, 1, Integer::sum));
                }
            }
        }

        var styleAttributes = STYLE_ATTRIBUTE.matcher(body);
        while (styleAttributes.find()) {
            colours(styleAttributes.group(2)).forEach(c -> histogram.merge(c, 1, Integer::sum));
        }

        return histogram;
    }

    /** Visible text of the page with tags, scripts and styles removed and whitespace collapsed. */
    public static String visibleText(String html) {
        var text = SCRIPT_OR_STYLE.matcher(html).replaceAll(" ");
        text = TAG.matcher(text).replaceAll(" ");
        return Text.trim(WHITESPACE.matcher(Text.htmlDecode(text)).replaceAll(" "));
    }

    private static List<String> colours(String css) {
        var list = new ArrayList<String>();
        var m = COLOUR_TOKEN.matcher(css);
        while (m.find()) {
            list.add(WHITESPACE.matcher(m.group()).replaceAll("").toLowerCase(Locale.ROOT));
        }

        return list;
    }
}
