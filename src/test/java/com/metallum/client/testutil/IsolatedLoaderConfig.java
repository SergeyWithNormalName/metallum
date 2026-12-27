package com.metallum.client.testutil;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

/** Standalone JavaExec tests have no Fabric launch directory. Support nested, isolated profiles. */
public final class IsolatedLoaderConfig implements AutoCloseable {
    private final FabricLoader loader = FabricLoader.getInstance();
    private final Field configDir = loader.getClass().getDeclaredField("configDir");
    private final Field gameDir = loader.getClass().getDeclaredField("gameDir");
    private final Object originalConfigDir;
    private final Object originalGameDir;
    private final Path directory;

    public IsolatedLoaderConfig() throws ReflectiveOperationException, IOException {
        configDir.setAccessible(true);
        gameDir.setAccessible(true);
        originalConfigDir = configDir.get(loader);
        originalGameDir = gameDir.get(loader);
        directory = Files.createTempDirectory("metallum-test-profile-");
        try {
            configDir.set(loader, Files.createDirectory(config()));
            gameDir.set(loader, directory);
        } catch (IOException | IllegalAccessException | RuntimeException failure) {
            close();
            throw failure;
        }
    }

    public Path config() {
        return directory.resolve("config");
    }

    @Override
    public void close() throws IllegalAccessException, IOException {
        try {
            configDir.set(loader, originalConfigDir);
            gameDir.set(loader, originalGameDir);
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }
}
