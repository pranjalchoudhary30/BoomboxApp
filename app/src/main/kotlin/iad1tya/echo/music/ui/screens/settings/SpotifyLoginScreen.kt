package iad1tya.echo.music.ui.screens.settings

import android.annotation.SuppressLint
import android.util.Base64
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavController
import com.google.gson.Gson
import com.google.gson.JsonObject
import iad1tya.echo.music.R
import iad1tya.echo.music.constants.SpotifyAccessTokenKey
import iad1tya.echo.music.constants.SpotifyRefreshTokenKey
import iad1tya.echo.music.ui.component.IconButton
import iad1tya.echo.music.ui.utils.backToMain
import iad1tya.echo.music.utils.rememberPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.net.URLEncoder

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpotifyLoginScreen(navController: NavController) {
    var spotifyToken by rememberPreference(SpotifyAccessTokenKey, "")
    var spotifyRefreshToken by rememberPreference(SpotifyRefreshTokenKey, "")
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var done by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val clientId = "00d701940e8d48e9a047f07c8f424776"
    val clientSecret = "5dacda92bc364a7c8ad18ec63e146e04"
    val redirectUri = "boombox://callback"
    val scopes = "playlist-read-private playlist-read-collaborative user-library-read"
    
    val authUrl = "https://accounts.spotify.com/authorize?" +
            "client_id=$clientId" +
            "&response_type=code" +
            "&redirect_uri=${URLEncoder.encode(redirectUri, "UTF-8")}" +
            "&scope=${URLEncoder.encode(scopes, "UTF-8")}"

    fun finishWithCode(code: String) {
        if (done) return
        done = true
        Timber.d("Spotify OAuth Code acquired: ${code.take(10)}...")
        
        scope.launch(Dispatchers.IO) {
            try {
                val client = OkHttpClient()
                val body = FormBody.Builder()
                    .add("grant_type", "authorization_code")
                    .add("code", code)
                    .add("redirect_uri", redirectUri)
                    .build()
                
                val authHeader = "Basic " + Base64.encodeToString(
                    "$clientId:$clientSecret".toByteArray(Charsets.UTF_8), 
                    Base64.NO_WRAP
                )
                
                val request = Request.Builder()
                    .url("https://accounts.spotify.com/api/token")
                    .post(body)
                    .header("Authorization", authHeader)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .build()
                    
                val response = client.newCall(request).execute()
                val responseBody = response.body?.string()
                
                if (response.isSuccessful && responseBody != null) {
                    val json = Gson().fromJson(responseBody, JsonObject::class.java)
                    val token = json.get("access_token")?.asString
                    val refreshToken = json.get("refresh_token")?.asString
                    if (token != null) {
                        Timber.d("Exchanged for Token: ${token.take(10)}...")
                        spotifyToken = token
                        if (!refreshToken.isNullOrBlank()) {
                            spotifyRefreshToken = refreshToken
                        }
                        withContext(Dispatchers.Main) {
                            navController.navigateUp()
                        }
                    } else {
                        Timber.e("No access_token in response: $responseBody")
                    }
                } else {
                    Timber.e("Failed token exchange: Code ${response.code}, Body: $responseBody")
                }
            } catch (e: Exception) {
                Timber.e("Token exchange exception: ${e.message}")
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Spotify Secure Login") },
                navigationIcon = {
                    IconButton(
                        onClick = navController::navigateUp,
                        onLongClick = navController::backToMain
                    ) {
                        Icon(painterResource(R.drawable.arrow_back), contentDescription = null)
                    }
                }
            )
        }
    ) { paddingValues ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        webViewRef = this
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            databaseEnabled = true
                            userAgentString =
                                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                                "AppleWebKit/537.36 (KHTML, like Gecko) " +
                                "Chrome/124.0.0.0 Safari/537.36"
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest
                            ): Boolean {
                                val url = request.url.toString()
                                Timber.d("Loading URL: ${url.take(50)}")
                                
                                if (url.startsWith(redirectUri)) {
                                    // Extract code from boombox://callback?code=AQD...
                                    val uri = android.net.Uri.parse(url)
                                    val code = uri.getQueryParameter("code")
                                    if (code != null) {
                                        finishWithCode(code)
                                        return true
                                    }
                                }
                                return false
                            }
                        }
                        webChromeClient = WebChromeClient()
                        loadUrl(authUrl)
                    }
                }
            )
        }
    }

    BackHandler(enabled = webViewRef?.canGoBack() == true) {
        webViewRef?.goBack()
    }
}
