package webisourceinventory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import webisourceinventory.Models.DetailLine;
import webisourceinventory.Models.Finding;
import webisourceinventory.Models.XmlBlob;
import webisourceinventory.OracleSqlScanner.SqlHit;
import webisourceinventory.XmlFlattener.FlatLine;

/**
 * The second half of stage 4: generated SQL, free-hand SQL, query definitions, report layout and cell
 * formulas, merged dimensions, input controls, report filters and palette colours. Pure: works on two snapshots.
 */
public final class StructureComparer {
    private static final int SAMPLE_LINES = 3;
    private static final Pattern DICTIONARY_ID = Pattern.compile("\\bDP\\d+\\.DO[0-9A-Za-z]+\\b");

    // Universe and query identifiers differ between the Oracle and the Snowflake universe; names are what must match.
    private static final XmlFlattener.Options QUERY_SPEC_OPTIONS = XmlFlattener.Options.defaults()
            .withKeyAttributes("name")
            .withIgnoreAttribute(name -> name.toLowerCase(java.util.Locale.ROOT).endsWith("identifier") || name.endsWith("Id") || name.equals("id"));

    private StructureComparer() {
    }

    public record Result(List<Finding> findings, List<DetailLine> details) {
    }

    public static Result compare(DocumentSnapshot original, DocumentSnapshot clone) {
        var findings = new ArrayList<Finding>();
        var details = new ArrayList<DetailLine>();

        original.unread.forEach(note -> findings.add(new Finding("Info", "NotCompared", "original", note)));
        clone.unread.forEach(note -> findings.add(new Finding("Info", "NotCompared", "clone", note)));

        compareGeneratedSql(original, clone, findings);
        compareFreeHandSql(original, clone, findings);

        for (var provider : intersect(original.querySpecs.keySet(), clone.querySpecs.keySet())) {
            compareXml("Query", "Review", provider, original.querySpecs.get(provider), clone.querySpecs.get(provider),
                    QUERY_SPEC_OPTIONS, QUERY_SPEC_OPTIONS, e -> "Query", findings, details);
        }

        var originalNames = resolver(original);
        var cloneNames = resolver(clone);

        // A cell's CONTENT is its formula; everything else in the report structure is layout.
        for (var report : intersect(original.reportSpecs.keySet(), clone.reportSpecs.keySet())) {
            compareXml("Layout", "High", report, original.reportSpecs.get(report), clone.reportSpecs.get(report),
                    XmlFlattener.Options.defaults().withKeyAttributes("bId", "rId").withMapValue(originalNames),
                    XmlFlattener.Options.defaults().withKeyAttributes("bId", "rId").withMapValue(cloneNames),
                    element -> element.equals("CONTENT") ? "Formula" : "Layout", findings, details);
        }

        var cloneBlobs = new HashMap<List<String>, XmlBlob>();
        for (var b : clone.blobs) {
            cloneBlobs.putIfAbsent(List.of(b.area(), b.item()), b);
        }

        for (var blob : original.blobs) {
            var match = cloneBlobs.get(List.of(blob.area(), blob.item()));
            if (match != null) {
                compareXml(blob.area(), "High", blob.item(), blob.xml(), match.xml(),
                        blobOptions(blob.area(), originalNames), blobOptions(blob.area(), cloneNames), e -> blob.area(), findings, details);
            } else {
                findings.add(new Finding("Info", "NotCompared", blob.item(), blob.area() + ": read from the original but not from the clone"));
            }
        }

        return new Result(findings, details);
    }

    private static void compareGeneratedSql(DocumentSnapshot original, DocumentSnapshot clone, List<Finding> findings) {
        for (var provider : union(original.queryPlans.keySet(), clone.queryPlans.keySet())) {
            var before = original.queryPlans.get(provider);
            var after = clone.queryPlans.get(provider);
            if (after == null) {
                findings.add(new Finding("Info", "NotCompared", provider, "SQL: read from the original but not from the clone"));
                continue;
            }

            if (before == null) {
                findings.add(new Finding("Info", "NotCompared", provider, "SQL: read from the clone but not from the original"));
            } else if (before.custom() != after.custom()) {
                findings.add(new Finding("High", "Sql", provider,
                        "custom SQL was " + (before.custom() ? "on" : "off") + " in the original and is " + (after.custom() ? "on" : "off") + " in the clone"));
            } else if (before.statements().size() != after.statements().size()) {
                findings.add(new Finding("Review", "Sql", provider,
                        "the original runs " + before.statements().size() + " statement(s), the clone " + after.statements().size()));
            } else if (!before.shape().equals(after.shape())) {
                findings.add(new Finding("Review", "Sql", provider,
                        "statements are combined differently. Original: " + clip(before.shape()) + " Clone: " + clip(after.shape())));
            }

            // Only SQL that now runs somewhere else is expected to be Snowflake SQL.
            if (!repointed(original, clone, provider)) {
                continue;
            }

            var hits = distinctByToken(after.statements().stream().flatMap(s -> OracleSqlScanner.scan(s).stream()).toList());
            var unsupported = hits.stream().filter(SqlHit::unsupported).toList();
            if (!unsupported.isEmpty()) {
                findings.add(new Finding("High", "Sql", provider,
                        "SQL for the new data source uses Oracle syntax Snowflake does not accept as written: " + OracleSqlScanner.describe(unsupported)));
            }

            if (after.custom()) {
                var check = hits.stream().filter(h -> !h.unsupported()).toList();
                findings.add(new Finding("Review", "Sql", provider,
                        "custom (hand-edited) SQL is not regenerated from the universe; read it" + (check.isEmpty() ? "" : ". Check: " + OracleSqlScanner.describe(check))));
            }
        }
    }

    private static void compareFreeHandSql(DocumentSnapshot original, DocumentSnapshot clone, List<Finding> findings) {
        var cloneSql = new HashMap<String, Models.FreeHandSqlDetail>();
        clone.freeHandSql.forEach(f -> cloneSql.putIfAbsent(f.provider(), f));
        for (var before : original.freeHandSql) {
            var after = cloneSql.get(before.provider());
            if (after == null) {
                findings.add(new Finding("High", "FreeHandSql", before.provider(), "in the original but not in the clone"));
                continue;
            }

            var hits = OracleSqlScanner.scan(after.sql());
            if (after.connectionId().equals(before.connectionId())) {
                findings.add(new Finding("Review", "FreeHandSql", before.provider(),
                        "still on connection " + after.connectionId() + ", the same as the original: not migrated"
                                + (hits.isEmpty() ? "" : ". To rewrite: " + OracleSqlScanner.describe(hits))));
                continue;
            }

            var unsupported = hits.stream().filter(SqlHit::unsupported).toList();
            if (!unsupported.isEmpty()) {
                findings.add(new Finding("High", "FreeHandSql", before.provider(),
                        "moved to connection " + after.connectionId() + " but uses Oracle syntax Snowflake does not accept as written: " + OracleSqlScanner.describe(unsupported)));
            }

            var check = hits.stream().filter(h -> !h.unsupported()).toList();
            if (!check.isEmpty()) {
                findings.add(new Finding("Review", "FreeHandSql", before.provider(),
                        "moved to connection " + after.connectionId() + "; check: " + OracleSqlScanner.describe(check)));
            }
        }
    }

    /** True when the clone's provider is on a different data source from the original's provider of the same name. */
    private static boolean repointed(DocumentSnapshot original, DocumentSnapshot clone, String provider) {
        var before = original.dataProviders.stream().filter(dp -> dp.name().equals(provider)).findFirst().orElse(null);
        var after = clone.dataProviders.stream().filter(dp -> dp.name().equals(provider)).findFirst().orElse(null);
        return before != null && after != null && !before.dataSourceId().equals(after.dataSourceId());
    }

    private record SideLine(String area, String side, String line) {
    }

    private static void compareXml(
            String area, String severity, String item, String originalXml, String cloneXml,
            XmlFlattener.Options originalOptions, XmlFlattener.Options cloneOptions, UnaryOperator<String> areaOf,
            List<Finding> findings, List<DetailLine> details) {
        List<FlatLine> before;
        List<FlatLine> after;
        try {
            before = XmlFlattener.flatten(originalXml, originalOptions);
            after = XmlFlattener.flatten(cloneXml, cloneOptions);
        } catch (RaylightXml.XmlParseException ex) {
            findings.add(new Finding("Info", "NotCompared", item, area + ": the server's answer was not XML: " + ex.getMessage()));
            return;
        }

        var diff = LineDiff.compare(before.stream().map(FlatLine::line).toList(), after.stream().map(FlatLine::line).toList());
        if (diff.same()) {
            return;
        }

        if (diff.orderDiffers()) {
            findings.add(new Finding("Review", area, item, "same content, in a different order"));
            return;
        }

        // A line always belongs to one kind of element, because the element's name ends its path.
        var elementOf = new HashMap<String, String>();
        before.forEach(l -> elementOf.putIfAbsent(l.line(), l.element()));
        after.forEach(l -> elementOf.putIfAbsent(l.line(), l.element()));

        var lines = new ArrayList<SideLine>();
        diff.onlyInOriginal().forEach(line -> lines.add(new SideLine(areaOf.apply(elementOf.get(line)), "Original", line)));
        diff.onlyInClone().forEach(line -> lines.add(new SideLine(areaOf.apply(elementOf.get(line)), "Clone", line)));

        var groups = new LinkedHashMap<String, List<SideLine>>();
        lines.forEach(l -> groups.computeIfAbsent(l.area(), k -> new ArrayList<>()).add(l));
        for (var group : groups.entrySet()) {
            var inOriginal = group.getValue().stream().filter(x -> x.side().equals("Original")).map(SideLine::line).toList();
            var inClone = group.getValue().stream().filter(x -> x.side().equals("Clone")).map(SideLine::line).toList();
            findings.add(new Finding(severity, group.getKey(), item,
                    inOriginal.size() + " line(s) only in the original, " + inClone.size() + " only in the clone."
                            + (inOriginal.isEmpty() ? "" : " Original: " + clip(String.join(" | ", inOriginal.subList(0, Math.min(SAMPLE_LINES, inOriginal.size())))))
                            + (inClone.isEmpty() ? "" : " Clone: " + clip(String.join(" | ", inClone.subList(0, Math.min(SAMPLE_LINES, inClone.size())))))));
        }

        lines.forEach(x -> details.add(new DetailLine(x.area(), item, x.side(), x.line())));
    }

    private static XmlFlattener.Options blobOptions(String area, Function<String, String> names) {
        var options = XmlFlattener.Options.defaults().withMapValue(names);
        return switch (area) {
            case "Link" -> options.withIgnoreElement(name -> name.equals("dataSourceObjectId")); // The universe's own ID for the object.
            case "Palette" -> options.withIgnoreElement(name -> name.equals("id"));              // Palettes are matched by name and colours.
            default -> options;
        };
    }

    /** Replaces dictionary IDs such as DP0.DO1 by [provider].[object], because a repoint may renumber them. */
    private static Function<String, String> resolver(DocumentSnapshot owner) {
        var names = new HashMap<String, String>();
        owner.objects.forEach(o -> names.putIfAbsent(o.object().id(), "[" + o.provider() + "].[" + o.object().name() + "]"));
        return value -> {
            if (!value.contains(".DO")) {
                return value;
            }

            Matcher m = DICTIONARY_ID.matcher(value);
            var sb = new StringBuilder();
            while (m.find()) {
                m.appendReplacement(sb, Matcher.quoteReplacement(names.getOrDefault(m.group(), m.group())));
            }

            m.appendTail(sb);
            return sb.toString();
        };
    }

    private static List<SqlHit> distinctByToken(List<SqlHit> hits) {
        var seen = new java.util.HashSet<String>();
        return hits.stream().filter(h -> seen.add(h.token())).toList();
    }

    private static List<String> intersect(java.util.Set<String> a, java.util.Set<String> b) {
        var result = new TreeSet<>(a);
        result.retainAll(b);
        return List.copyOf(result);
    }

    private static List<String> union(java.util.Set<String> a, java.util.Set<String> b) {
        var result = new TreeSet<>(a);
        result.addAll(b);
        return List.copyOf(result);
    }

    private static String clip(String text) {
        return Text.clip(text, 240);
    }

    /** Exposed for the tests and for InspectCommand: the sorted union of two key sets. */
    static List<String> sortedUnion(java.util.Set<String> a, java.util.Set<String> b) {
        return union(a, b);
    }
}
