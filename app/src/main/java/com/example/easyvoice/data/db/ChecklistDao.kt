package com.example.easyvoice.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.example.easyvoice.data.model.Checklist
import com.example.easyvoice.data.model.ChecklistItem
import com.example.easyvoice.data.model.ChecklistWithItems

@Dao
interface ChecklistDao {
    // Checklist Operations
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChecklist(checklist: Checklist): Long

    @Update
    suspend fun updateChecklist(checklist: Checklist)

    @Query("DELETE FROM checklists WHERE id = :id")
    suspend fun deleteChecklist(id: Long)

    @Query("DELETE FROM checklists WHERE cardId = :cardId")
    suspend fun deleteChecklistsForCard(cardId: Long)

    @Query("SELECT * FROM checklists WHERE cardId = :cardId")
    suspend fun getChecklistsForCard(cardId: Long): List<Checklist>

    @Transaction
    @Query("SELECT * FROM checklists WHERE cardId = :cardId")
    suspend fun getChecklistsWithItemsForCard(cardId: Long): List<ChecklistWithItems>

    @Query("SELECT * FROM checklists WHERE trelloId = :trelloId")
    suspend fun getChecklistByTrelloId(trelloId: String): Checklist?

    // Checklist Item Operations
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChecklistItem(item: ChecklistItem): Long

    @Update
    suspend fun updateChecklistItem(item: ChecklistItem)

    @Query("DELETE FROM checklist_items WHERE id = :id")
    suspend fun deleteChecklistItem(id: Long)

    @Query("SELECT * FROM checklist_items WHERE checklistId = :checklistId")
    suspend fun getItemsForChecklist(checklistId: Long): List<ChecklistItem>

    // Sync Operations
    @Transaction
    @Query("SELECT * FROM checklists WHERE isSynced = 0")
    suspend fun getUnsyncedChecklistsWithItems(): List<ChecklistWithItems>
}