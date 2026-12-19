package webisourceinventory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * The lines found on one side only when two lists are compared as multisets, so an inserted line does
 * not make every later line look different. OrderDiffers is set when the lines match but not their order.
 */
public record LineDiff(List<String> onlyInOriginal, List<String> onlyInClone, boolean orderDiffers) {
    public boolean same() {
        return onlyInOriginal.isEmpty() && onlyInClone.isEmpty() && !orderDiffers;
    }

    public static LineDiff compare(List<String> original, List<String> clone) {
        var unmatched = new HashMap<String, Integer>();
        for (var line : original) {
            unmatched.merge(line, 1, Integer::sum);
        }

        var onlyInClone = new ArrayList<String>();
        for (var line : clone) {
            var n = unmatched.getOrDefault(line, 0);
            if (n > 0) {
                unmatched.put(line, n - 1);
            } else {
                onlyInClone.add(line);
            }
        }

        var onlyInOriginal = new ArrayList<String>();
        for (var line : original) {
            var n = unmatched.getOrDefault(line, 0);
            if (n > 0) {
                onlyInOriginal.add(line);
                unmatched.put(line, n - 1);
            }
        }

        return new LineDiff(onlyInOriginal, onlyInClone,
                onlyInOriginal.isEmpty() && onlyInClone.isEmpty() && !original.equals(clone));
    }
}
