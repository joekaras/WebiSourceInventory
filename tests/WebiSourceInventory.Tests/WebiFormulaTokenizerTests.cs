namespace WebiSourceInventory.Tests;

using K = FormulaTokenKind;

public sealed class WebiFormulaTokenizerTests
{
    private static (K Kind, string Text)[] Significant(string formula) =>
        WebiFormulaTokenizer.Significant(formula).Select(t => (t.Kind, t.Text)).ToArray();

    [Theory]
    [InlineData("")]
    [InlineData("=Sum(If [??DP4.DO2a7??]=\"AA \" And [X]=1 Then 1 Else 0)")]
    [InlineData("=[S] InList(\"BIZ BP \";\"PERS BP \")")]
    [InlineData("=\"Created by \" + DocumentOwner()")]
    [InlineData("=FormatDate([D];\"Mmmm dd', 'yyyy\")")]
    [InlineData("=  [S]\t<>  \"A \"\r\n")]
    [InlineData("=[A] // was [S]=\"A \"\n + 1")]
    [InlineData("=[S] /* =\"A \" */ = \"B \"")]
    [InlineData("=[S] /* never closed")]
    [InlineData("=[Note]=\"say \"\"hi\"\" \"")]
    [InlineData("=[S]=\"A ")]
    [InlineData("=[Unclosed")]
    [InlineData("=[Size = \"L \" (old)]=\"X \"")]
    [InlineData("=([A]*1.5-2)/[B] & {x} ' \\ é")]
    public void Joining_the_tokens_gives_back_the_formula_exactly(string formula)
    {
        var tokens = WebiFormulaTokenizer.Tokenize(formula);

        Assert.Equal(formula, string.Concat(tokens.Select(t => t.Text)));
        Assert.All(tokens, t => Assert.Equal(t.Text, formula.Substring(t.Start, t.Text.Length)));
    }

    [Fact]
    public void A_typical_formula_is_split_into_the_expected_kinds()
    {
        var tokens = Significant("=If([Status] <> \"A \";Count([Id]);0)");

        Assert.Equal(
        [
            (K.Comparison, "="), (K.Identifier, "If"), (K.OpenParen, "("), (K.ObjectRef, "[Status]"), (K.Comparison, "<>"),
            (K.String, "\"A \""), (K.Separator, ";"), (K.Identifier, "Count"), (K.OpenParen, "("), (K.ObjectRef, "[Id]"),
            (K.CloseParen, ")"), (K.Separator, ";"), (K.Number, "0"), (K.CloseParen, ")"),
        ], tokens);
    }

    [Theory]
    [InlineData("<=")]
    [InlineData(">=")]
    [InlineData("<>")]
    [InlineData("<")]
    [InlineData(">")]
    [InlineData("=")]
    public void Each_comparison_operator_is_one_token(string op)
    {
        var tokens = Significant("[A]" + op + "[B]");

        Assert.Equal([(K.ObjectRef, "[A]"), (K.Comparison, op), (K.ObjectRef, "[B]")], tokens);
    }

    [Fact]
    public void Greater_then_less_is_two_tokens() =>
        Assert.Equal([(K.Comparison, ">"), (K.Comparison, "<")], Significant("><"));

    [Fact]
    public void A_doubled_quote_stays_inside_the_literal()
    {
        var token = Assert.Single(WebiFormulaTokenizer.Significant("\"say \"\"hi\"\" \""));

        Assert.Equal(K.String, token.Kind);
        Assert.Equal("say \"\"hi\"\" ", token.StringContent);
    }

    [Fact]
    public void An_empty_literal_is_a_string_with_no_content()
    {
        var tokens = WebiFormulaTokenizer.Significant("[A]=\"\"");

        Assert.Equal(K.String, tokens[2].Kind);
        Assert.Equal(string.Empty, tokens[2].StringContent);
    }

    [Fact]
    public void A_literal_with_no_closing_quote_is_its_own_kind_and_runs_to_the_end()
    {
        var tokens = Significant("=[S]=\"A ; [T]");

        Assert.Equal((K.UnterminatedString, "\"A ; [T]"), tokens[^1]);
        Assert.Equal(string.Empty, WebiFormulaTokenizer.Significant("=[S]=\"A ")[^1].StringContent);
    }

    [Fact]
    public void Quotes_operators_and_parentheses_inside_an_object_name_are_part_of_the_name()
    {
        var tokens = Significant("[Size = \"L \" (old); +]=1");

        Assert.Equal([(K.ObjectRef, "[Size = \"L \" (old); +]"), (K.Comparison, "="), (K.Number, "1")], tokens);
    }

    [Fact]
    public void An_unresolved_reference_is_still_one_object_token() =>
        Assert.Equal((K.ObjectRef, "[??DP4.DO2a7??]"), Significant("=[??DP4.DO2a7??]")[1]);

    [Fact]
    public void Comments_are_tokens_but_not_significant()
    {
        var all = WebiFormulaTokenizer.Tokenize("=[A] // note \"x \"\n+ /* \"y \" */ 1");

        Assert.Equal(["// note \"x \"", "/* \"y \" */"], all.Where(t => t.Kind == K.Comment).Select(t => t.Text));
        Assert.Equal(
            [(K.Comparison, "="), (K.ObjectRef, "[A]"), (K.Plus, "+"), (K.Number, "1")],
            Significant("=[A] // note \"x \"\n+ /* \"y \" */ 1"));
    }

    [Fact]
    public void A_single_slash_is_not_a_comment() =>
        Assert.Equal([(K.ObjectRef, "[A]"), (K.Other, "/"), (K.ObjectRef, "[B]")], Significant("[A]/[B]"));

    [Fact]
    public void A_single_quote_is_plain_text_and_does_not_start_a_literal()
    {
        var tokens = Significant("FormatDate([D];\"dd', 'yyyy\")");

        Assert.Equal((K.String, "\"dd', 'yyyy\""), tokens[4]);
        Assert.Equal((K.Other, "'"), Significant("'")[0]);
    }

    [Fact]
    public void Identifiers_and_numbers_are_separated()
    {
        Assert.Equal([(K.Identifier, "Year_2"), (K.OpenParen, "("), (K.Number, "12.50"), (K.CloseParen, ")")], Significant("Year_2(12.50)"));
    }

    [Fact]
    public void Null_and_empty_give_no_tokens()
    {
        Assert.Empty(WebiFormulaTokenizer.Tokenize(null));
        Assert.Empty(WebiFormulaTokenizer.Tokenize(string.Empty));
    }
}
