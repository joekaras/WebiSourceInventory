package webisourceinventory;

import java.util.Arrays;

/**
 * Entry point. With no command name it runs stage 0, the read-only inventory; otherwise the first argument
 * names the command: pair, clone, remap, inspect or verify.
 */
public final class Main {
    private Main() {
    }

    public static void main(String[] args) {
        int code;
        try {
            code = run(args);
        } catch (Exception ex) {
            System.err.println("[ERROR] " + ex.getMessage());
            code = 1;
        }

        System.exit(code);
    }

    public static int run(String[] args) throws Exception {
        var rest = args.length > 0 ? Arrays.copyOfRange(args, 1, args.length) : args;
        var command = args.length > 0 ? args[0].toLowerCase(java.util.Locale.ROOT) : "";
        return switch (command) {
            case "pair" -> PairCommand.run(rest);
            case "clone" -> CloneCommand.run(rest);
            case "remap" -> RemapCommand.run(rest);
            case "inspect" -> InspectCommand.run(rest);
            case "verify" -> VerifyCommand.run(rest);
            default -> InventoryCommand.run(args);
        };
    }
}
