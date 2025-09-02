package com.example.easyvoice

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.easyvoice.ai.PreparedChange
import com.example.easyvoice.ai.VoiceCommandProcessor
import com.example.easyvoice.data.db.AppDatabase
import com.example.easyvoice.data.model.Activity
import com.example.easyvoice.data.model.Card
import com.example.easyvoice.data.model.CardStateSnapshot
import com.example.easyvoice.networking.TrelloClient
import com.example.easyvoice.workers.DownwardSyncWorker
import com.example.easyvoice.workers.SyncWorker
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale

sealed class UiState {
    object Idle : UiState()
    object Listening : UiState()
    object Processing : UiState()
    data class ShowConfirmation(val change: PreparedChange) : UiState()
}

data class EntityCardData(
    val name: String,
    val fields: String // JSON string for flexibility
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val _uiState = MutableStateFlow<UiState>(UiState.Idle)
    val uiState = _uiState.asStateFlow()

    private val voiceCommandProcessor = VoiceCommandProcessor(application)
    private val db = AppDatabase.getDatabase(application)
    private val gson = Gson()

    private val _transcriptionText = MutableStateFlow("")
    val transcriptionText = _transcriptionText.asStateFlow()

    private val _trelloUsername = MutableStateFlow("Loading...")
    val trelloUsername = _trelloUsername.asStateFlow()

    private val _trelloBoardName = MutableStateFlow("")
    val trelloBoardName = _trelloBoardName.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage = _snackbarMessage.asStateFlow()

    private val _timeoutProgress = MutableStateFlow(1.0f)
    val timeoutProgress = _timeoutProgress.asStateFlow()

    private var boardUpdateListener: ListenerRegistration? = null
    private val audioRecorderManager = AudioRecorderManager(application)
    private val TAG = "MainViewModel"

    private var confirmationJob: Job? = null
    private var downwardSyncDebounceJob: Job? = null

    init {
        fetchTrelloUsername()
        val boardId = Prefs.getTrelloBoardId(application)
        if (boardId != null) {
            setupBoardUpdateListener(boardId)
            val boardName = Prefs.getTrelloBoardName(application)
            if (boardName != null) {
                _trelloBoardName.value = boardName
            }
        }
    }

    private fun setupBoardUpdateListener(boardId: String) {
        boardUpdateListener?.remove() // Remove previous listener
        if (boardId.isBlank()) return

        val firestore = FirebaseFirestore.getInstance()
        boardUpdateListener = firestore.collection("trello-board-updates")
            .document(boardId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Firestore listener error", error)
                    return@addSnapshotListener
                }
                if (snapshot != null && snapshot.exists()) {
                    downwardSyncDebounceJob?.cancel()
                    downwardSyncDebounceJob = viewModelScope.launch {
                        Log.d(TAG, "Firestore update received. Debouncing for 5 seconds...")
                        delay(5000L) // 5-second debounce window
                        Log.i(TAG, "Debounce finished. Triggering downward sync.")
                        SyncManager.enqueueDownwardSync(getApplication())
                    }
                }
            }
        Log.d(TAG, "Firestore listener attached to board: $boardId")
    }

    override fun onCleared() {
        super.onCleared()
        boardUpdateListener?.remove() // Clean up the listener when ViewModel is destroyed
        audioRecorderManager.cleanup()
        Log.d(TAG, "ViewModel cleared, listener removed.")
    }

    private fun clearConfirmationState() {
        confirmationJob?.cancel()
        confirmationJob = null
        _transcriptionText.value = ""
        _uiState.value = UiState.Idle
    }

    private fun fetchTrelloUsername() {
        viewModelScope.launch {
            val token = Prefs.getTrelloToken(getApplication())
            if (token == null) {
                _trelloUsername.value = "Unknown User"
                return@launch
            }
            TrelloClient.getUserDetails(token).fold(
                onSuccess = { username -> _trelloUsername.value = username },
                onFailure = { error ->
                    Log.e("MainViewModel", "Failed to fetch Trello username: ${error.message}")
                    _trelloUsername.value = "Unknown User"
                }
            )
        }
    }

    fun snackbarShown() {
        _snackbarMessage.value = null
    }

    fun restoreActivity(activity: Activity) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                Log.d(
                    TAG,
                    "Restore requested for activity: ${activity.id} - ${activity.description}"
                )

                val history = db.cardHistoryDao().getCardHistoryByActivityId(activity.id)
                if (history == null) {
                    withContext(Dispatchers.Main) {
                        _snackbarMessage.value = "No history found to restore."
                    }
                    return@launch
                }

                val currentCard = history.cardTrelloId?.let { db.appDao().getCardByTrelloId(it) }
                if (currentCard == null) {
                    withContext(Dispatchers.Main) {
                        _snackbarMessage.value = "Cannot restore. Card no longer exists locally."
                    }
                    return@launch
                }

                val restoredState =
                    gson.fromJson(history.preChangeStateJson, CardStateSnapshot::class.java)

                db.withTransaction {
                    // 1. Overwrite the card with its historical state, preserving the local ID
                    val cardForUpdate = restoredState.card.copy(
                        id = currentCard.id,
                        trelloId = currentCard.trelloId,
                        isSynced = false
                    )
                    db.appDao().updateCard(cardForUpdate)

                    // 2. Mark all existing checklists for deletion
                    val checklistDao = db.checklistDao()
                    val currentChecklists = checklistDao.getChecklistsForCard(currentCard.id)
                    currentChecklists.forEach {
                        checklistDao.updateChecklist(
                            it.copy(
                                pendingDelete = true,
                                isSynced = false
                            )
                        )
                    }

                    // 3. Re-insert the historical checklists and items
                    restoredState.checklists.forEach { checklistWithItems ->
                        val restoredChecklist = checklistWithItems.checklist.copy(
                            id = 0,
                            cardId = currentCard.id,
                            isSynced = false,
                            pendingDelete = false
                        )
                        val newChecklistId = db.checklistDao().insertChecklist(restoredChecklist)

                        checklistWithItems.items.forEach { item ->
                            val restoredItem = item.copy(
                                id = 0,
                                checklistId = newChecklistId,
                                isSynced = false,
                                pendingDelete = false
                            )
                            db.checklistDao().insertChecklistItem(restoredItem)
                        }
                    }

                    // 4. Delete the activity we are restoring FROM and all subsequent activities for this card
                    history.cardTrelloId?.let {
                        db.activityDao().deleteActivitiesForCardAfter(it, activity.timestamp)
                        db.cardHistoryDao().deleteHistoryForCardAfter(it, activity.timestamp)
                    }
                    db.activityDao().deleteActivity(activity.id)


                    // 5. Log the restore action
                    db.activityDao().insertActivity(
                        Activity(description = "Restored card: ${restoredState.card.name}")
                    )
                }

                // 6. Enqueue a sync to push the changes to Trello
                SyncManager.enqueueUpwardSync(getApplication(), isImmediate = true)

            } catch (e: Exception) {
                Log.e(TAG, "Failed to restore activity ${activity.id}", e)
                withContext(Dispatchers.Main) {
                    _snackbarMessage.value = "Error during restore: ${e.message}"
                }
            }
        }
    }

    fun switchTrelloBoard(board: TrelloClient.TrelloBoard) {
        viewModelScope.launch {
            val context = getApplication<Application>().applicationContext
            val token = Prefs.getTrelloToken(context)
            if (token == null) {
                _snackbarMessage.value = "Authentication error. Please log in again."
                return@launch
            }

            val setupResult = withContext(Dispatchers.IO) {
                TrelloClient.switchBoard(context, board, token)
            }

            if (setupResult.isSuccess) {
                _trelloBoardName.value = board.name // Update board name
                // snackbar message on board switch removed
                // Reset the listener to the new board
                setupBoardUpdateListener(board.id)
            } else {
                _snackbarMessage.value = "Failed to switch to board ${board.name}"
            }
        }
    }

    fun startRecording() {
        _uiState.value = UiState.Listening
        audioRecorderManager.startRecording()
    }

    fun stopRecording() {
        _uiState.value = UiState.Processing
        audioRecorderManager.stopRecording(object : AudioRecorderManager.RecordingCallback {
            override fun onTranscriptionComplete(transcription: String?) {
                processTranscription(transcription)
            }

            override fun onError(error: String) {
                viewModelScope.launch {
                    _snackbarMessage.value = error
                    _uiState.value = UiState.Idle
                }
            }
        })
    }

    fun cancelRecording() {
        _uiState.value = UiState.Idle
        audioRecorderManager.cancelRecording()
    }

    fun processTranscription(fullTranscription: String?) {
        Log.d("MainViewModel", "Processing complete: $fullTranscription")

        if (fullTranscription == null) {
            Log.w("MainViewModel", "Transcription was null, returning to Idle")
            _uiState.value = UiState.Idle
            return
        }

        viewModelScope.launch {
            _transcriptionText.value = fullTranscription
            val startTime = System.currentTimeMillis()

            voiceCommandProcessor.prepareChange(fullTranscription)
                .flowOn(Dispatchers.IO)
                .collect { preparedChange ->
                    val elapsedTime = System.currentTimeMillis() - startTime
                    if (elapsedTime < 3000) {
                        delay(3000 - elapsedTime)
                    }

                    if (preparedChange is PreparedChange.Error) {
                        _snackbarMessage.value = preparedChange.message
                        clearConfirmationState() // Resets to Idle
                        return@collect
                    }

                    _uiState.value = UiState.ShowConfirmation(preparedChange)

                    val isFinal = when (preparedChange) {
                        is PreparedChange.Create -> true
                        is PreparedChange.Delete -> true
                        is PreparedChange.Update -> preparedChange.isFinal
                        is PreparedChange.Error -> false // Should not happen here
                    }

                    if (isFinal) {
                        startConfirmationTimeout()
                    }
                }
        }
    }

    private fun startConfirmationTimeout() {
        confirmationJob?.cancel()
        confirmationJob = viewModelScope.launch {
            var progress = 1.0f
            _timeoutProgress.value = progress
            val totalSteps = 1000 // for a 20-second timer with 20ms delay
            repeat(totalSteps) {
                delay(20) // Update every 20ms for a smoother animation
                progress -= (1.0f / totalSteps)
                _timeoutProgress.value = progress.coerceAtLeast(0f)
            }
            // Timeout action: Default to QUEUE
            if (this.isActive) {
                handleConfirmation(ConfirmationAction.QUEUE)
            }
        }
    }

    sealed class ConfirmationAction {
        object CONFIRM : ConfirmationAction()
        object CANCEL : ConfirmationAction()
        object QUEUE : ConfirmationAction()
    }

    fun handleConfirmation(action: ConfirmationAction) {
        val currentState = _uiState.value
        if (currentState !is UiState.ShowConfirmation) return

        confirmationJob?.cancel() // Stop the timeout

        viewModelScope.launch {
            when (action) {
                ConfirmationAction.CONFIRM -> {
                    val result = withContext(Dispatchers.IO) {
                        voiceCommandProcessor.executeChange(currentState.change)
                    }
                    if (result.lowercase(Locale.getDefault()).contains("error")) {
                        _snackbarMessage.value = result
                    }
                    clearConfirmationState()
                }

                ConfirmationAction.CANCEL -> {
                    clearConfirmationState()
                }

                ConfirmationAction.QUEUE -> {
                    // Here you would add logic to save the `PreparedChange`
                    clearConfirmationState()
                }
            }
        }
    }

    private fun formatActionText(intent: String, entity: String, cardName: String?): String {
        val actionIntent = when (intent) {
            "create" -> "Created"
            "update" -> "Updated"
            "delete" -> "Deleted"
            else -> "Processed"
        }
        val actionEntity =
            entity.substring(0, 1).uppercase(Locale.getDefault()) + entity.substring(1)

        return if (cardName != null && intent == "update") {
            "$actionIntent '$cardName' in $actionEntity"
        } else {
            "$actionIntent $actionEntity"
        }
    }
}