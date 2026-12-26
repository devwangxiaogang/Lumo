package com.yuguang.lumo.di

import javax.inject.Qualifier

/** Non-secret fail-closed marker survives unavailable/unrestorable Keystore credentials. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class GatewayModeMarker
