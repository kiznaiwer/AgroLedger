package com.example.agroledger.feature.sale

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.*
import java.io.*
import java.math.BigInteger
import java.time.*
import java.util.UUID
import java.util.UUID.randomUUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Before

internal val SaleFormViewModel.s get() = state.value
internal val SaleFormViewModel.d get() = requireNotNull(s.draft)
internal fun SaleFormViewModel.type(mass: String, price: String = "1") {
    this.mass(s.massSession, mass)
    this.price(s.session, price)
}

internal data class Write(
    val id: UUID,
    val revision: Long?,
    val input: SaleInput?,
    val deletion: SaleDeletion?,
    val consent: SaleConsent?,
)

internal class SaleFake : SaleRepository {
    val record = MutableStateFlow<SaleRecord?>(null)
    val stock = MutableStateFlow<Map<UUID, BigInteger>>(emptyMap())
    val requests = mutableListOf<Set<UUID>>()
    val reads = mutableListOf<UUID>()
    val writes = mutableListOf<Write>()
    var byId: () -> Flow<SaleRecord?> = { record }
    var balances: (Set<UUID>) -> Flow<Map<UUID, BigInteger>> = { ids ->
        stock.map { values -> values.filterKeys { it in ids } }
    }
    var save: suspend (Write) -> SaleResult<SaleVersion> = { error("unexpected save") }
    var remove: suspend (Write) -> SaleResult<Unit> = { error("unexpected delete") }

    override fun observeById(id: UUID): Flow<SaleRecord?> {
        reads += id
        return byId()
    }

    override fun observeStock(cycleIds: Set<UUID>): Flow<Map<UUID, BigInteger>> {
        requests += cycleIds
        return balances(cycleIds)
    }

    override fun observeByCycle(cycleId: UUID) = error("unexpected")
    override fun observeBySeason(seasonId: UUID) = error("unexpected")
    override suspend fun create(input: SaleInput, consent: SaleConsent?) =
        save(Write(input.id, null, input, null, consent).also { writes += it })
    override suspend fun update(input: SaleInput, expectedRevision: Long, consent: SaleConsent?) =
        save(Write(input.id, expectedRevision, input, null, consent).also { writes += it })
    override suspend fun delete(id: UUID, expectedRevision: Long, confirmed: SaleDeletion?, consent: SaleConsent?) =
        remove(Write(id, expectedRevision, null, confirmed, consent).also { writes += it })
}

@OptIn(ExperimentalCoroutinesApi::class)
internal abstract class SaleFixture {
    val dispatcher = StandardTestDispatcher()
    private val models = mutableListOf<SaleFormViewModel>()
    val instant = Instant.parse("2028-01-01T22:30:00Z")
    var clock: Clock = Clock.fixed(instant, ZoneOffset.ofHours(3))
    val today = LocalDate.of(2028, 1, 2)
    val a = Season(randomUUID(), "2028", today, null, SeasonStatus.ACTIVE, null, instant, instant)
    val b = a.copy(id = randomUUID(), name = "2027", status = SeasonStatus.ARCHIVED, startDate = today.minusYears(1))
    val first = ProductionCycle(randomUUID(), a.id, randomUUID(), randomUUID(), 100, today, instant, instant)
    val second = first.copy(id = randomUUID(), seasonId = b.id, cropId = randomUUID(), varietyId = null)
    val source = ProductionCycleDetails(first, "Лук", "Белый", a.name, a.status)
    val target = ProductionCycleDetails(second, "Тыква", null, b.name, b.status)
    val sale = Sale(randomUUID(), first.id, 60000, 100, today, "До", instant, instant)
    val row = SaleRecord(SaleVersion(sale, 7), source)
    val list = MutableStateFlow(listOf(a, b))
    val rows = MutableStateFlow(listOf(source, target))
    val repo = SaleFake().apply {
        record.value = row
        save = { success(it) }
    }
    val calls get() = repo.writes

    fun success(call: Write): SaleResult.Success<SaleVersion> {
        val input = requireNotNull(call.input)
        val old = repo.record.value?.entry?.takeIf { it.sale.id == input.id }
        val grams = when (val mass = input.mass) {
            is Manual -> mass.grams
            is AllAvailable -> requireNotNull(mass.confirmed).weightGrams
            KeepOriginal -> requireNotNull(old).sale.weightGrams
        }
        val stored = Sale(input.id, input.cycleId, grams, input.priceKopecksPerKg, input.date,
            input.comment?.takeUnless { it.isBlank() }, old?.sale?.createdAt ?: instant, instant)
        return SaleResult.Success(when {
            old == null -> SaleVersion(stored, 1)
            old.sale == stored -> old
            else -> SaleVersion(stored, 8)
        })
    }

    fun stock(grams: Long, other: Long = 10000) {
        repo.stock.value = mapOf(first.id to grams.toBigInteger(), second.id to other.toBigInteger())
    }

    private val seasons = object : SeasonRepository {
        override fun observeSeasons() = list
        override fun observeSeasonById(id: UUID) = error("unexpected")
        override suspend fun complete(id: UUID) = error("unexpected")
        override suspend fun archive(id: UUID) = error("unexpected")
        override suspend fun create(id: UUID, name: String, startDate: LocalDate, endDate: LocalDate?,
            description: String?) = error("unexpected")
        override suspend fun update(id: UUID, name: String, startDate: LocalDate, endDate: LocalDate?,
            description: String?) = error("unexpected")
    }

    private val cycles = object : ProductionCycleRepository {
        override fun observeDetails(seasonId: UUID) = rows.map { list -> list.filter { it.cycle.seasonId == seasonId } }
        override fun observeProductionCycleById(id: UUID) = rows.map { list -> list.find { it.cycle.id == id }?.cycle }
        override fun observeDetailsById(id: UUID) = error("unexpected")
        override fun observeProductionCycles(seasonId: UUID) = error("unexpected")
        override suspend fun setHarvestCompletedOn(id: UUID, date: LocalDate?, confirmations: HarvestConfirmations) =
            error("unexpected")
        override suspend fun create(id: UUID, seasonId: UUID, cropId: UUID, varietyId: UUID?,
            areaSquareMeters: Long, confirmations: Set<SeasonConfirmation>) = error("unexpected")
        override suspend fun update(id: UUID, seasonId: UUID, cropId: UUID, varietyId: UUID?,
            areaSquareMeters: Long, confirmations: Set<SeasonConfirmation>) = error("unexpected")
    }

    @Before fun init() {
        Dispatchers.setMain(dispatcher)
        stock(40000)
    }

    @After fun close() {
        models.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
    }

    fun form(mode: SaleMode = SaleMode.CYCLE, handle: SavedStateHandle = SavedStateHandle(),
             owner: UUID = when (mode) {
                 SaleMode.EDIT -> sale.id
                 SaleMode.CYCLE -> first.id
                 SaleMode.SEASON -> a.id
             }, drain: Boolean = true) =
        SaleFormViewModel(repo, seasons, cycles, { clock }, handle).also {
            models += it
            it.start(mode, owner)
            if (drain) dispatcher.scheduler.runCurrent()
        }

    fun restore(handle: SavedStateHandle): SavedStateHandle {
        val bytes = ByteArrayOutputStream()
        ObjectOutputStream(bytes).use { it.writeObject(handle.keys().associateWith { key -> handle.get<Any?>(key) }) }
        @Suppress("UNCHECKED_CAST")
        return SavedStateHandle(ObjectInputStream(bytes.toByteArray().inputStream()).use {
            it.readObject() as Map<String, Any?>
        })
    }

    fun move(vm: SaleFormViewModel) {
        vm.season(vm.s, b.id)
        dispatcher.scheduler.runCurrent()
        vm.position(vm.s, SaleSource(second))
        dispatcher.scheduler.runCurrent()
    }
}
