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
    private ValueCallback<Uri[]> fileCallback;
    private static final int FILE_CHOOSER = 102;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Статус-бар красим в цвет шапки приложения — визуально окно «на весь экран»,
        // серой полосы в зоне статус-бара больше нет; нижняя системная панель — в тёмный.
        Window win = getWindow();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            win.setStatusBarColor(Color.parseColor("#24427a"));
            win.setNavigationBarColor(Color.parseColor("#141a2e"));
        }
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
        });
        web.loadUrl("file:///android_asset/operacionnye-karty.html");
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

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && web != null && web.canGoBack()) {
            web.goBack();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}
