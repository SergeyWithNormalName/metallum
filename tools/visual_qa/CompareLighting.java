import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;

/** Compare the exact generated fragment strings from two trusted local builds. */
final class CompareLighting {
    private static final String PATCHER =
            "com.metallum.client.lighting.shader.AdvancedDirectLightingShaderPatcher";
    private static final String[] FIELDS = {
            "FRAGMENT_ABI_AND_HELPERS", "FRAGMENT_ABI_AND_HELPERS_AMBIENT_ONLY",
            "SODIUM_DIRECT_BLOCK", "SODIUM_DIRECT_BLOCK_REFL"
    };

    private static byte[][] load(String path) throws Exception {
        URL jar = Path.of(path).toRealPath().toUri().toURL();
        try (var loader = new URLClassLoader(new URL[]{jar}, ClassLoader.getPlatformClassLoader())) {
            var patcher = Class.forName(PATCHER, true, loader);
            var sources = new byte[FIELDS.length][];
            for (int i = 0; i < FIELDS.length; ++i) {
                var field = patcher.getDeclaredField(FIELDS[i]);
                field.setAccessible(true);
                sources[i] = ((String) field.get(null)).getBytes(StandardCharsets.UTF_8);
                if (sources[i].length == 0) throw new IllegalStateException("Empty " + FIELDS[i]);
            }
            return sources;
        }
    }

    public static void main(String[] args) throws Exception {
        byte[][] before = load(args[0]);
        byte[][] after = load(args[1]);
        boolean mismatch = false;
        for (int i = 0; i < FIELDS.length; ++i) {
            int offset = Arrays.mismatch(before[i], after[i]);
            if (offset >= 0) {
                mismatch = true;
                int line = 1;
                for (int p = 0; p < offset; ++p) if (before[i][p] == '\n') ++line;
                System.err.printf("%s differs at byte %d (line %d), %d -> %d bytes%n",
                        FIELDS[i], offset, line, before[i].length, after[i].length);
            } else {
                String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(after[i]));
                System.out.printf("%s identical, %d bytes, SHA-256 %s%n", FIELDS[i], after[i].length, hash);
            }
        }
        if (mismatch) System.exit(1);
    }
}
