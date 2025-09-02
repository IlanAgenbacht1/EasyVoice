package com.example.easyvoice.data.model

import androidx.room.Embedded
import androidx.room.Relation
import com.example.easyvoice.data.model.Card
import com.example.easyvoice.data.model.ChecklistWithItems

data class CardStateSnapshot(
    @Embedded
    val card: Card,

    @Relation(
        parentColumn = "id",
        entityColumn = "cardId",
        entity = Checklist::class
    )
    val checklists: List<ChecklistWithItems>
)