// FILE: RtspSourceDao.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: DAO for the user-owned rtsp_sources table (insert/update/delete/query, observed as a Flow).
//   SCOPE: CRUD only — no bulk replaceAll anywhere by design: RTSP rows are user data and survive every cloud
//     refresh and logout wipe (D-09); the API deliberately lacks a wipe-all method.
//   DEPENDS: M-RTSP-SOURCES (RtspSourceEntity)
//   LINKS: M-RTSP-SOURCES, V-M-RTSP-SOURCES, plan 13-03 Task 1
//   ROLE: DATA
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

// START_MODULE_MAP
//   RtspSourceDao - observeAll / getById / insert(ABORT) / update / deleteById.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-03 Task 1: created. insert uses ABORT (a duplicate UUID is a bug, not an
//     upsert; D-08 allows duplicate URLs but ids are always fresh UUIDs). No deleteAll on purpose.
// END_CHANGE_SUMMARY

@Dao
interface RtspSourceDao {

    /** All sources ordered by creation time (the merged camera list keeps this order). */
    @Query("SELECT * FROM rtsp_sources ORDER BY createdAtMs ASC")
    fun observeAll(): Flow<List<RtspSourceEntity>>

    @Query("SELECT * FROM rtsp_sources WHERE id = :id")
    suspend fun getById(id: String): RtspSourceEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: RtspSourceEntity)

    @Update
    suspend fun update(entity: RtspSourceEntity)

    @Query("DELETE FROM rtsp_sources WHERE id = :id")
    suspend fun deleteById(id: String)
}
