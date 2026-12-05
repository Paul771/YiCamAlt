// FILE: RtspSourceDatabase.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Separate Room database (file yicamalt_rtsp.db, version 1) holding ONLY user-owned RTSP sources.
//     Orchestrator decision 1 / RESEARCH Q5 layer 1: the YiDatabase destructive fallback physically cannot
//     touch another database file, so cloud-cache wipes can never erase user sources (RTSP-03, D-09).
//   SCOPE: @Database(rtsp_sources v1, exportSchema true) + Hilt provider module RtspDatabaseModule.
//     INVARIANT: NO fallbackToDestructiveMigration* call may ever be added to the builder here — a missing
//     migration must crash loudly for user data (RESEARCH Q5 1б). Future schema bumps require explicit
//     Migration objects; the committed schemas/com.yicamalt.rtsp.RtspSourceDatabase/1.json is their reference.
//   DEPENDS: M-RTSP-SOURCES (RtspSourceEntity, RtspSourceDao)
//   LINKS: M-RTSP-SOURCES, V-M-RTSP-SOURCES, plan 13-03 Task 1, T-13-08
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

// START_MODULE_MAP
//   RtspSourceDatabase - RoomDatabase exposing rtspSourceDao().
//   RtspDatabaseModule - Hilt SingletonComponent provider: yicamalt_rtsp.db without any destructive fallback.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-03 Task 1: created with the BLOCK_INIT_RTSP_DB callback marker mirroring
//     DatabaseModule's BLOCK_INIT_DB style. YiDatabase / DatabaseModule are deliberately untouched. The builder
//     carries zero fallbackToDestructiveMigration-family calls (verified by grep gate); Room 2.6.1 does not mark
//     the downgrade variant deprecated (javap), so no API substitution was needed.
// END_CHANGE_SUMMARY

@Database(
    entities = [RtspSourceEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class RtspSourceDatabase : RoomDatabase() {
    abstract fun rtspSourceDao(): RtspSourceDao
}

@Module
@InstallIn(SingletonComponent::class)
object RtspDatabaseModule {

    private val initCallback = object : RoomDatabase.Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) {
            // START_BLOCK_INIT_RTSP_DB
            timber.log.Timber.d("[Rtsp][db][BLOCK_INIT_RTSP_DB] schema v${db.version} created")
            // END_BLOCK_INIT_RTSP_DB
        }
    }

    @Provides
    @Singleton
    fun provideRtspDatabase(@ApplicationContext context: Context): RtspSourceDatabase =
        // No destructive-migration fallback by construction (T-13-08): user-owned rows must never be silently
        // dropped; an unmigrated version bump fails loudly instead. Room 2.6.1 does not mark the downgrade variant
        // deprecated (verified via javap), so no API substitution was needed here either.
        Room.databaseBuilder(context, RtspSourceDatabase::class.java, "yicamalt_rtsp.db")
            .addCallback(initCallback)
            .build()

    @Provides
    @Singleton
    fun provideRtspSourceDao(db: RtspSourceDatabase): RtspSourceDao = db.rtspSourceDao()
}
