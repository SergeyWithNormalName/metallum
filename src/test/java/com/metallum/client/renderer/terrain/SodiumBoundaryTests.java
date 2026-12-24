package com.metallum.client.renderer.terrain;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Verifies production bytecode, including annotation targets and reflection literals. */
public final class SodiumBoundaryTests {
    private static final String OPTIONAL_PACKAGE = "com/metallum/client/compat/sodium/";

    private SodiumBoundaryTests() {}

    public static void main(final String[] args) throws Exception {
        var violations = new ArrayList<String>();
        int classes = 0;
        int adapters = 0;
        for (String output : args[0].split(Pattern.quote(File.pathSeparator))) {
            Path root = Path.of(output);
            if (!Files.isDirectory(root)) continue;
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(path -> path.toString().endsWith(".class")).sorted().toList()) {
                    String name = root.relativize(file).toString().replace(File.separatorChar, '/');
                    classes++;
                    String pool = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
                    boolean sodium = pool.contains("net/caffeinemc/mods/sodium/")
                            || pool.contains("net.caffeinemc.mods.sodium.");
                    if (!sodium) continue;
                    if (name.startsWith(OPTIONAL_PACKAGE)) adapters++;
                    else violations.add(name);
                }
            }
        }
        if (classes == 0 || adapters == 0) {
            throw new AssertionError("Sodium boundary test must inspect compiled production adapters");
        }
        if (!violations.isEmpty()) {
            throw new AssertionError("Direct Sodium references outside compat.sodium:\n" + String.join("\n", violations));
        }
        System.out.printf("Checked %,d classes and %,d Sodium adapters%n", classes, adapters);
    }
}
