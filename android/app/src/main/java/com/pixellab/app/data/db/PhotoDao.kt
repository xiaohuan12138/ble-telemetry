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
     * 最近处理记录，新 → 旧。列表页和桌面小组件共用。
     * LIMIT 200：历史攒到几百条时，全表 Flow + DiffUtil 全量比较会让进页面明显卡顿；
     * 列表本身就是"最近处理"，200 条足够覆盖真实使用（要翻更早的记录应上分页）。
     */
    @Query("SELECT * FROM photos ORDER BY createdAt DESC LIMIT 200")
    fun observeAll(): Flow<List<PhotoEntity>>

    /**
     * 带筛选/搜索/收藏的列表查询（图库搜索栏与筛选条用）。
     * 三条件都是"可空即不过滤"的写法，一条 SQL 覆盖全部组合：
     *   - filter：按滤镜 key 精确筛选（null=全部）；
     *   - starredOnly：只看星标收藏（false=全部）；
     *   - query：按滤镜名或 OCR 文本模糊搜索（空串=不搜）。
     * 排序：星标置顶 → 时间新到旧。
     */
    @Query(
        """
        SELECT * FROM photos
        WHERE (:filter IS NULL OR filterName = :filter)
          AND (:starredOnly = 0 OR starred = 1)
          AND (:query = '' OR filterName LIKE '%' || :query || '%' OR (ocrText IS NOT NULL AND ocrText LIKE '%' || :query || '%'))
        ORDER BY starred DESC, createdAt DESC
        LIMIT 200
        """
    )
    fun observeFiltered(filter: String?, starredOnly: Boolean, query: String): Flow<List<PhotoEntity>>

    /** 切换星标收藏 */
    @Query("UPDATE photos SET starred = :starred WHERE id = :id")
    suspend fun setStarred(id: Long, starred: Boolean)

    /**
     * 历史里出现过的滤镜名（去重）。
     * 筛选菜单直接用它生成选项——比遍历全表在内存里 distinct 少一次拷贝，
     * 而且只随数据变化推送（Flow）。
     */
    @Query("SELECT DISTINCT filterName FROM photos ORDER BY filterName ASC")
    fun observeFilterNames(): Flow<List<String>>

    /** 最新一条（桌面小组件展示"最近处理"） */
    @Query("SELECT * FROM photos ORDER BY createdAt DESC LIMIT 1")
    suspend fun getLatest(): PhotoEntity?

    /**
     * 批量任务产生的记录（opsJson 里带 "op":"batch" 标记）。
     * 用 JSON 里的标记而不是时间窗口筛：用户在批量后可能又单张处理了几张，
     * 按时间取会混进无关记录；标记是任务自己写进去的，语义准确。
     */
    @Query("SELECT * FROM photos WHERE opsJson LIKE '%\"op\":\"batch\"%' ORDER BY createdAt DESC LIMIT 60")
    suspend fun getBatchRecords(): List<PhotoEntity>


    /**
     * 同步取最近 N 条，供 PhotoProvider 跨进程供数。
     * ContentProvider.query 跑在 Binder 线程，不适合 suspend/Flow，故单独开同步方法。
     */
    @Query("SELECT * FROM photos ORDER BY createdAt DESC LIMIT :limit")
    fun getRecentSync(limit: Int): List<PhotoEntity>

    /** 同步按 id 取一条，供 Provider 的 openFile 定位缩略图路径 */
    @Query("SELECT * FROM photos WHERE id = :id")
    fun getByIdSync(id: Long): PhotoEntity?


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
