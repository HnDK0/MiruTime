package dev.mirutime.manga

import li.joye.yakuyomi.engine.Pt
import li.joye.yakuyomi.engine.TextLine
import li.joye.yakuyomi.engine.TextRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MangaPipelineFiltersTest {

    private fun line(text: String, left: Float, top: Float, right: Float, bottom: Float) = TextLine(
        quad = listOf(
            Pt(left, top),
            Pt(right, top),
            Pt(right, bottom),
            Pt(left, bottom),
        ),
        score = 0.9f,
    ).apply { this.text = text }

    @Test
    fun punctuationAndDigitsOnlyAreNotTranslatable() {
        assertFalse(MangaPipeline.hasTranslatableText("…"))
        assertFalse(MangaPipeline.hasTranslatableText("!!"))
        assertFalse(MangaPipeline.hasTranslatableText("!?…"))
        assertFalse(MangaPipeline.hasTranslatableText("   "))
        assertFalse(MangaPipeline.hasTranslatableText(""))
        assertFalse(MangaPipeline.hasTranslatableText("7"))
        assertFalse(MangaPipeline.hasTranslatableText("12"))
    }

    @Test
    fun sfxAndTextAreTranslatable() {
        assertTrue(MangaPipeline.hasTranslatableText("イッ"))
        assertTrue(MangaPipeline.hasTranslatableText("ごっ"))
        assertTrue(MangaPipeline.hasTranslatableText("ゴ"))
        assertTrue(MangaPipeline.hasTranslatableText("А?"))
    }

    @Test
    fun mixedLineKeepsRegion() {
        assertTrue(MangaPipeline.hasTranslatableText("…Да"))
    }

    @Test
    fun verticalSingleRegionPreservesRtlColumnOrderEvenWhenRightColumnStartsLower() {
        // Rightmost column starts at y=40, left column at y=10; must stay right-to-left.
        val rightCol = line("今日は", 100f, 40f, 120f, 160f)
        val midCol = line("いい", 70f, 20f, 90f, 140f)
        val leftCol = line("天気", 40f, 10f, 60f, 130f)
        val region = TextRegion(lines = listOf(rightCol, midCol, leftCol), direction = "v")
        val merged = MangaPipeline.MergedRegion(listOf(region))
        assertEquals("今日はいい天気", merged.sourceText)
    }

    @Test
    fun mergedVerticalRegionsKeepStackedOrderTopToBottom() {
        val topHalf = TextRegion(lines = listOf(line("上の", 100f, 10f, 120f, 80f)), direction = "v")
        // Minor X jitter (+2px) on lower half must NOT flip bottom before top.
        val bottomHalf = TextRegion(lines = listOf(line("続き", 102f, 90f, 122f, 160f)), direction = "v")
        val merged = MangaPipeline.MergedRegion(listOf(bottomHalf, topHalf))
        assertEquals("上の続き", merged.sourceText)
    }

    @Test
    fun readingOrderOrdersRtlJapaneseAndLtrWebtoon() {
        val boxes = listOf(
            MangaPipeline.Edges(50f, 50f, 150f, 200f),   // 0: top-left
            MangaPipeline.Edges(450f, 60f, 550f, 210f),  // 1: top-right
            MangaPipeline.Edges(100f, 400f, 200f, 550f), // 2: bottom
        )
        assertEquals(
            listOf(1, 0, 2),
            MangaPipeline.sortReadingOrderIndices(boxes, pageWidth = 800, pageHeight = 1200, sourceLang = "ja", majorityVertical = true),
        )
        assertEquals(
            listOf(0, 1, 2),
            MangaPipeline.sortReadingOrderIndices(boxes, pageWidth = 800, pageHeight = 2000, sourceLang = "ja", majorityVertical = true),
        )
        assertEquals(
            listOf(0, 1, 2),
            MangaPipeline.sortReadingOrderIndices(boxes, pageWidth = 800, pageHeight = 1200, sourceLang = "ko", majorityVertical = false),
        )
    }

    @Test
    fun staggeredXOverlapBoxesOrderTransitivelyWithoutThrowing() {
        // Staggered intervals (A overlaps B, B overlaps C, A does not overlap C) used to risk
        // comparator cycles in TimSort.
        val staggered = listOf(
            MangaPipeline.Edges(0f, 10f, 100f, 120f),
            MangaPipeline.Edges(40f, 50f, 140f, 160f),
            MangaPipeline.Edges(80f, 100f, 180f, 210f),
        )
        val ordered = MangaPipeline.sortReadingOrderIndices(
            staggered, pageWidth = 800, pageHeight = 1200, sourceLang = "ja", majorityVertical = true,
        )
        assertEquals(3, ordered.size)
        assertEquals(setOf(0, 1, 2), ordered.toSet())
    }

    @Test
    fun furiganaStripsArePartitionedAndAttachedWhileSmallDialogueRemains() {
        // 90ad5c0d: host column + right-side furigana + left-side katakana gloss + d25cff0d ruby + 0b9c4a1d ruby
        val host1 = line("俺様達がろくに", 820f, 120f, 860f, 380f) // w=40
        val ruby1 = line("おれさまたち", 864f, 127f, 878f, 201f)     // w=14 (right-side hiragana)
        val host2 = line("劣等種より", 760f, 120f, 795f, 350f)      // w=35
        val ruby2 = line("ヒューマン", 740f, 125f, 754f, 230f)      // w=14 (left-side katakana gloss)
        val host3 = line("一瞬で", 525f, 1020f, 560f, 1200f)        // w=35
        val ruby3 = line("いっしゅん", 561f, 1078f, 574f, 1124f)  // w=13
        val host4 = line("全員", 310f, 400f, 345f, 540f)            // w=35
        val ruby4 = line("ぜん", 349f, 405f, 362f, 448f)            // w=13
        val standaloneRuby = line("いま", 100f, 200f, 113f, 248f)   // 13x48 standalone thin kana
        // Real small dialogue bubbles must NOT be mistaken for furigana (shortSide > 2% or square):
        val smallA = line("あ", 274f, 619f, 304f, 653f)             // 30x34
        val smallU = line("う", 836f, 907f, 860f, 939f)             // 24x32
        val smallHora = line("ほら", 753f, 224f, 792f, 294f)        // 39x70

        val result = MangaPipeline.partitionFuriganaLines(
            listOf(host1, ruby1, host2, ruby2, host3, ruby3, host4, ruby4, standaloneRuby, smallA, smallU, smallHora),
            pageWidth = 960,
            sourceLang = "ja",
        )

        assertEquals(
            setOf(host1, host2, host3, host4, smallA, smallU, smallHora),
            result.mainLines.toSet(),
        )
        assertEquals(
            setOf(ruby1, ruby2, ruby3, ruby4, standaloneRuby),
            result.excludedLines.toSet(),
        )
        assertEquals(listOf(ruby1), result.hostAttachments[host1])
        assertEquals(listOf(ruby2), result.hostAttachments[host2])
        assertEquals(listOf(ruby3), result.hostAttachments[host3])
        assertEquals(listOf(ruby4), result.hostAttachments[host4])
        assertEquals(1, result.droppedStandaloneCount)
    }

    @Test
    fun giantSparseSfxDroppedWhileLargeShoutsWithPunctuationStay() {
        val pageWidth = 960
        // Real giant brush SFX cases from emulator-5554:
        assertTrue(MangaPipeline.isGiantSparseSfx("キアオ", 392f, pageWidth))
        assertTrue(MangaPipeline.isGiantSparseSfx("アン", 488f, pageWidth))
        assertTrue(MangaPipeline.isGiantSparseSfx("オ", 391f, pageWidth))
        assertTrue(MangaPipeline.isGiantSparseSfx("バ", 335f, pageWidth))
        assertTrue(MangaPipeline.isGiantSparseSfx("bo", 595f, pageWidth))
        assertTrue(MangaPipeline.isGiantSparseSfx("F", 440f, pageWidth))
        assertTrue(MangaPipeline.isGiantSparseSfx("Ot", 173f, pageWidth))
        assertTrue(MangaPipeline.isGiantSparseSfx("o6", 199f, pageWidth))
        assertTrue(MangaPipeline.isGiantSparseSfx("キ", 124f, pageWidth))
        assertTrue(MangaPipeline.isGiantSparseSfx("みっ", 130f, pageWidth))

        // Real dialogue shouts with exclamation/question marks must NEVER be dropped:
        assertFalse(MangaPipeline.isGiantSparseSfx("GET!", 357f, pageWidth))
        assertFalse(MangaPipeline.isGiantSparseSfx("WHAT?!", 110f, pageWidth))
        assertFalse(MangaPipeline.isGiantSparseSfx("やれ!", 183f, pageWidth))
        assertFalse(MangaPipeline.isGiantSparseSfx("よくやった", 40f, pageWidth))
    }

    @Test
    fun openArtShortSfxDroppedWhileClosedBubbleShortDialogueKept() {
        // Real 1-letter open/art noise from ff8a1464 / fb19e68f / d25cff0d / 90ad5c0d:
        for (sfx in listOf("と", "ん", "カ…", "さ", "し", "ロ", "E", "ふー…")) {
            assertTrue(
                "Expected 1-char open SFX '$sfx' to be dropped",
                MangaPipeline.isOpenArtSfxNoise(sfx, onArt = false, inClosedBubble = false),
            )
            assertTrue(
                "Expected 1-char onArt SFX '$sfx' to be dropped",
                MangaPipeline.isOpenArtSfxNoise(sfx, onArt = true, inClosedBubble = false),
            )
        }

        // 2-kana SFX on art (`onArt=true`) is dropped, while connected clean white dialogue (`ほら`) stays:
        for (artKana in listOf("とん", "ぷら")) {
            assertTrue(
                "Expected onArt 2-kana SFX '$artKana' to be dropped",
                MangaPipeline.isOpenArtSfxNoise(artKana, onArt = true, inClosedBubble = false, sourceLang = "ja"),
            )
        }
        assertFalse(
            "Connected clean white bubble 'ほら' must be preserved even if not closed",
            MangaPipeline.isOpenArtSfxNoise("ほら", onArt = false, inClosedBubble = false, sourceLang = "ja"),
        )

        // Stray short Latin tokens (e.g. "VE" from "LEVEL") in Japanese manga are dropped:
        assertTrue(MangaPipeline.isOpenArtSfxNoise("VE", onArt = false, inClosedBubble = false, sourceLang = "ja"))
        assertTrue(MangaPipeline.isOpenArtSfxNoise("VE", onArt = false, inClosedBubble = true, sourceLang = "ja"))
        assertFalse(MangaPipeline.isOpenArtSfxNoise("OK", onArt = false, inClosedBubble = true, sourceLang = "en"))

        // Real short dialogue inside closed speech bubbles must ALL stay:
        for (dialogue in listOf("あ", "う", "うあ", "なん", "ほら", "やれ!")) {
            assertFalse(
                "Expected closed-bubble dialogue '$dialogue' to be preserved",
                MangaPipeline.isOpenArtSfxNoise(dialogue, onArt = false, inClosedBubble = true, sourceLang = "ja"),
            )
        }
        // Punctuation shouts on art stay too:
        assertFalse(MangaPipeline.isOpenArtSfxNoise("ワン!", onArt = true, inClosedBubble = false, sourceLang = "ja"))
        assertFalse(MangaPipeline.isOpenArtSfxNoise("GET!", onArt = true, inClosedBubble = false, sourceLang = "en"))
    }

    @Test
    fun watermarksAndMultilineGiantSfxAreDroppedWhileRealTextStays() {
        assertTrue(MangaPipeline.isWatermarkNoise("ASURA.GG"))
        assertTrue(MangaPipeline.isWatermarkNoise("ASUR4.G"))
        assertTrue(MangaPipeline.isWatermarkNoise("ASURASCANS.COM"))
        assertTrue(MangaPipeline.isWatermarkNoise("kim_bald85"))
        assertFalse(MangaPipeline.isWatermarkNoise("Asura"))
        assertFalse(MangaPipeline.isWatermarkNoise("ASURA"))
        assertFalse(MangaPipeline.isWatermarkNoise("Help...me"))
        assertFalse(MangaPipeline.isWatermarkNoise("On...top"))
        assertFalse(MangaPipeline.isWatermarkNoise("To be continued"))
        assertFalse(MangaPipeline.isWatermarkNoise("Give me RP, then."))

        // Short UI tokens with digits in CJK manga ("LV 5", "HP 0") stay:
        assertFalse(MangaPipeline.isOpenArtSfxNoise("LV 5", onArt = false, inClosedBubble = true, sourceLang = "ja"))
        assertFalse(MangaPipeline.isOpenArtSfxNoise("HP 0", onArt = true, inClosedBubble = false, sourceLang = "ja"))

        // Multi-line / grouped giant SFX using effective short side:
        assertTrue(MangaPipeline.isGiantSparseSfx("ガガサ", 138f, 960))
        assertTrue(MangaPipeline.isGiantSparseSfx("ZO...", 96f, 800))
        // Normal multi-column Japanese dialogue (>3 letters) stays:
        assertFalse(MangaPipeline.isGiantSparseSfx("よくやった", 150f, 960))
    }

    @Test
    fun shouldMergeRegionsPreventsVerticalBubbleStackingAndAllowsSameBlockMerge() {
        // Two vertically stacked vertical bubbles with 60px gap & lh=28 (90ad5c0d b6 style): must NOT merge
        assertFalse(
            MangaPipeline.shouldMergeRegions(
                aBox = MangaPipeline.Edges(650f, 860f, 850f, 1060f),
                aLineHeight = 28f,
                aVertical = true,
                bBox = MangaPipeline.Edges(655f, 1120f, 845f, 1320f),
                bLineHeight = 28f,
                bVertical = true,
            ),
        )

        // Broken single vertical column (16px gap, lh=28, >60% X overlap): MUST merge
        assertTrue(
            MangaPipeline.shouldMergeRegions(
                aBox = MangaPipeline.Edges(100f, 100f, 130f, 220f),
                aLineHeight = 28f,
                aVertical = true,
                bBox = MangaPipeline.Edges(102f, 236f, 132f, 360f),
                bLineHeight = 28f,
                bVertical = true,
            ),
        )

        // Two horizontal English lines inside one bubble (18px gap, lh=24): MUST merge
        assertTrue(
            MangaPipeline.shouldMergeRegions(
                aBox = MangaPipeline.Edges(100f, 100f, 350f, 130f),
                aLineHeight = 24f,
                aVertical = false,
                bBox = MangaPipeline.Edges(110f, 148f, 340f, 178f),
                bLineHeight = 24f,
                bVertical = false,
            ),
        )
    }

    @Test
    fun hasDarkBarrierDetectsPanelAndBubbleOutlinesAndIgnoresDarkPanelsAndFurigana() {
        val w = 400
        val h = 400
        val whiteA = MangaPipeline.Edges(20f, 40f, 180f, 240f)
        val whiteB = MangaPipeline.Edges(200f, 40f, 360f, 240f)

        // 1. Clean white interior between columns -> NO barrier
        assertFalse(MangaPipeline.hasDarkBarrier(whiteA, whiteB, w, h) { _, _ -> 255 })

        // 2. Vertical 3px black panel border at x=190..192 -> BARRIER (d25cff0d b12)
        assertTrue(
            MangaPipeline.hasDarkBarrier(whiteA, whiteB, w, h) { x, _ ->
                if (x in 190..192) 0 else 255
            },
        )

        // 3. Horizontal black bubble outline at y=190..192 between vertically stacked boxes -> BARRIER
        val topBox = MangaPipeline.Edges(40f, 20f, 260f, 180f)
        val botBox = MangaPipeline.Edges(40f, 200f, 260f, 360f)
        assertTrue(
            MangaPipeline.hasDarkBarrier(topBox, botBox, w, h) { _, y ->
                if (y in 190..192) 0 else 255
            },
        )

        // 4. Tiny 12px furigana dot between columns -> NO barrier (< 24px run & < 75%)
        assertFalse(
            MangaPipeline.hasDarkBarrier(whiteA, whiteB, w, h) { x, y ->
                if (x in 188..193 && y in 90..101) 0 else 255
            },
        )

        // 5. Dark panel caption (90ad5c0d b5 white text on dark background lum=40) -> NO barrier
        assertFalse(MangaPipeline.hasDarkBarrier(whiteA, whiteB, w, h) { _, _ -> 40 })

        // 6. Bold white text inside one black speech bubble (40%+ interior pixels lum=255, exterior & 3px gap lum=0) -> NO barrier (merges!)
        val blackTop = MangaPipeline.Edges(40f, 30f, 360f, 70f)
        val blackBot = MangaPipeline.Edges(40f, 74f, 360f, 140f)
        assertFalse(
            MangaPipeline.hasDarkBarrier(blackTop, blackBot, w, h) { x, y ->
                val inBox = (x in 40..360 && y in 30..70) || (x in 40..360 && y in 74..140)
                if (inBox && (x % 2 == 0)) 255 else 0
            },
        )

        // 7. Two separate black speech bubbles divided by a 3px white gutter at y=71..73 -> BARRIER (splits!)
        assertTrue(
            MangaPipeline.hasDarkBarrier(blackTop, blackBot, w, h) { x, y ->
                when {
                    y in 71..73 -> 255
                    (x in 40..360 && (y in 30..70 || y in 74..140)) && (x % 2 == 0) -> 255
                    else -> 0
                }
            },
        )

        // 8. White bubble adjacent to black bubble (opposite background polarity) -> BARRIER (splits!)
        assertTrue(
            MangaPipeline.hasDarkBarrier(topBox, botBox, w, h) { _, y ->
                if (y <= 185) 255 else 0
            },
        )

        // 9. Tight white bubble line touching a black outer rim at top/left/right (border ring dark)
        // paired with a lower line inside the same white bubble across a white gap -> NO barrier (merges!)
        val tightTop = MangaPipeline.Edges(50f, 50f, 300f, 90f)
        val innerBot = MangaPipeline.Edges(50f, 95f, 300f, 140f)
        assertFalse(
            MangaPipeline.hasDarkBarrier(tightTop, innerBot, w, h) { x, y ->
                if (y < 49 || x < 49 || x > 301) 0 else 255
            },
        )
    }

    @Test
    fun furiganaPartitionRespectsBarrierAndResolvesHostEraseBox() {
        // Small thin kana line in a neighboring bubble separated by a black border must NOT attach as ruby.
        val host = line("俺様", 200f, 100f, 240f, 300f)
        val separatedSmallBubble = line("ほら", 160f, 110f, 178f, 180f) // w=18 (<=19.2 on 960), but has barrier!
        val realRuby = line("おれ", 242f, 110f, 255f, 180f)             // w=13, no barrier -> attached

        val res = MangaPipeline.partitionFuriganaLines(
            listOf(host, separatedSmallBubble, realRuby),
            pageWidth = 960,
            sourceLang = "ja",
        ) { a, b ->
            // Barrier between separatedSmallBubble (right<=178) and host (left=200)
            a.right < 190f && b.left >= 200f || b.right < 190f && a.left >= 200f
        }

        assertEquals(setOf(host, separatedSmallBubble), res.mainLines.toSet())
        assertEquals(listOf(realRuby), res.hostAttachments[host])

        val region = TextRegion(lines = listOf(host), direction = "v").apply {
            rubyLines = res.hostAttachments[host].orEmpty()
        }
        val eraseBox = MangaPipeline.regionEraseBox(region)
        assertEquals(255f, eraseBox.right, 0.01f)
    }

    @Test
    fun v19Catches21pxVerticalAnd31pxTitleFuriganaAndKeepsNormalDialogue() {
        val kanjiHost = line("各国", 300f, 100f, 340f, 300f)      // w=40
        val kakkokuRuby = line("かっこく", 344f, 110f, 365f, 240f) // w=21 (< 0.024 * 960 = 23.04), host=40 >= 1.45*21
        val normalBubble = line("ほらね", 100f, 100f, 122f, 260f)  // w=22, no larger host -> kept!

        val titleHost = line("王権者計画", 200f, 500f, 700f, 564f)         // horizontal h=64
        val titleRuby = line("うけんしゃけいかく", 220f, 462f, 337f, 493f) // horizontal h=31 (<= 33.6), host=64 >= 1.8*31

        val res = MangaPipeline.partitionFuriganaLines(
            listOf(kanjiHost, kakkokuRuby, normalBubble, titleHost, titleRuby),
            pageWidth = 960,
            sourceLang = "ja",
        )
        assertEquals(setOf(kanjiHost, normalBubble, titleHost), res.mainLines.toSet())
        assertEquals(listOf(kakkokuRuby), res.hostAttachments[kanjiHost])
        assertEquals(listOf(titleRuby), res.hostAttachments[titleHost])
    }

    @Test
    fun v19DropsDiacriticSpacedDiscordWatermarksAndKatakanaOrGiantSfx() {
        assertTrue(MangaPipeline.isWatermarkNoise("ÁSURA.GG"))
        assertTrue(MangaPipeline.isWatermarkNoise("ASURA GG"))
        assertTrue(MangaPipeline.isWatermarkNoise("asurg/discord"))
        assertFalse(MangaPipeline.isWatermarkNoise("Asura is here"))

        assertTrue(MangaPipeline.isGiantSparseSfx("ヒュオオ", 373f, 960))
        assertTrue(MangaPipeline.isGiantSparseSfx("ぐぐいいきい", 161f, 960))
        assertTrue(MangaPipeline.isGiantSparseSfx("おあああ", 184f, 960))
        assertTrue(MangaPipeline.isGiantSparseSfx("GOHE", 800f, 800))
        assertTrue(MangaPipeline.isGiantSparseSfx("THUD", 356f, 800))
        assertFalse(MangaPipeline.isGiantSparseSfx("FRONT.", 596f, 800))
        assertFalse(MangaPipeline.isGiantSparseSfx("RUN AWAY!", 435f, 800))

        // onArt=true brush katakana SFX >= 4.5% pageWidth dropped:
        assertTrue(MangaPipeline.isOpenArtSfxNoise("ポーンゴ", onArt = true, inClosedBubble = false, sourceLang = "ja", shortSidePx = 46f, pageWidth = 960))
        assertTrue(MangaPipeline.isOpenArtSfxNoise("スク…", onArt = true, inClosedBubble = false, sourceLang = "ja", shortSidePx = 72f, pageWidth = 960))
        assertTrue(MangaPipeline.isOpenArtSfxNoise("ガザタ", onArt = true, inClosedBubble = false, sourceLang = "ja", shortSidePx = 55f, pageWidth = 960))

        // Small UI/fantasy katakana on art (< 4.5%), shouts (!), and non-art katakana dialogue must stay:
        assertFalse(MangaPipeline.isOpenArtSfxNoise("パーウルトラレア", onArt = true, inClosedBubble = false, sourceLang = "ja", shortSidePx = 22f, pageWidth = 960))
        assertFalse(MangaPipeline.isOpenArtSfxNoise("レレベル", onArt = true, inClosedBubble = false, sourceLang = "ja", shortSidePx = 43f, pageWidth = 960))
        assertFalse(MangaPipeline.isOpenArtSfxNoise("ポーンゴ!", onArt = true, inClosedBubble = false, sourceLang = "ja", shortSidePx = 46f, pageWidth = 960))
        assertFalse(MangaPipeline.isOpenArtSfxNoise("ポーンゴ", onArt = false, inClosedBubble = true, sourceLang = "ja", shortSidePx = 46f, pageWidth = 960))
    }

    @Test
    fun v20KeepsHighResMangaWholeAndOverlapProportionalForWebtoons() {
        // 1600x2489 Baozi Manga page fits under 2.2 * 1600 = 3520 -> single tile!
        assertEquals(listOf(0 to 2489), MangaPipeline.tileRanges(1600, 2489))
        // 800x12880 webtoon tiles with proportional 280px overlap (0.35 * 800):
        val webtoonTiles = MangaPipeline.tileRanges(800, 12880)
        assertTrue(webtoonTiles.size >= 7)
        assertEquals(0 to 2000, webtoonTiles[0])
        assertEquals(1720 to 3720, webtoonTiles[1])
        // 1200x6000 wide webtoon uses 420px overlap (0.35 * 1200):
        val wideTiles = MangaPipeline.tileRanges(1200, 6000)
        assertEquals(0 to 2000, wideTiles[0])
        assertEquals(1580 to 3580, wideTiles[1])
    }

    @Test
    fun v20DropsJapaneseKanaSfxInChineseAndKoreanScansAndProtectsSameTileNeighbors() {
        assertTrue(MangaPipeline.isForeignScriptSfx("むきっ!", "zh"))
        assertTrue(MangaPipeline.isForeignScriptSfx("ぎゃはははは", "zh-Hans"))
        assertTrue(MangaPipeline.isForeignScriptSfx("だっはっはっおっはっ", "ko"))
        assertFalse(MangaPipeline.isForeignScriptSfx("想要我的财宝吗？", "zh"))
        assertFalse(MangaPipeline.isForeignScriptSfx("むきっ!", "ja"))

        // Same-tile overlapping neighbors (tileIndex=0) must NEVER drop each other, while
        // duplicate boxes across different tiles (tileIndex=0 vs 1) merge to the longer text:
        val sameTileA = MangaPipeline.TilePass(MangaPipeline.Edges(100f, 100f, 200f, 300f), "短", tileIndex = 0)
        val sameTileB = MangaPipeline.TilePass(MangaPipeline.Edges(110f, 100f, 210f, 300f), "相邻气泡", tileIndex = 0)
        val crossTileA = MangaPipeline.TilePass(MangaPipeline.Edges(300f, 1800f, 450f, 1980f), "一半", tileIndex = 0)
        val crossTileB = MangaPipeline.TilePass(MangaPipeline.Edges(300f, 1800f, 450f, 1980f), "完整句子在这里", tileIndex = 1)
        val kept = MangaPipeline.dedupeTilePasses(listOf(sameTileA, sameTileB, crossTileA, crossTileB))
        assertEquals(listOf(0, 1, 3), kept)
    }

    @Test
    fun v20CatchesVerticalFuriganaNextToGiantKanjiHostOnly() {
        val giantKanji = line("主に", 425f, 132f, 502f, 304f)   // w=77
        val largeRuby = line("あるじ", 486f, 147f, 515f, 209f) // w=29 (< 0.035*960=33.6), host=77 >= 1.8*29
        val normalA = line("友達", 100f, 100f, 136f, 260f)     // w=36
        val normalB = line("とも", 142f, 110f, 170f, 240f)     // w=28 (> 0.024*960), 36 < 1.8*28 -> kept!

        val res = MangaPipeline.partitionFuriganaLines(
            listOf(giantKanji, largeRuby, normalA, normalB),
            pageWidth = 960,
            sourceLang = "ja",
        )
        assertEquals(setOf(giantKanji, normalA, normalB), res.mainLines.toSet())
        assertEquals(listOf(largeRuby), res.hostAttachments[giantKanji])
    }

    @Test
    fun phase5GutterTileRangesCutsOnCleanGuttersWithZeroOverlap() {
        val tiles = MangaPipeline.gutterTileRanges(800, 6000) { y ->
            y in 1920..1960 || y in 4050..4100
        }
        assertEquals(3, tiles.size)
        assertEquals(0 to 1940, tiles[0])
        assertEquals(1940 to 4075, tiles[1])
        assertEquals(4075 to 6000, tiles[2])

        // Too-thin (< 16 px) noise band must be ignored in favor of overlap fallback:
        val fallback = MangaPipeline.gutterTileRanges(800, 6000) { y ->
            y in 1920..1925
        }
        assertEquals(0 to 2000, fallback[0])
        assertEquals(1720 to 3720, fallback[1])
    }

    @Test
    fun phase5ResolveRegionAnglePreservesConsistentTiltAndClampsJitter() {
        assertEquals(0f, MangaPipeline.resolveRegionAngle(emptyList()), 1e-4f)
        assertEquals(0f, MangaPipeline.resolveRegionAngle(listOf(Float.NaN)), 1e-4f)
        assertEquals(0f, MangaPipeline.resolveRegionAngle(listOf(5f)), 1e-4f)
        assertEquals(0f, MangaPipeline.resolveRegionAngle(listOf(60f)), 1e-4f)
        assertEquals(20f, MangaPipeline.resolveRegionAngle(listOf(18f, 22f)), 1e-4f)
        assertEquals(-22f, MangaPipeline.resolveRegionAngle(listOf(-22f)), 1e-4f)
        assertEquals(0f, MangaPipeline.resolveRegionAngle(listOf(20f, -15f)), 1e-4f)
        assertEquals(0f, MangaPipeline.resolveRegionAngle(listOf(0f, 18f)), 1e-4f)
        assertEquals(0f, MangaPipeline.resolveRegionAngle(listOf(44f, 44f, 48f)), 1e-4f)
    }
}
