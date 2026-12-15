package com.aniket.melodify.app.data.audiobook.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;

/** Maps phonemizer output into Mithi's released pronunciation vocabulary. */
final class MithiEdgePhoneVocabulary {
    private final HashMap<Integer,Long> symbols = new HashMap<>();
    private final Set<Long> punctuation;
    private final long space;

    MithiEdgePhoneVocabulary(Path file) throws IOException {
        if(Files.size(file)>64_000) throw new IOException("Mithi pronunciation vocabulary is too large");
        try {
            var json=new JSONObject(new String(Files.readAllBytes(file),StandardCharsets.UTF_8));
            var ids=new HashSet<Long>();
            for(var keys=json.keys();keys.hasNext();){
                String key=keys.next();
                long id=json.getLong(key);
                if(key.codePointCount(0,key.length())!=1 || id<1 || id>4096 || !ids.add(id))
                    throw new IOException("Invalid Mithi phone entry");
                symbols.put(key.codePointAt(0),id);
            }
        } catch(JSONException invalid){throw new IOException("Invalid Mithi vocabulary",invalid);}
        if(!symbols.containsKey((int)' ')) throw new IOException("Mithi vocabulary has no space");
        space=symbols.get((int)' ');
        var pause=new HashSet<Long>();
        ",.!?;:—…\"“”()".codePoints().forEach(cp->{if(symbols.containsKey(cp))pause.add(symbols.get(cp));});
        punctuation=Set.copyOf(pause);
    }
    long space(){return space;}
    Set<Long> punctuation(){return punctuation;}

    long[] encode(String ipa)throws IOException {
        var normalized=ipa.replace('ɭ','l').replace('ʉ','u').replace("̩","").replace("+","")
            .replaceAll("[\\s\\p{Z}]+"," ").strip();
        var phones=new ArrayList<Long>();
        phones.add(0L);
        for(int i=0;i<normalized.length();) {
            int cp=normalized.codePointAt(i); i+=Character.charCount(cp);
            Long id=symbols.get(cp);
            if(id!=null) phones.add(id);
        }
        if(phones.size()<2 || phones.size()>401) throw new IOException("Invalid Mithi pronunciation size");
        phones.add(0L);
        return phones.stream().mapToLong(Long::longValue).toArray();
    }
}
