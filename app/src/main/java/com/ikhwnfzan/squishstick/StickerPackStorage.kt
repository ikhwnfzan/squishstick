package com.ikhwnfzan.squishstick

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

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

object StickerPackStorage {
    private const val PACK_DIR = "whatsapp_packs"
    private const val METADATA_FILE = "pack_metadata.json"

    fun getPackDir(context: Context): File {
        val dir = File(context.filesDir, PACK_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun savePackFromWeb(
        context: Context,
        packName: String,
        publisher: String,
        trayBase64: String,
        stickersBase64: List<String>
    ): StickerPackModel {
        val dir = getPackDir(context)
        dir.listFiles()?.forEach { it.delete() }

        val identifier = "squishstick_pack"
        val trayFileName = "tray.png"
        File(dir, trayFileName).writeBytes(decodeBase64Payload(trayBase64))

        val items = mutableListOf<StickerItem>()
        stickersBase64.take(30).forEachIndexed { index, b64 ->
            val fileName = "sticker_${index + 1}.webp"
            File(dir, fileName).writeBytes(decodeBase64Payload(b64))
            items.add(StickerItem(fileName, listOf("😂", "🔥")))
        }

        val version = System.currentTimeMillis().toString()
        val pack = StickerPackModel(
            identifier = identifier,
            name = packName.ifBlank { "Squishstick Pack" },
            publisher = publisher.ifBlank { "Squishstick" },
            trayImageFile = trayFileName,
            imageDataVersion = version,
            stickers = items
        )

        val root = JSONObject().apply {
            put("identifier", pack.identifier)
            put("name", pack.name)
            put("publisher", pack.publisher)
            put("tray_image_file", pack.trayImageFile)
            put("image_data_version", pack.imageDataVersion)
            put("avoid_cache", true)
            put("animated_sticker_pack", false)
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
        return pack
    }

    fun loadPack(context: Context): StickerPackModel? {
        val metaFile = File(getPackDir(context), METADATA_FILE)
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
                stickers = items
            )
        } catch (e: Exception) {
            null
        }
    }

    fun getAssetFile(context: Context, fileName: String): File {
        return File(getPackDir(context), File(fileName).name)
    }

    private fun decodeBase64Payload(dataUrlOrRaw: String): ByteArray {
        val pureBase64 = if (dataUrlOrRaw.contains(",")) {
            dataUrlOrRaw.substringAfter(",")
        } else {
            dataUrlOrRaw
        }
        return Base64.decode(pureBase64, Base64.DEFAULT)
    }
}
