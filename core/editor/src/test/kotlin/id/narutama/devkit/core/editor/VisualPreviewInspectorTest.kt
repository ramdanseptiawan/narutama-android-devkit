package id.narutama.devkit.core.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class VisualPreviewInspectorTest {

    @Test
    fun detectsAndParsesVectorDrawableXml() {
        val xml = """
            <vector xmlns:android="http://schemas.android.com/apk/res/android"
                android:width="24dp"
                android:height="24dp"
                android:viewportWidth="24"
                android:viewportHeight="24">
                <path
                    android:fillColor="#38BDF8"
                    android:pathData="M2,2 L22,2 L22,22 Z" />
            </vector>
        """.trimIndent()

        assertEquals(
            VisualPreviewKind.VECTOR_DRAWABLE,
            VisualPreviewKind.detect("app/src/main/res/drawable/ic_spark.xml", xml)
        )
        val parsed = VisualPreviewParsers.parseVectorDrawable(xml)
        assertNotNull(parsed)
        assertEquals(24f, parsed!!.viewportWidth, 0.01f)
        assertEquals(1, parsed.paths.size)
        assertEquals(0xFF38BDF8L, parsed.paths.first().fillColorArgb)
    }

    @Test
    fun parsesXmlLayoutHierarchyAndComposePreviews() {
        val layout = """
            <LinearLayout android:orientation="vertical">
                <TextView android:id="@+id/title" android:text="Hello" />
                <Button android:id="@+id/btnRun" android:text="Run" />
            </LinearLayout>
        """.trimIndent()
        val nodes = VisualPreviewParsers.parseXmlLayoutHierarchy(layout)
        assertEquals(3, nodes.size)
        assertEquals("LinearLayout", nodes[0].tag)
        assertEquals(0, nodes[0].depth)
        assertEquals("title", nodes[1].id)
        assertEquals(1, nodes[1].depth)

        val kt = """
            @Preview(name = "Phone Light", showBackground = true)
            @Composable
            fun HomeCardPreview() {}
        """.trimIndent()
        assertEquals(VisualPreviewKind.COMPOSE_PREVIEW, VisualPreviewKind.detect("app/src/main/Home.kt", kt))
        val previews = VisualPreviewParsers.parseComposePreviews(kt)
        assertEquals(1, previews.size)
        assertEquals("Phone Light", previews.first().previewName)
        assertEquals("HomeCardPreview", previews.first().functionName)
    }
}
