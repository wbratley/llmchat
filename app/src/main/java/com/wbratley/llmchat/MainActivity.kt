package com.wbratley.llmchat

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.wbratley.llmchat.ui.chat.chatScreen
import com.wbratley.llmchat.ui.conversations.conversationsScreen
import com.wbratley.llmchat.ui.settings.settingsScreen
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Explicit edge-to-edge (enforced anyway on Android 15+ for targetSdk
        // 35): the screens consume the IME insets so the composer stays
        // visible above the keyboard.
        enableEdgeToEdge()
        setContent {
            MaterialTheme {
                llmChatApp()
            }
        }
    }
}

@Composable
private fun llmChatApp() {
    val navController = rememberNavController()
    NavHost(navController = navController, startDestination = SCREEN_CONVERSATIONS) {
        composable(SCREEN_CONVERSATIONS) {
            conversationsScreen(
                onOpenConversation = { id -> navController.navigate("chat/$id") },
                onOpenSettings = { navController.navigate(SCREEN_SETTINGS) }
            )
        }
        composable(
            route = "chat/{sessionId}",
            arguments = listOf(navArgument("sessionId") { type = NavType.LongType })
        ) {
            chatScreen(onBack = { navController.popBackStack() })
        }
        composable(SCREEN_SETTINGS) {
            settingsScreen(onBack = { navController.popBackStack() })
        }
    }
}

private const val SCREEN_CONVERSATIONS = "conversations"
private const val SCREEN_SETTINGS = "settings"
