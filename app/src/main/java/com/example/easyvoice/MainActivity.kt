package com.example.easyvoice

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.Icons
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalFocusManager
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.work.WorkManager
import com.example.easyvoice.ai.PreparedChange
import com.example.easyvoice.data.db.AppDatabase
import com.example.easyvoice.data.model.Activity
import com.example.easyvoice.networking.TrelloClient
import com.example.easyvoice.ui.theme.EasyVoiceTheme
import com.example.easyvoice.utils.diff_match_patch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    var boardList: List<TrelloClient.TrelloBoard>? by mutableStateOf(null)
    val showSettingsDialog = mutableStateOf(false)

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (!isGranted) {
            // Handle permission denial. For now, we just proceed.
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SyncManager.initialize(this)
        setupUi()
        checkAndRequestPermissions()
    }

    private fun checkAndRequestPermissions() {
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun setupUi() {
        setContent {
            EasyVoiceTheme {
                MainScreen(viewModel)
            }
        }
    }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Composable
    fun MainScreen(viewModel: MainViewModel) {
        val uiState by viewModel.uiState.collectAsState()
        val transcriptionText by viewModel.transcriptionText.collectAsState()
        val trelloBoardName by viewModel.trelloBoardName.collectAsState()
        val snackbarMessage by viewModel.snackbarMessage.collectAsState()
        val timeoutProgress by viewModel.timeoutProgress.collectAsState()
        val localSnackbarHostState = remember { SnackbarHostState() }
        val activity = LocalActivity.current
        val view = LocalView.current

        val gold = Color(0xFFD3AF37)
        val cobalt = Color(0xFF4492C6)
        val theme = Color(0xFF2D2D2E)

        if (!view.isInEditMode) {
            SideEffect {
                val window = (view.context as android.app.Activity).window
                window.statusBarColor = theme.toArgb()
            }

            LaunchedEffect(uiState) {
                val window = (view.context as android.app.Activity).window
                window.navigationBarColor = when (uiState) {
                    is UiState.Listening, is UiState.Processing -> gold.toArgb()
                    else -> cobalt.toArgb()
                }
            }
        }

        LaunchedEffect(snackbarMessage) {
            snackbarMessage?.let {
                localSnackbarHostState.showSnackbar(it)
                viewModel.snackbarShown()
            }
        }

        MainScreenContent(
            uiState = uiState,
            transcriptionText = transcriptionText,
            trelloBoardName = trelloBoardName,
            onStartRecording = { viewModel.startRecording() },
            onStopRecording = { viewModel.stopRecording() },
            onCancelRecording = { viewModel.cancelRecording() },
            onShowSettings = {
                CoroutineScope(Dispatchers.Main).launch {
                    val token = Prefs.getTrelloToken(this@MainActivity) ?: return@launch
                    val userId = Prefs.getTrelloUserId(this@MainActivity) ?: return@launch
                    val result =
                        withContext(Dispatchers.IO) { TrelloClient.getBoardsForUser(token, userId) }
                    result.onSuccess {
                        boardList = it
                        showSettingsDialog.value = true
                    }
                }
            },
            snackbarHostState = localSnackbarHostState,
            onRestoreActivity = { a -> viewModel.restoreActivity(a) },
            onHandleConfirmation = { action -> viewModel.handleConfirmation(action) },
            timeoutProgress = timeoutProgress
        )

        if (showSettingsDialog.value && boardList != null) {
            BoardSwitchDialog(
                boards = boardList!!,
                onBoardSelect = { selectedBoard ->
                    viewModel.switchTrelloBoard(selectedBoard)
                    showSettingsDialog.value = false
                },
                onRestoreActivity = { a ->
                    viewModel.restoreActivity(a)
                    showSettingsDialog.value = false
                },
                onDismiss = { showSettingsDialog.value = false }
            )
        }
    }
}

    @Composable
    fun MainScreenContent(
        uiState: UiState,
        transcriptionText: String,
        trelloBoardName: String,
        onStartRecording: () -> Unit,
        onStopRecording: () -> Unit,
        onCancelRecording: () -> Unit,
        onShowSettings: () -> Unit,
        snackbarHostState: SnackbarHostState,
        onRestoreActivity: (Activity) -> Unit,
        onHandleConfirmation: (MainViewModel.ConfirmationAction) -> Unit,
        timeoutProgress: Float
    ) {
        val cobalt = Color(0xFF4492C6)
        val gold = Color(0xFFD3AF37)
        val theme = Color(0xFF2D2D2E)
        var helpVisible by remember { mutableStateOf(false) }

        // --- State for record button animation ---
        var fabX by remember { mutableFloatStateOf(0f) }
        var fabY by remember { mutableFloatStateOf(0f) }
        var circleRadius by remember { mutableFloatStateOf(28f) }
        var circleVisible by remember { mutableStateOf(false) }
        val configuration = LocalConfiguration.current
        val screenWidth = configuration.screenWidthDp.toFloat()
        val screenHeight = configuration.screenHeightDp.toFloat()
        val maxRadius = remember(fabX, fabY) {
            if (fabX != 0f && fabY != 0f) calculateMaxRadius(
                screenWidth,
                screenHeight,
                fabX,
                fabY
            ) else 28f
        }

        // --- Animation Logic ---
        LaunchedEffect(uiState) {
            when (uiState) {
                UiState.Listening, UiState.Processing -> {
                    circleVisible = true
                    circleRadius = maxRadius
                }

                else -> { // Idle, Welcome, ShowConfirmation
                    circleRadius = 28f
                }
            }
        }

        val animatedRadius by animateFloatAsState(
            targetValue = circleRadius,
            animationSpec = tween(
                durationMillis = if (circleRadius > 28f) 600 else 300
            ),
            finishedListener = { radius ->
                if (radius == 28f && uiState !is UiState.Listening && uiState !is UiState.Processing) {
                    circleVisible = false
                }
            },
            label = ""
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(cobalt)
        ) {
            // --- Animated background circle ---
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(-1f)
            ) {
                if (circleVisible && fabX != 0f && fabY != 0f) {
                    drawCircle(
                        color = gold,
                        radius = animatedRadius,
                        center = Offset(fabX, fabY),
                        style = Fill
                    )
                }
            }

            when (uiState) {
                is UiState.Idle -> IdleScreen(onRestoreActivity)
                else -> { /* Other states are handled as overlays */
                }
            }

            // --- UI Overlays ---
            AnimatedVisibility(
                visible = uiState is UiState.ShowConfirmation,
                enter = scaleIn(animationSpec = tween(300)) + fadeIn(animationSpec = tween(300)),
                exit = scaleOut(animationSpec = tween(300)) + fadeOut(animationSpec = tween(300))
            ) {
                if (uiState is UiState.ShowConfirmation) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        ConfirmationCard(
                            change = (uiState as? UiState.ShowConfirmation)?.change ?: return@Box,
                            onConfirm = { onHandleConfirmation(MainViewModel.ConfirmationAction.CONFIRM) },
                            onCancel = { onHandleConfirmation(MainViewModel.ConfirmationAction.CANCEL) },
                            onQueue = { onHandleConfirmation(MainViewModel.ConfirmationAction.QUEUE) },
                            timeoutProgress = timeoutProgress
                        )
                    }
                }
            }

            // Processing and Listening indicators
            AnimatedVisibility(
                visible = uiState == UiState.Processing,
                enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.Center)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp)
                ) {
                    val transcriptionAvailable = transcriptionText.isNotEmpty()
                    val processingTextOffset by animateDpAsState(
                        targetValue = if (transcriptionAvailable) (-40).dp else 0.dp,
                        animationSpec = tween(durationMillis = 400, easing = EaseInOut),
                        label = ""
                    )

                    Text(
                        "Processing",
                        color = Color(0xFF2D2D2E),
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.offset(y = processingTextOffset)
                    )

                    val animatedTextLength by animateIntAsState(
                        targetValue = if (transcriptionText.isNotEmpty()) transcriptionText.length else 0,
                        animationSpec = tween(
                            durationMillis = (transcriptionText.length * 10).coerceAtMost(1000),
                            easing = LinearEasing
                        ),
                        label = ""
                    )

                    val displayedText = if (animatedTextLength > 0) transcriptionText.substring(
                        0,
                        animatedTextLength
                    ) else ""

                    val textAlpha by animateFloatAsState(
                        targetValue = if (transcriptionText.isNotEmpty()) 0.8f else 0f,
                        animationSpec = tween(delayMillis = 200, durationMillis = 400),
                        label = "textAlpha"
                    )

                    Text(
                        text = displayedText,
                        color = Color.White.copy(alpha = textAlpha),
                        fontSize = 18.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .offset(y = 30.dp)
                            .padding(top = 8.dp)
                    )
                }
            }

            AnimatedVisibility(
                visible = uiState == UiState.Listening, enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.Center)
            ) {
                Text("Listening", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            }

            // Layout for top bar and bottom action bar
            Box(modifier = Modifier.fillMaxSize()) {
                // Top Bar: Board Name (left), Sync Indicator (right)
                val isSyncing by SyncManager.isSyncing.collectAsState()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .padding(top = 16.dp, start = 16.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AnimatedVisibility(
                        visible = uiState is UiState.Idle && trelloBoardName.isNotEmpty(),
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        BoardNameDisplay(boardName = trelloBoardName)
                    }

                    AnimatedVisibility(
                        visible = isSyncing,
                        enter = fadeIn(),
                        exit = fadeOut(),
                    ) {
                        // This row ensures the spacer and indicator appear/disappear together
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Spacer(modifier = Modifier.width(8.dp))
                            SyncIndicator()
                        }
                    }
                }

                // Bottom Row for action buttons
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 50.dp)
                        .align(Alignment.BottomCenter),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Help Button (Idle state only)
                    if (uiState is UiState.Idle) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .wrapContentSize(Alignment.BottomStart)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .shadow(elevation = 8.dp, shape = CircleShape)
                                    .clip(CircleShape)
                                    .background(theme, CircleShape)
                                    .pointerInput(Unit) {
                                        detectTapGestures(
                                            onPress = {
                                                helpVisible = true
                                                tryAwaitRelease()
                                                helpVisible = false
                                            }
                                        )
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.icon_help),
                                    contentDescription = "Help",
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }

                    // Voice note button (centered)
                    if (uiState is UiState.Idle || uiState is UiState.Listening) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .wrapContentSize(Alignment.BottomCenter)
                        ) {
                            VoiceNoteButton(
                                onStartRecording = onStartRecording,
                                onStopRecording = onStopRecording,
                                onCancelRecording = onCancelRecording,
                                setFabPosition = { x, y -> fabX = x; fabY = y },
                                modifier = Modifier
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }

                    // Settings Button (Idle state only)
                    if (uiState is UiState.Idle) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .wrapContentSize(Alignment.BottomEnd)
                        ) {
                            IconButton(
                                onClick = onShowSettings,
                                modifier = Modifier
                                    .size(56.dp)
                                    .shadow(elevation = 8.dp, shape = CircleShape)
                                    .clip(CircleShape)
                                    .background(theme, CircleShape)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Settings,
                                    contentDescription = "Settings",
                                    tint = Color.White,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }

            AnimatedVisibility(
                visible = helpVisible,
                enter = fadeIn(animationSpec = tween(200)),
                exit = fadeOut(animationSpec = tween(200))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.7f))
                        .pointerInput(Unit) {
                            detectTapGestures { helpVisible = false }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth(0.9f)
                            .clickable(
                                onClick = {},
                                enabled = true
                            )
                            .shadow(elevation = 12.dp, shape = RoundedCornerShape(24.dp)),
                        shape = RoundedCornerShape(24.dp),
                        color = theme,
                        border = BorderStroke(1.dp, gold.copy(alpha = 0.5f))
                    ) {
                        Column(modifier = Modifier.padding(24.dp)) {
                            Text(
                                text = "How to Use EasyVoice",
                                fontWeight = FontWeight.Bold,
                                color = gold,
                                fontSize = 22.sp,
                                modifier = Modifier
                                    .padding(bottom = 16.dp)
                                    .align(Alignment.CenterHorizontally)
                            )
                            Text(
                                buildAnnotatedString {
                                    withStyle(style = SpanStyle(color = Color.White.copy(alpha = 0.9f))) {
                                        append("1. Press and hold the record button to start recording your command.\n\n")
                                        append("2. Release the button to start processing.\n\n")
                                        append("3. A confirmation card will appear with the proposed changes:\n\n")
                                    }
                                    withStyle(
                                        style = SpanStyle(
                                            color = gold,
                                            fontWeight = FontWeight.Bold
                                        )
                                    ) { append("   • Swipe up") }
                                    withStyle(style = SpanStyle(color = Color.White.copy(alpha = 0.9f))) {
                                        append(
                                            " to confirm the changes.\n"
                                        )
                                    }
                                    withStyle(
                                        style = SpanStyle(
                                            color = gold,
                                            fontWeight = FontWeight.Bold
                                        )
                                    ) { append("   • Swipe right") }
                                    withStyle(style = SpanStyle(color = Color.White.copy(alpha = 0.9f))) {
                                        append(
                                            " to cancel the action.\n"
                                        )
                                    }
                                    withStyle(
                                        style = SpanStyle(
                                            color = gold,
                                            fontWeight = FontWeight.Bold
                                        )
                                    ) { append("   • Swipe left") }
                                    withStyle(style = SpanStyle(color = Color.White.copy(alpha = 0.9f))) {
                                        append(
                                            " to queue it for later."
                                        )
                                    }
                                },
                                lineHeight = 22.sp
                            )
                        }
                    }
                }
            }
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 10.dp)
            )
        }
    }


    @Composable
    fun BoardNameDisplay(boardName: String) {
        val theme = Color(0xFF2D2D2E)
        val gold = Color(0xFFD3AF37)
        var isExpanded by remember(boardName) { mutableStateOf(false) }
        var isTruncated by remember(boardName) { mutableStateOf(false) }

        if (boardName.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .shadow(elevation = 3.dp, shape = RoundedCornerShape(16.dp), clip = false)
                    .background(theme, RoundedCornerShape(16.dp))
                    .animateContentSize(animationSpec = tween(300))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null, // Disable ripple
                        enabled = isTruncated || isExpanded
                    ) {
                        isExpanded = !isExpanded
                    }
            ) {
                Text(
                    text = boardName,
                    color = gold,
                    fontSize = 17.sp, // Matching recent activity title
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    maxLines = if (isExpanded) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { textLayoutResult ->
                        isTruncated = textLayoutResult.hasVisualOverflow
                    }
                )
            }
        }
    }


    @Composable
    fun SyncIndicator() {
        Box(
            modifier = Modifier
                .shadow(elevation = 3.dp, shape = RoundedCornerShape(16.dp), clip = false)
                .background(
                    Color(0xFF2D2D2E).copy(alpha = 0.8f),
                    RoundedCornerShape(16.dp)
                )
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = Color.White,
                    strokeWidth = 2.dp
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Syncing",
                    color = Color.White,
                    fontSize = 14.sp
                )
            }
        }
    }

    @Composable
    fun ConfirmationCard(
        change: PreparedChange,
        onConfirm: () -> Unit,
        onCancel: () -> Unit,
        onQueue: () -> Unit,
        timeoutProgress: Float
    ) {
        val gold = Color(0xFFD3AF37)
        val theme = Color(0xFF2D2D2E)
        val scope = rememberCoroutineScope()
        val offsetX = remember { Animatable(0f) }
        val offsetY = remember { Animatable(0f) }

        val configuration = LocalConfiguration.current
        val density = LocalDensity.current
        val screenWidthPx = with(density) { configuration.screenWidthDp.dp.toPx() }
        val screenHeightPx = with(density) { configuration.screenHeightDp.dp.toPx() }

        var isDragLocked by remember { mutableStateOf(false) }
        var isVerticalDrag by remember { mutableStateOf(false) }

        val (card, title, tint, isFinal) = when (change) {
            is PreparedChange.Create -> Triple(change.newCard, "New Card", gold) to true
            is PreparedChange.Update -> Triple(
                change.updatedCard,
                "Update Card",
                gold
            ) to change.isFinal

            is PreparedChange.Delete -> Triple(
                change.cardToDelete,
                "Delete Card",
                Color.Red
            ) to true
            is PreparedChange.Error -> return
        }.let { (triple, final) ->
            val (card, title, tint) = triple
            Quad(card, title, tint, final)
        }

        val alpha = if (isDragLocked) {
            val dragDistance = if (isVerticalDrag) abs(offsetY.value) else abs(offsetX.value)
            val screenDim = if (isVerticalDrag) screenHeightPx else screenWidthPx
            (1f - (dragDistance / screenDim) * 4f).coerceIn(0f, 1f)
        } else {
            1f
        }

        val cardModifier = if (isFinal) {
            Modifier.pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { isDragLocked = false },
                    onDragEnd = {
                        scope.launch {
                            val x = offsetX.value
                            val y = offsetY.value
                            when {
                                y < -200 && isVerticalDrag -> {
                                    launch { offsetY.animateTo(-screenHeightPx, tween(300)) }
                                    onConfirm()
                                }

                                x > 250 && !isVerticalDrag -> {
                                    launch { offsetX.animateTo(screenWidthPx, tween(300)) }
                                    onCancel()
                                }

                                x < -250 && !isVerticalDrag -> {
                                    launch { offsetX.animateTo(-screenWidthPx, tween(300)) }
                                    onQueue()
                                }

                                else -> {
                                    launch { offsetX.animateTo(0f, tween(300)) }
                                    launch { offsetY.animateTo(0f, tween(300)) }
                                }
                            }
                        }
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        scope.launch {
                            if (!isDragLocked) {
                                isDragLocked = true
                                isVerticalDrag = abs(dragAmount.y) > abs(dragAmount.x)
                            }
                            if (isVerticalDrag) {
                                offsetY.snapTo(offsetY.value + dragAmount.y)
                            } else {
                                offsetX.snapTo(offsetX.value + dragAmount.x)
                            }
                        }
                    }
                )
            }
        } else {
            Modifier
        }

        Box(modifier = cardModifier) {
            Card(
                modifier = Modifier
                    .offset { IntOffset(offsetX.value.roundToInt(), offsetY.value.roundToInt()) }
                    .widthIn(max = (configuration.screenWidthDp * 0.8f).dp)
                    .heightIn(max = (configuration.screenHeightDp * 0.7f).dp) // Set a max height
                    .align(Alignment.Center)
                    .graphicsLayer(alpha = alpha),
                colors = CardDefaults.cardColors(containerColor = theme),
                elevation = CardDefaults.cardElevation(8.dp),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, tint)
            ) {
                Column(
                    modifier = Modifier
                        .padding(20.dp)
                        .animateContentSize(animationSpec = tween(durationMillis = 300))
                ) {
                    Text(title, fontWeight = FontWeight.Bold, fontSize = 22.sp, color = tint, modifier = Modifier.padding(bottom = 12.dp))
                    Text(card.name, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Color.White, modifier = Modifier.padding(bottom = 12.dp))

                    // Scrollable content area
                    androidx.compose.foundation.lazy.LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                        when (change) {
                            is PreparedChange.Create -> {
                                item {
                                    Text("A new card will be created with this name.", color = Color.White.copy(alpha = 0.9f))
                                }
                            }
                            is PreparedChange.Update -> {
                                if (change.detailedUpdates.length() > 0) {
                                    item {
                                        Text(
                                            "Proposed Changes:",
                                            fontWeight = FontWeight.Bold,
                                            color = gold,
                                            modifier = Modifier.padding(bottom = 8.dp)
                                        )
                                    }
                                    items(change.detailedUpdates.length()) { index ->
                                        val update = change.detailedUpdates.getJSONObject(index)
                                        val action = update.optString("action")
                                        if (action == "document") {
                                            val oldContent = update.optString("location", "")
                                            val newContent = update.optString("newContent", "")
                                            DiffView(oldText = oldContent, newText = newContent)
                                        } else {
                                            Text(
                                                text = formatSimpleUpdate(update),
                                                fontSize = 14.sp,
                                                color = gold.copy(alpha = 0.9f),
                                                lineHeight = 20.sp,
                                                modifier = Modifier.padding(bottom = 8.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            is PreparedChange.Delete -> {
                                item {
                                    Text("This card will be permanently deleted.", color = Color.White.copy(alpha = 0.9f))
                                }
                            }
                            is PreparedChange.Error -> {}
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Timeout indicator
                    Box(
                        modifier = Modifier
                            .align(Alignment.End)
                            .padding(bottom = 4.dp, end = 4.dp)
                    ) {
                        if (isFinal) {
                            Canvas(modifier = Modifier.size(32.dp)) {
                                drawArc(
                                    color = tint,
                                    startAngle = -90f,
                                    sweepAngle = 360 * timeoutProgress,
                                    useCenter = false,
                                    style = Stroke(width = 8f, cap = StrokeCap.Round)
                                )
                            }
                        } else {
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                color = tint.copy(alpha = 0.8f),
                                strokeWidth = 3.dp
                            )
                        }
                    }
                }
            }
        }
    }

    data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private fun formatSimpleUpdate(update: JSONObject): String {
        val action = update.optString("action", "")
        return when (action) {
            "create_checklist" -> {
                val name = update.optString("name", "N/A")
                "Create checklist: '$name'"
            }
            "delete_checklist" -> {
                val name = update.optString("name", "N/A")
                "Delete checklist: '$name'"
            }
            "remove_checklist_item" -> {
                val itemName = update.optString("itemName", "N/A")
                val checklistName = update.optString("checklistName", "N/A")
                "Remove '$itemName' from '$checklistName'"
            }
            "checklist" -> {
                val itemName = update.optString("itemName", "N/A")
                val checklistName = update.optString("checklistName", "N/A")
                val state = update.optString("state", "N/A")
                "Set '$itemName' in '$checklistName' to '$state'"
            }
            "metadata" -> {
                val field = update.optString("field", "N/A")
                val oldValue = update.optString("old", "N/A")
                val newValue = update.optString("new", "N/A")
                "Change $field from '$oldValue' to '$newValue'"
            }
            else -> "Perform an update" // Fallback
        }
    }

    @Composable
    fun DiffView(oldText: String, newText: String) {
        val removedColor = Color.Red.copy(alpha = 0.2f)
        val addedColor = Color.Green.copy(alpha = 0.2f)

        val diffText = buildAnnotatedString {
            val dmp = diff_match_patch()
            val diffs = dmp.diff_main(oldText, newText)
            dmp.diff_cleanupSemantic(diffs)

            diffs.forEach { diff ->
                when (diff.operation) {
                    diff_match_patch.Operation.DELETE -> {
                        withStyle(
                            style = SpanStyle(
                                background = removedColor,
                                color = Color.White.copy(alpha = 0.7f)
                            )
                        ) {
                            append(diff.text)
                        }
                    }
                    diff_match_patch.Operation.INSERT -> {
                        withStyle(style = SpanStyle(background = addedColor, color = Color.White)) {
                            append(diff.text)
                        }
                    }
                    diff_match_patch.Operation.EQUAL -> {
                        withStyle(style = SpanStyle(color = Color.White.copy(alpha = 0.9f))) {
                            append(diff.text)
                        }
                    }
                }
            }
        }

        Text(
            text = diffText,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.2f), RoundedCornerShape(4.dp))
                .padding(8.dp)
        )
        Spacer(modifier = Modifier.height(10.dp))
    }


    @Composable
    fun IdleScreen(onRestoreActivity: (com.example.easyvoice.data.model.Activity) -> Unit) {
        val context = androidx.compose.ui.platform.LocalContext.current
        val db by remember { mutableStateOf(AppDatabase.getDatabase(context)) }
        val recentsFlow = remember(db) {
            db?.activityDao()?.getRecentActivitiesFlow(10) ?: kotlinx.coroutines.flow.flowOf(
                emptyList()
            ) // Fetch more items for scrolling
        }
        val recentActivities by recentsFlow.collectAsState(initial = emptyList())
        val theme = Color(0xFF2D2D2E)
        val gold = Color(0xFFD3AF37)
        var expandedActivityId by remember { mutableStateOf<Long?>(null) }
        var isVisible by remember { mutableStateOf(false) }

        // This will trigger the animation when IdleScreen enters the composition
        LaunchedEffect(Unit) {
            delay(150) // A slight delay to make the transition feel smoother
            isVisible = true
        }

        Box(modifier = Modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = isVisible,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 190.dp),
                enter = fadeIn(animationSpec = tween(700, easing = EaseOutCubic)) +
                        scaleIn(
                            initialScale = 0.95f,
                            animationSpec = tween(700, easing = EaseOutCubic)
                        ),
                exit = fadeOut(animationSpec = tween(500))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                ) {
                    Card(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .widthIn(min = 260.dp, max = 390.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.08f)),
                        shape = RoundedCornerShape(26.dp),
                        border = BorderStroke(1.dp, gold)
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 18.dp, horizontal = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "Recent Activity",
                                color = theme,
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp,
                                modifier = Modifier
                                    .padding(vertical = 4.dp)
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            androidx.compose.foundation.lazy.LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 240.dp), // Set max height for scroll
                                userScrollEnabled = true
                            ) {
                                if (recentActivities.isEmpty()) {
                                    item {
                                        Text(
                                            "No recent changes",
                                            color = Color.White,
                                            fontSize = 15.sp,
                                            modifier = Modifier.padding(vertical = 2.dp)
                                        )
                                    }
                                } else {
                                    items(recentActivities.size) { index ->
                                        val activity = recentActivities[index]
                                        val isExpanded = expandedActivityId == activity.id
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    expandedActivityId =
                                                        if (isExpanded) null else activity.id
                                                }
                                                .padding(vertical = 4.dp)
                                        ) {
                                            Text(
                                                text = "• ${activity.description}",
                                                color = Color.White,
                                                fontSize = 15.sp,
                                                maxLines = 1
                                            )
                                            AnimatedVisibility(visible = isExpanded) {
                                                DetailsView(
                                                    activity = activity,
                                                    onRestore = { onRestoreActivity(activity) }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun DetailsView(activity: Activity, onRestore: () -> Unit) {
        val gold = Color(0xFFD3AF37)
        val details = try {
            JSONObject(activity.details)
        } catch (e: Exception) {
            JSONObject()
        }

        Column(modifier = Modifier.padding(12.dp)) {
            when {
                activity.description.startsWith("Created") -> {
                    DetailRow(label = "Description", value = details.optString("description"))
                    val fields = details.optJSONObject("fields")
                    if (fields != null && fields.length() > 0) {
                        DetailRow(label = "Fields", value = formatFields(fields))
                    }
                }

                activity.description.startsWith("Updated") || activity.description.startsWith("Restored") -> {
                    val updatesArray = try {
                        JSONArray(details.getString("updates"))
                    } catch (e: Exception) {
                        JSONArray()
                    }
                    if (updatesArray.length() > 0) {
                        Text(
                            "Changes:",
                            fontWeight = FontWeight.Bold,
                            color = gold,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                        for (i in 0 until updatesArray.length()) {
                            val update = updatesArray.getJSONObject(i)
                            val action = update.optString("action")
                            if (action == "document") {
                                val oldContent = update.optString("location", "")
                                val newContent = update.optString("newContent", "")
                                DiffView(oldText = oldContent, newText = newContent)
                            } else {
                                Text(
                                    text = formatSimpleUpdate(update),
                                    fontSize = 14.sp,
                                    color = Color.White.copy(alpha = 0.9f),
                                    lineHeight = 20.sp,
                                    modifier = Modifier.padding(bottom = 8.dp)
                                )
                            }
                        }
                    } else {
                        DetailRow(label = "Changes", value = "No specific changes recorded.")
                    }
                }
                activity.description.startsWith("Deleted") -> {
                    DetailRow(label = "Name", value = details.optString("name"))
                    DetailRow(label = "List", value = details.optString("entity"))
                    DetailRow(label = "Trello ID", value = details.optString("trelloId"))
                }
            }

            // Add restore button for relevant activities
            if (activity.description.startsWith("Updated") || activity.description.startsWith("Deleted")) {
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = onRestore,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = gold.copy(alpha = 0.8f),
                        contentColor = Color(0xFF2D2D2E)
                    )
                ) {
                    Text("Restore")
                }
            }
        }
    }

    @Composable
    fun DetailRow(label: String, value: String) {
        val gold = Color(0xFFD3AF37)
        if (value.isNotBlank() && value != "{}") {
            Row(modifier = Modifier.padding(bottom = 4.dp)) {
                Text(
                    text = "$label: ",
                    color = gold,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp
                )
                Text(text = value, color = Color.White, fontSize = 14.sp)
            }
        }
    }

    private fun formatFields(json: JSONObject): String {
        return json.keys().asSequence().map { key ->
            val value = json.get(key)
            if (value.toString()
                    .isNotBlank() && value.toString() != "null" && value.toString() != "{}"
            ) {
                val formattedKey = key.replaceFirstChar { it.uppercase() }
                    .replace(Regex("([a-z])([A-Z])"), "$1 $2")
                "• $formattedKey: $value"
            } else ""
        }.filter { it.isNotBlank() }.joinToString("\n").trim()
    }

    private fun formatChecklistUpdates(array: org.json.JSONArray): String {
        return (0 until array.length()).asSequence().map { i ->
            val item = array.getJSONObject(i)
            val itemName = item.optString("itemName", "N/A")
            val itemState = item.optString("state", "N/A")
            "• '$itemName' marked as $itemState"
        }.joinToString("\n").trim()
    }

    @Composable
    fun VoiceNoteButton(
        onStartRecording: () -> Unit,
        onStopRecording: () -> Unit,
        onCancelRecording: () -> Unit,
        setFabPosition: (x: Float, y: Float) -> Unit,
        modifier: Modifier = Modifier
    ) {
        var isPressed by remember { mutableStateOf(false) }
        var dragY by remember { mutableFloatStateOf(0f) }
        val iconSize by animateDpAsState(targetValue = if (isPressed) 32.dp else 24.dp, label = "")

        var wasCancelled by remember { mutableStateOf(false) }

        val gestureModifier = Modifier
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        isPressed = true
                        wasCancelled = false
                        onStartRecording()
                        dragY = 0f

                        try {
                            val success = tryAwaitRelease()
                            if (success) {
                                if (!wasCancelled) {
                                    onStopRecording()
                                }
                            } else {
                                onCancelRecording()
                            }
                        } finally {
                            isPressed = false
                        }
                    },
                )
            }
            .pointerInput(isPressed) {
                if (isPressed) {
                    detectDragGestures(
                        onDrag = { change, dragAmount ->
                            dragY += dragAmount.y
                            if (dragY < -200) { // Increased threshold for cancellation
                                wasCancelled = true
                                onCancelRecording()
                            }
                            change.consume()
                        },
                        onDragCancel = {
                            isPressed = false
                        },
                        onDragEnd = {
                            isPressed = false
                        }
                    )
                }
            }

        val shouldCancel = dragY < -200

        Column(
            modifier = modifier,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AnimatedVisibility(visible = isPressed) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(bottom = 16.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.ArrowUpward,
                        contentDescription = "Cancel recording",
                        tint = if (shouldCancel) Color.Red else Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                    Text(
                        "Slide to Cancel",
                        color = if (shouldCancel) Color.Red else Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Box(
                modifier = Modifier
                    .then(gestureModifier)
                    .shadow(elevation = 8.dp, shape = RoundedCornerShape(20.dp))
                    .clip(RoundedCornerShape(20.dp))
                    .background(color = Color(0xFFD3AF37))
                    .padding(16.dp)
                    .onGloballyPositioned { coordinates ->
                        val x = coordinates.positionInRoot().x + coordinates.size.width / 2f
                        val y = coordinates.positionInRoot().y + coordinates.size.height / 2f
                        setFabPosition(x, y)
                    }
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.icon_voice_white),
                    contentDescription = "Record",
                    tint = Color.White,
                    modifier = Modifier.size(iconSize)
                )
            }
        }
    }

    private fun calculateMaxRadius(
        screenWidth: Float,
        screenHeight: Float,
        fabX: Float,
        fabY: Float
    ): Float {
        val maxDistanceToTopLeft = sqrt((fabX * fabX + fabY * fabY).toDouble()).toFloat()
        val maxDistanceToTopRight =
            sqrt(((screenWidth - fabX) * (screenWidth - fabX) + fabY * fabY).toDouble()).toFloat()
        val maxDistanceToBottomLeft =
            sqrt((fabX * fabX + (screenHeight - fabY) * (screenHeight - fabY)).toDouble()).toFloat()
        val maxDistanceToBottomRight =
            sqrt(((screenWidth - fabX) * (screenWidth - fabX) + (screenHeight - fabY) * (screenHeight - fabY)).toDouble()).toFloat()
        return maxOf(
            maxDistanceToTopLeft,
            maxDistanceToTopRight,
            maxDistanceToBottomLeft,
            maxDistanceToBottomRight
        ) * 1.2f
    }

    @Composable
    fun BoardSwitchDialog(
        boards: List<TrelloClient.TrelloBoard>,
        onBoardSelect: (TrelloClient.TrelloBoard) -> Unit,
        onRestoreActivity: (com.example.easyvoice.data.model.Activity) -> Unit,
        onDismiss: () -> Unit
    ) {
        val theme = Color(0xFF2D2D2E)
        val gold = Color(0xFFD3AF37)
        val cobalt = Color(0xFF4492C6)
        val context = LocalContext.current
        val selectedBoardId = remember { Prefs.getTrelloBoardId(context) }
        androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = cobalt
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Switch Trello Board",
                        color = theme,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(bottom = 24.dp)
                    )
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
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = gold)
                    ) {
                        Text("Cancel", color = theme)
                    }
                }
            }
        }
    }