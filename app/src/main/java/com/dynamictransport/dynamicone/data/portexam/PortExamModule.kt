package com.dynamictransport.dynamicone.data.portexam

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.dynamictransport.dynamicone.R
import com.dynamictransport.dynamicone.domain.repository.AuthRepository
import com.dynamictransport.dynamicone.domain.repository.PortExamRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object PortExamModule {

    /** Study progress; no secrets, kept at sign-out (docs/36). */
    @Provides
    @Singleton
    @PortExamDataStore
    fun providePortExamDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(produceFile = { context.preferencesDataStoreFile("port_exam") })

    /** The same in the demo: the questions come with the app and nothing is sent anywhere. */
    @Provides
    @Singleton
    fun providePortExamRepository(
        @ApplicationContext context: Context,
        @PortExamDataStore dataStore: DataStore<Preferences>,
        authRepository: AuthRepository,
    ): PortExamRepository = BundledPortExamRepository(
        source = { context.resources.openRawResource(R.raw.port_exam).bufferedReader().use { it.readText() } },
        dataStore = dataStore,
        authRepository = authRepository,
    )
}
