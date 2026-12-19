package webisourceinventory;

import java.util.List;
import webisourceinventory.Models.AlerterCondition;
import webisourceinventory.Models.AlerterDetail;
import webisourceinventory.Models.AlerterRule;
import webisourceinventory.Models.DataProviderInventory;
import webisourceinventory.Models.DataProviderRef;
import webisourceinventory.Models.DictionaryObject;
import webisourceinventory.Models.DocumentInventory;
import webisourceinventory.Models.DocumentRef;
import webisourceinventory.Models.ObjectMapping;

/** Test data shared by the policy and comparer tests. */
final class Build {
    static final String YELLOW = "#ffff00";

    private Build() {
    }

    static DocumentInventory doc(DataProviderInventory... providers) {
        var doc = new DocumentInventory(new DocumentRef(1, "Doc", "7"));
        doc.dataProviders.addAll(List.of(providers));
        return doc;
    }

    /** An in-scope UNX provider with a String object DO1 (City) and a Numeric object DO2 (Amount). */
    static DataProviderInventory unx(String cityStatus, String amountStatus, String id) {
        return new DataProviderInventory(new DataProviderRef(id, "Query 1", "6191", "unx"), true,
                List.of(new DictionaryObject(id + ".DO1", "City", "DS0.DO12", "String", "Dimension"),
                        new DictionaryObject(id + ".DO2", "Amount", "DS0.DO84", "Numeric", "Measure")),
                List.of(new ObjectMapping(cityStatus, "DS0.DO12", cityStatus.equals("Not found") ? "" : "DS1.DO12"),
                        new ObjectMapping(amountStatus, "DS0.DO84", "DS1.DO84")));
    }

    static DataProviderInventory unx() {
        return unx("Ok", "Ok", "DP0");
    }

    static DataProviderInventory other(String type) {
        return new DataProviderInventory(new DataProviderRef("DP9", "Other", "77", type), false);
    }

    static AlerterDetail alerter(String expressionId, String operand, boolean coloured, String name) {
        return new AlerterDetail("1", name, List.of(new AlerterRule(
                List.of(new AlerterCondition(expressionId, "Equal", List.of(operand), "")), "", coloured ? List.of(YELLOW) : List.of())));
    }

    static AlerterDetail alerter(String expressionId, String operand) {
        return alerter(expressionId, operand, true, "Hot");
    }
}
