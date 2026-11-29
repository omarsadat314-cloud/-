#!/bin/bash
# Generates a complete Android project around the HTML + bridge and builds a debug APK.
set -e
HTML="$(ls *.html | head -1)"
KT="$(ls FileManagerBridge*.kt | head -1)"
P=proj
PKG=app/src/main/java/com/example/filemanager
mkdir -p $P/$PKG $P/app/src/main/assets
cp "$HTML" $P/app/src/main/assets/index.html
cp "$KT" $P/$PKG/FileManagerBridge.kt

cat > $P/settings.gradle <<'EOF'
pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = "FileManager"
include(":app")
EOF

cat > $P/build.gradle <<'EOF'
plugins {
    id 'com.android.application' version '8.5.2' apply false
    id 'org.jetbrains.kotlin.android' version '1.9.24' apply false
}
EOF

cat > $P/gradle.properties <<'EOF'
org.gradle.jvmargs=-Xmx2g
android.useAndroidX=true
EOF

cat > $P/app/build.gradle <<'EOF'
plugins {
    id 'com.android.application'
    id 'org.jetbrains.kotlin.android'
}
android {
    namespace 'com.example.filemanager'
    compileSdk 34
    defaultConfig {
        applicationId 'com.example.filemanager'
        minSdk 26
        targetSdk 34
        versionCode 1
        versionName '3.9.2'
    }
    compileOptions {
        sourceCompatibility JavaVersion.VERSION_17
        targetCompatibility JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = '17' }
}
dependencies {
    implementation 'androidx.core:core:1.12.0'
}
EOF

cat > $P/app/src/main/AndroidManifest.xml <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:tools="http://schemas.android.com/tools">
    <uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE" />
    <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32" />
    <uses-permission android:name="android.permission.QUERY_ALL_PACKAGES" />
    <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission android:name="android.permission.PACKAGE_USAGE_STATS" tools:ignore="ProtectedPermissions" />
    <application
        android:label="مدیر فایل"
        android:icon="@mipmap/ic_launcher"
        android:roundIcon="@mipmap/ic_launcher_round"
        android:supportsRtl="true"
        android:requestLegacyExternalStorage="true"
        android:theme="@android:style/Theme.DeviceDefault.Light.NoActionBar">
        <provider android:name="androidx.core.content.FileProvider"
            android:authorities="com.example.filemanager.fileprovider"
            android:exported="false" android:grantUriPermissions="true">
            <meta-data android:name="android.support.FILE_PROVIDER_PATHS" android:resource="@xml/file_paths" />
        </provider>
        <activity android:name=".MainActivity" android:exported="true"
            android:windowSoftInputMode="adjustResize"
            android:configChanges="orientation|screenSize|keyboardHidden|uiMode">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
EOF

mkdir -p $P/app/src/main/res/xml $P/app/src/main/res/drawable $P/app/src/main/res/mipmap-anydpi-v26 $P/app/src/main/res/values

cat > $P/app/src/main/res/drawable/ic_notif.xml <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp" android:height="24dp"
    android:viewportWidth="48" android:viewportHeight="40">
    <path android:fillColor="#FFFFFFFF"
        android:pathData="M2,6a3,3 0 0,1 3,-3h13l4,4h21a3,3 0 0,1 3,3v26a3,3 0 0,1 -3,3H5a3,3 0 0,1 -3,-3z" />
</vector>
EOF

cat > $P/app/src/main/res/xml/file_paths.xml <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<paths>
    <root-path name="root" path="." />
</paths>
EOF

cat > $P/app/src/main/res/values/ic_colors.xml <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <color name="ic_bg">#263238</color>
</resources>
EOF

cat > $P/app/src/main/res/drawable/ic_fg.xml <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
    <group android:translateX="32.4" android:translateY="36" android:scaleX="0.9" android:scaleY="0.9">
        <path android:fillColor="#D79C52"
            android:pathData="M2,6a3,3 0 0,1 3,-3h13l4,4h21a3,3 0 0,1 3,3v26a3,3 0 0,1 -3,3H5a3,3 0 0,1 -3,-3z" />
        <path android:fillColor="#E6B574"
            android:pathData="M2,13h44v24a3,3 0 0,1 -3,3H5a3,3 0 0,1 -3,-3z" />
    </group>
</vector>
EOF

for N in ic_launcher ic_launcher_round; do
cat > $P/app/src/main/res/mipmap-anydpi-v26/$N.xml <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_bg" />
    <foreground android:drawable="@drawable/ic_fg" />
</adaptive-icon>
EOF
done

cat > $P/$PKG/MainActivity.kt <<'EOF'
package com.example.filemanager

import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.webkit.WebSettings
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import android.webkit.MimeTypeMap
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

class MainActivity : Activity() {
    private lateinit var web: WebView
    private var lastBack = 0L
    private var insetJs = ""

    @Suppress("DEPRECATION")
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // نوار اعلان و دکمه‌های پایین روی خود برنامه می‌آیند (بدون حاشیهٔ سیاه)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        val ctl = WindowCompat.getInsetsController(window, window.decorView)
        ctl.isAppearanceLightStatusBars = false      // نوار بالای برنامه تیره است → آیکن‌های روشن
        ctl.isAppearanceLightNavigationBars = true   // پایین برنامه روشن است → آیکن‌های تیره
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2)
        }
        web = WebView(this)
        web.setBackgroundColor(Color.parseColor("#FAFAFA"))
        if (Build.VERSION.SDK_INT >= 29) web.settings.forceDark = WebSettings.FORCE_DARK_OFF
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        val bridge = FileManagerBridge(this, web)
        web.addJavascriptInterface(bridge, "AndroidFM")
        ViewCompat.setOnApplyWindowInsetsListener(web) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val d = resources.displayMetrics.density
            insetJs = "document.documentElement.style.setProperty('--sat','" + (bars.top / d) + "px');" +
                "document.documentElement.style.setProperty('--sab','" + (maxOf(bars.bottom, ime.bottom) / d) + "px');"
            web.evaluateJavascript(insetJs, null)
            insets
        }
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                if (insetJs.isNotEmpty()) view.evaluateJavascript(insetJs, null)
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url
                if (u.host != "fm.local") return null
                if (u.path == "/file") return serveFile(request, bridge)
                val bytes = if (u.path == "/thumb") u.getQueryParameter("p")?.let { bridge.thumb(it) } else null
                return if (bytes != null) {
                    WebResourceResponse("image/jpeg", null, 200, "OK",
                        mapOf("Cache-Control" to "max-age=86400"), ByteArrayInputStream(bytes))
                } else {
                    WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                }
            }
        }
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")
    }

    private class Bounded(private val ins: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int {
            if (left <= 0) return -1
            val b = ins.read()
            if (b >= 0) left--
            return b
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = ins.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }
        override fun close() = ins.close()
    }

    private fun serveFile(req: WebResourceRequest, bridge: FileManagerBridge): WebResourceResponse {
        val nf = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        val f: File = bridge.fileFor(req.url.getQueryParameter("p") ?: "") ?: return nf
        val len = f.length()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"
        val range = req.requestHeaders["Range"] ?: req.requestHeaders["range"]
        var start = 0L
        var end = len - 1
        var partial = false
        if (range != null && range.startsWith("bytes=")) {
            val m = range.substring(6).split("-")
            if (m[0].isEmpty()) {
                start = maxOf(0L, len - (m.getOrNull(1)?.toLongOrNull() ?: 0L))
            } else {
                start = m[0].toLongOrNull() ?: 0L
                end = m.getOrNull(1)?.toLongOrNull() ?: (len - 1)
            }
            end = minOf(end, len - 1)
            partial = true
        }
        if (len == 0L || start > end) {
            return WebResourceResponse(mime, null, 416, "Range Not Satisfiable",
                mapOf("Content-Range" to "bytes */$len"), ByteArrayInputStream(ByteArray(0)))
        }
        val ins = FileInputStream(f)
        ins.skip(start)
        val h = HashMap<String, String>()
        h["Accept-Ranges"] = "bytes"
        h["Content-Length"] = (end - start + 1).toString()
        h["Access-Control-Allow-Origin"] = "*"
        if (partial) h["Content-Range"] = "bytes $start-$end/$len"
        return WebResourceResponse(mime, null, if (partial) 206 else 200, if (partial) "Partial Content" else "OK", h, Bounded(ins, end - start + 1))
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        val js = "(function(){var h=view==='home'&&!sel.length&&!document.getElementById('dim').classList.contains('show')&&!document.getElementById('ddim').classList.contains('on')&&!document.getElementById('sdim').classList.contains('on')&&!document.getElementById('viewer').classList.contains('on');if(!h)_bk();return h})()"
        web.evaluateJavascript(js) { r ->
            if (r == "true") {
                val now = System.currentTimeMillis()
                if (now - lastBack < 2000) finish()
                else {
                    lastBack = now
                    Toast.makeText(this, "برای خروج دوباره بزنید", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
EOF

yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses > /dev/null 2>&1 || true
cd $P
gradle assembleDebug --no-daemon --stacktrace
cd ..
mkdir -p out
cp $P/app/build/outputs/apk/debug/app-debug.apk out/FileManager.apk
