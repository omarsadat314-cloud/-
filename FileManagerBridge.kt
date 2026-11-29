/*
 * پل بومی اندروید برای «تحلیل حافظه» — داده‌های واقعی همان گوشی را به فایل HTML می‌دهد.
 *
 * ── راه‌اندازی (یک‌بار) ──────────────────────────────────────────────
 * ۱) این فایل را در پروژهٔ Android Studio کنار MainActivity بگذارید و خط package را با نام پکیج خودتان عوض کنید.
 * ۲) در MainActivity بعد از ساخت WebView:
 *        webView.settings.javaScriptEnabled = true
 *        webView.addJavascriptInterface(FileManagerBridge(this, webView), "AndroidFM")
 *        webView.loadUrl("file:///android_asset/FileManager-preview.html")
 * ۳) در AndroidManifest.xml (بیرون از <application>):
 *        <uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE" />
 *        <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32" />
 *        <uses-permission android:name="android.permission.QUERY_ALL_PACKAGES" />
 *        <uses-permission android:name="android.permission.PACKAGE_USAGE_STATS"
 *            tools:ignore="ProtectedPermissions" />
 *    (و xmlns:tools="http://schemas.android.com/tools" را روی تگ <manifest> اضافه کنید.)
 * ۴) minSdk = 26 یا بالاتر.
 *
 * دو دسترسی در تنظیمات گوشی باید روشن شود (اپ خودش کارت «دسترسی لازم است» را در صفحهٔ تحلیل نشان می‌دهد):
 *   • «دسترسی به همهٔ فایل‌ها»  → شمارش دقیق عکس/ویدیو/موسیقی/اسناد/بایگانی/فایل‌های بزرگ/تکراری
 *   • «دسترسی به آمار مصرف»     → حجم واقعی هر برنامه و حافظهٔ پنهان آن
 * بدون این دو، فقط حافظهٔ کل و آزاد (دقیق) و حجم APK برنامه‌ها نشان داده می‌شود.
 */
package com.example.filemanager

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import androidx.core.view.WindowCompat
import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.UserHandle
import android.os.storage.StorageManager
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicBoolean

class FileManagerBridge(private val ctx: Context, private val web: WebView) {

    @Volatile private var cache: JSONObject? = null
    @Volatile private var cacheTime = 0L
    @Volatile private var cacheNeeds = ""
    private val scanning = AtomicBoolean(false)

    // همان پسوندهایی که در فایل HTML تعریف شده‌اند
    private val photos = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic")
    private val videos = setOf("mp4", "mkv", "avi", "mov", "3gp", "webm")
    private val music = setOf("mp3", "wav", "m4a", "aac", "ogg", "flac")
    private val docs = setOf("pdf", "doc", "docx", "txt", "xls", "xlsx", "ppt", "pptx")
    private val archives = setOf("zip", "rar", "7z")

    /** فوری برمی‌گردد؛ اسکن سنگین در پس‌زمینه انجام می‌شود و نتیجه با window.__fmStats به صفحه فرستاده می‌شود. */
    @JavascriptInterface
    fun getStats(): String {
        val needs = needs()
        val key = needs.joinToString(",")
        val c = cache
        if (c == null || key != cacheNeeds || System.currentTimeMillis() - cacheTime > 30_000) scan()
        val out = c ?: JSONObject().put("categories", JSONObject()).put("apps", JSONArray())
        val (total, free) = storage()
        out.put("totalBytes", total).put("freeBytes", free).put("needs", JSONArray(needs))
        return out.toString()
    }

    /** kind = "files" یا "usage" */
    @JavascriptInterface
    fun requestPermission(kind: String) {
        web.post {
            try {
                if (kind == "files") {
                    if (Build.VERSION.SDK_INT >= 30) {
                        try {
                            ctx.startActivity(
                                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:" + ctx.packageName))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        } catch (e: Throwable) {
                            ctx.startActivity(
                                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    } else {
                        (ctx as? Activity)?.requestPermissions(
                            arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE), 1)
                    }
                } else {
                    ctx.startActivity(
                        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            } catch (e: Throwable) {
            }
        }
    }

    // ───────────────────────── دسترسی‌ها ─────────────────────────
    private fun hasAllFiles(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ctx.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun hasUsageAccess(): Boolean {
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        } else {
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun needs(): List<String> {
        val l = ArrayList<String>()
        if (!hasAllFiles()) l.add("files")
        if (!hasUsageAccess()) l.add("usage")
        return l
    }

    // ───────────────────────── حافظهٔ کل و آزاد ─────────────────────────
    private fun storage(): Pair<Long, Long> = try {
        val ssm = ctx.getSystemService(Context.STORAGE_STATS_SERVICE) as StorageStatsManager
        Pair(ssm.getTotalBytes(StorageManager.UUID_DEFAULT), ssm.getFreeBytes(StorageManager.UUID_DEFAULT))
    } catch (e: Throwable) {
        val st = StatFs(Environment.getDataDirectory().path)
        Pair(st.totalBytes, st.availableBytes)
    }

    // ───────────────────────── اسکن ─────────────────────────
    private fun scan() {
        if (!scanning.compareAndSet(false, true)) return
        Thread {
            try {
                val key = needs().joinToString(",")
                val o = build()
                cache = o
                cacheNeeds = key
                cacheTime = System.currentTimeMillis()
                val (total, free) = storage()
                o.put("totalBytes", total).put("freeBytes", free).put("needs", JSONArray(needs()))
                val js = "window.__fmStats&&window.__fmStats(" + JSONObject.quote(o.toString()) + ")"
                web.post { web.evaluateJavascript(js, null) }
            } catch (e: Throwable) {
            } finally {
                scanning.set(false)
            }
        }.start()
    }

    private fun build(): JSONObject {
        val now = System.currentTimeMillis()
        val freshFrom = now - 14L * 24 * 3600 * 1000
        val root = Environment.getExternalStorageDirectory()
        val rootPath = root.path
        val rootLen = rootPath.length
        val dlPrefix = "$rootPath/Download/"
        val skipA = "$rootPath/Android/data"
        val skipB = "$rootPath/Android/obb"

        val acc = HashMap<String, LongArray>()
        fun add(k: String, len: Long) {
            val a = acc.getOrPut(k) { LongArray(2) }
            a[0]++
            a[1] += len
        }

        val big = PriorityQueue<Triple<String, String, Long>>(64, Comparator { a, b -> a.third.compareTo(b.third) })
        val dups = HashMap<String, ArrayList<String>>()
        val stack = java.util.ArrayDeque<File>()
        stack.push(root)
        while (stack.isNotEmpty()) {
            val dir = stack.pop()
            val list = dir.listFiles() ?: continue
            for (f in list) {
                val p = f.path
                if (p == skipA || p == skipB || p == "$rootPath/$trashName") continue
                if (Files.isSymbolicLink(f.toPath())) continue
                if (f.isDirectory) {
                    stack.push(f)
                    continue
                }
                val len = f.length()
                val name = f.name
                val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val k = when {
                    ext in photos -> "photos"
                    ext in videos -> "videos"
                    ext in music -> "music"
                    ext in docs -> "docs"
                    ext in archives -> "archives"
                    else -> "others"
                }
                add(k, len)
                if (p.startsWith(dlPrefix)) add("downloads", len)
                if (f.lastModified() >= freshFrom) add("fresh", len)
                if (len >= 1_000_000L) {
                    val parent = f.parent ?: ""
                    val rel = if (parent.length > rootLen) parent.substring(rootLen + 1) else ""
                    if (len >= 10_000_000L) {
                        big.add(Triple(name, rel, len))
                        if (big.size > 100) big.poll()
                    }
                    dups.getOrPut("$name|$len") { ArrayList() }.add(rel)
                }
            }
        }

        // ── برنامه‌ها ──
        val usage = hasUsageAccess()
        val pm = ctx.packageManager
        val ssm = ctx.getSystemService(Context.STORAGE_STATS_SERVICE) as StorageStatsManager
        val df = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        class AppRow(val name: String, val bytes: Long, val date: String, val user: Boolean, val cache: Long)
        val rows = ArrayList<AppRow>()
        var appsBytes = 0L
        for (ai in pm.getInstalledApplications(0)) {
            val isSys = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            var bytes = 0L
            var cacheB = 0L
            var ok = false
            if (usage) {
                try {
                    val st = ssm.queryStatsForPackage(
                        StorageManager.UUID_DEFAULT, ai.packageName, UserHandle.getUserHandleForUid(ai.uid))
                    bytes = (if (isSys) 0L else st.appBytes) + st.dataBytes
                    cacheB = st.cacheBytes
                    ok = true
                } catch (e: Throwable) {
                }
            }
            if (!ok && !isSys) {
                bytes = File(ai.sourceDir).length()
                ai.splitSourceDirs?.forEach { bytes += File(it).length() }
            }
            val date = try {
                df.format(Date(pm.getPackageInfo(ai.packageName, 0).lastUpdateTime))
            } catch (e: Throwable) {
                ""
            }
            appsBytes += bytes
            rows.add(AppRow(pm.getApplicationLabel(ai).toString(), bytes, date, !isSys, cacheB))
        }
        rows.sortByDescending { it.bytes }

        // ── خروجی JSON ──
        val cats = JSONObject()
        for (k in listOf("photos", "videos", "music", "docs", "archives", "others", "downloads", "fresh")) {
            val a = acc[k] ?: LongArray(2)
            cats.put(k, JSONObject().put("count", a[0]).put("bytes", a[1]))
        }
        cats.put("apps", JSONObject().put("count", rows.size).put("bytes", appsBytes))

        val appsJson = JSONArray()
        for (r in rows) {
            appsJson.put(JSONObject().put("name", r.name).put("bytes", r.bytes).put("date", r.date).put("user", r.user))
        }

        val cacheJson = JSONArray()
        rows.filter { it.cache > 0 }.sortedByDescending { it.cache }.take(30).forEach {
            cacheJson.put(JSONObject().put("name", it.name).put("bytes", it.cache))
        }

        val largeJson = JSONArray()
        big.sortedByDescending { it.third }.forEach {
            largeJson.put(JSONObject().put("name", it.first).put("path", it.second).put("bytes", it.third))
        }

        val dupJson = JSONArray()
        dups.filter { it.value.size > 1 }.entries
            .sortedByDescending { (it.value.size - 1) * it.key.substringAfterLast('|').toLong() }
            .take(50).forEach { e ->
                val i = e.key.lastIndexOf('|')
                dupJson.put(JSONObject()
                    .put("name", e.key.substring(0, i))
                    .put("bytes", e.key.substring(i + 1).toLong())
                    .put("paths", JSONArray(e.value.take(20))))
            }

        return JSONObject()
            .put("categories", cats)
            .put("apps", appsJson)
            .put("cache", cacheJson)
            .put("largeFiles", largeJson)
            .put("duplicates", dupJson)
    }

    // ───────────────────────── درخت فایل‌ها ─────────────────────────
    private val trashName = ".FileManagerTrash"
    private val treeRunning = AtomicBoolean(false)
    private val rootDir: File get() = Environment.getExternalStorageDirectory()

    /** اسکن کامل حافظه؛ نتیجه تکه‌تکه با window.__fmChunk به صفحه می‌رسد. */
    @JavascriptInterface
    fun startScan(): String {
        if (!hasAllFiles()) return "noperm"
        if (!treeRunning.compareAndSet(false, true)) return "busy"
        Thread {
            var buf = JSONArray()
            fun flush(done: Boolean) {
                val js = "window.__fmChunk&&window.__fmChunk(" + JSONObject.quote(buf.toString()) + "," + done + ")"
                web.post { web.evaluateJavascript(js, null) }
                buf = JSONArray()
            }
            try {
                val root = rootDir
                val rootLen = root.path.length
                val stack = java.util.ArrayDeque<File>()
                stack.push(root)
                while (stack.isNotEmpty()) {
                    val dir = stack.pop()
                    if (dir != root) {
                        buf.put(JSONArray().put(0).put(dir.path.substring(rootLen + 1)).put(dir.lastModified() / 1000))
                    }
                    val list = dir.listFiles() ?: continue
                    for (f in list) {
                        if (dir == root && f.name == trashName) continue
                        if (Files.isSymbolicLink(f.toPath())) continue
                        if (f.isDirectory) {
                            stack.push(f)
                        } else {
                            buf.put(JSONArray().put(1).put(f.path.substring(rootLen + 1)).put(f.length()).put(f.lastModified() / 1000))
                        }
                        if (buf.length() >= 2000) flush(false)
                    }
                }
            } catch (e: Throwable) {
            }
            flush(true)
            treeRunning.set(false)
        }.start()
        return "ok"
    }

    // ───────────────────────── عملیات روی فایل‌ها ─────────────────────────
    private fun resolve(rel: String): File? {
        if (rel.isEmpty()) return null
        val base = rootDir.canonicalFile
        val f = File(base, rel).canonicalFile
        return if (f.path.startsWith(base.path + "/")) f else null
    }

    /** فرمان‌ها: mkdir newfile rename remove trash restore copy move open — خروجی «ok» یا پیام خطا */
    @JavascriptInterface
    fun op(cmd: String, a: String, b: String): String {
        return try {
            if (!hasAllFiles()) return "دسترسی به فایل‌ها داده نشده است"
            when (cmd) {
                "mkdir" -> {
                    val f = resolve(a) ?: return "مسیر نامعتبر"
                    if (f.exists()) "از قبل وجود دارد" else if (f.mkdirs()) "ok" else "ساخت پوشه انجام نشد"
                }
                "newfile" -> {
                    val f = resolve(a) ?: return "مسیر نامعتبر"
                    if (f.exists()) "از قبل وجود دارد" else if (f.createNewFile()) "ok" else "ساخت فایل انجام نشد"
                }
                "rename" -> {
                    val f = resolve(a) ?: return "مسیر نامعتبر"
                    if (b.contains("/") || b.isEmpty()) return "نام نامعتبر"
                    val t = File(f.parentFile, b)
                    if (t.exists()) "این نام از قبل وجود دارد" else if (f.renameTo(t)) "ok" else "تغییر نام انجام نشد"
                }
                "remove" -> {
                    val f = resolve(a) ?: return "مسیر نامعتبر"
                    if (f.deleteRecursively()) "ok" else "حذف انجام نشد"
                }
                "trash" -> {
                    val f = resolve(a) ?: return "مسیر نامعتبر"
                    val td = File(rootDir, trashName)
                    td.mkdirs()
                    val t = File(td, System.currentTimeMillis().toString() + "_" + f.name)
                    if (moveFile(f, t)) "ok:$trashName/" + t.name else "انتقال به سطل انجام نشد"
                }
                "restore" -> {
                    val src = resolve(a) ?: return "مسیر نامعتبر"
                    val dst = resolve(b) ?: return "مسیر نامعتبر"
                    dst.parentFile?.mkdirs()
                    if (dst.exists()) "در مقصد وجود دارد" else if (moveFile(src, dst)) "ok" else "بازیابی انجام نشد"
                }
                "copy", "move" -> {
                    val src = resolve(a) ?: return "مسیر نامعتبر"
                    val dst = resolve(b) ?: return "مسیر نامعتبر"
                    if (dst.exists()) return "در مقصد وجود دارد"
                    if (src.isDirectory && (dst.path + "/").startsWith(src.path + "/")) return "پوشه را نمی‌توان داخل خودش برد"
                    dst.parentFile?.mkdirs()
                    val okk = if (cmd == "move") moveFile(src, dst) else src.copyRecursively(dst, false)
                    if (okk) "ok" else "عملیات انجام نشد"
                }
                "open" -> {
                    val f = resolve(a) ?: return "مسیر نامعتبر"
                    openFile(f)
                    "ok"
                }
                else -> "فرمان ناشناخته"
            }
        } catch (e: Throwable) {
            "خطا: " + (e.message ?: "")
        }
    }

    private fun moveFile(src: File, dst: File): Boolean {
        if (src.renameTo(dst)) return true
        if (!src.copyRecursively(dst, false)) return false
        return src.deleteRecursively()
    }

    private fun openFile(f: File) {
        web.post {
            try {
                val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)
                val ext = f.extension.lowercase(Locale.ROOT)
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
                val i = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
            } catch (e: Throwable) {
                Toast.makeText(ctx, "برنامه‌ای برای باز کردن این فایل پیدا نشد", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** فایل واقعی برای نمایش/پخش داخلی (فقط وقتی دسترسی داده شده باشد). */
    fun fileFor(rel: String): File? {
        if (!hasAllFiles()) return null
        val f = resolve(rel) ?: return null
        return if (f.isFile) f else null
    }

    // ───────────────────────── نوار ناوبری و اعلان ─────────────────────────
    /** light=true یعنی پس‌زمینهٔ پایین تیره است و آیکن‌های نوار ناوبری باید روشن باشند. */
    @JavascriptInterface
    fun setNavIcons(light: Boolean) {
        val act = ctx as? Activity ?: return
        web.post {
            WindowCompat.getInsetsController(act.window, act.window.decorView).isAppearanceLightNavigationBars = !light
        }
    }

    /** state: progress | done | cancel — اعلان پیشرفت کپی/انتقال در نوار اعلان‌های گوشی */
    @JavascriptInterface
    fun progressNotify(title: String, text: String, pct: Int, state: String) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel("fm_ops") == null) {
                nm.createNotificationChannel(NotificationChannel("fm_ops", "کپی و انتقال فایل", NotificationManager.IMPORTANCE_LOW))
            }
            if (state == "cancel") {
                nm.cancel(7)
                return
            }
            val pi = PendingIntent.getActivity(
                ctx, 0,
                Intent(ctx, ctx.javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val b = Notification.Builder(ctx, "fm_ops")
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS)
            if (state == "progress") b.setOngoing(true).setProgress(100, pct, false)
            else b.setOngoing(false).setAutoCancel(true).setProgress(0, 0, false)
            nm.notify(7, b.build())
        } catch (e: Throwable) {
        }
    }

    // ───────────────────────── تصویر بندانگشتی ─────────────────────────
    /** JPEG کوچک برای عکس، ویدیو و جلد آهنگ؛ از MainActivity برای آدرس https://fm.local/thumb صدا زده می‌شود. */
    fun thumb(rel: String): ByteArray? {
        return try {
            if (!hasAllFiles()) return null
            val f = resolve(rel) ?: return null
            if (!f.isFile) return null
            val ext = f.extension.lowercase(Locale.ROOT)
            var bmp: Bitmap? = null
            when {
                ext in photos -> {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(f.path, o)
                    var s = 1
                    while (o.outWidth / (s * 2) >= 240 && o.outHeight / (s * 2) >= 240) s *= 2
                    bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
                    if (bmp != null && (ext == "jpg" || ext == "jpeg")) {
                        val rot = when (ExifInterface(f.path).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                            else -> 0f
                        }
                        if (rot != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot) }, true)
                    }
                }
                ext in videos || ext in music -> {
                    val r = MediaMetadataRetriever()
                    try {
                        r.setDataSource(f.path)
                        bmp = if (ext in videos) r.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        else r.embeddedPicture?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                    } finally {
                        r.release()
                    }
                }
            }
            if (bmp == null) return null
            val m = maxOf(bmp.width, bmp.height)
            if (m > 240) {
                val k = 240f / m
                bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt().coerceAtLeast(1), (bmp.height * k).toInt().coerceAtLeast(1), true)
            }
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
            out.toByteArray()
        } catch (e: Throwable) {
            null
        }
    }
}
