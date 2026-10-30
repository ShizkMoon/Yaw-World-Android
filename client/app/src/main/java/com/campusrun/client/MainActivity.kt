package com.campusrun.client

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.campusrun.client.data.AppContainer
import com.campusrun.client.ui.CampusRunApp
import com.campusrun.client.ui.auth.AuthViewModel
import com.campusrun.client.ui.theme.CampusRunTheme

class MainActivity : ComponentActivity() {
    private val container by lazy { AppContainer(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val authViewModel: AuthViewModel = viewModel(
                factory = AuthViewModel.factory(container),
            )
            CampusRunTheme {
                CampusRunApp(
                    container = container,
                    authViewModel = authViewModel,
                )
            }
        }
    }
}
