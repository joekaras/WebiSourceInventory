package webisourceinventory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;
import org.w3c.dom.Attr;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Turns XML into one line per element: its path from the root, its attributes in name order, and its text.
 * Two payloads with the same lines describe the same thing, whatever their namespaces and indentation.
 */
public final class XmlFlattener {
    private XmlFlattener() {
    }

    /** How {@link XmlFlattener} turns an XML payload into comparable lines. */
    public record Options(
            /* Attributes that identify an element. The first one present is put into the path, as in VTABLE[21]. */
            List<String> keyAttributes,
            /* Attributes left out, by local name: identifiers that legitimately differ between two documents. */
            Predicate<String> ignoreAttribute,
            /* Elements left out with everything below them, by local name. */
            Predicate<String> ignoreElement,
            /* Applied to every attribute value and text, for example to turn DP0.DO1 into an object name. */
            Function<String, String> mapValue) {

        public static Options defaults() {
            return new Options(List.of(), n -> false, n -> false, v -> v);
        }

        public Options withKeyAttributes(String... keys) {
            return new Options(List.of(keys), ignoreAttribute, ignoreElement, mapValue);
        }

        public Options withIgnoreAttribute(Predicate<String> ignore) {
            return new Options(keyAttributes, ignore, ignoreElement, mapValue);
        }

        public Options withIgnoreElement(Predicate<String> ignore) {
            return new Options(keyAttributes, ignoreAttribute, ignore, mapValue);
        }

        public Options withMapValue(Function<String, String> map) {
            return new Options(keyAttributes, ignoreAttribute, ignoreElement, map);
        }
    }

    /** One element of a flattened XML payload: its local name, and the line that describes it. */
    public record FlatLine(String element, String line) {
    }

    public static List<FlatLine> flatten(String xml) {
        return flatten(xml, Options.defaults());
    }

    public static List<FlatLine> flatten(String xml, Options options) {
        var lines = new ArrayList<FlatLine>();
        walk(RaylightXml.parse(xml), "", options == null ? Options.defaults() : options, lines);
        return lines;
    }

    private static void walk(Element element, String parentPath, Options options, List<FlatLine> lines) {
        var name = RaylightXml.localName(element);
        if (options.ignoreElement().test(name)) {
            return;
        }

        var attributes = new ArrayList<Attr>();
        var map = element.getAttributes();
        for (var i = 0; i < map.getLength(); i++) {
            var a = (Attr) map.item(i);
            if (!isNamespaceDeclaration(a)) {
                attributes.add(a);
            }
        }

        Attr key = null;
        for (var k : options.keyAttributes()) {
            key = attributes.stream().filter(a -> localName(a).equals(k)).findFirst().orElse(null);
            if (key != null) {
                break;
            }
        }

        var path = (parentPath.isEmpty() ? "" : parentPath + "/") + (key == null ? name : name + "[" + key.getValue() + "]");

        var line = new StringBuilder(path);
        final var keyAttribute = key;
        attributes.stream()
                .filter(a -> a != keyAttribute && !options.ignoreAttribute().test(localName(a)))
                .sorted(Comparator.comparing(XmlFlattener::localName))
                .forEach(a -> line.append(" @").append(localName(a)).append('=').append(options.mapValue().apply(a.getValue())));

        // Text of a leaf is kept exactly: leading and trailing spaces in a value are meaningful.
        // Text between child elements is indentation unless it has content.
        var children = RaylightXml.elements(element);
        var hasElements = !children.isEmpty();
        var text = new StringBuilder();
        for (Node n = element.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof org.w3c.dom.Text t) {
                var value = t.getData();
                if (!hasElements) {
                    text.append(value);
                } else if (!Text.isNullOrWhiteSpace(value)) {
                    text.append(Text.trim(value));
                }
            }
        }

        if (text.length() > 0) {
            line.append(" = ").append(options.mapValue().apply(text.toString()));
        }

        lines.add(new FlatLine(name, line.toString()));
        for (var child : children) {
            walk(child, path, options, lines);
        }
    }

    private static String localName(Attr a) {
        var name = a.getLocalName();
        return name != null ? name : a.getName();
    }

    private static boolean isNamespaceDeclaration(Attr a) {
        return "http://www.w3.org/2000/xmlns/".equals(a.getNamespaceURI()) || a.getName().equals("xmlns") || a.getName().startsWith("xmlns:");
    }
}
