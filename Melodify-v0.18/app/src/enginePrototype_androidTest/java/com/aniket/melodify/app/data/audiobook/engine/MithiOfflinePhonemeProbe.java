package com.aniket.melodify.app.data.audiobook.engine;

import androidx.test.platform.app.InstrumentationRegistry;
import java.io.IOException;
import java.nio.file.Path;

/** Use the same local phonemizer as the opt-in Android app. */
final class MithiOfflinePhonemeProbe implements AutoCloseable {
    private final MithiOfflinePhonemizer engine;
    MithiOfflinePhonemeProbe(Path root)throws IOException {
        engine=new MithiOfflinePhonemizer(InstrumentationRegistry.getInstrumentation().getTargetContext(),root);
    }
    String phonemize(String text,String language)throws Exception{return engine.phonemize(text,language);}
    @Override public void close()throws IOException{engine.close();}
}
