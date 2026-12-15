package com.aniket.melodify.app.data.audiobook.engine;

import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebChromeClient;
import android.webkit.ConsoleMessage;
import android.webkit.WebViewClient;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Local pronunciation component. Only the caller-provided, verified asset set may be loaded. */
public final class MithiOfflinePhonemizer implements AutoCloseable {
    private static final String ORIGIN="https://mithi-phonemizer.invalid";
    private final Handler main=new Handler(Looper.getMainLooper());
    private WebView view;
    private final ConcurrentLinkedQueue<String> trace=new ConcurrentLinkedQueue<>();
    private static final String PAGE="""

                <!doctype html><meta charset="utf-8"><script type="module">
                try {
                  const [{default:create},{EspeakG2P}]=await Promise.all([
                    import('./vendor/espeak/espeak-ng.js'),import('./espeak_g2p.mjs')]);
                  const engine=new EspeakG2P(await create({locateFile:f=>'/vendor/espeak/'+f}));
                  window.renderPhones=(text,voice)=>engine.g2p(text,voice);
                  window.ready=true;
                } catch(e){ window.problem=String(e); }
                </script>
        """;

    public MithiOfflinePhonemizer(Context context,Path root) throws java.io.IOException {
        Map<String,String> assets=Map.of("/espeak_g2p.mjs","text/javascript",
                "/vendor/espeak/espeak-ng.js","text/javascript",
                "/vendor/espeak/espeak-ng.data","application/octet-stream");
        onMain(()->{
            view=new WebView(context.getApplicationContext());
            view.getSettings().setJavaScriptEnabled(true);
            view.getSettings().setAllowFileAccess(false);
            view.getSettings().setAllowContentAccess(false);
            view.setWebChromeClient(new WebChromeClient(){
                @Override public boolean onConsoleMessage(ConsoleMessage m) {
                    trace.add(m.messageLevel()+": "+m.message().substring(0,Math.min(m.message().length(),240)));
                    return true;
                }
            });
            view.setWebViewClient(new WebViewClient(){
                @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest request){
                    var uri=request.getUrl();
                    var name=uri.getPath();
                    if("https".equals(uri.getScheme()) && "mithi-phonemizer.invalid".equals(uri.getHost())
                            && name!=null) {
                        trace.add("resource "+name);
                        if(name.equals("/index.html")) return new WebResourceResponse("text/html","utf-8",200,
                            "OK",Map.of("Cache-Control","no-store"),
                            new ByteArrayInputStream(PAGE.getBytes(StandardCharsets.UTF_8)));
                        if(!assets.containsKey(name)) return blocked();
                        try{
                            var path=root.resolve(name.substring(1));
                            return new WebResourceResponse(assets.get(name),name.endsWith(".data")?null:"utf-8",
                                200,"OK",Map.of("Content-Length",Long.toString(Files.size(path))),Files.newInputStream(path));
                        }catch(java.io.IOException error){trace.add("unreadable "+name+": "+error.getMessage());}
                    }
                    return blocked();
                }
            });
            view.loadUrl(ORIGIN+"/index.html");
        });
    }

    private static WebResourceResponse blocked(){
        return new WebResourceResponse("text/plain","utf-8",403,"Blocked",Map.of(),
            new ByteArrayInputStream(new byte[0]));
    }
    private Object js(String expression)throws Exception {
        var result=new ArrayBlockingQueue<String>(1);
        if(Looper.myLooper()==main.getLooper())throw new java.io.IOException("Narration must run outside the UI thread");
        onMain(()->{
            if(view==null)throw new IllegalStateException("Pronunciation engine closed");
            view.evaluateJavascript(expression,result::offer);
        });
        var value=result.poll(8,TimeUnit.SECONDS);
        if(value==null)throw new java.io.IOException("Local phonemizer WebView did not answer");
        return new JSONTokener(value).nextValue();
    }
    public synchronized String phonemize(String text,String voice)throws Exception {
        if(text.isBlank() || text.length()>4096 || !voice.matches("[a-z]{2,3}"))
            throw new java.io.IOException("Invalid pronunciation request");
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(45);
        while(!Boolean.TRUE.equals(js("Boolean(window.ready)"))){
            Object error=js("window.problem||null");
            if(error instanceof String message)throw new java.io.IOException(message+": "+trace);
            if(System.nanoTime()>=deadline)throw new java.io.IOException("Local phonemizer did not start: "+trace);
            Thread.sleep(150);
        }
        Object rendered=js("window.renderPhones("+JSONObject.quote(text)+","+JSONObject.quote(voice)+")");
        if(!(rendered instanceof String phones)||phones.isBlank())throw new java.io.IOException("No pronunciation received");
        return phones;
    }
    private void onMain(Runnable action)throws java.io.IOException {
        if(Looper.myLooper()==main.getLooper()){action.run();return;}
        var scheduled=new FutureTask<Void>(action,null);
        if(!main.post(scheduled))throw new java.io.IOException("Cannot open the local pronunciation renderer");
        try{scheduled.get(8,TimeUnit.SECONDS);}
        catch(InterruptedException e){
            scheduled.cancel(false);Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException("Pronunciation cancelled");
        }catch(ExecutionException|TimeoutException e){
            scheduled.cancel(false);throw new java.io.IOException("Local pronunciation renderer unavailable",e);
        }
    }
    @Override public synchronized void close() throws java.io.IOException {
        onMain(()->{if(view!=null){view.destroy();view=null;}});
    }
}
