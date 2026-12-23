package com.example.pokemonscanner

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

/** Drag four corners clockwise from top-left; maps a perspective card to a portrait rectangle. */
class CardCropView(context: Context, private val source: Bitmap) : View(context) {
    private val points = arrayOf(PointF(.08f,.04f), PointF(.92f,.04f), PointF(.92f,.96f), PointF(.08f,.96f))
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var active = -1
    private fun bounds(): RectF {
        val scale = min(width.toFloat()/source.width, height.toFloat()/source.height)
        val w = source.width*scale; val h = source.height*scale
        return RectF((width-w)/2, (height-h)/2, (width+w)/2, (height+h)/2)
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val b = bounds()
        paint.color = Color.WHITE; paint.style = Paint.Style.FILL
        canvas.drawBitmap(source, null, b, paint)
        val path = Path()
        points.forEachIndexed { i, p ->
            val x=b.left+p.x*b.width(); val y=b.top+p.y*b.height()
            if (i==0) path.moveTo(x,y) else path.lineTo(x,y)
        }
        path.close(); paint.color=Color.rgb(40,230,165); paint.strokeWidth=5f; paint.style=Paint.Style.STROKE
        canvas.drawPath(path,paint)
        paint.style=Paint.Style.FILL
        points.forEach { canvas.drawCircle(b.left+it.x*b.width(),b.top+it.y*b.height(),15f,paint) }
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val b=bounds()
        when(event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                active=points.indices.minByOrNull { hypot(event.x-(b.left+points[it].x*b.width()),event.y-(b.top+points[it].y*b.height())) } ?: -1
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> if(active>=0) {
                points[active].set(((event.x-b.left)/b.width()).coerceIn(0f,1f),((event.y-b.top)/b.height()).coerceIn(0f,1f)); invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { active=-1; parent?.requestDisallowInterceptTouchEvent(false); performClick() }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
    fun crop(): Bitmap {
        val crosses=points.indices.map { i ->
            val a=points[i]; val b=points[(i+1)%4]; val c=points[(i+2)%4]
            (b.x-a.x)*(c.y-b.y)-(b.y-a.y)*(c.x-b.x)
        }
        require(crosses.all { it > .005f }) { "Keep corners clockwise, without crossing, around the card" }
        val src=points.flatMap { listOf(it.x*source.width,it.y*source.height) }.toFloatArray()
        val dst=floatArrayOf(0f,0f,1000f,0f,1000f,1400f,0f,1400f)
        val matrix=Matrix()
        require(matrix.setPolyToPoly(src,0,dst,0,4)) { "Adjust the card corners" }
        return Bitmap.createBitmap(1000,1400,Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawBitmap(source,matrix,Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        }
    }
}
