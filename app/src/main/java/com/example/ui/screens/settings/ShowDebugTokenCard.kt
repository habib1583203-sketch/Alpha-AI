package com.example.ui.screens.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.*
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory

@Composable
fun ShowDebugTokenCard() {
    val context = LocalContext.current
    var debugTokenText by remember { mutableStateOf("Tap button below to retrieve App Check debug token") }
    var hasToken by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("debug_token_card"),
        shape = RoundedCornerShape(14.dp),
        color = AlphaSurface,
        border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.4f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.VpnKey,
                    contentDescription = null,
                    tint = AlphaGold,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "App Check Debug Token",
                    color = AlphaTextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            }

            Text(
                text = "Use this token in Firebase Console > App Check > Apps > Manage debug tokens when testing on mobile without Logcat.",
                color = AlphaTextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = AlphaDeepBlack,
                border = BorderStroke(1.dp, AlphaHairline)
            ) {
                Text(
                    text = debugTokenText,
                    color = if (hasToken) AlphaGold else AlphaTextSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(12.dp)
                )
            }

            Button(
                onClick = {
                    try {
                        if (FirebaseApp.getApps(context).isEmpty()) {
                            FirebaseApp.initializeApp(context)
                        }
                        val persistenceKey = FirebaseApp.getInstance().persistenceKey
                        val prefs = context.getSharedPreferences(
                            "com.google.firebase.appcheck.debug.store.$persistenceKey",
                            Context.MODE_PRIVATE
                        )
                        // Retrieve or generate secret
                        var secret = prefs.getString("com.google.firebase.appcheck.debug.DEBUG_SECRET", null)
                        if (secret.isNullOrBlank()) {
                            secret = java.util.UUID.randomUUID().toString()
                            prefs.edit().putString("com.google.firebase.appcheck.debug.DEBUG_SECRET", secret).commit()
                        }
                        debugTokenText = secret
                        hasToken = true

                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = ClipData.newPlainText("AppCheck Debug Token", secret)
                        clipboard.setPrimaryClip(clip)
                        Toast.makeText(context, "Debug Token copied to clipboard!", Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        debugTokenText = "Error retrieving token: ${e.localizedMessage}"
                        Toast.makeText(context, "Failed to get debug token", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("show_debug_token_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AlphaGold,
                    contentColor = AlphaDeepBlack
                ),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(text = "Show & Copy Debug Token", fontWeight = FontWeight.Bold)
            }
        }
    }
}
