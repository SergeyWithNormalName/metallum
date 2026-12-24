package com.metallum.client.benchmark;

/** Finish-only scalar decision, independent of Minecraft/native loading and render admission. */
final class BenchmarkReportWait {
    static final long TIMEOUT_NANOS = 5_000_000_000L;
    enum Decision { READY, PENDING, FAILED, TIMED_OUT }

    static Decision evaluate(final int nativeStatus, final long elapsedNanos,
            final int frames, final int frameLimit) {
        if (elapsedNanos < 0L || frames < 1 || frameLimit < 1
                || (nativeStatus != 0 && nativeStatus != 1)) return Decision.FAILED;
        if (elapsedNanos >= TIMEOUT_NANOS || frames >= frameLimit) return Decision.TIMED_OUT;
        return nativeStatus == 1 ? Decision.READY : Decision.PENDING;
    }
}
