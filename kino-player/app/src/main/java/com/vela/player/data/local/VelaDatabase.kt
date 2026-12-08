package com.vela.player.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import com.vela.player.data.local.dao.MediaDao
import com.vela.player.data.local.dao.MediaOverrideDao
import com.vela.player.data.local.dao.SeriesDao
import com.vela.player.data.local.dao.SeriesPreferencesDao
import com.vela.player.data.local.dao.WatchHistoryDao
import com.vela.player.data.local.dao.WatchProgressDao
import com.vela.player.data.local.entity.MediaItemEntity
import com.vela.player.data.local.entity.MediaOverrideEntity
import com.vela.player.data.local.entity.SeriesEntity
import com.vela.player.data.local.entity.SeriesPreferencesEntity
import com.vela.player.data.local.entity.WatchHistoryEntity
import com.vela.player.data.local.entity.WatchProgressEntity

@Database(
    entities = [
        MediaItemEntity::class,
        SeriesEntity::class,
        WatchProgressEntity::class,
        SeriesPreferencesEntity::class,
        MediaOverrideEntity::class,
        WatchHistoryEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class VelaDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao
    abstract fun seriesDao(): SeriesDao
    abstract fun watchProgressDao(): WatchProgressDao
    abstract fun seriesPreferencesDao(): SeriesPreferencesDao
    abstract fun mediaOverrideDao(): MediaOverrideDao
    abstract fun watchHistoryDao(): WatchHistoryDao
}
