package webisourceinventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CompareTest {
    @Nested
    class FlowComparerTests {
        private static final String HEADER = "\"Status\";\"City\";\"Amount\"\n";

        @Test
        void same_rows_in_another_order_are_identical() {
            var result = FlowComparer.compare(
                    HEADER + "\"A\";\"NY\";\"10.5\"\n\"B\";\"LA\";\"7\"\n",
                    HEADER + "\"B\";\"LA\";\"7\"\n\"A\";\"NY\";\"10.5\"\n");

            assertEquals("Identical", result.result());
            assertEquals(List.of(2, 2), List.of(result.baselineRows(), result.cloneRows()));
        }

        @Test
        void trailing_spaces_only_is_padding_only() {
            assertEquals("PaddingOnly", FlowComparer.compare(HEADER + "\"A  \";\"NY\";\"10.5\"\n", HEADER + "\"A\";\"NY\";\"10.5\"\n").result());
        }

        @Test
        void leading_spaces_are_a_real_difference() {
            assertEquals("Different", FlowComparer.compare(HEADER + "\"  A\";\"NY\";\"1\"\n", HEADER + "\"A\";\"NY\";\"1\"\n").result());
        }

        @Test
        void number_formatting_only_is_format_only() {
            assertEquals("FormatOnly", FlowComparer.compare(HEADER + "\"A\";\"NY\";\"1.0\"\n", HEADER + "\"A\";\"NY\";\"1\"\n").result());
        }

        @Test
        void different_rows_are_counted_per_side_with_a_sample() {
            var result = FlowComparer.compare(
                    HEADER + "\"A\";\"NY\";\"10.5\"\n\"B\";\"LA\";\"7\"\n",
                    HEADER + "\"A\";\"NY\";\"10.50\"\n\"B\";\"LA\";\"8\"\n\"C\";\"SF\";\"1\"\n");

            assertEquals("Different", result.result());
            assertEquals(List.of(2, 3), List.of(result.baselineRows(), result.cloneRows()));
            assertEquals(List.of(1, 2), List.of(result.onlyInBaseline(), result.onlyInClone()));
            assertNotEquals("", result.sample());
        }

        @Test
        void duplicates_count_as_a_multiset_not_a_set() {
            var result = FlowComparer.compare(
                    HEADER + "\"A\";\"NY\";\"1\"\n\"A\";\"NY\";\"1\"\n\"B\";\"LA\";\"2\"\n",
                    HEADER + "\"A\";\"NY\";\"1\"\n\"B\";\"LA\";\"2\"\n\"B\";\"LA\";\"2\"\n");

            assertEquals("Different", result.result());
            assertEquals(List.of(1, 1), List.of(result.onlyInBaseline(), result.onlyInClone()));
        }

        @Test
        void different_columns_are_reported_before_rows() {
            var result = FlowComparer.compare("\"Status\";\"City\"\n\"A\";\"NY\"\n", "\"Status\";\"Town\"\n\"A\";\"NY\"\n");

            assertEquals("Different", result.result());
            assertTrue(result.sample().contains("columns differ"));
        }

        @Test
        void two_empty_flows_are_identical() {
            var result = FlowComparer.compare(HEADER, HEADER);

            assertEquals("Identical", result.result());
            assertEquals(List.of(0, 0), List.of(result.baselineRows(), result.cloneRows()));
        }

        @Test
        void a_semicolon_inside_a_quoted_value_stays_one_cell() {
            var result = FlowComparer.compare(HEADER + "\"A;B\";\"NY\";\"1\"\n", HEADER + "\"A;B\";\"NY\";\"1\"\n");

            assertEquals("Identical", result.result());
            assertEquals(1, result.baselineRows());
        }
    }

    @Nested
    class ColourHistogramTests {
        @Test
        void counts_class_usage_through_css_rules_and_inline_styles() {
            var html = """
                    <html><head><style>.c1{background-color:#FFFF00;color:#000000}.c2{color: rgb(0, 0, 0)}.c3{font-size:9pt}</style></head>
                    <body><table><tr><td class="c1">a</td><td class="c1 c3">b</td><td class='c2'>c</td><td style="background:#ff0000">x</td></tr></table></body></html>
                    """;

            var histogram = ColourHistogram.count(html);

            assertEquals(2, histogram.get("#ffff00"));
            assertEquals(2, histogram.get("#000000"));
            assertEquals(1, histogram.get("rgb(0,0,0)"));
            assertEquals(1, histogram.get("#ff0000"));
            assertEquals(4, histogram.size());
        }

        @Test
        void generated_class_names_do_not_affect_the_counts() {
            var a = "<style>.x1{color:#112233}</style><td class=\"x1\">1</td><td class=\"x1\">2</td>";
            var b = "<style>.zz9{color:#112233}</style><td class=\"zz9\">1</td><td class=\"zz9\">2</td>";

            assertEquals(ColourHistogram.count(a), ColourHistogram.count(b));
        }

        @Test
        void a_colour_rule_that_stops_firing_changes_the_count() {
            var css = "<style>.hot{background:#ffff00}.cold{background:#ffffff}</style>";
            var before = ColourHistogram.count(css + "<td class=\"hot\">A</td><td class=\"hot\">A</td><td class=\"cold\">B</td>");
            var after = ColourHistogram.count(css + "<td class=\"cold\">A</td><td class=\"cold\">A</td><td class=\"cold\">B</td>");

            assertEquals(2, before.get("#ffff00"));
            assertFalse(after.containsKey("#ffff00"));
            assertEquals(3, after.get("#ffffff"));
        }

        @Test
        void no_colours_gives_an_empty_histogram() {
            assertTrue(ColourHistogram.count("<html><body><p class=\"x\">plain</p></body></html>").isEmpty());
        }

        @Test
        void visibleText_drops_tags_scripts_and_styles() {
            var html = "<html><head><style>.a{color:#fff}</style><script>var x = 1;</script></head><body><td>A &amp; B</td>\n  <td>2</td></body></html>";

            assertEquals("A & B 2", ColourHistogram.visibleText(html));
        }
    }

    @Nested
    class CliTests {
        @Test
        void parseDelimited_handles_quotes_delimiters_and_newlines() {
            var records = Cli.parseDelimited("a,\"b,1\",\"say \"\"hi\"\"\"\r\n\"line1\nline2\",x,\n", ',');

            assertEquals(2, records.size());
            assertEquals(List.of("a", "b,1", "say \"hi\""), records.get(0));
            assertEquals(List.of("line1\nline2", "x", ""), records.get(1));
        }

        @Test
        void parseDelimited_strips_a_byte_order_mark() {
            assertEquals(List.of("h1", "h2"), Cli.parseDelimited("\uFEFFh1,h2\n", ',').get(0));
        }

        @Test
        void csv_round_trip_restores_values_that_were_guarded_or_quoted(@TempDir Path dir) throws IOException {
            var path = dir.resolve("x.csv");
            Cli.writeCsv(path, List.of("Id", "Name"), List.of(List.of("1", "=City"), List.of("2", "Named, \"Doc\""), List.of("3", "-5"), List.of("4", "'quoted")));

            assertTrue(Files.readString(path, StandardCharsets.UTF_8).contains("'=City")); // guarded on disk
            var rows = Cli.readCsv(path);

            assertEquals(List.of("=City", "Named, \"Doc\"", "-5", "'quoted"), rows.stream().map(r -> r.get("Name")).toList());
            assertEquals(List.of("1", "2", "3", "4"), rows.stream().map(r -> r.get("Id")).toList());
        }

        @Test
        void appendCsvRow_writes_the_header_once(@TempDir Path dir) {
            var path = dir.resolve("x.csv");
            Cli.appendCsvRow(path, List.of("SourceId", "CloneId"), List.of("1", "9001"));
            Cli.appendCsvRow(path, List.of("SourceId", "CloneId"), List.of("2", "9002"));

            var rows = Cli.readCsv(path);

            assertEquals(2, rows.size());
            assertEquals("9002", rows.get(1).get("CloneId"));
        }
    }
}
