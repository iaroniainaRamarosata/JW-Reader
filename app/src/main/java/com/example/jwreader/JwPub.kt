package com.example.jwreader

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.InflaterInputStream
import java.util.zip.ZipInputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class DocItem(val id: Int, val title: String)

/** A .jwpub is a zip: manifest.json + "contents" (a zip holding a SQLite DB and media). */
class Pub private constructor(
    val title: String, val docs: List<DocItem>,
    private val db: File, val dir: File, private val key: ByteArray, private val iv: ByteArray
) {
    /** Decrypts ONE document on demand, so memory stays low on a 4 GB phone. */
    fun html(id: Int): String {
        val blob = SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READONLY).use { d ->
            d.rawQuery("SELECT Content FROM Document WHERE DocumentId=?", arrayOf(id.toString())).use { c ->
                if (c.moveToFirst()) c.getBlob(0) else null
            }
        } ?: return "<p>(empty)</p>"
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val plain = cipher.doFinal(blob)
        val text = InflaterInputStream(ByteArrayInputStream(plain)).readBytes().toString(Charsets.UTF_8)
        return text.replace("jwpub-media://", "")
    }

    companion object {
        private val XOR = "11cbb5587e32846d4c26790c633da289f66fe5841a2a8b2c1f5fda3ef0f3ca2a"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()

        fun open(ctx: Context, uri: Uri): Pub {
            val root = File(ctx.cacheDir, "pub").apply { deleteRecursively(); mkdirs() }
            val outer = ctx.contentResolver.openInputStream(uri) ?: error("Can't read file")
            val inner = File(root, "contents.zip")
            ZipInputStream(outer.buffered()).use { z ->
                var e = z.nextEntry
                while (e != null && e.name != "contents") e = z.nextEntry
                if (e == null) error("Not a valid .jwpub file")
                inner.outputStream().use { z.copyTo(it) }
            }
            val dir = File(root, "x").apply { mkdirs() }
            ZipInputStream(inner.inputStream().buffered()).use { z ->
                var e = z.nextEntry
                while (e != null) {
                    val f = File(dir, e.name)
                    if (!e.isDirectory && f.canonicalPath.startsWith(dir.canonicalPath)) {
                        f.parentFile?.mkdirs(); f.outputStream().use { z.copyTo(it) }
                    }
                    e = z.nextEntry
                }
            }
            inner.delete()
            val dbFile = dir.listFiles { f -> f.extension == "db" }?.firstOrNull() ?: error("No database inside")
            return SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY).use { d ->
                val card: String; val title: String
                d.rawQuery("SELECT * FROM Publication LIMIT 1", null).use { c ->
                    c.moveToFirst()
                    fun s(n: String) = c.getColumnIndex(n).let { if (it >= 0) c.getString(it) ?: "" else "" }
                    val issue = s("IssueTagNumber").toLongOrNull() ?: 0L
                    card = "${s("MepsLanguageIndex")}_${s("Symbol")}_${s("Year")}" + if (issue != 0L) "_$issue" else ""
                    title = s("Title").ifBlank { s("Symbol") }
                }
                val h = MessageDigest.getInstance("SHA-256").digest(card.toByteArray())
                val k = ByteArray(32) { (h[it].toInt() xor XOR[it].toInt()).toByte() }
                val docs = d.rawQuery("SELECT DocumentId, Title FROM Document ORDER BY DocumentId", null).use { c ->
                    buildList { while (c.moveToNext()) add(DocItem(c.getInt(0), c.getString(1) ?: "Document ${c.getInt(0)}")) }
                }
                Pub(title, docs, dbFile, dir, k.copyOfRange(0, 16), k.copyOfRange(16, 32))
            }
        }
    }
}
