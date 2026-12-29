package dev.florium.anticheat.api.config;

/** Release names are single URL and filesystem components. */
public record CoreBranch(String name) {
    public CoreBranch {
        name = name == null ? "" : name.strip();
        if (name.isEmpty() || name.equalsIgnoreCase("main")) name = "main";
        if (!name.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}"))
            throw new IllegalArgumentException("Invalid Florium branch. Use 1-64 letters, digits, dots, underscores or hyphens, starting with a letter or digit.");
    }

    public boolean main() { return name.equals("main"); }
    public String stem() { return main() ? "floriumac-core" : "florium-core-" + name; }
    public String endpoint() { return main() ? "/v1/plugin" : "/v1/plugin/" + name; }
}
