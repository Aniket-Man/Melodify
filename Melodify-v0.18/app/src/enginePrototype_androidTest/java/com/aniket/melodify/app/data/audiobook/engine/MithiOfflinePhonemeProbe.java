package com.aniket.melodify.app.data.audiobook.engine;

import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Android-only QA for the author's separate eSpeak WASM phonemizer with networking disabled. */
final class MithiOfflinePhonemeProbe implements AutoCloseable {
    private static final String ORIGIN="https://mithi-phonemizer.invalid";
    private final android.app.Instrumentation instrument=InstrumentationRegistry.getInstrumentation();
    private WebView view;

    MithiOfflinePhonemeProbe(Path root) {
        Map<String,String> assets=Map.of("/espeak_g2p.mjs","text/javascript",
                "/vendor/espeak/espeak-ng.js","text/javascript",
                "/vendor/espeak/espeak-ng.data","application/octet-stream");
        instrument.runOnMainSync(()->{
            view=new WebView(instrument.getTargetContext());
            view.getSettings().setJavaScriptEnabled(true);
            view.getSettings().setAllowFileAccess(false);
            view.getSettings().setAllowContentAccess(false);
            view.setWebViewClient(new WebViewClient(){
                @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest request){
                    var uri=request.getUrl();
                    var name=uri.getPath();
                    if("https".equals(uri.getScheme()) && "mithi-phonemizer.invalid".equals(uri.getHost())
                            && name!=null && assets.containsKey(name)) {
                        try{
                            return new WebResourceResponse(assets.get(name),null,
                                Files.newInputStream(root.resolve(name.substring(1))));
                        }catch(java.io.IOException ignored){}
                    }
                    return new WebResourceResponse("text/plain","utf-8",403,"Blocked",Map.of(),
                        new ByteArrayInputStream(new byte[0]));
                }
            });
            view.loadDataWithBaseURL(ORIGIN+"/index.html","""
                <!doctype html><meta charset="utf-8"><script type="module">
                try {
                  const [{default:create},{EspeakG2P}]=await Promise.all([
                    import('./vendor/espeak/espeak-ng.js'),import('./espeak_g2p.mjs')]);
                  const engine=new EspeakG2P(await create({locateFile:f=>'/vendor/espeak/'+f}));
                  window.renderPhones=(text,voice)=>engine.g2p(text,voice);
                  window.ready=true;
                } catch(e){ window.problem=String(e); }
                </script>
                ""","text/html","utf-8",null);
        });
    }

    private Object js(String expression)throws Exception {
        var result=new ArrayBlockingQueue<String>(1);
        instrument.runOnMainSync(()->view.evaluateJavascript(expression,result::offer));
        var value=result.poll(8,TimeUnit.SECONDS);
        if(value==null)throw new java.io.IOException("Local phonemizer WebView did not answer");
        return new JSONTokener(value).nextValue();
    }
    String phonemize(String text,String voice)throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(45);
        while(!Boolean.TRUE.equals(js("Boolean(window.ready)"))){
            Object error=js("window.problem||null");
            if(error instanceof String message)throw new java.io.IOException(message);
            if(System.nanoTime()>=deadline)throw new java.io.IOException("Local phonemizer did not start");
            Thread.sleep(150);
        }
        Object rendered=js("window.renderPhones("+JSONObject.quote(text)+","+JSONObject.quote(voice)+")");
        if(!(rendered instanceof String phones)||phones.isBlank())throw new java.io.IOException("No pronunciation received");
        return phones;
    }
    @Override public void close(){instrument.runOnMainSync(()->view.destroy());}
}
