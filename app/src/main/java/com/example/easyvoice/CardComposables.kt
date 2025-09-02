package com.example.easyvoice

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun CompanyCard(
    actionTitle: String,
    name: String,
    type: String,
    tel: String,
    manager: String
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(10.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFD700)), // Gold
        shape = MaterialTheme.shapes.medium
    ) {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .fillMaxWidth()
        ) {
            Text(
                text = actionTitle,
                color = Color(0xFF003087), // Theme color
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(12.dp))
            CardRow(label = "Name:", value = name)
            Spacer(modifier = Modifier.height(8.dp))
            CardRow(label = "Type:", value = type)
            Spacer(modifier = Modifier.height(8.dp))
            CardRow(label = "Tel:", value = tel)
            Spacer(modifier = Modifier.height(8.dp))
            CardRow(label = "Manager:", value = manager)
        }
    }
}

@Composable
fun ContactCard(
    actionTitle: String,
    name: String,
    tel: String,
    email: String,
    position: String
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(10.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFD700)), // Gold
        shape = MaterialTheme.shapes.medium
    ) {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .fillMaxWidth()
        ) {
            Text(
                text = actionTitle,
                color = Color(0xFF003087), // Theme color
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(12.dp))
            CardRow(label = "Name:", value = name)
            Spacer(modifier = Modifier.height(8.dp))
            CardRow(label = "Tel:", value = tel)
            Spacer(modifier = Modifier.height(8.dp))
            CardRow(label = "Email:", value = email)
            Spacer(modifier = Modifier.height(8.dp))
            CardRow(label = "Position:", value = position)
        }
    }
}

@Composable
fun TicketCard(
    actionTitle: String,
    type: String,
    description: String,
    product: String?,
    user: String,
    companyName: String?,
    contactName: String?
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(10.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFD700)), // Gold
        shape = MaterialTheme.shapes.medium
    ) {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .fillMaxWidth()
        ) {
            Text(
                text = actionTitle,
                color = Color(0xFF003087), // Theme color
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(12.dp))
            CardRow(label = "Type:", value = type)
            Spacer(modifier = Modifier.height(8.dp))
            CardRow(label = "Description:", value = description)
            Spacer(modifier = Modifier.height(8.dp))
            CardRow(label = "Product:", value = product ?: "Unknown")
            Spacer(modifier = Modifier.height(8.dp))
            CardRow(label = "User:", value = user)
            Spacer(modifier = Modifier.height(8.dp))
            CardRow(label = "Company:", value = companyName ?: "Unknown")
            Spacer(modifier = Modifier.height(8.dp))
            CardRow(label = "Contact:", value = contactName ?: "Unknown")
        }
    }
}

@Composable
private fun CardRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = label,
            color = Color(0xFF003087), // Theme color
            fontSize = 16.sp,
            modifier = Modifier.width(100.dp)
        )
        Text(
            text = value,
            color = Color.White,
            fontSize = 16.sp,
            modifier = Modifier.weight(1f)
        )
    }
}