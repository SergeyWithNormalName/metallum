package com.metallum.client.benchmark;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Parsing and validation for the benchmark launcher environment. */
final class BenchmarkEnvironment {
    private BenchmarkEnvironment() {}

    static int positiveInt(final String name, final int defaultValue) {
        String raw = System.getenv(name);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(raw);
            return parsed > 0 ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    static String requiredEnv(final String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    static String requiredMatching(final String name, final Pattern pattern) {
        String value = requiredEnv(name);
        if (!pattern.matcher(value).matches()) {
            throw new IllegalArgumentException(name + " has an invalid value");
        }
        return value;
    }

    static double finiteDouble(final String name) {
        try {
            double value = Double.parseDouble(requiredEnv(name));
            if (!Double.isFinite(value)) {
                throw new IllegalArgumentException(name + " must be finite");
            }
            return value;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(name + " must be a number", exception);
        }
    }

    static float finiteFloat(final String name) {
        try {
            float value = Float.parseFloat(requiredEnv(name));
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException(name + " must be finite");
            }
            return value;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(name + " must be a number", exception);
        }
    }

    static double positiveFiniteDouble(final String name) {
        double value = finiteDouble(name);
        if (value <= 0.0) {
            throw new IllegalArgumentException(name + " must be > 0");
        }
        return value;
    }

    static float positiveFiniteFloat(final String name) {
        float value = finiteFloat(name);
        if (value <= 0.0f) {
            throw new IllegalArgumentException(name + " must be > 0");
        }
        return value;
    }

    static long nonNegativeLong(final String name) {
        try {
            long value = Long.parseLong(requiredEnv(name));
            if (value < 0L) {
                throw new IllegalArgumentException(name + " must be >= 0");
            }
            return value;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(name + " must be an integer", exception);
        }
    }

    static int positiveIntStrict(final String name) {
        try {
            int value = Integer.parseInt(requiredEnv(name));
            if (value <= 0) {
                throw new IllegalArgumentException(name + " must be > 0");
            }
            return value;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(name + " must be an integer", exception);
        }
    }

    static int integer(final String name) {
        try {
            return Integer.parseInt(requiredEnv(name));
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(name + " must be an integer", exception);
        }
    }

    static int nonNegativeIntStrict(final String name) {
        try {
            int value = Integer.parseInt(requiredEnv(name));
            if (value < 0) {
                throw new IllegalArgumentException(name + " must be >= 0");
            }
            return value;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(name + " must be an integer", exception);
        }
    }

    static boolean requiredBoolean(final String name) {
        String value = requiredEnv(name);
        if ("true".equals(value)) {
            return true;
        }
        if ("false".equals(value)) {
            return false;
        }
        throw new IllegalArgumentException(name + " must be true or false");
    }

    static boolean optionalBoolean(final String name, final boolean defaultValue) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        if ("true".equals(value)) {
            return true;
        }
        if ("false".equals(value)) {
            return false;
        }
        throw new IllegalArgumentException(name + " must be true or false");
    }

    static List<String> requiredCsv(final String name) {
        String value = requiredEnv(name);
        List<String> result = List.of(value.split(",", -1));
        if (result.stream().anyMatch(String::isBlank)
                || Set.copyOf(result).size() != result.size()) {
            throw new IllegalArgumentException(name + " must contain unique non-empty values");
        }
        return result;
    }

    static String env(final String name, final String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
