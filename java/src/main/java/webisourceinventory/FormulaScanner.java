package webisourceinventory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import webisourceinventory.WebiFormulaTokenizer.Kind;
import webisourceinventory.WebiFormulaTokenizer.Token;

/**
 * Finds the string literals in a WebI formula that are compared against and carry trailing spaces:
 * the literals whose match depends on CHAR padding. Built on {@link WebiFormulaTokenizer}.
 *
 * <p>The "compared literal" rule is the one a literal trimmer would use, so that what this tool flags
 * is what such a trimmer would rewrite. This class only reports; it never changes a formula.
 *
 * <p>A literal counts as compared when it is an operand of =, &lt;&gt;, &lt;, &gt;, &lt;=, &gt;= (the formula's
 * leading = is not a comparison) or a direct argument of InList, In or Between. A literal next to + is
 * concatenated text and never counts. Whitespace-only literals never count.
 */
public final class FormulaScanner {
    private FormulaScanner() {
    }

    /** The compared literals that have trailing spaces, without their quotes, in formula order. */
    public static List<String> paddedComparisonLiterals(String formula) {
        var found = new ArrayList<String>();
        var tokens = WebiFormulaTokenizer.significant(formula);
        var functions = new ArrayDeque<String>();
        for (var i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            if (token.kind() == Kind.OpenParen) {
                functions.push(i > 0 && tokens.get(i - 1).kind() == Kind.Identifier ? tokens.get(i - 1).text() : "");
                continue;
            }

            if (token.kind() == Kind.CloseParen) {
                if (!functions.isEmpty()) {
                    functions.pop();
                }

                continue;
            }

            if (token.kind() != Kind.String) {
                continue;
            }

            var content = token.stringContent();
            var trimmed = Text.trimEnd(content, ' ');
            if (trimmed.length() == content.length() || trimmed.isEmpty()) {
                continue;
            }

            if (isCompared(tokens, i, functions.isEmpty() ? "" : functions.peek())) {
                found.add(content);
            }
        }

        return found;
    }

    private static boolean isCompared(List<Token> tokens, int index, String enclosingFunction) {
        var previous = index > 0 ? tokens.get(index - 1).kind() : null;
        var next = index + 1 < tokens.size() ? tokens.get(index + 1).kind() : null;

        if (previous == Kind.Plus || next == Kind.Plus) {
            return false;
        }

        // A comparison at token 0 is the formula's leading "=", not a comparison.
        if ((previous == Kind.Comparison && index - 1 > 0) || next == Kind.Comparison) {
            return true;
        }

        var isListFunction = enclosingFunction.equalsIgnoreCase("InList")
                || enclosingFunction.equalsIgnoreCase("In")
                || enclosingFunction.equalsIgnoreCase("Between");

        return isListFunction
                && (previous == Kind.OpenParen || previous == Kind.Separator)
                && (next == Kind.CloseParen || next == Kind.Separator);
    }
}
