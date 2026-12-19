package webisourceinventory;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Predicate;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import webisourceinventory.Models.AlerterCondition;
import webisourceinventory.Models.AlerterDetail;
import webisourceinventory.Models.AlerterRule;
import webisourceinventory.Models.DataProviderRef;
import webisourceinventory.Models.DictionaryObject;
import webisourceinventory.Models.DocumentRef;
import webisourceinventory.Models.ElementRef;
import webisourceinventory.Models.IdText;
import webisourceinventory.Models.ObjectMapping;
import webisourceinventory.Models.PaletteRef;
import webisourceinventory.Models.ParameterAsk;
import webisourceinventory.Models.QueryPlanDetail;
import webisourceinventory.Models.ReportRef;
import webisourceinventory.Models.VariableDetail;

/**
 * Pure parsers for the Raylight XML payloads. Elements are matched by local name so that a
 * namespace on the root (which varies by endpoint) does not matter.
 * Shapes are taken from sbo43sp2_webi_restws_dg_en.pdf: 8.1.2, 8.6.1, 8.6.2, 6.6.1.
 */
public final class RaylightXml {
    private RaylightXml() {
    }

    /** Thrown when a payload is not well-formed XML. */
    public static final class XmlParseException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public XmlParseException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    // ---- DOM helpers, also used by XmlFlattener and RaylightClient ----

    /** Parses XML with namespaces on and DTDs refused, so an entity in a server answer cannot read local files. */
    public static Element parse(String xml) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new org.xml.sax.ErrorHandler() {
                @Override
                public void warning(org.xml.sax.SAXParseException exception) {
                    // Warnings do not stop the parse and are not worth printing.
                }

                @Override
                public void error(org.xml.sax.SAXParseException exception) throws SAXException {
                    throw exception;
                }

                @Override
                public void fatalError(org.xml.sax.SAXParseException exception) throws SAXException {
                    throw exception;
                }
            });
            return builder.parse(new InputSource(new StringReader(xml))).getDocumentElement();
        } catch (SAXException | IOException ex) {
            throw new XmlParseException(ex.getMessage(), ex);
        } catch (ParserConfigurationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public static String localName(Element e) {
        var name = e.getLocalName();
        return name != null ? name : e.getNodeName();
    }

    /** The attribute's value, or null when the element does not have it. */
    public static String attr(Element e, String name) {
        return e.hasAttribute(name) ? e.getAttribute(name) : null;
    }

    public static String attrOrEmpty(Element e, String name) {
        var value = attr(e, name);
        return value == null ? "" : value;
    }

    /** All text inside the element, at any depth. */
    public static String value(Element e) {
        return e.getTextContent();
    }

    /** The child elements, in order. */
    public static List<Element> elements(Element parent) {
        var list = new ArrayList<Element>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element child) {
                list.add(child);
            }
        }

        return list;
    }

    public static List<Element> elements(Element parent, String localName) {
        return elements(parent).stream().filter(e -> localName(e).equals(localName)).toList();
    }

    /** Every element below this one, in document order, not including itself. */
    public static List<Element> descendants(Element root) {
        var list = new ArrayList<Element>();
        collect(root, list);
        return list;
    }

    public static List<Element> descendants(Element root, String localName) {
        return descendants(root).stream().filter(e -> localName(e).equals(localName)).toList();
    }

    /** This element and every element below it, in document order. */
    public static List<Element> descendantsAndSelf(Element root) {
        var list = new ArrayList<Element>();
        list.add(root);
        collect(root, list);
        return list;
    }

    private static void collect(Element parent, List<Element> list) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element child) {
                list.add(child);
                collect(child, list);
            }
        }
    }

    public static Element firstChild(Element parent, String localName) {
        for (var e : elements(parent)) {
            if (localName(e).equals(localName)) {
                return e;
            }
        }

        return null;
    }

    /** Escapes text for use inside an element or a double-quoted attribute. */
    public static String escape(String text) {
        var sb = new StringBuilder(text.length());
        for (var i = 0; i < text.length(); i++) {
            var c = text.charAt(i);
            switch (c) {
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '&' -> sb.append("&amp;");
                case '"' -> sb.append("&quot;");
                default -> sb.append(c);
            }
        }

        return sb.toString();
    }

    // ---- Parsers ----

    /** The LogonToken attr of a logon answer; null when absent. */
    public static String parseLogonToken(String xml) {
        for (var e : descendantsAndSelf(parse(xml))) {
            if (localName(e).equals("attr") && "LogonToken".equals(attr(e, "name"))) {
                return Text.trim(value(e));
            }
        }

        return null;
    }

    public static List<DocumentRef> parseDocuments(String xml) {
        return descendantsAndSelf(parse(xml)).stream().filter(named("document"))
                .map(e -> new DocumentRef(Integer.parseInt(child(e, "id")), child(e, "name"), child(e, "folderId")))
                .toList();
    }

    public static List<DataProviderRef> parseDataProviders(String xml) {
        return descendantsAndSelf(parse(xml)).stream().filter(named("dataprovider"))
                .map(e -> new DataProviderRef(child(e, "id"), child(e, "name"), child(e, "dataSourceId"), child(e, "dataSourceType")))
                .toList();
    }

    public static List<DictionaryObject> parseDictionary(String xml) {
        return descendantsAndSelf(parse(xml)).stream().filter(named("expression"))
                .map(e -> new DictionaryObject(
                        child(e, "id"),
                        child(e, "name"),
                        child(e, "dataSourceObjectId"),
                        attrOrEmpty(e, "dataType"),
                        attrOrEmpty(e, "qualification")))
                .toList();
    }

    public static List<ObjectMapping> parseMappings(String xml) {
        return descendantsAndSelf(parse(xml)).stream().filter(named("mapping"))
                .map(e -> new ObjectMapping(attrOrEmpty(e, "status"), grandChild(e, "source", "id"), grandChild(e, "target", "id")))
                .toList();
    }

    /** The ID in a &lt;success&gt;&lt;id&gt; creation response; empty when absent. */
    public static String parseCreatedId(String xml) {
        var root = parse(xml);
        return localName(root).equals("success") ? child(root, "id") : "";
    }

    public static List<String> parseAlerterIds(String xml) {
        return parseIds(xml, "alerter");
    }

    public static AlerterDetail parseAlerter(String xml) {
        var root = parse(xml);
        var rules = new ArrayList<AlerterRule>();
        for (var rule : elements(root, "rule")) {
            var conditions = new ArrayList<AlerterCondition>();
            for (var c : descendants(rule, "condition")) {
                var target = firstChild(c, "target");
                conditions.add(new AlerterCondition(
                        attrOrEmpty(c, "expressionId"),
                        attrOrEmpty(c, "operator"),
                        // Operand text is kept untrimmed: leading/trailing spaces are the thing being looked for.
                        elements(c, "operand").stream().map(RaylightXml::value).toList(),
                        target == null ? "" : attrOrEmpty(target, "expressionId")));
            }

            var styles = descendants(rule, "style");
            var colours = new LinkedHashSet<String>();
            if (!styles.isEmpty()) {
                for (var e : descendantsAndSelf(styles.get(0))) {
                    var rgb = attr(e, "rgb");
                    if (rgb != null) {
                        colours.add(rgb);
                    }
                }
            }

            var expression = firstChild(rule, "expression");
            var formula = expression == null ? "" : value(expression);
            rules.add(new AlerterRule(conditions, formula, List.copyOf(colours)));
        }

        return new AlerterDetail(child(root, "id"), child(root, "name"), rules);
    }

    /**
     * A PUT .../parameters response: either &lt;success&gt; (refreshed) or the parameters still to be answered
     * (REST guide 8.10.2). Returns null when refreshed.
     */
    public static List<ParameterAsk> parseRefreshResponse(String xml) {
        var root = parse(xml);
        if (localName(root).equals("success")) {
            return null;
        }

        var asks = new ArrayList<ParameterAsk>();
        for (var p : descendants(root, "parameter")) {
            var previous = descendants(p, "previous");
            var values = previous.isEmpty()
                    ? List.<IdText>of()
                    : elements(previous.get(0), "value").stream().map(v -> new IdText(attrOrEmpty(v, "id"), value(v))).toList();
            asks.add(new ParameterAsk(child(p, "id"), child(p, "name"), attrOrEmpty(p, "type"), "true".equals(attr(p, "optional")), values));
        }

        return asks;
    }

    public static List<String> parseVariableIds(String xml) {
        return parseIds(xml, "variable");
    }

    public static VariableDetail parseVariable(String xml) {
        var root = parse(xml);
        var definition = firstChild(root, "definition");
        return new VariableDetail(child(root, "id"), child(root, "name"),
                attrOrEmpty(root, "dataType"), attrOrEmpty(root, "qualification"),
                definition == null ? "" : value(definition));
    }

    public static List<ReportRef> parseReports(String xml) {
        return descendantsAndSelf(parse(xml)).stream().filter(named("report"))
                .map(e -> new ReportRef(child(e, "id"), child(e, "name")))
                .toList();
    }

    /**
     * The elements of a report. Colours is every rgb value inside the element, in document order.
     * The plain list carries none; a list requested with allInfo=true carries each element's style
     * (REST guide 8.4.2, "Using allInfo=true").
     */
    public static List<ElementRef> parseElements(String xml, String reportName) {
        return descendantsAndSelf(parse(xml)).stream().filter(named("element"))
                .map(e -> new ElementRef(reportName, child(e, "id"), attrOrEmpty(e, "type"), child(e, "name"),
                        descendants(e).stream().map(d -> attr(d, "rgb")).filter(rgb -> rgb != null).toList()))
                .toList();
    }

    public static List<PaletteRef> parsePalettes(String xml) {
        return descendantsAndSelf(parse(xml)).stream().filter(named("palette"))
                .map(e -> new PaletteRef(child(e, "id"), child(e, "name"), descendants(e, "color").size()))
                .toList();
    }

    /** The SQL of a data provider (REST guide 8.6.11): the statements in order, and how they are combined. */
    public static QueryPlanDetail parseQueryPlan(String xml) {
        var root = parse(xml);
        var statements = descendants(root, "statement").stream().map(e -> Text.trim(value(e))).toList();
        var shape = String.join(",", elements(root).stream().map(RaylightXml::shape).toList());
        return new QueryPlanDetail("true".equals(attr(root, "custom")), shape, statements);
    }

    private static String shape(Element e) {
        var children = elements(e);
        return children.isEmpty()
                ? localName(e)
                : localName(e) + "(" + String.join(",", children.stream().map(RaylightXml::shape).toList()) + ")";
    }

    /** A &lt;property key="..."&gt; value of a data provider, such as the "sql" of a free-hand SQL provider; empty when absent. */
    public static String parseProperty(String xml, String key) {
        for (var e : descendantsAndSelf(parse(xml))) {
            if (localName(e).equals("property") && key.equals(attr(e, "key"))) {
                return value(e);
            }
        }

        return "";
    }

    /** The &lt;id&gt; of every element with the given name, for example every "link" of a links list. */
    public static List<String> parseIds(String xml, String elementName) {
        return descendantsAndSelf(parse(xml)).stream().filter(named(elementName))
                .map(e -> child(e, "id"))
                .filter(id -> !id.isEmpty())
                .toList();
    }

    /** The number of elements with the given name anywhere in the payload. */
    public static int count(String xml, String elementName) {
        return (int) descendantsAndSelf(parse(xml)).stream().filter(named(elementName)).count();
    }

    private static Predicate<Element> named(String localName) {
        return e -> localName(e).equals(localName);
    }

    private static String child(Element parent, String localName) {
        var child = firstChild(parent, localName);
        return child == null ? "" : Text.trim(value(child));
    }

    private static String grandChild(Element parent, String childName, String grandChildName) {
        var child = firstChild(parent, childName);
        return child == null ? "" : child(child, grandChildName);
    }
}
