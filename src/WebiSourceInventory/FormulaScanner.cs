namespace WebiSourceInventory;

/// <summary>
/// Finds the string literals in a WebI formula that are compared against and carry trailing spaces:
/// the literals whose match depends on CHAR padding. Built on <see cref="WebiFormulaTokenizer"/>.
///
/// The "compared literal" rule is the one a literal trimmer would use, so that what this tool flags
/// is what such a trimmer would rewrite. This class only reports; it never changes a formula.
///
/// A literal counts as compared when it is an operand of =, &lt;&gt;, &lt;, &gt;, &lt;=, &gt;= (the formula's
/// leading = is not a comparison) or a direct argument of InList, In or Between. A literal next to + is
/// concatenated text and never counts. Whitespace-only literals never count.
/// </summary>
public static class FormulaScanner
{
    /// <summary>The compared literals that have trailing spaces, without their quotes, in formula order.</summary>
    public static List<string> PaddedComparisonLiterals(string? formula)
    {
        var found = new List<string>();
        var tokens = WebiFormulaTokenizer.Significant(formula);
        var functions = new Stack<string>();
        for (var i = 0; i < tokens.Count; i++)
        {
            var token = tokens[i];
            if (token.Kind == FormulaTokenKind.OpenParen)
            {
                functions.Push(i > 0 && tokens[i - 1].Kind == FormulaTokenKind.Identifier ? tokens[i - 1].Text : string.Empty);
                continue;
            }

            if (token.Kind == FormulaTokenKind.CloseParen)
            {
                if (functions.Count > 0)
                {
                    functions.Pop();
                }

                continue;
            }

            if (token.Kind != FormulaTokenKind.String)
            {
                continue;
            }

            var content = token.StringContent;
            var trimmed = content.TrimEnd(' ');
            if (trimmed.Length == content.Length || trimmed.Length == 0)
            {
                continue;
            }

            if (IsCompared(tokens, i, functions.Count > 0 ? functions.Peek() : string.Empty))
            {
                found.Add(content);
            }
        }

        return found;
    }

    private static bool IsCompared(List<FormulaToken> tokens, int index, string enclosingFunction)
    {
        var previous = index > 0 ? tokens[index - 1].Kind : (FormulaTokenKind?)null;
        var next = index + 1 < tokens.Count ? tokens[index + 1].Kind : (FormulaTokenKind?)null;

        if (previous == FormulaTokenKind.Plus || next == FormulaTokenKind.Plus)
        {
            return false;
        }

        // A comparison at token 0 is the formula's leading "=", not a comparison.
        if ((previous == FormulaTokenKind.Comparison && index - 1 > 0) || next == FormulaTokenKind.Comparison)
        {
            return true;
        }

        var isListFunction = enclosingFunction.Equals("InList", StringComparison.OrdinalIgnoreCase)
            || enclosingFunction.Equals("In", StringComparison.OrdinalIgnoreCase)
            || enclosingFunction.Equals("Between", StringComparison.OrdinalIgnoreCase);

        return isListFunction
            && previous is FormulaTokenKind.OpenParen or FormulaTokenKind.Separator
            && next is FormulaTokenKind.CloseParen or FormulaTokenKind.Separator;
    }
}
