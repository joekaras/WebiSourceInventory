package webisourceinventory;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits a WebI formula into tokens. It is lossless: joining every token's text gives back the
 * formula exactly, so a caller can change one token and rebuild the rest untouched.
 *
 * <p>It does not parse: it has no notion of precedence or of which arguments belong to which function.
 * Callers that need that walk the tokens themselves (see {@link FormulaScanner}).
 *
 * <p>Assumptions that are not confirmed against WebI: a quote inside a literal is written as a doubled
 * quote (""); formulas may contain // and /* *&#47; comments; an object name cannot contain ].
 */
public final class WebiFormulaTokenizer {
    private WebiFormulaTokenizer() {
    }

    public enum Kind {
        /** A complete double-quoted literal, quotes included. */
        String,

        /** A literal with no closing quote. It runs to the end of the formula. */
        UnterminatedString,

        /** An object or variable reference: [...] with its brackets. */
        ObjectRef,

        /** =, &lt;&gt;, &lt;, &gt;, &lt;=, &gt;=. The formula's leading = has this kind too. */
        Comparison,

        Plus,
        OpenParen,
        CloseParen,

        /** The argument separator, ;. */
        Separator,

        /** A function name, operator word or keyword: letters, digits and underscores, not starting with a digit. */
        Identifier,

        Number,
        Whitespace,

        /** // to end of line, or /* ... *&#47;. */
        Comment,

        /** Any other single character. */
        Other,
    }

    /** One token. Start is its offset in the formula; text is its exact source text. */
    public record Token(Kind kind, int start, String text) {
        /** True for whitespace and comments, which carry no meaning. */
        public boolean isTrivia() {
            return kind == Kind.Whitespace || kind == Kind.Comment;
        }

        /** For a {@link Kind#String}: the text between the quotes, with doubled quotes left as written. */
        public String stringContent() {
            return kind == Kind.String ? text.substring(1, text.length() - 1) : "";
        }
    }

    public static List<Token> tokenize(String formula) {
        var tokens = new ArrayList<Token>();
        if (formula == null || formula.isEmpty()) {
            return tokens;
        }

        var i = 0;
        while (i < formula.length()) {
            var start = i;
            var ch = formula.charAt(i);
            Kind kind;

            if (Text.isWhiteSpace(ch)) {
                while (i < formula.length() && Text.isWhiteSpace(formula.charAt(i))) {
                    i++;
                }

                kind = Kind.Whitespace;
            } else if (ch == '/' && i + 1 < formula.length() && formula.charAt(i + 1) == '/') {
                while (i < formula.length() && formula.charAt(i) != '\n') {
                    i++;
                }

                kind = Kind.Comment;
            } else if (ch == '/' && i + 1 < formula.length() && formula.charAt(i + 1) == '*') {
                var end = formula.indexOf("*/", i + 2);
                i = end < 0 ? formula.length() : end + 2;
                kind = Kind.Comment;
            } else if (ch == '"') {
                kind = Kind.UnterminatedString;
                i++;
                while (i < formula.length()) {
                    if (formula.charAt(i) != '"') {
                        i++;
                    } else if (i + 1 < formula.length() && formula.charAt(i + 1) == '"') {
                        i += 2; // Doubled quote: an escaped quote inside the literal.
                    } else {
                        i++;
                        kind = Kind.String;
                        break;
                    }
                }
            } else if (ch == '[') {
                var end = formula.indexOf(']', i + 1);
                i = end < 0 ? formula.length() : end + 1;
                kind = Kind.ObjectRef;
            } else if (ch == '<' || ch == '>' || ch == '=') {
                i++;
                if (i < formula.length() && (formula.charAt(i) == '=' || (ch == '<' && formula.charAt(i) == '>'))) {
                    i++;
                }

                kind = Kind.Comparison;
            } else if (Character.isDigit(ch)) {
                while (i < formula.length() && (Character.isDigit(formula.charAt(i)) || formula.charAt(i) == '.')) {
                    i++;
                }

                kind = Kind.Number;
            } else if (Character.isLetter(ch) || ch == '_') {
                while (i < formula.length() && (Character.isLetterOrDigit(formula.charAt(i)) || formula.charAt(i) == '_')) {
                    i++;
                }

                kind = Kind.Identifier;
            } else {
                i++;
                kind = switch (ch) {
                    case '+' -> Kind.Plus;
                    case '(' -> Kind.OpenParen;
                    case ')' -> Kind.CloseParen;
                    case ';' -> Kind.Separator;
                    default -> Kind.Other;
                };
            }

            tokens.add(new Token(kind, start, formula.substring(start, i)));
        }

        return tokens;
    }

    /** The tokens without whitespace and comments. */
    public static List<Token> significant(String formula) {
        return tokenize(formula).stream().filter(t -> !t.isTrivia()).toList();
    }
}
