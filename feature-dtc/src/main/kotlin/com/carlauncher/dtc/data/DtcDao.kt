package com.carlauncher.dtc.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface DtcDao {

    @Query("SELECT * FROM dtc_entries WHERE code = :code LIMIT 1")
    suspend fun findByCode(code: String): DtcEntity?

    @Query("SELECT * FROM dtc_entries WHERE code IN (:codes)")
    suspend fun findByCodes(codes: List<String>): List<DtcEntity>

    @Query(
        """
        SELECT * FROM dtc_entries
        WHERE code LIKE '%' || :query || '%'
           OR title_es LIKE '%' || :query || '%'
           OR system LIKE '%' || :query || '%'
        ORDER BY code ASC
        LIMIT :limit
        """
    )
    suspend fun search(query: String, limit: Int): List<DtcEntity>

    @Query("SELECT * FROM dtc_entries ORDER BY code ASC LIMIT :limit")
    suspend fun listInitial(limit: Int): List<DtcEntity>

    @Query("SELECT COUNT(*) FROM dtc_entries")
    suspend fun countAll(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entries: List<DtcEntity>)
}
