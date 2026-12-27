package com.example.agroledger.di

import android.content.Context
import androidx.room.Room
import com.example.agroledger.data.local.MIGRATION_1_2
import com.example.agroledger.data.local.MIGRATION_2_3
import com.example.agroledger.data.local.MIGRATION_3_4
import com.example.agroledger.data.local.MIGRATION_4_5
import com.example.agroledger.data.repository.HarvestRepositoryImpl
import com.example.agroledger.data.repository.SaleRepositoryImpl
import com.example.agroledger.domain.repository.SaleRepository
import com.example.agroledger.domain.repository.HarvestRepository
import com.example.agroledger.data.local.catalogCallback
import com.example.agroledger.data.repository.ExpenseCategoryRepositoryImpl
import com.example.agroledger.data.repository.ExpenseRepositoryImpl
import com.example.agroledger.domain.repository.ExpenseCategoryRepository
import com.example.agroledger.domain.repository.ExpenseRepository
import com.example.agroledger.data.repository.CropRepositoryImpl
import com.example.agroledger.domain.repository.CropRepository
import com.example.agroledger.data.repository.VarietyRepositoryImpl
import com.example.agroledger.domain.repository.VarietyRepository
import com.example.agroledger.data.repository.ProductionCycleRepositoryImpl
import com.example.agroledger.domain.repository.ProductionCycleRepository
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.repository.SeasonRepositoryImpl
import com.example.agroledger.data.settings.DataStoreSelectedSeasonStore
import com.example.agroledger.domain.repository.SeasonRepository
import com.example.agroledger.domain.repository.SelectedSeasonStore
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.Clock
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class SeasonDataModule {
    @Binds
    abstract fun bindSeasonRepository(implementation: SeasonRepositoryImpl): SeasonRepository

    @Binds
    @Singleton
    abstract fun bindSelectedSeasonStore(implementation: DataStoreSelectedSeasonStore): SelectedSeasonStore

    @Binds
    abstract fun bindCropRepository(implementation: CropRepositoryImpl): CropRepository

    @Binds
    abstract fun bindVarietyRepository(implementation: VarietyRepositoryImpl): VarietyRepository

    @Binds
    abstract fun bindProductionCycleRepository(implementation: ProductionCycleRepositoryImpl): ProductionCycleRepository

    @Binds
    abstract fun bindExpenseRepository(implementation: ExpenseRepositoryImpl): ExpenseRepository

    @Binds
    abstract fun bindExpenseCategoryRepository(implementation: ExpenseCategoryRepositoryImpl): ExpenseCategoryRepository

    @Binds
    abstract fun bindHarvestRepository(implementation: HarvestRepositoryImpl): HarvestRepository

    @Binds
    abstract fun bindSaleRepository(implementation: SaleRepositoryImpl): SaleRepository

    companion object {
        @Provides
        fun provideClock(): Clock = Clock.systemDefaultZone()

        @Provides
        @Singleton
        fun provideDatabase(@ApplicationContext context: Context): AgroLedgerDatabase =
            Room.databaseBuilder(context, AgroLedgerDatabase::class.java, "agroledger.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .addCallback(catalogCallback)
                .build()
    }
}
