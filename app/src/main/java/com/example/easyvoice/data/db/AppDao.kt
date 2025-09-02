package com.example.easyvoice.data.db

import androidx.lifecycle.LiveData
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.example.easyvoice.data.model.Card
import com.example.easyvoice.data.model.CardStateSnapshot

@Dao
interface AppDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCard(card: Card): Long

    @Update
    suspend fun updateCard(card: Card)

    @Query("SELECT * FROM cards WHERE id = :id")
    suspend fun getCardById(id: Long): Card?

    @Query("SELECT * FROM cards WHERE trelloId = :trelloId")
    suspend fun getCardByTrelloId(trelloId: String): Card?

    @Transaction
    @Query("SELECT * FROM cards WHERE id = :cardId")
    suspend fun getCardStateSnapshot(cardId: Long): CardStateSnapshot?

    @Query("SELECT * FROM cards WHERE pendingDelete = 0 ORDER BY timestamp DESC")
    fun getAllCardsLiveData(): LiveData<List<Card>>

    @Query("SELECT * FROM cards")
    suspend fun getAllCards(): List<Card>

    @Query("SELECT * FROM cards WHERE isSynced = 0")
    suspend fun getUnsyncedCards(): List<Card>

    @Query("DELETE FROM cards WHERE id = :id")
    suspend fun deleteCard(id: Long)

    @Query("DELETE FROM cards")
    suspend fun clearAllCards()

    @Query("DELETE FROM cards WHERE name = 'Transcription'")
    suspend fun clearInvalidCards()
}