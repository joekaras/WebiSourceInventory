package webisourceinventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import webisourceinventory.WebiFormulaTokenizer.Kind;

class WebiFormulaTokenizerTest {
    private record KT(Kind kind, String text) {
    }

    private static List<KT> significant(String formula) {
        return WebiFormulaTokenizer.significant(formula).stream().map(t -> new KT(t.kind(), t.text())).toList();
    }

    private static KT kt(Kind kind, String text) {
        return new KT(kind, text);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "=Sum(If [??DP4.DO2a7??]=\"AA \" And [X]=1 Then 1 Else 0)",
        "=[S] InList(\"BIZ BP \";\"PERS BP \")",
        "=\"Created by \" + DocumentOwner()",
        "=FormatDate([D];\"Mmmm dd', 'yyyy\")",
        "=  [S]\t<>  \"A \"\r\n",
        "=[A] // was [S]=\"A \"\n + 1",
        "=[S] /* =\"A \" */ = \"B \"",
        "=[S] /* never closed",
        "=[Note]=\"say \"\"hi\"\" \"",
        "=[S]=\"A ",
        "=[Unclosed",
        "=[Size = \"L \" (old)]=\"X \"",
        "=([A]*1.5-2)/[B] & {x} ' \\ é"})
    void joining_the_tokens_gives_back_the_formula_exactly(String formula) {
        var tokens = WebiFormulaTokenizer.tokenize(formula);

        assertEquals(formula, tokens.stream().map(t -> t.text()).collect(Collectors.joining()));
        tokens.forEach(t -> assertEquals(t.text(), formula.substring(t.start(), t.start() + t.text().length())));
    }

    @Test
    void a_typical_formula_is_split_into_the_expected_kinds() {
        assertEquals(List.of(
                kt(Kind.Comparison, "="), kt(Kind.Identifier, "If"), kt(Kind.OpenParen, "("), kt(Kind.ObjectRef, "[Status]"), kt(Kind.Comparison, "<>"),
                kt(Kind.String, "\"A \""), kt(Kind.Separator, ";"), kt(Kind.Identifier, "Count"), kt(Kind.OpenParen, "("), kt(Kind.ObjectRef, "[Id]"),
                kt(Kind.CloseParen, ")"), kt(Kind.Separator, ";"), kt(Kind.Number, "0"), kt(Kind.CloseParen, ")")),
                significant("=If([Status] <> \"A \";Count([Id]);0)"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"<=", ">=", "<>", "<", ">", "="})
    void each_comparison_operator_is_one_token(String op) {
        assertEquals(List.of(kt(Kind.ObjectRef, "[A]"), kt(Kind.Comparison, op), kt(Kind.ObjectRef, "[B]")), significant("[A]" + op + "[B]"));
    }

    @Test
    void greater_then_less_is_two_tokens() {
        assertEquals(List.of(kt(Kind.Comparison, ">"), kt(Kind.Comparison, "<")), significant("><"));
    }

    @Test
    void a_doubled_quote_stays_inside_the_literal() {
        var tokens = WebiFormulaTokenizer.significant("\"say \"\"hi\"\" \"");

        assertEquals(1, tokens.size());
        assertEquals(Kind.String, tokens.get(0).kind());
        assertEquals("say \"\"hi\"\" ", tokens.get(0).stringContent());
    }

    @Test
    void an_empty_literal_is_a_string_with_no_content() {
        var tokens = WebiFormulaTokenizer.significant("[A]=\"\"");

        assertEquals(Kind.String, tokens.get(2).kind());
        assertEquals("", tokens.get(2).stringContent());
    }

    @Test
    void a_literal_with_no_closing_quote_is_its_own_kind_and_runs_to_the_end() {
        var tokens = significant("=[S]=\"A ; [T]");

        assertEquals(kt(Kind.UnterminatedString, "\"A ; [T]"), tokens.get(tokens.size() - 1));
        var other = WebiFormulaTokenizer.significant("=[S]=\"A ");
        assertEquals("", other.get(other.size() - 1).stringContent());
    }

    @Test
    void quotes_operators_and_parentheses_inside_an_object_name_are_part_of_the_name() {
        assertEquals(List.of(kt(Kind.ObjectRef, "[Size = \"L \" (old); +]"), kt(Kind.Comparison, "="), kt(Kind.Number, "1")),
                significant("[Size = \"L \" (old); +]=1"));
    }

    @Test
    void an_unresolved_reference_is_still_one_object_token() {
        assertEquals(kt(Kind.ObjectRef, "[??DP4.DO2a7??]"), significant("=[??DP4.DO2a7??]").get(1));
    }

    @Test
    void comments_are_tokens_but_not_significant() {
        var all = WebiFormulaTokenizer.tokenize("=[A] // note \"x \"\n+ /* \"y \" */ 1");

        assertEquals(List.of("// note \"x \"", "/* \"y \" */"), all.stream().filter(t -> t.kind() == Kind.Comment).map(t -> t.text()).toList());
        assertEquals(List.of(kt(Kind.Comparison, "="), kt(Kind.ObjectRef, "[A]"), kt(Kind.Plus, "+"), kt(Kind.Number, "1")),
                significant("=[A] // note \"x \"\n+ /* \"y \" */ 1"));
    }

    @Test
    void a_single_slash_is_not_a_comment() {
        assertEquals(List.of(kt(Kind.ObjectRef, "[A]"), kt(Kind.Other, "/"), kt(Kind.ObjectRef, "[B]")), significant("[A]/[B]"));
    }

    @Test
    void a_single_quote_is_plain_text_and_does_not_start_a_literal() {
        var tokens = significant("FormatDate([D];\"dd', 'yyyy\")");

        assertEquals(kt(Kind.String, "\"dd', 'yyyy\""), tokens.get(4));
        assertEquals(kt(Kind.Other, "'"), significant("'").get(0));
    }

    @Test
    void identifiers_and_numbers_are_separated() {
        assertEquals(List.of(kt(Kind.Identifier, "Year_2"), kt(Kind.OpenParen, "("), kt(Kind.Number, "12.50"), kt(Kind.CloseParen, ")")),
                significant("Year_2(12.50)"));
    }

    @Test
    void null_and_empty_give_no_tokens() {
        assertTrue(WebiFormulaTokenizer.tokenize(null).isEmpty());
        assertTrue(WebiFormulaTokenizer.tokenize("").isEmpty());
    }
}
