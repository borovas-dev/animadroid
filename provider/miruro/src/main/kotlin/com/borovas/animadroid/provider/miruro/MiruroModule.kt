package com.borovas.animadroid.provider.miruro

import com.borovas.animadroid.core.remoteconfig.RemoteConfigRepository
import com.borovas.animadroid.provider.api.AnimeProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import dagger.multibindings.StringKey
import javax.inject.Singleton
import okhttp3.OkHttpClient

@Module
@InstallIn(SingletonComponent::class)
object MiruroModule {
    @Provides
    @Singleton
    @IntoMap
    @StringKey(MiruroProvider.ID)
    fun miruroProvider(client: OkHttpClient, remote: RemoteConfigRepository): AnimeProvider =
        MiruroProvider(client) { remote.forProvider(MiruroProvider.ID) }
}
