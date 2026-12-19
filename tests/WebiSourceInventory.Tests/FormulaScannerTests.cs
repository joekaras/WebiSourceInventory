namespace WebiSourceInventory.Tests;

public sealed class FormulaScannerTests
{
    private static List<string> Scan(string formula) => FormulaScanner.PaddedComparisonLiterals(formula);

    [Theory]
    [InlineData("=[Status]=\"A  \"", "A  ")]
    [InlineData("=\"A  \"=[Status]", "A  ")]                       // literal on the left
    [InlineData("=[Status]<>\"A \"", "A ")]
    [InlineData("=[Status] >= \"A \"", "A ")]
    [InlineData("=If([Status]=\"A  \";1;0)", "A  ")]
    [InlineData("=Count([Id]) Where ([Status] = \"OPEN \")", "OPEN ")]
    public void Compared_literal_with_trailing_spaces_is_found(string formula, string expected) =>
        Assert.Equal([expected], Scan(formula));

    [Theory]
    [InlineData("=[Status]=\"A\"")]                                // no padding
    [InlineData("=[Status]=\"  A\"")]                              // leading spaces only: not CHAR padding
    [InlineData("=[Status]=\" \"")]                                // whitespace only: trimming would change its meaning
    [InlineData("=\"AA \"")]                                       // the leading = is not a comparison
    [InlineData("=\"Created by \"")]
    [InlineData("=\"A\" + \"B\"")]                                 // the gap between two literals is not a literal
    [InlineData("=[First]+\" \"+[Last]")]
    [InlineData("=\"Total: \" + [Amount]")]
    [InlineData("=Fill(\" \";30)")]
    [InlineData("=Replace([Name];\"a \";\"b\")")]                  // ordinary function arguments
    [InlineData("=FormatDate([D];\"dd MMM \")")]
    [InlineData("")]
    public void Nothing_is_found(string formula) =>
        Assert.Empty(Scan(formula));

    [Fact]
    public void A_literal_concatenated_on_either_side_is_not_compared()
    {
        Assert.Empty(Scan("=[Status]=\"A \"+[Suffix]"));
        Assert.Empty(Scan("=[Prefix]+\"A \"=[Status]"));
    }

    [Theory]
    [InlineData("=[Status] InList(\"A \";\"B\";\"C  \")", new[] { "A ", "C  " })]
    [InlineData("=[Status] In(\"A \")", new[] { "A " })]
    [InlineData("=[Code] Between(\"A \";\"M \")", new[] { "A ", "M " })]
    [InlineData("=If([Status] InList(\"A \";\"B \");\"yes \";\"no \")", new[] { "A ", "B " })]   // If's own arguments are not compared
    public void Direct_list_arguments_are_compared(string formula, string[] expected) =>
        Assert.Equal(expected, Scan(formula));

    [Fact]
    public void A_function_call_inside_a_list_is_not_a_direct_argument() =>
        Assert.Empty(Scan("=[Status] InList(Trim(\"A \");\"B\")"));

    [Fact]
    public void Doubled_quote_inside_a_literal_does_not_end_it()
    {
        Assert.Equal(["say \"\"hi\"\" "], Scan("=[Note]=\"say \"\"hi\"\" \""));
        Assert.Empty(Scan("=[Note]=\"say \"\"hi \"\"\""));          // the space is before an escaped quote, not at the end
    }

    [Fact]
    public void Quotes_and_operators_inside_an_object_name_are_ignored() =>
        Assert.Equal(["X "], Scan("=[Size = \"L \" (old)]=\"X \""));

    [Fact]
    public void Comments_are_skipped()
    {
        Assert.Empty(Scan("=[A] // was: [S]=\"A \"\n + 1"));
        Assert.Equal(["B "], Scan("=[S] /* =\"A \" */ = \"B \""));
    }

    [Fact]
    public void An_unterminated_literal_is_ignored() =>
        Assert.Empty(Scan("=[Status]=\"A "));

    [Fact]
    public void Several_comparisons_are_returned_in_order() =>
        Assert.Equal(["A ", "B  "], Scan("=If([S]=\"A \" Or [T]=\"B  \";\"x \";\"y\")"));
}
