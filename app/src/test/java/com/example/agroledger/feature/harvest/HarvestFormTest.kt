package com.example.agroledger.feature.harvest

import com.example.agroledger.feature.operation.OperationOutcome
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.time.*
import java.util.UUID
import java.util.UUID.randomUUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class HarvestFormTest {
    private val dispatcher = StandardTestDispatcher()
    private val models = mutableListOf<ViewModel>()
    private val clock = Clock.fixed(Instant.EPOCH, ZoneOffset.ofHours(-5))
    private val now = clock.instant()
    private val today = LocalDate.now(clock)
    private val a = Season(randomUUID(), "Весна", today, null, SeasonStatus.ACTIVE, null, now, now)
    private val b = a.copy(id = randomUUID(), name = "Лето")
    private val all = MutableStateFlow(listOf(a, b))
    private val first = ProductionCycle(randomUUID(), a.id, randomUUID(), null, 0, null, now, now)
    private val second = first.copy(id = randomUUID(), seasonId = b.id)
    private val rows = MutableStateFlow(listOf(first, second))
    private val item = Harvest(randomUUID(), first.id, 123, today, "А", now, now)
    private val row = HarvestDetails(item, first.cropId, "Лук", null, null, a.id, a.name, a.status)
    private val harvests = HarvestFake().apply {
        existing.value = row
        current.value = item
    }
    private val seasons = object : SeasonRepository {
        override fun observeSeasons() = all
        override fun observeSeasonById(id: UUID) = all.map { list -> list.find { it.id == id } }
        override suspend fun complete(id: UUID) = error("unexpected")
        override suspend fun archive(id: UUID) = error("unexpected")
        override suspend fun create(id: UUID, name: String, startDate: LocalDate, endDate: LocalDate?,
                                    description: String?) = error("unexpected")
        override suspend fun update(id: UUID, name: String, startDate: LocalDate, endDate: LocalDate?,
                                    description: String?) = error("unexpected")
    }
    private val cycles = object : ProductionCycleRepository {
        override suspend fun setHarvestCompletedOn(
            id: UUID, date: LocalDate?, confirmations: HarvestConfirmations,
        ) = error("unexpected")
        override fun observeProductionCycles(seasonId: UUID) = rows.map { list -> list.filter { it.seasonId == seasonId } }
        override fun observeProductionCycleById(id: UUID) = rows.map { list -> list.find { it.id == id } }
        override fun observeDetails(seasonId: UUID) = observeProductionCycles(seasonId).map { list ->
            list.map { ProductionCycleDetails(it, "Лук", null, "Сезон", a.status) }
        }
        override fun observeDetailsById(id: UUID) = error("unexpected")
        override suspend fun create(id: UUID, seasonId: UUID, cropId: UUID, varietyId: UUID?,
            areaSquareMeters: Long, confirmations: Set<SeasonConfirmation>) = error("unexpected")
        override suspend fun update(id: UUID, seasonId: UUID, cropId: UUID, varietyId: UUID?,
            areaSquareMeters: Long, confirmations: Set<SeasonConfirmation>) = error("unexpected")
    }

    @Before fun setup() = Dispatchers.setMain(dispatcher)

    @After fun cleanup() {
        models.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
    }

    private fun form(mode: HarvestMode = HarvestMode.CYCLE, owner: UUID = first.id,
                     handle: SavedStateHandle = SavedStateHandle(), repo: HarvestRepository = harvests) =
        HarvestFormViewModel(repo, seasons, cycles, { clock }, handle).also {
            models += it
            it.start(mode, owner)
            dispatcher.scheduler.runCurrent()
        }

    private fun restore(handle: SavedStateHandle): SavedStateHandle {
        val out = ByteArrayOutputStream()
        ObjectOutputStream(out).use { it.writeObject(handle.keys().associateWith { key -> handle.get<Any?>(key) }) }
        @Suppress("UNCHECKED_CAST")
        return SavedStateHandle(ObjectInputStream(out.toByteArray().inputStream()).use {
            it.readObject() as Map<String, Any?>
        })
    }

    @Test fun fixedCycleNeedsOnlyMassAndConvertsExactly() = runTest(dispatcher) {
        val vm = form()
        vm.cycle(second.id)
        assertEquals(first.id, vm.state.value.draft!!.target!!.cycle)
        assertEquals(today, vm.state.value.draft!!.date)
        assertEquals(MassUnit.KILOGRAM, vm.state.value.draft!!.unit)
        assertEquals("", vm.state.value.draft!!.mass)
        vm.save()
        assertEquals(MassError.EMPTY, vm.state.value.massError)
        vm.unit(MassUnit.TONNE)
        assertNull(vm.state.value.massError)
        vm.mass("0.0000001")
        vm.unit(MassUnit.KILOGRAM)
        assertEquals(MassError.PRECISION, vm.state.value.massError)
        assertEquals(MassUnit.TONNE, vm.state.value.draft!!.unit)
        vm.mass("0.001")
        assertNull(vm.state.value.massError)
        vm.unit(MassUnit.KILOGRAM)
        assertEquals("1", vm.state.value.draft!!.mass)
        vm.unit(MassUnit.TONNE)
        assertEquals("0,001", vm.state.value.draft!!.mass)
        assertTrue(vm.state.value.preview!!.failed)
        harvests.save = { input, _ ->
            assertEquals(HarvestInput(vm.state.value.draft!!.id, first.id, 1000, today, ""), input)
            HarvestResult.Success(item)
        }
        vm.save()
        runCurrent()
        assertTrue(vm.state.value.finished)
    }

    @Test fun invalidManualMassKeepsTextUnitAndSessionUntilCorrected() = runTest(dispatcher) {
        harvests.snapshot.value = CycleHarvestSnapshot(first.id, null, HarvestList(emptyList()))
        val writes = mutableListOf<Long>()
        harvests.save = { input, _ ->
            writes += input.weightGrams
            HarvestResult.Success(item)
        }
        val handle = SavedStateHandle()
        val vm = form(handle = handle)
        vm.mass("1,0")
        val restored = form(handle = restore(handle))
        restored.save()
        runCurrent()
        assertEquals(MassError.PRECISION, restored.state.value.massError)
        assertEquals("1,0", restored.state.value.draft!!.mass)
        assertNull(restored.state.value.previewGrams)
        assertTrue(writes.isEmpty())
        for (unit in listOf(MassUnit.KILOGRAM, MassUnit.TONNE)) {
            vm.mass("")
            vm.unit(unit)
            val other = MassUnit.entries.single { it != unit }
            val setter = vm.state.value.massSession
            val invalid = if (unit == MassUnit.KILOGRAM) listOf(
                "1,0" to MassError.PRECISION, "1,5" to MassError.PRECISION, "0,001" to MassError.PRECISION,
                "9223372036854776" to MassError.OVERFLOW,
            ) else listOf(
                "0,0010" to MassError.PRECISION, "0,0005" to MassError.PRECISION,
                "0.000001" to MassError.PRECISION, "9223372036854,776" to MassError.OVERFLOW,
            )
            for ((text, error) in invalid + listOf(
                "0" to MassError.ZERO, "-1" to MassError.NEGATIVE, "1," to MassError.FORMAT,
                " 1. " to MassError.FORMAT, " " to MassError.EMPTY,
            )) {
                vm.mass(setter, unit, text)
                val draft = vm.state.value.draft!!
                assertEquals(text, draft.mass)
                assertEquals(unit, draft.unit)
                assertNull(vm.state.value.massError)
                assertNull(vm.state.value.previewGrams)
                vm.unit(other)
                assertEquals(error, vm.state.value.massError)
                assertEquals(draft, vm.state.value.draft)
                assertSame(setter, vm.state.value.massSession)
                vm.save()
                runCurrent()
                assertEquals(error, vm.state.value.massError)
                assertEquals(draft, vm.state.value.draft)
                assertTrue(writes.isEmpty())
            }
        }
        vm.mass("0,001")
        assertNull(vm.state.value.massError)
        assertEquals(1000.toBigInteger(), vm.state.value.previewGrams)
        vm.save()
        runCurrent()
        assertEquals(listOf(1000L), writes)
    }

    @Test fun seasonChoiceRejectsOtherSeasonAndChangedCycleContext() = runTest(dispatcher) {
        val vm = form(HarvestMode.SEASON, a.id)
        vm.mass("2")
        vm.cycle(second.id)
        vm.save()
        assertEquals(R.string.choose_position, vm.state.value.error)
        vm.cycle(first.id)
        assertTrue(vm.state.value.ready)
        rows.value = listOf(first.copy(cropId = randomUUID()))
        vm.save()
        runCurrent()
        assertFalse(vm.state.value.ready)
        assertFalse(vm.state.value.finished)
        assertEquals("2", vm.state.value.draft!!.mass)
        rows.value = emptyList()
        runCurrent()
        assertFalse(vm.state.value.ready)
    }

    @Test fun stableIdAndSmallDraftSurviveButLargeTextStaysInMemoryAndOwnerIsChecked() {
        val handle = SavedStateHandle()
        val vm = form(handle = handle)
        vm.mass("1")
        vm.comment("x".repeat(32767))
        val draft = vm.state.value.draft!!
        assertEquals(draft, form(handle = restore(handle)).state.value.draft)
        vm.comment("x".repeat(32768))
        assertEquals(32768, vm.state.value.draft!!.comment.length)
        val large = form(handle = restore(handle)).state.value.draft!!
        assertEquals(draft.id, large.id)
        assertEquals("", large.comment)
        assertNotEquals(draft.id, form(owner = second.id, handle = restore(handle)).state.value.draft!!.id)
        assertNotEquals(draft.id, form(HarvestMode.SEASON, a.id, restore(handle)).state.value.draft!!.id)
    }

    @Test fun largeCycleDraftRestoresOriginalContextWithoutMassOrComment() {
        val cycle = first.copy(varietyId = randomUUID())
        rows.value = listOf(cycle)
        val handle = SavedStateHandle()
        val vm = form(handle = handle)
        vm.date(today.minusDays(3))
        vm.unit(MassUnit.TONNE)
        vm.mass("1,25")
        vm.comment("x".repeat(32768))

        val original = vm.state.value.draft!!
        assertTrue(original.large)
        assertEquals(HarvestTarget(cycle), original.target)
        val restored = form(handle = restore(handle)).state.value.draft!!
        assertEquals(original.copy(mass = "", comment = ""), restored)
        assertEquals("1,25", vm.state.value.draft!!.mass)
        assertEquals(32768, vm.state.value.draft!!.comment.length)
    }

    @Test fun largeCycleDraftBlocksCreateAfterSeasonOrCropChange() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val vm = form(handle = handle)
        vm.mass("1")
        vm.comment("x".repeat(32768))
        val original = vm.state.value.draft!!
        vm.viewModelScope.cancel()
        var creates = 0
        harvests.save = { _, _ ->
            creates++
            HarvestResult.Success(item)
        }

        for (changed in listOf(first.copy(seasonId = b.id), first.copy(cropId = randomUUID()))) {
            rows.value = listOf(changed)
            val restored = form(handle = restore(handle))
            restored.mass("2")
            restored.save()
            runCurrent()

            val state = restored.state.value
            assertEquals(original.copy(mass = "2", comment = ""), state.draft)
            assertFalse(state.context.data!!.valid(original))
            assertFalse(state.ready)
            assertFalse(state.finished)
            assertEquals(0, creates)
        }
    }

    @Test fun failureRetryAndInFlightLockThenCompletionMarkerPreventDuplicateCreate() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val vm = form(handle = handle)
        val gate = CompletableDeferred<Unit>()
        val inputs = mutableListOf<HarvestInput>()
        harvests.save = { input, _ ->
            inputs += input
            if (inputs.size == 1) throw IOException()
            gate.await()
            HarvestResult.Success(item)
        }
        vm.mass("2")
        vm.save()
        runCurrent()
        assertNotNull(vm.state.value.error)
        vm.save()
        runCurrent()
        vm.save()
        vm.mass("3")
        vm.leave()
        assertTrue(vm.state.value.writing)
        assertFalse(vm.state.value.finished)
        assertNull(vm.state.value.discard)
        assertEquals("2", vm.state.value.draft!!.mass)
        gate.complete(Unit)
        runCurrent()
        assertTrue(vm.state.value.finished)
        val restored = form(handle = restore(handle))
        assertTrue(restored.state.value.finished)
        assertNull(restored.state.value.draft)
        assertEquals(2, inputs.size)
        assertEquals(inputs.first(), inputs.last())
    }

    @Test fun renewedSeasonAndReopenRequireFreshCallbacksForSameInput() = runTest(dispatcher) {
        val vm = form()
        val one = SeasonConfirmation(a.id, SeasonStatus.COMPLETED)
        val two = one.copy(status = SeasonStatus.ARCHIVED)
        val calls = mutableListOf<HarvestInput>()
        harvests.save = { input, c ->
            calls += input
            val reopen = ReopenConfirmation(first.copy(harvestCompletedOn = today.minusDays(1)), input)
            when {
                c.season == null -> HarvestResult.SeasonRequired(one)
                c.season == one -> HarvestResult.SeasonRequired(two)
                c.reopen == null -> HarvestResult.ReopenRequired(reopen)
                else -> {
                    assertEquals(HarvestConfirmations(two, reopen), c)
                    HarvestResult.Success(item)
                }
            }
        }
        vm.mass("1")
        vm.save()
        runCurrent()
        val old = vm.state.value.pending!!
        vm.confirm(old)
        runCurrent()
        val next = vm.state.value.pending!!
        vm.confirm(old)
        vm.cancel(old)
        assertSame(next, vm.state.value.pending)
        vm.confirm(next)
        runCurrent()
        assertTrue(vm.state.value.pending!!.request is HarvestResult.ReopenRequired)
        vm.confirm(vm.state.value.pending!!)
        runCurrent()
        assertTrue(vm.state.value.finished)
        assertEquals(4, calls.size)
        assertEquals(1, calls.distinct().size)
    }

    @Test fun cancelEditAndProcessRestoreDropAcceptedPermissions() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val vm = form(handle = handle)
        val pair = SeasonConfirmation(a.id, SeasonStatus.ARCHIVED)
        val calls = mutableListOf<HarvestConfirmations>()
        harvests.save = { input, c ->
            calls += c
            if (c.season == null) HarvestResult.SeasonRequired(pair)
            else HarvestResult.ReopenRequired(ReopenConfirmation(first, input))
        }
        vm.mass("2")
        repeat(2) { index ->
            vm.save()
            runCurrent()
            assertEquals(HarvestConfirmations(), calls.last())
            vm.confirm(vm.state.value.pending!!)
            runCurrent()
            val old = vm.state.value.pending!!
            if (index == 0) vm.cancel(old) else vm.comment("new")
            vm.confirm(old)
            assertNull(vm.state.value.pending)
        }
        vm.save()
        runCurrent()
        assertEquals(HarvestConfirmations(), calls.last())
        vm.confirm(vm.state.value.pending!!)
        runCurrent()
        val restored = form(handle = restore(handle))
        assertNull(restored.state.value.pending)
        assertEquals(6, calls.size)
        restored.save()
        runCurrent()
        assertEquals(HarvestConfirmations(), calls.last())
    }

    @Test fun originalGramsSurviveUnitRoundTripRestoreAndMove() = runTest(dispatcher) {
        val target = first.copy(id = randomUUID(), cropId = randomUUID())
        rows.value += target
        val writes = mutableListOf<HarvestInput>()
        harvests.save = { input, _ ->
            writes += input
            HarvestResult.Success(item.copy(cycleId = input.cycleId, weightGrams = input.weightGrams))
        }
        for (grams in listOf(1L, 100500L, Long.MAX_VALUE)) {
            val original = item.copy(weightGrams = grams)
            val details = row.copy(harvest = original)
            harvests.current.value = original
            harvests.existing.value = details
            harvests.snapshot.value = CycleHarvestSnapshot(first.id, null, HarvestList(listOf(details)))
            val handle = SavedStateHandle()
            val vm = form(HarvestMode.EDIT, item.id, handle)
            val tonnes = MassUnit.TONNE.format(grams)
            assertEquals(tonnes, vm.state.value.draft!!.mass)
            assertEquals(grams.toBigInteger(), vm.state.value.previewGrams)
            vm.date(today.minusDays(1))
            vm.comment("Уточнение")
            vm.unit(MassUnit.KILOGRAM)
            val draft = vm.state.value.draft!!
            assertEquals(MassUnit.KILOGRAM.format(grams), draft.mass)
            assertEquals(MassUnit.KILOGRAM, draft.unit)
            vm.viewModelScope.cancel()

            val restored = form(HarvestMode.EDIT, item.id, restore(handle))
            assertEquals(draft, restored.state.value.draft)
            assertEquals(grams.toBigInteger(), restored.state.value.previewGrams)
            restored.unit(MassUnit.TONNE)
            assertEquals(tonnes, restored.state.value.draft!!.mass)
            restored.cycle(target.id)
            harvests.snapshot.value = CycleHarvestSnapshot(target.id, null, HarvestList(emptyList()))
            runCurrent()
            assertEquals(grams.toBigInteger(), restored.state.value.previewGrams)
            assertTrue(writes.isEmpty())
            restored.save()
            restored.save()
            runCurrent()
            val input = HarvestInput(item.id, target.id, grams, today.minusDays(1), "Уточнение")
            assertEquals(input, writes.single())
            assertEquals(OperationOutcome.Saved(a.id, input), restored.state.value.outcome)
            writes.clear()
            restored.viewModelScope.cancel()
        }
    }

    @Test fun restoredFractionNeedsExactOriginalTextAndMatchingId() = runTest(dispatcher) {
        val original = item.copy(weightGrams = 100500)
        val details = row.copy(harvest = original)
        harvests.current.value = original
        harvests.existing.value = details
        harvests.snapshot.value = CycleHarvestSnapshot(first.id, null, HarvestList(listOf(details)))
        val writes = mutableListOf<Long>()
        harvests.save = { input, _ ->
            writes += input.weightGrams
            HarvestResult.Success(original)
        }
        val handle = SavedStateHandle()
        val vm = form(HarvestMode.EDIT, item.id, handle)
        val initial = vm.state.value
        val wrongId = initial.copy(draft = initial.draft!!.copy(id = randomUUID()))
        assertEquals(MassInput.Invalid(MassError.PRECISION), wrongId.massInput)
        for (text in listOf("0,000001", "0.1005", "0,10050")) {
            vm.mass(text)
            vm.unit(MassUnit.KILOGRAM)
            assertEquals(MassUnit.TONNE, vm.state.value.draft!!.unit)
            assertEquals(MassError.PRECISION, vm.state.value.massError)
            assertNull(vm.state.value.previewGrams)
            vm.save()
            runCurrent()
            assertTrue(writes.isEmpty())
        }
        val restored = form(HarvestMode.EDIT, item.id, restore(handle))
        assertEquals("0,10050", restored.state.value.draft!!.mass)
        restored.save()
        runCurrent()
        assertEquals(MassError.PRECISION, restored.state.value.massError)
        restored.mass("0,1005")
        restored.unit(MassUnit.KILOGRAM)
        assertEquals("100,5", restored.state.value.draft!!.mass)
        restored.mass("100,50")
        restored.unit(MassUnit.TONNE)
        assertEquals(MassUnit.KILOGRAM, restored.state.value.draft!!.unit)
        assertNull(restored.state.value.previewGrams)
        assertTrue(writes.isEmpty())
        restored.mass("100,5")
        assertNull(restored.state.value.massError)
        assertEquals(100500.toBigInteger(), restored.state.value.previewGrams)
        restored.save()
        runCurrent()
        assertEquals(listOf(100500L), writes)
    }

    @Test fun invalidReplacementDoesNotBlockConfirmedDeletionOfStoredHarvest() = runTest(dispatcher) {
        val vm = form(HarvestMode.EDIT, item.id)
        vm.mass("0,0005")
        vm.save()
        assertEquals(MassError.PRECISION, vm.state.value.massError)
        val deletes = mutableListOf<UUID>()
        harvests.remove = { id, _ ->
            deletes += id
            HarvestResult.Success(Unit)
        }
        vm.requestDelete()
        val pending = vm.state.value.pending!!
        assertEquals(HarvestAction.Delete(row), pending.action)
        assertTrue(deletes.isEmpty())
        vm.confirm(pending)
        runCurrent()
        assertEquals(listOf(item.id), deletes)
        assertEquals(OperationOutcome.Deleted, vm.state.value.outcome)
    }

    @Test fun restoredEditDetectsCommentOnlyChangeIgnoresJoinAndRequiresExplicitReload() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val vm = form(HarvestMode.EDIT, item.id, handle)
        vm.comment("mine")
        harvests.existing.value = row.copy(cropName = "Новое имя", seasonStatus = SeasonStatus.ARCHIVED)
        runCurrent()
        assertFalse(vm.state.value.conflict)
        val changed = item.copy(comment = "other")
        harvests.existing.value = row.copy(harvest = changed)
        harvests.current.value = changed
        val restored = form(HarvestMode.EDIT, item.id, restore(handle))
        assertTrue(restored.state.value.conflict)
        assertEquals(MassInput.Invalid(MassError.PRECISION), restored.state.value.massInput)
        restored.unit(MassUnit.KILOGRAM)
        assertEquals(MassUnit.TONNE, restored.state.value.draft!!.unit)
        restored.save()
        assertFalse(restored.state.value.writing)
        restored.requestReload()
        val old = restored.state.value.reload!!
        restored.cancel(old)
        restored.requestReload()
        restored.confirmReload(old)
        assertEquals("mine", restored.state.value.draft!!.comment)
        restored.confirmReload(restored.state.value.reload!!)
        runCurrent()
        assertEquals("other", restored.state.value.draft!!.comment)
        assertFalse(restored.state.value.conflict)
        assertEquals(MassInput.Valid(item.weightGrams), restored.state.value.massInput)
    }

    @Test fun failedReloadAndOrdinaryRetryCannotSilentlyReplaceDraft() = runTest(dispatcher) {
        var fail = false
        val repo = object : HarvestRepository by harvests {
            override fun observeDetailsById(id: UUID): Flow<HarvestDetails?> =
                if (fail) flow { throw IOException() } else harvests.existing
        }
        val vm = form(HarvestMode.EDIT, item.id, repo = repo)
        vm.mass("3")
        harvests.existing.value = row.copy(harvest = item.copy(weightGrams = 42))
        runCurrent()
        vm.requestReload()
        fail = true
        vm.confirmReload(vm.state.value.reload!!)
        runCurrent()
        assertTrue(vm.state.value.context.failed)
        fail = false
        vm.retry()
        runCurrent()
        assertTrue(vm.state.value.conflict)
        assertEquals("3", vm.state.value.draft!!.mass)
    }

    @Test fun freshReadStopsStaleUpdateAndDeleteBeforeDelayedObserver() = runTest(dispatcher) {
        for (delete in listOf(false, true)) {
            val vm = form(HarvestMode.EDIT, item.id)
            vm.cycle(second.id)
            assertEquals(first.id, vm.state.value.draft!!.target!!.cycle)
            vm.mass("2")
            if (delete) vm.requestDelete()
            harvests.current.value = item.copy(comment = "other")
            if (delete) vm.confirm(vm.state.value.pending!!) else vm.save()
            runCurrent()
            assertTrue(vm.state.value.conflict)
            assertEquals("2", vm.state.value.draft!!.mass)
            assertNull(vm.state.value.pending)
        }
    }

    @Test fun removalConsentCannotAuthorizeMoveAndLateMoveNeverReopens() = runTest(dispatcher) {
        val target = first.copy(id = randomUUID(), cropId = randomUUID())
        rows.value += target
        val vm = form(HarvestMode.EDIT, item.id)
        val source = first.copy(harvestCompletedOn = today)
        val delete = ZeroHarvestConfirmation.RemoveLast(source, item, null)
        val move = delete.copy(moveTo = target.id)
        var deletes = 0
        harvests.remove = { id, c ->
            deletes++
            assertEquals(item.id, id)
            assertNull(c.zero)
            HarvestResult.ZeroHarvestRequired(delete)
        }
        vm.requestDelete()
        vm.confirm(vm.state.value.pending!!)
        runCurrent()
        val old = vm.state.value.pending!!
        vm.cycle(target.id)
        vm.confirm(old)
        assertEquals(1, deletes)
        harvests.save = { input, c ->
            assertEquals(target.id, input.cycleId)
            assertNull(c.reopen)
            when (c.zero) {
                null -> HarvestResult.ZeroHarvestRequired(move)
                move -> HarvestResult.Failure(HarvestFailure.AFTER_COMPLETION)
                else -> error("stale authorization")
            }
        }
        vm.save()
        runCurrent()
        vm.confirm(vm.state.value.pending!!)
        runCurrent()
        assertEquals(R.string.harvest_after, vm.state.value.error)
        assertFalse(vm.state.value.finished)
    }

    @Test fun cancellationReleasesLockAndRepositoryDateErrorIsFieldSpecific() = runTest(dispatcher) {
        val vm = form()
        vm.mass("0")
        vm.save()
        assertEquals(MassError.ZERO, vm.state.value.massError)
        vm.mass("1")
        harvests.save = { _, _ -> throw CancellationException() }
        vm.save()
        runCurrent()
        assertFalse(vm.state.value.writing)
        assertNull(vm.state.value.error)
        vm.date(today.plusDays(1))
        harvests.save = { _, _ -> HarvestResult.Invalid(HarvestFieldError.FUTURE_DATE) }
        vm.save()
        runCurrent()
        assertEquals(R.string.harvest_future, vm.state.value.dateError)
        assertNull(vm.state.value.massError)
        assertEquals("1", vm.state.value.draft!!.mass)
    }

    @Test fun snapshotSubtractsOnlyConfirmedEditAndNeverCarriesTotalsAcrossCycles() = runTest(dispatcher) {
        val target = first.copy(id = randomUUID(), cropId = randomUUID())
        rows.value += target
        val large = row.copy(harvest = item.copy(id = randomUUID(), weightGrams = Long.MAX_VALUE))
        val source = CycleHarvestSnapshot(first.id, null, HarvestList(listOf(row, large)))
        val other = large.copy(cropId = target.cropId, harvest = large.harvest.copy(cycleId = target.id))
        harvests.snapshot.value = source
        val vm = form(HarvestMode.EDIT, item.id)
        assertEquals(MassUnit.TONNE, vm.state.value.draft!!.unit)
        assertEquals("0,000123", vm.state.value.draft!!.mass)
        vm.mass("0,000001")
        assertNull(vm.state.value.previewGrams)
        vm.mass("0,001")
        val expected = Long.MAX_VALUE.toBigInteger() + 1000.toBigInteger()
        assertEquals(expected, vm.state.value.previewGrams)
        vm.cycle(target.id)
        vm.cycle(first.id)
        assertNull(vm.state.value.previewGrams)
        runCurrent()
        assertEquals(expected, vm.state.value.previewGrams)
        harvests.snapshot.value = source.copy(harvests = HarvestList(listOf(large)))
        runCurrent()
        assertNull(vm.state.value.previewGrams)
        harvests.snapshot.value = source.copy(harvests = HarvestList(listOf(row.copy(harvest = item.copy(comment = "x")))))
        runCurrent()
        assertNull(vm.state.value.previewGrams)
        vm.cycle(target.id)
        assertNull(vm.state.value.previewGrams)
        runCurrent()
        assertNull(vm.state.value.previewGrams)
        harvests.snapshot.value = CycleHarvestSnapshot(target.id, null, HarvestList(listOf(other)))
        runCurrent()
        assertEquals(expected, vm.state.value.previewGrams)
        harvests.existing.value = null
        runCurrent()
        assertNull(vm.state.value.previewGrams)
        assertFalse(vm.state.value.ready)
    }

    @Test fun independentPreviewFailureRetryAndHugeCreateKeepExactWriteAndOutcome() = runTest(dispatcher) {
        val extra = row.copy(harvest = item.copy(weightGrams = 1000))
        val maxKg = "9223372036854775"
        val grams = 9223372036854775000L
        var attempts = 0
        val repo = object : HarvestRepository by harvests {
            override fun observeCycleSnapshot(cycleId: UUID) = flow {
                assertEquals(first.id, cycleId)
                if (++attempts == 1) throw IOException()
                emit(CycleHarvestSnapshot(first.id, null, HarvestList(listOf(extra))))
            }
        }
        val handle = SavedStateHandle()
        val vm = form(handle = handle, repo = repo)
        val id = vm.state.value.draft!!.id
        vm.mass(maxKg)
        assertTrue(vm.state.value.ready)
        assertTrue(vm.state.value.preview!!.failed)
        assertNull(vm.state.value.previewGrams)
        vm.retryPreview()
        runCurrent()
        assertEquals(2, attempts)
        assertEquals(maxKg, vm.state.value.draft!!.mass)
        val expected = grams.toBigInteger() + 1000.toBigInteger()
        assertTrue(expected > Long.MAX_VALUE.toBigInteger())
        assertEquals(expected, vm.state.value.previewGrams)
        vm.mass("1,0001")
        assertNull(vm.state.value.previewGrams)
        vm.mass("0,001")
        assertNull(vm.state.value.previewGrams)
        vm.mass(maxKg)
        vm.unit(MassUnit.TONNE)
        assertEquals("9223372036854,775", vm.state.value.draft!!.mass)
        vm.unit(MassUnit.KILOGRAM)
        assertEquals(maxKg, vm.state.value.draft!!.mass)
        assertEquals(expected, vm.state.value.previewGrams)
        var writes = 0
        harvests.save = { input, _ ->
            writes++
            assertEquals(grams, input.weightGrams)
            assertEquals(id, input.id)
            HarvestResult.Success(item.copy(id = input.id, weightGrams = input.weightGrams))
        }
        vm.save()
        vm.save()
        runCurrent()
        val restored = form(handle = restore(handle))
        restored.save()
        runCurrent()
        assertEquals(1, writes)
        assertTrue(restored.state.value.finished)
        assertEquals(OperationOutcome.Saved(a.id, HarvestInput(id, first.id, grams, today)),
            restored.state.value.outcome)
        handle.remove<OperationOutcome>("HarvestOutcome")
        assertEquals(OperationOutcome.Exit, form(handle = restore(handle)).state.value.outcome)
    }

    @Test fun massSessionChangesOnSuccessfulSwitchAndReloadOnly() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val vm = form(HarvestMode.EDIT, item.id, handle)
        val setter = vm.state.value.massSession
        vm.mass(setter, MassUnit.TONNE, "2,")
        vm.unit(MassUnit.KILOGRAM)
        assertSame(setter, vm.state.value.massSession)
        vm.mass(setter, MassUnit.TONNE, "2,001")
        vm.unit(MassUnit.KILOGRAM)
        val restored = form(HarvestMode.EDIT, item.id, restore(handle))
        assertEquals(MassUnit.KILOGRAM, restored.state.value.draft!!.unit)
        assertEquals("2001", restored.state.value.draft!!.mass)
        vm.unit(MassUnit.TONNE)
        vm.mass(setter, MassUnit.TONNE, "99")
        assertEquals("2,001", vm.state.value.draft!!.mass)
        val before = vm.state.value.massSession
        harvests.existing.value = row.copy(harvest = item.copy(weightGrams = 1))
        runCurrent()
        vm.requestReload()
        vm.confirmReload(vm.state.value.reload!!)
        runCurrent()
        vm.mass(before, MassUnit.TONNE, "77")
        assertEquals("0,000001", vm.state.value.draft!!.mass)
        assertEquals(MassUnit.TONNE, vm.state.value.draft!!.unit)
    }
}
