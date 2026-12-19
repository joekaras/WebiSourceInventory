package webisourceinventory;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Compares two flows as unordered sets of rows, because Oracle and Snowflake need not return rows
 * in the same order. Three levels are tried, from strict to lenient:
 * exact; ignoring trailing spaces (the CHAR padding difference); also ignoring number formatting.
 */
public final class FlowComparer {
    private static final int SAMPLE_ROW_LIMIT = 200_000;
    private static final BigInteger MOD_128 = BigInteger.ONE.shiftLeft(128);
    private static final Pattern DECIMAL = Pattern.compile("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?");

    private FlowComparer() {
    }

    /** Result of comparing one data provider flow between the baseline and the clone. Result is Identical, PaddingOnly, FormatOnly or Different. */
    public record FlowComparison(String result, int baselineRows, int cloneRows, int onlyInBaseline, int onlyInClone, String sample) {
    }

    public static FlowComparison compare(String baselineCsv, String cloneCsv) {
        var baseline = Cli.parseDelimited(baselineCsv, ';');
        var clone = Cli.parseDelimited(cloneCsv, ';');
        var baselineRows = Math.max(0, baseline.size() - 1); // First record is the header.
        var cloneRows = Math.max(0, clone.size() - 1);

        if (!baseline.isEmpty() && !clone.isEmpty() && !baseline.get(0).equals(clone.get(0))) {
            return new FlowComparison("Different", baselineRows, cloneRows, 0, 0,
                    "columns differ. Baseline: " + String.join(";", baseline.get(0)) + " Clone: " + String.join(";", clone.get(0)));
        }

        String[] results = {"Identical", "PaddingOnly", "FormatOnly"};
        for (var level = 0; level < results.length; level++) {
            if (baselineRows == cloneRows && digest(baseline, level).equals(digest(clone, level))) {
                return new FlowComparison(results[level], baselineRows, cloneRows, 0, 0, "");
            }
        }

        // Different even at the most lenient level. Count and sample the rows that have no partner.
        if (baselineRows > SAMPLE_ROW_LIMIT || cloneRows > SAMPLE_ROW_LIMIT) {
            return new FlowComparison("Different", baselineRows, cloneRows, -1, -1, "too many rows to sample");
        }

        var counts = new LinkedHashMap<String, Integer>();
        for (var row : baseline.subList(Math.min(1, baseline.size()), baseline.size())) {
            counts.merge(key(row, 2), 1, Integer::sum);
        }

        for (var row : clone.subList(Math.min(1, clone.size()), clone.size())) {
            counts.merge(key(row, 2), -1, Integer::sum);
        }

        var onlyBaseline = counts.values().stream().filter(v -> v > 0).mapToInt(Integer::intValue).sum();
        var onlyClone = -counts.values().stream().filter(v -> v < 0).mapToInt(Integer::intValue).sum();
        var sample = counts.entrySet().stream().filter(kv -> kv.getValue() != 0)
                .map(kv -> (kv.getValue() > 0 ? "baseline only: " : "clone only: ") + kv.getKey().replace('\u001f', ';'))
                .findFirst().orElse("");
        return new FlowComparison("Different", baselineRows, cloneRows, onlyBaseline, onlyClone, Text.clip(sample, 200));
    }

    /** Order-independent digest of all data rows: the sum of each row's hash, modulo 2^128. */
    private static BigInteger digest(List<List<String>> records, int level) {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }

        var sum = BigInteger.ZERO;
        for (var row : records.subList(Math.min(1, records.size()), records.size())) {
            var hash = sha.digest(key(row, level).getBytes(StandardCharsets.UTF_8));
            var first16 = new byte[17]; // Leading zero byte keeps the number positive.
            System.arraycopy(hash, 0, first16, 1, 16);
            sum = sum.add(new BigInteger(first16));
        }

        return sum.mod(MOD_128);
    }

    private static String key(List<String> row, int level) {
        return row.stream().map(cell -> normalise(cell, level)).collect(Collectors.joining("\u001f"));
    }

    private static String normalise(String cell, int level) {
        if (level == 0) {
            return cell;
        }

        cell = Text.trimEnd(cell, ' ');
        if (level == 2) {
            var candidate = Text.trim(cell);
            if (DECIMAL.matcher(candidate).matches()) {
                try {
                    var number = new BigDecimal(candidate);
                    return number.signum() == 0 ? "0" : number.stripTrailingZeros().toPlainString();
                } catch (NumberFormatException ex) {
                    return cell;
                }
            }
        }

        return cell;
    }
}
