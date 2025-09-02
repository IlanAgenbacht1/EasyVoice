package com.example.easyvoice.networking

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.example.easyvoice.Prefs
import com.example.easyvoice.SyncManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

@SuppressLint("StaticFieldLeak")
object TrelloClient {
    private lateinit var API_KEY: String
    private val BASE_URL = "https://api.trello.com/1"
    private val client = OkHttpClient()
    private val JSON = "application/json; charset=utf-8".toMediaType()
    private val TAG = "TrelloClient"
    private val MAX_RETRIES = 3
    private val INITIAL_BACKOFF_MS = 1000L

    private lateinit var context: Context

    data class TrelloBoard(val id: String, val name: String)
    data class TrelloList(val id: String, val name: String)

    fun init(context: Context) {
        this.context = context.applicationContext
        val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        val sharedPrefs = EncryptedSharedPreferences.create(
            "TrelloPrefs",
            masterKeyAlias,
            context.applicationContext,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
        API_KEY = sharedPrefs.getString("trello_api_key", "9b448f18e6408db6b98ac4dcebb13312") ?: ""
    }

    fun saveApiKey(context: Context, apiKey: String) {
        val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        val sharedPrefs = EncryptedSharedPreferences.create(
            "TrelloPrefs",
            masterKeyAlias,
            context.applicationContext,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
        sharedPrefs.edit().putString("trello_api_key", apiKey).apply()
        API_KEY = apiKey
    }

    suspend fun switchBoard(context: Context, board: TrelloBoard, token: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            Prefs.setTrelloBoardId(context, board.id)
            Prefs.setTrelloBoardName(context, board.name)

            ensureTrelloWebhook(board.id, token)

            SyncManager.enqueueDownwardSync(context, isImmediate = true)

            Result.success(Unit)
        }

    suspend fun validateToken(token: String): Result<String> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$BASE_URL/members/me?key=$API_KEY&token=$token")
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: ""
                    val json = JSONObject(body)
                    if (json.has("id")) Result.success(json.getString("id"))
                    else {
                        Log.e(TAG, "Invalid Trello response")
                        Result.failure(Exception("Invalid Trello response"))
                    }
                } else {
                    Log.e(TAG, "Token validation error: ${response.code}")
                    Result.failure(Exception("Trello connection failed: ${response.code}"))
                }
            }
        } catch (e: IOException) {
            Log.e(TAG, "Network error: ${e.message}")
            Result.failure(Exception("Network error: ${e.message}"))
        }
    }

    suspend fun getUserDetails(token: String): Result<String> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$BASE_URL/members/me?key=$API_KEY&token=$token")
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: ""
                    val json = JSONObject(body)
                    val username = json.optString("fullName", "Unknown User")
                    Result.success(username)
                } else {
                    Log.e(TAG, "User details fetch error: ${response.code}")
                    Result.failure(Exception("Failed to fetch user details: ${response.code}"))
                }
            }
        } catch (e: IOException) {
            Log.e(TAG, "Network error fetching user details: ${e.message}")
            Result.failure(Exception("Network error: ${e.message}"))
        }
    }

    suspend fun ensureTrelloWebhook(boardId: String, token: String) = withContext(Dispatchers.IO) {
        // --- Start of new logic: Clean up old webhooks ---
        Log.d(TAG, "Ensuring webhook for board $boardId. First, cleaning up old webhooks.")
        val webhooksResult = getWebhooks(token)
        if (webhooksResult.isSuccess) {
            val webhooks = webhooksResult.getOrThrow()
            for (i in 0 until webhooks.length()) {
                val webhook = webhooks.getJSONObject(i)
                if (webhook.optString("idModel") == boardId) {
                    val webhookId = webhook.getString("id")
                    Log.d(
                        TAG,
                        "Found existing webhook ($webhookId) on board $boardId. Deleting it."
                    )
                    deleteWebhook(webhookId, token)
                }
            }
        } else {
            Log.w(
                TAG,
                "Could not retrieve existing webhooks, proceeding with creation anyway. ${webhooksResult.exceptionOrNull()?.message}"
            )
        }
        // --- End of new logic ---

        val webhookUrl =
            "https://us-central1-easycrm-48aeb.cloudfunctions.net/trelloWebhookListener"
        val requestBody = okhttp3.FormBody.Builder()
            .add("description", "EasyCRM board webhook")
            .add("callbackURL", webhookUrl)
            .add("idModel", boardId)
            .add("key", API_KEY)
            .add("token", token)
            .build()
        val request = okhttp3.Request.Builder()
            .url("https://api.trello.com/1/webhooks/")
            .post(requestBody)
            .build()
        try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    Log.d(TAG, "Webhook ensured for board $boardId")
                } else {
                    Log.w(
                        TAG,
                        "Webhook creation response: ${response.code} (May have failed if one still exists)"
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error ensuring webhook", e)
        }
    }

    private suspend fun getWebhooks(token: String): Result<JSONArray> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("$BASE_URL/tokens/$token/webhooks?key=$API_KEY")
                .get()
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: "[]"
                        Result.success(JSONArray(body))
                    } else {
                        Log.e(TAG, "Failed to get webhooks: ${response.code}")
                        Result.failure(Exception("Failed to get webhooks: ${response.code}"))
                    }
                }
            } catch (e: IOException) {
                Log.e(TAG, "Network error getting webhooks: ${e.message}")
                Result.failure(Exception("Network error getting webhooks: ${e.message}"))
            }
        }

    private suspend fun deleteWebhook(webhookId: String, token: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("$BASE_URL/webhooks/$webhookId?key=$API_KEY&token=$token")
                .delete()
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        Log.d(TAG, "Successfully deleted webhook: $webhookId")
                        Result.success(Unit)
                    } else {
                        Log.e(TAG, "Failed to delete webhook $webhookId: ${response.code}")
                        Result.failure(Exception("Failed to delete webhook: ${response.code}"))
                    }
                }
            } catch (e: IOException) {
                Log.e(TAG, "Network error deleting webhook: ${e.message}")
                Result.failure(Exception("Network error deleting webhook: ${e.message}"))
            }
        }

    suspend fun deleteChecklist(checklistId: String, token: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("$BASE_URL/checklists/$checklistId?key=$API_KEY&token=$token")
                .delete()
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        Log.d(TAG, "Successfully deleted checklist: $checklistId")
                        Result.success(Unit)
                    } else {
                        Log.e(TAG, "Failed to delete checklist $checklistId: ${response.code}")
                        Result.failure(Exception("Failed to delete checklist: ${response.code}"))
                    }
                }
            } catch (e: IOException) {
                Log.e(TAG, "Network error deleting checklist: ${e.message}")
                Result.failure(Exception("Network error deleting checklist: ${e.message}"))
            }
        }

    suspend fun deleteChecklistItem(
        checklistId: String,
        checkItemId: String,
        token: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$BASE_URL/checklists/$checklistId/checkItems/$checkItemId?key=$API_KEY&token=$token")
            .delete()
            .build()
        try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    Log.d(TAG, "Successfully deleted check item: $checkItemId")
                    Result.success(Unit)
                } else {
                    Log.e(TAG, "Failed to delete check item $checkItemId: ${response.code}")
                    Result.failure(Exception("Failed to delete check item: ${response.code}"))
                }
            }
        } catch (e: IOException) {
            Log.e(TAG, "Network error deleting check item: ${e.message}")
            Result.failure(Exception("Network error deleting check item: ${e.message}"))
        }
    }

    private suspend fun findExistingEasyCRMBoard(token: String, userId: String): Result<String?> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("$BASE_URL/members/$userId/boards?key=$API_KEY&token=$token&filter=open")
                .get()
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: ""
                        val boards = JSONArray(body)
                        for (i in 0 until boards.length()) {
                            val board = boards.getJSONObject(i)
                            if (board.getString("name").equals(
                                    "EasyCRM",
                                    ignoreCase = true
                                ) && !board.getBoolean("closed")
                            ) {
                                return@withContext Result.success(board.getString("id"))
                            }
                        }
                        Result.success(null)
                    } else {
                        Log.e(TAG, "Fetch boards error: ${response.code}")
                        Result.failure(Exception("Failed to fetch boards: ${response.code}"))
                    }
                }
            } catch (e: IOException) {
                Log.e(TAG, "Network error: ${e.message}")
                Result.failure(Exception("Network error: ${e.message}"))
            }
        }

    private suspend fun checkBoardExists(boardId: String, token: String): Result<Boolean> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("$BASE_URL/boards/$boardId?key=$API_KEY&token=$token")
                .get()
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    Result.success(response.isSuccessful)
                }
            } catch (e: IOException) {
                Log.e(TAG, "Network error: ${e.message}")
                Result.failure(Exception("Network error: ${e.message}"))
            }
        }

    suspend fun getCard(cardId: String, token: String): Result<JSONObject> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("$BASE_URL/cards/$cardId?key=$API_KEY&token=$token&fields=all")
                .get()
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: ""
                        Result.success(JSONObject(body))
                    } else {
                        Log.e(TAG, "Failed to fetch card: ${response.code}")
                        Result.failure(Exception("Failed to fetch card: ${response.code}"))
                    }
                }
            } catch (e: IOException) {
                Log.e(TAG, "Network error fetching card: ${e.message}")
                Result.failure(Exception("Network error: ${e.message}"))
            }
        }

    suspend fun createCard(
        listId: String,
        token: String,
        name: String,
        description: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val createCardJson = JSONObject().apply {
            put("name", name)
            put("desc", description)
            put("idList", listId)
        }

        val createCardRequest = Request.Builder()
            .url("$BASE_URL/cards?key=$API_KEY&token=$token")
            .post(createCardJson.toString().toRequestBody(JSON))
            .build()

        tryCreateCard(createCardRequest, name)
    }

    private suspend fun tryCreateCard(request: Request, cardName: String): Result<String> =
        withContext(Dispatchers.IO) {
            var attempt = 0
            while (attempt < MAX_RETRIES) {
                try {
                    client.newCall(request).execute().use { response ->
                        if (response.isSuccessful) {
                            val body = response.body?.string() ?: ""
                            val json = JSONObject(body)
                            if (json.has("id")) {
                                return@withContext Result.success(json.getString("id"))
                            } else {
                                Log.e(TAG, "Invalid card creation response for $cardName")
                                attempt++
                                if (attempt < MAX_RETRIES) delay(INITIAL_BACKOFF_MS * (1 shl attempt))
                            }
                        } else {
                            Log.e(TAG, "Card creation error for $cardName: ${response.code}")
                            attempt++
                            if (attempt < MAX_RETRIES) delay(INITIAL_BACKOFF_MS * (1 shl attempt))
                        }
                    }
                } catch (e: IOException) {
                    Log.e(TAG, "Network error creating card $cardName: ${e.message}")
                    attempt++
                    if (attempt < MAX_RETRIES) delay(INITIAL_BACKOFF_MS * (1 shl attempt))
                }
            }
            Result.failure(Exception("Failed to create card $cardName after $MAX_RETRIES attempts"))
        }

    suspend fun deleteCard(cardId: String, token: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("$BASE_URL/cards/$cardId?key=$API_KEY&token=$token")
                .delete()
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) Result.success(Unit)
                    else {
                        Log.e(TAG, "Delete error: ${response.code}")
                        Result.failure(Exception("Failed to delete card: ${response.code}"))
                    }
                }
            } catch (e: IOException) {
                Log.e(TAG, "Network error: ${e.message}")
                Result.failure(Exception("Network error: ${e.message}"))
            }
        }

    suspend fun updateCard(
        cardId: String,
        token: String,
        name: String? = null,
        description: String? = null,
        listId: String? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {

        val updateCardJson = JSONObject()
        name?.let { updateCardJson.put("name", it) }
        description?.let { updateCardJson.put("desc", it) }
        listId?.let { updateCardJson.put("idList", it) }

        if (updateCardJson.length() == 0) {
            return@withContext Result.success(Unit) // Nothing to update
        }

        val updateCardRequest = Request.Builder()
            .url("$BASE_URL/cards/$cardId?key=$API_KEY&token=$token")
            .put(updateCardJson.toString().toRequestBody(JSON))
            .build()

        try {
            client.newCall(updateCardRequest).execute().use { response ->
                if (response.isSuccessful) {
                    Result.success(Unit)
                } else {
                    Log.e(TAG, "Update error: ${response.code}")
                    Result.failure(Exception("Failed to update card: ${response.code}"))
                }
            }
        } catch (e: IOException) {
            Log.e(TAG, "Network error: ${e.message}")
            Result.failure(Exception("Network error: ${e.message}"))
        }
    }

    internal suspend fun addProductLabel(
        cardId: String,
        token: String,
        product: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val boardId = Prefs.getTrelloBoardId(context.applicationContext) ?: run {
            Log.e(TAG, "No board ID")
            return@withContext Result.failure(Exception("No board ID"))
        }

        // Check for existing labels on the board
        val existingLabelsRequest = Request.Builder()
            .url("$BASE_URL/boards/$boardId/labels?key=$API_KEY&token=$token")
            .get()
            .build()

        var labelId: String? = null
        try {
            client.newCall(existingLabelsRequest).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: ""
                    val labels = JSONArray(body)
                    for (i in 0 until labels.length()) {
                        val label = labels.getJSONObject(i)
                        val labelName = label.getString("name")
                        if (labelName.equals(product, ignoreCase = true)) {
                            labelId = label.getString("id")
                            Log.d(TAG, "Found existing label: $product, ID: $labelId")
                            break
                        }
                    }
                } else {
                    Log.e(TAG, "Fetch labels error: ${response.code}")
                    return@withContext Result.failure(Exception("Failed to fetch labels: ${response.code}"))
                }
            }
        } catch (e: IOException) {
            Log.e(TAG, "Network error fetching labels: ${e.message}")
            return@withContext Result.failure(Exception("Network error: ${e.message}"))
        }

        // If label doesn't exist, create it
        if (labelId == null) {
            val createLabelJson = JSONObject().apply {
                put("name", product)
                put("color", "blue")
                put("idBoard", boardId)
            }

            val createLabelRequest = Request.Builder()
                .url("$BASE_URL/labels?key=$API_KEY&token=$token")
                .post(createLabelJson.toString().toRequestBody(JSON))
                .build()

            try {
                client.newCall(createLabelRequest).execute().use { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: ""
                        val json = JSONObject(body)
                        if (json.has("id")) {
                            labelId = json.getString("id")
                            Log.d(TAG, "Created label: $product, ID: $labelId")
                        } else {
                            Log.e(TAG, "Invalid label creation response for $product")
                            return@withContext Result.failure(Exception("Invalid label creation response"))
                        }
                    } else {
                        Log.e(TAG, "Label creation error for $product: ${response.code}")
                        return@withContext Result.failure(Exception("Failed to create label: ${response.code}"))
                    }
                }
            } catch (e: IOException) {
                Log.e(TAG, "Network error creating label $product: ${e.message}")
                return@withContext Result.failure(Exception("Network error: ${e.message}"))
            }
        }

        // Check if the card already has the label
        val cardLabelsRequest = Request.Builder()
            .url("$BASE_URL/cards/$cardId/labels?key=$API_KEY&token=$token")
            .get()
            .build()

        try {
            client.newCall(cardLabelsRequest).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: ""
                    val cardLabels = JSONArray(body)
                    for (i in 0 until cardLabels.length()) {
                        if (cardLabels.getJSONObject(i).getString("id") == labelId) {
                            Log.d(TAG, "Card $cardId already has label $product")
                            return@withContext Result.success(Unit)
                        }
                    }
                } else {
                    Log.e(TAG, "Fetch card labels error: ${response.code}")
                    return@withContext Result.failure(Exception("Failed to fetch card labels: ${response.code}"))
                }
            }
        } catch (e: IOException) {
            Log.e(TAG, "Network error fetching card labels: ${e.message}")
            return@withContext Result.failure(Exception("Network error: ${e.message}"))
        }

        // Attach the label
        val attachLabelJson = JSONObject().apply {
            put("value", labelId)
        }
        val attachLabelRequest = Request.Builder()
            .url("$BASE_URL/cards/$cardId/idLabels?key=$API_KEY&token=$token")
            .post(attachLabelJson.toString().toRequestBody(JSON))
            .build()

        try {
            client.newCall(attachLabelRequest).execute().use { response ->
                if (response.isSuccessful) {
                    Log.d(TAG, "Attached label $product to card $cardId")
                    return@withContext Result.success(Unit)
                } else {
                    Log.e(
                        TAG,
                        "Label attach error for $product: ${response.code}, response: ${response.body?.string()}"
                    )
                    return@withContext Result.failure(Exception("Failed to attach label: ${response.code}"))
                }
            }
        } catch (e: IOException) {
            Log.e(TAG, "Network error attaching label $product: ${e.message}")
            return@withContext Result.failure(Exception("Network error: ${e.message}"))
        }
    }

    suspend fun getBoardsForUser(token: String, userId: String): Result<List<TrelloBoard>> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("$BASE_URL/members/$userId/boards?key=$API_KEY&token=$token&filter=open&fields=id,name")
                .get()
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: ""
                        val boardsArray = JSONArray(body)
                        val boards = mutableListOf<TrelloBoard>()
                        for (i in 0 until boardsArray.length()) {
                            val boardObject = boardsArray.getJSONObject(i)
                            if (!boardObject.optBoolean("closed", false)) {
                                boards.add(
                                    TrelloBoard(
                                        id = boardObject.getString("id"),
                                        name = boardObject.getString("name")
                                    )
                                )
                            }
                        }
                        Result.success(boards)
                    } else {
                        Log.e(TAG, "Fetch boards error: ${response.code}")
                        Result.failure(Exception("Failed to fetch boards: ${response.code}"))
                    }
                }
            } catch (e: IOException) {
                Log.e(TAG, "Network error fetching boards: ${e.message}")
                Result.failure(Exception("Network error fetching boards: ${e.message}"))
            }
        }

    suspend fun syncBoardLists(boardId: String, token: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("$BASE_URL/boards/$boardId/lists?key=$API_KEY&token=$token&filter=open&fields=id,name")
                .get()
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: ""
                        val listsArray = JSONArray(body)
                        val lists = mutableMapOf<String, String>()
                        for (i in 0 until listsArray.length()) {
                            val listObject = listsArray.getJSONObject(i)
                            lists[listObject.getString("name")] = listObject.getString("id")
                        }
                        Prefs.setTrelloLists(context.applicationContext, lists)
                        Log.d(TAG, "Successfully synced ${lists.size} lists for board $boardId")
                        Result.success(Unit)
                    } else {
                        Log.e(TAG, "Failed to fetch lists for board $boardId: ${response.code}")
                        Result.failure(Exception("Failed to fetch lists: ${response.code}"))
                    }
                }
            } catch (e: IOException) {
                Log.e(TAG, "Network error syncing lists: ${e.message}")
                Result.failure(Exception("Network error syncing lists: ${e.message}"))
            }
        }

    suspend fun getCardsFromBoard(boardId: String, token: String): Result<JSONArray> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("$BASE_URL/boards/$boardId/cards?key=$API_KEY&token=$token&fields=all")
                .get()
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: "[]"
                        Result.success(JSONArray(body))
                    } else {
                        Log.e(TAG, "Failed to fetch cards from board $boardId: ${response.code}")
                        Result.failure(Exception("Failed to fetch cards: ${response.code}"))
                    }
                }
            } catch (e: IOException) {
                Log.e(TAG, "Network error fetching cards from board: ${e.message}")
                Result.failure(Exception("Network error fetching cards from board: ${e.message}"))
            }
        }

    suspend fun getChecklistsOnCard(cardId: String, token: String): Result<JSONArray> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("$BASE_URL/cards/$cardId/checklists?key=$API_KEY&token=$token")
                .get()
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: "[]"
                        Result.success(JSONArray(body))
                    } else {
                        Log.e(TAG, "Failed to fetch checklists: ${response.code}")
                        Result.failure(Exception("Failed to fetch checklists: ${response.code}"))
                    }
                }
            } catch (e: IOException) {
                Log.e(TAG, "Network error fetching checklists: ${e.message}")
                Result.failure(Exception("Network error fetching checklists: ${e.message}"))
            }
        }

    suspend fun createChecklist(cardId: String, token: String, name: String): Result<JSONObject> =
        withContext(Dispatchers.IO) {
            val requestBody = JSONObject().apply {
                put("idCard", cardId)
                put("name", name)
                put("key", API_KEY)
                put("token", token)
            }

            val request = Request.Builder()
                .url("$BASE_URL/checklists")
                .post(requestBody.toString().toRequestBody(JSON))
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: "{}"
                        Result.success(JSONObject(body))
                    } else {
                        val errorBody = response.body?.string()
                        Log.e(
                            TAG,
                            "Failed to create checklist '$name': ${response.code} - $errorBody"
                        )
                        Result.failure(Exception("Failed to create checklist: ${response.code}"))
                    }
                }
            } catch (e: IOException) {
                Log.e(TAG, "Network error creating checklist '$name': ${e.message}")
                Result.failure(Exception("Network error creating checklist: ${e.message}"))
            }
        }

    suspend fun updateCheckItem(
        cardId: String,
        checkItemId: String,
        name: String,
        state: String,
        token: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val updateJson = JSONObject().apply {
            put("name", name)
            put("state", state)
        }

        val request = Request.Builder()
            .url("$BASE_URL/cards/$cardId/checkItem/$checkItemId?key=$API_KEY&token=$token")
            .put(updateJson.toString().toRequestBody(JSON))
            .build()

        try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    Result.success(Unit)
                } else {
                    Log.e(TAG, "Failed to update check item $checkItemId: ${response.code}")
                    Result.failure(Exception("Failed to update check item: ${response.code}"))
                }
            }
        } catch (e: IOException) {
            Log.e(TAG, "Network error updating check item $checkItemId: ${e.message}")
            Result.failure(Exception("Network error updating check item: ${e.message}"))
        }
    }

    suspend fun updateCheckItemState(
        cardId: String,
        checkItemId: String,
        state: String,
        token: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val updateJson = JSONObject().apply {
            put("state", state)
        }

        val request = Request.Builder()
            .url("$BASE_URL/cards/$cardId/checkItem/$checkItemId?key=$API_KEY&token=$token")
            .put(updateJson.toString().toRequestBody(JSON))
            .build()

        try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    Result.success(Unit)
                } else {
                    Log.e(TAG, "Failed to update check item: ${response.code}")
                    Result.failure(Exception("Failed to update check item: ${response.code}"))
                }
            }
        } catch (e: IOException) {
            Log.e(TAG, "Network error updating check item: ${e.message}")
            Result.failure(Exception("Network error updating check item: ${e.message}"))
        }
    }

    suspend fun addChecklistItem(
        checklistId: String,
        token: String,
        name: String,
        state: String = "incomplete"
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val checked = state == "complete"
        val requestBody = okhttp3.FormBody.Builder()
            .add("name", name)
            .add("checked", checked.toString())
            .add("key", API_KEY)
            .add("token", token)
            .build()

        val request = Request.Builder()
            .url("$BASE_URL/checklists/$checklistId/checkItems")
            .post(requestBody)
            .build()

        try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: "{}"
                    Log.d(TAG, "Successfully added check item: '$name' with state: '$state'")
                    Result.success(JSONObject(body))
                } else {
                    val errorBody = response.body?.string()
                    Log.e(
                        TAG,
                        "Failed to add check item '$name': ${response.code} - $errorBody"
                    )
                    Result.failure(Exception("Failed to add check item: ${response.code}"))
                }
            }
        } catch (e: IOException) {
            Log.e(TAG, "Network error adding check item '$name': ${e.message}")
            Result.failure(Exception("Network error adding check item: ${e.message}"))
        }
    }
}