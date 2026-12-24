package com.example

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.navigation.AlphaNavHost
import com.example.ui.theme.AlphaAITheme
import com.example.util.configureAppCheck
import com.example.viewmodel.AuthViewModel
import com.example.viewmodel.ChatViewModel
import com.example.viewmodel.SettingsViewModel
import com.example.viewmodel.StudentViewModel

open class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    
    // MANDATORY: Configure App Check before UI or Firebase operations
    configureAppCheck(this, intent)

    enableEdgeToEdge(
        statusBarStyle = SystemBarStyle.dark(AndroidColor.parseColor("#090909")),
        navigationBarStyle = SystemBarStyle.dark(AndroidColor.parseColor("#090909"))
    )
    setContent {
      AlphaAITheme {
        val chatViewModel: ChatViewModel = viewModel()
        val authViewModel: AuthViewModel = viewModel()
        val settingsViewModel: SettingsViewModel = viewModel(
          factory = SettingsViewModel.factory(applicationContext)
        )
        val studentViewModel: StudentViewModel = viewModel()

        AlphaNavHost(
          chatViewModel = chatViewModel,
          authViewModel = authViewModel,
          settingsViewModel = settingsViewModel,
          studentViewModel = studentViewModel
        )
      }
    }
  }
}
