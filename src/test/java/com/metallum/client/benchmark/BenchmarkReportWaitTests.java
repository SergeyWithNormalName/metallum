package com.metallum.client.benchmark;

public final class BenchmarkReportWaitTests {
    private static void require(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        require(BenchmarkReportWait.evaluate(0,0,1,240)==BenchmarkReportWait.Decision.PENDING);
        require(BenchmarkReportWait.evaluate(1,1,1,240)==BenchmarkReportWait.Decision.READY);
        for (int error = -6; error < 0; error++)
            require(BenchmarkReportWait.evaluate(error,0,1,240)==BenchmarkReportWait.Decision.FAILED);
        require(BenchmarkReportWait.evaluate(2,0,1,240)==BenchmarkReportWait.Decision.FAILED);
        require(BenchmarkReportWait.evaluate(0,-1,1,240)==BenchmarkReportWait.Decision.FAILED);
        require(BenchmarkReportWait.evaluate(0,0,0,240)==BenchmarkReportWait.Decision.FAILED);
        require(BenchmarkReportWait.evaluate(0,0,1,0)==BenchmarkReportWait.Decision.FAILED);
        require(BenchmarkReportWait.evaluate(0,BenchmarkReportWait.TIMEOUT_NANOS,1,240)==BenchmarkReportWait.Decision.TIMED_OUT);
        require(BenchmarkReportWait.evaluate(1,BenchmarkReportWait.TIMEOUT_NANOS,1,240)==BenchmarkReportWait.Decision.TIMED_OUT);
        require(BenchmarkReportWait.evaluate(0,0,240,240)==BenchmarkReportWait.Decision.TIMED_OUT);
        System.out.println("Benchmark report wait contracts passed");
    }
}
