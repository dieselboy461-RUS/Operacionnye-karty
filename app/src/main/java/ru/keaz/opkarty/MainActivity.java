package ru.keaz.opkarty;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Одноэкранное приложение: интерфейс "Операционные карты" целиком живёт в WebView,
 * логика — в файле assets/operacionnye-karty.html (localStorage сохраняется).
 *
 * Мост AndroidBridge.shareFile(name, mime, data) — текстовые файлы (CSV/DOC/HTML):
 * документ создаётся ВО ВНУТРЕННЕМ КЭШЕ приложения (в общие папки телефона ничего
 * не пишется) и сразу открывается системное окно «Поделиться» с файлом.
 *
 * Выбор файлов (фото детали и импорт базы) — onShowFileChooser передаёт выбор в WebView.
 *
 * Камера для сканера QR: WebViewPermissionRequest (RESOURCE_VIDEO_CAPTURE) грантится
 * после системного запроса разрешения CAMERA (требуется <uses-permission android:name=
 * "android.permission.CAMERA"/> в манифесте).
 *
 * Требования сборки:
 *  - в app/build.gradle: implementation "androidx.core:core:1.12.0" (FileProvider);
 *  - в AndroidManifest.xml: <provider android:name="androidx.core.content.FileProvider"
 *      android:authorities="${applicationId}.files" android:exported="false"
 *      android:grantUriPermissions="true">
 *      <meta-data android:name="android.support.FILE_PROVIDER_PATHS"
 *      android:resource="@xml/file_paths"/></provider>;
 *  - файл res/xml/file_paths.xml (см. apps/opkarty-file-paths.xml).
 *  - статус-бар крашится в коде (v3): #24427a — цвет шапки, нижняя панель #141a2e;
 *    фон WebView до загрузки — #141a2e (без серой вспышки при запуске).
 */
public class MainActivity extends Activity {

    private WebView web;
    private Window win;
    private android.content.SharedPreferences prefs;
    private boolean fullMode = true;
    private int insTop, insBottom, insOvb;
    private ValueCallback<Uri[]> fileCallback;
    private android.webkit.PermissionRequest permRequest;
    private static final int FILE_CHOOSER = 102;
    private static final int CAMERA_PERM = 104;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        /* Edge-to-edge (v11.03): интерфейс рисуется ПОД системными панелями на весь экран,
           статус-бар и нижняя панель — полупрозрачный чёрный над контентом. Инсерты
           (высота панелей) передаются в страницу через window.__setSafe(top,bottom). */
        prefs = getSharedPreferences("ok_prefs", MODE_PRIVATE);
        fullMode = prefs.getBoolean("fullscreen", true);
        win = getWindow();
        win.getDecorView().setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public android.view.WindowInsets onApplyWindowInsets(View v, android.view.WindowInsets insets) {
                /* В обычном (не полноэкранном) режиме контент не заходит под панели —
                   инсерты в страницу не передаём (иначе двойной отступ сверху). */
                if (!fullMode) return insets;
                int ovb;
                    if (Build.VERSION.SDK_INT >= 30) {
                        insTop = insets.getInsets(android.view.WindowInsets.Type.statusBars()).top;
                        insBottom = insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom;
                        int ime = insets.getInsets(android.view.WindowInsets.Type.ime()).top;
                        ovb = Math.max(insBottom, ime);
                    } else {
                        insTop = insets.getSystemWindowInsetTop();
                        insBottom = insets.getSystemWindowInsetBottom();
                        ovb = insBottom;
                    }
                    insOvb = ovb;
                    applyInsetsToPage();
                    return insets;
                }
            });
        applyFullScreen(fullMode);
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#141a2e"));
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.addJavascriptInterface(new Bridge(), "AndroidBridge");
        web.setWebChromeClient(new WebChromeClient() {
            // Кнопки «Выбрать фото» и «Импорт базы» в WebView открываются через этот обработчик
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try {
                    Intent intent = params.createIntent();
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(intent, FILE_CHOOSER);
                } catch (Exception e) {
                    fileCallback = null;
                    Toast.makeText(MainActivity.this, "Не удалось открыть выбор файла", Toast.LENGTH_LONG).show();
                    return false;
                }
                return true;
            }

            /* Камера для сканера QR-кода: WebView спрашивает разрешение через этот обработчик.
               Если разрешения ещё нет — запрашиваем у системы и держим запрос до ответа. */
            @Override
            public void onPermissionRequest(final android.webkit.PermissionRequest request) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        boolean cam = false;
                        for (String r : request.getResources()) {
                            if (android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) cam = true;
                        }
                        if (!cam) { request.deny(); return; }
                        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.CAMERA)
                                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            permRequest = request;
                            requestPermissions(new String[]{android.Manifest.permission.CAMERA}, CAMERA_PERM);
                        } else {
                            request.grant(request.getResources());
                        }
                    }
                });
            }
        });
        web.setWebViewClient(new android.webkit.WebViewClient() {
            @Override
            public void onPageFinished(WebView v, String url) {
                // После загрузки страницы передаём актуальные инсерты (она могла не существовать при onApplyWindowInsets)
                applyInsetsToPage();
            }
        });
        web.loadUrl("file:///android_asset/operacionnye-karty.html");
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == CAMERA_PERM && permRequest != null) {
            if (grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                permRequest.grant(permRequest.getResources());
            } else {
                permRequest.deny();
            }
            permRequest = null;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_CHOOSER && fileCallback != null) {
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                results = new Uri[]{ data.getData() };
            }
            fileCallback.onReceiveValue(results);
            fileCallback = null;
        }
    }

    /* Режим экрана: true — полноэкранный (edge-to-edge, панели полупрозрачны над контентом),
       false — обычный (контент не под панелями, статус-бар #1F2229, нижняя панель #14161A). */
    private void applyFullScreen(boolean on) {
        fullMode = on;
        if (prefs != null) prefs.edit().putBoolean("fullscreen", on).apply();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && win != null) {
            View dv = win.getDecorView();
            if (on) {
                win.setStatusBarColor(Color.parseColor("#CC000000"));
                win.setNavigationBarColor(Color.parseColor("#CC000000"));
                dv.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
                dv.requestApplyInsets();
            } else {
                dv.setSystemUiVisibility(0);
                win.setStatusBarColor(Color.parseColor("#1F2229"));
                win.setNavigationBarColor(Color.parseColor("#14161A"));
                insTop = 0; insBottom = 0; insOvb = 0;
                applyInsetsToPage();
            }
        }
    }

    /* Передача высоты системных панелей в CSS-переменные страницы (--sat/--sab). */
    private void applyInsetsToPage() {
        if (web == null) return;
        web.evaluateJavascript("if(window.__setSafe)__setSafe(" + insTop + "," + insBottom + "," + insOvb + ")", null);
    }

    private class Bridge {
        @JavascriptInterface
        public void shareFile(String name, String mime, String data) {
            runOnUiThread(() -> doShare(name, mime, data));
        }

        /**
         * Двоичные файлы (QR-код карты): b64 — содержимое в base64 без префикса data:.
         */
        @JavascriptInterface
        public void shareBase64(String name, String mime, String b64) {
            runOnUiThread(() -> doShareB64(name, mime, b64));
        }

        /** Переключение режима экрана (окно «Внешний вид» → «Экран»). */
        @JavascriptInterface
        public void setFullScreen(final boolean on) {
            runOnUiThread(() -> applyFullScreen(on));
        }

        /** Текущий режим экрана (синхронно). */
        @JavascriptInterface
        public boolean getFullScreen() {
            return fullMode;
        }
    }

    /**
     * Мост для ДВОИЧНЫХ файлов (QR-код карты и другие картинки).
     * b64 — содержимое файла в base64 без префикса data:.
     */
    private void doShareB64(String name, String mime, String b64) {
        try {
            File dir = new File(getCacheDir(), "share");
            dir.mkdirs();
            File f = new File(dir, name);
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(android.util.Base64.decode(b64, android.util.Base64.DEFAULT));
            fos.close();

            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", f);

            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(mime);
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_SUBJECT, name);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "Поделиться документом"));
            Toast.makeText(this, "Выберите, куда отправить файл", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Не удалось подготовить файл", Toast.LENGTH_LONG).show();
        }
    }

    private void doShare(String name, String mime, String data) {
        try {
            // Файл кладём в приватный кэш приложения: наружу ничего не сохраняется
            File dir = new File(getCacheDir(), "share");
            dir.mkdirs();
            File f = new File(dir, name);
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(data.getBytes("UTF-8"));
            fos.close();

            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", f);

            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(mime);
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_SUBJECT, name);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "Поделиться документом"));
            Toast.makeText(this, "Выберите, куда отправить документ", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Не удалось подготовить документ", Toast.LENGTH_LONG).show();
        }
    }

    /* Системный «Назад» (кнопка или свайп от края): сначала закрываем открытое окно
       интерфейса (okBack() в JS вернёт true). Если окон нет, но в истории WebView
       осталась запись от окна, закрытого крестиком, — проглатываем её; иначе выходим. */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && web != null) {
            web.evaluateJavascript("if(window.okBack){okBack()}else{'false'}",
                new android.webkit.ValueCallback<String>() {
                    @Override public void onReceiveValue(String value) {
                        if ("true".equals(value) || "\"true\"".equals(value)) return;
                        if (web.canGoBack()) { web.goBack(); return; }
                        finish();
                    }
                });
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}
