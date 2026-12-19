package webisourceinventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import webisourceinventory.DocumentPairer.UnpairedDocument;
import webisourceinventory.Models.DocumentRef;
import webisourceinventory.Models.Finding;

class CompareOnlyTest {
    private static DocumentRef doc(int id, String name) {
        return new DocumentRef(id, name, "10");
    }

    private static DocumentRef doc(int id, String name, String folder) {
        return new DocumentRef(id, name, folder);
    }

    private static UnpairedDocument single(List<UnpairedDocument> list, java.util.function.Predicate<UnpairedDocument> filter) {
        var matches = list.stream().filter(filter).toList();
        assertEquals(1, matches.size(), list.toString());
        return matches.get(0);
    }

    @Nested
    class DocumentPairerTests {
        @Test
        void pairs_a_document_with_its_SF_version() {
            var result = DocumentPairer.pair(List.of(doc(1, "report1"), doc(2, "report1_SF"), doc(3, "Sales"), doc(4, "Sales_SF", "20")));

            assertEquals(List.of(List.of(1, 2), List.of(3, 4)),
                    result.pairs().stream().map(p -> List.of(p.source().id(), p.target().id())).sorted((a, b) -> a.get(0) - b.get(0)).toList());
            assertTrue(result.unpaired().isEmpty());
        }

        @Test
        void reports_documents_with_no_partner_on_either_side() {
            var result = DocumentPairer.pair(List.of(doc(1, "report1"), doc(2, "orphan_SF")));

            assertTrue(result.pairs().isEmpty());
            assertTrue(result.unpaired().stream().anyMatch(u -> u.document().id() == 1 && u.reason().equals(DocumentPairer.NO_TARGET)));
            assertTrue(result.unpaired().stream().anyMatch(u -> u.document().id() == 2 && u.reason().equals(DocumentPairer.NO_SOURCE)));
        }

        @Test
        void a_case_or_space_difference_is_a_near_match_not_a_pair() {
            var result = DocumentPairer.pair(List.of(doc(1, "report1"), doc(2, "Report1_sf ")));

            assertTrue(result.pairs().isEmpty());
            var near = single(result.unpaired(), u -> u.document().id() == 1);
            assertEquals(DocumentPairer.NEAR_MATCH, near.reason());
            assertTrue(near.detail().contains("(2)"));
        }

        @Test
        void a_duplicate_name_is_reported_and_not_guessed() {
            var result = DocumentPairer.pair(List.of(doc(1, "report1", "10"), doc(5, "report1", "20"), doc(2, "report1_SF")));

            assertTrue(result.pairs().isEmpty());
            var named = result.unpaired().stream().filter(u -> u.document().name().equals("report1")).toList();
            named.forEach(u -> assertEquals(DocumentPairer.DUPLICATE, u.reason()));
            assertEquals(2, named.size());
        }

        @Test
        void two_SF_versions_of_one_document_are_a_duplicate() {
            var result = DocumentPairer.pair(List.of(doc(1, "report1"), doc(2, "report1_SF", "10"), doc(3, "report1_SF", "20")));

            assertTrue(result.pairs().isEmpty());
            var source = single(result.unpaired(), u -> u.document().id() == 1);
            assertEquals(DocumentPairer.DUPLICATE, source.reason());
            assertTrue(source.detail().contains("2, 3"));
        }

        @Test
        void only_the_outermost_suffix_is_removed() {
            var result = DocumentPairer.pair(List.of(doc(1, "x"), doc(2, "x_SF"), doc(3, "x_SF_SF")));

            assertEquals(1, result.pairs().size());
            assertEquals(List.of(1, 2), List.of(result.pairs().get(0).source().id(), result.pairs().get(0).target().id()));
            assertEquals(1, result.unpaired().size());
            var left = result.unpaired().get(0);
            assertEquals(3, left.document().id());
            assertEquals(DocumentPairer.NO_SOURCE, left.reason());
        }

        @Test
        void the_suffix_is_an_option() {
            assertEquals(1, DocumentPairer.pair(List.of(doc(1, "report1"), doc(2, "report1 - Snowflake")), " - Snowflake").pairs().size());
        }

        @Test
        void a_name_that_is_only_the_suffix_is_an_Oracle_name() {
            var result = DocumentPairer.pair(List.of(doc(1, "_SF")));

            assertTrue(result.pairs().isEmpty());
            assertEquals(1, result.unpaired().size());
            assertEquals(DocumentPairer.NO_TARGET, result.unpaired().get(0).reason());
        }
    }

    @Nested
    class PairsFileTests {
        @Test
        void reads_pairs_from_the_pair_command_and_from_stage_2(@TempDir Path dir) {
            var paired = dir.resolve(PairsFile.FILE_NAME);
            Cli.writeCsv(paired, PairsFile.HEADER, List.of(
                    List.of("1", "2", "Paired", "report1", "report1_SF", "10", "10"),
                    List.of("1", "2", "Paired", "report1", "report1_SF", "10", "10")));
            assertEquals(List.of(new PairsFile.Pair(1, 2, "report1", "report1_SF")), PairsFile.read(paired));

            var remapped = dir.resolve("remap_results.csv");
            Cli.writeCsv(remapped, List.of("SourceId", "CloneId", "Status"), List.of(List.of("3", "4", "Remapped"), List.of("5", "6", "Failed")));
            assertEquals(List.of(new PairsFile.Pair(3, 4, "", "")), PairsFile.read(remapped));
        }

        @Test
        void prefers_the_pairs_file_when_it_exists(@TempDir Path dir) throws IOException {
            Map<String, String> none = Map.of();
            assertEquals(dir.resolve("remap_results.csv"), PairsFile.resolve(none, dir));

            Files.writeString(dir.resolve(PairsFile.FILE_NAME), "SourceId,CloneId,Status\n");
            assertEquals(dir.resolve(PairsFile.FILE_NAME), PairsFile.resolve(none, dir));

            assertEquals(Path.of("x.csv"), PairsFile.resolve(Map.of("remap-results", "x.csv"), dir));
            assertEquals(Path.of("p.csv"), PairsFile.resolve(Map.of("pairs", "p.csv", "remap-results", "x.csv"), dir));
        }
    }

    @Nested
    class SuggestionsTests {
        @Test
        void every_Oracle_syntax_token_has_a_suggestion() {
            var everything = "SELECT ROWNUM, ROWID, SYSDATE, SYSTIMESTAMP, DBMS_LOB.x(a), SYS_CONTEXT('a','b'), WM_CONCAT(a), a || b, "
                    + "TO_CHAR(d, 'YYYY') FROM t@remote, u WHERE t.a = u.a(+) AND b = '' CONNECT BY PRIOR a = b";
            var tokens = OracleSqlScanner.scan(everything).stream().map(h -> h.token()).toList();

            assertEquals(13, tokens.size());
            tokens.forEach(t -> assertTrue(Suggestions.FOR_SQL_TOKEN.containsKey(t), "no suggestion for " + t));
        }

        @Test
        void a_SQL_finding_gets_the_fix_for_each_token_it_names() {
            var hits = OracleSqlScanner.scan("SELECT NVL(a, 0) FROM t WHERE ROWNUM < 10 AND t.x = u.x(+)");
            var finding = new Finding("High", "FreeHandSql", "Query 1", "moved to connection 7 but uses Oracle syntax Snowflake does not accept as written: " + OracleSqlScanner.describe(hits));

            var suggestion = Suggestions.forFinding(finding);

            assertTrue(suggestion.contains("LIMIT"));
            assertTrue(suggestion.contains("LEFT/RIGHT OUTER JOIN"));
        }

        @Test
        void free_hand_SQL_left_on_the_Oracle_connection_says_to_repoint_it() {
            var suggestion = Suggestions.forFinding(new Finding("Review", "FreeHandSql", "Q", "still on connection 5, the same as the original: not migrated"));

            assertTrue(suggestion.startsWith("point this free-hand SQL at the Snowflake connection"));
        }

        @ParameterizedTest
        @CsvSource(value = {
            "Object|High|in the original but not in the clone|missing from the Snowflake universe",
            "Object|High|was String/Dimension, now Numeric/Dimension|data type",
            "Variable|Review|formula uses former CHAR object(s): Code|Trim()",
            "Alerter|High|condition no longer bound to an object or variable: X|rebind",
            "Layout|High|2 line(s) differ|inspect_layout",
            "Layout|Review|same content, in a different order|sorts",
            "InputControls|High|1 line(s) differ|inspect_details.csv"}, delimiter = '|')
        void findings_get_a_suggestion(String area, String severity, String detail, String expected) {
            assertTrue(Suggestions.forFinding(new Finding(severity, area, "item", detail)).contains(expected));
        }

        @Test
        void info_findings_get_no_suggestion() {
            assertEquals("", Suggestions.forFinding(new Finding("Info", "NotCompared", "original", "not read")));
        }

        @ParameterizedTest
        @CsvSource(value = {
            "Cell|ABC   |ABC|trailing spaces",
            "Cell|abc|ABC|letter case",
            "Cell|ABC||NULL",
            "Cell|1234.5600001|1234.56|rounding",
            "Cell|1,234.00|1,300.00|numbers differ",
            "Cell|2026-12-18 09:00:00|2026-12-18 15:00:00|time zone",
            "Cell|2026-12-18|2025-01-02|dates differ",
            "Cell|North|South|trace the column",
            "Order|||sort",
            "BaselineOnly|x||filters"}, delimiter = '|', ignoreLeadingAndTrailingWhitespace = false)
        void cell_differences_get_a_suggestion_from_the_values(String kind, String baseline, String clone, String expected) {
            assertTrue(Suggestions.forCell(kind, baseline == null ? "" : baseline, clone == null ? "" : clone).contains(expected));
        }

        @ParameterizedTest
        @CsvSource(value = {
            "PaddingOnly||trailing spaces",
            "FormatOnly||data types",
            "Different|columns differ. Baseline: a Clone: b|different columns",
            "Different|A;B|same snapshot",
            "Identical||"}, delimiter = '|')
        void data_results_get_a_suggestion(String result, String sample, String expected) {
            var suggestion = Suggestions.forData(result, sample == null ? "" : sample);
            if (expected == null) {
                assertEquals("", suggestion);
            } else {
                assertTrue(suggestion.contains(expected));
            }
        }
    }

    @Nested
    class IndexPageTests {
        @Test
        void lists_pairs_worst_first_with_links_and_encoded_names() {
            var html = IndexPage.build("Compared", List.of(
                    new IndexPage.Entry(1, 2, "fine", "fine_SF", "Match", "all match", "1/side_by_side.html"),
                    new IndexPage.Entry(3, 4, "<bad> & co", "<bad> & co_SF", "Different", "2 difference(s)", "3/side_by_side.html"),
                    new IndexPage.Entry(5, 6, "", "", "Error", "timeout", null)));

            assertTrue(html.indexOf("timeout") < html.indexOf("2 difference(s)"));
            assertTrue(html.indexOf("2 difference(s)") < html.indexOf("all match"));
            assertTrue(html.contains("&lt;bad&gt; &amp; co (3)"));
            assertFalse(html.contains("<bad>"));
            assertTrue(html.contains("href=\"3/side_by_side.html\""));
            assertTrue(html.contains("1 Error, 1 Different, 1 Match"));
        }
    }
}
