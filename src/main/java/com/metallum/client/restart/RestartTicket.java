package com.metallum.client.restart;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Properties;
import java.util.UUID;

record RestartTicket(long pid, UUID profile, Kind kind, String destination) {
    private static final String NAME = ".macluma-restart.properties";
    private static final Duration MAX_AGE = Duration.ofMinutes(5);

    enum Kind {
        MENU, WORLD, SERVER, REALM
    }

    static Path path(final Path gameDirectory) {
        return gameDirectory.resolve(NAME);
    }

    Path prepare(final Path gameDirectory) throws IOException {
        Path temporary = Files.createTempFile(gameDirectory, NAME, ".tmp");
        try {
            Properties contents = new Properties();
            contents.setProperty("pid", Long.toString(pid));
            contents.setProperty("profile", profile.toString());
            contents.setProperty("kind", kind.name());
            contents.setProperty("destination", destination);
            try (Writer writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                contents.store(writer, null);
            }
            return temporary;
        } catch (IOException failure) {
            Files.deleteIfExists(temporary);
            throw failure;
        }
    }

    static void publish(final Path temporary, final Path path) throws IOException {
        Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    static RestartTicket consume(final Path path) throws IOException {
        if (!Files.isRegularFile(path)) return null;
        Instant modified = Files.getLastModifiedTime(path).toInstant();
        Properties contents = new Properties();
        boolean consumed;
        try {
            if (Files.size(path) <= 8192 && modified.plus(MAX_AGE).isAfter(Instant.now())) {
                try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                    contents.load(reader);
                }
            }
        } finally {
            consumed = Files.deleteIfExists(path);
        }

        if (!consumed || contents.isEmpty()) return null;
        long pid = Long.parseLong(contents.getProperty("pid", ""));
        UUID profile = UUID.fromString(contents.getProperty("profile", ""));
        Kind kind = Kind.valueOf(contents.getProperty("kind", ""));
        String destination = contents.getProperty("destination", "");
        if (pid <= 0 || ProcessHandle.of(pid).filter(ProcessHandle::isAlive).isPresent()
                || (kind != Kind.MENU && destination.isBlank())) {
            return null;
        }
        return new RestartTicket(pid, profile, kind, destination);
    }
}
