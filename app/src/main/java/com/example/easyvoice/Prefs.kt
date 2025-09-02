package com.example.easyvoice

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.json.JSONObject

object Prefs {
    private val PREFS_NAME = "EasyCRMPrefs"
    private val KEY_TRELLO_AUTH = "isTrelloAuthenticated"
    private val KEY_TRELLO_TOKEN = "trelloToken"
    private val KEY_TRELLO_USER_ID = "trelloUserId"
    private val KEY_TRELLO_BOARD_ID = "trelloBoardId"
    private val KEY_TRELLO_LISTS = "trelloLists"
    private val KEY_FIRST_LAUNCH = "isFirstLaunch"
    private val KEY_TRELLO_BOARD_NAME = "trelloBoardName"
    private val KEY_LAST_RESTORE_TIMESTAMP = "lastRestoreTimestamp"
    const val KEY_SYNC_IN_PROGRESS = "isSyncing"
    private val TAG = "Prefs"

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun setTrelloAuthState(context: Context, isAuthenticated: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_TRELLO_AUTH, isAuthenticated).apply()
        Log.d(TAG, "Set Trello auth state: $isAuthenticated")
    }

    fun getTrelloAuthState(context: Context): Boolean {
        val isAuthenticated = getPrefs(context).getBoolean(KEY_TRELLO_AUTH, false)
        val token = getTrelloToken(context)
        val userId = getTrelloUserId(context)
        val valid = isAuthenticated && token?.isNotBlank() == true && userId?.isNotBlank() == true
        Log.d(TAG, "Trello auth state: isAuthenticated=$isAuthenticated, token=${token != null}, userId=${userId != null}, valid=$valid")
        return valid
    }

    fun setTrelloToken(context: Context, token: String) {
        getPrefs(context).edit().putString(KEY_TRELLO_TOKEN, token).apply()
        Log.d(TAG, "Set Trello token")
    }

    fun getTrelloToken(context: Context): String? {
        return getPrefs(context).getString(KEY_TRELLO_TOKEN, null)
    }

    fun setTrelloUserId(context: Context, userId: String) {
        getPrefs(context).edit().putString(KEY_TRELLO_USER_ID, userId).apply()
        Log.d(TAG, "Set Trello user ID: $userId")
    }

    fun getTrelloUserId(context: Context): String? {
        return getPrefs(context).getString(KEY_TRELLO_USER_ID, null)
    }

    fun setTrelloBoardId(context: Context, boardId: String) {
        getPrefs(context).edit().putString(KEY_TRELLO_BOARD_ID, boardId).apply()
        Log.d(TAG, "Set Trello board ID: $boardId")
    }

    fun getTrelloBoardId(context: Context): String? {
        return getPrefs(context).getString(KEY_TRELLO_BOARD_ID, null)
    }

    fun setTrelloBoardName(context: Context, boardName: String) {
        getPrefs(context).edit().putString(KEY_TRELLO_BOARD_NAME, boardName).apply()
        Log.d(TAG, "Set Trello board name: $boardName")
    }

    fun getTrelloBoardName(context: Context): String? {
        return getPrefs(context).getString(KEY_TRELLO_BOARD_NAME, null)
    }

    @Synchronized
    fun setTrelloLists(context: Context, lists: Map<String, String>) {
        val json = JSONObject(lists as Map<*, *>).toString()
        getPrefs(context).edit().putString(KEY_TRELLO_LISTS, json).apply()
        Log.d(TAG, "Saved Trello lists: $json")
    }

    @Synchronized
    fun getTrelloLists(context: Context): Map<String, String> {
        val jsonString = getPrefs(context).getString(KEY_TRELLO_LISTS, null)
        val lists = mutableMapOf<String, String>()
        if (jsonString != null) {
            try {
                val json = JSONObject(jsonString)
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    lists[key] = json.getString(key)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to parse Trello lists from Prefs", e)
            }
        }
        return lists
    }

    fun getTrelloListId(context: Context, listName: String): String? {
        val lists = getTrelloLists(context)
        return lists[listName]
    }

    fun setFirstLaunch(context: Context, isFirst: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_FIRST_LAUNCH, isFirst).apply()
        Log.d(TAG, "Set first launch: $isFirst")
    }

    fun isFirstLaunch(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_FIRST_LAUNCH, true)
    }

    fun setLastRestoreTimestamp(context: Context, timestamp: Long) {
        getPrefs(context).edit().putLong(KEY_LAST_RESTORE_TIMESTAMP, timestamp).apply()
    }

    fun getLastRestoreTimestamp(context: Context): Long {
        return getPrefs(context).getLong(KEY_LAST_RESTORE_TIMESTAMP, 0L)
    }

    @Synchronized
    fun setSyncInProgress(context: Context, inProgress: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_SYNC_IN_PROGRESS, inProgress).apply()
    }

    fun isSyncInProgress(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_SYNC_IN_PROGRESS, false)
    }
}