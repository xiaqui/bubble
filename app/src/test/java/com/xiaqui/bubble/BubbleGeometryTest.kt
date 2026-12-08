package com.xiaqui.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleGeometryTest {
    @Test fun aShortImageTapCompletesExactlyOnce() {
        val gesture = ZoomImageGesture(8)
        gesture.down(10f, 30f)
        assertTrue(gesture.move(14f, 26f))
        assertEquals(ZoomImageGesture.Action.TAP, gesture.up(14f, 26f) { true })
        assertEquals(ZoomImageGesture.Action.NONE, gesture.up(14f, 26f) { true })
    }

    @Test fun verticalImageSwipesCommitAtUpAndNeverTapTheLastCandidate() {
        val gesture = ZoomImageGesture(8)
        for ((endY, expected) in listOf(10f to ZoomImageGesture.Action.SWIPE_UP,
            90f to ZoomImageGesture.Action.SWIPE_DOWN)) {
            gesture.down(50f, 50f)
            assertFalse(gesture.move(54f, endY))
            assertEquals(expected, gesture.up(54f, endY) { true })
            assertEquals(ZoomImageGesture.Action.NONE, gesture.up(54f, endY) { true })
        }
    }

    @Test fun horizontalDiagonalAndOutAndBackMotionDoNotTapOrSwipe() {
        val gesture = ZoomImageGesture(8)
        for ((endX, endY) in listOf(85f to 50f, 78f to 79f)) {
            gesture.down(50f, 50f)
            assertEquals(ZoomImageGesture.Action.NONE, gesture.up(endX, endY) { true })
        }
        gesture.down(50f, 50f)
        gesture.move(50f, 18f)
        assertEquals(ZoomImageGesture.Action.NONE, gesture.up(50f, 50f) { true })
    }

    @Test fun cancellationAndLostWindowValidityPreventGestureCompletion() {
        val gesture = ZoomImageGesture(8)
        val zoom = ZoomModeRevision()
        val token = zoom.enable()
        gesture.down(50f, 50f)
        gesture.move(50f, 20f)
        gesture.cancel() // CANCEL and either pointer-change event call the same gate.
        assertEquals(ZoomImageGesture.Action.NONE, gesture.up(50f, 8f) { true })

        gesture.down(50f, 50f)
        zoom.refresh()
        assertEquals(ZoomImageGesture.Action.NONE, gesture.up(50f, 10f) { zoom.accepts(token) })
        gesture.down(50f, 50f)
        zoom.disable()
        assertEquals(ZoomImageGesture.Action.NONE, gesture.up(50f, 50f) { zoom.active })
    }

    @Test fun letterboxClipsPaddingAndRestoresSourceCoordinates() {
        val mapping = Letterbox(200, 100, 100, 100)
        assertEquals(Box(0, 25, 100, 75), mapping.content)
        assertEquals(Box(0, 0, 200, 100), mapping.source(Box(-7, 0, 105, 77)))
        assertEquals(Box(40, 10, 80, 50), mapping.source(Box(20, 30, 40, 50)))
        assertNull(mapping.source(Box(0, 0, 100, 25)))
    }

    @Test fun extractsOnlyConfidentSeparatePartsAndPreservesMaskShape() {
        val mapping = Letterbox(120, 80, 120, 80)
        val bubbles = extractMasks(120, 80, mapping) { x, y, _ ->
            when {
                x in 10 until 32 && y in 10 until 32 && !(x >= 22 && y >= 22) -> 5f
                x in 52 until 76 && y in 10 until 32 -> 5f
                x in 80 until 102 && y in 20 until 40 -> .1f
                else -> -5f
            }
        }
        assertEquals(setOf(Box(10, 10, 32, 32), Box(52, 10, 76, 32)), bubbles.map { it.bounds }.toSet())
        val first = bubbles.first { it.bounds.left == 10 }
        assertTrue(first.mask.any { it.contains(18, 24) })
        assertFalse(first.mask.any { it.contains(28, 24) })
    }

    @Test fun enclosedHolesAreRestoredWhileOpenNotchesStayTransparent() {
        val mapping = Letterbox(120, 100, 120, 100)
        val hole = Box(32, 32, 38, 38)
        val notch = Box(10, 42, 24, 54)
        val largeOpening = Box(48, 32, 70, 56)
        val bounds = Box(10, 16, 88, 78)
        val bubble = extractMasks(120, 100, mapping) { x, y, _ ->
            if (bounds.contains(x, y) && !hole.contains(x, y) && !notch.contains(x, y) &&
                !largeOpening.contains(x, y)) 10f else -10f
        }.single()

        // BubbleImage draws original page pixels where these runs intersect the clip.
        assertTrue(bubble.mask.any { it.contains(34, 34) })
        assertFalse(bubble.mask.any { it.contains(18, 48) })
        assertTrue(bubble.mask.any { it.contains(62, 40) })
        assertEquals(bounds, bubble.bounds)
    }

    @Test fun aHoleConnectedToTheContourOnlyDiagonallyStaysTransparent() {
        val bounds = Box(10, 16, 88, 78)
        val pocket = Box(16, 22, 20, 26)
        val mapping = Letterbox(120, 100, 120, 100)
        val bubble = extractMasks(120, 100, mapping) { x, y, _ ->
            val diagonal = x in 10..14 && y == x + 6
            if (bounds.contains(x, y) && !diagonal && !pocket.contains(x, y)) 10f else -10f
        }.single()
        assertFalse(bubble.mask.any { it.contains(18, 24) })
        assertTrue(bubble.mask.any { it.contains(20, 24) })
    }

    @Test fun enclosedReleaseButtonAreaStaysOutsideTheMask() {
        val excluded = Box(50, 46, 56, 52)
        val mapping = Letterbox(120, 100, 120, 100)
        val bubble = extractMasks(120, 100, mapping, excluded) { x, y, _ ->
            if (x in 20 until 88 && y in 16 until 78) 10f else -10f
        }.single()
        assertTrue(bubble.mask.none { it.intersect(excluded) != null })
        assertTrue(bubble.mask.any { it.contains(49, 49) })
    }

    @Test fun rightToLeftWithinRowsAndSelectionEndsAfterLastBubble() {
        val upperLeft = Bubble(Box(10, 20, 40, 70))
        val upperRight = Bubble(Box(60, 24, 90, 68))
        val lowerRight = Bubble(Box(70, 90, 95, 120))
        val order = readingOrder(listOf(lowerRight, upperLeft, upperRight))
        assertEquals(listOf(upperRight, upperLeft, lowerRight), order)
        val selection = BubbleSelection(order)
        assertFalse(selection.hasPrevious)
        selection.previous()
        assertEquals(upperRight, selection.current)
        assertTrue(selection.next())
        assertEquals(upperLeft, selection.current)
        selection.previous()
        assertEquals(upperRight, selection.current)
        assertTrue(selection.next())
        assertTrue(selection.next())
        assertFalse(selection.next())
        assertEquals(lowerRight, selection.current)
        assertTrue(selection.select(0))
        assertEquals(upperRight, selection.current)
        assertFalse(selection.select(0))
        assertFalse(selection.select(99))
    }

    @Test fun controlsOffUsesNoFooterOrMinimumControlWidth() {
        val source = Box(180, 80, 220, 220)
        val placement = zoomPlacement(source, Box(0, 0, 400, 600), 0, 0, 3f)
        assertEquals(placement.imageBounds, placement.window)
        assertEquals(0, placement.controls.height)
        assertEquals(placement.imageBounds.width, placement.controls.width)
    }

    @Test fun transparentInputTargetsAreNotMaskedFromPageSignatures() {
        val zoom = Box(10, 20, 90, 140)
        val selector = Box(120, 160, 180, 240)
        val watcher = Box(0, 0, 1, 1)
        assertEquals(listOf(zoom), renderedOverlayBounds(listOf(
            zoom to true, selector to false, watcher to false
        )))
    }

    @Test fun releaseButtonAvoidanceMovesZoomWithoutLeavingTheViewport() {
        val view = Box(0, 0, 400, 600)
        val blocker = Box(336, 536, 392, 592)
        val source = Box(350, 500, 390, 570)
        val original = zoomPlacement(source, view, 0, 0, 1.75f)
        val moved = checkNotNull(zoomPlacementAvoiding(source, view, 0, 0, 1.75f, blocker))
        assertNull(moved.window.intersect(blocker))
        assertEquals(moved.window, moved.window.intersect(view))
        assertEquals(original.scale, moved.scale, 0f)

        val full = checkNotNull(zoomPlacementAvoiding(view, view, 0, 0, 3f, blocker))
        assertNull(full.window.intersect(blocker))
        assertEquals(full.window, full.window.intersect(view))
    }

    @Test fun rightEdgeReleaseButtonAvoidanceKeepsOriginalTextCovered() {
        val view = Box(0, 0, 400, 600)
        val source = Box(330, 380, 398, 520)
        val blocker = Box(336, 536, 392, 592)
        val placement = checkNotNull(zoomPlacementAvoiding(source, view, 0, 0, 1.75f, blocker))

        assertEquals(ImageRect(281f, 290.5f, 400f, 535.5f), placement.image)
        assertEquals(source, placement.imageBounds.intersect(source))
        assertNull(placement.window.intersect(blocker))
    }

    @Test fun buttonAvoidancePreservesUnaffectedPositionsAcrossEdgesScalesAndControlSettings() {
        val view = Box(0, 0, 400, 600)
        val blocker = Box(336, 536, 392, 592)
        val sources = listOf(Box(330, 100, 398, 152), Box(0, 390, 54, 464),
            Box(178, 0, 224, 68), Box(160, 543, 228, 600))
        for (source in sources) {
            for (scale in listOf(1f, 1.75f, 3f)) {
                for (footer in listOf(0, 48)) {
                    val controls = if (footer == 0) 0 else 156
                    val base = zoomPlacement(source, view, footer, controls, scale)
                    assertNull(base.window.intersect(blocker))
                    assertEquals(base, zoomPlacementAvoiding(source, view, footer, controls, scale, blocker))
                    assertEquals(source.intersect(view.copy(bottom = view.bottom - footer)),
                        base.imageBounds.intersect(source))
                    assertEquals(footer, base.controls.height)
                }
            }
        }
    }

    @Test fun fullerCoverageWinsEvenWhenTheOtherDisplacementIsShorter() {
        val view = Box(0, 0, 400, 600)
        val source = Box(170, 140, 230, 260)
        val button = Box(225, 265, 281, 321)
        val base = zoomPlacement(source, view, 0, 0, 1.75f)
        val placement = zoomPlacementAvoiding(source, view, 0, 0, 1.75f, button)

        assertEquals(base.moved(0, -40), placement)
        assertEquals(source, placement?.imageBounds?.intersect(source))
    }

    @Test fun equallyCoveringPlacementsUseTheShortestMove() {
        val view = Box(0, 0, 400, 600)
        val source = Box(180, 180, 220, 220)
        val base = zoomPlacement(source, view, 0, 0, 2f)
        val button = Box(base.window.right - 12, base.window.bottom - 18,
            base.window.right + 44, base.window.bottom + 38)
        val left = checkNotNull(zoomPlacementAvoiding(source, view, 0, 0, 2f, button))
        assertEquals(base.moved(-12, 0), left)
        assertEquals(source, left.imageBounds.intersect(source))
        assertNull(left.window.intersect(button))
    }

    @Test fun wideControlsCanMoveSidewaysWithoutMovingTheImage() {
        val view = Box(0, 0, 400, 600)
        val source = Box(283, 448, 327, 530)
        val button = Box(336, 536, 392, 592)
        val placement = checkNotNull(zoomPlacementAvoiding(source, view, 48, 156, 1f, button))
        assertEquals(source, placement.imageBounds)
        assertEquals(Box(180, 530, 336, 578), placement.controls)
        assertNull(placement.window.intersect(button))
    }

    @Test fun zoomDoesNotClaimReleaseButtonSpaceWhenNoWindowCanFit() {
        val view = Box(0, 0, 48, 48)
        assertNull(zoomPlacementAvoiding(Box(0, 0, 16, 16), view, 24, 48, 3f, view))
    }

    @Test fun smallerOverlappingBubblesReceiveTouchPriority() {
        val large = Bubble(Box(0, 0, 100, 100))
        val smallLater = Bubble(Box(20, 20, 60, 60))
        val smallEarlier = Bubble(Box(30, 30, 70, 70))
        assertEquals(listOf(0, 2, 1), bubbleTouchOrder(listOf(large, smallLater, smallEarlier)))
        assertTrue(isTapMovement(5f, -6f, 8))
        assertFalse(isTapMovement(9f, 0f, 8))
        assertFalse(isTapMovement(0f, -9f, 8))
    }

    @Test fun selectorTargetIsSplitAroundThePersistentReleaseButton() {
        val source = Box(250, 480, 400, 600)
        val button = Box(336, 536, 392, 592)
        val regions = excluding(source, button)

        assertTrue(regions.isNotEmpty())
        assertTrue(regions.all { it.intersect(button) == null })
        assertEquals(source.width * source.height - button.width * button.height,
            regions.sumOf { it.width * it.height })
        assertEquals(listOf(source), excluding(source, null))
        assertEquals(listOf(source), excluding(source, Box(0, 0, 10, 10)))
    }

    @Test fun selectorTapGateRejectsDragCancelAndMultiplePointers() {
        val tap = TapGestureGate(8)
        tap.down(10f, 20f)
        assertTrue(tap.up(15f, 26f))

        tap.down(10f, 20f)
        assertFalse(tap.move(19f, 20f))
        assertFalse(tap.up(10f, 20f))

        tap.down(10f, 20f)
        tap.pointerChanged()
        assertFalse(tap.up(10f, 20f))

        tap.down(10f, 20f)
        tap.cancel()
        assertFalse(tap.up(10f, 20f))
    }

    @Test fun zoomModeRejectsResultsAfterReleaseOrRestart() {
        val mode = ZoomModeRevision()
        val first = mode.enable()
        assertTrue(mode.accepts(first))
        val refresh = mode.refresh()
        assertFalse(mode.accepts(first))
        assertTrue(mode.accepts(refresh))
        mode.disable()
        assertFalse(mode.accepts(refresh))
        val restarted = mode.enable()
        assertTrue(mode.accepts(restarted))
        assertFalse(mode.accepts(refresh))
    }

    @Test fun pageChangeMasksSeparateOverlayWindowsWithoutMaskingTheGap() {
        val original = PageSignature.sample(300, 400) { _, _ -> 0xffeeeeee.toInt() }
        val overlays = listOf(Box(0, 0, 70, 80), Box(230, 320, 300, 400))
        val onlyOverlays = PageSignature.sample(300, 400) { x, y ->
            if (overlays.any { it.contains(x, y) }) 0xff222222.toInt() else 0xffeeeeee.toInt()
        }
        val changedGap = PageSignature.sample(300, 400) { x, y ->
            if (x in 100 until 200 && y in 120 until 280) 0xff222222.toInt() else 0xffeeeeee.toInt()
        }
        assertTrue(original.matches(onlyOverlays, overlays))
        assertFalse(original.matches(changedGap, overlays))
    }

    @Test fun persistentButtonMasksEachFrameWithoutHidingChangesBetweenPositions() {
        val previous = Box(230, 320, 285, 380)
        val moved = Box(230, 225, 285, 285)
        val paper = 0xffeeeeee.toInt()
        val mark = 0xffcccccc.toInt()
        val original = PageSignature.sample(300, 400, previous) { _, _ -> paper }
        val overlaid = PageSignature.sample(300, 400, moved) { x, y ->
            if (previous.contains(x, y) || moved.contains(x, y)) mark else paper
        }
        val changed = PageSignature.sample(300, 400, moved) { x, y ->
            if (x in 245..275 && y in 287..317) mark else paper
        }
        assertTrue(original.matchesForTurn(overlaid))
        assertTrue(original.matches(changed))
        assertFalse(original.matchesForTurn(changed))
    }

    @Test fun coveredSamplesCannotMakeABlackFrameReadableOrMatchWithoutSharedSamples() {
        val button = Box(210, 230, 300, 400)
        val black = PageSignature.sample(300, 400, button) { x, y ->
            if (button.contains(x, y)) -1 else 0xff000000.toInt()
        }
        val left = PageSignature.sample(300, 400, Box(0, 0, 150, 400)) { _, _ -> -1 }
        val right = PageSignature.sample(300, 400, Box(150, 0, 300, 400)) { _, _ -> -1 }
        assertTrue(black.isBlack)
        assertFalse(left.matchesForTurn(black))
        assertEquals(PageMatch.UNAVAILABLE, left.compare(right))
        assertEquals(PageMatch.UNAVAILABLE, left.compare(right, strict = true))
    }

    @Test fun aBrightZoomWindowCannotKeepAnOtherwiseBlackPageReadable() {
        val button = Box(230, 320, 300, 400)
        val zoom = Box(40, 100, 160, 240)
        val frame = PageSignature.sample(300, 400, button) { x, y ->
            if (zoom.contains(x, y)) -1 else 0xff000000.toInt()
        }
        assertFalse(frame.isBlack)
        assertTrue(frame.isBlackOutside(listOf(zoom)))
        assertFalse(frame.isBlackOutside(listOf(Box(0, 0, 32, 32))))
    }

    @Test fun strictMatchRejectsTwoFramesWhoseSharedVisibleAreaIsBlack() {
        val first = Box(0, 105, 90, 290)
        val second = Box(210, 105, 300, 290)
        fun frame(mask: Box, lit: Box) = PageSignature.sample(300, 400, mask) { x, y ->
            if (lit.contains(x, y)) -1 else 0xff000000.toInt()
        }
        val a = frame(first, second)
        val b = frame(second, first)
        assertFalse(a.isBlack)
        assertFalse(b.isBlack)
        assertEquals(PageMatch.UNAVAILABLE, a.compare(b, strict = true))
    }

    @Test fun recognitionExcludesButtonForegroundWithoutDiscardingAnAdjacentBubble() {
        val button = Box(70, 44, 108, 78)
        val beside = Box(50, 48, 70, 70)
        val mapping = Letterbox(120, 80, 120, 80)
        val bubbles = extractMasks(120, 80, mapping, button) { x, y, _ ->
            if (button.contains(x, y) || beside.contains(x, y)) 10f else -10f
        }
        assertEquals(listOf(beside), bubbles.map { it.bounds })
        assertTrue(bubbles.single().mask.none { it.intersect(button) != null })
    }

    @Test fun zoomFitsEvenIfBubbleIsAtScreenEdgeOrWiderThanUsableArea() {
        val screen = Box(12, 24, 330, 480)
        val edge = zoomPlacement(Box(280, 396, 338, 471), screen, 48, 156).window
        assertEquals(edge, edge.intersect(screen))
        assertEquals(156, edge.width)
        assertEquals(480, edge.bottom)
        val wide = zoomPlacement(Box(0, 15, 350, 478), screen, 48, 156).window
        assertEquals(wide, wide.intersect(screen))
    }

    @Test fun pageChangeIgnoresOverlayAndRejectsBlackCapture() {
        val covered = Box(0, 0, 100, 150)
        val original = PageSignature.sample(200, 300) { _, _ -> 0xffeeeeee.toInt() }
        val overlay = PageSignature.sample(200, 300) { x, y ->
            if (covered.contains(x, y)) 0xff181818.toInt() else 0xffeeeeee.toInt()
        }
        val other = PageSignature.sample(200, 300) { _, _ -> 0xff777777.toInt() }
        val black = PageSignature.sample(200, 300) { _, _ -> 0xff000000.toInt() }
        assertTrue(original.matches(overlay, covered))
        assertFalse(original.matches(other, covered))
        assertTrue(black.isBlack)
        assertFalse(original.isBlack)
    }

    @Test fun preDisplayRecheckAcceptsSamePageAndRejectsAPageTurn() {
        val original = PageSignature.sample(200, 300) { x, y ->
            if (x < 100 && y < 150) 0xff444444.toInt() else 0xffeeeeee.toInt()
        }
        val afterTurn = PageSignature.sample(200, 300) { x, y ->
            if (x < 100 && y < 150) 0xffbbbbbb.toInt() else 0xffeeeeee.toInt()
        }
        val same = PageSignature.sample(200, 300) { x, y ->
            if (x < 100 && y < 150) 0xff444444.toInt() else 0xffeeeeee.toInt()
        }
        assertTrue(original.matches(same))
        assertFalse(original.matches(afterTurn))
        assertTrue(original.matches(afterTurn, Box(0, 0, 100, 150)))
    }

    @Test fun preDisplayRecheckRejectsMissingBlackAndResizedFrames() {
        val original = PageSignature.sample(200, 300) { _, _ -> -1 }
        val black = PageSignature.sample(200, 300) { _, _ -> 0xff000000.toInt() }
        val resized = PageSignature.sample(300, 200) { _, _ -> -1 }
        assertFalse(original.matches(null))
        assertFalse(original.matches(black))
        assertFalse(original.matches(resized))
    }

    @Test fun directSelectionRejectsSmallTextOnlyPageChanges() {
        val original = PageSignature.sample(200, 300) { _, _ -> 0xffeeeeee.toInt() }
        val smallChange = PageSignature.sample(200, 300) { x, y ->
            if (x < 40 && y < 100) 0xff777777.toInt() else 0xffeeeeee.toInt()
        }
        assertTrue(original.matches(smallChange))
        assertFalse(original.matchesForTurn(smallChange))
    }

    @Test fun supportedZoomStepsAndInvalidStoredValues() {
        assertEquals(listOf(1f, 1.25f, 1.5f, 1.75f, 2f, 2.25f, 2.5f, 2.75f, 3f),
            List(ZoomLevels.COUNT, ZoomLevels::scale))
        assertEquals(ZoomLevels.DEFAULT_INDEX, ZoomLevels.index(-1))
        assertEquals(1.75f, ZoomLevels.scale(9), 0f)
    }

    @Test fun footerWidthDoesNotIncreaseImageScale() {
        val area = Box(0, 24, 400, 580)
        val narrow = Box(175, 180, 215, 250)
        for (scale in listOf(1f, 1.75f, 2.25f, 3f)) {
            val result = zoomPlacement(narrow, area, 48, 156, scale)
            assertEquals(scale, result.scale, 0f)
            assertEquals(156, result.window.width)
            assertEquals(result.window, result.window.intersect(area))
        }
    }

    @Test fun fitsLargePortraitAndLandscapeBubblesWithoutChangingAspectRatio() {
        val portrait = Box(0, 24, 300, 620)
        val landscape = Box(24, 0, 620, 300)
        val tall = Box(235, 260, 309, 600)
        val wide = Box(240, 210, 640, 290)
        for ((area, bubble) in listOf(portrait to tall, landscape to wide)) {
            val result = zoomPlacement(bubble, area, 48, 156, 3f)
            assertTrue(result.scale < 3f)
            assertTrue(bubble.width * result.scale <= result.window.width + .01f)
            assertTrue(bubble.height * result.scale <= result.window.height - 48 + .01f)
            assertEquals(result.window, result.window.intersect(area))
        }
    }

    @Test fun narrowImageKeepsItsCenterNearBothHorizontalEdges() {
        val screen = Box(0, 0, 400, 600)
        val right = zoomPlacement(Box(350, 200, 380, 300), screen, 48, 156, 1.75f)
        val left = zoomPlacement(Box(20, 200, 50, 300), screen, 48, 156, 1.75f)
        assertEquals(ImageRect(338.75f, 162.5f, 391.25f, 337.5f), right.image)
        assertEquals(ImageRect(8.75f, 162.5f, 61.25f, 337.5f), left.image)
        assertEquals(Box(244, 338, 400, 386), right.controls)
        assertEquals(Box(0, 338, 156, 386), left.controls)
        assertEquals(Box(244, 162, 400, 386), right.window)
        assertEquals(Box(0, 162, 156, 386), left.window)
    }

    @Test fun viewportAndFooterOnlyMoveImagesThatWouldOverflow() {
        val screen = Box(0, 0, 400, 600)
        val right = zoomPlacement(Box(386, 200, 396, 240), screen, 48, 156, 3f)
        val left = zoomPlacement(Box(4, 200, 14, 240), screen, 48, 156, 3f)
        val top = zoomPlacement(Box(174, 8, 226, 28), screen, 48, 156, 3f)
        assertEquals(ImageRect(370f, 160f, 400f, 280f), right.image)
        assertEquals(ImageRect(0f, 160f, 30f, 280f), left.image)
        assertEquals(ImageRect(122f, 0f, 278f, 60f), top.image)

        val landscape = Box(24, 36, 720, 460)
        val bottom = zoomPlacement(Box(640, 410, 664, 448), landscape, 96, 312, 3f)
        assertEquals(ImageRect(616f, 250f, 688f, 364f), bottom.image)
        assertEquals(Box(408, 364, 720, 460), bottom.controls)
        assertEquals(bottom.window, bottom.window.intersect(landscape))
    }

    @Test fun fractionalCenterAndImageToViewCoordinatesAreRetainedWithInsets() {
        val area = Box(37, 53, 730, 530)
        val source = Box(340, 190, 371, 291)
        for ((factor, expected) in listOf(
            1f to ImageRect(340f, 190f, 371f, 291f),
            1.75f to ImageRect(328.375f, 152.125f, 382.625f, 328.875f),
            3f to ImageRect(309f, 89f, 402f, 392f)
        )) {
            val placement = zoomPlacement(source, area, 72, 234, factor)
            assertEquals(expected, placement.image)
            val local = placement.image.relativeTo(placement.imageBounds)
            val windowLocal = placement.image.relativeTo(placement.window)
            assertEquals(windowLocal.left, local.left + placement.imageBounds.left - placement.window.left, .001f)
            assertEquals(windowLocal.top, local.top + placement.imageBounds.top - placement.window.top, .001f)
            assertEquals(source.width * factor, local.right - local.left, .001f)
            assertEquals(source.height * factor, local.bottom - local.top, .001f)
            assertEquals(placement.imageBounds.bottom, placement.controls.top)
        }
    }

    @Test fun oversizeImageScalesWithoutCroppingOrChangingItsAspectRatio() {
        val screen = Box(30, 40, 430, 640)
        val source = Box(40, 80, 400, 620)
        val placement = zoomPlacement(source, screen, 48, 156, 3f)
        assertEquals(552f / 540f, placement.scale, .001f)
        assertEquals(source.width * placement.scale, placement.image.right - placement.image.left, .001f)
        assertEquals(552f, placement.image.bottom - placement.image.top, .001f)
        assertEquals(40f, placement.image.top, .001f)
        assertEquals(592f, placement.image.bottom, .001f)
        assertEquals(placement.window, placement.window.intersect(screen))
    }

    @Test fun roundingAFullWidthOrHeightFitKeepsTheWindowInsideTheViewport() {
        val wide = Box(0, 0, 400, 600)
        val horizontal = zoomPlacement(Box(100, 200, 249, 230), wide, 48, 156, 3f)
        assertEquals(400f, horizontal.image.right, 0f)
        assertEquals(horizontal.window, horizontal.window.intersect(wide))

        val tall = Box(35, 27, 600, 475)
        val vertical = zoomPlacement(Box(180, 180, 210, 329), tall, 48, 156, 3f)
        assertEquals(427f, vertical.image.bottom, 0f)
        assertEquals(vertical.window, vertical.window.intersect(tall))
    }
}
