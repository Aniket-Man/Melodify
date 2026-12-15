package com.aniket.melodify.app.data.audiobook.engine;

import ai.onnxruntime.OrtException;
import org.json.JSONObject;
import org.json.JSONException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Versioned local tokenization + native translation kernel. Production frontend required. */
public final class IndicTrans2TextEngine implements AutoCloseable {
    public interface Frontend {
        String preprocessEnglish(String raw) throws IOException;
        String postprocess(String normalizedIndic, String languageTag) throws IOException;
    }
    private final Frontend frontend;
    private final JSONObject sourceDict;
    private final Map<Integer,String> targetDict;
    private final NativeSentencePiece src,tgt;
    private final IndicTrans2Runtime runtime;

    public IndicTrans2TextEngine(Path pack, Frontend frontend, int threads) throws IOException, OrtException {
        this.frontend=Objects.requireNonNull(frontend);
        sourceDict=dictionary(pack.resolve("dict.SRC.json"));
        JSONObject dst=dictionary(pack.resolve("dict.TGT.json"));
        Map<Integer,String> inverse=new HashMap<>();
        for(Iterator<String> pieces=dst.keys();pieces.hasNext();){
            String piece=pieces.next();
            int id=tokenId(dst,piece);
            if(id<0||inverse.put(id,piece)!=null)throw new IOException("Invalid Indic vocabulary");
        }
        targetDict=Collections.unmodifiableMap(inverse);
        NativeSentencePiece s=new NativeSentencePiece(pack.resolve("model.SRC"));
        NativeSentencePiece d=null;
        try{
            d=new NativeSentencePiece(pack.resolve("model.TGT"));
            runtime=IndicTrans2Runtime.open(pack,threads);
        }catch(RuntimeException|IOException|OrtException|LinkageError err){
            if(d!=null)d.close();s.close();throw err;
        }
        src=s;tgt=d;
    }
    private static JSONObject dictionary(Path p)throws IOException {
        try {
            return new JSONObject(new String(Files.readAllBytes(p),StandardCharsets.UTF_8));
        } catch (JSONException error) {
            throw new IOException("Invalid Indic vocabulary JSON",error);
        }
    }
    private static int tokenId(JSONObject dictionary,String piece)throws IOException {
        try {
            return dictionary.getInt(piece);
        } catch (JSONException error) {
            throw new IOException("Invalid Indic token ID",error);
        }
    }
    public synchronized String translateEnglishSentence(String text, String language)throws IOException,OrtException {
        String tag;
        switch(language){
            case "bn":tag="ben_Beng";break;
            case "hi":tag="hin_Deva";break;
            default:throw new IllegalArgumentException("This prototype only verifies Bengali and Hindi");
        }
        if(text.isBlank()||text.length()>3840)throw new IllegalArgumentException("Expected a short nonempty sentence");
        String pre=frontend.preprocessEnglish(text);
        if(pre==null||pre.isBlank())throw new IOException("English preprocessing produced no text");
        List<String> p=src.encode(pre);
        if(p.size()>253)throw new IOException("Sentence requires chunking");
        int[] ids=new int[p.size()+3];
        ids[0]=tokenId(sourceDict,"eng_Latn");ids[1]=tokenId(sourceDict,tag);
        ids[ids.length-1]=2;
        for(int j=0;j<p.size();j++)ids[j+2]=sourceDict.optInt(p.get(j),3);
        int[] translated=runtime.infer(ids,255);
        List<String> pieces=new ArrayList<>();
        for(int id:translated){
            if(id<=3)continue;
            String piece=targetDict.get(id);
            if(piece==null)throw new IOException("Unknown Indic output ID");
            pieces.add(piece);
        }
        if(pieces.isEmpty())throw new IOException("Translation produced no text");
        String output=frontend.postprocess(tgt.decode(pieces),language);
        if(output==null||output.isBlank())throw new IOException("Translation produced no readable text");
        return output;
    }
    @Override public synchronized void close()throws OrtException {
        try{runtime.close();}finally{try{src.close();}finally{tgt.close();}}
    }
}
