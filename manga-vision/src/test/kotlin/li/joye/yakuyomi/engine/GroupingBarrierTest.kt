package li.joye.yakuyomi.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class GroupingBarrierTest {

    private fun verticalLine(text: String, left: Float, top: Float, right: Float, bottom: Float): TextLine =
        TextLine(
            quad = listOf(Pt(left, top), Pt(right, top), Pt(right, bottom), Pt(left, bottom)),
            score = 0.9f,
        ).apply { this.text = text }

    @Test
    fun adjacentColumnsMergeByDefaultAndSplitWhenBarrierBlocksBridge() {
        val rightCol = verticalLine("瞬間", 100f, 50f, 128f, 220f)
        val leftCol = verticalLine("魔物", 70f, 52f, 96f, 222f)
        val lines = listOf(rightCol, leftCol)

        val defaultRegions = Grouping.group(lines)
        assertEquals(1, defaultRegions.size)
        assertEquals("瞬間魔物", defaultRegions[0].sourceText)

        val splitRegions = Grouping.group(lines) { _, _ -> false }
        assertEquals(2, splitRegions.size)
        assertEquals(setOf("瞬間", "魔物"), splitRegions.map { it.sourceText }.toSet())
    }
}
