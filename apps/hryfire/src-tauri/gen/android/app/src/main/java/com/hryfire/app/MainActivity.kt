package com.hryfire.app

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.WebView
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner

class MainActivity : TauriActivity() {
  private var blePlugin: BlePlugin? = null
  private var manualStartDone = false
  private var webViewRef: WebView? = null
  private val handler = Handler(Looper.getMainLooper())

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    if (BuildConfig.DEBUG) {
      // Permite inspeccionar la WebView con chrome://inspect solo en compilaciones debug.
      WebView.setWebContentsDebuggingEnabled(true)
    }
    super.onCreate(savedInstanceState)
    val plugin = BlePlugin(this)
    blePlugin = plugin
    // Plugin Kotlin propio, sin dependencias externas. Se registra como "ble":
    // el frontend lo invoca con `plugin:ble|ble_scan`, `plugin:ble|ble_connect`, etc.
    getPluginManager().load(null, "ble", plugin, "{}")

    // Botón atrás: nunca cierra la app de golpe. El frontend decide si cierra un
    // panel, vuelve a Inicio o muestra la confirmación de salida.
    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() {
        handleBackPressed()
      }
    })
  }

  override fun onWebViewCreate(webView: WebView) {
    super.onWebViewCreate(webView)
    webViewRef = webView
  }

  private fun handleBackPressed() {
    val wv = webViewRef
    if (wv == null) {
      confirmExitNative()
      return
    }
    wv.evaluateJavascript(
      "(function(){try{return (window.__hryfireHandleBack && window.__hryfireHandleBack()) || 'no-js';}catch(e){return 'no-js';}})()"
    ) { raw ->
      val result = raw?.trim()?.trim('"') ?: "no-js"
      if (result == "no-js") confirmExitNative()
    }
  }

  private fun confirmExitNative() {
    AlertDialog.Builder(this)
      .setTitle("¿Salir de HryFine Rust?")
      .setMessage("Si sales, la app se cerrará. Tus datos guardados y el reloj no se modifican.")
      .setNegativeButton("Cancelar", null)
      .setPositiveButton("Salir") { _, _ -> finish() }
      .show()
  }

  override fun onResume() {
    super.onResume()
    // En algunos equipos AndroidX Startup no inicializa ProcessLifecycleOwner: su
    // estado se queda en INITIALIZED, WryActivity nunca recibe ON_CREATE y Rust::run()
    // no arranca (la WebView se queda en blanco). Si tras el primer onResume sigue
    // INITIALIZED, arrancamos tao/wry una sola vez a mano. Si el ciclo de vida normal
    // funciona, el estado ya es STARTED/RESUMED y no se hace nada.
    handler.postDelayed({
      if (!manualStartDone && ProcessLifecycleOwner.get().lifecycle.currentState == Lifecycle.State.INITIALIZED) {
        manualStartDone = true
        try {
          Rust.onFirstActivityCreate()
          Rust.onFirstActivityCreateWry()
        } catch (t: Throwable) {
          Log.e("HryFire", "No se pudo arrancar Rust manualmente", t)
        }
      }
    }, 600)
  }

  override fun onRequestPermissionsResult(
    requestCode: Int,
    permissions: Array<out String>,
    grantResults: IntArray
  ) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    blePlugin?.onRequestPermissionsResult(requestCode, grantResults)
  }
}
