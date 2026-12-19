package webisourceinventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import webisourceinventory.Models.AlerterDetail;
import webisourceinventory.Models.AlerterRule;
import webisourceinventory.Models.ColourRisk;
import webisourceinventory.Models.DataProviderInventory;
import webisourceinventory.Models.DataProviderRef;
import webisourceinventory.Models.DictionaryObject;
import webisourceinventory.Models.DocumentInventory;
import webisourceinventory.Models.ElementRef;
import webisourceinventory.Models.Finding;
import webisourceinventory.Models.PaletteRef;
import webisourceinventory.Models.ProviderObject;
import webisourceinventory.Models.Readiness;
import webisourceinventory.Models.ReportRef;
import webisourceinventory.Models.VariableDetail;

class PolicyTest {
    @Nested
    class ReadinessClassifierTests {
        @Test
        void all_ok_is_auto() {
            assertEquals(Readiness.Auto, ReadinessClassifier.classify(Build.doc(Build.unx())).readiness());
        }

        @Test
        void free_hand_sql_beside_a_clean_unx_provider_does_not_block_auto() {
            assertEquals(Readiness.Auto, ReadinessClassifier.classify(Build.doc(Build.unx(), Build.other("fhsql"))).readiness());
        }

        @ParameterizedTest
        @ValueSource(strings = {"fhsql", "excel", "unv"})
        void no_in_scope_provider_is_out_of_scope(String type) {
            assertEquals(Readiness.OutOfScope, ReadinessClassifier.classify(Build.doc(Build.other(type))).readiness());
        }

        @ParameterizedTest
        @ValueSource(strings = {"Not found", "Ambiguous", "SomethingNew"})
        void any_mapping_that_is_not_ok_is_manual(String status) {
            assertEquals(Readiness.Manual, ReadinessClassifier.classify(Build.doc(Build.unx(status, "Ok", "DP0"))).readiness());
        }

        @Test
        void not_found_is_reported_ahead_of_ambiguous() {
            var result = ReadinessClassifier.classify(Build.doc(Build.unx("Not found", "Ambiguous", "DP0")));

            assertEquals(Readiness.Manual, result.readiness());
            assertTrue(result.reason().contains("removed"));
        }

        @Test
        void in_scope_provider_without_mappings_is_manual() {
            var empty = new DataProviderInventory(new DataProviderRef("DP0", "Q", "6191", "unx"), true);

            assertEquals(Readiness.Manual, ReadinessClassifier.classify(Build.doc(empty)).readiness());
        }

        @Test
        void high_colour_risk_blocks_auto() {
            var doc = Build.doc(Build.unx());
            doc.alerters.add(Build.alerter("DP0.DO1", "A  "));

            var result = ReadinessClassifier.classify(doc);

            assertEquals(Readiness.Manual, result.readiness());
            assertTrue(result.reason().contains("colour"));
        }

        @Test
        void review_colour_risk_and_uninspected_alerters_do_not_block_auto() {
            var doc = Build.doc(Build.unx());
            doc.alerters.add(Build.alerter("DP0.DO1", "A"));
            doc.alertersUnavailable = true;

            assertEquals(Readiness.Auto, ReadinessClassifier.classify(doc).readiness());
        }
    }

    @Nested
    class ColourRiskReportTests {
        private ColourRisk single(DocumentInventory doc) {
            var risks = ColourRiskReport.evaluate(doc);
            assertEquals(1, risks.size());
            return risks.get(0);
        }

        private DocumentInventory with(AlerterDetail alerter, DataProviderInventory provider) {
            var doc = Build.doc(provider == null ? Build.unx() : provider, Build.other("fhsql"));
            doc.alerters.add(alerter);
            return doc;
        }

        @Test
        void padded_operand_is_high_and_keeps_the_object_details() {
            var risk = single(with(Build.alerter("DP0.DO1", "A  "), null));

            assertEquals(List.of("High", "City", "String", "[A  ]", Build.YELLOW), List.of(risk.risk(), risk.objectName(), risk.dataType(), risk.operands(), risk.colours()));
        }

        @Test
        void plain_string_comparison_is_review() {
            assertEquals("Review", single(with(Build.alerter("DP0.DO1", "A"), null)).risk());
        }

        @Test
        void numeric_comparison_is_low() {
            assertEquals("Low", single(with(Build.alerter("DP0.DO2", "2000000"), null)).risk());
        }

        @Test
        void rule_without_colour_is_none_even_with_a_padded_operand() {
            assertEquals("None", single(with(Build.alerter("DP0.DO1", "A  ", false, "Hot"), null)).risk());
        }

        @ParameterizedTest
        @ValueSource(strings = {"Ambiguous", "Not found"})
        void object_with_a_bad_mapping_is_high(String status) {
            assertEquals("High", single(with(Build.alerter("DP0.DO2", "5"), Build.unx("Ok", status, "DP0"))).risk());
        }

        @Test
        void object_on_a_provider_that_is_not_moved_is_none() {
            assertEquals("None", single(with(Build.alerter("DP9.DO1", "A  "), null)).risk());
        }

        @Test
        void condition_on_a_variable_is_review() {
            assertEquals("Review", single(with(Build.alerter("L3", "X"), null)).risk());
        }

        @ParameterizedTest
        @CsvSource(value = {
            "=[City]=\"NY \"|High",
            "=If([City] InList(\"NY \";\"LA\");1;0)|High",
            "=[City]=\"NY\"|Review",
            "=\"A\" + \"B\"|Review",            // the gap between two literals is not a literal
            "=[City]+\" - \"+[State]|Review",    // concatenated text
            "=\"Created by \"|Review"},          // the leading = is not a comparison
            delimiter = '|', quoteCharacter = '\'')
        void formula_rule_is_rated_by_its_literals(String formula, String expected) {
            var doc = with(new AlerterDetail("1", "F", List.of(new AlerterRule(List.of(), formula, List.of(Build.YELLOW)))), null);

            var risk = single(doc);

            assertEquals(List.of("AlerterFormula", expected), List.of(risk.kind(), risk.risk()));
        }

        @Test
        void missing_alerter_endpoint_is_unknown_and_palettes_are_info() {
            var doc = Build.doc(Build.unx());
            doc.alertersUnavailable = true;
            doc.palettes.add(new PaletteRef("p1", "custom", 2));

            assertEquals(List.of("Unknown", "Info"), ColourRiskReport.evaluate(doc).stream().map(ColourRisk::risk).toList());
        }
    }

    @Nested
    class ClonePolicyTests {
        @ParameterizedTest
        @CsvSource({"Auto,true", "Manual,true", "OutOfScope,false", "Error,false", "'',false"})
        void only_auto_and_manual_are_cloned(String readiness, boolean expected) {
            assertEquals(expected, ClonePolicy.shouldClone(Map.of("Readiness", readiness)));
        }

        @Test
        void a_row_without_a_readiness_column_is_not_cloned() {
            assertFalse(ClonePolicy.shouldClone(Map.of()));
        }
    }

    @Nested
    class SnapshotComparerTests {
        private final Set<String> noCharObjects = Set.of();

        /** A document with one provider, one variable, one alerter on City, one palette and two elements. */
        private DocumentSnapshot snapshot(String dp, String cityType, String formula, String alerterExpression, String colour14, boolean secondElement) {
            var snapshot = new DocumentSnapshot(1);
            snapshot.objects.add(new ProviderObject("Query 1", new DictionaryObject(dp + ".DO1", "City", "DS0.DO12", cityType, "Dimension")));
            snapshot.objects.add(new ProviderObject("Query 1", new DictionaryObject(dp + ".DO2", "Status", "DS0.DO13", "String", "Dimension")));
            snapshot.variables.add(new VariableDetail("L1", "V1", "String", "Dimension", formula));
            snapshot.alerters.add(Build.alerter(alerterExpression == null ? dp + ".DO1" : alerterExpression, "NY"));
            snapshot.palettes.add(new PaletteRef("p", "P1", 1));
            snapshot.reports.add(new ReportRef("1", "Tab A"));
            snapshot.elements.add(new ElementRef("Tab A", "14", "Cell", "B", List.of(colour14, "#000000")));
            if (secondElement) {
                snapshot.elements.add(new ElementRef("Tab A", "16", "Cell", "B", List.of("#00ff00")));
            }

            return snapshot;
        }

        private DocumentSnapshot snapshot() {
            return snapshot("DP0", "String", "=[City]+\"x\"", null, "#ff00ff", true);
        }

        private Finding single(List<Finding> findings) {
            assertEquals(1, findings.size(), findings.toString());
            return findings.get(0);
        }

        @Test
        void renumbered_provider_ids_alone_are_clean() {
            assertTrue(SnapshotComparer.compare(snapshot(), snapshot("DP2", "String", "=[City]+\"x\"", null, "#ff00ff", true), true, noCharObjects).isEmpty());
        }

        @Test
        void changed_object_type_is_high() {
            var finding = single(SnapshotComparer.compare(snapshot(), snapshot("DP0", "Numeric", "=[City]+\"x\"", null, "#ff00ff", true), false, noCharObjects));

            assertEquals(List.of("High", "Object", "[Query 1].[City]"), List.of(finding.severity(), finding.area(), finding.item()));
        }

        @Test
        void dropped_object_is_high() {
            var clone = snapshot();
            clone.objects.remove(1);

            var finding = single(SnapshotComparer.compare(snapshot(), clone, false, noCharObjects));

            assertEquals(List.of("High", "Object", "[Query 1].[Status]"), List.of(finding.severity(), finding.area(), finding.item()));
        }

        @Test
        void changed_formula_is_high() {
            var finding = single(SnapshotComparer.compare(snapshot(), snapshot("DP0", "String", "=[Town]+\"x\"", null, "#ff00ff", true), false, noCharObjects));

            assertEquals(List.of("High", "Variable"), List.of(finding.severity(), finding.area()));
        }

        @Test
        void alerter_left_on_an_old_id_is_reported_as_unbound() {
            var findings = SnapshotComparer.compare(snapshot(), snapshot("DP2", "String", "=[City]+\"x\"", "DP0.DO1", "#ff00ff", true), false, noCharObjects);

            findings.forEach(f -> assertEquals(List.of("High", "Alerter"), List.of(f.severity(), f.area())));
            assertTrue(findings.stream().anyMatch(f -> f.detail().contains("no longer bound")));
        }

        @Test
        void static_colour_change_is_only_seen_by_a_deep_comparison() {
            var clone = snapshot("DP0", "String", "=[City]+\"x\"", null, "#ffffff", true);

            assertTrue(SnapshotComparer.compare(snapshot(), clone, false, noCharObjects).isEmpty());
            var finding = single(SnapshotComparer.compare(snapshot(), clone, true, noCharObjects));
            assertEquals(List.of("High", "Colour"), List.of(finding.severity(), finding.area()));
        }

        @Test
        void missing_element_is_high() {
            var finding = single(SnapshotComparer.compare(snapshot(), snapshot("DP0", "String", "=[City]+\"x\"", null, "#ff00ff", false), false, noCharObjects));

            assertEquals(List.of("High", "Element"), List.of(finding.severity(), finding.area()));
        }

        @Test
        void padded_literal_and_char_objects_are_review_only() {
            var formula = "=If([Status]=\"A  \";1;0)";
            var charObjects = SnapshotComparer.caseInsensitiveSet(List.of("status", "City"));

            var findings = SnapshotComparer.compare(snapshot("DP0", "String", formula, null, "#ff00ff", true),
                    snapshot("DP0", "String", formula, null, "#ff00ff", true), false, charObjects);

            findings.forEach(f -> assertEquals("Review", f.severity()));
            assertTrue(findings.stream().anyMatch(f -> f.area().equals("Variable") && f.detail().contains("trailing spaces") && f.detail().contains("\"A  \"")));
            assertTrue(findings.stream().anyMatch(f -> f.area().equals("Variable") && f.detail().contains("former CHAR")));
            assertTrue(findings.stream().anyMatch(f -> f.area().equals("Alerter") && f.detail().contains("City")));
        }

        @Test
        void text_with_spaces_that_is_not_compared_is_not_flagged() {
            var formula = "=\"Total: \" + [City] + \" \" + Fill(\" \";30)";

            assertTrue(SnapshotComparer.compare(snapshot("DP0", "String", formula, null, "#ff00ff", true),
                    snapshot("DP0", "String", formula, null, "#ff00ff", true), false, noCharObjects).isEmpty());
        }

        @Test
        void alerter_the_original_could_not_resolve_either_is_not_reported_as_unbound() {
            // The condition points at an object neither snapshot knows, e.g. a provider whose dictionary was not read.
            var original = snapshot("DP0", "String", "=[City]+\"x\"", "DP9.DO1", "#ff00ff", true);
            var clone = snapshot("DP0", "String", "=[City]+\"x\"", "DP9.DO1", "#ff00ff", true);

            assertTrue(SnapshotComparer.compare(original, clone, false, noCharObjects).isEmpty());
        }

        @Test
        void alerter_on_a_non_unx_provider_object_resolves_and_is_clean() {
            var original = snapshot("DP0", "String", "=[City]+\"x\"", "DP9.DO1", "#ff00ff", true);
            var clone = snapshot("DP2", "String", "=[City]+\"x\"", "DP9.DO1", "#ff00ff", true);
            var excel = new ProviderObject("Sheet 1", new DictionaryObject("DP9.DO1", "Region", "", "String", "Dimension"));
            original.objects.add(excel);
            clone.objects.add(excel);

            assertTrue(SnapshotComparer.compare(original, clone, false, noCharObjects).isEmpty());
        }

        @Test
        void uninspected_alerters_are_info_and_hide_no_other_finding() {
            var clone = snapshot("DP0", "Numeric", "=[City]+\"x\"", null, "#ff00ff", true);
            clone.alertersUnavailable = true;

            var findings = SnapshotComparer.compare(snapshot(), clone, false, noCharObjects);

            assertEquals(List.of("High", "Info"), findings.stream().map(Finding::severity).sorted().toList());
        }
    }
}
