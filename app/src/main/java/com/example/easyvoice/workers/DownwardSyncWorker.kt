package com.example.easyvoice.workers

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.easyvoice.Prefs
import com.example.easyvoice.data.db.AppDatabase
import com.example.easyvoice.data.model.Card
import com.example.easyvoice.data.model.Checklist
import com.example.easyvoice.data.model.ChecklistItem
import com.example.easyvoice.networking.OpenAIClient
import com.example.easyvoice.networking.TrelloClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import org.json.JSONObject

class DownwardSyncWorker(appContext: Context, workerParams: WorkerParameters) :
    CoroutineWorker(appContext, workerParams) {

    private val db = AppDatabase.getDatabase(appContext)!!
    private val openAIClient = OpenAIClient(appContext)
    private val TAG = "DownwardSyncWorker"

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        Log.i(TAG, "--- Downward Sync Started ---")

        try {
            val token = Prefs.getTrelloToken(applicationContext) ?: run {
                Log.e(TAG, "No Trello token, aborting downward sync.")
                return@withContext Result.failure()
            }
            val boardId = Prefs.getTrelloBoardId(applicationContext) ?: run {
                Log.e(TAG, "No Trello board ID, aborting downward sync.")
                return@withContext Result.failure()
            }

            // Fetch all lists on the board to map list IDs to names
            TrelloClient.syncBoardLists(boardId, token).getOrThrow()
            val listIdToNameMap =
                Prefs.getTrelloLists(applicationContext).entries.associateBy({ it.value }) { it.key }

            // Fetch all cards from the Trello board
            val cardsResult = TrelloClient.getCardsFromBoard(boardId, token)
            if (cardsResult.isFailure) {
                Log.e(TAG, "Failed to fetch cards from Trello board.")
                return@withContext Result.failure()
            }

            val trelloCards = cardsResult.getOrThrow()
            Log.d(TAG, "Fetched ${trelloCards.length()} cards from Trello.")

            val localCards = db.appDao().getAllCards().associateBy { it.trelloId }
            Log.d(TAG, "Found ${localCards.size} cards in local DB.")
            val trelloCardIds = (0 until trelloCards.length()).map {
                trelloCards.getJSONObject(it).getString("id")
            }.toSet()

            // Maps Trello Card ID to its Local DB ID
            val cardIdMap = mutableMapOf<String, Long>()

            // Iterate over Trello cards and sync them to the local DB
            val cardSyncJobs = (0 until trelloCards.length()).map { i ->
                async {
                    val trelloCard = trelloCards.getJSONObject(i)
                    val trelloCardId = trelloCard.getString("id")
                    val localCard = localCards[trelloCardId]

                    val trelloCardName = trelloCard.getString("name")
                    val listName = listIdToNameMap[trelloCard.getString("idList")] ?: "Unknown List"
                    val fullDescription = trelloCard.optString("desc", "")

                    val localId = if (localCard == null) {
                        // Card is new, save raw data without parsing.
                        Log.d(TAG, "Card '$trelloCardName' not in local DB. Storing raw data.")
                        val newCard = Card(
                            name = trelloCardName,
                            description = "",
                            entity = listName,
                            fields = JSONObject().toString(),
                            isSynced = true,
                            trelloId = trelloCardId,
                            timestamp = System.currentTimeMillis(),
                            rawDescription = fullDescription
                        )
                        db.appDao().insertCard(newCard)
                    } else {
                        // Card exists, check for updates.
                        val hasChanged = localCard.name != trelloCardName ||
                                localCard.entity != listName ||
                                localCard.rawDescription != fullDescription

                        if (hasChanged) {
                            Log.d(
                                TAG,
                                "Card '$trelloCardName' has changed. Updating local DB with raw data."
                            )
                            val updatedCard = localCard.copy(
                                name = trelloCardName,
                                entity = listName,
                                isSynced = true,
                                timestamp = System.currentTimeMillis(),
                                rawDescription = fullDescription
                            )
                            db.appDao().updateCard(updatedCard)
                        } else {
                            Log.d(TAG, "Card '$trelloCardName' is already up-to-date.")
                        }
                        localCard.id
                    }
                    cardIdMap[trelloCardId] = localId
                }
            }
            cardSyncJobs.awaitAll() // This ensures all card DB operations are complete

            // Now, sync checklists for all cards in parallel
            val checklistSyncJobs = trelloCardIds.map { trelloCardId ->
                async {
                    cardIdMap[trelloCardId]?.let {
                        syncChecklistsForCard(it, trelloCardId, token)
                    }
                }
            }
            checklistSyncJobs.awaitAll() // This ensures all checklist sync operations are complete

            // Section: Delete local cards that are no longer on Trello
            val localCardTrelloIds = localCards.keys.filterNotNull().toSet()
            val cardsToDelete = localCardTrelloIds - trelloCardIds
            if (cardsToDelete.isNotEmpty()) {
                Log.i(TAG, "Found ${cardsToDelete.size} local cards to delete.")
                cardsToDelete.forEach { trelloIdToDelete ->
                    localCards[trelloIdToDelete]?.let { cardToDelete ->
                        db.appDao().deleteCard(cardToDelete.id)
                        Log.d(
                            TAG,
                            "Deleted local card '${cardToDelete.name}' (Trello ID: $trelloIdToDelete)"
                        )
                    }
                }
            }

            Log.i(TAG, "--- Downward Sync Finished ---")
            Result.success()
        } catch (e: Exception) {
            Log.e(TAG, "DownwardSyncWorker error: ${e.message}", e)
            Result.failure()
        }
    }

    private suspend fun syncChecklistsForCard(
        localCardId: Long,
        trelloCardId: String,
        token: String
    ) {
        val checklistDao = db.checklistDao()

        // 1. Fetch data from both Trello and local DB
        val trelloChecklistsResult = TrelloClient.getChecklistsOnCard(trelloCardId, token)
        if (trelloChecklistsResult.isFailure) {
            Log.e(TAG, "Failed to fetch checklists for card $trelloCardId")
            return
        }
        val trelloChecklists = trelloChecklistsResult.getOrThrow()
        val localChecklists = checklistDao.getChecklistsWithItemsForCard(localCardId)
            .associateBy { it.checklist.trelloId }
        val trelloChecklistIds = (0 until trelloChecklists.length()).map {
            trelloChecklists.getJSONObject(it).getString("id")
        }.toSet()

        // 2. Sync Trello checklists to local DB
        for (i in 0 until trelloChecklists.length()) {
            val trelloChecklist = trelloChecklists.getJSONObject(i)
            val trelloChecklistId = trelloChecklist.getString("id")
            val localChecklistWithItems = localChecklists[trelloChecklistId]

            var currentLocalChecklistId: Long
            if (localChecklistWithItems == null) {
                // This checklist is new to us, create it
                val newChecklist = Checklist(
                    cardId = localCardId,
                    trelloId = trelloChecklistId,
                    name = trelloChecklist.getString("name"),
                    isSynced = true
                )
                currentLocalChecklistId = checklistDao.insertChecklist(newChecklist)
            } else {
                // Checklist exists, check for updates
                currentLocalChecklistId = localChecklistWithItems.checklist.id
                if (localChecklistWithItems.checklist.name != trelloChecklist.getString("name")) {
                    val updatedChecklist = localChecklistWithItems.checklist.copy(
                        name = trelloChecklist.getString("name"),
                        isSynced = true
                    )
                    checklistDao.updateChecklist(updatedChecklist)
                }
            }

            // Sync items for the current checklist
            val trelloItems = trelloChecklist.getJSONArray("checkItems")
            val localItems =
                localChecklistWithItems?.items?.associateBy { it.trelloId } ?: emptyMap()
            val trelloItemIds =
                (0 until trelloItems.length()).map { trelloItems.getJSONObject(it).getString("id") }
                    .toSet()

            for (j in 0 until trelloItems.length()) {
                val trelloItem = trelloItems.getJSONObject(j)
                val trelloItemId = trelloItem.getString("id")
                val localItem = localItems[trelloItemId]

                if (localItem == null) {
                    // New item, insert it
                    val newItem = ChecklistItem(
                        checklistId = currentLocalChecklistId,
                        trelloId = trelloItemId,
                        name = trelloItem.getString("name"),
                        state = trelloItem.getString("state"),
                        isSynced = true
                    )
                    checklistDao.insertChecklistItem(newItem)
                } else {
                    // Existing item, check for updates
                    if (localItem.name != trelloItem.getString("name") || localItem.state != trelloItem.getString(
                            "state"
                        )
                    ) {
                        val updatedItem = localItem.copy(
                            name = trelloItem.getString("name"),
                            state = trelloItem.getString("state"),
                            isSynced = true
                        )
                        checklistDao.updateChecklistItem(updatedItem)
                    }
                }
            }

            // Delete local items that are no longer on Trello
            val localItemTrelloIds = localItems.keys.filterNotNull().toSet()
            val itemsToDelete = localItemTrelloIds - trelloItemIds
            itemsToDelete.forEach { trelloIdToDelete ->
                localItems[trelloIdToDelete]?.let { checklistDao.deleteChecklistItem(it.id) }
            }
        }

        // 3. Delete local checklists that are no longer on Trello
        val localChecklistTrelloIds = localChecklists.keys.filterNotNull().toSet()
        val checklistsToDelete = localChecklistTrelloIds - trelloChecklistIds
        checklistsToDelete.forEach { trelloIdToDelete ->
            localChecklists[trelloIdToDelete]?.let { checklistDao.deleteChecklist(it.checklist.id) }
        }
    }
}