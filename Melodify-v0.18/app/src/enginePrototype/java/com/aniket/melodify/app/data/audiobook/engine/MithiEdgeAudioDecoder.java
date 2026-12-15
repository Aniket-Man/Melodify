package com.aniket.melodify.app.data.audiobook.engine;

import ai.onnxruntime.*;
import java.io.*;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.nio.file.*;
import java.util.Map;

/** Mithi v1 Edge acoustic decoder. The frontend and the writer still supply phonemes and P5 prosody codes. */
public final class MithiEdgeAudioDecoder implements AutoCloseable {
    public static final int SAMPLE_RATE=24_000;
    private static final int MAX_FRAMES=1_500; // capped per synthesis segment, not per book
    private final OrtEnvironment env;
    private final OrtSession session;

    public MithiEdgeAudioDecoder(Path verifiedUnpackedDecoder, int threads) throws OrtException {
        env=OrtEnvironment.getEnvironment();
        try(var o=new OrtSession.SessionOptions()){
            o.setIntraOpNumThreads(Math.min(4,Math.max(1,threads)));
            o.setInterOpNumThreads(1);
            session=env.createSession(verifiedUnpackedDecoder.toString(),o);
        }
    }

    /** P5 columns: duration, unvoiced prefix/suffix, five pitch bins, three energy bins. */
    public synchronized float[] decode(long[] phonemes, int[][] p5, float[] style) throws IOException, OrtException {
        int n=phonemes.length, total=0;
        if(n<2||n>512||p5.length!=n||style.length!=128) throw new IllegalArgumentException("Invalid Mithi dimensions");
        for(int i=0;i<n;i++){
            if(phonemes[i]<0||phonemes[i]>=178||p5[i].length!=11) throw new IllegalArgumentException("Invalid Mithi token");
            for(int j=0;j<11;j++){
                int max=j==0?63:j<3?31:j<8?81:64;
                if(p5[i][j]<0||p5[i][j]>max) throw new IllegalArgumentException("Invalid Mithi prosody");
            }
            total+=p5[i][0];
        }
        for(float x:style) if(!Float.isFinite(x)) throw new IllegalArgumentException("Invalid Mithi voice");
        if(total<1||total>MAX_FRAMES) throw new IOException("Mithi utterance exceeds the segment duration limit");
        float[] alignment=new float[n*total], f0=new float[total*2], energy=new float[total*2];
        int t=0;
        for(int i=0;i<n;i++){
            int[] row=p5[i]; int d=row[0], frames=d*2;
            for(int x=0;x<d;x++) alignment[i*total+t+x]=1f;
            for(int x=0;x<frames;x++) energy[t*2+x]=(float)(-6+.25*interp(row,8,3,x,frames));
            boolean pitched=true;for(int j=3;j<8;j++) if(row[j]==81) pitched=false;
            int from=Math.min(row[1],frames), to=frames-Math.min(row[2],frames);
            if(pitched) for(int x=from;x<to;x++){
                double st=-10+.5*interp(row,3,5,x-from,to-from)+.6;
                f0[2*t+x]=(float)(100*Math.pow(2,st/12));
            }
            t+=d;
        }
        if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Mithi segment cancelled");
        try(OnnxTensor ids=OnnxTensor.createTensor(env,LongBuffer.wrap(phonemes),new long[]{1,n});
            OnnxTensor aln=tensor(alignment,1,n,total);
            OnnxTensor pitch=tensor(f0,1,2*total);
            OnnxTensor en=tensor(energy,1,2*total);
            OnnxTensor voice=tensor(style,1,128);
            OrtSession.Result result=session.run(Map.of("ids",ids,"aln",aln,"f0",pitch,"en",en,"style",voice))){
            Object out=result.get("audio").orElseThrow(()->new IOException("Mithi audio output missing")).getValue();
            if(!(out instanceof float[][])) throw new IOException("Mithi audio type mismatch");
            float[][] rows=(float[][])out;
            if(rows.length!=1||rows[0].length<1||rows[0].length>SAMPLE_RATE*40)
                throw new IOException("Mithi audio sample count invalid");
            for(float x:rows[0]) if(!Float.isFinite(x)) throw new IOException("Mithi produced invalid samples");
            if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Mithi segment cancelled");
            return rows[0];
        }
    }
    private static double interp(int[] values,int start,int count,int x,int frames){
        double p=Math.max(0,Math.min(count-1,(x+.5)*count/frames-.5));
        int low=(int)p, high=Math.min(count-1,low+1);
        return values[start+low]+(p-low)*(values[start+high]-values[start+low]);
    }
    private OnnxTensor tensor(float[] a,long... shape) throws OrtException {
        return OnnxTensor.createTensor(env,FloatBuffer.wrap(a),shape);
    }
    public static void writeWav(Path output,float[] samples) throws IOException {
        if(samples.length<1||samples.length>SAMPLE_RATE*40) throw new IllegalArgumentException("Invalid sample count");
        for(float x:samples) if(!Float.isFinite(x)) throw new IOException("Invalid audio sample");
        try(DataOutputStream d=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(output)))){
            d.writeBytes("RIFF");d.writeInt(Integer.reverseBytes(36+samples.length*2));d.writeBytes("WAVEfmt ");
            d.writeInt(Integer.reverseBytes(16));d.writeShort(Short.reverseBytes((short)1));d.writeShort(Short.reverseBytes((short)1));
            d.writeInt(Integer.reverseBytes(SAMPLE_RATE));d.writeInt(Integer.reverseBytes(SAMPLE_RATE*2));
            d.writeShort(Short.reverseBytes((short)2));d.writeShort(Short.reverseBytes((short)16));
            d.writeBytes("data");d.writeInt(Integer.reverseBytes(samples.length*2));
            for(float x:samples) d.writeShort(Short.reverseBytes((short)Math.round(Math.max(-1f,Math.min(x,1f))*32767f)));
        }
    }
    @Override public synchronized void close() throws OrtException { session.close(); }
}
