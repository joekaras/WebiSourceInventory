package webisourceinventory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import webisourceinventory.Models.DocumentRef;

/**
 * Pairs each Oracle document with the Snowflake document of the same name plus a suffix (default {@code _SF}).
 * Names must match exactly. A near match (letter case, surrounding spaces) is reported, never paired, and so is
 * a name that occurs more than once, because which pair is meant cannot be told. Pure: no I/O.
 */
public final class DocumentPairer {
    public static final String DEFAULT_SUFFIX = "_SF";

    public static final String NO_TARGET = "NoSnowflakeVersion";
    public static final String NO_SOURCE = "NoOracleVersion";
    public static final String DUPLICATE = "DuplicateName";
    public static final String NEAR_MATCH = "NearMatch";

    private DocumentPairer() {
    }

    /** An Oracle document and its Snowflake counterpart, found by name: {@code report1} and {@code report1_SF}. */
    public record DocumentPair(DocumentRef source, DocumentRef target) {
    }

    /** A document the pairer could not pair, and why. */
    public record UnpairedDocument(DocumentRef document, String reason, String detail) {
    }

    public record Result(List<DocumentPair> pairs, List<UnpairedDocument> unpaired) {
    }

    public static Result pair(List<DocumentRef> documents) {
        return pair(documents, DEFAULT_SUFFIX);
    }

    public static Result pair(List<DocumentRef> documents, String suffix) {
        if (suffix.isEmpty()) {
            throw new IllegalArgumentException("The suffix must not be empty.");
        }

        var all = List.copyOf(documents);
        var byName = group(all, DocumentRef::name);
        var byLooseName = group(all, d -> loose(d.name()));

        var pairs = new ArrayList<DocumentPair>();
        var unpaired = new ArrayList<UnpairedDocument>();
        var used = new HashSet<Integer>();
        var order = Comparator.comparing(DocumentRef::name).thenComparingInt(DocumentRef::id);

        // Every document whose name ends with the suffix is a Snowflake version; every other one is an Oracle version.
        // A name such as "x_SF_SF" is the Snowflake version of "x_SF", which is itself a Snowflake version of "x":
        // only the outermost suffix is removed, so that pair is reported as an Oracle version with no partner.
        java.util.function.Predicate<DocumentRef> isTarget = d -> d.name().endsWith(suffix) && d.name().length() > suffix.length();

        for (var source : all.stream().filter(isTarget.negate()).sorted(order).toList()) {
            var sameName = byName.get(source.name());
            if (sameName.size() > 1) {
                unpaired.add(new UnpairedDocument(source, DUPLICATE, sameName.size() + " documents are named \"" + source.name() + "\": IDs " + ids(sameName)));
                continue;
            }

            var targets = byName.get(source.name() + suffix);
            if (targets == null) {
                var near = byLooseName.getOrDefault(loose(source.name() + suffix), List.of());
                unpaired.add(!near.isEmpty()
                        ? new UnpairedDocument(source, NEAR_MATCH, "no \"" + source.name() + suffix + "\", but similar: " + describe(near))
                        : new UnpairedDocument(source, NO_TARGET, "no document named \"" + source.name() + suffix + "\""));
                continue;
            }

            if (targets.size() > 1) {
                unpaired.add(new UnpairedDocument(source, DUPLICATE, targets.size() + " documents are named \"" + source.name() + suffix + "\": IDs " + ids(targets)));
                continue;
            }

            pairs.add(new DocumentPair(source, targets.get(0)));
            used.add(source.id());
            used.add(targets.get(0).id());
        }

        for (var target : all.stream().filter(d -> isTarget.test(d) && !used.contains(d.id())).sorted(order).toList()) {
            var sourceName = target.name().substring(0, target.name().length() - suffix.length());
            var sameName = byName.get(target.name());
            var named = byName.get(sourceName);
            if (sameName.size() > 1) {
                unpaired.add(new UnpairedDocument(target, DUPLICATE, sameName.size() + " documents are named \"" + target.name() + "\": IDs " + ids(sameName)));
            } else if (named != null && named.stream().allMatch(isTarget)) {
                unpaired.add(new UnpairedDocument(target, NO_SOURCE, "\"" + sourceName + "\" is itself a Snowflake version; no Oracle document for this one"));
            } else if (named == null) {
                var near = byLooseName.getOrDefault(loose(sourceName), List.of()).stream().filter(isTarget.negate()).toList();
                unpaired.add(!near.isEmpty()
                        ? new UnpairedDocument(target, NEAR_MATCH, "no \"" + sourceName + "\", but similar: " + describe(near))
                        : new UnpairedDocument(target, NO_SOURCE, "no document named \"" + sourceName + "\""));
            }

            // Otherwise the Oracle version exists but was itself reported (for example as a duplicate).
        }

        return new Result(pairs, unpaired);
    }

    private static Map<String, List<DocumentRef>> group(List<DocumentRef> all, java.util.function.Function<DocumentRef, String> key) {
        var map = new LinkedHashMap<String, List<DocumentRef>>();
        for (var d : all) {
            map.computeIfAbsent(key.apply(d), k -> new ArrayList<>()).add(d);
        }

        return map;
    }

    private static String describe(List<DocumentRef> near) {
        return near.stream().map(n -> "\"" + n.name() + "\" (" + n.id() + ")").collect(Collectors.joining(", "));
    }

    private static String loose(String name) {
        return Text.trim(name).toUpperCase(Locale.ROOT);
    }

    private static String ids(List<DocumentRef> documents) {
        return documents.stream().map(DocumentRef::id).sorted().map(String::valueOf).collect(Collectors.joining(", "));
    }
}
