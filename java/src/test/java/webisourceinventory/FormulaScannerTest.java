package webisourceinventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class FormulaScannerTest {
    private static List<String> scan(String formula) {
        return FormulaScanner.paddedComparisonLiterals(formula);
    }

    static List<Arguments> comparedLiterals() {
        return List.of(
                Arguments.of("=[Status]=\"A  \"", "A  "),
                Arguments.of("=\"A  \"=[Status]", "A  "),                      // literal on the left
                Arguments.of("=[Status]<>\"A \"", "A "),
                Arguments.of("=[Status] >= \"A \"", "A "),
                Arguments.of("=If([Status]=\"A  \";1;0)", "A  "),
                Arguments.of("=Count([Id]) Where ([Status] = \"OPEN \")", "OPEN "));
    }

    @ParameterizedTest
    @MethodSource("comparedLiterals")
    void compared_literal_with_trailing_spaces_is_found(String formula, String expected) {
        assertEquals(List.of(expected), scan(formula));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "=[Status]=\"A\"",                 // no padding
        "=[Status]=\"  A\"",               // leading spaces only: not CHAR padding
        "=[Status]=\" \"",                 // whitespace only: trimming would change its meaning
        "=\"AA \"",                        // the leading = is not a comparison
        "=\"Created by \"",
        "=\"A\" + \"B\"",                  // the gap between two literals is not a literal
        "=[First]+\" \"+[Last]",
        "=\"Total: \" + [Amount]",
        "=Fill(\" \";30)",
        "=Replace([Name];\"a \";\"b\")",   // ordinary function arguments
        "=FormatDate([D];\"dd MMM \")",
        ""})
    void nothing_is_found(String formula) {
        assertTrue(scan(formula).isEmpty());
    }

    @Test
    void a_literal_concatenated_on_either_side_is_not_compared() {
        assertTrue(scan("=[Status]=\"A \"+[Suffix]").isEmpty());
        assertTrue(scan("=[Prefix]+\"A \"=[Status]").isEmpty());
    }

    static List<Arguments> listArguments() {
        return List.of(
                Arguments.of("=[Status] InList(\"A \";\"B\";\"C  \")", List.of("A ", "C  ")),
                Arguments.of("=[Status] In(\"A \")", List.of("A ")),
                Arguments.of("=[Code] Between(\"A \";\"M \")", List.of("A ", "M ")),
                Arguments.of("=If([Status] InList(\"A \";\"B \");\"yes \";\"no \")", List.of("A ", "B "))); // If's own arguments are not compared
    }

    @ParameterizedTest
    @MethodSource("listArguments")
    void direct_list_arguments_are_compared(String formula, List<String> expected) {
        assertEquals(expected, scan(formula));
    }

    @Test
    void a_function_call_inside_a_list_is_not_a_direct_argument() {
        assertTrue(scan("=[Status] InList(Trim(\"A \");\"B\")").isEmpty());
    }

    @Test
    void doubled_quote_inside_a_literal_does_not_end_it() {
        assertEquals(List.of("say \"\"hi\"\" "), scan("=[Note]=\"say \"\"hi\"\" \""));
        assertTrue(scan("=[Note]=\"say \"\"hi \"\"\"").isEmpty()); // the space is before an escaped quote, not at the end
    }

    @Test
    void quotes_and_operators_inside_an_object_name_are_ignored() {
        assertEquals(List.of("X "), scan("=[Size = \"L \" (old)]=\"X \""));
    }

    @Test
    void comments_are_skipped() {
        assertTrue(scan("=[A] // was: [S]=\"A \"\n + 1").isEmpty());
        assertEquals(List.of("B "), scan("=[S] /* =\"A \" */ = \"B \""));
    }

    @Test
    void an_unterminated_literal_is_ignored() {
        assertTrue(scan("=[Status]=\"A ").isEmpty());
    }

    @Test
    void several_comparisons_are_returned_in_order() {
        assertEquals(List.of("A ", "B  "), scan("=If([S]=\"A \" Or [T]=\"B  \";\"x \";\"y\")"));
    }

    @Test
    void a_null_formula_gives_nothing() {
        assertTrue(scan(null).isEmpty());
    }
}
