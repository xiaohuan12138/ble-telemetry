package com.pixellab.app.image

import android.graphics.Bitmap

/**
 * 九宫格切图：居中裁成正方形后按 3×3 等分。
 *
 * 为什么要先裁方：朋友圈/小红书的九宫格是 9 张正方形图拼成一整块，
 * 直接按原图比例切，中间的图会被拉伸变形；先取中心正方形再切，
 * 9 张拼回去正好还原中间那块画面，视觉上才是"一张图裂成九块"。
 */
object NineGrid {

    /** 切块边长；不足 3px 时返回空列表（极端小图直接放弃，避免 0 宽 Bitmap 崩溃） */
    fun split(src: Bitmap): List<Bitmap> {
        val side = minOf(src.width, src.height)
        val cell = side / 3
        if (cell <= 0) return emptyList()
        val left = (src.width - side) / 2
        val top = (src.height - side) / 2
        // 取中心正方形（与九宫格总面积一致，多出的 1~2px 边缘丢弃，避免最后一行越界）
        val square = Bitmap.createBitmap(src, left, top, cell * 3, cell * 3)
        val out = ArrayList<Bitmap>(9)
        for (row in 0 until 3) {
            for (col in 0 until 3) {
                out.add(Bitmap.createBitmap(square, col * cell, row * cell, cell, cell))
            }
        }
        return out
    }
}
