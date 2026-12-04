package com.videograb.app.browser

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream

/**
 * Search by picture with Google Lens. The photo is shrunk and sent by a page that posts it to Lens;
 * Lens answers with its results page, which then opens like any other page (links open directly).
 * The picture goes to Google and nowhere else.
 */
object ImageSearch {
    private const val MAX_SIDE = 1280

    val ENGINES = listOf("Google Lens", "Yandex", "TinEye")

    /** The site the upload page belongs to (so the answer can be read and its links work). */
    fun siteFor(engine: String): String = when (engine) {
        "Yandex" -> "https://yandex.com/"
        "TinEye" -> "https://tineye.com/"
        else -> "https://lens.google.com/"
    }

    /** The page that uploads [uri] to the chosen engine, or null when the picture can't be read. */
    fun pageFor(resolver: ContentResolver, uri: Uri, engine: String = "Google Lens"): String? {
        val jpeg = runCatching { shrink(resolver, uri) }.getOrNull() ?: return null
        val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
        val head = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
<body style="background:#1b1c22;color:#ddd;font:16px sans-serif;display:flex;align-items:center;justify-content:center;height:100vh;margin:0"><span id="m">Searching with $engine…</span>"""
        val file = """var b=atob("$b64"),a=new Uint8Array(b.length);for(var k=0;k<b.length;k++)a[k]=b.charCodeAt(k);
var blob=new Blob([a],{type:"image/jpeg"});"""
        val fail = """function(e){document.getElementById("m").textContent="$engine did not answer ("+e+"). Try again or pick another engine in Settings."}"""
        if (engine == "Yandex") {
            // Yandex answers the upload with an id for the picture; its results page is opened with that id
            return head + """<script>$file
var fd=new FormData();fd.append("upfile",blob,"image.jpg");
fetch("https://yandex.com/images/search?rpt=imageview&format=json&request="+encodeURIComponent('{"blocks":[{"block":"b-page_type_search-by-image__link"}]}'),{method:"POST",body:fd,credentials:"include"})
.then(function(r){return r.text()}).then(function(t){var j;try{j=JSON.parse(t)}catch(e){j={}}
 var p=j.blocks&&j.blocks[0]&&j.blocks[0].params;
 if(p&&p.cbirId){location.href="https://yandex.com/images/search?rpt=imageview&cbir_id="+encodeURIComponent(p.cbirId)+(p.originalImageUrl?"&url="+encodeURIComponent(p.originalImageUrl):"");return}
 // Yandex asks to prove you are a person: show its check; after it, pick the picture again
 if(j.captcha&&j.captcha["captcha-page"]){location.href=j.captcha["captcha-page"];return}
 throw new Error(t.slice(0,160))})
.catch($fail);
</script>"""
        }
        if (engine == "TinEye") {
            // TinEye answers the upload with a key; its results page is tineye.com/search/<key>
            return head + """<script>$file
var fd=new FormData();fd.append("image",blob,"image.jpg");
fetch("https://tineye.com/api/v1/result_json/?sort=score&order=desc",{method:"POST",body:fd,credentials:"include"})
.then(function(r){return r.json()}).then(function(j){location.href="https://tineye.com/search/"+j.query_hash+"?sort=score&order=desc"})
.catch($fail);
</script>"""
        }
        val action = "https://lens.google.com/v3/upload?hl=en&ep=ccm&s=&st=${System.currentTimeMillis()}"
        return head + """<form id="f" method="POST" action="$action" enctype="multipart/form-data"><input type="file" name="encoded_image" id="i" hidden></form>
<script>$file
var d=new DataTransfer();d.items.add(new File([a],"image.jpg",{type:"image/jpeg"}));
document.getElementById("i").files=d.files;document.getElementById("f").submit();
</script>"""
    }

    private fun shrink(resolver: ContentResolver, uri: Uri): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        var bmp = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val big = maxOf(bmp.width, bmp.height)
        if (big > MAX_SIDE) {
            val f = MAX_SIDE.toFloat() / big
            bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * f).toInt().coerceAtLeast(1), (bmp.height * f).toInt().coerceAtLeast(1), true)
        }
        // Camera photos carry their turn in the file's tags
        val turn = runCatching {
            resolver.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            }
        }.getOrNull() ?: 0f
        if (turn != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(turn) }, true)
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }
}
