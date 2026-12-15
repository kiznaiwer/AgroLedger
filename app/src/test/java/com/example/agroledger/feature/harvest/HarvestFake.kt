package com.example.agroledger.feature.harvest

import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow

internal class HarvestFake : HarvestRepository {
    val bySeason = MutableStateFlow(HarvestList(emptyList()))
    val byCycle = MutableStateFlow(HarvestList(emptyList()))
    val snapshot = MutableStateFlow<CycleHarvestSnapshot?>(null)
    val existing = MutableStateFlow<HarvestDetails?>(null)
    val current = MutableStateFlow<Harvest?>(null)
    override fun observeBySeason(seasonId: UUID) = bySeason
    override fun observeByCycle(cycleId: UUID) = byCycle
    override fun observeCycleSnapshot(cycleId: UUID) = snapshot
    override fun observeById(id: UUID) = current
    override fun observeDetailsById(id: UUID) = existing

    var save: suspend (HarvestInput, HarvestConfirmations) -> HarvestResult<Harvest> = { _, _ -> error("save") }
    var remove: suspend (UUID, HarvestConfirmations) -> HarvestResult<Unit> = { _, _ -> error("delete") }
    override suspend fun create(input: HarvestInput, confirmations: HarvestConfirmations) = save(input, confirmations)
    override suspend fun update(input: HarvestInput, confirmations: HarvestConfirmations) = save(input, confirmations)
    override suspend fun delete(id: UUID, confirmations: HarvestConfirmations) = remove(id, confirmations)
}
