package de.wireich.druckhelfer;

import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.print.PageRange;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintDocumentInfo;
import android.print.PrintManager;
import android.util.Base64;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {

    private static final int PICK = 1;
    private WebView web;
    private ValueCallback<Uri[]> fileCb;
    private boolean ready = false;
    private Intent pending;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.parseColor("#111111"));
        getWindow().setNavigationBarColor(Color.parseColor("#111111"));

        web = new WebView(this);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setMediaPlaybackRequiresUserGesture(true);

        web.addJavascriptInterface(new Bridge(), "AndroidBridge");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView v, String url) {
                ready = true;
                if (pending != null) {
                    Intent i = pending;
                    pending = null;
                    handleShare(i);
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if ("file".equals(u.getScheme())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("image/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try {
                    startActivityForResult(Intent.createChooser(i, "Bilder wählen"), PICK);
                } catch (Exception e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }
        });

        pending = isShare(getIntent()) ? getIntent() : null;
        web.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (!isShare(intent)) return;
        if (ready) handleShare(intent); else pending = intent;
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != PICK || fileCb == null) return;
        Uri[] out = null;
        if (res == RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                out = new Uri[clip.getItemCount()];
                for (int i = 0; i < clip.getItemCount(); i++) out[i] = clip.getItemAt(i).getUri();
            } else if (data.getData() != null) {
                out = new Uri[]{data.getData()};
            }
        }
        fileCb.onReceiveValue(out);
        fileCb = null;
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        web.evaluateJavascript("(window.appBack&&window.appBack())?'1':'0'", v -> {
            if (v != null && v.contains("1")) return;
            MainActivity.super.onBackPressed();
        });
    }

    /* ---------- Teilen aus anderen Apps ---------- */

    private static boolean isShare(Intent i) {
        if (i == null) return false;
        String a = i.getAction();
        return Intent.ACTION_SEND.equals(a) || Intent.ACTION_SEND_MULTIPLE.equals(a);
    }

    @SuppressWarnings("deprecation")
    private void handleShare(Intent intent) {
        String type = intent.getType() == null ? "" : intent.getType();
        try {
            if (type.startsWith("text/")) {
                JSONObject o = new JSONObject();
                o.put("type", "text");
                String t = intent.getStringExtra(Intent.EXTRA_TEXT);
                String sub = intent.getStringExtra(Intent.EXTRA_SUBJECT);
                o.put("text", t == null ? "" : t);
                o.put("title", sub == null ? "" : sub);
                callJs(o);
            } else if (type.startsWith("image/")) {
                final List<Uri> uris = new ArrayList<>();
                if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
                    ArrayList<Uri> l = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                    if (l != null) uris.addAll(l);
                } else {
                    Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                    if (u != null) uris.add(u);
                }
                new Thread(() -> {
                    try {
                        JSONArray arr = new JSONArray();
                        for (Uri u : uris) {
                            String mime = getContentResolver().getType(u);
                            if (mime == null) mime = "image/jpeg";
                            byte[] b = readAll(u);
                            arr.put("data:" + mime + ";base64," + Base64.encodeToString(b, Base64.NO_WRAP));
                        }
                        JSONObject o = new JSONObject();
                        o.put("type", "images");
                        o.put("items", arr);
                        runOnUiThread(() -> callJs(o));
                    } catch (Exception e) {
                        runOnUiThread(() -> toast("Bild konnte nicht gelesen werden"));
                    }
                }).start();
            }
        } catch (Exception e) {
            toast("Teilen hat nicht geklappt");
        }
    }

    private void callJs(JSONObject o) {
        web.evaluateJavascript("window.receiveShared&&window.receiveShared(" + o + ")", null);
    }

    private byte[] readAll(Uri u) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(u);
             ByteArrayOutputStream bo = new ByteArrayOutputStream()) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        }
    }

    private void toast(String t) {
        Toast.makeText(this, t, Toast.LENGTH_LONG).show();
    }

    /* ---------- Drucken ---------- */

    private class Bridge {
        @JavascriptInterface
        public void printPdf(String b64, String name, double wMm, double hMm, int pages) {
            final byte[] pdf = Base64.decode(b64, Base64.DEFAULT);
            runOnUiThread(() -> doPrint(pdf, name, wMm, hMm, pages));
        }

        @JavascriptInterface
        public boolean isApp() {
            return true;
        }
    }

    private static PrintAttributes.MediaSize media(double w, double h) {
        double a = Math.min(w, h), b = Math.max(w, h);
        PrintAttributes.MediaSize m = PrintAttributes.MediaSize.ISO_A4;
        if (Math.abs(a - 148) < 2 && Math.abs(b - 210) < 2) m = PrintAttributes.MediaSize.ISO_A5;
        else if (Math.abs(a - 215.9) < 2 && Math.abs(b - 279.4) < 2) m = PrintAttributes.MediaSize.NA_LETTER;
        return w > h ? m.asLandscape() : m.asPortrait();
    }

    private void doPrint(byte[] pdf, String name, double w, double h, int pages) {
        PrintManager pm = (PrintManager) getSystemService(Context.PRINT_SERVICE);
        PrintAttributes attr = new PrintAttributes.Builder()
                .setMediaSize(media(w, h))
                .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
                .build();
        pm.print(name, new PrintDocumentAdapter() {
            @Override
            public void onLayout(PrintAttributes oldA, PrintAttributes newA, CancellationSignal c,
                                 LayoutResultCallback cb, Bundle extras) {
                if (c.isCanceled()) { cb.onLayoutCancelled(); return; }
                PrintDocumentInfo info = new PrintDocumentInfo.Builder(name)
                        .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                        .setPageCount(pages > 0 ? pages : PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
                        .build();
                cb.onLayoutFinished(info, oldA == null || !newA.equals(oldA));
            }

            @Override
            public void onWrite(PageRange[] range, ParcelFileDescriptor dest, CancellationSignal c,
                                WriteResultCallback cb) {
                try (FileOutputStream out = new FileOutputStream(dest.getFileDescriptor())) {
                    out.write(pdf);
                    cb.onWriteFinished(new PageRange[]{PageRange.ALL_PAGES});
                } catch (Exception e) {
                    cb.onWriteFailed(e.getMessage());
                }
            }
        }, attr);
    }
}
