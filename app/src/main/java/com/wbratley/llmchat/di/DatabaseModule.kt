package com.wbratley.llmchat.di

import android.content.Context
import androidx.room.Room
import com.wbratley.llmchat.data.local.ChatDatabase
import com.wbratley.llmchat.data.local.ChatMigrations
import com.wbratley.llmchat.data.local.MessageDao
import com.wbratley.llmchat.data.local.SearchEventDao
import com.wbratley.llmchat.data.local.SessionDao
import com.wbratley.llmchat.domain.WallClock
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ChatDatabase =
        Room.databaseBuilder(context, ChatDatabase::class.java, ChatDatabase.DB_NAME)
            .addMigrations(ChatMigrations.MIGRATION_4_5)
            .build()

    @Provides
    fun provideSessionDao(db: ChatDatabase): SessionDao = db.sessions()

    @Provides
    fun provideMessageDao(db: ChatDatabase): MessageDao = db.messages()

    @Provides
    fun provideSearchEventDao(db: ChatDatabase): SearchEventDao = db.searchEvents()

    @Provides
    @Singleton
    fun provideClock(): WallClock = WallClock { System.currentTimeMillis() }

    @Provides
    @Singleton
    fun provideWriteDispatcher(): CoroutineDispatcher = Dispatchers.IO
}
