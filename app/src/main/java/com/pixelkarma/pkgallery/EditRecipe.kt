package com.pixelkarma.pkgallery

import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.io.StringWriter
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

private const val RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
private const val GALLERY = "https://pixelkarma.com/ns/pkgallery/1.0/"

private fun Crop.json() = JSONObject().put("ratio", ratio.toDouble()).put("degrees", degrees.toDouble())
        .put("zoom", zoom.toDouble()).put("x", x.toDouble()).put("y", y.toDouble())

private fun JSONObject.readCrop() = Crop(bounded("ratio", 0.0, 100.0, 0.0).let { if (it < .01f) 0f else it },
    bounded("degrees", -180.0, 180.0, 0.0), bounded("zoom", 1.0, MAX_FRAME_ZOOM.toDouble(), 1.0),
    bounded("x", -1024.0, 1024.0, 0.0), bounded("y", -1024.0, 1024.0, 0.0))

internal fun Edit.encode(): String = JSONObject()
    .put("version", if (rawSource) 2 else 1)
    .put("filter", filter)
    .put("crop", crop.json())
    .apply {
        if (slices.isNotEmpty()) put("slices", JSONArray().apply {
            slices.forEach { slice ->
                put(JSONObject().put("crop", slice.crop.json()).put("horizontal", slice.horizontal)
                    .put("start", slice.start.toDouble()).put("end", slice.end.toDouble()))
            }
        })
    }
    .put("adjustments", JSONObject().apply { values.forEach { (k, v) -> put(k.name, v) } })
    .toString()

internal fun decodeEdit(text: String?): Edit? {
    if (text == null) return null
    return runCatching {
        val json = JSONObject(text)
        val version = json.optInt("version")
        if (version !in 1..2) return null
        val crop = json.getJSONObject("crop")
        val values = json.getJSONObject("adjustments")
        Edit(
            filter = json.optString("filter", "ORIGINAL"),
            crop = crop.readCrop(),
            slices = json.optJSONArray("slices")?.let { array ->
                List(array.length()) { index ->
                    val item = array.getJSONObject(index)
                    Slice(item.getJSONObject("crop").readCrop(), item.getBoolean("horizontal"),
                        item.getDouble("start").toFloat(), item.getDouble("end").toFloat())
                }
            }.orEmpty(),
            values = Adjustment.entries.mapNotNull { item ->
                val value = values.optInt(item.name).coerceIn(if (item.singleDirection) 0 else -100, 100)
                if (value != 0) item to value else null
            }.toMap(),
            rawSource = version == 2,
        )
    }.getOrNull()
}

internal data class CameraRecipe(val filter: String, val ratio: Float, val zoom: Float) {
    fun rawEdit(portrait: Boolean): Edit = Edit(
        filter = filter,
        crop = Crop(ratio = if (portrait) 1f / ratio else ratio, zoom = zoom),
        rawSource = true,
    )
}

internal fun cameraRecipe(text: String?): CameraRecipe? = runCatching {
    val json = JSONObject(text ?: return null)
    if (json.optString("format") != "PkCamera edit" || json.optInt("version") !in 1..2) return null
    CameraRecipe(json.optJSONObject("filter")?.optString("name", "ORIGINAL") ?: "ORIGINAL",
        json.bounded("centerCropRatio", .25, 4.0, 1.0), json.bounded("zoom", 1.0, 8.0, 1.0))
}.getOrNull()

private fun JSONObject.bounded(key: String, min: Double, max: Double, default: Double): Float {
    val number = optDouble(key, default)
    return (if (number.isFinite()) number.coerceIn(min, max) else default).toFloat()
}

private fun parseXmp(text: String): org.w3c.dom.Document {
    require(!text.contains("<!DOCTYPE", ignoreCase = true)) { "Unsupported XMP document type" }
    val factory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        isExpandEntityReferences = false
    }
    return factory.newDocumentBuilder().parse(InputSource(StringReader(text)))
}

internal fun xmpEdit(xmp: String?): Edit? = runCatching {
    if (xmp == null) return null
    val elements = parseXmp(xmp).getElementsByTagNameNS(GALLERY, "Recipe")
    decodeEdit(elements.item(0)?.textContent)
}.getOrNull()

internal fun writeXmp(existing: String?, edit: Edit): String =
    writeXmpRecipe(existing, edit.takeUnless { it == Edit() }?.encode())

internal fun writeXmpRecipe(existing: String?, recipe: String?): String {
    val document = parseXmp(existing ?: """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="$RDF"/></x:xmpmeta>""")
    updateXmpRecipe(document, recipe)
    return StringWriter().also {
        TransformerFactory.newInstance().newTransformer().transform(DOMSource(document), StreamResult(it))
    }.toString()
}

internal fun updateXmpRecipe(document: Document, recipe: String?) {
    val previous = document.getElementsByTagNameNS(GALLERY, "Recipe")
    val keep = if (recipe != null && previous.length > 0) previous.item(0) else null
    val firstToRemove = if (keep == null) 0 else 1
    // Android's DOM can return a snapshot. Its length stays fixed after a node is removed.
    for (index in previous.length - 1 downTo firstToRemove) {
        val node = previous.item(index)
        node.parentNode.removeChild(node)
    }
    if (recipe == null) return
    if (keep != null) {
        keep.textContent = recipe
        return
    }
    val rdf = document.getElementsByTagNameNS(RDF, "RDF").item(0) as? Element
        ?: error("DNG contains unsupported XMP metadata")
    val description = document.createElementNS(RDF, "rdf:Description").apply {
        setAttributeNS(RDF, "rdf:about", "")
        setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:pkgallery", GALLERY)
    }
    description.appendChild(document.createElementNS(GALLERY, "pkgallery:Recipe").apply { textContent = recipe })
    rdf.appendChild(description)
}
