package webisourceinventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import java.util.zip.DeflaterOutputStream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import webisourceinventory.Models.DataProviderRef;
import webisourceinventory.Models.DictionaryObject;
import webisourceinventory.Models.Finding;
import webisourceinventory.Models.FreeHandSqlDetail;
import webisourceinventory.Models.ProviderObject;
import webisourceinventory.Models.QueryPlanDetail;
import webisourceinventory.Models.XmlBlob;
import webisourceinventory.OracleSqlScanner.SqlHit;

class StructureAndOutputTest {
    @Nested
    class OracleSqlScannerTests {
        private List<String> unsupported(String sql) {
            return OracleSqlScanner.scan(sql).stream().filter(SqlHit::unsupported).map(SqlHit::token).toList();
        }

        private List<String> checks(String sql) {
            return OracleSqlScanner.scan(sql).stream().filter(h -> !h.unsupported()).map(SqlHit::token).toList();
        }

        @Test
        void rownum_and_bare_sysdate_are_not_accepted_by_snowflake() {
            assertEquals(List.of("ROWNUM", "SYSDATE"), unsupported("select * from t where rownum < 10 and d > sysdate - 7"));
        }

        @Test
        void sysdate_with_parentheses_is_accepted() {
            assertTrue(unsupported("SELECT SYSDATE() FROM T").isEmpty());
        }

        @Test
        void text_inside_literals_and_comments_is_ignored() {
            assertTrue(OracleSqlScanner.scan("SELECT 'ROWNUM || it''s' AS A /* sysdate */ FROM T -- rowid\nWHERE X = 1").isEmpty());
        }

        @Test
        void a_webi_prompt_is_not_a_database_link() {
            assertTrue(unsupported("SELECT A FROM T WHERE Y = @Prompt('Year','A',,mono,free) AND Z = @Variable('BOUSER')").isEmpty());
            assertEquals(List.of("@dblink"), unsupported("SELECT A FROM ORDERS@PROD"));
        }

        @Test
        void concatenation_and_empty_strings_run_but_need_a_check() {
            assertEquals(List.of("||", "''"), checks("SELECT A || B FROM T WHERE C <> ''"));
        }

        @Test
        void outer_join_marker_connect_by_and_format_functions_need_a_check() {
            assertEquals(List.of("(+)", "CONNECT BY", "TO_CHAR/TO_DATE/TO_NUMBER/TO_TIMESTAMP"),
                    checks("SELECT TO_CHAR(D, 'YYYY') FROM A, B WHERE A.ID = B.ID (+) CONNECT BY PRIOR A.ID = A.PARENT"));
        }

        @Test
        void functions_snowflake_also_has_are_not_flagged() {
            assertTrue(OracleSqlScanner.scan("SELECT NVL(A, 0), DECODE(B, 1, 'x', 'y') FROM DUAL MINUS SELECT 1, 'z' FROM DUAL").isEmpty());
        }

        @Test
        void oracle_packages_and_session_functions_are_not_accepted() {
            assertEquals(List.of("DBMS_/UTL_ package", "SYS_CONTEXT/USERENV"), unsupported("SELECT DBMS_RANDOM.VALUE, SYS_CONTEXT('USERENV', 'OS_USER') FROM T"));
        }
    }

    @Nested
    class XmlFlattenerTests {
        private List<String> lines(String xml, XmlFlattener.Options options) {
            return XmlFlattener.flatten(xml, options).stream().map(XmlFlattener.FlatLine::line).toList();
        }

        private List<String> lines(String xml) {
            return lines(xml, XmlFlattener.Options.defaults());
        }

        @Test
        void namespaces_indentation_and_attribute_order_do_not_matter() {
            var a = "<r xmlns=\"urn:x\"><cell b=\"2\" a=\"1\">v</cell></r>";
            var b = "<r>\n   <cell a=\"1\" b=\"2\">v</cell>\n</r>";

            assertEquals(lines(a), lines(b));
            assertEquals(List.of("r", "r/cell @a=1 @b=2 = v"), lines(a));
        }

        @Test
        void the_key_attribute_goes_into_the_path_of_the_element_and_its_children() {
            var lines = lines("<REPORT rId=\"12\"><VTABLE bId=\"21\" x=\"100\"><CONTENT>=[Year]</CONTENT></VTABLE></REPORT>",
                    XmlFlattener.Options.defaults().withKeyAttributes("bId", "rId"));

            assertEquals(List.of("REPORT[12]", "REPORT[12]/VTABLE[21] @x=100", "REPORT[12]/VTABLE[21]/CONTENT = =[Year]"), lines);
        }

        @Test
        void trailing_spaces_in_a_value_are_kept() {
            assertEquals(List.of("f", "f/value = NY  "), lines("<f>\n  <value>NY  </value>\n</f>"));
        }

        @Test
        void ignored_attributes_and_elements_are_left_out() {
            var lines = lines("<q identifier=\"x9\" name=\"Query\"><id>7</id><obj dataSourceId=\"DS0\" name=\"Year\"/></q>",
                    XmlFlattener.Options.defaults()
                            .withIgnoreAttribute(n -> n.equals("identifier") || n.equals("dataSourceId"))
                            .withIgnoreElement(n -> n.equals("id")));

            assertEquals(List.of("q @name=Query", "q/obj @name=Year"), lines);
        }

        @Test
        void values_and_attributes_go_through_the_mapping() {
            assertEquals(List.of("a @ref=X = X"), lines("<a ref=\"DP0.DO1\">DP0.DO1</a>", XmlFlattener.Options.defaults().withMapValue(v -> "X")));
        }

        @Test
        void the_element_name_is_reported_with_each_line() {
            assertEquals(List.of("TR", "CONTENT"), XmlFlattener.flatten("<TR><CONTENT>=1</CONTENT></TR>").stream().map(XmlFlattener.FlatLine::element).toList());
        }
    }

    @Nested
    class LineDiffTests {
        @Test
        void an_inserted_line_is_the_only_difference() {
            var diff = LineDiff.compare(List.of("a", "b", "c"), List.of("a", "x", "b", "c"));

            assertTrue(diff.onlyInOriginal().isEmpty());
            assertEquals(List.of("x"), diff.onlyInClone());
            assertFalse(diff.orderDiffers());
        }

        @Test
        void repeated_lines_are_counted() {
            var diff = LineDiff.compare(List.of("a", "a", "b"), List.of("a", "b", "b"));

            assertEquals(List.of("a"), diff.onlyInOriginal());
            assertEquals(List.of("b"), diff.onlyInClone());
        }

        @Test
        void the_same_lines_in_another_order_are_an_order_difference() {
            var diff = LineDiff.compare(List.of("a", "b"), List.of("b", "a"));

            assertTrue(diff.orderDiffers());
            assertFalse(diff.same());
            assertTrue(LineDiff.compare(List.of("a", "b"), List.of("a", "b")).same());
        }
    }

    @Nested
    class QueryPlanParsingTests {
        @Test
        void parseQueryPlan_reads_statements_their_combination_and_the_custom_flag() {
            var plan = RaylightXml.parseQueryPlan("""
                    <queryplan custom="true" editable="true">
                        <union>
                            <fullOuterJoin>
                                <statement index="1">SELECT A FROM T</statement>
                                <statement index="2">SELECT B FROM U</statement>
                            </fullOuterJoin>
                            <statement index="3"> SELECT C FROM V </statement>
                        </union>
                    </queryplan>
                    """);

            assertTrue(plan.custom());
            assertEquals("union(fullOuterJoin(statement,statement),statement)", plan.shape());
            assertEquals(List.of("SELECT A FROM T", "SELECT B FROM U", "SELECT C FROM V"), plan.statements());
        }

        @Test
        void parseProperty_reads_free_hand_sql_and_is_empty_when_absent() {
            var xml = "<dataprovider><id>DP5</id><properties><property key=\"sql\">SELECT * from country</property><property key=\"maxRows\">-1</property></properties></dataprovider>";

            assertEquals("SELECT * from country", RaylightXml.parseProperty(xml, "sql"));
            assertEquals("", RaylightXml.parseProperty("<dataprovider><id>DP0</id></dataprovider>", "sql"));
        }

        @Test
        void parseIds_reads_the_id_of_each_named_element() {
            assertEquals(List.of("LB", "L8"), RaylightXml.parseIds("<links><link><id>LB</id><name>Category</name></link><link><id>L8</id><name>City</name></link></links>", "link"));
        }
    }

    @Nested
    class StructureComparerTests {
        private static final String LAYOUT = "<REPORT rId=\"1\"><VTABLE bId=\"21\" x=\"100\"><TDCELL bId=\"213\"><CONTENT>=[City]</CONTENT></TDCELL></VTABLE></REPORT>";
        private static final String CITY = "<resultObjects identifier=\"DS0.DO1\" name=\"City\"/>";

        /** A document with one universe provider, a report layout, a query definition and an input control bound to City. */
        private DocumentSnapshot snapshot(String dp, String dataSource, String layout, String sql, boolean custom, String resultObjects) {
            var snapshot = new DocumentSnapshot(1);
            snapshot.dataProviders.add(new DataProviderRef(dp, "Query 1", dataSource, "unx"));
            snapshot.objects.add(new ProviderObject("Query 1", new DictionaryObject(dp + ".DO1", "City", "DS0.DO1", "String", "Dimension")));
            snapshot.queryPlans.put("Query 1", new QueryPlanDetail(custom, "statement", List.of(sql)));
            snapshot.querySpecs.put("Query 1", "<QuerySpec dataProviderId=\"" + dp + "\"><bOQuery name=\"Query\" identifier=\"_" + dp + "\">" + resultObjects + "</bOQuery></QuerySpec>");
            snapshot.reportSpecs.put("Tab A", layout);
            snapshot.blobs.add(new XmlBlob("InputControl", "document", "<inputcontrols><inputcontrol><id>D.IF0</id><assignedDataObject refId=\"" + dp + ".DO1\"/></inputcontrol></inputcontrols>"));
            return snapshot;
        }

        private DocumentSnapshot snapshot() {
            return snapshot("DP0", "100", LAYOUT, "SELECT CITY FROM T", false, CITY);
        }

        private List<Finding> findings(DocumentSnapshot original, DocumentSnapshot clone) {
            return StructureComparer.compare(original, clone).findings();
        }

        private Finding single(List<Finding> findings) {
            assertEquals(1, findings.size(), findings.toString());
            return findings.get(0);
        }

        @Test
        void a_repointed_clone_with_renumbered_ids_and_new_sql_is_clean() {
            assertTrue(findings(snapshot(), snapshot("DP2", "200", LAYOUT, "SELECT CITY FROM SF.T", false,
                    "<resultObjects identifier=\"DS9.DO77\" name=\"City\"/>")).isEmpty());
        }

        @Test
        void a_changed_cell_formula_is_high_and_listed_line_by_line() {
            var result = StructureComparer.compare(snapshot(), snapshot("DP0", "100", LAYOUT.replace("=[City]", "=[Town]"), "SELECT CITY FROM T", false, CITY));

            var finding = single(result.findings());
            assertEquals(List.of("High", "Formula", "Tab A"), List.of(finding.severity(), finding.area(), finding.item()));
            assertTrue(finding.detail().contains("=[Town]"));
            assertEquals(List.of("Original", "Clone"), result.details().stream().map(d -> d.side()).toList());
            result.details().forEach(d -> assertEquals("Formula", d.area()));
        }

        @Test
        void a_moved_block_is_a_layout_difference_not_a_formula_one() {
            var finding = single(findings(snapshot(), snapshot("DP0", "100", LAYOUT.replace("x=\"100\"", "x=\"250\""), "SELECT CITY FROM T", false, CITY)));

            assertEquals(List.of("High", "Layout"), List.of(finding.severity(), finding.area()));
        }

        @Test
        void a_dropped_result_object_is_a_query_review() {
            var finding = single(findings(
                    snapshot("DP0", "100", LAYOUT, "SELECT CITY FROM T", false, "<resultObjects identifier=\"a\" name=\"City\"/><resultObjects identifier=\"b\" name=\"State\"/>"),
                    snapshot()));

            assertEquals(List.of("Review", "Query", "Query 1"), List.of(finding.severity(), finding.area(), finding.item()));
            assertTrue(finding.detail().contains("State"));
        }

        @Test
        void an_input_control_bound_to_another_object_is_high() {
            var clone = snapshot();
            clone.objects.add(new ProviderObject("Query 1", new DictionaryObject("DP0.DO2", "State", "DS0.DO2", "String", "Dimension")));
            clone.blobs.set(0, clone.blobs.get(0).withXml(clone.blobs.get(0).xml().replace("DP0.DO1", "DP0.DO2")));

            var finding = single(findings(snapshot(), clone));
            assertEquals(List.of("High", "InputControl"), List.of(finding.severity(), finding.area()));
            assertTrue(finding.detail().contains("[Query 1].[State]"));
        }

        @Test
        void oracle_syntax_in_sql_that_now_runs_elsewhere_is_high() {
            var finding = single(findings(snapshot(), snapshot("DP0", "200", LAYOUT, "SELECT CITY FROM T WHERE ROWNUM < 5", false, CITY)));

            assertEquals(List.of("High", "Sql", "Query 1"), List.of(finding.severity(), finding.area(), finding.item()));
            assertTrue(finding.detail().contains("ROWNUM"));
        }

        @Test
        void oracle_syntax_in_a_provider_that_was_not_repointed_is_left_alone() {
            assertTrue(findings(snapshot("DP0", "100", LAYOUT, "SELECT CITY FROM T WHERE ROWNUM < 5", false, CITY),
                    snapshot("DP0", "100", LAYOUT, "SELECT CITY FROM T WHERE ROWNUM < 5", false, CITY)).isEmpty());
        }

        @Test
        void a_different_number_of_statements_is_a_review() {
            var clone = snapshot("DP0", "200", LAYOUT, "SELECT CITY FROM T", false, CITY);
            clone.queryPlans.put("Query 1", new QueryPlanDetail(false, "union(statement,statement)", List.of("SELECT 1", "SELECT 2")));

            var finding = single(findings(snapshot(), clone));
            assertEquals(List.of("Review", "Sql"), List.of(finding.severity(), finding.area()));
        }

        @Test
        void custom_sql_on_a_repointed_provider_is_flagged_for_reading() {
            var finding = single(findings(snapshot("DP0", "100", LAYOUT, "SELECT CITY FROM T", true, CITY),
                    snapshot("DP0", "200", LAYOUT, "SELECT A || B FROM T", true, CITY)));

            assertEquals(List.of("Review", "Sql"), List.of(finding.severity(), finding.area()));
            assertTrue(finding.detail().contains("||"));
        }

        @Test
        void free_hand_sql_left_on_the_original_connection_is_a_review_with_a_rewrite_list() {
            var original = snapshot();
            var clone = snapshot();
            original.freeHandSql.add(new FreeHandSqlDetail("FHSQL 1", "6250", "SELECT A FROM T WHERE ROWNUM < 5"));
            clone.freeHandSql.add(new FreeHandSqlDetail("FHSQL 1", "6250", "SELECT A FROM T WHERE ROWNUM < 5"));

            var finding = single(findings(original, clone));
            assertEquals(List.of("Review", "FreeHandSql", "FHSQL 1"), List.of(finding.severity(), finding.area(), finding.item()));
            assertTrue(finding.detail().contains("not migrated"));
            assertTrue(finding.detail().contains("ROWNUM"));
        }

        @Test
        void free_hand_sql_moved_with_oracle_syntax_is_high() {
            var original = snapshot();
            var clone = snapshot();
            original.freeHandSql.add(new FreeHandSqlDetail("FHSQL 1", "6250", "SELECT A FROM T WHERE ROWNUM < 5"));
            clone.freeHandSql.add(new FreeHandSqlDetail("FHSQL 1", "7000", "SELECT A FROM T WHERE ROWNUM < 5"));

            var finding = single(findings(original, clone));
            assertEquals(List.of("High", "FreeHandSql"), List.of(finding.severity(), finding.area()));
        }

        @Test
        void free_hand_sql_moved_and_rewritten_is_clean() {
            var original = snapshot();
            var clone = snapshot();
            original.freeHandSql.add(new FreeHandSqlDetail("FHSQL 1", "6250", "SELECT A FROM T WHERE ROWNUM < 5"));
            clone.freeHandSql.add(new FreeHandSqlDetail("FHSQL 1", "7000", "SELECT A FROM T LIMIT 4"));

            assertTrue(findings(original, clone).isEmpty());
        }

        @Test
        void a_changed_palette_colour_is_high_even_when_the_palette_id_differs() {
            var original = snapshot();
            var clone = snapshot();
            var same = snapshot();
            original.blobs.add(new XmlBlob("Palette", "custom palettes", "<palettes><palette><id>g1</id><name>P</name><colors><color rgb=\"#00ff00\" alpha=\"50\"/></colors></palette></palettes>"));
            same.blobs.add(new XmlBlob("Palette", "custom palettes", "<palettes><palette><id>g2</id><name>P</name><colors><color rgb=\"#00ff00\" alpha=\"50\"/></colors></palette></palettes>"));
            clone.blobs.add(new XmlBlob("Palette", "custom palettes", "<palettes><palette><id>g2</id><name>P</name><colors><color rgb=\"#00fa00\" alpha=\"50\"/></colors></palette></palettes>"));

            assertTrue(findings(original, same).isEmpty());
            var finding = single(findings(original, clone));
            assertEquals(List.of("High", "Palette"), List.of(finding.severity(), finding.area()));
            assertTrue(finding.detail().contains("#00fa00"));
        }

        @Test
        void what_the_server_refused_is_reported_as_not_compared() {
            var clone = snapshot();
            clone.unread.add("layout of report 'Tab A': GET ... -> 500");
            clone.reportSpecs.clear();

            var finding = single(findings(snapshot(), clone));
            assertEquals(List.of("Info", "NotCompared", "clone"), List.of(finding.severity(), finding.area(), finding.item()));
        }

        @Test
        void sqlRows_put_both_sides_of_each_statement_on_one_row() {
            var original = snapshot();
            var clone = snapshot("DP0", "200", LAYOUT, "SELECT CITY FROM SF.T WHERE D > SYSDATE", false, CITY);
            original.freeHandSql.add(new FreeHandSqlDetail("FHSQL 1", "6250", "SELECT 1 FROM DUAL"));

            var rows = InspectCommand.sqlRows(original, clone);

            assertEquals(2, rows.size());
            assertEquals(List.of("Query 1", "Universe", "1", "100", "200", "SELECT CITY FROM T", "SELECT CITY FROM SF.T WHERE D > SYSDATE"), rows.get(0).subList(0, 7));
            assertTrue(rows.get(0).get(7).contains("SYSDATE"));
            assertEquals(List.of("FHSQL 1", "FreeHandSql", "1", "", "", "SELECT 1 FROM DUAL", ""), rows.get(1).subList(0, 7));
        }
    }

    @Nested
    class ReportCellComparerTests {
        private List<List<String>> rows(String csv) {
            return ReportCellComparer.parseRows(csv, "csv");
        }

        @Test
        void the_same_export_is_identical() {
            var result = ReportCellComparer.compare(rows("\"Year\",\"Revenue\"\n\"2004\",\"$489,666\"\n"), rows("\"Year\",\"Revenue\"\n\"2004\",\"$489,666\"\n"));

            assertEquals("Identical", result.result());
            assertEquals(List.of(2, 2), List.of(result.baselineRows(), result.cloneRows()));
        }

        @Test
        void trailing_spaces_only_is_padding_only() {
            assertEquals("PaddingOnly", ReportCellComparer.compare(rows("\"NY  \",\"1\"\n"), rows("\"NY\",\"1\"\n")).result());
        }

        @Test
        void the_same_rows_in_another_order_is_order_only_with_the_first_place_it_diverges() {
            var result = ReportCellComparer.compare(rows("\"H\"\n\"a\"\n\"B\"\n"), rows("\"H\"\n\"B\"\n\"a\"\n"));

            assertEquals("OrderOnly", result.result());
            assertEquals(1, result.diffs().size());
            var diff = result.diffs().get(0);
            assertEquals(List.of("Order", 2, "a", "B"), List.of(diff.kind(), diff.row(), diff.baselineValue(), diff.cloneValue()));
        }

        @Test
        void a_changed_value_is_reported_with_its_row_and_column() {
            var result = ReportCellComparer.compare(
                    rows("\"Year\",\"Revenue\"\n\"2004\",\"10.50\"\n\"2005\",\"7\"\n"),
                    rows("\"Year\",\"Revenue\"\n\"2004\",\"10.49\"\n\"2005\",\"7\"\n"));

            assertEquals("Different", result.result());
            assertEquals(1, result.differentRows());
            assertEquals(1, result.diffs().size());
            var diff = result.diffs().get(0);
            assertEquals(List.of("Cell", 2, 2, "10.50", "10.49"), List.of(diff.kind(), diff.row(), diff.column(), diff.baselineValue(), diff.cloneValue()));
        }

        @Test
        void an_extra_row_is_listed_instead_of_shifting_every_later_row() {
            var result = ReportCellComparer.compare(rows("\"a\"\n\"b\"\n\"c\"\n"), rows("\"a\"\n\"x\"\n\"b\"\n\"c\"\n"));

            assertEquals("Different", result.result());
            assertEquals(List.of(0, 1), List.of(result.onlyInBaseline(), result.onlyInClone()));
            assertEquals(1, result.diffs().size());
            var diff = result.diffs().get(0);
            assertEquals(List.of("CloneOnly", 2, "x"), List.of(diff.kind(), diff.row(), diff.cloneValue()));
        }

        @Test
        void more_differences_than_the_limit_are_counted_but_not_all_listed() {
            var baseline = IntStream.range(0, 300).mapToObj(i -> (List<String>) new ArrayList<>(List.of("a" + i))).toList();
            var clone = IntStream.range(0, 300).mapToObj(i -> (List<String>) new ArrayList<>(List.of("b" + i))).toList();

            var result = ReportCellComparer.compare(baseline, clone);

            assertEquals(300, result.differentRows());
            assertEquals(ReportCellComparer.DIFF_LIMIT, result.diffs().size());
            assertTrue(result.truncated());
        }

        @Test
        void plain_text_exports_split_on_tabs_and_drop_the_trailing_blank_line() {
            var rows = ReportCellComparer.parseRows("Report 1\r\nYear\tState\r\n2004\tTexas\r\n\r\n", "text");

            assertEquals(3, rows.size());
            assertEquals(List.of("2004", "Texas"), rows.get(2));
        }
    }

    @Nested
    class PdfInfoTests {
        @Test
        void counts_page_objects_but_not_the_page_tree() {
            var pdf = "%PDF-1.4\n1 0 obj<</Type /Pages /Kids [2 0 R 3 0 R] /Count 2>>endobj\n2 0 obj<</Type /Page>>endobj\n3 0 obj<</Type/Page /Parent 1 0 R>>endobj\n"
                    .getBytes(StandardCharsets.ISO_8859_1);

            assertEquals(2, PdfInfo.pageCount(pdf));
        }

        @Test
        void finds_pages_inside_compressed_object_streams() throws Exception {
            var compressed = new ByteArrayOutputStream();
            try (var deflater = new DeflaterOutputStream(compressed)) {
                deflater.write("<</Type /Page>> <</Type /Page>> <</Type /Page>>".getBytes(StandardCharsets.ISO_8859_1));
            }

            var pdf = new ByteArrayOutputStream();
            pdf.write("%PDF-1.5\n5 0 obj<</Type /ObjStm /Filter /FlateDecode>>\nstream\n".getBytes(StandardCharsets.ISO_8859_1));
            pdf.write(compressed.toByteArray());
            pdf.write("\nendstream\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));

            assertEquals(3, PdfInfo.pageCount(pdf.toByteArray()));
        }

        @Test
        void something_that_is_not_a_pdf_has_no_page_count() {
            assertNull(PdfInfo.pageCount("<html>error</html>".getBytes(StandardCharsets.ISO_8859_1)));
            assertNull(PdfInfo.pageCount("%PDF-1.4\nno pages here".getBytes(StandardCharsets.ISO_8859_1)));
        }
    }

    @Nested
    class SideBySidePageTests {
        @Test
        void report_names_are_encoded_and_both_sides_are_linked() {
            var page = SideBySidePage.build("Doc <1>", List.of(new SideBySidePage.Report("Sales & <b>Cost</b>", "Sales.baseline.html", "Sales.clone.html", null, null, List.of())));

            assertTrue(page.contains("Sales &amp; &lt;b&gt;Cost&lt;/b&gt;"));
            assertTrue(page.contains("<iframe src=\"Sales.baseline.html\">"));
            assertTrue(page.contains("<iframe src=\"Sales.clone.html\">"));
            assertTrue(page.contains("Doc &lt;1&gt;"));
        }

        @Test
        void a_missing_side_and_a_differing_chart_are_shown_as_such() {
            var page = SideBySidePage.build("Doc", List.of(new SideBySidePage.Report("Tab", "Tab.baseline.html", null, "Tab.baseline.pdf", "Tab.clone.pdf",
                    List.of(new SideBySidePage.Chart("Revenue", "Tab.chart_7.baseline.png", "Tab.chart_7.clone.png", false)))));

            assertTrue(page.contains("not available"));
            assertTrue(page.contains("<iframe src=\"Tab.clone.pdf\">"));
            assertTrue(page.contains("<img src=\"Tab.chart_7.clone.png\""));
            assertTrue(page.contains("image differs"));
        }
    }

    @Nested
    class VerifyMergeTests {
        @Test
        void a_match_stays_a_match_when_the_output_also_matches() {
            assertEquals("Match", VerifyCommand.merge("Match", "data and colours match", 0, 0).verdict());
        }

        @Test
        void an_output_difference_turns_a_match_into_different() {
            var result = VerifyCommand.merge("Match", "data and colours match", 1, 2);

            assertEquals("Different", result.verdict());
            assertEquals("displayed output: 1 difference(s), 2 to review", result.detail());
        }

        @Test
        void an_output_review_item_turns_a_match_into_review_and_keeps_an_earlier_difference() {
            assertEquals("Review", VerifyCommand.merge("Match", "data and colours match", 0, 1).verdict());

            var result = VerifyCommand.merge("Different", "2 difference(s), 0 to review", 0, 1);
            assertEquals("Different", result.verdict());
            assertTrue(result.detail().contains("2 difference(s), 0 to review; displayed output"));
        }
    }
}
