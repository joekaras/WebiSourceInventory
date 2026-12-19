namespace WebiSourceInventory;

public enum FormulaTokenKind
{
    /// <summary>A complete double-quoted literal, quotes included.</summary>
    String,

    /// <summary>A literal with no closing quote. It runs to the end of the formula.</summary>
    UnterminatedString,

    /// <summary>An object or variable reference: [...] with its brackets.</summary>
    ObjectRef,

    /// <summary>=, &lt;&gt;, &lt;, &gt;, &lt;=, &gt;=. The formula's leading = has this kind too.</summary>
    Comparison,

    Plus,
    OpenParen,
    CloseParen,

    /// <summary>The argument separator, ;.</summary>
    Separator,

    /// <summary>A function name, operator word or keyword: letters, digits and underscores, not starting with a digit.</summary>
    Identifier,

    Number,
    Whitespace,

    /// <summary>// to end of line, or /* ... */.</summary>
    Comment,

    /// <summary>Any other single character.</summary>
    Other,
}

/// <summary>One token. <paramref name="Start"/> is its offset in the formula; <paramref name="Text"/> is its exact source text.</summary>
public readonly record struct FormulaToken(FormulaTokenKind Kind, int Start, string Text)
{
    /// <summary>True for whitespace and comments, which carry no meaning.</summary>
    public bool IsTrivia => Kind is FormulaTokenKind.Whitespace or FormulaTokenKind.Comment;

    /// <summary>For a <see cref="FormulaTokenKind.String"/>: the text between the quotes, with doubled quotes left as written.</summary>
    public string StringContent => Kind == FormulaTokenKind.String ? Text[1..^1] : string.Empty;
}

/// <summary>
/// Splits a WebI formula into tokens. It is lossless: joining every token's Text gives back the
/// formula exactly, so a caller can change one token and rebuild the rest untouched.
///
/// It does not parse: it has no notion of precedence or of which arguments belong to which function.
/// Callers that need that walk the tokens themselves (see <see cref="FormulaScanner"/>).
///
/// Assumptions that are not confirmed against WebI: a quote inside a literal is written as a doubled
/// quote (""); formulas may contain // and /* */ comments; an object name cannot contain ].
/// </summary>
public static class WebiFormulaTokenizer
{
    public static List<FormulaToken> Tokenize(string? formula)
    {
        var tokens = new List<FormulaToken>();
        if (string.IsNullOrEmpty(formula))
        {
            return tokens;
        }

        var i = 0;
        while (i < formula.Length)
        {
            var start = i;
            var ch = formula[i];
            FormulaTokenKind kind;

            if (char.IsWhiteSpace(ch))
            {
                while (i < formula.Length && char.IsWhiteSpace(formula[i]))
                {
                    i++;
                }

                kind = FormulaTokenKind.Whitespace;
            }
            else if (ch == '/' && i + 1 < formula.Length && formula[i + 1] == '/')
            {
                while (i < formula.Length && formula[i] != '\n')
                {
                    i++;
                }

                kind = FormulaTokenKind.Comment;
            }
            else if (ch == '/' && i + 1 < formula.Length && formula[i + 1] == '*')
            {
                var end = formula.IndexOf("*/", i + 2, StringComparison.Ordinal);
                i = end < 0 ? formula.Length : end + 2;
                kind = FormulaTokenKind.Comment;
            }
            else if (ch == '"')
            {
                kind = FormulaTokenKind.UnterminatedString;
                i++;
                while (i < formula.Length)
                {
                    if (formula[i] != '"')
                    {
                        i++;
                    }
                    else if (i + 1 < formula.Length && formula[i + 1] == '"')
                    {
                        i += 2; // Doubled quote: an escaped quote inside the literal.
                    }
                    else
                    {
                        i++;
                        kind = FormulaTokenKind.String;
                        break;
                    }
                }
            }
            else if (ch == '[')
            {
                var end = formula.IndexOf(']', i + 1);
                i = end < 0 ? formula.Length : end + 1;
                kind = FormulaTokenKind.ObjectRef;
            }
            else if (ch is '<' or '>' or '=')
            {
                i++;
                if (i < formula.Length && (formula[i] == '=' || (ch == '<' && formula[i] == '>')))
                {
                    i++;
                }

                kind = FormulaTokenKind.Comparison;
            }
            else if (char.IsDigit(ch))
            {
                while (i < formula.Length && (char.IsDigit(formula[i]) || formula[i] == '.'))
                {
                    i++;
                }

                kind = FormulaTokenKind.Number;
            }
            else if (char.IsLetter(ch) || ch == '_')
            {
                while (i < formula.Length && (char.IsLetterOrDigit(formula[i]) || formula[i] == '_'))
                {
                    i++;
                }

                kind = FormulaTokenKind.Identifier;
            }
            else
            {
                i++;
                kind = ch switch
                {
                    '+' => FormulaTokenKind.Plus,
                    '(' => FormulaTokenKind.OpenParen,
                    ')' => FormulaTokenKind.CloseParen,
                    ';' => FormulaTokenKind.Separator,
                    _ => FormulaTokenKind.Other,
                };
            }

            tokens.Add(new FormulaToken(kind, start, formula[start..i]));
        }

        return tokens;
    }

    /// <summary>The tokens without whitespace and comments.</summary>
    public static List<FormulaToken> Significant(string? formula) =>
        Tokenize(formula).Where(t => !t.IsTrivia).ToList();
}
