// FILE: CameraModule.kt
// VERSION: 0.6.0
// START_MODULE_CONTRACT
//   PURPOSE: Hilt wiring for the camera registry graph.
//   SCOPE: provides YiCloudDeviceApi from the shared Retrofit; registers CameraRegistry; binds the encrypted P2P credential store;
//     binds CameraRegistry as CameraListPort / LogoutCleanup. The P2pCredentialsSource port binding MOVED to
//     rtsp/RtspBindsModule (plan 13-04) — CameraRegistry still implements it and is delegated to there.
//   DEPENDS: M-CAMERA-LIST, M-HTTP, M-P2P-CREDS, M-STREAM-CORE
//   LINKS: M-CAMERA-LIST, M-P2P-CREDS
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.camera

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import retrofit2.Retrofit
import javax.inject.Singleton

// START_MODULE_MAP
//   CameraModule - provides YiCloudDeviceApi from shared Retrofit.
//   CameraBindsModule - binds CameraRegistry as CameraListPort / LogoutCleanup and
//     EncryptedP2pCredentialStore as P2pCredentialStore. P2pCredentialsSource: see rtsp/RtspBindsModule.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.6.0 - GSD plan 13-04 Task 1: bindP2pCredentialsSource REMOVED here (rebound to
//     RtspCredentialsSource in rtsp/RtspModule.kt — a delegating composition that resolves "rtsp:<id>" locally;
//     duplicate @Binds would fail the Hilt graph). Regression gate: live/grid/supervisor suites unmodified (T-13-13).
//   PREVIOUS: v0.5.0 - GSD plan 11-02 (CTRL-06): removed provideYiCloudCommandApi and provideCommandTransport
//     (provisional cloud control endpoint confirmed absent; all PTZ/IR/LED commands route over P2P IOCTRL).
//   PREV_CHANGE: v0.4.0 - GSD plan 02-01: binds CameraRegistry as P2pCredentialsSource (live screen credentials port).
//   PREV_CHANGE: v0.3.0 - binds CameraRegistry as LogoutCleanup (synchronous logout wipe, SEC-04).
//   PREV_CHANGE: v0.2.0 - GSD plan 01-12 (SEC-04): binds the encrypted store, the only durable home of P2P secrets.
// END_CHANGE_SUMMARY

@Module
@InstallIn(SingletonComponent::class)
abstract class CameraBindsModule {
    @Binds
    @Singleton
    abstract fun bindCameraListPort(impl: CameraRegistry): CameraListPort

    @Binds
    @Singleton
    abstract fun bindP2pCredentialStore(impl: EncryptedP2pCredentialStore): P2pCredentialStore

    /** AuthRepository.logout runs this synchronously (SEC-04); injected there through a Provider. */
    @Binds
    @Singleton
    abstract fun bindLogoutCleanup(impl: CameraRegistry): com.yicamalt.auth.LogoutCleanup

    // bindP2pCredentialsSource moved to rtsp/RtspBindsModule (GSD plan 13-04): the port now composes the
    // registry with the local RTSP stores. CameraRegistry remains the delegate for every non-"rtsp:" deviceId.
}

@Module
@InstallIn(SingletonComponent::class)
object CameraModule {

    @Provides
    @Singleton
    fun provideYiCloudDeviceApi(retrofit: Retrofit): YiCloudDeviceApi =
        retrofit.create(YiCloudDeviceApi::class.java)
}