package com.smartgyan.selfstudy;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.StrictMode;
import android.os.Environment;
import android.speech.RecognizerIntent;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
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
    private static final int REQ_SPEECH_RECOGNIZER = 2003;
    private static final int REQ_NATIVE_GALLERY = 2004;
    private static final int REQ_NATIVE_CAMERA = 2005;
    private static final int REQ_GOOGLE_ACCOUNT_PICK = 2006;
    private static final int REQ_GOOGLE_CONSENT = 2007;
    private String selectedGoogleAccountName = null;
    private static final String GOOGLE_TTS_ENGINE = "com.google.android.tts";

    private WebView webView;
    private TextToSpeech ttsEngine;
    private boolean ttsReady = false;
    private boolean ttsPaused = false;
    private String pendingTtsText = null;
    private String pendingTtsLang = "hi-IN";
    private float pendingTtsRate = 1.0f;

    private MediaRecorder mediaRecorder;
    private File currentAudioFile;
    private boolean isRecordingNative = false;
    private PermissionRequest pendingWebPermissionRequest;
    private ValueCallback<Uri[]> filePathCallback;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder().build());
        webView = new WebView(this);
        setContentView(webView);
        initTextToSpeech(true);
        requestRuntimeMediaPermissionsIfNeeded();
        configureWebView(webView);
        webView.loadUrl("file:///android_asset/index.html");
    }

    private boolean isPackageInstalled(String pkgName) {
        try {
            getPackageManager().getPackageInfo(pkgName, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void applyTtsLocaleAndRate(String lang, float rate) {
        if (ttsEngine == null) return;
        Locale targetLocale = (lang != null && lang.toLowerCase(Locale.ROOT).startsWith("hi"))
                ? new Locale("hi", "IN") : new Locale("en", "IN");
        int avail = ttsEngine.isLanguageAvailable(targetLocale);
        if (avail == TextToSpeech.LANG_MISSING_DATA || avail == TextToSpeech.LANG_NOT_SUPPORTED) {
            targetLocale = (lang != null && lang.toLowerCase(Locale.ROOT).startsWith("hi"))
                    ? Locale.forLanguageTag("hi") : Locale.ENGLISH;
        }
        ttsEngine.setLanguage(targetLocale);
        ttsEngine.setSpeechRate(rate > 0.2f ? rate : 1.0f);
    }

    private List<String> splitForAndroidTts(String text, int maxChunkLen) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return out;
        if (trimmed.length() <= maxChunkLen) {
            out.add(trimmed);
            return out;
        }
        int start = 0;
        int len = trimmed.length();
        while (start < len) {
            int end = Math.min(len, start + maxChunkLen);
            if (end < len) {
                int splitPos = -1;
                for (int i = end; i > start + (maxChunkLen / 2); i--) {
                    char ch = trimmed.charAt(i - 1);
                    if (ch == '।' || ch == '.' || ch == '?' || ch == '!' || ch == '\n' || ch == ' ') {
                        splitPos = i;
                        break;
                    }
                }
                if (splitPos > start) {
                    end = splitPos;
                }
            }
            String piece = trimmed.substring(start, end).trim();
            if (!piece.isEmpty()) {
                out.add(piece);
            }
            start = end;
        }
        return out;
    }

    private void speakImmediatelyOnEngine(String text, String lang, float rate) {
        if (ttsEngine == null || text == null || text.trim().isEmpty()) return;
        ttsPaused = false;
        applyTtsLocaleAndRate(lang, rate);

        List<String> chunks = splitForAndroidTts(text, 260);
        if (chunks.isEmpty()) return;

        for (int i = 0; i < chunks.size(); i++) {
            String uttId = "sg_google_tts_" + i;
            Bundle params = new Bundle();
            params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, uttId);
            int queueMode = (i == 0) ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
            ttsEngine.speak(chunks.get(i), queueMode, params, uttId);
        }
    }

    private void initTextToSpeech(boolean preferGoogleEngine) {
        ttsReady = false;
        TextToSpeech.OnInitListener initListener = status -> {
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true;
                applyTtsLocaleAndRate(pendingTtsLang, pendingTtsRate);
                if (ttsEngine != null) {
                    ttsEngine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override
                        public void onStart(String utteranceId) {
                            notifyWebTtsEvent("start", utteranceId);
                        }

                        @Override
                        public void onDone(String utteranceId) {
                            notifyWebTtsEvent("done", utteranceId);
                        }

                        @Override
                        public void onError(String utteranceId) {
                            notifyWebTtsEvent("error", utteranceId);
                        }
                    });
                }
                if (pendingTtsText != null && !pendingTtsText.trim().isEmpty()) {
                    String toSpeak = pendingTtsText;
                    String pLang = pendingTtsLang;
                    float pRate = pendingTtsRate;
                    pendingTtsText = null;
                    speakImmediatelyOnEngine(toSpeak, pLang, pRate);
                }
            } else if (preferGoogleEngine) {
                if (ttsEngine != null) {
                    try { ttsEngine.shutdown(); } catch (Exception ignored) {}
                    ttsEngine = null;
                }
                initTextToSpeech(false);
            } else {
                notifyWebTtsEvent("error", "init_failed");
            }
        };

        if (preferGoogleEngine && isPackageInstalled(GOOGLE_TTS_ENGINE)) {
            ttsEngine = new TextToSpeech(this, initListener, GOOGLE_TTS_ENGINE);
        } else {
            ttsEngine = new TextToSpeech(this, initListener);
        }
    }

    private void notifyWebTtsEvent(final String eventName, final String uttId) {
        if (webView == null) return;
        runOnUiThread(() -> {
            String js = "if (window.onNativeTtsCallback) window.onNativeTtsCallback('" + eventName + "', '" + (uttId == null ? "" : uttId) + "');";
            webView.evaluateJavascript(js, null);
        });
    }

    private void sendUriImageToWebView(Uri uri, String sourceLabel) {
        if (uri == null || webView == null) return;
        try (java.io.InputStream is = getContentResolver().openInputStream(uri)) {
            if (is == null) return;
            android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeStream(is);
            if (bmp == null) return;
            int maxSide = 1280;
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            if (w > maxSide || h > maxSide) {
                if (w > h) {
                    h = Math.round((h * (float) maxSide) / w);
                    w = maxSide;
                } else {
                    w = Math.round((w * (float) maxSide) / h);
                    h = maxSide;
                }
                bmp = android.graphics.Bitmap.createScaledBitmap(bmp, Math.max(1, w), Math.max(1, h), true);
            }
            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, baos);
            final String dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
            final String safeLabel = (sourceLabel == null ? "Image" : sourceLabel).replace("'", " ");
            runOnUiThread(() -> {
                if (webView != null) {
                    webView.evaluateJavascript("if (window.onNativeImageCaptured) window.onNativeImageCaptured('" + dataUrl + "', '" + safeLabel + "');", null);
                }
            });
        } catch (Exception ignored) {}
    }

    private void fetchAndroidGoogleDriveTokenInBackground(final String accountEmail) {
        new Thread(() -> {
            try {
                android.accounts.Account account = new android.accounts.Account(accountEmail, "com.google");
                String scope = "oauth2:https://www.googleapis.com/auth/drive.appdata https://www.googleapis.com/auth/userinfo.email https://www.googleapis.com/auth/userinfo.profile";
                Class<?> authUtilClass = Class.forName("com.google.android.gms.auth.GoogleAuthUtil");
                java.lang.reflect.Method getTokenMethod = authUtilClass.getMethod(
                        "getToken", android.content.Context.class, android.accounts.Account.class, String.class);
                final String token = (String) getTokenMethod.invoke(null, MainActivity.this, account, scope);
                if (token != null && !token.isEmpty()) {
                    final String safeEmail = accountEmail.replace("'", " ");
                    final String safeToken = token.replace("'", "");
                    runOnUiThread(() -> {
                        if (webView != null) {
                            webView.evaluateJavascript(
                                    "if (window.onNativeGoogleAuthSuccess) window.onNativeGoogleAuthSuccess('" + safeToken + "', '" + safeEmail + "', '" + safeEmail + "');",
                                    null);
                        }
                    });
                }
            } catch (java.lang.reflect.InvocationTargetException ite) {
                Throwable cause = ite.getCause();
                if (cause != null && cause.getClass().getName().contains("UserRecoverableAuthException")) {
                    try {
                        java.lang.reflect.Method getIntent = cause.getClass().getMethod("getIntent");
                        Intent consentIntent = (Intent) getIntent.invoke(cause);
                        if (consentIntent != null) {
                            runOnUiThread(() -> startActivityForResult(consentIntent, REQ_GOOGLE_CONSENT));
                            return;
                        }
                    } catch (Exception ignored) {}
                }
                final String msg = (cause != null && cause.getMessage() != null) ? cause.getMessage().replace("'", " ") : "Google Auth failed";
                runOnUiThread(() -> {
                    if (webView != null) {
                        webView.evaluateJavascript("if (window.onNativeGoogleAuthError) window.onNativeGoogleAuthError('" + msg + "');", null);
                    }
                });
            } catch (Exception e) {
                final String msg = (e.getMessage() != null) ? e.getMessage().replace("'", " ") : "Google Sign-In unavailable";
                runOnUiThread(() -> {
                    if (webView != null) {
                        webView.evaluateJavascript("if (window.onNativeGoogleAuthError) window.onNativeGoogleAuthError('" + msg + "');", null);
                    }
                });
            }
        }).start();
    }

    private void notifyWebSpeechRecognized(final String transcript) {
        if (webView == null || transcript == null) return;
        String noBackslash = transcript.replace("\\", "");
        String noSingleQuote = noBackslash.replace("'", " ");
        String noLf = noSingleQuote.replace("\n", " ");
        final String escaped = noLf.replace("\r", " ");
        runOnUiThread(() -> {
            String js = "if (window.onNativeSpeechResult) window.onNativeSpeechResult('" + escaped + "');";
            webView.evaluateJavascript(js, null);
        });
    }

    private void requestCameraPermissionNow() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.CAMERA}, REQ_MEDIA_PERMS);
        }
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
        wv.addJavascriptInterface(new AndroidSpeechBridge(), "AndroidSpeech");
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
                if (filePathCallback != null) {
                    try { filePathCallback.onReceiveValue(null); } catch (Exception ignored) {}
                    filePathCallback = null;
                }
                filePathCallback = cb;

                boolean isCameraCapture = (fileChooserParams != null && fileChooserParams.isCaptureEnabled());
                if (isCameraCapture) {
                    requestCameraPermissionNow();
                    try {
                        Intent camIntent = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
                        camIntent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivityForResult(camIntent, REQ_FILE_CHOOSER);
                        return true;
                    } catch (Exception ignored) {}
                }

                Intent pickerIntent = null;
                try {
                    if (fileChooserParams != null) {
                        pickerIntent = fileChooserParams.createIntent();
                    }
                } catch (Exception ignored) {}

                if (pickerIntent == null) {
                    pickerIntent = new Intent(Intent.ACTION_GET_CONTENT);
                    pickerIntent.addCategory(Intent.CATEGORY_OPENABLE);
                    String[] accepts = (fileChooserParams != null) ? fileChooserParams.getAcceptTypes() : null;
                    String mime = (accepts != null && accepts.length > 0 && accepts[0] != null && !accepts[0].trim().isEmpty())
                            ? accepts[0].trim() : "*/*";
                    pickerIntent.setType(mime);
                    if (fileChooserParams != null && fileChooserParams.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                        pickerIntent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    }
                }
                pickerIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

                try {
                    startActivityForResult(pickerIntent, REQ_FILE_CHOOSER);
                    return true;
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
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
        if (requestCode == REQ_NATIVE_GALLERY) {
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int count = data.getClipData().getItemCount();
                    for (int i = 0; i < count; i++) {
                        Uri u = data.getClipData().getItemAt(i).getUri();
                        sendUriImageToWebView(u, "Image");
                    }
                } else if (data.getData() != null) {
                    sendUriImageToWebView(data.getData(), "Image");
                }
            }
            return;
        }
        if (requestCode == REQ_NATIVE_CAMERA) {
            if (resultCode == RESULT_OK && data != null) {
                if (data.getData() != null) {
                    sendUriImageToWebView(data.getData(), "Camera Photo");
                } else if (data.getExtras() != null && data.getExtras().get("data") instanceof android.graphics.Bitmap) {
                    try {
                        android.graphics.Bitmap bmp = (android.graphics.Bitmap) data.getExtras().get("data");
                        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, baos);
                        final String dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
                        runOnUiThread(() -> {
                            if (webView != null) {
                                webView.evaluateJavascript("if (window.onNativeImageCaptured) window.onNativeImageCaptured('" + dataUrl + "', 'Camera Photo');", null);
                            }
                        });
                    } catch (Exception ignored) {}
                }
            }
            return;
        }
        if (requestCode == REQ_FILE_CHOOSER && filePathCallback != null) {
            Uri[] results = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
            if ((results == null || results.length == 0) && resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int count = data.getClipData().getItemCount();
                    results = new Uri[count];
                    for (int i = 0; i < count; i++) {
                        results[i] = data.getClipData().getItemAt(i).getUri();
                    }
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                } else if (data.getExtras() != null && data.getExtras().get("data") instanceof android.graphics.Bitmap) {
                    try {
                        android.graphics.Bitmap bmp = (android.graphics.Bitmap) data.getExtras().get("data");
                        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, baos);
                        final String dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
                        filePathCallback.onReceiveValue(null);
                        filePathCallback = null;
                        runOnUiThread(() -> {
                            if (webView != null) {
                                webView.evaluateJavascript("if (window.onNativeImageCaptured) window.onNativeImageCaptured('" + dataUrl + "', 'Camera Photo');", null);
                            }
                        });
                        return;
                    } catch (Exception ignored) {}
                }
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
        } else if (requestCode == REQ_SPEECH_RECOGNIZER && resultCode == RESULT_OK && data != null) {
            ArrayList<String> matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (matches != null && !matches.isEmpty()) {
                notifyWebSpeechRecognized(matches.get(0));
            }
        } else if (requestCode == REQ_GOOGLE_ACCOUNT_PICK && resultCode == RESULT_OK && data != null) {
            String acctName = data.getStringExtra(android.accounts.AccountManager.KEY_ACCOUNT_NAME);
            if (acctName != null && !acctName.isEmpty()) {
                selectedGoogleAccountName = acctName;
                fetchAndroidGoogleDriveTokenInBackground(acctName);
            }
        } else if (requestCode == REQ_GOOGLE_CONSENT && resultCode == RESULT_OK && selectedGoogleAccountName != null) {
            fetchAndroidGoogleDriveTokenInBackground(selectedGoogleAccountName);
        }
    }

    private class AndroidTtsBridge {
        @JavascriptInterface
        public boolean speak(final String text, final String lang, final float rate) {
            if (text == null || text.trim().isEmpty()) return false;
            runOnUiThread(() -> {
                pendingTtsLang = (lang != null && !lang.trim().isEmpty()) ? lang : "hi-IN";
                pendingTtsRate = rate > 0.2f ? rate : 1.0f;
                if (ttsEngine == null) {
                    pendingTtsText = text;
                    initTextToSpeech(true);
                    return;
                }
                if (!ttsReady) {
                    pendingTtsText = text;
                    return;
                }
                speakImmediatelyOnEngine(text, pendingTtsLang, pendingTtsRate);
            });
            return true;
        }

        @JavascriptInterface
        public void pause() {
            runOnUiThread(() -> {
                ttsPaused = true;
                pendingTtsText = null;
                if (ttsEngine != null) {
                    ttsEngine.stop();
                }
            });
        }

        @JavascriptInterface
        public void stop() {
            runOnUiThread(() -> {
                ttsPaused = false;
                pendingTtsText = null;
                if (ttsEngine != null) {
                    ttsEngine.stop();
                }
            });
        }

        @JavascriptInterface
        public boolean isSpeaking() {
            return !ttsPaused && ttsEngine != null && ttsEngine.isSpeaking();
        }
    }

    private class AndroidSpeechBridge {
        @JavascriptInterface
        public boolean startSpeechRecognition(final String langCode) {
            try {
                Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                String targetLang = (langCode != null && langCode.toLowerCase(Locale.ROOT).startsWith("hi")) ? "hi-IN" : "en-IN";
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, targetLang);
                intent.putExtra(RecognizerIntent.EXTRA_PROMPT, targetLang.startsWith("hi") ? "Google Speech से बोलें..." : "Speak with Google Speech...");

                List<ResolveInfo> activities = getPackageManager().queryIntentActivities(intent, 0);
                for (ResolveInfo info : activities) {
                    if (info.activityInfo != null && info.activityInfo.packageName != null
                            && info.activityInfo.packageName.toLowerCase(Locale.ROOT).contains("google")) {
                        intent.setPackage(info.activityInfo.packageName);
                        break;
                    }
                }

                startActivityForResult(intent, REQ_SPEECH_RECOGNIZER);
                return true;
            } catch (Exception e) {
                return false;
            }
        }
    }

    private class AndroidMicBridge {
        @JavascriptInterface
        public void requestMicPermission() {
            runOnUiThread(() -> requestRuntimeMediaPermissionsIfNeeded());
        }

        @JavascriptInterface
        public void requestCameraPermission() {
            runOnUiThread(() -> requestCameraPermissionNow());
        }

        @JavascriptInterface
        public boolean openCamera() {
            runOnUiThread(() -> {
                requestCameraPermissionNow();
                try {
                    Intent camIntent = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
                    camIntent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivityForResult(camIntent, REQ_NATIVE_CAMERA);
                } catch (Exception ignored) {}
            });
            return true;
        }

        @JavascriptInterface
        public boolean openGallery() {
            runOnUiThread(() -> {
                try {
                    Intent galIntent = new Intent(Intent.ACTION_GET_CONTENT);
                    galIntent.addCategory(Intent.CATEGORY_OPENABLE);
                    galIntent.setType("image/*");
                    galIntent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    startActivityForResult(Intent.createChooser(galIntent, "Select Image"), REQ_NATIVE_GALLERY);
                } catch (Exception ignored) {}
            });
            return true;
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
        public boolean startGoogleSignIn(String clientId) {
            runOnUiThread(() -> {
                try {
                    Intent pickIntent;
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        pickIntent = android.accounts.AccountManager.newChooseAccountIntent(
                                null, null, new String[]{"com.google"}, null, null, null, null);
                    } else {
                        pickIntent = android.accounts.AccountManager.newChooseAccountIntent(
                                null, null, new String[]{"com.google"}, false, null, null, null, null);
                    }
                    startActivityForResult(pickIntent, REQ_GOOGLE_ACCOUNT_PICK);
                } catch (Exception e) {
                    if (webView != null) {
                        webView.evaluateJavascript("if (window.onNativeGoogleAuthError) window.onNativeGoogleAuthError('No Google account picker found');", null);
                    }
                }
            });
            return true;
        }

        @JavascriptInterface
        public void refreshGoogleTokenSilent() {
            if (selectedGoogleAccountName != null) {
                fetchAndroidGoogleDriveTokenInBackground(selectedGoogleAccountName);
            }
        }

        @JavascriptInterface
        public void signOutGoogle() {
            selectedGoogleAccountName = null;
        }

        @JavascriptInterface
        public void requestCameraPermission() {
            runOnUiThread(() -> requestCameraPermissionNow());
        }

        @JavascriptInterface
        public boolean openCamera() {
            runOnUiThread(() -> {
                requestCameraPermissionNow();
                try {
                    Intent camIntent = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
                    camIntent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivityForResult(camIntent, REQ_NATIVE_CAMERA);
                } catch (Exception ignored) {}
            });
            return true;
        }

        @JavascriptInterface
        public boolean openGallery() {
            runOnUiThread(() -> {
                try {
                    Intent galIntent = new Intent(Intent.ACTION_GET_CONTENT);
                    galIntent.addCategory(Intent.CATEGORY_OPENABLE);
                    galIntent.setType("image/*");
                    galIntent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    startActivityForResult(Intent.createChooser(galIntent, "Select Image"), REQ_NATIVE_GALLERY);
                } catch (Exception ignored) {}
            });
            return true;
        }

        @JavascriptInterface
        public boolean openPdfExternally(String fileName, String base64Pdf) {
            try {
                byte[] pdfBytes = Base64.decode(base64Pdf, Base64.DEFAULT);
                File dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if (!dlDir.exists()) dlDir.mkdirs();
                String safeName = (fileName != null && !fileName.trim().isEmpty()) ? fileName.trim() : ("SmartGyan_" + System.currentTimeMillis() + ".pdf");
                File outFile = new File(dlDir, safeName);
                try (FileOutputStream fos = new FileOutputStream(outFile)) {
                    fos.write(pdfBytes);
                }
                Intent viewIntent = new Intent(Intent.ACTION_VIEW);
                viewIntent.setDataAndType(Uri.fromFile(outFile), "application/pdf");
                viewIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(viewIntent, "Open PDF with"));
                return true;
            } catch (Exception e) {
                return false;
            }
        }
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
