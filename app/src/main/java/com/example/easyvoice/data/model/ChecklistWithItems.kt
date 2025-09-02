package com.example.easyvoice.data.model

import androidx.room.Embedded
import androidx.room.Relation

data class ChecklistWithItems(
    @Embedded val checklist: Checklist,
    @Relation(
        parentColumn = "id",
        entityColumn = "checklistId",
        entity = ChecklistItem::class
    )
    val items: List<ChecklistItem>
)