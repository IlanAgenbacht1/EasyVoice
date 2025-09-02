package com.example.easyvoice.data.db

import androidx.lifecycle.LiveData
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.example.easyvoice.data.model.Activity
import kotlinx.coroutines.flow.Flow

@Dao
interface ActivityDao {
    @Insert
    suspend fun insertActivity(activity: Activity): Long

    @Query("SELECT * FROM activity_log ORDER BY timestamp DESC")
    fun getAllActivities(): LiveData<List<Activity>>

    @Query("SELECT * FROM activity_log ORDER BY timestamp DESC LIMIT :limit")
    fun getRecentActivitiesFlow(limit: Int): Flow<List<Activity>>

    @Query(
        """
        DELETE FROM activity_log
        WHERE id IN (
            SELECT activityId FROM card_history
            WHERE cardTrelloId = :cardTrelloId
        ) AND timestamp > :timestamp
    """
    )
    suspend fun deleteActivitiesForCardAfter(cardTrelloId: String, timestamp: Long)

    @Query("DELETE FROM activity_log WHERE id = :activityId")
    suspend fun deleteActivity(activityId: Long)

    @Query("DELETE FROM activity_log")
    suspend fun clearAll()
}