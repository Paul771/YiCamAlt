// FILE: RtspModule.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Hilt wiring for the RTSP transport slice: binds the P2pCredentialsSource port to the composing
//     RtspCredentialsSource, whose registry delegate is requested as CameraRegistry directly (RESEARCH Q6 /
//     plan 13-04 key_links).
//   SCOPE: one @Binds + providers. RtspLinkFactory and TransportLinkFactory are @Inject constructors — no link
//     factory binding here. The RTSP database/DAO providers live in RtspDatabaseModule (plan 13-03); the
//     encrypted store binding lives in RtspCredentialBindsModule below (mirrors EncryptedP2pCredentialStore's
//     binding pattern from Phase 1).
//   DEPENDS: M-STREAM-CORE (P2pCredentialsSource), M-RTSP-SOURCES (RtspCredentialsSource), M-CAMERA-LIST (CameraRegistry)
//   LINKS: M-STREAM-CORE, V-M-RTSP-SOURCES, plan 13-04 Task 1, T-13-13
//   ROLE: CONFIG
//   MAP_MODE: NONE
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

// START_MODULE_MAP
//   RtspBindsModule - @Binds: P2pCredentialsSource -> RtspCredentialsSource; RtspCredentialStore -> encrypted store.
//   RtspConfigModule - @Provides: RtspConfig, the io dispatcher seam for RtspSourcesRepository.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-04 Task 1: created. The old bindP2pCredentialsSource(impl = CameraRegistry)
//     in camera/CameraBindsModule is REMOVED in the same commit; RtspCredentialsSource requests CameraRegistry
//     CONCRETELY as its delegate, so the graph has exactly one binding of the port (no delegation cycle).
//     Regression gate: live/grid/supervisor suites run unmodified (T-13-13).
// END_CHANGE_SUMMARY

@Module
@InstallIn(SingletonComponent::class)
abstract class RtspBindsModule {

    /** Replaces the CameraRegistry binding of the credentials port (see CameraModule.kt v0.6.0 note). */
    @Binds
    @Singleton
    abstract fun bindP2pCredentialsSource(impl: RtspCredentialsSource): com.yicamalt.stream.P2pCredentialsSource

    @Binds
    @Singleton
    abstract fun bindRtspCredentialStore(impl: EncryptedRtspCredentialStore): RtspCredentialStore
}

@Module
@InstallIn(SingletonComponent::class)
object RtspConfigModule {

    @Provides
    @Singleton
    fun provideRtspConfig(): RtspConfig = RtspConfig()

    /** The D-05 probe engine (plan 13-04 Task 2); provided here so its config seam stays single-sourced. */
    @Provides
    @Singleton
    fun provideRtspProbe(config: RtspConfig): RtspProbe = RtspProbe(config)

    /** RtspSourcesRepository's io seam (default-arg constructor keeps JVM tests synchronous). */
    @Provides
    fun provideRtspIoDispatcher(): kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO
}
