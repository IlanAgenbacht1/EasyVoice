package com.example.easyvoice.ai

import android.content.Context
import android.util.Log
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.easyvoice.Prefs
import com.example.easyvoice.SyncManager
import com.example.easyvoice.ai.prompts.CardCreationPrompts
import com.example.easyvoice.ai.prompts.CardUpdatePrompts
import com.example.easyvoice.ai.prompts.InitialAnalysisPrompts
import com.example.easyvoice.data.db.AppDatabase
import com.example.easyvoice.data.model.Activity
import com.example.easyvoice.data.model.Card
import com.example.easyvoice.data.model.CardHistory
import com.example.easyvoice.data.model.Checklist
import com.example.easyvoice.data.model.ChecklistItem
import com.example.easyvoice.networking.OpenAIClient
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

// Data classes for structured data passing
data class ExtractedData(
    val name: String,
    val description: String,
    val listName: String,
    val fields: JSONObject
)

data class IntentData(
    val intent: String,
    val listName: String
)

data class ProcessingContext(
    val extractedData: ExtractedData,
    val intentData: IntentData,
    val existingCard: Card?,
    val adjustedIntent: String
)

data class ProcessingResult(
    val result: String,
    val intent: String,
    val entityType: String,
    val records: JSONObject,
    val context: ProcessingContext
)

sealed class PreparedChange {
    data class Create(val newCard: Card) : PreparedChange()
    data class Update(
        val originalCard: Card,
        val updatedCard: Card,
        val detailedUpdates: JSONArray,
        val isFinal: Boolean = false
    ) :
        PreparedChange()

    data class Delete(val cardToDelete: Card) : PreparedChange()
    data class Error(val message: String, val intent: String = "error") : PreparedChange()
}

class VoiceCommandProcessor(private val context: Context) {
    private val db: AppDatabase = AppDatabase.getDatabase(context)!!
    private val openAIClient = OpenAIClient(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val TAG = "VoiceCommandProcessor"
    private val gson = Gson()

    fun prepareChange(transcription: String): Flow<PreparedChange> = channelFlow {
        Log.i(TAG, "--- Phase 1: Preparing Change (Flow) ---")
        try {
            val (intent, matchedCard) = analyze(transcription)
            val adjustedIntent = determineAdjustedIntent(intent, matchedCard)
            Log.d(
                TAG,
                "Original Intent: '$intent', Matched Card: '${matchedCard?.name}', Adjusted Intent: '$adjustedIntent'"
            )
            when (adjustedIntent) {
                "create" -> send(prepareCreate(transcription))
                "update" -> {
                    prepareUpdate(transcription, matchedCard!!).collect { send(it) }
                }
                "delete" -> send(PreparedChange.Delete(matchedCard!!))
                else -> send(PreparedChange.Error("Could not determine a valid action for a card that was not found."))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error during change preparation: ${e.message}", e)
            send(PreparedChange.Error("Error preparing change: ${e.message}"))
        }
    }

    suspend fun executeChange(change: PreparedChange): String {
        Log.i(TAG, "--- Phase 2: Executing Change (DB Operations Only) ---")
        return try {
            when (change) {
                is PreparedChange.Create -> executeCreate(change)
                is PreparedChange.Update -> executeUpdate(change)
                is PreparedChange.Delete -> executeDelete(change)
                is PreparedChange.Error -> "No action taken due to error: ${change.message}"
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error during change execution: ${e.message}", e)
            "Error executing change: ${e.message}"
        }
    }

    private suspend fun analyze(transcription: String): Pair<String, Card?> {
        Log.d(TAG, "Analyzing transcription: $transcription")
        val trelloLists = Prefs.getTrelloLists(context)
        if (trelloLists.isEmpty()) {
            throw IllegalStateException("Trello lists are not configured. Please select a board in Settings.")
        }
        val listNamesString = trelloLists.keys.joinToString(", ")

        val intentJson = openAIClient.makeChatRequest(
            InitialAnalysisPrompts.intentPrompt.replace("{list_names}", listNamesString)
                .replace("{transcription}", transcription)
        )
        Log.d(TAG, "Intent analysis AI response: $intentJson")
        val intent = intentJson.optString("intent", "create")
        Log.d(TAG, "Initial intent detected: $intent")

        var matchedCard: Card? = null
        if (intent == "update" || intent == "delete") {
            val allLocalCards = db.appDao().getAllCards().filter { it.name != "Transcription" }
            if (allLocalCards.isNotEmpty()) {
                val candidateJson = JSONArray()
                allLocalCards.forEach {
                    candidateJson.put(JSONObject().apply {
                        put("name", it.name)
                        put("description", it.description)
                    })
                }
                val selectionPrompt = InitialAnalysisPrompts.intelligentCardSelectionPrompt
                    .replace("{transcription}", transcription)
                    .replace("{candidate_cards_json}", candidateJson.toString())
                val selectionResult = openAIClient.makeChatRequest(selectionPrompt)
                Log.d(TAG, "Card selection AI response: $selectionResult")
                val bestMatchName = selectionResult.optString("best_match_name", null)
                matchedCard = allLocalCards.find { it.name == bestMatchName }
                Log.d(TAG, "AI selected card '$bestMatchName'. Matched card: ${matchedCard?.name}")
            }
        }
        return Pair(intent, matchedCard)
    }

    private fun determineAdjustedIntent(intent: String, existingCard: Card?): String {
        return when {
            intent == "create" && existingCard == null -> "create"
            intent == "create" && existingCard != null -> "update"
            intent == "update" && existingCard != null -> "update"
            intent == "update" && existingCard == null -> "create"
            intent == "delete" && existingCard != null -> "delete"
            intent == "delete" && existingCard == null -> "error"
            else -> "error"
        }
    }

    private suspend fun prepareCreate(transcription: String): PreparedChange {
        Log.i(TAG, "Preparing CREATE")
        val trelloLists = Prefs.getTrelloLists(context)
        val listNamesString = trelloLists.keys.joinToString(", ")

        val createJson = openAIClient.makeChatRequest(
            CardCreationPrompts.cardCreatePrompt.replace("{list_names}", listNamesString)
                .replace("{transcription}", transcription)
        )
        Log.d(TAG, "AI Create response: $createJson")
        val dataName = createJson.optString("name", "New Card")
        val dataDesc = createJson.optString("description", transcription)
        val dataListName = createJson.getString("listName")
        val dataFields = createJson.optJSONObject("fields") ?: JSONObject()

        var userContent = dataDesc
        if (dataFields.length() > 0) {
            val fieldsString = dataFields.keys().asSequence().map { key ->
                "- ${key.replaceFirstChar { it.uppercase() }}: ${dataFields.getString(key)}"
            }.joinToString("\n")
            userContent =
                if (userContent.isNotBlank()) "$userContent\n\n$fieldsString" else fieldsString
        }

        val (parsedDescription, parsedFields) = openAIClient.parseCardDescriptionWithAI(userContent)
        val finalFields = JSONObject(dataFields.toString())
        parsedFields.keys().forEach { key -> finalFields.put(key, parsedFields.get(key)) }

        val newCard = Card(
            name = dataName,
            description = parsedDescription,
            rawDescription = userContent,
            entity = dataListName,
            fields = finalFields.toString(),
            isSynced = false
        )
        return PreparedChange.Create(newCard)
    }

    private fun prepareUpdate(transcription: String, existingCard: Card): Flow<PreparedChange> =
        channelFlow {
            Log.i(TAG, "Preparing UPDATE for card: ${existingCard.name}")

            var cardToProcess = existingCard

            // JIT Parsing: Check if the card is unparsed (raw desc exists, but parsed fields are empty)
            if ((cardToProcess.description.isBlank() || cardToProcess.fields == "{}") && cardToProcess.rawDescription?.isNotBlank() == true) {
                Log.d(TAG, "Card '${cardToProcess.name}' requires just-in-time parsing.")
                val (parsedDescription, parsedFields) =
                    openAIClient.parseCardDescriptionWithAI(cardToProcess.rawDescription!!)
                cardToProcess = cardToProcess.copy(
                    description = parsedDescription,
                    fields = parsedFields.toString()
                )
                // Asynchronously persist the parsed data back to the DB for future use.
                scope.launch {
                    db.appDao().updateCard(cardToProcess)
                }
                Log.d(TAG, "Just-in-time parsing complete for '${cardToProcess.name}'.")
            }

            // Immediately send an initial state for the UI to show the card
            send(PreparedChange.Update(cardToProcess, cardToProcess.copy(), JSONArray()))

            val checklistDao = db.checklistDao()

            // Fetch checklists with all their items ONCE at the beginning.
            val localChecklists = checklistDao.getChecklistsWithItemsForCard(cardToProcess.id)
            val checklistsJson = JSONArray()
            localChecklists.forEach { checklistWithItems ->
                val itemsJson = JSONArray()
                checklistWithItems.items.forEach { item ->
                    itemsJson.put(JSONObject().apply {
                        put("name", item.name)
                        put("state", item.state)
                    })
                }
                checklistsJson.put(JSONObject().apply {
                    put("name", checklistWithItems.checklist.name)
                    put("items", itemsJson)
                })
            }

            val currentCardData = JSONObject().apply {
                put("name", cardToProcess.name)
                put("description", cardToProcess.rawDescription ?: cardToProcess.description)
                put("listName", cardToProcess.entity)
            }

            val cleaningPrompt =
                CardUpdatePrompts.commandCleaningPrompt.replace("{transcription}", transcription)
            val cleanedTranscription = openAIClient.makeChatRequestRaw(cleaningPrompt).trim()
            Log.d(TAG, "Command cleaning AI response: '$cleanedTranscription'")

            val analysisPrompt = CardUpdatePrompts.updateAnalysisPrompt
                .replace("{transcription}", cleanedTranscription)
                .replace("{current_card_data}", currentCardData.toString())
                .replace("{card_checklists}", checklistsJson.toString())
            val analysisResult = openAIClient.makeChatRequest(analysisPrompt)
            Log.d(TAG, "Update analysis AI response: $analysisResult")
            val rawInstructions = analysisResult.optJSONArray("updates")

            if (rawInstructions == null || rawInstructions.length() == 0) {
                send(
                    PreparedChange.Error(
                        "No changes needed for card: ${cardToProcess.name}",
                        "update"
                    )
                )
                return@channelFlow
            }

            val updatedCard = cardToProcess.copy()
            // Use a variable to hold the evolving state of the card description across instructions
            var currentContent = cardToProcess.rawDescription ?: cardToProcess.description
            val detailedUpdates = JSONArray()

            Log.d(
                TAG,
                "Deconstructing ${rawInstructions.length()} raw instructions into detailed DB actions..."
            )
            for (i in 0 until rawInstructions.length()) {
                val instruction = rawInstructions.getString(i)
                Log.d(TAG, "Deconstructing instruction #${i + 1}: '$instruction'")

                val categorizationPrompt =
                    CardUpdatePrompts.categorizationPrompt.replace("{instruction}", instruction)
                        .replace("{current_description}", currentContent)
                        .replace("{available_checklists}", checklistsJson.toString())
                val categoryResult = openAIClient.makeChatRequest(categorizationPrompt)
                Log.d(TAG, "Categorization AI response: $categoryResult")
                val updateType = categoryResult.getString("update_type")
                Log.d(TAG, "Instruction categorized as: $updateType")

                val detailedUpdate = JSONObject()
                when (updateType) {
                    "create_checklist" -> {
                        detailedUpdate.put("action", "create_checklist")
                        val parsed = openAIClient.makeChatRequest(
                            CardUpdatePrompts.checklistCreationParsingPrompt.replace(
                                "{instruction}",
                                instruction
                            )
                        )
                        Log.d(TAG, "Checklist creation parsing AI response: $parsed")
                        detailedUpdate.put("name", parsed.getString("checklistName"))

                        // Also parse items if they are mentioned in the same instruction
                        if (parsed.has("items")) {
                            val items = parsed.getJSONArray("items")
                            detailedUpdate.put("items", items)
                        }

                        detailedUpdates.put(detailedUpdate)
                    }

                    "delete_checklist" -> {
                        detailedUpdate.put("action", "delete_checklist")
                        val parsed = openAIClient.makeChatRequest(
                            CardUpdatePrompts.checklistDeletionParsingPrompt.replace(
                                "{instruction}",
                                instruction
                            )
                        )
                        Log.d(TAG, "Checklist deletion parsing AI response: $parsed")
                        detailedUpdate.put("name", parsed.getString("checklistName"))
                        detailedUpdates.put(detailedUpdate)
                    }

                    "remove_checklist_item" -> {
                        detailedUpdate.put("action", "remove_checklist_item")
                        val parsed = openAIClient.makeChatRequest(
                            CardUpdatePrompts.checklistItemDeletionParsingPrompt.replace(
                                "{instruction}",
                                instruction
                            ).replace("{card_checklists}", checklistsJson.toString())
                        )
                        Log.d(TAG, "Checklist item deletion parsing AI response: $parsed")
                        detailedUpdate.put("itemName", parsed.getString("itemName"))
                        detailedUpdate.put("checklistName", parsed.getString("checklistName"))
                        detailedUpdates.put(detailedUpdate)
                    }

                    "checklist" -> {
                        detailedUpdate.put("action", "checklist")
                        val parsed = openAIClient.makeChatRequest(
                            CardUpdatePrompts.checklistParsingPrompt.replace(
                                "{instruction}",
                                instruction
                            ).replace("{card_checklists}", checklistsJson.toString())
                        )
                        Log.d(TAG, "Checklist parsing AI response: $parsed")
                        detailedUpdate.put("itemName", parsed.getString("itemName"))
                        detailedUpdate.put("checklistName", parsed.getString("checklistName"))
                        detailedUpdate.put("state", parsed.getString("state"))
                        detailedUpdates.put(detailedUpdate)
                    }

                    "metadata" -> {
                        val parsed = openAIClient.makeChatRequest(
                            CardUpdatePrompts.metadataParsingPrompt.replace(
                                "{instruction}",
                                instruction
                            )
                        )
                        Log.d(TAG, "Metadata parsing AI response: $parsed")

                        if (parsed.has("name")) {
                            val newName = parsed.getString("name")
                            if (newName != updatedCard.name) {
                                detailedUpdates.put(JSONObject().apply {
                                    put("action", "metadata")
                                    put("field", "name")
                                    put("old", updatedCard.name)
                                    put("new", newName)
                                })
                                updatedCard.name = newName
                            }
                        }
                        if (parsed.has("listName")) {
                            val newEntity = parsed.getString("listName")
                            if (newEntity != updatedCard.entity) {
                                detailedUpdates.put(JSONObject().apply {
                                    put("action", "metadata")
                                    put("field", "list")
                                    put("old", updatedCard.entity)
                                    put("new", newEntity)
                                })
                                updatedCard.entity = newEntity
                            }
                        }
                    }
                    "document", "description", "formatting" -> {
                        // Handle document changes with evolving context: accumulate or replace as needed
                        detailedUpdate.put("action", "document")
                        val rawLocation = openAIClient.makeChatRequestRaw(
                            CardUpdatePrompts.locationExtractionPrompt.replace(
                                "{original_description}",
                                currentContent
                            ).replace("{instruction}", instruction)
                        )
                        val location = rawLocation.replace("```", "").removeSurrounding("\"").trim()

                        Log.d(TAG, "Location extraction AI response (Raw): '$rawLocation'")
                        Log.d(TAG, "Location extraction AI response (Cleaned): '$location'")

                        val newContent = openAIClient.makeChatRequestRaw(
                            CardUpdatePrompts.contentGenerationPrompt.replace(
                                "{original_full_description}",
                                currentContent
                            ).replace("{original_text_section}", location)
                                .replace("{instruction}", instruction)
                        )
                        Log.d(TAG, "Content generation AI response: '$newContent'")
                        Log.d(
                            TAG,
                            "[DOC_UPDATE] Before: '$currentContent'"
                        )
                        Log.d(
                            TAG,
                            "[DOC_UPDATE] Location: '$location' | New Content: '$newContent'"
                        )
                        // Update currentContent to reflect this document modification before handling the next
                        currentContent =
                            if (location.isBlank()) (currentContent + "\n\n" + newContent).trim() else {
                                // Use a regex to make replacement more robust against whitespace/line-ending differences
                                val pattern = Regex.escape(location).toRegex(
                                    setOf(
                                        RegexOption.MULTILINE,
                                        RegexOption.DOT_MATCHES_ALL
                                    )
                                )
                                pattern.replaceFirst(currentContent, newContent)
                            }
                        Log.d(TAG, "[DOC_UPDATE] After: '$currentContent'")
                        detailedUpdate.put("location", location)
                        detailedUpdate.put("newContent", newContent)
                        detailedUpdate.put(
                            "summary", if (location.isNotBlank())
                                "Changed section: \"$location\" → \"$newContent\""
                            else
                                "Added text: \"$newContent\""
                        )
                        detailedUpdates.put(detailedUpdate)
                    }
                }
                // After processing each instruction, send an updated state
                updatedCard.rawDescription = currentContent
                val (mainDesc, _) = openAIClient.parseCardDescriptionWithAI(currentContent)
                updatedCard.description = mainDesc
                send(PreparedChange.Update(cardToProcess, updatedCard.copy(), detailedUpdates))
            }

            // Detailed logging to capture data prepared for confirmation UI
            Log.d(
                TAG,
                "Final prepared detailed updates for UI (sent to confirmation screen):\n${
                    detailedUpdates.toString(2)
                }"
            )
            Log.i(
                TAG,
                "prepareUpdate PASS TO UI: originalCard=${gson.toJson(cardToProcess)}, updatedCard=${
                    gson.toJson(updatedCard)
                }, detailedUpdates=${detailedUpdates.toString(2)}"
            )

            send(PreparedChange.Update(cardToProcess, updatedCard, detailedUpdates, isFinal = true))
        }

    private suspend fun executeCreate(change: PreparedChange.Create): String {
        val newCard = change.newCard
        Log.i(TAG, "Executing CREATE for card: ${newCard.name}")
        val cardId = db.appDao().insertCard(newCard)
        Log.d(TAG, "Stored new card: ${newCard.name}, Local ID=$cardId, Entity=${newCard.entity}")

        val activityDetails = JSONObject().apply {
            put("description", newCard.rawDescription)
            put("fields", newCard.fields)
        }
        db.activityDao().insertActivity(
            Activity(
                description = "Created ${newCard.entity}: ${newCard.name}",
                details = activityDetails.toString()
            )
        )
        SyncManager.enqueueUpwardSync(context)
        return "Created card: ${newCard.name}"
    }

    private suspend fun executeUpdate(change: PreparedChange.Update): String {
        val originalCard = change.originalCard
        val updatedCard = change.updatedCard
        val detailedUpdates = change.detailedUpdates
        Log.i(TAG, "Executing UPDATE for card: ${originalCard.name}")

        val snapshot = db.appDao().getCardStateSnapshot(originalCard.id)
        val checklistDao = db.checklistDao()

        Log.d(TAG, "Executing ${detailedUpdates.length()} detailed DB instructions...")
        for (i in 0 until detailedUpdates.length()) {
            val update = detailedUpdates.getJSONObject(i)
            val action = update.getString("action")
            Log.d(TAG, "Executing DB action: $action, Details: $update")

            val localChecklists = checklistDao.getChecklistsWithItemsForCard(originalCard.id)

            when (action) {
                "create_checklist" -> {
                    val name = update.getString("name")
                    val newChecklist = Checklist(
                        cardId = originalCard.id,
                        name = name,
                        trelloId = null,
                        isSynced = false
                    )
                    val newChecklistId = checklistDao.insertChecklist(newChecklist)
                    Log.d(TAG, "DB: INSERTED checklist '$name' with ID $newChecklistId")

                    if (update.has("items")) {
                        val items = update.getJSONArray("items")
                        for (j in 0 until items.length()) {
                            val itemName = items.getString(j)
                            checklistDao.insertChecklistItem(
                                ChecklistItem(
                                    checklistId = newChecklistId,
                                    name = itemName,
                                    state = "incomplete",
                                    trelloId = null,
                                    isSynced = false
                                )
                            )
                            Log.d(TAG, "DB: INSERTED item '$itemName' into new checklist '$name'")
                        }
                    }
                }
                "delete_checklist" -> {
                    val name = update.getString("name")
                    val checklistToDelete = localChecklists.find {
                        it.checklist.name.equals(
                            name,
                            ignoreCase = true
                        )
                    }?.checklist
                    if (checklistToDelete != null) {
                        if (checklistToDelete.trelloId == null) checklistDao.deleteChecklist(
                            checklistToDelete.id
                        )
                        else checklistDao.updateChecklist(
                            checklistToDelete.copy(
                                pendingDelete = true,
                                isSynced = false
                            )
                        )
                        Log.d(TAG, "DB: MARKED FOR DELETE checklist '$name'")
                    }
                }
                "remove_checklist_item" -> {
                    val itemName = update.getString("itemName")
                    val checklistName = update.getString("checklistName")
                    val parent = localChecklists.find {
                        it.checklist.name.equals(
                            checklistName,
                            ignoreCase = true
                        )
                    }
                    val itemToDelete =
                        parent?.items?.find { it.name.equals(itemName, ignoreCase = true) }
                    if (itemToDelete != null) {
                        if (itemToDelete.trelloId == null) checklistDao.deleteChecklistItem(
                            itemToDelete.id
                        )
                        else checklistDao.updateChecklistItem(
                            itemToDelete.copy(
                                pendingDelete = true,
                                isSynced = false
                            )
                        )
                        Log.d(
                            TAG,
                            "DB: MARKED FOR DELETE item '$itemName' from checklist '$checklistName'"
                        )
                    }
                }
                "checklist" -> {
                    val itemName = update.getString("itemName")
                    val checklistName = update.getString("checklistName")
                    val state = update.getString("state")

                    // Fuzzy match the checklist name to handle slight variations
                    val parent = localChecklists.maxByOrNull {
                        fuzzyMatchScore(it.checklist.name, checklistName)
                    }

                    if (parent == null) {
                        Log.w(TAG, "DB: Could not find a suitable checklist for item '$itemName'.")
                        continue
                    }

                    Log.d(
                        TAG,
                        "DB: Matched checklist '${parent.checklist.name}' for item '$itemName'."
                    )

                    val itemToUpdate = parent.items.find {
                        it.name.equals(itemName, ignoreCase = true)
                    }

                    if (itemToUpdate != null) {
                        // Item exists, update it
                        val updated = itemToUpdate.copy(state = state, isSynced = false)
                        checklistDao.updateChecklistItem(updated)
                        // Also mark the parent checklist as unsynced
                        checklistDao.updateChecklist(parent.checklist.copy(isSynced = false))
                        Log.d(
                            TAG,
                            "DB: UPDATED item '${updated.name}' in checklist '${parent.checklist.name}' to state '${updated.state}'"
                        )
                    } else {
                        // Item does not exist, create it
                        val newItem = ChecklistItem(
                            checklistId = parent.checklist.id,
                            name = itemName,
                            state = state,
                            trelloId = null,
                            isSynced = false
                        )
                        checklistDao.insertChecklistItem(newItem)
                        // Also mark the parent checklist as unsynced
                        checklistDao.updateChecklist(parent.checklist.copy(isSynced = false))
                        Log.d(
                            TAG,
                            "DB: INSERTED item '$itemName' into checklist '${parent.checklist.name}'"
                        )
                    }
                }
            }
        }

        updatedCard.isSynced = false
        updatedCard.timestamp = System.currentTimeMillis()
        db.appDao().updateCard(updatedCard)
        Log.i(TAG, "Successfully scheduled update for local card: ${updatedCard.name}")

        val activityDetails = JSONObject().put("updates", detailedUpdates.toString())
        val newActivityId = db.activityDao().insertActivity(
            Activity(
                description = "Updated ${updatedCard.entity}: ${updatedCard.name}",
                details = activityDetails.toString()
            )
        )

        if (snapshot != null) {
            db.cardHistoryDao().insertCardHistory(
                CardHistory(
                    activityId = newActivityId,
                    cardTrelloId = originalCard.trelloId,
                    preChangeStateJson = gson.toJson(snapshot)
                )
            )
        }
        SyncManager.enqueueUpwardSync(context)
        return "Updated card: ${updatedCard.name}"
    }

    private suspend fun executeDelete(change: PreparedChange.Delete): String {
        val cardToDelete = change.cardToDelete
        Log.i(TAG, "Executing DELETE for card: ${cardToDelete.name}")

        val snapshot = db.appDao().getCardStateSnapshot(cardToDelete.id)

        cardToDelete.pendingDelete = true
        cardToDelete.isSynced = false
        cardToDelete.timestamp = System.currentTimeMillis()
        db.appDao().updateCard(cardToDelete)
        Log.i(TAG, "Marked card as pendingDelete for: ${cardToDelete.name}")

        val activityDetails = JSONObject().apply {
            put("name", cardToDelete.name)
            put("entity", cardToDelete.entity)
            put("trelloId", cardToDelete.trelloId)
        }
        val newActivityId = db.activityDao().insertActivity(
            Activity(
                description = "Deleted ${cardToDelete.entity}: ${cardToDelete.name}",
                details = activityDetails.toString()
            )
        )

        if (snapshot != null) {
            db.cardHistoryDao().insertCardHistory(
                CardHistory(
                    activityId = newActivityId,
                    cardTrelloId = cardToDelete.trelloId,
                    preChangeStateJson = gson.toJson(snapshot)
                )
            )
        }
        SyncManager.enqueueUpwardSync(context)
        return "Deleted card: ${cardToDelete.name}"
    }

    // Levenshtein distance based fuzzy matching
    private fun fuzzyMatchScore(s1: String, s2: String): Double {
        val longer = s1.lowercase()
        val shorter = s2.lowercase()
        val costs = IntArray(shorter.length + 1)
        for (i in 0..longer.length) {
            var lastValue = i
            for (j in 0..shorter.length) {
                if (i == 0) {
                    costs[j] = j
                } else {
                    if (j > 0) {
                        var newValue = costs[j - 1]
                        if (longer[i - 1] != shorter[j - 1]) {
                            newValue = Math.min(Math.min(newValue, lastValue), costs[j]) + 1
                        }
                        costs[j - 1] = lastValue
                        lastValue = newValue
                    }
                }
            }
            if (i > 0) {
                costs[shorter.length] = lastValue
            }
        }
        val distance = costs[shorter.length]
        return 1.0 - (distance.toDouble() / Math.max(s1.length, s2.length))
    }

    // Additional helper functions for UI integration
    fun getFormattedDataForUI(context: ProcessingContext): Map<String, String> {
        val allFields = mutableMapOf<String, String>()
        allFields["name"] = context.extractedData.name
        allFields["description"] = context.extractedData.description
        allFields["listName"] = context.extractedData.listName
        context.extractedData.fields.keys().forEach { key ->
            allFields[key] = context.extractedData.fields.getString(key)
        }
        return allFields
    }

    // For UI validation before processing
    fun validateExtractedData(data: ExtractedData): List<String> {
        val errors = mutableListOf<String>()

        if (data.name.isBlank()) {
            errors.add("Card name is required")
        }

        if (data.listName.isBlank()) {
            errors.add("List name is required")
        }

        val fields = data.fields
        val email = fields.optString("email", "")
        if (email.isNotBlank() && !android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            errors.add("Invalid email format")
        }

        return errors
    }
}