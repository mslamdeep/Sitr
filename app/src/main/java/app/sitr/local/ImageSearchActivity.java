package app.sitr.local;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.res.AssetManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A local document only. The page receives neither remote HTML nor the user's query. */
public final class ImageSearchActivity extends LocalizedActivity {
    static final String QUERY="app.sitr.local.IMAGE_QUERY";
    static final String ORIGIN="https://sitr.invalid/";
    static final String INDEX=ORIGIN+"gallery.html";
    private WebView web;
    private GalleryClient client;
    private LinearLayout layout;
    private SitrViews ui;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        String query=getIntent().getStringExtra(QUERY);
        getIntent().removeExtra(QUERY);
        if(saved!=null || SitrSearch.destination(getAssets(),query)==null){finish();return;}
        ui=new SitrViews(this);
        layout=ui.layout(false);
        layout.setBackgroundColor(ui.fill(SitrViews.SURFACE));
        layout.setOnApplyWindowInsetsListener((v,edges)->{
            v.setPadding(edges.getSystemWindowInsetLeft(),edges.getSystemWindowInsetTop(),
                    edges.getSystemWindowInsetRight(),edges.getSystemWindowInsetBottom());
            return edges;
        });
        var top=ui.layout(true);
        top.setPadding(ui.dp(14),0,ui.dp(14),ui.dp(8));
        layout.addView(top,new LinearLayout.LayoutParams(-1,-2));
        var title=ui.text(top,I18n.t("صور سِتر"),21,SitrViews.INK,true,6);
        title.setAccessibilityHeading(true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        var back=ui.button(top,I18n.t("رجوع"),SitrViews.FAINT,SitrViews.GREEN,this::finish);
        back.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
        setContentView(layout);
        try {
            client=new GalleryClient(getAssets(),query.trim());
            startViewer();
        } catch(RuntimeException unavailable) {
            viewerFailed();
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void startViewer() {
        web=new WebView(this);
        web.setBackgroundColor(ui.night?0xff142e29:Color.WHITE);
        web.setSaveEnabled(false);
        web.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        WebSettings settings=web.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setDomStorageEnabled(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        // JavaScript runs only the signed, local model and gallery. No native bridge.
        settings.setJavaScriptEnabled(true);
        web.setWebViewClient(client);
        web.setDownloadListener((url,agent,disposition,mime,size)->{});
        web.setOnLongClickListener(v->true);
        layout.addView(web,new LinearLayout.LayoutParams(-1,0,1));
        web.loadUrl(INDEX);
    }

    private void viewerFailed() {
        release();
        ui.text(layout,I18n.t("تعذّر تشغيل فحص الصور. أبقينا الصور مخفية."),16,SitrViews.MUTED,true,16);
    }

    private void release() {
        if(client!=null){client.close();client=null;}
        if(web!=null) {
            if(web.getParent() instanceof ViewGroup parent)parent.removeView(web);
            web.destroy();
            web=null;
        }
    }

    @Override protected void onDestroy() { release();super.onDestroy(); }

    static String route(String method,Uri url,boolean main) {
        if(!"GET".equals(method) || url==null)return "";
        String address=url.toString();
        if(main)return INDEX.equals(address)?"gallery.html":"";
        if(!address.startsWith(ORIGIN))return "";
        String path=address.substring(ORIGIN.length());
        return switch(path) {
            case "vision.js","gallery.js","gallery.css","count" -> path;
            default -> path.matches("tile/(?:[0-9]|1[0-9]|2[0-3])")?path:"";
        };
    }

    private final class GalleryClient extends WebViewClient {
        private final AssetManager assets;
        private volatile String query;
        private volatile List<String> images=Collections.emptyList();
        private volatile boolean closed;
        GalleryClient(AssetManager assets,String query){this.assets=assets;this.query=query;}

        void close(){closed=true;query=null;images=Collections.emptyList();}

        @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}
        @Override public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail details) {
            if(v==web && !isDestroyed())viewerFailed();
            return true;
        }

        private WebResourceResponse response(String mime,InputStream stream) {
            boolean jpeg=mime.equals("image/jpeg");
            Map<String,String> headers=new HashMap<>();
            headers.put("Cache-Control","no-store");
            headers.put("X-Content-Type-Options","nosniff");
            return new WebResourceResponse(mime,jpeg?null:"UTF-8",200,"OK",headers,stream);
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest request) {
            String path=route(request.getMethod(),request.getUrl(),request.isForMainFrame());
            try {
                if(!closed)switch(path) {
                    case "gallery.html","gallery.js","vision.js","gallery.css" -> {
                        String mime=path.endsWith(".html")?"text/html":path.endsWith(".css")?"text/css":"application/javascript";
                        InputStream content=assets.open("vision/"+path);
                        if(path.equals("gallery.html") || path.equals("gallery.js"))
                            content=I18n.gallery(content,path.equals("gallery.html"));
                        return response(mime,content);
                    }
                    case "count" -> {
                        String search=query;
                        query=null;
                        if(search==null)break;
                        List<String> result=ImageResults.search(search, ImageHosts.load(assets));
                        if(closed)break;
                        images=result;
                        String size=Integer.toString(Math.min(24,result.size()));
                        return response("application/json",new ByteArrayInputStream(size.getBytes(StandardCharsets.UTF_8)));
                    }
                    default -> {
                        if(!path.startsWith("tile/"))break;
                        int index=Integer.parseInt(path.substring(5));
                        List<String> urls=images;
                        if(index>=urls.size())break;
                        byte[] data=ImageResults.thumbnail(urls.get(index));
                        if(!closed && data!=null && data.length>0)
                            return response("image/jpeg",new ByteArrayInputStream(data));
                    }
                }
            } catch(IOException | RuntimeException unavailable) {
                // No error text, remote payload or unclassified image is ever displayed.
            }
            return new WebResourceResponse("text/plain","UTF-8",404,"Unavailable",
                    Collections.singletonMap("Cache-Control","no-store"),new ByteArrayInputStream(new byte[0]));
        }
    }
}
