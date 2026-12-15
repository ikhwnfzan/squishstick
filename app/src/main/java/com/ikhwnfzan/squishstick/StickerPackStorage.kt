package com.ikhwnfzan.squishstick

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

data class StickerItem(
    val imageFileName: String,
    val emojis: List<String>
)

data class StickerPackModel(
    val identifier: String,
    val name: String,
    val publisher: String,
    val trayImageFile: String,
    val imageDataVersion: String,
    val avoidCache: Boolean = true,
    val animatedStickerPack: Boolean = false,
    val stickers: List<StickerItem>
)

class DuplicatePackNameException(packName: String) :
    IllegalArgumentException("A sticker pack named \"$packName\" already exists.")

object StickerPackStorage {
    private const val PACKS_ROOT_DIR = "whatsapp_packs_v3"
    private const val INDEX_FILE = "packs_index.json"
    private const val METADATA_FILE = "pack_metadata.json"
    const val MAX_STICKERS_PER_PACK = 30

    private fun getPacksRoot(context: Context): File {
        val dir = File(context.filesDir, PACKS_ROOT_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun getPackDir(context: Context, identifier: String): File {
        val safeId = identifier.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val dir = File(getPacksRoot(context), safeId)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun slugifyPackIdentifier(packName: String): String {
        val clean = packName.trim()
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
        return if (clean.isEmpty()) "squishstick_pack" else "pack_$clean"
    }

    fun hasPackWithName(context: Context, packName: String): Boolean {
        val normalizedTarget = packName.trim().lowercase(Locale.US)
        if (normalizedTarget.isEmpty()) return false
        return loadAllPacks(context).any {
            it.name.trim().lowercase(Locale.US) == normalizedTarget
        }
    }

    fun loadAllPacks(context: Context): List<StickerPackModel> {
        val indexFile = File(getPacksRoot(context), INDEX_FILE)
        if (!indexFile.exists()) return emptyList()
        return try {
            val ids = JSONArray(indexFile.readText())
            val list = mutableListOf<StickerPackModel>()
            for (i in 0 until ids.length()) {
                val id = ids.getString(i)
                loadPack(context, id)?.let { list.add(it) }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun loadPack(context: Context, identifier: String): StickerPackModel? {
        val metaFile = File(getPackDir(context, identifier), METADATA_FILE)
        if (!metaFile.exists()) return null
        return try {
            val root = JSONObject(metaFile.readText())
            val arr = root.getJSONArray("stickers")
            val items = mutableListOf<StickerItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val emArr = obj.optJSONArray("emojis")
                val emojis = mutableListOf<String>()
                if (emArr != null) {
                    for (j in 0 until emArr.length()) emojis.add(emArr.getString(j))
                }
                items.add(StickerItem(obj.getString("image_file"), emojis))
            }
            StickerPackModel(
                identifier = root.getString("identifier"),
                name = root.getString("name"),
                publisher = root.getString("publisher"),
                trayImageFile = root.getString("tray_image_file"),
                imageDataVersion = root.getString("image_data_version"),
                avoidCache = root.optBoolean("avoid_cache", true),
                animatedStickerPack = root.optBoolean("animated_sticker_pack", false),
                stickers = items
            )
        } catch (_: Exception) {
            null
        }
    }

    fun savePackFromWeb(
        context: Context,
        packName: String,
        publisher: String,
        trayBase64: String,
        stickersBase64: List<String>,
        animated: Boolean = false
    ): StickerPackModel {
        val cleanName = packName.trim().ifBlank { "Squishstick Pack" }

        if (stickersBase64.size > MAX_STICKERS_PER_PACK) {
            throw IllegalArgumentException("WhatsApp allows at most $MAX_STICKERS_PER_PACK stickers per pack.")
        }

        if (hasPackWithName(context, cleanName)) {
            throw DuplicatePackNameException(cleanName)
        }

        val identifier = slugifyPackIdentifier(cleanName)
        val dir = getPackDir(context, identifier)
        dir.listFiles()?.forEach { it.delete() }

        val trayFileName = "tray.png"
        File(dir, trayFileName).writeBytes(decodeBase64Payload(trayBase64))

        val items = mutableListOf<StickerItem>()
        stickersBase64.take(MAX_STICKERS_PER_PACK).forEachIndexed { index, b64 ->
            val fileName = "sticker_${index + 1}.webp"
            File(dir, fileName).writeBytes(decodeBase64Payload(b64))
            items.add(StickerItem(fileName, listOf("😂", "🔥")))
        }

        val version = System.currentTimeMillis().toString()
        val pack = StickerPackModel(
            identifier = identifier,
            name = cleanName,
            publisher = publisher.ifBlank { "Squishstick" },
            trayImageFile = trayFileName,
            imageDataVersion = version,
            avoidCache = true,
            animatedStickerPack = animated,
            stickers = items
        )

        val root = JSONObject().apply {
            put("identifier", pack.identifier)
            put("name", pack.name)
            put("publisher", pack.publisher)
            put("tray_image_file", pack.trayImageFile)
            put("image_data_version", pack.imageDataVersion)
            put("avoid_cache", true)
            put("animated_sticker_pack", pack.animatedStickerPack)
            val arr = JSONArray()
            pack.stickers.forEach { st ->
                arr.put(JSONObject().apply {
                    put("image_file", st.imageFileName)
                    put("emojis", JSONArray(st.emojis))
                })
            }
            put("stickers", arr)
        }

        File(dir, METADATA_FILE).writeText(root.toString())

        val indexFile = File(getPacksRoot(context), INDEX_FILE)
        val existingIds = if (indexFile.exists()) {
            try {
                val arr = JSONArray(indexFile.readText())
                (0 until arr.length()).map { arr.getString(it) }.toMutableList()
            } catch (_: Exception) {
                mutableListOf()
            }
        } else {
            mutableListOf()
        }
        if (!existingIds.contains(pack.identifier)) {
            existingIds.add(pack.identifier)
        }
        indexFile.writeText(JSONArray(existingIds).toString())

        return pack
    }

    fun getAssetFile(context: Context, identifier: String, fileName: String): File {
        return File(getPackDir(context, identifier), File(fileName).name)
    }

    fun decodeBase64Payload(dataUrlOrRaw: String): ByteArray {
        val pureBase64 = if (dataUrlOrRaw.contains(",")) {
            dataUrlOrRaw.substringAfter(",")
        } else {
            dataUrlOrRaw
        }
        return Base64.decode(pureBase64, Base64.DEFAULT)
    }
}
