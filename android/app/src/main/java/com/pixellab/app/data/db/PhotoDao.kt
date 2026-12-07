package com.pixellab.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * PhotoDao：对 photos 表的全部 SQL 都集中在这一个接口里。
 * Room 会在编译期检查每个方法的 SQL 和实体字段是否对得上（写错编译直接报错），
 * 返回 Flow 的查询在数据变化时自动推送新列表——列表页不用手动刷新。
 */
@Dao
interface PhotoDao {

    /**
     * 最近处理记录，新 → 旧。列表页和 P1 小组件共用。
     * LIMIT 200：历史攒到几百条时，全表 Flow + DiffUtil 全量比较会让进页面明显卡顿；
     * 列表本身就是"最近处理"，200 条足够覆盖真实使用（要翻更早的记录应上分页）。
     */
    @Query("SELECT * FROM photos ORDER BY createdAt DESC LIMIT 200")
    fun observeAll(): Flow<List<PhotoEntity>>

    /** 最新一条（P1 小组件展示"最近处理"） */
    @Query("SELECT * FROM photos ORDER BY createdAt DESC LIMIT 1")
    suspend fun getLatest(): PhotoEntity?

    @Insert
    suspend fun insert(photo: PhotoEntity): Long

    /** 删除记录（只删数据库行，文件由调用方决定是否一起删） */
    @Query("DELETE FROM photos WHERE id = :id")
    suspend fun deleteById(id: Long)

    /** 清空历史（设置页"清空数据"入口） */
    @Query("DELETE FROM photos")
    suspend fun deleteAll()

    /** 统计总数（设置页显示） */
    @Query("SELECT COUNT(*) FROM photos")
    suspend fun count(): Int
}
