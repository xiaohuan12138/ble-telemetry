package com.pixellab.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Room 数据库入口。
 *
 * 单例写法的原因：RoomDatabase 实例创建要初始化 SQLite 连接和校验 schema，
 * 开销不小，且多个实例会互相看不到对方的写入缓存——全 App 共享一个实例。
 *
 * 版本演进：
 *  - v1 → v2：photos 表加 starred（收藏）/ recipeJson（配方链）两列，新增 recipes 配方库表。
 *    这里写了显式 [MIGRATION_1_2] 保住用户历史记录——正式产品绝不能靠清库升级。
 *    同时保留 fallbackToDestructiveMigration 作为"迁移异常时的安全网"（仅课程项目取舍）。
 */
@Database(
    entities = [PhotoEntity::class, RecipeEntity::class],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun photoDao(): PhotoDao

    abstract fun recipeDao(): RecipeDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        /**
         * v1→v2 迁移：给 photos 加两列（带默认值，旧行自动填 false/null）
         * + 建 recipes 表（结构与 RecipeEntity 一一对应）。
         * SQL 里的列类型/默认值必须与 Room 生成的 schema 严格一致，否则升级会崩溃。
         */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE photos ADD COLUMN starred INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE photos ADD COLUMN recipeJson TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `recipes` (" +
                            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                            "`name` TEXT NOT NULL, " +
                            "`stepsJson` TEXT NOT NULL, " +
                            "`createdAt` INTEGER NOT NULL)"
                )
            }
        }

        /** 双重检查锁单例：第一次调用才真正建库，之后所有调用拿同一个实例 */
        fun get(context: Context): AppDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "pixellab.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
