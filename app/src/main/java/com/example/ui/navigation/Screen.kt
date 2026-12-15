package com.example.ui.navigation

sealed class Screen(val route: String) {
    object Auth : Screen("auth")
    object Chat : Screen("chat")
    object History : Screen("history")
    object Search : Screen("search")
    object ImagesAndFiles : Screen("images_and_files")
    object Settings : Screen("settings")
    object Profile : Screen("profile")
    object Voice : Screen("voice")
    object Memory : Screen("memory")
    object Trash : Screen("trash")
    object CreatorInfo : Screen("creator_info")
}
