package me.azraftaohid.redirect.domain.model

data class SessionState(
  val isBootstrapping: Boolean = true,
  val isConnecting: Boolean = false,
  val isAuthenticated: Boolean = false,
  val config: ServerConfig = ServerConfig(),
  val principal: Principal? = null,
  val accessExpired: Boolean = false,
  val kvPropagationWarning: String? = null,
  val authError: String? = null,
  val connectivityError: String? = null,
  val epoch: Int = 0,
)
