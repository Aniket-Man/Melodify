package com.aniket.melodify.app.data.audiobook.engine;

import ai.onnxruntime.*;
import org.json.*;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;

/** Offline Mithi v1 Edge ONNX Reader/Writer and exported depth heads.
 * Accepts phonemes and optional aligned word features, not raw text.
 */
public final class MithiEdgeProsody implements AutoCloseable {
    private static final int MAX_PHONES=400, HIDDEN=256, DEPTH=192, HEADS=13, BREATH=7, D_P=80, D_E=64, NO_PITCH=81;
    private static final int[] ABS={64,2,32,32,82,82,82,82,82,65,65,65,2};
    private static final int[] REL={64,2,32,32,161,161,161,161,161,129,129,129,2};
    private static final Set<Long> PAUSES=Set.of(1L,2L,3L,4L,5L,6L,9L,10L,16L);
    private static final List<String> LANGS=List.of("hi","en","bn","gu","kn","ml","mr","or","pa","ta","te");
    private static final List<String> VOICES=List.of("satvik","charvi","ahana","vaidehi","malini","jahnavi","anirban","nakul","vasant","siddhant");
    private final OrtEnvironment env;
    private final OrtSession reader,writer;
    private final DepthWeights weights;
    public record Prosody(long[] ids,int[][] p5) {}
    public MithiEdgeProsody(Path path,int nthread)throws OrtException,IOException{
        env=OrtEnvironment.getEnvironment();
        weights=new DepthWeights(path.resolve("depth.json"),path.resolve("depth.bin"));
        try(var o=new OrtSession.SessionOptions()){
            o.setIntraOpNumThreads(Math.min(4,Math.max(1,nthread)));o.setInterOpNumThreads(1);
            reader=env.createSession(path.resolve("reader.onnx").toString(),o);
            try{writer=env.createSession(path.resolve("writer_step.onnx").toString(),o);}
            catch(OrtException|RuntimeException e){try{reader.close();}catch(OrtException z){e.addSuppressed(z);}throw e;}
        }
    }
    public synchronized Prosody render(long[] phones,float[][] alignedWords,boolean[] alignment,String lang,String voice,
                                        long seed,double temperature)throws OrtException,IOException{
        int n=phones.length,speaker=VOICES.indexOf(voice),language=LANGS.indexOf(lang);
        if(n<2||n>MAX_PHONES||speaker<0||language<0||!Double.isFinite(temperature)||temperature<0||temperature>2)
            throw new IllegalArgumentException("Invalid Mithi request");
        for(long p:phones)if(p<0||p>=178)throw new IllegalArgumentException("Invalid phoneme ID");
        boolean useWords=alignedWords!=null||alignment!=null;
        if(useWords&&(alignedWords==null||alignment==null||alignedWords.length!=n||alignment.length!=n))
            throw new IllegalArgumentException("Word alignment does not match phonemes");
        float[] word=new float[n*768];
        if(useWords)for(int i=0;i<n;i++){
            if(alignedWords[i]==null||alignedWords[i].length!=768)throw new IllegalArgumentException("Missing word features");
            for(float v:alignedWords[i])if(!Float.isFinite(v))throw new IllegalArgumentException("Invalid word features");
            System.arraycopy(alignedWords[i],0,word,i*768,768);
        }
        try(OnnxTensor ids=longs(phones,1,n);
            OnnxTensor vals=OnnxTensor.createTensor(env,FloatBuffer.wrap(word),new long[]{1,n,768});
            OnnxTensor has=OnnxTensor.createTensor(env,new boolean[][]{useWords?alignment:new boolean[n]});
            OnnxTensor sp=longs(new long[]{speaker},1);
            OnnxTensor la=longs(new long[]{language},1);
            OrtSession.Result encoded=reader.run(Map.of("enc_ids",ids,"word_vec",vals,"has_word",has,"spk",sp,"lang",la))){
            OnnxValue memory=encoded.get("H").orElseThrow(()->new IOException("Missing reader output"));
            if(!(memory instanceof OnnxTensor))throw new IOException("Unexpected reader output");
            return write((OnnxTensor)memory,phones,new Random(seed),temperature);
        }
    }
    private Prosody write(OnnxTensor memory,long[] phones,Random rng,double temperature)throws OrtException,IOException{
        ArrayDeque<Integer> q=new ArrayDeque<>();for(int i=0;i<phones.length;i++)q.add(i);
        long[] ids=new long[MAX_PHONES+24], align=new long[ids.length], context=new long[ids.length*HEADS];
        int count=0,prevPitch=20,prevEnergy=24,breaths=0;
        boolean breath=false;
        while(!q.isEmpty()){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Mithi prosody cancelled");
            int ix=q.removeFirst();
            long p=breath?BREATH:phones[ix];
            ids[count]=p;align[count]=ix;
            float[] hidden=writerStep(memory,ids,align,context,count+1);
            int[] row=weights.row(hidden,prevPitch,prevEnergy,rng,temperature,
                    !breath&&PAUSES.contains(p)&&p!=BREATH&&!q.isEmpty()&&breaths<24);
            for(int j=0;j<HEADS;j++)context[count*HEADS+j]=row[j];
            if(row[1]==1)prevPitch=row[8];
            prevEnergy=row[11];
            breath=row[12]==1;
            if(breath){q.addFirst(ix);breaths++;}
            count++;
        }
        int[][] p5=new int[count][11];
        for(int i=0;i<count;i++){
            int at=i*HEADS;
            p5[i][0]=(int)context[at];
            if(i==0||i==count-1)p5[i][0]=Math.min(2,p5[i][0]);
            for(int j=1;j<11;j++)p5[i][j]=(int)context[at+j+1];
        }
        return new Prosody(Arrays.copyOf(ids,count),p5);
    }
    private float[] writerStep(OnnxTensor memory,long[] ids,long[] align,long[] ctx,int n)throws OrtException,IOException{
        try(OnnxTensor ph=longs(Arrays.copyOf(ids,n),1,n);
            OnnxTensor po=longs(Arrays.copyOf(align,n),1,n);
            OnnxTensor cx=longs(Arrays.copyOf(ctx,n*HEADS),1,n,HEADS);
            OrtSession.Result out=writer.run(Map.of("H",memory,"dec_ids",ph,"dec_map",po,"ctx",cx))){
            Object value=out.get("h").orElseThrow(()->new IOException("Missing writer hidden state")).getValue();
            float[] h=null;
            if(value instanceof float[][][] a && a.length==1 && a[0].length>0)h=a[0][a[0].length-1];
            if(value instanceof float[][] a && a.length>0)h=a[a.length-1];
            if(value instanceof float[] a)h=a;
            if(h==null||h.length!=HIDDEN)throw new IOException("Invalid writer shape");
            for(float x:h)if(!Float.isFinite(x))throw new IOException("Invalid writer state");
            return h;
        }
    }
    private OnnxTensor longs(long[] a,long... shape)throws OrtException{return OnnxTensor.createTensor(env,LongBuffer.wrap(a),shape);}
    @Override public synchronized void close()throws OrtException{try(var a=reader;var b=writer){}}
    private static final class DepthWeights {
        private final float[][][] w1=new float[HEADS][][],w2=new float[HEADS][][],emb=new float[HEADS][][];
        private final float[][] b1=new float[HEADS][], b2=new float[HEADS][];
        private final ByteBuffer data;
        private final Map<String,JSONObject> levels=new HashMap<>();
        DepthWeights(Path schema,Path binary)throws IOException{
            if(Files.size(schema)>100_000||Files.size(binary)>4_000_000)throw new IOException("Unexpected depth model size");
            try {
                JSONObject config=new JSONObject(new String(Files.readAllBytes(schema),java.nio.charset.StandardCharsets.UTF_8));
                if(config.getInt("d")!=HIDDEN)throw new IOException("Unexpected hidden width");
                JSONArray arr=config.getJSONArray("tensors");
                for(int i=0;i<arr.length();i++){
                    JSONObject x=arr.getJSONObject(i);
                    if(levels.put(x.getString("name")+":"+x.getString("part"),x)!=null)throw new IOException("Duplicate tensor");
                }
                data=ByteBuffer.wrap(Files.readAllBytes(binary)).order(ByteOrder.LITTLE_ENDIAN);
                for(int i=0;i<HEADS;i++){
                    w1[i]=matrix("w1_"+i,DEPTH,HIDDEN);b1[i]=floats("b1_"+i,DEPTH);
                    w2[i]=matrix("w2_"+i,REL[i],DEPTH);b2[i]=floats("b2_"+i,REL[i]);emb[i]=matrix("emb_"+i,ABS[i],HIDDEN);
                }
            } catch (JSONException error) {
                throw new IOException("Invalid depth model JSON",error);
            }
        }
        float[] floats(String k,int... dims)throws IOException{
            int n=1;for(int dim:dims)n*=dim;
            int offset=offset(k,"f","float32",dims,4*n);
            float[] out=new float[n];for(int i=0;i<n;i++)out[i]=data.getFloat(offset+4*i);
            return out;
        }
        float[][] matrix(String key,int rows,int cols)throws IOException{
            float[][] out=new float[rows][cols];
            if(levels.containsKey(key+":f")){
                float[] f=floats(key,rows,cols);
                for(int i=0;i<rows;i++)System.arraycopy(f,i*cols,out[i],0,cols);
            }else{
                int off=offset(key,"q","int8",new int[]{rows,cols},rows*cols);
                int scale=offset(key,"s","float32",new int[]{rows},rows*4);
                for(int i=0;i<rows;i++)for(int j=0;j<cols;j++)out[i][j]=data.get(off+i*cols+j)*data.getFloat(scale+i*4);
            }return out;
        }
        int offset(String key,String part,String type,int[] dims,int length)throws IOException{
            JSONObject t=levels.get(key+":"+part);
            if(t==null||!type.equals(t.optString("dtype")))throw new IOException("Missing depth tensor "+key);
            try {
                JSONArray d=t.getJSONArray("shape");
                if(d.length()!=dims.length)throw new IOException("Unexpected depth tensor rank");
                for(int i=0;i<dims.length;i++)if(d.getInt(i)!=dims[i])throw new IOException("Unexpected depth tensor dimension");
                int off=t.getInt("offset");
                if(off<0||off>data.capacity()-length)throw new IOException("Invalid depth tensor slice");
                return off;
            } catch (JSONException error) {
                throw new IOException("Invalid depth tensor metadata",error);
            }
        }
        static double gelu(double x){
            // Abramowitz-Stegun erf approximation; max absolute error <1.5e-7 in erf.
            double y=Math.abs(x)/Math.sqrt(2),t=1/(1+.3275911*y);
            double p=(((((1.061405429*t-1.453152027)*t)+1.421413741)*t-.284496736)*t+.254829592)*t;
            double erf=Math.copySign(1-p*Math.exp(-y*y),x);
            return .5*x*(1+erf);
        }
        int[] row(float[] hidden,int prevPitch,int prevEnergy,Random rng,double temp,boolean allowBreath){
            float[] acc=hidden.clone();int[] picked=new int[HEADS];double[] layer=new double[DEPTH];
            for(int i=0;i<HEADS;i++){
                int a;
                if(i>=2&&i<=8&&picked[1]==0)a=i>=4?NO_PITCH:0;
                else if(i==12&&!allowBreath)a=0;
                else {
                    for(int j=0;j<DEPTH;j++)layer[j]=gelu(dot(w1[i][j],acc,b1[i][j]));
                    double[] logits=new double[REL[i]];
                    for(int j=0;j<logits.length;j++){
                        double v=b2[i][j];for(int k=0;k<DEPTH;k++)v+=w2[i][j][k]*layer[k];
                        logits[j]=v;
                    }
                    int rel=sample(logits,rng,i>=1&&i<=3?0:temp);
                    if(i==4)a=clamp(prevPitch+rel-D_P,0,80);
                    else if(i>4&&i<=8)a=clamp(picked[i-1]+rel-D_P,0,80);
                    else if(i==9)a=clamp(prevEnergy+rel-D_E,0,64);
                    else if(i>9&&i<=11)a=clamp(picked[i-1]+rel-D_E,0,64);
                    else a=rel;
                }
                picked[i]=a;
                for(int j=0;j<HIDDEN;j++)acc[j]+=emb[i][a][j];
            }
            return picked;
        }
        static double dot(float[] a,float[] b,double v){for(int i=0;i<a.length;i++)v+=a[i]*b[i];return v;}
        static int clamp(int x,int min,int max){return Math.max(min,Math.min(max,x));}
        static int sample(double[] s,Random rng,double temp){
            int max=0;for(int i=1;i<s.length;i++)if(s[i]>s[max])max=i;
            if(temp<=0)return max;
            double norm=0;for(int i=0;i<s.length;i++)norm+=(s[i]=Math.exp((s[i]-s[max])/temp));
            double target=rng.nextDouble()*norm;
            for(int i=0;i<s.length;i++)if((target-=s[i])<=0)return i;
            return max;
        }
    }
}
