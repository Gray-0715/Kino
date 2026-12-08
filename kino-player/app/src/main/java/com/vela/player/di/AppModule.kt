package com.vela.player.di

import android.content.Context
import androidx.room.Room
import com.vela.player.data.local.VelaDatabase
import com.vela.player.data.local.dao.MediaDao
import com.vela.player.data.local.dao.MediaOverrideDao
import com.vela.player.data.local.dao.SeriesDao
import com.vela.player.data.local.dao.SeriesPreferencesDao
import com.vela.player.data.local.dao.WatchHistoryDao
import com.vela.player.data.local.dao.WatchProgressDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideVelaDatabase(@ApplicationContext context: Context): VelaDatabase {
        return Room.databaseBuilder(
            context,
            VelaDatabase::class.java,
            "vela_library.db"
        )
            .build()
    }

    @Provides
    fun provideMediaDao(db: VelaDatabase): MediaDao = db.mediaDao()

    @Provides
    fun provideSeriesDao(db: VelaDatabase): SeriesDao = db.seriesDao()

    @Provides
    fun provideWatchProgressDao(db: VelaDatabase): WatchProgressDao = db.watchProgressDao()

    @Provides
    fun provideSeriesPreferencesDao(db: VelaDatabase): SeriesPreferencesDao = db.seriesPreferencesDao()

    @Provides
    fun provideMediaOverrideDao(db: VelaDatabase): MediaOverrideDao = db.mediaOverrideDao()

    @Provides
    fun provideWatchHistoryDao(db: VelaDatabase): WatchHistoryDao = db.watchHistoryDao()

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
}
