package com.smartgyan.selfstudy;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.speech.tts.TextToSpeech;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends AppCompatActivity {
    private static final int REQ_MEDIA_PERMS = 2001;
    private static final int REQ_FILE_CHOOSER = 2002;
    private WebView webView;
    private TextToSpeech ttsEngine;
    private boolean ttsReady = false;
    private MediaRecorder mediaRecorder;
    private File currentAudioFile;
    private boolean isRecordingNative = false;
    private PermissionRequest pendingWebPermissionRequest;
    private ValueCallback<Uri[]> filePathCallback;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        webView = new WebView(this);
        setContentView(webView);
        initTextToSpeech();
        requestRuntimeMediaPermissionsIfNeeded();
        configureWebView(webView);
        webView.loadUrl("file:///android_asset/index.html");
    }

    private void initTextToSpeech() {
        ttsEngine = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true;
                int resHi = ttsEngine.setLanguage(new Locale("hi", "IN"));
                if (resHi == TextToSpeech.LANG_MISSING_DATA || resHi == TextToSpeech.LANG_NOT_SUPPORTED) {
                    ttsEngine.setLanguage(Locale.ENGLISH);
                }
            }
        });
    }

    private void requestRuntimeMediaPermissionsIfNeeded() {
        List<String> needed = new ArrayList<>();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO);
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CAMERA);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_MEDIA_AUDIO);
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_MEDIA_IMAGES);
            }
        }
        if (!needed.isEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toArray(new String[0]), REQ_MEDIA_PERMS);
        }
    }

    private void configureWebView(WebView wv) {
        WebSettings settings = wv.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        wv.addJavascriptInterface(new AndroidTtsBridge(), "AndroidTTS");
        wv.addJavascriptInterface(new AndroidMicBridge(), "AndroidMic");
        wv.addJavascriptInterface(new AndroidAppBridge(), "AndroidApp");

        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                    if (url.contains("translate.google.com/translate_tts")) return false;
                    Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                    view.getContext().startActivity(intent);
                    return true;
                }
                return false;
            }
        });

        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(() -> {
                    if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.RECORD_AUDIO)
                            != PackageManager.PERMISSION_GRANTED) {
                        pendingWebPermissionRequest = request;
                        ActivityCompat.requestPermissions(MainActivity.this, new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MEDIA_PERMS);
                        return;
                    }
                    request.grant(request.getResources());
                });
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams fileChooserParams) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = cb;
                Intent intent = fileChooserParams.createIntent();
                try {
                    startActivityForResult(intent, REQ_FILE_CHOOSER);
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
                return true;
            }
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MEDIA_PERMS && pendingWebPermissionRequest != null) {
            boolean micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
            if (micGranted) pendingWebPermissionRequest.grant(pendingWebPermissionRequest.getResources());
            else pendingWebPermissionRequest.deny();
            pendingWebPermissionRequest = null;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE_CHOOSER && filePathCallback != null) {
            Uri[] results = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
        }
    }

    private class AndroidTtsBridge {
        @JavascriptInterface
        public void speak(final String text, final String lang, final float rate) {
            runOnUiThread(() -> {
                if (!ttsReady || ttsEngine == null || text == null || text.trim().isEmpty()) return;
                Locale targetLocale = (lang != null && lang.toLowerCase(Locale.ROOT).startsWith("hi"))
                        ? new Locale("hi", "IN") : new Locale("en", "IN");
                int avail = ttsEngine.isLanguageAvailable(targetLocale);
                if (avail == TextToSpeech.LANG_MISSING_DATA || avail == TextToSpeech.LANG_NOT_SUPPORTED) {
                    targetLocale = Locale.ENGLISH;
                }
                ttsEngine.setLanguage(targetLocale);
                ttsEngine.setSpeechRate(rate > 0.2f ? rate : 1.0f);
                ttsEngine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sg_tts_utt");
            });
        }

        @JavascriptInterface
        public void stop() {
            runOnUiThread(() -> {
                if (ttsEngine != null) ttsEngine.stop();
            });
        }
    }

    private class AndroidMicBridge {
        @JavascriptInterface
        public void requestMicPermission() {
            runOnUiThread(() -> requestRuntimeMediaPermissionsIfNeeded());
        }

        @JavascriptInterface
        public boolean startRecording() {
            if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED) {
                runOnUiThread(() -> ActivityCompat.requestPermissions(MainActivity.this, new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MEDIA_PERMS));
                return false;
            }
            try {
                File outDir = new File(getCacheDir(), "recordings");
                if (!outDir.exists()) outDir.mkdirs();
                currentAudioFile = new File(outDir, "voice_" + System.currentTimeMillis() + ".m4a");
                MediaRecorder mr = new MediaRecorder();
                mr.setAudioSource(MediaRecorder.AudioSource.MIC);
                mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
                mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                mr.setOutputFile(currentAudioFile.getAbsolutePath());
                mr.prepare();
                mr.start();
                mediaRecorder = mr;
                isRecordingNative = true;
                return true;
            } catch (IOException | RuntimeException e) {
                isRecordingNative = false;
                return false;
            }
        }

        @JavascriptInterface
        public String stopRecordingAndGetBase64() {
            if (!isRecordingNative || mediaRecorder == null) return "";
            try {
                mediaRecorder.stop();
                mediaRecorder.release();
            } catch (RuntimeException ignored) {
            } finally {
                mediaRecorder = null;
                isRecordingNative = false;
            }
            if (currentAudioFile == null || !currentAudioFile.exists()) return "";
            try (FileInputStream fis = new FileInputStream(currentAudioFile);
                 ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = fis.read(buf)) != -1) bos.write(buf, 0, n);
                return "data:audio/mp4;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
            } catch (IOException e) {
                return "";
            }
        }
    }

    private class AndroidAppBridge {
        @JavascriptInterface
        public void requestMicPermission() {
            runOnUiThread(() -> requestRuntimeMediaPermissionsIfNeeded());
        }

        @JavascriptInterface
        public String saveSnapshotFile(String fileName, String content) {
            try {
                File dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if (!dlDir.exists()) dlDir.mkdirs();
                File outFile = new File(dlDir, fileName);
                try (FileOutputStream fos = new FileOutputStream(outFile)) {
                    fos.write(content.getBytes(StandardCharsets.UTF_8));
                }
                return outFile.getAbsolutePath();
            } catch (Exception e) {
                return "";
            }
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (mediaRecorder != null) {
            try { mediaRecorder.stop(); mediaRecorder.release(); } catch (RuntimeException ignored) {}
            mediaRecorder = null;
        }
        if (ttsEngine != null) { ttsEngine.stop(); ttsEngine.shutdown(); ttsEngine = null; }
        super.onDestroy();
    }
}
