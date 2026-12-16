package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.remote.FirestoreMemorySyncService
import com.example.model.UserProfile
import com.example.util.GoogleAuthHelper
import com.example.util.GoogleSignInOutcome
import com.example.util.ensureFirebaseInitialized
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private const val TAG = "AuthViewModel"

sealed interface AuthUiState {
    data object Idle : AuthUiState
    data object SigningIn : AuthUiState
    data class Error(val message: String) : AuthUiState
    data class Info(val message: String) : AuthUiState
}

class AuthViewModel(application: Application) : AndroidViewModel(application) {
    private val _userProfile = MutableStateFlow(localOfflineProfile())
    val userProfile: StateFlow<UserProfile> = _userProfile.asStateFlow()

    private val _authUiState = MutableStateFlow<AuthUiState>(AuthUiState.Idle)
    val authUiState: StateFlow<AuthUiState> = _authUiState.asStateFlow()

    private var authStateListener: FirebaseAuth.AuthStateListener? = null
    private var attachedAuth: FirebaseAuth? = null

    init {
        attachAuthListener()
    }

    private fun attachAuthListener() {
        val context = getApplication<Application>()
        if (!ensureFirebaseInitialized(context)) {
            _userProfile.value = localOfflineProfile("Offline Local Session (Firebase not initialized)")
            return
        }
        try {
            val auth = Firebase.auth
            attachedAuth = auth
            applyFirebaseUser(auth.currentUser)
            val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
                applyFirebaseUser(firebaseAuth.currentUser)
            }
            authStateListener = listener
            auth.addAuthStateListener(listener)
        } catch (e: Exception) {
            Log.w(TAG, "FirebaseAuth unavailable in current runtime: ${e.message}")
            _userProfile.value = localOfflineProfile("Local Offline Mode")
        }
    }

    private fun applyFirebaseUser(firebaseUser: FirebaseUser?) {
        if (firebaseUser == null) {
            _userProfile.value = localOfflineProfile()
        } else {
            _userProfile.value = UserProfile(
                id = firebaseUser.uid,
                email = firebaseUser.email.orEmpty().ifBlank { "Google Account" },
                displayName = firebaseUser.displayName.orEmpty().ifBlank { "Alpha User" },
                photoUrl = firebaseUser.photoUrl?.toString(),
                isAuthenticated = true,
                accountStatus = "Signed in with Google (${firebaseUser.uid.take(8)}…)"
            )
        }
    }

    fun attemptSilentSignIn(activityContext: Context) {
        if (_userProfile.value.isAuthenticated) return
        viewModelScope.launch {
            try {
                val user = GoogleAuthHelper.attemptSilentSignIn(activityContext)
                if (user != null) {
                    applyFirebaseUser(user)
                    syncUserProfileToFirestore(user)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "Silent sign-in skipped: ${e.message}")
            }
        }
    }

    fun signInWithGoogle(activityContext: Context, onSuccess: () -> Unit = {}) {
        if (_authUiState.value is AuthUiState.SigningIn) return
        viewModelScope.launch {
            _authUiState.value = AuthUiState.SigningIn
            when (val outcome = GoogleAuthHelper.signInWithGoogleInteractive(activityContext)) {
                is GoogleSignInOutcome.Success -> {
                    applyFirebaseUser(outcome.user)
                    val upsertRes = syncUserProfileToFirestore(outcome.user)
                    _authUiState.value = if (upsertRes.isSuccess) {
                        AuthUiState.Info("Signed in & cloud profile ready.")
                    } else {
                        AuthUiState.Info("Signed in. Cloud profile sync will retry when online.")
                    }
                    onSuccess()
                }
                is GoogleSignInOutcome.Cancelled -> {
                    _authUiState.value = AuthUiState.Info("Google Sign-In was cancelled.")
                }
                is GoogleSignInOutcome.Error -> {
                    _authUiState.value = AuthUiState.Error(outcome.message)
                }
            }
        }
    }

    private suspend fun syncUserProfileToFirestore(user: FirebaseUser): Result<Unit> {
        return try {
            val syncService = FirestoreMemorySyncService(getApplication())
            syncService.upsertUserProfile(user)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Profile sync deferred: ${e.message}")
            Result.failure(e)
        }
    }

    fun clearAuthStatus() {
        _authUiState.value = AuthUiState.Idle
    }

    fun signOut(context: Context = getApplication()) {
        viewModelScope.launch {
            GoogleAuthHelper.signOut(context)
            _userProfile.value = localOfflineProfile("Signed out • Local Offline Mode")
            _authUiState.value = AuthUiState.Info("Signed out. Switched to local offline storage.")
        }
    }

    override fun onCleared() {
        authStateListener?.let { listener ->
            attachedAuth?.removeAuthStateListener(listener)
        }
        super.onCleared()
    }

    private fun localOfflineProfile(status: String = "Local Offline Session (Sign in for cloud sync)"): UserProfile {
        return UserProfile(
            id = "local_user_1",
            email = "local@alphaai.device",
            displayName = "Alpha Local User",
            isAuthenticated = false,
            accountStatus = status
        )
    }
}
