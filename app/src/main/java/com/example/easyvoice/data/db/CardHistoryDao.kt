package com.example.easyvoice.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.easyvoice.data.model.CardHistory

@Dao
interface CardHistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCardHistory(cardHistory: CardHistory)

    @Query("SELECT * FROM card_history WHERE activityId = :activityId")
    suspend fun getCardHistoryByActivityId(activityId: Long): CardHistory?

    @Query(
        """
        DELETE FROM card_history
        WHERE cardTrelloId = :cardTrelloId AND activityId IN (
            SELECT id FROM activity_log WHERE timestamp > :timestamp
        )
    """
    )
    suspend fun deleteHistoryForCardAfter(cardTrelloId: String, timestamp: Long)
}