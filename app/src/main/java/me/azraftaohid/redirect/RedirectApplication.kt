package me.azraftaohid.redirect

import android.app.Application

open class RedirectApplication : Application() {
  lateinit var container: AppContainer
    private set

  override fun onCreate() {
    super.onCreate()
    container = createContainer()
  }

  open fun createContainer(): AppContainer = AppContainer(this)
}
