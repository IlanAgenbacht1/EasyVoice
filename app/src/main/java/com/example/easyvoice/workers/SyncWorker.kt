package com.example.easyvoice.workers

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.easyvoice.Prefs
import com.example.easyvoice.ai.VoiceCommandProcessor
import com.example.easyvoice.data.db.AppDatabase
import com.example.easyvoice.networking.TrelloClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SyncWorker(appContext: Context, workerParams: WorkerParameters) :
    CoroutineWorker(appContext, workerParams) {
    private val db = AppDatabase.getDatabase(appContext)!!
    private val TAG = "SyncWorker"

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        Log.i(TAG, "--- Upward Sync Started ---")
        try {
            val token = Prefs.getTrelloToken(applicationContext) ?: run {
                Log.e(TAG, "No Trello token, aborting upward sync.")
                return@withContext Result.failure()
            }

            // The worker now performs a straightforward upward sync of all unsynced entities.
            // The complex logic for handling transcriptions has been moved to the ViewModel and Processor.
            syncUnsyncedCards(token)
            syncUnsyncedChecklistsAndItems(token)

            Log.i(TAG, "--- Upward Sync Finished ---")
            Result.success()
        } catch (e: Exception) {
            Log.e(TAG, "Upward SyncWorker error: ${e.message}", e)
            Result.failure()
        }
    }

    private suspend fun syncUnsyncedCards(token: String) {
        val unsyncedCards = db.appDao().getUnsyncedCards()
        if (unsyncedCards.isEmpty()) {
            Log.d(TAG, "No unsynced cards to process.")
            return
        }
        Log.d(TAG, "Found ${unsyncedCards.size} unsynced cards to process.")

        for (card in unsyncedCards) {
            val freshCard = db.appDao().getCardById(card.id)
            if (freshCard == null) {
                Log.w(TAG, "Card with id ${card.id} not found, skipping sync.")
                continue
            }

            if (freshCard.pendingDelete) {
                if (!freshCard.trelloId.isNullOrBlank()) {
                    val result = TrelloClient.deleteCard(freshCard.trelloId!!, token)
                    if (result.isSuccess) {
                        db.appDao().deleteCard(freshCard.id)
                        Log.i(TAG, "Successfully deleted Trello card: ${freshCard.name}")
                    }
                }
            } else if (freshCard.trelloId.isNullOrBlank()) {
                // Create new card on Trello
                val listId = Prefs.getTrelloListId(applicationContext, freshCard.entity) ?: continue
                val result = TrelloClient.createCard(
                    listId,
                    token,
                    freshCard.name,
                    freshCard.rawDescription ?: freshCard.description
                )
                if (result.isSuccess) {
                    val newTrelloId = result.getOrThrow()
                    val updatedCard = freshCard.copy(trelloId = newTrelloId, isSynced = true)
                    db.appDao().updateCard(updatedCard)
                    Log.i(TAG, "Successfully created Trello card: ${freshCard.name}")
                }
            } else {
                // Update existing card on Trello
                val listId = Prefs.getTrelloListId(applicationContext, freshCard.entity)
                val result = TrelloClient.updateCard(
                    freshCard.trelloId!!,
                    token,
                    freshCard.name,
                    freshCard.rawDescription ?: freshCard.description,
                    listId
                )
                if (result.isSuccess) {
                    val updatedCard = freshCard.copy(isSynced = true)
                    db.appDao().updateCard(updatedCard)
                    Log.i(TAG, "Successfully updated Trello card: ${freshCard.name}")
                }
            }
        }
    }

    private suspend fun syncUnsyncedChecklistsAndItems(token: String) {
        val unsyncedChecklists = db.checklistDao().getUnsyncedChecklistsWithItems()
        if (unsyncedChecklists.isEmpty()) {
            Log.d(TAG, "No unsynced checklists or items to process.")
            return
        }
        Log.d(TAG, "Found ${unsyncedChecklists.size} unsynced checklists to process.")

        for (checklistWithItems in unsyncedChecklists) {
            var checklist = checklistWithItems.checklist
            val parentCard = db.appDao().getCardById(checklist.cardId)

            if (parentCard?.trelloId == null) {
                Log.w(
                    TAG,
                    "Skipping checklist sync for '${checklist.name}' because parent card is not synced."
                )
                continue
            }

            // Sync the checklist itself
            if (!checklist.isSynced) {
                if (checklist.pendingDelete) {
                    if (!checklist.trelloId.isNullOrBlank()) {
                        Log.d(
                            TAG,
                            "Sync: Deleting checklist '${checklist.name}' (Trello ID: ${checklist.trelloId})"
                        )
                        val result = TrelloClient.deleteChecklist(checklist.trelloId!!, token)
                        if (result.isSuccess) {
                            db.checklistDao().deleteChecklist(checklist.id)
                        }
                    }
                    // This checklist is being deleted, so no need to sync its items.
                    continue
                } else if (checklist.trelloId.isNullOrBlank()) {
                    Log.d(TAG, "Sync: Creating new checklist '${checklist.name}' on Trello.")
                    val result =
                        TrelloClient.createChecklist(parentCard.trelloId!!, token, checklist.name)
                    if (result.isSuccess) {
                        val json = result.getOrThrow()
                        val newTrelloId = json.getString("id")
                        Log.d(
                            TAG,
                            "Sync: Successfully created checklist '${checklist.name}'. New Trello ID: $newTrelloId"
                        )
                        val updatedChecklist = checklist.copy(
                            trelloId = newTrelloId,
                            isSynced = true
                        )
                        db.checklistDao().updateChecklist(updatedChecklist)
                        // This is the critical update to the in-memory variable for the item-syncing logic below.
                        checklist = updatedChecklist
                    } else {
                        Log.e(
                            TAG,
                            "Sync: Failed to create checklist '${checklist.name}' on Trello. Skipping item sync."
                        )
                        continue
                    }
                }
            }

            // Sync the items within the checklist
            val itemsToSync = checklistWithItems.items.filter { !it.isSynced }

            if (itemsToSync.isNotEmpty()) {
                Log.d(
                    TAG,
                    "Sync: Found ${itemsToSync.size} items to sync in checklist '${checklist.name}' (Trello ID: ${checklist.trelloId})."
                )
            }
            itemsToSync.forEach { item ->
                // Use the trelloId from the checklist object we already have in memory.
                val checklistTrelloId = checklist.trelloId
                if (checklistTrelloId == null) {
                    Log.w(
                        TAG,
                        "Skipping item sync for '${item.name}' because parent checklist is not synced."
                    )
                    return@forEach
                }

                if (item.pendingDelete) {
                    if (!item.trelloId.isNullOrBlank()) {
                        val result = TrelloClient.deleteChecklistItem(
                            checklistTrelloId,
                            item.trelloId!!,
                            token
                        )
                        if (result.isSuccess) {
                            db.checklistDao().deleteChecklistItem(item.id)
                        }
                    }
                } else if (item.trelloId.isNullOrBlank()) {
                    val result = TrelloClient.addChecklistItem(
                        checklistTrelloId,
                        token,
                        item.name,
                        item.state
                    )
                    if (result.isSuccess) {
                        val json = result.getOrThrow()
                        val newTrelloId = json.getString("id")
                        db.checklistDao().updateChecklistItem(
                            item.copy(
                                trelloId = newTrelloId,
                                isSynced = true
                            )
                        )
                    }
                } else { // Update existing item
                    val result = TrelloClient.updateCheckItem(
                        parentCard.trelloId!!,
                        item.trelloId!!,
                        item.name,
                        item.state,
                        token
                    )
                    if (result.isSuccess) {
                        db.checklistDao().updateChecklistItem(item.copy(isSynced = true))
                    }
                }
            }
        }
    }
}