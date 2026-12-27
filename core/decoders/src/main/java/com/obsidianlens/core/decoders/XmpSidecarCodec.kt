package com.obsidianlens.core.decoders

import android.content.Context
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * XMP / Dublin Core sidecar & embedded-packet codec interoperable with
 * Aves, digiKam, and XnView.
 *
 * Writes & parses:
 * - `dc:subject` (Dublin Core flat bag)
 * - `lr:hierarchicalSubject` (Adobe Lightroom / Aves / XnView hierarchical tags)
 * - `digiKam:TagsList` (digiKam tag tree compatibility)
 */
object XmpSidecarCodec {

    private const val SIDECAR_DIR_NAME = "xmp_sidecars"

    fun sidecarFileNameFor(mediaFileName: String): String {
        val base = mediaFileName.substringBeforeLast('.').ifBlank { mediaFileName }
        return "$base.xmp"
    }

    fun serializeSidecarXml(
        tags: List<String>,
        rating: Int = 0,
        sourceFileName: String? = null,
    ): String {
        val normalized = tags
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        return buildString {
            appendLine("""<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>""")
            appendLine("""<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Obsidian Lens XMP Codec 1.0">""")
            appendLine("""  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">""")
            append("""    <rdf:Description rdf:about="${escapeXml(sourceFileName.orEmpty())}" """)
            append("""xmlns:dc="http://purl.org/dc/elements/1.1/" """)
            append("""xmlns:lr="http://ns.adobe.com/lightroom/1.0/" """)
            append("""xmlns:digiKam="http://www.digikam.org/ns/1.0/" """)
            append("""xmlns:xmp="http://ns.adobe.com/xap/1.0/">""")
            appendLine()

            if (rating > 0) {
                appendLine("""      <xmp:Rating>${rating.coerceIn(1, 5)}</xmp:Rating>""")
            }

            if (normalized.isNotEmpty()) {
                appendLine("      <dc:subject>")
                appendLine("        <rdf:Bag>")
                normalized.forEach { tag ->
                    val flat = tag.substringAfterLast('|').substringAfterLast('/')
                    appendLine("          <rdf:li>${escapeXml(flat)}</rdf:li>")
                }
                appendLine("        </rdf:Bag>")
                appendLine("      </dc:subject>")

                appendLine("      <lr:hierarchicalSubject>")
                appendLine("        <rdf:Bag>")
                normalized.forEach { tag ->
                    val lrTag = tag.replace('/', '|')
                    appendLine("          <rdf:li>${escapeXml(lrTag)}</rdf:li>")
                }
                appendLine("        </rdf:Bag>")
                appendLine("      </lr:hierarchicalSubject>")

                appendLine("      <digiKam:TagsList>")
                appendLine("        <rdf:Seq>")
                normalized.forEach { tag ->
                    val dkTag = tag.replace('|', '/')
                    appendLine("          <rdf:li>${escapeXml(dkTag)}</rdf:li>")
                }
                appendLine("        </rdf:Seq>")
                appendLine("      </digiKam:TagsList>")
            }

            appendLine("    </rdf:Description>")
            appendLine("  </rdf:RDF>")
            appendLine("</x:xmpmeta>")
            append("""<?xpacket end="w"?>""")
        }
    }

    /**
     * Extracts tags from `dc:subject`, `lr:hierarchicalSubject`, or `digiKam:TagsList`
     * blocks inside an `.xmp` sidecar or embedded XMP packet.
     */
    fun parseTagsFromXml(xml: String): List<String> {
        if (xml.isBlank()) return emptyList()
        val results = linkedSetOf<String>()

        val blockRegexes = listOf(
            Regex("""<dc:subject[^>]*>(.*?)</dc:subject>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)),
            Regex("""<lr:hierarchicalSubject[^>]*>(.*?)</lr:hierarchicalSubject>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)),
            Regex("""<digiKam:TagsList[^>]*>(.*?)</digiKam:TagsList>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)),
        )
        val liRegex = Regex("""<rdf:li[^>]*>(.*?)</rdf:li>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

        for (blockRegex in blockRegexes) {
            blockRegex.findAll(xml).forEach { blockMatch ->
                val blockBody = blockMatch.groupValues[1]
                liRegex.findAll(blockBody).forEach { liMatch ->
                    val decoded = unescapeXml(liMatch.groupValues[1]).trim()
                    if (decoded.isNotEmpty()) {
                        val leaf = decoded.substringAfterLast('|').substringAfterLast('/').trim()
                        if (leaf.isNotEmpty()) {
                            results.add(leaf)
                        }
                    }
                }
            }
        }
        return results.toList()
    }

    suspend fun writeSidecar(
        context: Context,
        mediaId: String,
        mediaFileName: String,
        tags: List<String>,
        rating: Int = 0,
        contentUri: Uri? = null,
    ): SidecarWriteResult = withContext(Dispatchers.IO) {
        val xml = serializeSidecarXml(tags = tags, rating = rating, sourceFileName = mediaFileName)
        val dir = File(context.filesDir, SIDECAR_DIR_NAME).apply { mkdirs() }
        val safeKey = mediaId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val sidecarFile = File(dir, "${safeKey}_${sidecarFileNameFor(mediaFileName)}")
        sidecarFile.writeText(xml, Charsets.UTF_8)

        // Best-effort embedded XMP write via ExifInterface when writable media URI is available
        var embeddedUpdated = false
        if (contentUri != null) {
            embeddedUpdated = runCatching {
                context.contentResolver.openFileDescriptor(contentUri, "rw")?.use { pfd ->
                    val exif = ExifInterface(pfd.fileDescriptor)
                    exif.setAttribute(ExifInterface.TAG_XMP, xml)
                    exif.saveAttributes()
                    true
                } ?: false
            }.getOrDefault(false)
        }

        SidecarWriteResult(
            sidecarFile = sidecarFile,
            xmlPreview = xml,
            embeddedXmpUpdated = embeddedUpdated,
        )
    }

    suspend fun readSidecarXml(
        context: Context,
        mediaId: String,
        mediaFileName: String,
    ): String? = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, SIDECAR_DIR_NAME)
        val safeKey = mediaId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val file = File(dir, "${safeKey}_${sidecarFileNameFor(mediaFileName)}")
        if (file.exists()) file.readText(Charsets.UTF_8) else null
    }

    private fun escapeXml(input: String): String = input
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun unescapeXml(input: String): String = input
        .replace("&apos;", "'")
        .replace("&quot;", "\"")
        .replace("&gt;", ">")
        .replace("&lt;", "<")
        .replace("&amp;", "&")
}

data class SidecarWriteResult(
    val sidecarFile: File,
    val xmlPreview: String,
    val embeddedXmpUpdated: Boolean,
)
