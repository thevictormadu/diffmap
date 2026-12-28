package dev.diffmap.ui

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.Graphics2D
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.geom.AffineTransform
import java.awt.geom.Area
import java.awt.geom.Line2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BaseMultiResolutionImage
import java.awt.image.BufferedImage

/** Some systems enlarge a cursor that is smaller than this. */
private const val SIZE = 32

/**
 * The hands that move the map. Java has no such cursors, and the IDE's browser turns the page's own ones into an arrow.
 * White with a dark edge, so that they can be seen on any background.
 */
internal enum class Hand(private val fingers: List<Finger>, private val palm: RoundRectangle2D) {
    OPEN(
        listOf(Finger(10.0, 9.0), Finger(13.2, 7.0), Finger(16.4, 7.5), Finger(19.6, 9.5), Finger(7.2, 15.0, tilt = -40.0, length = 8.0)),
        RoundRectangle2D.Double(10.0, 14.0, 12.4, 11.0, 7.0, 7.0),
    ),
    CLOSED(
        listOf(Finger(10.0, 13.0), Finger(13.2, 12.0), Finger(16.4, 12.2), Finger(19.6, 13.2), Finger(8.2, 16.0, tilt = -30.0, length = 6.0)),
        RoundRectangle2D.Double(10.0, 15.0, 12.4, 10.0, 7.0, 7.0),
    );

    class Finger(val x: Double, val y: Double, val tilt: Double = 0.0, val length: Double = 10.0)

    val cursor: Cursor by lazy {
        if (GraphicsEnvironment.isHeadless()) return@lazy Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        val image = BaseMultiResolutionImage(image(1), image(2))
        Toolkit.getDefaultToolkit().createCustomCursor(image, Point(SIZE / 2, SIZE / 2), "DiffMap $name")
    }

    fun image(scale: Int): BufferedImage {
        val image = BufferedImage(SIZE * scale, SIZE * scale, BufferedImage.TYPE_INT_ARGB)
        val graphics = image.createGraphics()
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        graphics.scale(scale.toDouble(), scale.toDouble())
        draw(graphics)
        graphics.dispose()
        return image
    }

    private fun draw(graphics: Graphics2D) {
        val hand = Area(palm)
        for (finger in fingers) {
            val shape = RoundRectangle2D.Double(finger.x, finger.y, 2.9, finger.length, 2.9, 2.9)
            hand.add(Area(AffineTransform.getRotateInstance(Math.toRadians(finger.tilt), finger.x + 1.45, finger.y + finger.length / 2).createTransformedShape(shape)))
        }
        graphics.color = Color.BLACK
        graphics.stroke = BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        graphics.draw(hand)
        graphics.color = Color.WHITE
        graphics.fill(hand)
        // Between the fingers.
        graphics.color = Color.BLACK
        graphics.stroke = BasicStroke(0.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        for ((left, right) in fingers.take(4).zipWithNext()) {
            val x = (left.x + 2.9 + right.x) / 2
            graphics.draw(Line2D.Double(x, maxOf(left.y, right.y) + 1.5, x, palm.y + 3.5))
        }
    }
}
