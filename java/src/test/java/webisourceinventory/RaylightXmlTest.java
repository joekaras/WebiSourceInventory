package webisourceinventory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import webisourceinventory.Models.DataProviderRef;
import webisourceinventory.Models.DictionaryObject;
import webisourceinventory.Models.DocumentRef;
import webisourceinventory.Models.IdText;
import webisourceinventory.Models.ObjectMapping;
import webisourceinventory.Models.PaletteRef;
import webisourceinventory.Models.ReportRef;
import webisourceinventory.Models.VariableDetail;

/** Parser tests. The XML samples follow the examples in sbo43sp2_webi_restws_dg_en.pdf. */
class RaylightXmlTest {
    @Test
    void parseLogonToken_reads_namespaced_attr() {
        var xml = "<attrs xmlns=\"http://www.sap.com/rws/bip\"><attr name=\"userName\" type=\"string\">u</attr><attr name=\"LogonToken\" type=\"string\"> TOK=1,2 </attr></attrs>";

        assertEquals("TOK=1,2", RaylightXml.parseLogonToken(xml));
    }

    @Test
    void parseLogonToken_returns_null_when_absent() {
        assertNull(RaylightXml.parseLogonToken("<attrs><attr name=\"userName\">u</attr></attrs>"));
    }

    @Test
    void parseDocuments_reads_id_name_folder() {
        var xml = "<documents><document><id>6804</id><cuid>A</cuid><name>Doc, one</name><folderId>7611</folderId></document><document><id>6861</id><name>Two</name></document></documents>";

        assertEquals(List.of(new DocumentRef(6804, "Doc, one", "7611"), new DocumentRef(6861, "Two", "")), RaylightXml.parseDocuments(xml));
    }

    @Test
    void parseDataProviders_reads_type_and_source() {
        var xml = "<dataproviders><dataprovider><id>DP0</id><name>Query 1</name><dataSourceId>6187</dataSourceId><dataSourceType>unv</dataSourceType></dataprovider>"
                + "<dataprovider><id>DP1</id><name>Query 2</name><dataSourceId>6191</dataSourceId><dataSourceType>unx</dataSourceType></dataprovider></dataproviders>";

        assertEquals(List.of(new DataProviderRef("DP0", "Query 1", "6187", "unv"), new DataProviderRef("DP1", "Query 2", "6191", "unx")),
                RaylightXml.parseDataProviders(xml));
    }

    @Test
    void parseDictionary_reads_attributes_and_ids() {
        var xml = """
                <dataprovider><id>DP1</id><dictionary>
                  <expression dataType="String" qualification="Dimension"><id>DP1.DO1</id><name>City</name><dataSourceObjectId>AZ_CITY</dataSourceObjectId></expression>
                  <expression dataType="Numeric" qualification="Measure" highPrecision="true"><id>DP1.DO5c</id><name>Order Amount</name><dataSourceObjectId>MCWZ</dataSourceObjectId></expression>
                </dictionary></dataprovider>
                """;

        assertEquals(List.of(new DictionaryObject("DP1.DO1", "City", "AZ_CITY", "String", "Dimension"),
                        new DictionaryObject("DP1.DO5c", "Order Amount", "MCWZ", "Numeric", "Measure")),
                RaylightXml.parseDictionary(xml));
    }

    @Test
    void parseMappings_reads_all_three_statuses() {
        var xml = """
                <mappings><content>
                  <mapping status="Ok"><source><id>DS0.DO12</id></source><target><id>DS1.DO12</id></target></mapping>
                  <mapping status="Ambiguous"><source><id>DS0.DO84</id></source><target><id>DS1.DO6</id></target></mapping>
                  <mapping status="Not found"><source><id>DS0.DO99</id></source><target/></mapping>
                </content></mappings>
                """;

        assertEquals(List.of(new ObjectMapping("Ok", "DS0.DO12", "DS1.DO12"), new ObjectMapping("Ambiguous", "DS0.DO84", "DS1.DO6"),
                new ObjectMapping("Not found", "DS0.DO99", "")), RaylightXml.parseMappings(xml));
    }

    @ParameterizedTest
    @CsvSource(value = {
        "<success><message>created</message><id>5875</id></success>|5875",
        "<error><message>no</message><id>1</id></error>|",
        "<success><message>created</message></success>|"}, delimiter = '|')
    void parseCreatedId_only_trusts_success(String xml, String expected) {
        assertEquals(expected == null ? "" : expected, RaylightXml.parseCreatedId(xml));
    }

    @Test
    void parseAlerter_keeps_operand_whitespace_and_collects_colours() {
        var xml = """
                <alerter><id>3</id><name>Hot</name>
                  <rule>
                    <conditions>
                      <condition expressionId="DP0.DO93" operator="Equal"><operand>A  </operand><operand>B</operand></condition>
                      <condition expressionId="DP0.DO94" operator="Greater"><target expressionId="DP0.DO95"/></condition>
                    </conditions>
                    <action><data><formula type="HyperLink">x</formula></data>
                      <style><border><top rgb="#800000"/></border><background><color rgb="#ffff00"/></background><font rgb="#ff0000"/><font rgb="#ff0000"/></style>
                    </action>
                  </rule>
                  <rule><expression>=[City]="NY "</expression></rule>
                </alerter>
                """;

        var alerter = RaylightXml.parseAlerter(xml);

        assertEquals("3", alerter.id());
        assertEquals("Hot", alerter.name());
        assertEquals(2, alerter.rules().size());

        var first = alerter.rules().get(0);
        assertEquals(List.of("A  ", "B"), first.conditions().get(0).operands());
        assertEquals("Equal", first.conditions().get(0).operator());
        assertEquals("DP0.DO95", first.conditions().get(1).targetExpressionId());
        assertEquals(List.of("#800000", "#ffff00", "#ff0000"), first.colours()); // distinct, in document order
        assertEquals("", first.formula());

        var second = alerter.rules().get(1);
        assertTrue(second.conditions().isEmpty());
        assertTrue(second.colours().isEmpty());
        assertEquals("=[City]=\"NY \"", second.formula());
    }

    @Test
    void parseAlerterIds_and_palettes() {
        assertEquals(List.of("1", "2"), RaylightXml.parseAlerterIds("<alerters><alerter><id>1</id><name>a</name></alerter><alerter><id>2</id></alerter></alerters>"));

        var palettes = RaylightXml.parsePalettes("<palettes><palette><id>p1</id><name>custom 1</name><colors><color rgb=\"#5b5b5b\" alpha=\"100\"/><color rgb=\"#d2d2d2\" alpha=\"100\"/></colors></palette></palettes>");
        assertEquals(List.of(new PaletteRef("p1", "custom 1", 2)), palettes);
    }

    @Test
    void parseVariable_reads_definition_untrimmed() {
        var xml = "<variable dataType=\"Numeric\" qualification=\"Measure\"><id>L9</id><name>Threshold Max</name><formulaLanguageId>[Threshold Max]</formulaLanguageId><definition>=[A]*(1+[B])</definition></variable>";

        assertEquals(new VariableDetail("L9", "Threshold Max", "Numeric", "Measure", "=[A]*(1+[B])"), RaylightXml.parseVariable(xml));
        assertEquals(List.of("L6", "L7"), RaylightXml.parseVariableIds("<variables><variable><id>L6</id><name>a</name></variable><variable><id>L7</id><name>b</name></variable></variables>"));
    }

    @Test
    void parseElements_with_allInfo_collects_each_elements_own_colours_in_order() {
        // Shape of GET .../elements?allInfo=true (REST guide 8.4.2).
        var xml = """
                <elements>
                  <element type="PageZone"><id>1</id><name>Body</name>
                    <style><border><top thickness="None" rgb="#000000" style="None"/><bottom thickness="None" rgb="#000000" style="None"/></border>
                      <background><color rgb="#ffffff"/></background></style>
                  </element>
                  <element type="VTable"><id>7</id><name>Block 1</name><parentId>1</parentId>
                    <style><background><color rgb="#ff00ff"/></background></style>
                    <content><alternateColor frequency="2" rgb="#f8fbfc"/></content>
                  </element>
                </elements>
                """;

        var elements = RaylightXml.parseElements(xml, "Tab A");

        assertEquals(List.of("#000000", "#000000", "#ffffff"), elements.get(0).colours());
        assertEquals(List.of("#ff00ff", "#f8fbfc"), elements.get(1).colours()); // includes colours outside <style>
        assertEquals(List.of("7", "VTable", "Block 1"), List.of(elements.get(1).id(), elements.get(1).type(), elements.get(1).name()));
    }

    @Test
    void parseElements_and_reports() {
        assertEquals(List.of(new ReportRef("1", "Cross Tab View")),
                RaylightXml.parseReports("<reports><report><id>1</id><name>Cross Tab View</name><reference>1.RS</reference></report></reports>"));

        var elements = RaylightXml.parseElements("<elements><element type=\"Cell\"><id>14</id><name>Block 2</name></element><element type=\"VTable\"><id>16</id></element></elements>", "Tab A");
        assertEquals(2, elements.size());
        assertEquals(List.of("Tab A", "14", "Cell", "Block 2"), List.of(elements.get(0).reportName(), elements.get(0).id(), elements.get(0).type(), elements.get(0).name()));
        assertEquals("VTable", elements.get(1).type());
        assertTrue(elements.get(0).colours().isEmpty());
    }

    @Test
    void parseRefreshResponse_success_means_refreshed() {
        assertNull(RaylightXml.parseRefreshResponse("<success><message>updated</message><id>1</id></success>"));
    }

    @Test
    void parseRefreshResponse_reads_previous_values_not_possible_values() {
        var xml = """
                <parameters>
                  <parameter optional="false" type="context"><id>0</id><name>Select a context</name>
                    <answer constrained="true" type="text">
                      <info cardinality="Single">
                        <values><value id="2">Reservations</value><value id="1">Sales</value></values>
                        <previous><value id="1">Sales</value></previous>
                      </info>
                    </answer>
                  </parameter>
                  <parameter optional="true" type="prompt"><id>1</id><name>Country</name><answer type="text"><info cardinality="Single"/></answer></parameter>
                </parameters>
                """;

        var asks = RaylightXml.parseRefreshResponse(xml);

        assertNotNull(asks);
        assertEquals(2, asks.size());
        assertEquals("0", asks.get(0).id());
        assertEquals("Select a context", asks.get(0).name());
        assertEquals("context", asks.get(0).type());
        assertFalse(asks.get(0).optional());
        assertEquals(List.of(new IdText("1", "Sales")), asks.get(0).previous());
        assertTrue(asks.get(1).optional());
        assertTrue(asks.get(1).previous().isEmpty());
    }

    @Test
    void a_document_type_declaration_is_refused() {
        var xml = "<?xml version=\"1.0\"?><!DOCTYPE d [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><documents><document><id>1</id><name>&x;</name></document></documents>";

        assertThrows(RaylightXml.XmlParseException.class, () -> RaylightXml.parseDocuments(xml));
    }
}
