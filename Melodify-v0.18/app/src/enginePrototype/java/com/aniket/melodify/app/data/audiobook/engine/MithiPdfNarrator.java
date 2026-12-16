package com.aniket.melodify.app.data.audiobook.engine;

import android.content.Context;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.json.JSONObject;

/** Generates offline mono 24 kHz PCM from Bengali/Hindi PDF sentences. */
public final class MithiPdfNarrator implements AutoCloseable {
    private final MithiOfflinePhonemizer phonemizer;
    private final Path pack,assets;
    private final boolean installed;

    public MithiPdfNarrator(Context context,Path pack,Path assets) throws IOException {
        this.pack=pack;this.assets=assets;
        installed=java.nio.file.Files.isRegularFile(assets.resolve("mithi_py.zip"));
        phonemizer=new MithiOfflinePhonemizer(context,installed ? assets : assets.resolve("espeak-web"));
    }

    public synchronized float[] render(String text,String lang,String voice)throws Exception{
        if(!lang.equals("bn")&&!lang.equals("hi"))throw new IOException("This Mithi provider only supports tested Bengali and Hindi");
        if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Narration cancelled");
        String passage=text.replaceAll("[.!?।॥]+$","").strip();
        if(passage.isEmpty())throw new IOException("Missing translated passage");
        if(voice==null||!voice.matches("[a-z]{2,30}"))throw new IOException("Choose a valid Mithi voice");
        var symbols=new MithiEdgePhoneVocabulary(assets.resolve(installed ? "mithi_py.zip" : "mithi-phone-vocab.json"));
        long[] phones=symbols.encode(phonemizer.phonemize(passage,lang)+".");
        var words=List.of(passage.split("\\s+"));
        float[][] features=null;
        boolean[] alignment=null;
        int[] owners;
        try{owners=MithiEdgePhoneGroups.owners(phones,symbols.space(),symbols.punctuation(),words.size());}
        catch(IOException mismatch){owners=null;}
        if(owners!=null) {
            try(var tokenizer=new MithiEdgeWordInput(pack);
                var bert=new MithiEdgeWordContext(pack.resolve("bert.onnx"),2)){
                var pieces=tokenizer.encode(words);
                var vectors=bert.align(pieces.ids(),pieces.owners(),owners,words.size());
                features=vectors.vectors();
                alignment=vectors.present();
            }
        }
        var styles=new JSONObject(Files.readString(pack.resolve("voices.json"),StandardCharsets.UTF_8));
        var styleArray=styles.getJSONArray(voice);
        var style=new float[128];
        for(int i=0;i<style.length;i++)style[i]=(float)styleArray.getDouble(i);
        try(var model=new MithiEdgeProsody(pack,2);
            var decoder=new MithiEdgeAudioDecoder(pack.resolve("decoder.onnx"),2)){
            var result=model.render(phones,features,alignment,lang,voice,42,.7);
            var audio=decoder.decode(result.ids(),result.p5(),style);
            double energy=0;
            for(float x:audio){
                if(!Float.isFinite(x))throw new IOException("Invalid Mithi sample");
                energy+=x*x;
            }
            if(audio.length<12_000||energy<.001)throw new IOException("No audible speech generated");
            return audio;
        }
    }

    @Override public synchronized void close() throws IOException {phonemizer.close();}
}
