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
            id = "user_default_1",
            email = "habib1583203@gmail.com",
            displayName = "Habibullah",
            isAuthenticated = true,
            accountStatus = "Authenticated via Google"
        )
    )
    val userProfile: StateFlow<UserProfile> = _userProfile.asStateFlow()

    fun signInWithGoogleDev(
        id: String = "user_default_1",
        email: String = "habib1583203@gmail.com",
        name: String = "Habibullah"
    ) {
        _userProfile.update {
            it.copy(
                id = id,
                isAuthenticated = true,
                email = email,
                displayName = name,
                accountStatus = "Authenticated via Google Account"
            )
        }
    }

    fun switchAccount(accountId: String, email: String, name: String) {
        _userProfile.update {
            UserProfile(
                id = accountId,
                isAuthenticated = true,
                email = email,
                displayName = name,
                accountStatus = "Active Profile ($name)"
            )
        }
    }

    fun logout() {
        _userProfile.update {
            UserProfile(
                id = "guest_session",
                email = "guest@alpha.ai",
                displayName = "Guest User",
                isAuthenticated = false,
                accountStatus = "Guest Local Session"
            )
        }
    }
}
