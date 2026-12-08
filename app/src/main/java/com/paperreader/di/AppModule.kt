package com.paperreader.di

import android.content.Context
import androidx.room.Room
import com.paperreader.data.local.ChatMessageDao
import com.paperreader.data.local.CollectionDao
import com.paperreader.data.local.DocumentDao
import com.paperreader.data.local.InkStrokeDao
import com.paperreader.data.local.PaperBlockDao
import com.paperreader.data.local.PaperReaderDatabase
import com.paperreader.data.local.WhiteboardDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): PaperReaderDatabase {
        return Room.databaseBuilder(
            context,
            PaperReaderDatabase::class.java,
            PaperReaderDatabase.DB_NAME
        )
            .addMigrations(PaperReaderDatabase.MIGRATION_1_2, PaperReaderDatabase.MIGRATION_2_3)
            .addCallback(PaperReaderDatabase.FTS_CALLBACK)
            .fallbackToDestructiveMigration()
            .build()
    }

    @Provides
    fun provideCollectionDao(db: PaperReaderDatabase): CollectionDao = db.collectionDao()

    @Provides
    fun provideDocumentDao(db: PaperReaderDatabase): DocumentDao = db.documentDao()

    @Provides
    fun providePaperBlockDao(db: PaperReaderDatabase): PaperBlockDao = db.paperBlockDao()

    @Provides
    fun provideInkStrokeDao(db: PaperReaderDatabase): InkStrokeDao = db.inkStrokeDao()

    @Provides
    fun provideChatMessageDao(db: PaperReaderDatabase): ChatMessageDao = db.chatMessageDao()

    @Provides
    fun provideWhiteboardDao(db: PaperReaderDatabase): WhiteboardDao = db.whiteboardDao()

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
