package com.metallum.client.restart;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Hands the next launch to the same macOS Prism-family launcher and instance. */
record PrismRelaunch(Path executable, Path dataDirectory, String instanceId) {
    private static final String WAIT_AND_LAUNCH = """
            pid=$1
            ticket=$2
            temporary=$3
            shift 3
            remaining=360
            while [ "$remaining" -gt 0 ]; do
                if ! kill -0 "$pid" 2>/dev/null; then
                    /bin/rm -f "$temporary"
                    # Give the running launcher's process-exit callback time to release the instance.
                    /bin/sleep 1
                    /usr/bin/grep -qx "pid=$pid" "$ticket" || exit 1
                    exec "$@"
                fi
                remaining=$((remaining - 1))
                /bin/sleep 0.5
            done
            /bin/rm -f "$temporary"
            exit 1
            """;

    static PrismRelaunch detect(final Path gameDirectory) {
        if (!System.getProperty("os.name", "").startsWith("Mac")) return null;

        Path instance = gameDirectory.toAbsolutePath().normalize().getParent();
        Path instances = instance == null ? null : instance.getParent();
        Path dataDirectory = instances == null ? null : instances.getParent();
        if (dataDirectory == null || !instances.getFileName().toString().equals("instances")
                || !Files.isRegularFile(instance.resolve("instance.cfg"))) {
            return null;
        }

        for (ProcessHandle process = ProcessHandle.current(); process != null;
                process = process.parent().orElse(null)) {
            Path executable = process.info().command().map(Path::of).orElse(null);
            if (executable != null && isLauncher(executable, dataDirectory)) {
                return new PrismRelaunch(executable, dataDirectory, instance.getFileName().toString());
            }
        }
        return null;
    }

    private static boolean isLauncher(final Path path, final Path dataDirectory) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return switch (name) {
            case "elyprismlauncher", "pineconemc" ->
                    Files.isExecutable(path) && (Files.isRegularFile(dataDirectory.resolve("elyprismlauncher.cfg"))
                            || Files.isRegularFile(dataDirectory.resolve("pineconemc.cfg")));
            case "prismlauncher" ->
                    Files.isExecutable(path) && Files.isRegularFile(dataDirectory.resolve("prismlauncher.cfg"));
            default -> false;
        };
    }

    Process schedule(
            final long pid, final Path ticket, final Path temporary, final String playerName, final boolean offline
    )
            throws IOException {
        String profile = offline ? "--offline=" + playerName : "--profile=" + playerName;
        return new ProcessBuilder("/bin/sh", "-c", WAIT_AND_LAUNCH, "macluma-restart",
                Long.toString(pid), ticket.toString(), temporary.toAbsolutePath().toString(), executable.toString(),
                "--dir=" + dataDirectory, "--launch=" + instanceId, profile)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
    }
}
