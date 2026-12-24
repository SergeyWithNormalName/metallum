package com.metallum.client.metalfx;

import com.metallum.client.renderer.interpolation.AdaptiveSpatialFrameInterpolationPolicy;

final class ManualFiPacingTests {
    private ManualFiPacingTests() {
    }

    private static final long SECOND = 1_000_000_000L;
    private static final long TICK = 33_333_333L;

    private static final class Trial {
        final ManualFiPacing pacing = new ManualFiPacing();
        final int target;
        final boolean temporal;
        long started;

        Trial(int target) {
            this(target, false);
        }

        Trial(int target, boolean temporal) {
            this.target = target;
            this.temporal = temporal;
            qualify(SECOND, 1);
        }

        void qualify(long now, long session) {
            for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
                now += TICK;
                pacing.update(target, 0, target, true, false, false, session, 0, now, false, false, temporal);
            }
            started = now;
            require(pacing.sourceLimitAt(now) == target, "qualified cap must become active");
        }

        void sample(double at, long session, long generated, boolean healthy) {
            input(at, target, session, generated, healthy, false, false);
        }

        void input(double at, double source, long session, long generated, boolean healthy,
                   boolean failure, boolean pressure) {
            pacing.update(target, 0, source, true, false, healthy, session, generated, time(at), failure, pressure, temporal);
        }

        void proveWarmCadence(long session) {
            for (int second = 1; second <= 7; ++second) {
                sample(second, session, 28L * second, true);
            }
        }

        boolean retainingWorkspace(double at) {
            return pacing.retainingWorkspaceAt(time(at));
        }

        int cap(double at) {
            return pacing.sourceLimitAt(time(at));
        }

        long time(double seconds) {
            return started + Math.round(seconds * SECOND);
        }
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    static void run() {
        Trial acquire = new Trial(30);
        require(acquire.cap(5.999) == 30 && acquire.cap(6) == 0,
                "zero progress through Java/native setup must expire at six seconds");
        acquire.sample(6.001, 1, 1, true);
        require(acquire.cap(6.001) == 0, "a late first callback must not resurrect the lease");

        Trial proof = new Trial(30);
        proof.sample(3.8, 2, 1000, false);
        proof.sample(5.8, 2, 1001, false);
        proof.sample(6.8, 2, 1020, false);
        proof.sample(7.8, 2, 1050, false);
        proof.sample(8.8, 2, 1070, false);
        require(proof.cap(8.999) == 30 && proof.cap(9) == 0,
                "late physical proof must reach the hard nine-second startup deadline");

        Trial earlyProof = new Trial(30);
        earlyProof.sample(2, 1, 1, false);
        earlyProof.sample(3, 1, 20, false);
        earlyProof.sample(4, 1, 40, false);
        earlyProof.sample(5, 1, 60, false);
        require(earlyProof.cap(5.999) == 30 && earlyProof.cap(6) == 0,
                "earlier proof must expire four seconds from its first displayed frame");

        Trial stalled = new Trial(30);
        stalled.sample(4.0, 1, 10, false);
        stalled.sample(4.4, 2, 90, false);
        require(stalled.cap(5.249) == 30 && stalled.cap(5.25) == 0,
                "count from a replacement session must not count as current proof motion");
        stalled.sample(5.3, 2, 91, false);
        require(stalled.cap(5.3) == 0, "a missing-progress deadline restores real-only");
        stalled.qualify(stalled.time(5.3) + ManualFiPacing.RETRY_DELAY_NANOS, 2);
        require(stalled.cap(0.01) == 30, "a fresh trial resumes after normal retry dwell");

        Trial healthy = new Trial(30);
        healthy.sample(4.0, 1, 1, false);
        healthy.sample(5.0, 1, 25, false);
        healthy.sample(6.0, 1, 65, true);
        require(healthy.cap(9.999) == 30 && healthy.cap(10) == 0,
                "verified output must hand back to the ordinary renewable four-second lease");

        Trial pressure = new Trial(30);
        pressure.input(1.0, 30, 1, 0, false, false, true);
        pressure.input(1.1, 30, 1, 0, false, false, false);
        pressure.input(1.2, 30, 1, 0, false, false, true);
        pressure.input(1.3, 30, 1, 0, false, false, true);
        require(pressure.cap(1.3) == 30, "isolated pressure must not abort the probe");
        pressure.input(1.4, 30, 1, 0, false, false, true);
        require(pressure.cap(1.4) == 0, "sustained pressure must promptly restore real-only");

        Trial failure = new Trial(30);
        failure.input(0.5, 30, 1, 0, false, true, false);
        require(failure.cap(0.5) == 0, "typed transport failures must promptly restore real-only");

        Trial collapse = new Trial(30);
        collapse.input(1.0, 24, 1, 0, false, false, false);
        collapse.input(1.7, 30, 1, 0, false, false, false);
        require(collapse.cap(1.7) == 30, "a temporary source dip must not abort proof");
        collapse.input(2.0, 24, 1, 0, false, false, false);
        collapse.input(3.0, 25, 1, 0, false, false, false);
        require(collapse.cap(3.0) == 0, "a sustained source collapse must restore real-only");

        Trial temporal120 = new Trial(60, true);
        temporal120.sample(2.4, 1, 20, false);
        temporal120.sample(3.5, 1, 48, false);
        temporal120.sample(4.5, 1, 77, false);
        require(temporal120.cap(4.5) == 60, "Temporal keeps its cap while physical proof is progressing");
        temporal120.sample(5.4, 1, 112, true);
        require(temporal120.cap(9.399) == 60 && temporal120.cap(9.4) == 0,
                "A healthy Temporal probe must return to the ordinary progress lease");

        Trial temporalStalled = new Trial(60, true);
        temporalStalled.sample(3.5, 1, 28, false);
        require(temporalStalled.cap(4.749) == 60 && temporalStalled.cap(4.75) == 0,
                "An unproven Temporal probe must release its cap when physical progress stops");

        Trial oneTwenty = new Trial(60);
        require(oneTwenty.cap(3.999) == 60 && oneTwenty.cap(4) == 0,
                "60→120 must keep its original startup clock");

        ManualFiPacing fallback = new ManualFiPacing();
        long now = SECOND;
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            now += TICK;
            fallback.update(60, 30, 38, false, true, false, 1, 0, now, false, false, true);
        }
        require(fallback.targetSourceRate() == 30 && fallback.sourceLimitAt(now) == 30,
                "a sustainable 30→60 pair can serve as a subtarget of 120");
        fallback.update(60, 30, 75, true, true, false, 1, 0, now + TICK, false, false, true);
        require(fallback.sourceLimitAt(now + TICK) == 30, "a live trial retains its reference cadence");

        ManualFiPacing mixedRates = new ManualFiPacing();
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES * 2; frame++) {
            boolean fast = frame % 2 == 0;
            now += TICK;
            mixedRates.update(60, 30, fast ? 75 : 38, fast, true, false, 1, 0, now, false, false, true);
        }
        require(mixedRates.sourceLimitAt(now) == 0, "confirmation must describe one sustainable source cadence");

        verifyWarmRetry();

        for (double source : new double[]{26, 55}) {
            ManualFiPacing noGain = new ManualFiPacing();
            for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
                now += TICK;
                noGain.update(60, 30, source, false, true, false, 1, 0, now, false, false, true);
            }
            require(noGain.sourceLimitAt(now) == 0, "a fallback cannot cap inadequate sources or provide tiny gains");
        }
    }

    private static void verifyWarmRetry() {
        Trial warm = new Trial(30, true);
        warm.proveWarmCadence(1);
        warm.sample(11.0, 1, 196, false);
        require(warm.cap(11.0) == 0 && warm.retainingWorkspace(11.0),
                "successful expired lease retains only its workspace");
        warm.sample(11.749, 1, 196, false);
        require(warm.cap(11.749) == 0, "warm retry cannot cap during the short holdoff");
        warm.qualify(warm.time(11.75), 1);
        require(!warm.retainingWorkspace(0.0), "a new qualified lease owns its workspace");
        warm.proveWarmCadence(1);
        warm.sample(11.0, 1, 196, false);
        require(warm.cap(11.0) == 0 && !warm.retainingWorkspace(11.0),
                "only one warm retry is allowed in a thirty-second window");

        Trial pressure = new Trial(30, true);
        pressure.proveWarmCadence(1);
        pressure.sample(11.0, 1, 196, false);
        pressure.input(11.2, 30, 1, 196, false, true, false);
        require(!pressure.retainingWorkspace(11.2) && pressure.cap(11.2) == 0,
                "hard transport failure discards retained workspace");
        for (int frame = 0; frame < AdaptiveSpatialFrameInterpolationPolicy.ENABLE_CONFIRMATION_FRAMES; frame++) {
            pressure.sample(16.0 + frame / 30.0, 1, 196, false);
        }
        require(pressure.cap(17.0) == 0, "failed transport restores the ordinary cooldown");

        Trial grace = new Trial(30, true);
        grace.proveWarmCadence(1);
        grace.sample(11.0, 1, 196, false);
        require(grace.retainingWorkspace(13.499) && !grace.retainingWorkspace(13.5)
                        && grace.cap(13.5) == 0,
                "unused workspace expires independently of the input cap");

        Trial replaced = new Trial(30, true);
        replaced.proveWarmCadence(1);
        replaced.sample(7.1, 2, 20_000, true);
        replaced.sample(11.0, 2, 20_000, false);
        require(replaced.cap(11.0) == 0 && !replaced.retainingWorkspace(11.0),
                "another session cannot renew or inherit confirmed warm cadence");

        Trial cold = new Trial(30, true);
        cold.sample(6.0, 1, 0, false);
        require(cold.cap(6.0) == 0 && !cold.retainingWorkspace(6.0),
                "probation without physical proof never retains workspace");
    }
}
