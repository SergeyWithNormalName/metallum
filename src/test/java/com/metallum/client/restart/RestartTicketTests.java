package com.metallum.client.restart;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class RestartTicketTests {
    private RestartTicketTests() {
    }

    public static void run() throws Exception {
        if (!System.getProperty("os.name").startsWith("Mac")) return;
        Path directory = Files.createTempDirectory("macluma restart ");
        Path launcher = directory.resolve("fake launcher");
        Path receipt = directory.resolve("receipt");
        Path ready = RestartTicket.path(directory);
        Files.writeString(launcher, """
                #!/bin/sh
                printf '%s\\n' "$@" > "$(dirname "$0")/receipt"
                """);
        require(launcher.toFile().setExecutable(true), "test launcher must be executable");
        Process origin = new ProcessBuilder("/bin/sleep", "30").start();
        Process helper = null;
        PrismRelaunch relaunch = new PrismRelaunch(launcher, directory, "Profile 26.2");
        try {
            var ticket = new RestartTicket(origin.pid(), UUID.randomUUID(), RestartTicket.Kind.WORLD, "Мой мир");
            Path temporary = ticket.prepare(directory);
            helper = relaunch.schedule(origin.pid(), ready, temporary, "SmokePlayer", true);
            RestartTicket.publish(temporary, ready);
            require(!helper.waitFor(250, TimeUnit.MILLISECONDS), "helper launched before the client exited");
            origin.destroy();
            require(origin.waitFor(5, TimeUnit.SECONDS), "test client did not exit");
            require(helper.waitFor(5, TimeUnit.SECONDS) && helper.exitValue() == 0, "helper failed to launch");
            require(Files.readAllLines(receipt).equals(
                    List.of("--dir=" + directory, "--launch=Profile 26.2", "--offline=SmokePlayer")),
                    "helper must preserve profile and directory as separate arguments");
            require(ticket.equals(RestartTicket.consume(ready)), "resume metadata did not round trip");
            require(RestartTicket.consume(ready) == null, "resume metadata must be single-use");

            RestartTicket.publish(ticket.prepare(directory), ready);
            Files.setLastModifiedTime(ready, FileTime.from(Instant.now().minus(Duration.ofMinutes(10))));
            require(RestartTicket.consume(ready) == null && !Files.exists(ready), "expired resume must be discarded");

            Files.delete(receipt);
            Path unpublished = ticket.prepare(directory);
            helper = relaunch.schedule(origin.pid(), ready, unpublished, "SmokePlayer", true);
            require(helper.waitFor(5, TimeUnit.SECONDS) && helper.exitValue() != 0
                    && !Files.exists(receipt) && !Files.exists(unpublished),
                    "helper must not relaunch after shutdown without a published ticket");
        } finally {
            origin.destroyForcibly();
            if (helper != null) helper.destroyForcibly();
            try (var entries = Files.list(directory)) {
                for (Path file : entries.toList()) Files.deleteIfExists(file);
            }
            Files.delete(directory);
        }
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) throw new AssertionError(message);
    }
}
