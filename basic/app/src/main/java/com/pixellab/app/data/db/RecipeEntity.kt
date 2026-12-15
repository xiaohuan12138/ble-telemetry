package com.pixellab.app.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 配方库（Room 表）—— 用户保存的"滤镜配方链"。
 *
 * 一次加工往往由多步滤镜串联（如 灰度→双边→USM），把整条链命名存下来，
 * 下次任何一张图都能一键套用，是"参数复用"的最高形态（比单滤镜预设更进一步）。
 *
 * stepsJson 存 [com.pixellab.app.image.RecipeChain.toJson] 的输出，
 * 载入时 [com.pixellab.app.image.RecipeChain.fromJson] 还原——零额外序列化代码。
 */
@Entity(tableName = "recipes")
data class RecipeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** 配方名（用户自定义，如"人像柔光""黑白胶片"） */
    val name: String,
    /** 配方链 JSON：RecipeChain.toJson(steps) */
    val stepsJson: String,
    /** 保存时间（epoch 毫秒），配方库按此排序 */
    val createdAt: Long
)
