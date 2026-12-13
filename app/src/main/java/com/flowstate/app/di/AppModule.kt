package com.flowstate.app.di

import android.content.Context
import androidx.room.Room
import com.flowstate.app.data.db.FlowDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Singleton
    fun database(@ApplicationContext context: Context): FlowDatabase =
        Room.databaseBuilder(context, FlowDatabase::class.java, "flowstate.db").build()

    @Provides fun ruleDao(db: FlowDatabase) = db.ruleDao()
    @Provides fun snapshotDao(db: FlowDatabase) = db.snapshotDao()
    @Provides fun variableDao(db: FlowDatabase) = db.variableDao()
    @Provides fun logDao(db: FlowDatabase) = db.logDao()

    @Provides @Singleton
    fun okHttp(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()
}
