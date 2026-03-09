package com.nextvm.core.vm.di

import android.content.Context
import com.nextvm.core.vm.bridge.AdbBridge
import com.nextvm.core.vm.bridge.VmAppManager
import com.nextvm.core.vm.engine.VmEngine
import com.nextvm.core.vm.image.ImageManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object VmModule {

    @Provides
    @Singleton
    fun provideImageManager(
        @ApplicationContext context: Context,
    ): ImageManager = ImageManager(context)

    @Provides
    @Singleton
    fun provideVmEngine(
        @ApplicationContext context: Context,
        imageManager: ImageManager,
    ): VmEngine = VmEngine(context, imageManager)

    @Provides
    @Singleton
    fun provideAdbBridge(
        vmEngine: VmEngine,
    ): AdbBridge = AdbBridge(vmEngine)

    @Provides
    @Singleton
    fun provideVmAppManager(
        @ApplicationContext context: Context,
        adbBridge: AdbBridge,
    ): VmAppManager = VmAppManager(context, adbBridge)
}
