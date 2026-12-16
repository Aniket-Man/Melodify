package com.aniket.melodify.app.data.audiobook.engine;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Builds the Mithi meaning encoder's SentencePiece IDs and their word owners. */
final class MithiEdgeWordInput implements AutoCloseable {
    record Pieces(long[] ids, int[] owners) {}
    private final NativeSentencePiece sentencePiece;
    private final long[] remap;

    MithiEdgeWordInput(Path model) throws IOException {
        remap=loadRemap(model.resolve("old2new.npy"));
        sentencePiece=new NativeSentencePiece(model.resolve("spiece.model"));
    }

    Pieces encode(List<String> words) throws IOException {
        if(words.isEmpty() || words.size()>400) throw new IOException("Invalid Mithi word count");
        var ids=new ArrayList<Long>();
        var owners=new ArrayList<Integer>();
        ids.add(mapped(2));
        owners.add(-1);
        for(int word=0;word<words.size();word++){
            if(words.get(word).length()>512) throw new IOException("Mithi word is too long");
            var normalized=Normalizer.normalize(words.get(word).strip(),Normalizer.Form.NFKD);
            var text=new StringBuilder();
            normalized.codePoints().filter(cp->Character.getType(cp)!=Character.NON_SPACING_MARK)
                .forEach(text::appendCodePoint);
            var pieces=sentencePiece.encodeIds(text.toString().toLowerCase(Locale.ROOT));
            if(pieces.length==0 || ids.size()+pieces.length>=1024) throw new IOException("Invalid Mithi subword count");
            for(int piece:pieces){ids.add(mapped(piece));owners.add(word);}
        }
        ids.add(mapped(3)); owners.add(-1);
        return new Pieces(ids.stream().mapToLong(Long::longValue).toArray(),
            owners.stream().mapToInt(Integer::intValue).toArray());
    }

    private long mapped(int id) throws IOException {
        if(id<0 || id>=remap.length || remap[id]<0) throw new IOException("Unmapped Mithi tokenizer ID");
        return remap[id];
    }

    private static long[] loadRemap(Path file)throws IOException {
        long size=Files.size(file);
        if(size<12 || size>4_000_000) throw new IOException("Invalid Mithi tokenizer map size");
        var b=ByteBuffer.wrap(Files.readAllBytes(file)).order(ByteOrder.LITTLE_ENDIAN);
        if((b.get()&255)!=147 || b.get()!='N' || b.get()!='U' || b.get()!='M' || b.get()!='P' || b.get()!='Y')
            throw new IOException("Invalid Mithi tokenizer map");
        int major=b.get()&255;b.get();
        if(major<1 || major>3) throw new IOException("Unsupported tokenizer map format");
        int header=major==1?(b.getShort()&0xffff):b.getInt();
        if(header<1 || header>b.remaining() || header>8192) throw new IOException("Invalid tokenizer map header");
        var raw=new byte[header];b.get(raw);
        String info=new String(raw,StandardCharsets.UTF_8);
        var dtype=Pattern.compile("['\"]descr['\"]\\s*:\\s*['\"]([<|=])([iu])([48])['\"]").matcher(info);
        var dimensions=Pattern.compile("['\"]shape['\"]\\s*:\\s*\\(\\s*(\\d+)\\s*,\\s*\\)").matcher(info);
        if(!dtype.find() || !dimensions.find() || !info.contains("False")) throw new IOException("Unsupported tokenizer map layout");
        int width=Integer.parseInt(dtype.group(3)), count;
        try{count=Integer.parseInt(dimensions.group(1));}catch(NumberFormatException e){throw new IOException("Invalid tokenizer map shape",e);}
        if(count<4 || (long)count*width!=b.remaining()) throw new IOException("Incomplete tokenizer map");
        var result=new long[count];
        for(int i=0;i<count;i++)result[i]=width==8?b.getLong():dtype.group(2).equals("u")?Integer.toUnsignedLong(b.getInt()):b.getInt();
        return result;
    }

    @Override public void close(){sentencePiece.close();}
}
