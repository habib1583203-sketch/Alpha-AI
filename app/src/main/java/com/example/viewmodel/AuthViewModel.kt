package com.example.viewmodel

import androidx.lifecycle.ViewModel
import com.example.model.UserProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class AuthViewModel : ViewModel() {
    private val _userProfile = MutableStateFlow(
        UserProfile(
            isAuthenticated = false,
            accountStatus = "Development Mode (Sign-In Required for Cloud)"
        )
    )
    val userProfile: StateFlow<UserProfile> = _userProfile.asStateFlow()

    fun signInWithGoogleDev(email: String = "alpha.user@gmail.com", name: String = "Alpha Developer") {
        _userProfile.update {
            it.copy(
                isAuthenticated = true,
                email = email,
                displayName = name,
                accountStatus = "Authenticated via Google (Phase 1 Foundation)"
            )
        }
    }

    fun logout() {
        _userProfile.update {
            UserProfile(
                isAuthenticated = false,
                accountStatus = "Signed Out"
            )
        }
    }
}
