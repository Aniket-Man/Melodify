package com.aniket.melodify.app.data.audiobook.engine;

import ai.onnxruntime.*;
import java.io.IOException;
import java.nio.LongBuffer;
import java.nio.file.Path;
import java.util.Map;

/** Runs the installed Mithi meaning encoder, then pools aligned subwords for the reader. */
final class MithiEdgeWordContext implements AutoCloseable {
    static final int WIDTH = 768;
    record WordContext(float[][] vectors, boolean[] present) {}
    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final OrtSession bert;

    MithiEdgeWordContext(Path graph, int threads) throws OrtException {
        try (var options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(Math.max(1, threads));
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT);
            bert = env.createSession(graph.toString(), options);
        }
    }

    synchronized WordContext align(long[] ids, int[] subwordOwners, int[] phoneWords, int wordCount)
        throws OrtException, IOException {
        if (ids.length < 3 || ids.length > 1024 || ids.length != subwordOwners.length ||
            wordCount < 1 || wordCount > ids.length || phoneWords.length > 1024)
            throw new IOException("Invalid Mithi word alignment");
        for (long id : ids) if (id < 0) throw new IOException("Invalid Mithi BERT token");
        for (int owner : subwordOwners) if (owner < -1 || owner >= wordCount)
            throw new IOException("Invalid Mithi subword owner");
        for (int word : phoneWords) if (word < -1 || word >= wordCount)
            throw new IOException("Invalid Mithi phone owner");
        try (var pieces = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), new long[]{1,ids.length});
             var result = bert.run(Map.of("pieces", pieces))) {
            var hidden = result.get("hidden").orElseThrow(() -> new IOException("Missing Mithi BERT hidden output"));
            if (!(hidden instanceof OnnxTensor tensor)) throw new IOException("Invalid Mithi BERT hidden output");
            var values = tensor.getFloatBuffer();
            if (values == null || values.remaining() != ids.length * WIDTH)
                throw new IOException("Unexpected Mithi BERT output shape");
            float[][] sums = new float[wordCount][WIDTH];
            int[] counts = new int[wordCount];
            for (int i=0; i<ids.length; i++) {
                int word = subwordOwners[i];
                if (word < 0) continue;
                counts[word]++;
                for (int j=0; j<WIDTH; j++) sums[word][j] += values.get(i*WIDTH+j);
            }
            for (int w=0; w<wordCount; w++) if (counts[w]>0) {
                for (int j=0; j<WIDTH; j++) sums[w][j] /= counts[w];
            }
            float[][] vectors = new float[phoneWords.length][WIDTH];
            boolean[] present = new boolean[phoneWords.length];
            for (int i=0; i<phoneWords.length; i++) {
                int word = phoneWords[i];
                if (word >= 0 && counts[word] > 0) {
                    System.arraycopy(sums[word],0,vectors[i],0,WIDTH);
                    present[i] = true;
                }
            }
            return new WordContext(vectors,present);
        }
    }

    @Override public synchronized void close() throws OrtException { bert.close(); }
}
