package webisourceinventory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import webisourceinventory.Models.AlerterDetail;
import webisourceinventory.Models.Finding;

/** Pure comparison of an original's snapshot with its Snowflake version's (stage 4, first half). */
public final class SnapshotComparer {
    private SnapshotComparer() {
    }

    /**
     * Compares the two snapshots. charObjectNames are the object names that were CHAR columns in Oracle;
     * pass a set that ignores letter case (see {@link #caseInsensitiveSet}) to match the C# behaviour.
     */
    public static List<Finding> compare(DocumentSnapshot original, DocumentSnapshot clone, boolean deep, Set<String> charObjectNames) {
        var findings = new ArrayList<Finding>();

        // Objects: nothing dropped, no type or qualification change.
        var cloneObjects = toLookup(clone.objects, o -> List.of(o.provider(), o.object().name()));
        for (var po : original.objects) {
            var obj = po.object();
            var item = "[" + po.provider() + "].[" + obj.name() + "]";
            var match = cloneObjects.get(List.of(po.provider(), obj.name()));
            if (match == null) {
                findings.add(new Finding("High", "Object", item, "in the original but not in the clone"));
            } else if (!match.object().dataType().equals(obj.dataType()) || !match.object().qualification().equals(obj.qualification())) {
                findings.add(new Finding("High", "Object", item,
                        "was " + obj.dataType() + "/" + obj.qualification() + ", now " + match.object().dataType() + "/" + match.object().qualification()));
            }
        }

        // Variables: same set, same formula, same type.
        var cloneVariables = toLookup(clone.variables, v -> v.name());
        for (var variable : original.variables) {
            var item = "[" + variable.name() + "]";
            var match = cloneVariables.get(variable.name());
            if (match == null) {
                findings.add(new Finding("High", "Variable", item, "in the original but not in the clone"));
                continue;
            }

            if (!match.definition().equals(variable.definition())) {
                findings.add(new Finding("High", "Variable", item, "formula changed. Original: " + clip(variable.definition()) + " Clone: " + clip(match.definition())));
            }

            if (!match.dataType().equals(variable.dataType()) || !match.qualification().equals(variable.qualification())) {
                findings.add(new Finding("High", "Variable", item,
                        "was " + variable.dataType() + "/" + variable.qualification() + ", now " + match.dataType() + "/" + match.qualification()));
            }

            var padded = FormulaScanner.paddedComparisonLiterals(match.definition());
            if (!padded.isEmpty()) {
                findings.add(new Finding("Review", "Variable", item,
                        "formula compares against literal(s) with trailing spaces: " + padded.stream().map(p -> "\"" + p + "\"").collect(Collectors.joining(", "))
                                + " in " + clip(match.definition())));
            }

            var definition = match.definition().toLowerCase(java.util.Locale.ROOT);
            var charRefs = charObjectNames.stream().filter(n -> definition.contains(("[" + n + "]").toLowerCase(java.util.Locale.ROOT))).toList();
            if (!charRefs.isEmpty()) {
                findings.add(new Finding("Review", "Variable", item, "formula uses former CHAR object(s): " + String.join(", ", charRefs)));
            }
        }

        // Alerters: compared by what they are bound to (names), because provider IDs are renumbered before 4.2 SP3.
        if (original.alertersUnavailable || clone.alertersUnavailable) {
            findings.add(new Finding("Info", "Alerter", "", "alerter endpoint returned 404; conditional formatting was not compared"));
        } else {
            var cloneAlerters = toLookup(clone.alerters, a -> a.name());
            for (var alerter : original.alerters) {
                var match = cloneAlerters.get(alerter.name());
                if (match == null) {
                    findings.add(new Finding("High", "Alerter", alerter.name(), "in the original but not in the clone"));
                    continue;
                }

                // Only a regression counts: a condition the original could not resolve either is not a loss.
                var unboundBefore = alerter.rules().stream().flatMap(r -> r.conditions().stream())
                        .filter(c -> original.resolveName(c.expressionId()) == null).count();
                var unbound = match.rules().stream().flatMap(r -> r.conditions().stream())
                        .filter(c -> clone.resolveName(c.expressionId()) == null).map(c -> c.expressionId()).toList();
                if (unbound.size() > unboundBefore) {
                    findings.add(new Finding("High", "Alerter", alerter.name(), "condition no longer bound to an object or variable: " + String.join(", ", unbound)));
                }

                var before = signature(alerter, original);
                var after = signature(match, clone);
                if (!before.equals(after)) {
                    findings.add(new Finding("High", "Alerter", alerter.name(), "rules or colours changed. Original: " + clip(before) + " Clone: " + clip(after)));
                }

                var charRefs = new LinkedHashSet<String>();
                for (var c : match.rules().stream().flatMap(r -> r.conditions().stream()).toList()) {
                    clone.objects.stream().filter(o -> o.object().id().equals(c.expressionId())).findFirst()
                            .map(o -> o.object().name()).filter(charObjectNames::contains).ifPresent(charRefs::add);
                }

                if (!charRefs.isEmpty() && match.rules().stream().anyMatch(r -> !r.colours().isEmpty())) {
                    findings.add(new Finding("Review", "Alerter", alerter.name(), "colour depends on former CHAR object(s): " + String.join(", ", charRefs)));
                }
            }
        }

        // Palettes.
        var clonePalettes = toLookup(clone.palettes, p -> p.name());
        for (var palette : original.palettes) {
            var match = clonePalettes.get(palette.name());
            if (match == null || match.colourCount() != palette.colourCount()) {
                findings.add(new Finding("Review", "Palette", palette.name(), "custom palette missing or its colour count changed in the clone"));
            }
        }

        // Reports and elements: same structure; with a deep inspection, same static colours.
        var cloneElements = toLookup(clone.elements, e -> List.of(e.reportName(), e.id()));
        for (var report : original.reports) {
            if (clone.reports.stream().noneMatch(c -> c.name().equals(report.name()))) {
                findings.add(new Finding("High", "Report", report.name(), "report tab in the original but not in the clone"));
            }
        }

        for (var element : original.elements) {
            var item = Text.trimEnd(element.reportName() + " / element " + element.id() + " (" + element.type() + " " + element.name() + ")");
            var match = cloneElements.get(List.of(element.reportName(), element.id()));
            if (match == null) {
                findings.add(new Finding("High", "Element", item, "in the original but not in the clone"));
            } else if (!match.type().equals(element.type())) {
                findings.add(new Finding("High", "Element", item, "type changed from " + element.type() + " to " + match.type()));
            } else if (deep && !match.colours().equals(element.colours())) {
                findings.add(new Finding("High", "Colour", item,
                        "static colours differ. Original: " + clip(String.join(" ", element.colours())) + " Clone: " + clip(String.join(" ", match.colours()))));
            }
        }

        return findings;
    }

    /** A set of names that ignores letter case, as the C# version's StringComparer.OrdinalIgnoreCase set. */
    public static Set<String> caseInsensitiveSet(Iterable<String> names) {
        var set = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        names.forEach(set::add);
        return set;
    }

    private static String signature(AlerterDetail alerter, DocumentSnapshot owner) {
        return alerter.rules().stream().map(rule ->
                rule.conditions().stream().map(c ->
                                Objects.requireNonNullElse(owner.resolveName(c.expressionId()), "?") + " " + c.operator() + " "
                                        + c.operands().stream().map(o -> "[" + o + "]").collect(Collectors.joining("|"))
                                        + (c.targetExpressionId().isEmpty() ? "" : " -> " + Objects.requireNonNullElse(owner.resolveName(c.targetExpressionId()), "?")))
                        .collect(Collectors.joining(" & "))
                        + (rule.formula().isEmpty() ? "" : " formula " + rule.formula())
                        + " => " + String.join(" ", rule.colours()))
                .collect(Collectors.joining(" || "));
    }

    private static <T, K> Map<K, T> toLookup(List<T> items, Function<T, K> key) {
        var map = new LinkedHashMap<K, T>();
        for (var item : items) {
            map.putIfAbsent(key.apply(item), item);
        }

        return map;
    }

    private static String clip(String text) {
        return Text.clip(text, 160);
    }
}
