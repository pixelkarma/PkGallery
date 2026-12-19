package com.pixelkarma.pkgallery

import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Node
import org.w3c.dom.NodeList
import org.xml.sax.InputSource

class EditRecipeTest {
    @Test fun replacingThenClearingWorksWithAndroidStyleSnapshotNodeLists() {
        val document = parse("""
            <rdf:RDF xmlns:rdf="$RDF" xmlns:pkgallery="$GALLERY" xmlns:camera="$CAMERA">
                <rdf:Description rdf:about="">
                    <camera:Recipe>Camera capture settings</camera:Recipe>
                    <pkgallery:Recipe>First gallery edit</pkgallery:Recipe>
                    <pkgallery:Recipe>Duplicate gallery edit</pkgallery:Recipe>
                </rdf:Description>
            </rdf:RDF>
        """.trimIndent())
        val snapshotDocument = object : Document by document {
            override fun getElementsByTagNameNS(namespaceURI: String?, localName: String?): NodeList {
                val live = document.getElementsByTagNameNS(namespaceURI, localName)
                val snapshot = List(live.length) { live.item(it) }
                return object : NodeList {
                    override fun item(index: Int): Node? = snapshot.getOrNull(index)
                    override fun getLength(): Int = snapshot.size
                }
            }
        }

        updateXmpRecipe(snapshotDocument, "Second gallery edit")
        val updated = document.getElementsByTagNameNS(GALLERY, "Recipe")
        assertEquals(1, updated.length)
        assertEquals("Second gallery edit", updated.item(0).textContent)

        updateXmpRecipe(snapshotDocument, null)
        assertEquals(0, document.getElementsByTagNameNS(GALLERY, "Recipe").length)
        assertEquals("Camera capture settings", document.getElementsByTagNameNS(CAMERA, "Recipe").item(0).textContent)
    }

    @Test fun newRecipeHasAReadableNamespaceAndCanBeCleared() {
        val first = writeXmpRecipe(null, """{"filter":"VIVID"}""")
        assertEquals("""{"filter":"VIVID"}""", parse(first).getElementsByTagNameNS(GALLERY, "Recipe").item(0).textContent)

        val reset = writeXmpRecipe(first, null)
        assertEquals(0, parse(reset).getElementsByTagNameNS(GALLERY, "Recipe").length)
    }

    private fun parse(xml: String): Document = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(InputSource(StringReader(xml)))

    private companion object {
        const val RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
        const val GALLERY = "https://pixelkarma.com/ns/pkgallery/1.0/"
        const val CAMERA = "urn:example:camera"
    }
}
