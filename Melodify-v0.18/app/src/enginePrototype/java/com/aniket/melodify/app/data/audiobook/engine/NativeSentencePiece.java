package com.aniket.melodify.app.data.audiobook.engine;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
public final class NativeSentencePiece implements AutoCloseable {
    static { System.loadLibrary("melodify_sentencepiece"); }
    private long handle;
    public NativeSentencePiece(Path model) throws IOException { handle=open(utf8(model.toString())); }
    public synchronized List<String> encode(String text) throws IOException {
        return Arrays.stream(pieces(live(),utf8(text))).map(x->new String(x,StandardCharsets.UTF_8))
            .collect(Collectors.toList());
    }
    public synchronized int[] encodeIds(String text) throws IOException {
        return tokenIds(live(), utf8(text));
    }
    private static native int[] tokenIds(long h, byte[] text) throws IOException;
    public synchronized String decode(List<String> tokens) throws IOException {
        byte[][] raw=tokens.stream().map(NativeSentencePiece::utf8).toArray(byte[][]::new);
        return new String(join(live(),raw),StandardCharsets.UTF_8);
    }
    private long live(){if(handle==0)throw new IllegalStateException("Tokenizer closed");return handle;}
    private static byte[] utf8(String s){return s.getBytes(StandardCharsets.UTF_8);}
    @Override public synchronized void close(){if(handle!=0){dispose(handle);handle=0;}}
    private static native long open(byte[] p) throws IOException;
    private static native byte[][] pieces(long h,byte[] s) throws IOException;
    private static native byte[] join(long h,byte[][] p) throws IOException;
    private static native void dispose(long h);
}
