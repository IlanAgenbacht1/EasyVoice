package com.example.easyvoice

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.BorderStroke
import com.example.easyvoice.ui.theme.cobalt
import kotlinx.coroutines.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import com.example.easyvoice.networking.TrelloClient

class LoginActivity : ComponentActivity() {
    private val authUrl = "https://trello.com/1/authorize?key=9b448f18e6408db6b98ac4dcebb13312&name=EasyVoice&expiration=never&response_type=token&scope=read,write&return_url=easyvoice://auth"
    private var isAuthenticating by mutableStateOf(false)
    private var trelloToken: String? = null
    private var trelloUserId: String? = null
    private var boards: List<TrelloClient.TrelloBoard>? = null
    private var selectedBoard: TrelloClient.TrelloBoard? = null
    private var errorMessage: String? by mutableStateOf(null)
    private var showBoardSelection by mutableStateOf(false)

    private val authLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        Log.d("LoginActivity", "Auth launcher result: code=${result.resultCode}, data=${result.data}")
        result.data?.data?.let { uri ->
            Log.d("LoginActivity", "Launcher URI: $uri")
            handleRedirectUri(uri)
        } ?: run {
            Log.w("LoginActivity", "No data in auth launcher result")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d("LoginActivity", "onCreate called with intent: $intent")
        TrelloClient.init(this.applicationContext)

        if (Prefs.getTrelloAuthState(this)) {
            val boardId = Prefs.getTrelloBoardId(this)
            if (boardId != null && boardId.isNotBlank()) {
                Log.d(
                    "LoginActivity",
                    "Already authenticated and board selected, launching MainActivity"
                )
                startActivity(Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                })
                finish()
                return
            }

            Log.d("LoginActivity", "Already authenticated, setting up Trello board")
            val token = Prefs.getTrelloToken(this) ?: ""
            val userId = Prefs.getTrelloUserId(this) ?: ""
            proceedToBoardSelection(token, userId)
            return
        }

        handleIntent(intent)
        setContent { LoginScreen(errorMessage = errorMessage, showBoardSelection = showBoardSelection, boards = boards, onBoardSelect = { board ->
            selectedBoard = board
            onBoardChosen()
        }) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        Log.d("LoginActivity", "onNewIntent called with intent: $intent")
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent?.data?.let { uri ->
            Log.d("LoginActivity", "Handling intent URI: $uri")
            if (uri.scheme == "easyvoice" && uri.host == "auth") {
                handleRedirectUri(uri)
            }
        }
    }

    private fun handleRedirectUri(uri: Uri) {
        val token = uri.fragment?.substringAfter("token=")?.substringBefore("&")?.takeIf { it.isNotBlank() }
        if (token != null) {
            Log.d("LoginActivity", "Captured token: $token")
            validateTrelloToken(token)
        } else {
            Log.w("LoginActivity", "No valid token in URI: $uri")
            isAuthenticating = false
            errorMessage = "No token found in redirect"
            updateContent()
        }
    }

    private fun validateTrelloToken(token: String) {
        isAuthenticating = true
        errorMessage = null
        updateContent()
        CoroutineScope(Dispatchers.Main).launch {
            TrelloClient.validateToken(token).fold(
                onSuccess = { userId ->
                    Log.d("LoginActivity", "Token validated, userId: $userId")
                    Prefs.setTrelloAuthState(this@LoginActivity, true)
                    Prefs.setTrelloToken(this@LoginActivity, token)
                    Prefs.setTrelloUserId(this@LoginActivity, userId)
                    proceedToBoardSelection(token, userId)
                },
                onFailure = { error ->
                    Log.e("LoginActivity", "Token validation error: ${error.message}")
                    isAuthenticating = false
                    errorMessage = "Invalid token: ${error.message}"
                    updateContent()
                }
            )
        }
    }

    private fun proceedToBoardSelection(token: String, userId: String) {
        trelloToken = token
        trelloUserId = userId
        CoroutineScope(Dispatchers.Main).launch {
            val boardsResult = withContext(Dispatchers.IO) { TrelloClient.getBoardsForUser(token, userId) }
            boardsResult.fold(
                onSuccess = { boardList: List<TrelloClient.TrelloBoard> ->
                    boards = boardList
                    showBoardSelection = true
                    isAuthenticating = false
                    updateContent()
                },
                onFailure = { error: Throwable ->
                    errorMessage = "Failed to fetch boards: ${error.message}"
                    showBoardSelection = false
                    updateContent()
                }
            )
        }
    }

    private fun onBoardChosen() {
        val boardId = selectedBoard?.id ?: return
        val boardName = selectedBoard?.name ?: return
        val token = trelloToken ?: return

        isAuthenticating = true
        updateContent()

        CoroutineScope(Dispatchers.Main).launch {
            TrelloClient.syncBoardLists(boardId, token).fold(
                onSuccess = {
                    Prefs.setTrelloBoardId(this@LoginActivity, boardId)
                    Prefs.setTrelloBoardName(this@LoginActivity, boardName)
                    TrelloClient.ensureTrelloWebhook(boardId, token)
                    startActivity(Intent(this@LoginActivity, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    })
                    finish()
                },
                onFailure = { error ->
                    errorMessage = "Board setup failed: ${error.message}"
                    isAuthenticating = false
                    updateContent()
                }
            )
        }
    }

    private fun updateContent() {
        setContent {
            LoginScreen(errorMessage = errorMessage, showBoardSelection = showBoardSelection, boards = boards, onBoardSelect = { board ->
                selectedBoard = board
                onBoardChosen()
            })
        }
    }

    @Composable
    fun LoginScreen(
        errorMessage: String? = null,
        showBoardSelection: Boolean = false,
        boards: List<TrelloClient.TrelloBoard>? = null,
        onBoardSelect: ((TrelloClient.TrelloBoard) -> Unit)? = null
    ) {
        var launchTrigger by remember { mutableStateOf(0L) }
        val gold = Color(0xFFD3AF37)
        val theme = Color(0xFF2D2D2E)

        MaterialTheme {
            if (isAuthenticating) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(cobalt)
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(
                        color = gold,
                        modifier = Modifier.size(48.dp)
                    )
                    Text(
                        text = if (showBoardSelection) "Setting up your board..." else "Authenticating...",
                        color = gold,
                        fontSize = 16.sp,
                        modifier = Modifier.padding(top = 16.dp)
                    )
                }
            } else if (showBoardSelection && boards != null) {
                BoardSelectionScreen(boards = boards, onBoardSelect = onBoardSelect!!, errorMessage = errorMessage)
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(cobalt)
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_launcher_foreground),
                        contentDescription = "App Logo",
                        modifier = Modifier
                            .size(120.dp)
                            .padding(bottom = 5.dp)
                    )

                    Text(
                        text = "Welcome to EasyCRM",
                        color = theme,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )

                    Text(
                        text = "Connect with Trello to get started",
                        color = theme,
                        fontSize = 16.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(bottom = 32.dp)
                    )

                    if (errorMessage != null) {
                        Text(
                            text = errorMessage,
                            color = Color.Red,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(bottom = 16.dp)
                        )
                    }

                    if (!isAuthenticating) {
                        Button(
                            onClick = {
                                isAuthenticating = true
                                Log.d("LoginActivity", "Launching Trello auth")
                                val customTabsIntent = CustomTabsIntent.Builder()
                                    .setShowTitle(true)
                                    .build()
                                customTabsIntent.launchUrl(this@LoginActivity, Uri.parse(authUrl))
                                authLauncher.launch(Intent(customTabsIntent.intent).apply {
                                    data = Uri.parse(authUrl)
                                    flags = Intent.FLAG_ACTIVITY_NO_HISTORY
                                })
                                launchTrigger = System.currentTimeMillis()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = theme,
                                contentColor = gold
                            )
                        ) {
                            Text(
                                text = "Connect with Trello",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    } else {
                        CircularProgressIndicator(
                            color = gold,
                            modifier = Modifier.size(48.dp)
                        )
                        Text(
                            text = "Authenticating...",
                            color = gold,
                            fontSize = 16.sp,
                            modifier = Modifier.padding(top = 16.dp)
                        )
                    }
                }
            }
        }
    }

    @Composable
    fun BoardSelectionScreen(
        boards: List<TrelloClient.TrelloBoard>,
        onBoardSelect: (TrelloClient.TrelloBoard) -> Unit,
        errorMessage: String? = null
    ) {
        val theme = Color(0xFF2D2D2E)
        val gold = Color(0xFFD3AF37)
        val context = LocalContext.current
        val selectedBoardId = remember { Prefs.getTrelloBoardId(context) }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(cobalt)
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Select Trello Board",
                color = theme,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = 24.dp)
            )
            if (errorMessage != null) {
                Text(
                    text = errorMessage,
                    color = Color.Red,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(bottom = 20.dp)
                )
            }
            boards.forEach { board ->
                val isActive = board.id == selectedBoardId
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                        .shadow(
                            if (isActive) 8.dp else 1.dp,
                            RoundedCornerShape(16.dp),
                            clip = false
                        )
                        .clip(RoundedCornerShape(16.dp))
                        .background(
                            if (isActive) gold.copy(alpha = 0.07f) else Color.Transparent,
                            RoundedCornerShape(16.dp)
                        )
                        .clickable { onBoardSelect(board) },
                    colors = CardDefaults.cardColors(containerColor = theme),
                    shape = RoundedCornerShape(16.dp),
                    border = if (isActive) BorderStroke(2.dp, gold) else null
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Text(
                            text = board.name,
                            color = gold,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        if (isActive) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "Selected board",
                                tint = gold,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}