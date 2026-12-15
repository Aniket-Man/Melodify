package com.aniket.melodify.app.data.audiobook.engine;

import ai.onnxruntime.*;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.LongBuffer;
import java.nio.file.Path;
import java.util.*;

/** Native ORT greedy decoding for the pinned English-to-Indic INT8 pack. */
public final class IndicTrans2Runtime implements AutoCloseable {
    private static final int EOS = 2;
    private final OrtEnvironment env;
    private final OrtSession encoder, initial, cached;
    private boolean closed;
    private IndicTrans2Runtime(OrtEnvironment env, OrtSession e, OrtSession i, OrtSession c) {
        this.env = env; encoder = e; initial = i; cached = c;
    }
    public static IndicTrans2Runtime open(Path verifiedPack, int threads) throws OrtException {
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        OrtSession e = null, i = null, c = null;
        try (OrtSession.SessionOptions settings = new OrtSession.SessionOptions()) {
            settings.setIntraOpNumThreads(Math.max(1, Math.min(4, threads)));
            settings.setInterOpNumThreads(1);
            // Compare pinned INT8 fixtures without platform-dependent graph fusion.
            settings.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT);
            e = env.createSession(verifiedPack.resolve("encoder_model.onnx").toString(), settings);
            i = env.createSession(verifiedPack.resolve("decoder_model.onnx").toString(), settings);
            c = env.createSession(verifiedPack.resolve("decoder_with_past_model.onnx").toString(), settings);
            return new IndicTrans2Runtime(env, e, i, c);
        } catch (OrtException | RuntimeException error) {
            closeAfterFailure(c, error); closeAfterFailure(i, error); closeAfterFailure(e, error); throw error;
        }
    }
    /** Source IDs include language tags and EOS. Returns target IDs without EOS. */
    public synchronized int[] infer(int[] source, int limit) throws OrtException, IOException {
        if (closed) throw new IllegalStateException("Model is closed");
        if (source.length < 3 || source.length > 256 || source[source.length-1] != EOS ||
                limit < 1 || limit > 255 || Arrays.stream(source).anyMatch(id -> id < 0 || id >= 32322)) {
            throw new IllegalArgumentException("Invalid IndicTrans2 token bounds");
        }
        cancel();
        long[] ids = new long[source.length], attention = new long[source.length];
        for (int x = 0; x < source.length; x++) { ids[x] = source[x]; attention[x] = 1; }
        try (OnnxTensor src = tensor(ids); OnnxTensor attn = tensor(attention);
             OrtSession.Result enc = encoder.run(Map.of("input_ids", src, "attention_mask", attn));
             OnnxTensor start = tensor(new long[]{EOS});
             OrtSession.Result first = initial.run(Map.of("input_ids", start, "encoder_attention_mask", attn,
                     "encoder_hidden_states", value(enc,"last_hidden_state")))) {
            return decode(first, attn, limit);
        }
    }
    /** Diagnostic oracle for the smoke test: recompute the whole prefix on every step. */
    synchronized int[] inferWithoutCacheForProbe(int[] source, int limit) throws OrtException, IOException {
        if (closed) throw new IllegalStateException("Model is closed");
        long[] ids = new long[source.length], attention = new long[source.length];
        for (int x = 0; x < source.length; x++) { ids[x] = source[x]; attention[x] = 1; }
        long[] prefix = new long[limit + 1];
        prefix[0] = EOS;
        int[] translated = new int[limit];
        try (OnnxTensor src = tensor(ids); OnnxTensor attn = tensor(attention);
             OrtSession.Result enc = encoder.run(Map.of("input_ids", src, "attention_mask", attn))) {
            for (int x = 0; x < limit; x++) {
                cancel();
                try (OnnxTensor tokens = tensor(Arrays.copyOf(prefix, x + 1));
                     OrtSession.Result next = initial.run(Map.of("input_ids", tokens,
                             "encoder_attention_mask", attn, "encoder_hidden_states", value(enc,"last_hidden_state")))) {
                    int id = argmax(value(next, "logits"));
                    if (id == EOS) return Arrays.copyOf(translated, x);
                    translated[x] = id;
                    prefix[x + 1] = id;
                }
            }
        }
        throw new IOException("Reference decoder exceeded the translation length limit");
    }
    private int[] decode(OrtSession.Result first, OnnxTensor mask, int limit) throws OrtException, IOException {
        int[] out = new int[limit];
        OrtSession.Result last = first;
        try {
            for (int x = 0; x < limit; x++) {
                cancel();
                int token = argmax(value(last,"logits"));
                if (token == EOS) return Arrays.copyOf(out,x);
                out[x] = token;
                try (OnnxTensor t = tensor(new long[]{token})) {
                    Map<String,OnnxTensorLike> inputs = new HashMap<>();
                    inputs.put("input_ids",t); inputs.put("encoder_attention_mask",mask);
                    for (String name : cached.getInputNames()) {
                        if (!name.startsWith("past_key_values.")) continue;
                        String output = "present."+name.substring("past_key_values.".length());
                        inputs.put(name,value(name.contains(".encoder.")?first:last,output));
                    }
                    OrtSession.Result previous = last;
                    last = cached.run(inputs);
                    if (previous != first) previous.close();
                }
            }
            cancel();
            if (argmax(value(last,"logits")) == EOS) return out;
            throw new IOException("IndicTrans2 exceeded the translation length limit");
        } finally { if (last != first) last.close(); }
    }
    private OnnxTensor tensor(long[] a) throws OrtException {
        return OnnxTensor.createTensor(env, LongBuffer.wrap(a), new long[]{1,a.length});
    }
    private static OnnxTensor value(OrtSession.Result r,String name) throws IOException {
        OnnxValue v = r.get(name).orElseThrow(() -> new IOException("Missing tensor: " + name));
        if (!(v instanceof OnnxTensor)) throw new IOException("Unexpected tensor: " + name);
        return (OnnxTensor)v;
    }
    private static int argmax(OnnxTensor t) throws OrtException, IOException {
        Object o = t.getValue();
        if (!(o instanceof float[][][])) throw new IOException("Unexpected logits type");
        float[][][] rows=(float[][][])o;
        if (rows.length!=1||rows[0].length<1||rows[0][rows[0].length-1].length<4) throw new IOException("Unexpected logits shape");
        float[] row=rows[0][rows[0].length-1]; int best=-1; float max=Float.NEGATIVE_INFINITY;
        for(int i=0;i<row.length;i++) if(Float.isFinite(row[i])&&row[i]>max){best=i;max=row[i];}
        if(best<0) throw new IOException("Invalid logits");
        return best;
    }
    private static void cancel() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Translation cancelled");
    }
    private static void closeAfterFailure(OrtSession s, Throwable error) {
        if (s != null) try { s.close(); } catch(OrtException close){error.addSuppressed(close);}
    }
    @Override public synchronized void close() throws OrtException {
        if(closed)return; closed=true;
        try(OrtSession a=encoder;OrtSession b=initial;OrtSession c=cached) {}
    }
}
