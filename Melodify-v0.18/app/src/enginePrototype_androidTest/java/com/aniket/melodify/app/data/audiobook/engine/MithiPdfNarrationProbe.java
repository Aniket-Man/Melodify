package com.aniket.melodify.app.data.audiobook.engine;

import androidx.test.platform.app.InstrumentationRegistry;
import java.io.IOException;
import java.nio.file.Path;

/** Use the same engine renderer as the opt-in app build. */
final class MithiPdfNarrationProbe implements AutoCloseable {
    private final MithiPdfNarrator narrator;
    MithiPdfNarrationProbe(Path pack,Path assets)throws IOException{
        narrator=new MithiPdfNarrator(InstrumentationRegistry.getInstrumentation().getTargetContext(),pack,assets);
    }
    void render(String text,String language,Path output)throws Exception{
        var params=language.equals("bn")?"charvi":"anirban";
        MithiEdgeAudioDecoder.writeWav(output,narrator.render(text,language,params));
    }
    @Override public void close()throws IOException{narrator.close();}
}
