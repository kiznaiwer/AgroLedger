package com.example.agroledger.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import java.util.UUID
import kotlinx.coroutines.flow.Flow

@Dao
interface SeasonDao {
    @Query("SELECT * FROM seasons ORDER BY startDate DESC, id ASC")
    fun observeSeasons(): Flow<List<SeasonEntity>>

    @Query("SELECT * FROM seasons WHERE id = :id")
    fun observeSeasonById(id: UUID): Flow<SeasonEntity?>

    @Query("SELECT * FROM seasons WHERE id = :id")
    suspend fun findById(id: UUID): SeasonEntity?

    @Insert
    suspend fun insert(season: SeasonEntity)

    @Update
    suspend fun update(season: SeasonEntity)
}
