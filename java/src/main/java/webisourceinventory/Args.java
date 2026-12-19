package webisourceinventory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/** Command-line options and the logon/logoff around a command's work. */
public final class Args {
    /** Options by name without the leading dashes, letter case ignored. */
    public final Map<String, String> options = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

    /** The switches (such as --apply) that were given. */
    public final Set<String> switches = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);

    /** False when the arguments did not come as --name value pairs. */
    public final boolean wellFormed;

    private Args(boolean wellFormed) {
        this.wellFormed = wellFormed;
    }

    /**
     * Splits the arguments into the given switches and --name value pairs. With requireDashes, a name that does
     * not start with "--" makes the arguments malformed (stage 0); otherwise leading dashes are simply removed.
     */
    public static Args parse(String[] args, boolean requireDashes, String... knownSwitches) {
        var switchSet = Arrays.stream(knownSwitches).map(s -> s.toLowerCase(java.util.Locale.ROOT)).collect(Collectors.toSet());
        var rest = new ArrayList<String>();
        var found = new ArrayList<String>();
        for (var a : args) {
            if (switchSet.contains(a.toLowerCase(java.util.Locale.ROOT))) {
                found.add(a.substring(2));
            } else {
                rest.add(a);
            }
        }

        var result = new Args(rest.size() % 2 == 0);
        result.switches.addAll(found);
        for (var i = 0; i + 1 < rest.size(); i += 2) {
            var name = rest.get(i);
            if (requireDashes && !name.startsWith("--")) {
                return new Args(false);
            }

            var start = 0;
            while (start < name.length() && name.charAt(start) == '-') {
                start++;
            }

            result.options.put(name.substring(start), rest.get(i + 1));
        }

        return result;
    }

    public boolean has(String name) {
        return options.containsKey(name);
    }

    public String get(String name) {
        return options.get(name);
    }

    public String get(String name, String fallback) {
        return options.getOrDefault(name, fallback);
    }

    public boolean flag(String name) {
        return switches.contains(name);
    }

    /** A comma-separated option as a set, blanks removed; empty when the option is absent. */
    public Set<String> set(String name) {
        var value = options.get(name);
        if (value == null) {
            return new java.util.LinkedHashSet<>();
        }

        return Arrays.stream(value.split(",")).map(Text::trim).filter(s -> !s.isEmpty()).collect(Collectors.toCollection(java.util.LinkedHashSet::new));
    }

    public boolean all(String... names) {
        return wellFormed && Arrays.stream(names).allMatch(options::containsKey);
    }

    public static boolean isInt(String value) {
        try {
            Integer.parseInt(Text.trim(value));
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    /** Work done while logged on. */
    @FunctionalInterface
    public interface Work<T> {
        T run(RaylightClient client) throws IOException;
    }

    /**
     * Logs on, runs the work and always logs off again, also when the run is stopped with Ctrl+C, so that no
     * session is left open on the BI server.
     */
    public static <T> T loggedOn(String baseUrl, String user, String auth, Work<T> work) throws IOException {
        var password = Cli.password();
        var client = new RaylightClient(baseUrl);
        client.logon(user, password, auth);
        var loggedOff = new AtomicBoolean(false);
        Runnable logoff = () -> {
            if (loggedOff.compareAndSet(false, true)) {
                try {
                    client.logoff();
                } catch (Exception ex) {
                    System.err.println("[WARN] Logoff failed: " + ex.getMessage());
                }
            }
        };

        var hook = new Thread(logoff, "logoff");
        Runtime.getRuntime().addShutdownHook(hook);
        try {
            return work.run(client);
        } finally {
            logoff.run();
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException ex) {
                // Already shutting down.
            }
        }
    }

    /** Helper for writing rows: a list from values. */
    public static List<String> row(Object... values) {
        var list = new ArrayList<String>(values.length);
        for (var v : values) {
            list.add(v == null ? "" : v.toString());
        }

        return list;
    }
}
