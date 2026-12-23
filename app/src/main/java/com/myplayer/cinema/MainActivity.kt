package com.myplayer.cinema

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.myplayer.cinema.ui.CinemaTheme
import com.myplayer.cinema.ui.LibraryScreen
import com.myplayer.cinema.ui.PlayerScreen

class MainActivity : ComponentActivity() {
    private val viewModel: CinemaViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            CinemaTheme {
                val session = viewModel.session
                if (session != null) {
                    PlayerScreen(vm = viewModel, session = session)
                } else {
                    LibraryScreen(vm = viewModel)
                }
            }
        }
    }
}
