package com.example.easyvoice.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "cards")
data class Card(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    var name: String,
    var description: String,
    var fields: String, // JSON string for dynamic fields
    var entity: String, // Lead, Meeting, Proposal, Won
    var isSynced: Boolean,
    var trelloId: String? = null,
    var pendingDelete: Boolean = false, // Soft delete flag
    var timestamp: Long = 0L,
    var pendingUpdateDetails: String? = null, // JSON string with update details
    var rawDescription: String? = null // The original, unmodified description from Trello
)