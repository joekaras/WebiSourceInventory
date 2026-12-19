package webisourceinventory;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** The records shared by every stage. Import them with {@code import webisourceinventory.Models.*;}. */
public final class Models {
    private Models() {
    }

    /** One row of GET /documents. */
    public record DocumentRef(int id, String name, String folderId) {
        public DocumentRef withId(int newId) {
            return new DocumentRef(newId, name, folderId);
        }
    }

    /** One row of GET /documents/{id}/dataproviders. */
    public record DataProviderRef(String id, String name, String dataSourceId, String dataSourceType) {
    }

    /** One dictionary expression of GET /documents/{id}/dataproviders/{dpId}. */
    public record DictionaryObject(String id, String name, String dataSourceObjectId, String dataType, String qualification) {
    }

    /**
     * One mapping of GET /documents/{id}/dataproviders/mappings.
     * Status is "Ok", "Ambiguous" or "Not found" (REST guide 6.6.1). A "Not found" object is removed
     * from the document if the mapping is later POSTed.
     */
    public record ObjectMapping(String status, String sourceId, String targetId) {
    }

    /** One condition of an alerter rule (REST guide 8.1.17). ExpressionId is a dictionary ID such as DP0.DO93. */
    public record AlerterCondition(String expressionId, String operator, List<String> operands, String targetExpressionId) {
    }

    /** One rule of an alerter: either conditions or a formula, plus the rgb values its action applies. */
    public record AlerterRule(List<AlerterCondition> conditions, String formula, List<String> colours) {
    }

    public record AlerterDetail(String id, String name, List<AlerterRule> rules) {
    }

    /** One custom palette attached to the document (REST guide 8.1.14.3). */
    public record PaletteRef(String id, String name, int colourCount) {
    }

    /** A document variable with its formula (REST guide 8.1.15.3 and 8.1.15.4). */
    public record VariableDetail(String id, String name, String dataType, String qualification, String definition) {
    }

    public record ReportRef(String id, String name) {
    }

    /** One report element. Colours is filled only by a deep inspection: every rgb value in the element, in order. */
    public record ElementRef(String reportName, String id, String type, String name, List<String> colours) {
    }

    /** A previous answer to a prompt: the value's ID (may be empty) and its text. */
    public record IdText(String id, String text) {
    }

    /** A prompt or context the server asked for during a refresh, with the values it was last answered with. */
    public record ParameterAsk(String id, String name, String type, boolean optional, List<IdText> previous) {
    }

    /** Outcome of a refresh. Answers lists what each prompt/context was answered with, for a like-for-like check. */
    public record RefreshResult(boolean refreshed, String detail, String answers) {
    }

    /**
     * The SQL a data provider runs (REST guide 8.6.11). Shape is the tree of operators that combine the
     * statements, for example union(statement,statement). Custom is true when the SQL was edited by hand.
     */
    public record QueryPlanDetail(boolean custom, String shape, List<String> statements) {
    }

    /** A free-hand SQL provider: the connection it runs on and its statement (REST guide 8.6.2). */
    public record FreeHandSqlDetail(String provider, String connectionId, String sql) {
    }

    /** An XML payload compared as it is between the original and the clone, such as links or input controls. */
    public record XmlBlob(String area, String item, String xml) {
        public XmlBlob withXml(String newXml) {
            return new XmlBlob(area, item, newXml);
        }
    }

    /** One row of inspect_details.csv: a line found on one side only. Side is Original or Clone. */
    public record DetailLine(String area, String item, String side, String line) {
    }

    /** One row of inspect_findings.csv. Severity is High, Review or Info. */
    public record Finding(String severity, String area, String item, String detail) {
    }

    /** One row of colour_risks.csv. Risk is High, Review, Low, None, Info or Unknown. */
    public record ColourRisk(
            String kind, String id, String name, String expressionId, String objectName, String dataType,
            String operator, String operands, String colours, String risk, String reason) {
    }

    /** A dictionary object together with the name of the provider it belongs to. */
    public record ProviderObject(String provider, DictionaryObject object) {
    }

    public static final class DataProviderInventory {
        public final DataProviderRef dataProvider;

        /** True when this provider is a universe provider on one of the source data sources. */
        public final boolean inScope;

        public final List<DictionaryObject> dictionary;

        public final List<ObjectMapping> mappings;

        public DataProviderInventory(DataProviderRef dataProvider, boolean inScope, List<DictionaryObject> dictionary, List<ObjectMapping> mappings) {
            this.dataProvider = dataProvider;
            this.inScope = inScope;
            this.dictionary = dictionary == null ? List.of() : dictionary;
            this.mappings = mappings == null ? List.of() : mappings;
        }

        public DataProviderInventory(DataProviderRef dataProvider, boolean inScope) {
            this(dataProvider, inScope, List.of(), List.of());
        }
    }

    public static final class DocumentInventory {
        public final DocumentRef document;

        public final List<DataProviderInventory> dataProviders = new ArrayList<>();

        public final List<AlerterDetail> alerters = new ArrayList<>();

        public final List<PaletteRef> palettes = new ArrayList<>();

        /** True when the server answered 404 for the alerter list (the guide dates that endpoint 4.3). */
        public boolean alertersUnavailable;

        /** Set when any REST call for this document failed; the inventory is then incomplete. */
        public String error;

        public DocumentInventory(DocumentRef document) {
            this.document = document;
        }

        public Stream<ObjectMapping> allMappings() {
            return dataProviders.stream().flatMap(dp -> dp.mappings.stream());
        }

        public int countStatus(String status) {
            return (int) allMappings().filter(m -> m.status().equalsIgnoreCase(status)).count();
        }

        public int countType(String dataSourceType) {
            return (int) dataProviders.stream().filter(dp -> dp.dataProvider.dataSourceType().equalsIgnoreCase(dataSourceType)).count();
        }
    }

    public enum Readiness {
        /** Stage 2 may POST the default mapping without a person looking at it. */
        Auto,

        /** A person must review this document before any write stage touches it. */
        Manual,

        /** Nothing in this document points at a source data source. */
        OutOfScope,

        /** The inventory itself failed, so nothing can be concluded. */
        Error,
    }
}
