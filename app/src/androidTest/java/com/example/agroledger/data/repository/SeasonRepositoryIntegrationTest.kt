package com.example.agroledger.data.repository

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.agroledger.data.local.AgroLedgerDatabase
import com.example.agroledger.data.local.SeasonEntity
import com.example.agroledger.domain.model.Season
import com.example.agroledger.domain.model.SeasonStatus
import com.example.agroledger.domain.repository.SeasonMutationFailure
import com.example.agroledger.domain.repository.SeasonMutationResult
import com.example.agroledger.domain.repository.SeasonRepository
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SeasonRepositoryIntegrationTest {
    private lateinit var database: AgroLedgerDatabase
    private lateinit var repository: SeasonRepository
    private val id = UUID.fromString("12345678-9abc-4def-8123-456789abcdef")
    private val start = LocalDate.of(2028, 2, 29)

    @Before
    fun openDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, AgroLedgerDatabase::class.java).build()
        repository = SeasonRepositoryImpl(database)
    }

    @After
    fun closeDatabase() = database.close()

    private suspend fun create(name: String = "Весна", seasonId: UUID = id) =
        repository.create(seasonId, name, start, null, null)

    private suspend fun read() = repository.observeSeasonById(id).first()

    private fun SeasonMutationResult.success() = (this as SeasonMutationResult.Success).season

    @Test
    fun createPersistsActiveSeasonWithNullOptionalFields() = runBlocking {
        val created = create().success()
        assertEquals(id, created.id)
        assertEquals("Весна", created.name)
        assertEquals(start, created.startDate)
        assertEquals(SeasonStatus.ACTIVE, created.status)
        assertEquals(created.createdAt, created.updatedAt)
        assertNull(created.endDate)
        assertNull(created.description)
        assertEquals(created, read())
        assertEquals(listOf(created), repository.observeSeasons().first())
    }

    @Test
    fun editRoundTripsHistoricalDatesAndNanosecondsAndPreservesCreationAndStatus() = runBlocking {
        val created = Instant.parse("2001-02-03T04:05:06.123456789Z")
        val past = LocalDate.of(1968, 2, 29)
        val old = SeasonEntity(id, "Архив", past, past.plusDays(1), SeasonStatus.ARCHIVED, "Поле", created, created)
        database.seasonDao().insert(old)
        assertEquals(
            Season(id, old.name, past, old.endDate, old.status, old.description, created, created),
            read(),
        )
        val before = Instant.now()
        val updated = repository.update(id, "Исправлено", start, start.plusMonths(2), "Участок").success()
        assertTrue(updated.updatedAt in before..Instant.now())
        assertTrue(updated.updatedAt > created)
        assertEquals(
            Season(id, "Исправлено", start, start.plusMonths(2), old.status, "Участок", created, updated.updatedAt),
            read(),
        )
        val cleared = repository.update(id, updated.name, start, null, null).success()
        assertNull(cleared.endDate)
        assertNull(cleared.description)
        assertEquals(cleared, read())
    }

    @Test
    fun permitsOnlyActiveToCompletedAndCompletedToArchived() = runBlocking {
        val active = create().success()
        val cannotArchive = SeasonMutationResult.Failure(SeasonMutationFailure.ONLY_COMPLETED_SEASON_CAN_BE_ARCHIVED)
        val cannotComplete = SeasonMutationResult.Failure(SeasonMutationFailure.ONLY_ACTIVE_SEASON_CAN_BE_COMPLETED)
        assertEquals(cannotArchive, repository.archive(id))
        assertEquals(active, read())

        val completed = repository.complete(id).success()
        assertEquals(active.copy(status = SeasonStatus.COMPLETED, updatedAt = completed.updatedAt), completed)
        assertEquals(cannotComplete, repository.complete(id))
        assertEquals(completed, read())

        val archived = repository.archive(id).success()
        assertEquals(active.copy(status = SeasonStatus.ARCHIVED, updatedAt = archived.updatedAt), archived)
        assertEquals(cannotComplete, repository.complete(id))
        assertEquals(cannotArchive, repository.archive(id))
        assertEquals(archived, read())
    }

    @Test
    fun missingIdReturnsNotFoundWithoutInserting() = runBlocking {
        val missing = SeasonMutationResult.Failure(SeasonMutationFailure.NOT_FOUND)
        assertNull(read())
        assertEquals(missing, repository.update(id, "Весна", start, null, null))
        assertEquals(missing, repository.complete(id))
        assertEquals(missing, repository.archive(id))
        assertTrue(repository.observeSeasons().first().isEmpty())
    }

    @Test
    fun retriesReturnExistingRowAndConflictsPreserveIt() = runBlocking {
        val original = create()
        assertEquals(original, create())
        val completed = repository.complete(id)
        assertEquals(completed, create())
        val conflict = SeasonMutationResult.Failure(SeasonMutationFailure.UUID_CONFLICT)
        assertEquals(conflict, create("Другой"))
        assertEquals(conflict, repository.create(id, "Весна", start.plusDays(1), null, null))
        assertEquals(conflict, repository.create(id, "Весна", start, start, null))
        assertEquals(conflict, repository.create(id, "Весна", start, null, "Поле"))
        assertEquals(listOf(completed.success()), repository.observeSeasons().first())
    }

    private suspend fun concurrentCreates(names: List<String>) = coroutineScope {
        val gate = CompletableDeferred<Unit>()
        val jobs = names.map { name ->
            async(Dispatchers.IO) {
                gate.await()
                create(name)
            }
        }
        gate.complete(Unit)
        jobs.awaitAll()
    }

    @Test
    fun concurrentIdenticalRequestsReturnOnePersistedSeason() = runBlocking {
        val results = concurrentCreates(List(6) { "Весна" })
        val stored = repository.observeSeasons().first().single()
        assertEquals(List(6) { SeasonMutationResult.Success(stored) }, results)
    }

    @Test
    fun concurrentDifferentRequestsHaveOneWinnerAndOneConflict() = runBlocking {
        val results = concurrentCreates(listOf("Весна", "Осень"))
        val winner = results.filterIsInstance<SeasonMutationResult.Success>().single().season
        assertTrue(results.contains(SeasonMutationResult.Failure(SeasonMutationFailure.UUID_CONFLICT)))
        assertEquals(listOf(winner), repository.observeSeasons().first())
    }

    @Test
    fun liveSubscriptionSeesBothActiveSeasonsAndStatusChange() = runBlocking {
        withTimeout(15_000) {
            val lists = repository.observeSeasons().produceIn(this)
            try {
                assertTrue(lists.receive().isEmpty())
                val first = create().success()
                assertEquals(listOf(first), lists.receive())
                val second = create("Осень", UUID.randomUUID()).success()
                assertEquals(SeasonStatus.ACTIVE, second.status)
                assertEquals(setOf(first, second), lists.receive().toSet())
                val completed = repository.complete(id).success()
                assertEquals(setOf(completed, second), lists.receive().toSet())
            } finally {
                lists.cancel()
            }
        }
    }

    @Test
    fun rejectedInputDoesNotChangeRows() = runBlocking {
        assertTrue(create("  ") is SeasonMutationResult.Invalid)
        assertNull(read())
        val original = create().success()
        val invalid = repository.update(id, "Весна", start, start.minusDays(1), null)
        assertTrue(invalid is SeasonMutationResult.Invalid)
        assertEquals(original, read())
    }
}
