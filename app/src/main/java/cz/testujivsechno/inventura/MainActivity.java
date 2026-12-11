package cz.testujivsechno.inventura;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.os.VibrationEffect;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import android.view.View;
import androidx.core.content.FileProvider;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.Set;
import java.util.LinkedHashSet;

public class MainActivity extends Activity {
    private static final String APP_HOST = "appassets.androidplatform.net";
    private static final String APP_URL = "https://" + APP_HOST + "/assets/inventura.html";

    private static boolean trustedOrigin(Uri uri) {
        return uri != null && "https".equals(uri.getScheme())
                && APP_HOST.equals(uri.getHost()) && uri.getUserInfo() == null
                && (uri.getPort() == -1 || uri.getPort() == 443);
    }

    private static boolean trustedAsset(Uri uri) {
        return trustedOrigin(uri) && uri.getPath() != null
                && uri.getPath().startsWith("/assets/");
    }

    private static boolean trustedPage(Uri uri) {
        return trustedAsset(uri) && "/assets/inventura.html".equals(uri.getPath())
                && uri.getQuery() == null;
    }

    private static android.webkit.WebResourceResponse blockedResponse() {
        return new android.webkit.WebResourceResponse("text/plain", "UTF-8", 403,
                "Forbidden", java.util.Collections.emptyMap(),
                new ByteArrayInputStream(new byte[0]));
    }

    private static final int REQUEST_CAMERA = 701;
    private static final int REQUEST_FILE_CHOOSER = 702;
    private ValueCallback<Uri[]> pendingFileChooser;
    private Uri pendingCameraUri;
    private File pendingCameraFile;
    private WebView webView;
    private PermissionRequest pendingWebPermission;
    private WebViewAssetLoader assetLoader;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(android.graphics.Color.rgb(14,20,32));
        getWindow().setNavigationBarColor(android.graphics.Color.rgb(14,20,32));
        getWindow().getDecorView().setSystemUiVisibility(
                getWindow().getDecorView().getSystemUiVisibility() & ~(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR));
        if (Build.VERSION.SDK_INT >= 29) { getWindow().setNavigationBarContrastEnforced(false); getWindow().setStatusBarContrastEnforced(false); }
        // Keep recently returned images available to the WebView; remove only old temporary captures.
        File captureDir = new File(getCacheDir(), "camera");
        File[] oldCaptures = captureDir.listFiles();
        if (oldCaptures != null) {
            for (File old : oldCaptures) {
                if (old.isFile() && old.lastModified() < System.currentTimeMillis() - 86400000L) old.delete();
            }
        }
        assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();
        webView = new WebView(this);
        setContentView(webView);
        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);
        webView.getSettings().setMediaPlaybackRequiresUserGesture(false);
        webView.getSettings().setAllowFileAccess(false);
        webView.getSettings().setAllowFileAccessFromFileURLs(false);
        webView.getSettings().setAllowUniversalAccessFromFileURLs(false);
        webView.getSettings().setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        webView.getSettings().setBlockNetworkLoads(true);
        webView.getSettings().setJavaScriptCanOpenWindowsAutomatically(false);
        webView.getSettings().setSupportMultipleWindows(false);
        WebView.setWebContentsDebuggingEnabled(false);
        // SAF returns content:// URIs with temporary read grants. Raw file access stays disabled.
        webView.getSettings().setAllowContentAccess(true);
        webView.addJavascriptInterface(new AndroidBridge(), "Android");
        webView.setWebViewClient(new WebViewClient() {
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, android.webkit.WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (trustedAsset(uri)) {
                    android.webkit.WebResourceResponse response = assetLoader.shouldInterceptRequest(uri);
                    return response != null ? response : blockedResponse();
                }
                // File chooser grants access to selected content:// documents.
                // Blob and data URLs are handled by the WebView itself.
                if ("content".equals(uri.getScheme()) || "blob".equals(uri.getScheme())
                        || "data".equals(uri.getScheme())) return null;
                return blockedResponse();
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
                return !request.isForMainFrame() || !trustedPage(request.getUrl());
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return !trustedPage(Uri.parse(url));
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                    WebChromeClient.FileChooserParams params) {
                // Only the bundled Inventura page may request local documents.
                if (!trustedPage(Uri.parse(view.getUrl() == null ? "" : view.getUrl()))
                        || pendingFileChooser != null) {
                    callback.onReceiveValue(null);
                    return true;
                }
                pendingFileChooser = callback;
                Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                picker.addCategory(Intent.CATEGORY_OPENABLE);
                picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                // Spreadsheet/ZIP providers can report generic MIME types. Do not hide them.
                String[] types = params.getAcceptTypes();
                boolean imagesOnly = types != null && types.length > 0;
                if (imagesOnly) {
                    for (String type : types) {
                        if (type == null || !type.trim().startsWith("image/")) {
                            imagesOnly = false;
                            break;
                        }
                    }
                }
                if (imagesOnly && params.isCaptureEnabled()) {
                    try {
                        File dir = new File(getCacheDir(), "camera");
                        if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("Nelze vytvořit složku pro fotografii");
                        pendingCameraFile = File.createTempFile("inventura_", ".jpg", dir);
                        pendingCameraUri = FileProvider.getUriForFile(MainActivity.this,
                                getPackageName() + ".files", pendingCameraFile);
                        Intent camera = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                        camera.putExtra(MediaStore.EXTRA_OUTPUT, pendingCameraUri);
                        camera.setClipData(ClipData.newRawUri("Fotografie", pendingCameraUri));
                        camera.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                        startActivityForResult(camera, REQUEST_FILE_CHOOSER);
                    } catch (Exception e) {
                        clearCameraCapture(true);
                        completeFileChooser(null);
                        Toast.makeText(MainActivity.this, "Fotoaparát se nepodařilo otevřít.", Toast.LENGTH_LONG).show();
                    }
                    return true;
                }
                picker.setType(imagesOnly ? "image/*" : "*/*");
                picker.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,
                        params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE);
                try {
                    startActivityForResult(picker, REQUEST_FILE_CHOOSER);
                } catch (Exception e) {
                    completeFileChooser(null);
                    Toast.makeText(MainActivity.this, "Výběr souboru se nepodařilo otevřít.", Toast.LENGTH_LONG).show();
                }
                return true;
            }

            @Override public void onPermissionRequest(PermissionRequest request) {
                runOnUiThread(() -> {
                    if (!trustedOrigin(request.getOrigin()) || !trustedPage(Uri.parse(webView.getUrl() == null ? "" : webView.getUrl()))) {
                        request.deny();
                        return;
                    }
                    boolean asksForVideo = false;
                    for (String resource : request.getResources()) if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)) asksForVideo = true;
                    if (!asksForVideo) { request.deny(); return; }
                    if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        request.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
                    } else {
                        if (pendingWebPermission != null) { request.deny(); return; }
                        pendingWebPermission = request;
                        requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
                    }
                });
            }
            @Override public void onPermissionRequestCanceled(PermissionRequest request) {
                runOnUiThread(() -> { if (pendingWebPermission == request) pendingWebPermission = null; });
            }
        });
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) loadApp();
        else requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
    }

    private void loadApp() { webView.loadUrl(APP_URL); }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQUEST_CAMERA) {
            boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
            if (pendingWebPermission != null) {
                if (granted && trustedOrigin(pendingWebPermission.getOrigin()) && trustedPage(Uri.parse(webView.getUrl() == null ? "" : webView.getUrl()))) pendingWebPermission.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
                else pendingWebPermission.deny();
                pendingWebPermission = null;
            } else loadApp();
        }
    }

    private void clearCameraCapture(boolean deleteFile) {
        if (pendingCameraUri != null) {
            revokeUriPermission(pendingCameraUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        }
        if (deleteFile && pendingCameraFile != null) pendingCameraFile.delete();
        pendingCameraUri = null;
        pendingCameraFile = null;
    }

    private void completeFileChooser(Uri[] uris) {
        ValueCallback<Uri[]> callback = pendingFileChooser;
        pendingFileChooser = null;
        if (callback != null) callback.onReceiveValue(uris);
    }

    private void addSelectedDocument(Set<Uri> selected, Uri uri) {
        if (uri != null && "content".equals(uri.getScheme())
                && checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED) {
            selected.add(uri);
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_FILE_CHOOSER || pendingFileChooser == null) return;
        // Camera apps normally return RESULT_OK with a null Intent when EXTRA_OUTPUT is used.
        if (pendingCameraFile != null) {
            boolean ok = resultCode == RESULT_OK && pendingCameraUri != null && pendingCameraFile.length() > 0;
            Uri result = ok ? pendingCameraUri : null;
            clearCameraCapture(!ok);
            completeFileChooser(ok ? new Uri[]{result} : null);
            if (!ok && resultCode == RESULT_OK) {
                Toast.makeText(this, "Fotografii se nepodařilo načíst.", Toast.LENGTH_LONG).show();
            }
            return;
        }
        if (resultCode != RESULT_OK || data == null) {
            completeFileChooser(null);
            return;
        }
        Set<Uri> selected = new LinkedHashSet<>();
        ClipData clips = data.getClipData();
        if (clips != null) {
            for (int i = 0; i < clips.getItemCount(); i++) {
                addSelectedDocument(selected, clips.getItemAt(i).getUri());
            }
        }
        addSelectedDocument(selected, data.getData());
        completeFileChooser(selected.isEmpty() ? null : selected.toArray(new Uri[0]));
        if (selected.isEmpty()) {
            Toast.makeText(this, "Vybraný soubor nelze otevřít.", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onDestroy() {
        clearCameraCapture(true);
        completeFileChooser(null);
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack(); else super.onBackPressed();
    }

    public class AndroidBridge {
        @JavascriptInterface public void saveCameraConfig(String json) { getSharedPreferences("camera_config", MODE_PRIVATE).edit().putString("config", json).commit(); }
        @JavascriptInterface public String loadCameraConfig() { return getSharedPreferences("camera_config", MODE_PRIVATE).getString("config", "null"); }
        @JavascriptInterface public String getNativeCameraInfo() { return buildCameraReport().toString(); }

        // Fixed, short foreground signals; the page cannot request arbitrary or repeating vibration.
        @JavascriptInterface public boolean vibrateSignal(String kind) {
            final long[] pattern;
            if ("ok".equals(kind)) pattern = new long[]{0, 100};
            else if ("warn".equals(kind) || "bad".equals(kind)) pattern = new long[]{0, 80, 60, 80};
            else if ("test".equals(kind)) pattern = new long[]{0, 150, 100, 150};
            else return false;
            try {
                Vibrator vibrator;
                if (Build.VERSION.SDK_INT >= 31) {
                    VibratorManager manager = getSystemService(VibratorManager.class);
                    vibrator = manager == null ? null : manager.getDefaultVibrator();
                } else {
                    vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
                }
                if (vibrator == null || !vibrator.hasVibrator()) return false;
                if (Build.VERSION.SDK_INT >= 26) {
                    vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1));
                } else {
                    vibrator.vibrate(pattern, -1);
                }
                return true; // Request accepted; system settings may still suppress it.
            } catch (RuntimeException e) {
                return false;
            }
        }
        @JavascriptInterface public void closeApp() { runOnUiThread(() -> finish()); }

        // HTML exports a Blob URL. Read it inside the same WebView origin, then pass bytes to Android.
        @JavascriptInterface public void saveFile(String fileName, String blobUrl) {
            if (blobUrl == null || !blobUrl.startsWith("blob:https://" + APP_HOST + "/")) return;
            String js = "(async()=>{try{const r=await fetch(" + JSONObject.quote(blobUrl) + ");const b=await r.blob();const a=new Uint8Array(await b.arrayBuffer());let s='';for(let i=0;i<a.length;i++)s+=String.fromCharCode(a[i]);Android.receiveFile(" + JSONObject.quote(fileName) + ",b.type||'application/octet-stream',btoa(s));}catch(e){console.error('Uložení souboru selhalo',e);}})();";
            runOnUiThread(() -> { if (trustedPage(Uri.parse(webView.getUrl() == null ? "" : webView.getUrl()))) webView.evaluateJavascript(js, null); });
        }
        @JavascriptInterface public void receiveFile(String fileName, String mimeType, String base64) {
            try {
                byte[] bytes = Base64.decode(base64, Base64.DEFAULT);
                String safeName = new File(fileName == null ? "export.bin" : fileName).getName();
                if (safeName.isEmpty() || ".".equals(safeName) || "..".equals(safeName)) throw new IllegalArgumentException("Neplatný název souboru");
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.MediaColumns.DISPLAY_NAME, safeName);
                    values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType == null ? "application/octet-stream" : mimeType);
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Inventura");
                    values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) throw new IllegalStateException("Nelze vytvořit soubor");
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) { if (out == null) throw new IllegalStateException("Nelze otevřít soubor"); out.write(bytes); }
                    values.clear(); values.put(MediaStore.MediaColumns.IS_PENDING, 0); getContentResolver().update(uri, values, null, null);
                } else {
                    File dir = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Inventura");
                    if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("Nelze vytvořit složku");
                    try (FileOutputStream out = new FileOutputStream(new File(dir, safeName))) { out.write(bytes); }
                }
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Soubor uložen: " + safeName, Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Uložení se nezdařilo: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }
    }

    private JSONObject buildCameraReport() {
        JSONObject root = new JSONObject();
        JSONArray cameras = new JSONArray();
        try {
            CameraManager manager = (CameraManager) getSystemService(CAMERA_SERVICE);
            root.put("apiLevel", Build.VERSION.SDK_INT);
            root.put("manufacturer", Build.MANUFACTURER);
            root.put("model", Build.MODEL);
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics c = manager.getCameraCharacteristics(id);
                JSONObject item = new JSONObject();
                item.put("id", id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                String facingName = "unknown";
                if (facing != null) {
                    if (facing == CameraCharacteristics.LENS_FACING_BACK) facingName = "back";
                    else if (facing == CameraCharacteristics.LENS_FACING_FRONT) facingName = "front";
                    else if (facing == CameraCharacteristics.LENS_FACING_EXTERNAL) facingName = "external";
                }
                item.put("facing", facingName);
                item.put("hardwareLevel", hardwareLevel(c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)));
                Boolean flash = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (flash != null) item.put("flashAvailable", flash);
                Float maxDigitalZoom = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
                if (maxDigitalZoom != null && maxDigitalZoom > 0) item.put("maxDigitalZoom", maxDigitalZoom);
                if (Build.VERSION.SDK_INT >= 30) {
                    android.util.Range<Float> zoomRange = c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
                    if (zoomRange != null) {
                        item.put("zoomMin", zoomRange.getLower());
                        item.put("zoomMax", zoomRange.getUpper());
                    }
                }
                float[] focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
                JSONArray focalLengths = new JSONArray();
                if (focal != null) for (float f : focal) focalLengths.put(f);
                item.put("focalLengthsMm", focalLengths);
                android.util.Size size = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
                if (size != null) { item.put("sensorWidth", size.getWidth()); item.put("sensorHeight", size.getHeight()); }
                Set<String> physical = Build.VERSION.SDK_INT >= 28 ? c.getPhysicalCameraIds() : null;
                JSONArray physicalIds = new JSONArray();
                if (physical != null) for (String physicalId : physical) physicalIds.put(physicalId);
                item.put("physicalCameraIds", physicalIds);
                int[] caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
                boolean logical = false;
                if (caps != null && Build.VERSION.SDK_INT >= 28) for (int cap : caps) if (cap == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) logical = true;
                item.put("logicalMultiCamera", logical);
                cameras.put(item);
            }
            root.put("cameras", cameras);
            root.put("ok", true);
        } catch (Exception e) {
            try { root.put("ok", false); root.put("error", e.getClass().getSimpleName() + ": " + e.getMessage()); root.put("cameras", cameras); }
            catch (Exception ignored) {}
        }
        return root;
    }

    private String hardwareLevel(Integer level) {
        if (level == null) return "unknown";
        switch (level) {
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY: return "LEGACY";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED: return "LIMITED";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL: return "FULL";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3: return "LEVEL_3";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL: return "EXTERNAL";
            default: return "unknown";
        }
    }
}
