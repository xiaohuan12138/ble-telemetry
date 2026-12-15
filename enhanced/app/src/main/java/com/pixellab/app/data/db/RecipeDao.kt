package com.pixellab.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * 配方库 DAO：保存/列出/删除用户命名的配方链。
 * 返回 Flow 的查询在数据变化时自动推送，配方库入口无需手动刷新。
 */
@Dao
interface RecipeDao {

    /** 全部配方，新 → 旧 */
    @Query("SELECT * FROM recipes ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<RecipeEntity>>

    @Insert
    suspend fun insert(recipe: RecipeEntity): Long

    @Query("DELETE FROM recipes WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM recipes")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM recipes")
    suspend fun count(): Int
}
