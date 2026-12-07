import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import android.os.Process;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.FileInputStream;
import java.io.FileReader;
import java.nio.LongBuffer;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Standalone synthetic benchmark. Compile with javac/d8; run with app_process64, never install. */
public final class ThxPhoneBenchmark {
    private static final String[] INPUTS = {"input_ids", "attention_mask", "marker_pos", "marker_mask", "qtype"};

    public static void main(String[] args) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            int threads = Integer.parseInt(args[3]);
            long before = memory("VmRSS:");
            long start = System.nanoTime();
            OrtEnvironment environment = OrtEnvironment.getEnvironment();
            try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
                options.setIntraOpNumThreads(threads);
                options.setInterOpNumThreads(1);
                try (OrtSession session = environment.createSession(args[0], options)) {
                    System.out.printf("cold_load_ms=%.3f rss_before_kib=%d rss_loaded_kib=%d%n",
                        millis(System.nanoTime() - start), before, memory("VmRSS:"));
                    sample(environment, session, args[1], "single_question");
                    sample(environment, session, args[2], "all_questions");
                }
            }
            System.out.printf("peak_rss_kib=%d%n", memory("VmHWM:"));
            System.exit(0);
        } catch (Exception e) {
            // This process is only used with synthetic fixture inputs; still do not print exception messages.
            System.err.println("benchmark_failed=" + e.getClass().getSimpleName());
            System.exit(1);
        }
    }

    private static void sample(OrtEnvironment env, OrtSession session, String binary, String label) throws Exception {
        try (DataInputStream in = new DataInputStream(new FileInputStream(binary))) {
            int n = in.readInt(), questions = in.readInt(), length = in.readInt();
            if (n < 5 || n > 100 || questions < 1 || questions > 12 || length < 1 || length > 1024) {
                throw new IllegalArgumentException();
            }
            long[] times = new long[n - 2];
            for (int i = 0; i < n; i++) {
                Map<String, OnnxTensor> input = new LinkedHashMap<>();
                try {
                    input.put(INPUTS[0], longs(env, in, questions, length));
                    input.put(INPUTS[1], longs(env, in, questions, length));
                    input.put(INPUTS[2], longs(env, in, questions, 2));
                    boolean[][] all = new boolean[questions][2];
                    for (boolean[] row : all) for (int j = 0; j < row.length; j++) row[j] = in.readInt() == 1;
                    input.put(INPUTS[3], OnnxTensor.createTensor(env, all));
                    input.put(INPUTS[4], longs(env, in, questions, 0));
                    long start = System.nanoTime();
                    try (OrtSession.Result result = session.run(input)) {
                        float[][] logits = (float[][]) result.get(0).getValue();
                        if (logits.length != questions || logits[0].length != 2 ||
                            !Float.isFinite(logits[0][0]) || !Float.isFinite(logits[0][1])) throw new IllegalStateException();
                    }
                    if (i >= 2) times[i - 2] = System.nanoTime() - start;
                } finally {
                    for (OnnxTensor value : input.values()) value.close();
                }
            }
            Arrays.sort(times);
            System.out.printf("%s samples=%d p50_ms=%.3f p95_ms=%.3f peak_rss_kib=%d%n", label, times.length,
                millis(times[(int) Math.ceil(times.length * .50) - 1]),
                millis(times[(int) Math.ceil(times.length * .95) - 1]), memory("VmHWM:"));
        }
    }

    private static OnnxTensor longs(OrtEnvironment env, DataInputStream in, int rows, int columns) throws Exception {
        long[] values = new long[rows * Math.max(1, columns)];
        for (int i = 0; i < values.length; i++) values[i] = in.readInt();
        return OnnxTensor.createTensor(env, LongBuffer.wrap(values), columns == 0 ? new long[] {rows} : new long[] {rows, columns});
    }

    private static long memory(String field) throws Exception {
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/status"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith(field)) return Long.parseLong(line.split("\\s+")[1]);
            }
        }
        return -1;
    }

    private static double millis(long nanos) { return nanos / 1_000_000.0; }
}
