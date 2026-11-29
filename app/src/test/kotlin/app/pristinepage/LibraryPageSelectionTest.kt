package app.pristinepage

import app.pristinepage.capture.PhotoImportKind
import app.pristinepage.capture.PhotoImportRequest
import app.pristinepage.data.library.LibraryActivation
import app.pristinepage.data.model.*
import app.pristinepage.data.repository.AlbumSearchQuery
import app.pristinepage.library.*
import java.time.ZoneOffset
import java.util.Locale
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

/** Real retained library reducer; only metadata IO is controlled. Selection is an opaque page identity validated against the open document, never an index, provider or bitmap. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LibraryPageSelectionTest {
    @Test fun aSavedAlbumAndPageOnlyReopenInTheActivationThatIssuedThem() = runTest {
        val f = Fixture()
        val older = f.activation.copy(number = 2)
        val obsolete = ImportLibrarySession(f, LibraryIdentity(selected = f.doc, selectedPage = f.second, selectedAt = older), this)
        advanceUntilIdle()
        assertNull(obsolete.state.value.selectedId)
        assertNull(obsolete.state.value.document)
        assertTrue(f.loaded.isEmpty())
        val exact = ImportLibrarySession(f, LibraryIdentity(selected = f.doc, selectedPage = f.second, selectedAt = f.activation), this)
        advanceUntilIdle()
        assertEquals(f.doc, exact.state.value.document?.document?.documentId)
        assertEquals(f.second, exact.state.value.selectedPage)
        assertEquals(f.activation, exact.identity().selectedAt)
        assertEquals(listOf(f.doc), f.loaded)
        assertEquals(listOf(f.doc to f.activation), f.scopedLoads)
    }

    @Test fun leavingHomeWhileStartupIsPendingCancelsAlbumRestoreButNotTheExactFilesRequest() = runTest {
        val f = Fixture()
        val startup = CompletableDeferred<Unit>()
        f.startupGate = startup
        val batch = ImportSessionId("00000000-0000-0000-0000-000000000008")
        val saved = LibraryIdentity(f.doc, batch, f.second, PhotoImportKind.FILES, f.activation, f.activation)
        val session = ImportLibrarySession(f, saved, this)
        runCurrent()
        assertNull(session.state.value.selectedId)
        val waiting = checkNotNull(session.state.value.request)
        session.accept(LibraryEvent.LeaveHomeSearch)
        startup.complete(Unit)
        advanceUntilIdle()
        assertNull(session.state.value.selectedId)
        assertTrue(f.loaded.isEmpty())
        assertSame(waiting, session.state.value.request)
        assertTrue(waiting.matches(PhotoImportRequest(batch.value, PhotoImportKind.FILES, f.activation)))
    }

    @Test fun exactRestorationFindsAPendingBatchOnlyForAbandonmentUnderTheIssuingActivation() = runTest {
        val f = Fixture()
        val batch = ImportSessionId("00000000-0000-0000-0000-000000000008")
        f.pendingBatch = batch
        val session = ImportLibrarySession(f, LibraryIdentity(f.doc, selectedAt = f.activation), this)
        advanceUntilIdle()
        assertEquals(listOf(f.doc to f.activation), f.scopedImportLookups)
        val request = checkNotNull(session.state.value.request)
        assertEquals(batch, request.session)
        assertEquals(f.activation, request.issuedAt)
        assertFalse(request.canDeliver)
    }

    @Test fun aRetainedRefreshUsesOnlyTheIssuingAlbumAndCannotReplaceLaterNavigation() = runTest {
        val f = Fixture()
        val session = ImportLibrarySession(f, LibraryIdentity(f.doc), this)
        advanceUntilIdle()
        f.revision = 2
        session.refreshIssuedAlbum(f.activation.copy(number = 2), f.doc) { error("A foreign activation reached the reader") }
        advanceUntilIdle()
        assertEquals(1L, session.state.value.document?.document?.documentRevision)
        session.refreshIssuedAlbum(f.activation, f.doc) { f.load(f.doc) }
        advanceUntilIdle()
        assertEquals(2L, session.state.value.document?.document?.documentRevision)
        lateinit var old: Continuation<DocumentOverview>
        session.refreshIssuedAlbum(f.activation, f.doc) { suspendCoroutine { old = it } }
        runCurrent()
        session.accept(LibraryEvent.Open(f.other))
        advanceUntilIdle()
        old.resume(f.load(f.doc))
        advanceUntilIdle()
        assertEquals(f.other, session.state.value.document?.document?.documentId)
    }

    @Test fun anOpenQueryShowsNewlyCommittedOcrWithoutReloadingAlbumMatches() = runTest {
        val f = Fixture()
        var albumReads = 0
        f.find = { _, _ -> albumReads++; f.page(f.other) }
        val hit = HomePageSearchHit(f.doc, f.second, "Synthetic selection", 2) { true }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()
        val observer = backgroundScope.launch { session.observePageSearch("receipt") }
        runCurrent()
        assertTrue(session.state.value.pageMatches.isEmpty())
        f.textMatches = { HomePageSearchPage(listOf(hit), null) }
        f.searchChanges.emit(Unit)
        runCurrent()
        assertEquals(listOf(hit), session.state.value.pageMatches)
        assertEquals(listOf(f.other), session.state.value.documents.map { it.documentId })
        assertEquals(1, albumReads)
        session.accept(LibraryEvent.OpenPageMatch(hit) { album, page ->
            assertEquals(f.doc to f.second, album to page)
        })
        advanceUntilIdle()
        assertEquals(f.second, session.identity().selectedPage)
        observer.cancel()
    }

    @Test fun aCommitBeforeObserverRegistrationIsPickedUpByItsInitialRead() = runTest {
        val f = Fixture().apply { initialSearchSignal = true }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()
        assertTrue(session.state.value.pageMatches.isEmpty())
        val hit = HomePageSearchHit(f.doc, f.first, "Synthetic selection", 1) { true }
        f.textMatches = { HomePageSearchPage(listOf(hit), null) }
        val observer = backgroundScope.launch { session.observePageSearch("receipt") }
        runCurrent()
        assertEquals(listOf(hit), session.state.value.pageMatches)
        observer.cancel()
    }

    @Test fun aSearchHitCannotNavigateThroughAnUnscopedAlbumReadAfterActivationRefusal() = runTest {
        val f = Fixture()
        var validated = false
        val hit = HomePageSearchHit(f.doc, f.second, "Synthetic selection", 2) {
            validated = true
            true
        }
        f.textMatches = { HomePageSearchPage(listOf(hit), null) }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()
        assertEquals(listOf(hit), session.state.value.pageMatches)

        f.refuseIssuedLoads = true
        var opened = false
        session.accept(LibraryEvent.OpenPageMatch(hit) { _, _ -> opened = true })
        advanceUntilIdle()

        assertEquals(listOf(f.doc to f.activation), f.scopedLoads)
        assertTrue("The ordinary catalog can still find these IDs, but is not this hit's library", f.loaded.isEmpty())
        assertFalse(validated)
        assertFalse(opened)
        assertNull(session.state.value.selectedId)
        assertTrue(session.state.value.pageSearchUnavailable)
    }

    @Test fun producerValidationCannotPublishAnAlbumAfterItsActivationIsRefused() = runTest {
        val f = Fixture()
        val reachedProducer = CompletableDeferred<Unit>()
        val continueProducer = CompletableDeferred<Unit>()
        val hit = HomePageSearchHit(f.doc, f.second, "Synthetic selection", 2) {
            reachedProducer.complete(Unit)
            continueProducer.await()
            true
        }
        f.textMatches = { HomePageSearchPage(listOf(hit), null) }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()
        var opened = false
        session.accept(LibraryEvent.OpenPageMatch(hit) { _, _ -> opened = true })
        runCurrent()
        assertTrue(reachedProducer.isCompleted)

        f.refuseIssuedLoads = true
        continueProducer.complete(Unit)
        advanceUntilIdle()
        assertFalse(opened)
        assertNull(session.state.value.document)
        assertNull(session.state.value.selectedId)
    }

    @Test fun paginationCannotInstallHitsFromAnotherActivationEvenWithOverlappingIds() = runTest {
        val f = Fixture()
        val original = HomePageSearchHit(f.doc, f.first, "Issuing album", 1, f.activation) { true }
        val foreign = HomePageSearchHit(f.doc, f.second, "Successor album", 2, f.activation.copy(number = 2)) { true }
        f.textMatches = { HomePageSearchPage(listOf(original)) { HomePageSearchPage(listOf(foreign), null) } }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()
        assertEquals(listOf(original), session.state.value.pageMatches)

        session.accept(LibraryEvent.More)
        advanceUntilIdle()
        assertEquals(listOf(original), session.state.value.pageMatches)
        assertTrue(session.state.value.pageSearchUnavailable)
    }

    @Test fun committedOcrRefreshPreservesTheLoadedPageWindowAndItsCursor() = runTest {
        val f = Fixture()
        var extra = false
        var noRead = false
        val first = HomePageSearchHit(f.doc, f.first, "Synthetic selection", 1) { true }
        val second = HomePageSearchHit(f.doc, f.second, "Synthetic selection", 2) { true }
        val appended = HomePageSearchHit(f.other, f.foreign, "Synthetic selection", 1) { true }
        f.textMatches = {
            check(!noRead)
            HomePageSearchPage(listOf(first)) { HomePageSearchPage(if (extra) listOf(second, appended) else listOf(second), null) }
        }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()
        session.accept(LibraryEvent.More)
        advanceUntilIdle()
        val observer = backgroundScope.launch { session.observePageSearch("receipt") }
        runCurrent()
        noRead = true
        f.searchChanges.emit(Unit)
        runCurrent()
        assertEquals(listOf(first, second), session.state.value.pageMatches)
        assertFalse(session.state.value.hasMore)
        noRead = false
        extra = true
        f.searchChanges.emit(Unit)
        runCurrent()
        assertEquals(listOf(first, second, appended), session.state.value.pageMatches)
        assertFalse(session.state.value.hasMore)
        observer.cancel()
    }

    @Test fun aRefreshThatRewrapsTheSameProducerDoesNotInterruptAnAdmittedTap() = runTest {
        val f = Fixture()
        val verification = CompletableDeferred<Boolean>()
        fun hit() = HomePageSearchHit(f.doc, f.second, "Synthetic selection", 2) { verification.await() }
        val original = hit()
        var newest = original
        f.textMatches = { HomePageSearchPage(listOf(newest), null) }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()
        val observer = backgroundScope.launch { session.observePageSearch("receipt") }
        runCurrent()
        val opened = mutableListOf<PageId>()
        session.accept(LibraryEvent.OpenPageMatch(original) { _, page -> opened += page })
        runCurrent()
        newest = hit()
        f.searchChanges.emit(Unit)
        runCurrent()
        assertSame(newest, session.state.value.pageMatches.single())
        verification.complete(true)
        advanceUntilIdle()
        assertEquals(listOf(f.second), opened)
        observer.cancel()
    }

    @Test fun homeKeepsSeparateOcrHitsAndOpensTheExactMatchingPageOnly() = runTest {
        val f = Fixture()
        var allowed = true
        val match = HomePageSearchHit(f.doc, f.second, "Synthetic selection", 2) { allowed }
        f.textMatches = { HomePageSearchPage(listOf(match), null) }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()
        assertEquals(listOf(f.other), session.state.value.documents.map { it.documentId })
        assertEquals(listOf(match), session.state.value.pageMatches)
        val opened = mutableListOf<Pair<DocumentId, PageId>>()
        allowed = false
        session.accept(LibraryEvent.OpenPageMatch(match) { album, page -> opened += album to page })
        advanceUntilIdle()
        assertTrue(opened.isEmpty())
        assertNull(session.identity().selected)
        allowed = true
        session.accept(LibraryEvent.OpenPageMatch(match) { album, page -> opened += album to page })
        advanceUntilIdle()
        assertEquals(listOf(f.doc to f.second), opened)
        assertEquals(f.second, session.identity().selectedPage)
    }

    @Test fun changingTheQueryFencesEvenAnUncooperativeOldPageClick() = runTest {
        val f = Fixture()
        lateinit var check: Continuation<Boolean>
        val match = HomePageSearchHit(f.doc, f.second, "Synthetic selection", 2) { suspendCoroutine { check = it } }
        f.textMatches = { if (it == "receipt") HomePageSearchPage(listOf(match), null) else HomePageSearchPage(emptyList(), null) }
        f.find = { _, _ -> f.page(f.other) }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()
        session.accept(LibraryEvent.OpenPageMatch(match) { _, _ -> throw AssertionError("Stale click opened a page") })
        runCurrent()
        session.accept(LibraryEvent.SetAlbumSearch("other", ZoneOffset.UTC))
        advanceUntilIdle()
        check.resume(true)
        advanceUntilIdle()
        assertNull(session.identity().selected)
        assertTrue(session.state.value.pageMatches.isEmpty())
    }

    @Test fun leavingHomeAndASecondTapFenceEarlierOpenRequests() = runTest {
        val f = Fixture()
        val firstCheck = CompletableDeferred<Boolean>()
        val first = HomePageSearchHit(f.doc, f.first, "Synthetic selection", 1) { firstCheck.await() }
        val second = HomePageSearchHit(f.doc, f.second, "Synthetic selection", 2) { false }
        f.textMatches = { HomePageSearchPage(listOf(first, second), null) }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()
        session.accept(LibraryEvent.OpenPageMatch(first) { _, _ -> throw AssertionError("Earlier tap was applied") })
        runCurrent()
        session.accept(LibraryEvent.OpenPageMatch(second) { _, _ -> throw AssertionError("Refused tap was applied") })
        runCurrent()
        firstCheck.complete(true)
        advanceUntilIdle()
        assertNull(session.identity().selected)

        val outsideHome = CompletableDeferred<Boolean>()
        val delayed = HomePageSearchHit(f.doc, f.first, "Synthetic selection", 1) { outsideHome.await() }
        f.textMatches = { HomePageSearchPage(listOf(delayed), null) }
        session.accept(LibraryEvent.Refresh)
        advanceUntilIdle()
        session.accept(LibraryEvent.OpenPageMatch(delayed) { _, _ -> throw AssertionError("Tap reopened an editor over Settings") })
        runCurrent()
        session.accept(LibraryEvent.LeaveHomeSearch)
        outsideHome.complete(true)
        advanceUntilIdle()
        assertNull(session.identity().selected)
    }

    @Test fun eitherFailedSearchStreamKeepsItsContinuationAndDoesNotBlockTheOther() = runTest {
        val f = Fixture()
        val cursor = AlbumPosition(f.doc, "Synthetic selection", 0, 0)
        val hit = HomePageSearchHit(f.doc, f.second, "Synthetic selection", 2) { true }
        var albumReads = 0
        var ocrReads = 0
        f.find = { _, after ->
            if (after == null) f.page(f.doc, cursor)
            else if (++albumReads == 1) error("Temporary album read failure")
            else f.page(f.other)
        }
        f.textMatches = { HomePageSearchPage(emptyList()) {
            if (++ocrReads == 1) error("Temporary OCR read failure")
            HomePageSearchPage(listOf(hit), null)
        } }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()
        session.accept(LibraryEvent.More)
        advanceUntilIdle()
        assertEquals(1, albumReads)
        assertEquals(1, ocrReads)
        assertTrue(session.state.value.hasMore)
        session.accept(LibraryEvent.More)
        advanceUntilIdle()
        assertEquals(listOf(f.doc, f.other), session.state.value.documents.map { it.documentId })
        assertEquals(listOf(hit), session.state.value.pageMatches)
        assertFalse(session.state.value.hasMore)
    }

    @Test fun homeSearchReplacesResultsAndClearRestoresTheLibrary() = runTest {
        val f = Fixture()
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        advanceUntilIdle()
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        assertTrue(session.state.value.documents.isEmpty())
        advanceUntilIdle()
        assertEquals(listOf(f.other), session.state.value.documents.map { it.documentId })
        session.accept(LibraryEvent.SetAlbumSearch("", ZoneOffset.UTC))
        advanceUntilIdle()
        assertEquals(listOf(f.doc, f.other), session.state.value.documents.map { it.documentId })
    }

    @Test fun searchQueryIsNotPrintedOrRestored() = runTest {
        val f = Fixture()
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()
        assertEquals("receipt", session.state.value.albumSearch)
        assertFalse(session.state.value.toString().contains("receipt"))
        val reopened = ImportLibrarySession(f, session.identity(), this)
        advanceUntilIdle()
        assertEquals("", reopened.state.value.albumSearch)
    }

    @Test fun changingSearchDropsTheCursorAndRejectsALateOldPage() = runTest {
        val f = Fixture()
        val cursor = AlbumPosition(f.doc, "Synthetic selection", 0, 0)
        lateinit var oldPage: Continuation<AlbumPage>
        f.find = { query, after ->
            when {
                query.text == "receipt" && after == null -> f.page(f.doc, cursor)
                query.text == "receipt" && after == cursor -> suspendCoroutine { oldPage = it }
                query.text == "invoice" && after == null -> f.page(f.other)
                else -> error("Unexpected search term or cursor")
            }
        }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()
        assertTrue(session.state.value.hasMore)
        session.accept(LibraryEvent.More)
        runCurrent()
        session.accept(LibraryEvent.SetAlbumSearch("invoice", ZoneOffset.UTC))
        advanceUntilIdle()
        oldPage.resume(f.page(f.doc, cursor))
        advanceUntilIdle()
        assertEquals(listOf(f.other), session.state.value.documents.map { it.documentId })
        assertFalse(session.state.value.hasMore)
    }

    @Test fun selectedFolderSearchDoesNotBorrowDefaultPageSearch() = runTest {
        val f = Fixture().apply { selectedFolder = true }
        var defaultQueries = 0
        f.textMatches = { defaultQueries++; HomePageSearchPage(emptyList(), null) }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        advanceUntilIdle()

        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()

        assertEquals(listOf(f.other), session.state.value.documents.map { it.documentId })
        assertEquals(0, defaultQueries)
    }

    @Test fun selectedFolderWithExplicitPageSearchCanOpenAnExactHit() = runTest {
        val f = Fixture().apply {
            selectedFolder = true
            supportsSelectedPageSearch = true
            initialSearchSignal = true
        }
        val hit = HomePageSearchHit(f.doc, f.second, "Synthetic selection", 2, f.activation) { true }
        var searches = 0
        f.textMatches = { query ->
            assertEquals("receipt", query)
            searches++
            HomePageSearchPage(listOf(hit), null)
        }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()

        assertEquals(listOf(f.other), session.state.value.documents.map { it.documentId })
        assertEquals(listOf(hit), session.state.value.pageMatches)
        backgroundScope.launch { session.observePageSearch("receipt", f.activation) }
        runCurrent()
        assertEquals(1, searches)
        var opened: Pair<DocumentId, PageId>? = null
        session.accept(LibraryEvent.OpenPageMatch(hit) { document, page -> opened = document to page })
        advanceUntilIdle()

        assertEquals(f.doc to f.second, opened)
        assertEquals(f.second, session.state.value.selectedPage)
    }

    @Test fun selectedFolderDoesNotPresentAnUnscopedPageHit() = runTest {
        val f = Fixture().apply {
            selectedFolder = true
            supportsSelectedPageSearch = true
            textMatches = { HomePageSearchPage(listOf(HomePageSearchHit(doc, second, "Default hit", 2) { true }), null) }
        }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()

        assertTrue(session.state.value.pageMatches.isEmpty())
        assertTrue(session.state.value.pageSearchUnavailable)
    }

    @Test fun selectedFolderLossOnPageHitTapClearsBothSearchStreams() = runTest {
        val f = Fixture().apply {
            selectedFolder = true
            supportsSelectedPageSearch = true
        }
        val hit = HomePageSearchHit(f.doc, f.second, "Synthetic selection", 2, f.activation) {
            throw RepositoryFailure(OperationError(OperationErrorCode.PERMISSION_LOST, true, "library_reconnect_required", null))
        }
        f.textMatches = { HomePageSearchPage(listOf(hit), null) }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()
        assertEquals(listOf(hit), session.state.value.pageMatches)

        session.accept(LibraryEvent.OpenPageMatch(hit) { _, _ -> fail("Lost storage opened a page") })
        advanceUntilIdle()

        val state = session.state.value
        assertTrue(state.reconnect)
        assertEquals(f.activation, state.activation)
        assertTrue(state.documents.isEmpty())
        assertTrue(state.pageMatches.isEmpty())
    }

    @Test fun aSelectedSearchRefusedAfterCutoverDropsBothWindowsBeforeOpeningTheSuccessor() = runTest {
        for (openHit in listOf(false, true)) {
            val fixture = Fixture().apply {
                selectedFolder = true
                supportsSelectedPageSearch = true
            }
            val first = fixture.activation
            val obsolete = RepositoryFailure(OperationError(OperationErrorCode.SOURCE_UNAVAILABLE, false,
                "library_activation_changed", null))
            val hit = HomePageSearchHit(fixture.doc, fixture.second, "Issuing album", 2, first) { throw obsolete }
            fixture.textMatches = { HomePageSearchPage(listOf(hit)) { throw obsolete } }
            val session = ImportLibrarySession(fixture, LibraryIdentity(), this)
            session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
            advanceUntilIdle()
            assertEquals(listOf(hit), session.state.value.pageMatches)
            assertTrue(session.state.value.hasMore)
            val successor = first.copy(number = first.number + 1)
            fixture.nextPresentation = successor
            if (openHit) session.accept(LibraryEvent.OpenPageMatch(hit) { _, _ -> fail("An obsolete hit opened") })
            else session.accept(LibraryEvent.More)
            advanceUntilIdle()

            assertEquals(successor, session.state.value.activation)
            assertTrue(session.state.value.pageMatches.isEmpty())
            assertFalse(session.state.value.hasMore)
            assertNull(session.state.value.selectedId)
            assertFalse(session.state.value.reconnect)
        }
    }

    @Test fun selectedFolderLossDuringSearchClearsResultsAndRequestsReconnect() = runTest {
        val f = Fixture().apply { selectedFolder = true }
        val session = ImportLibrarySession(f, LibraryIdentity(), this)
        advanceUntilIdle()
        session.accept(LibraryEvent.SetAlbumSearch("receipt", ZoneOffset.UTC))
        advanceUntilIdle()
        assertEquals(listOf(f.other), session.state.value.documents.map { it.documentId })

        f.find = { _, _ ->
            throw RepositoryFailure(OperationError(OperationErrorCode.PERMISSION_LOST, true, "library_reconnect_required", null))
        }
        session.accept(LibraryEvent.Refresh)
        advanceUntilIdle()

        assertTrue(session.state.value.reconnect)
        assertEquals(f.activation, session.state.value.activation)
        assertTrue(session.state.value.documents.isEmpty())
        assertFalse(session.state.value.albumSearchUnavailable)
    }

    @Test fun obsoleteResultCannotResurrectAClosedAlbum() = runTest {
        val f = Fixture()
        val session = ImportLibrarySession(f, LibraryIdentity(f.doc), this)
        advanceUntilIdle()
        f.gate = CompletableDeferred()
        session.accept(LibraryEvent.Refresh)
        runCurrent()
        session.accept(LibraryEvent.CloseAlbum)
        advanceUntilIdle()
        f.gate!!.complete(Unit)
        advanceUntilIdle()
        assertNull(session.state.value.selectedId)
        assertNull(session.state.value.document)
        assertNull(session.identity().selectedPage)
        assertEquals(listOf(f.doc, f.other), session.state.value.documents.map { it.documentId })
    }

    @Test fun unchangedTitleAndStaleLocalRevisionDoNotWrite() = runTest {
        val f = Fixture()
        val session = ImportLibrarySession(f, LibraryIdentity(f.doc), this)
        advanceUntilIdle()
        session.accept(LibraryEvent.RenameAlbum(f.doc, 1, " Synthetic selection ", f.activation))
        assertTrue(session.state.value.renameResult is DocumentMutationResult.Applied)
        session.accept(LibraryEvent.ClearRenameResult)
        session.accept(LibraryEvent.RenameAlbum(f.doc, 2, "Changed", f.activation))
        advanceUntilIdle()
        assertEquals(DocumentMutationResult.Conflict(1), session.state.value.renameResult)
        assertEquals(0, f.renameWrites)
    }

    @Test fun renameConflictRefreshesTheOpenAlbumEvenWhenHomeCannotLoad() = runTest {
        val f = Fixture()
        val session = ImportLibrarySession(f, LibraryIdentity(f.doc), this)
        advanceUntilIdle()
        f.catalogUnavailable = true
        f.afterRename = {
            f.revision = 2
            DocumentMutationResult.Conflict(2)
        }
        session.accept(LibraryEvent.RenameAlbum(f.doc, 1, "New title", f.activation))
        advanceUntilIdle()
        assertEquals(DocumentMutationResult.Conflict(2), session.state.value.renameResult)
        assertEquals(2L, session.state.value.document?.document?.documentRevision)
        assertEquals(1, f.renameWrites)
    }

    @Test fun selectedRenameReopensTheSameAlbumAndPageUnderItsVerifiedSuccessor() = runTest {
        val f = Fixture().apply {
            selectedFolder = true
            selectedWritable = true
        }
        val next = f.activation.copy(number = f.activation.number + 1)
        val session = ImportLibrarySession(f, LibraryIdentity(f.doc, selectedAt = f.activation), this)
        advanceUntilIdle()
        choose(session, f.second)
        f.selectedRename = { document, revision, title, issuedAt, progress ->
            assertEquals(f.doc, document)
            assertEquals(1L, revision)
            assertEquals("Renamed album", title)
            assertEquals(f.activation, issuedAt)
            progress.spent()
            f.nextPresentation = next
            f.revision = 2L
            f.title = title
            progress.verified(next)
            DocumentMutationResult.Applied(2L, emptyList(), null)
        }
        session.accept(LibraryEvent.RenameAlbum(f.doc, 1, "Renamed album", f.activation))
        advanceUntilIdle()
        assertEquals(next, session.state.value.activation)
        assertEquals(f.doc, session.state.value.selectedId)
        assertEquals(f.second, session.state.value.selectedPage)
        assertEquals(2L, session.state.value.document?.document?.documentRevision)
        assertEquals("Renamed album", session.state.value.document?.document?.title)
    }

    @Test fun selectedRenameWithAnUnconfirmedWriteDoesNotIssueAnotherWrite() = runTest {
        val f = Fixture().apply {
            selectedFolder = true
            selectedWritable = true
        }
        val session = ImportLibrarySession(f, LibraryIdentity(f.doc, selectedAt = f.activation), this)
        advanceUntilIdle()
        f.selectedRename = { _, _, _, _, progress ->
            progress.spent()
            throw java.io.IOException("Synthetic end before pointer verification")
        }
        session.accept(LibraryEvent.RenameAlbum(f.doc, 1, "Renamed album", f.activation))
        advanceUntilIdle()
        assertEquals(f.activation, session.state.value.settingsReconnectAt)
        assertEquals("album_rename_unconfirmed", (session.state.value.renameResult as DocumentMutationResult.Rejected).error.safeMessageKey)
        session.accept(LibraryEvent.RenameAlbum(f.doc, 1, "Renamed again", f.activation))
        advanceUntilIdle()
        assertEquals(1, f.renameWrites)
    }

    @Test fun selectedRenameFromAnOlderPresentationCannotWriteAnIdenticalSuccessorAlbum() = runTest {
        val f = Fixture().apply {
            selectedFolder = true
            selectedWritable = true
            selectedRename = { _, _, _, _, _ -> DocumentMutationResult.Applied(2L, emptyList(), null) }
        }
        val successor = f.activation.copy(number = f.activation.number + 1)
        val session = ImportLibrarySession(f, LibraryIdentity(f.doc, selectedAt = f.activation), this)
        advanceUntilIdle()
        val oldConfirmation = LibraryEvent.RenameAlbum(f.doc, 1, "Obsolete title", f.activation)
        f.nextPresentation = successor
        session.reloadAfterLibraryChange(f.activation, LibraryIdentity(f.doc, selectedAt = successor))
        advanceUntilIdle()
        assertEquals(successor, session.state.value.activation)
        assertEquals(f.doc, session.state.value.selectedId)
        session.accept(oldConfirmation)
        advanceUntilIdle()
        assertEquals(0, f.renameWrites)
        assertNull(session.state.value.renameResult)
    }

    @Test fun selectionSurvivesRefreshAndIdentityCaptureWithoutOpeningAnImport() = runTest {
        val f = Fixture(); val session = ImportLibrarySession(f,LibraryIdentity(f.doc),this); advanceUntilIdle()
        choose(session,f.second); session.accept(LibraryEvent.Refresh); advanceUntilIdle()
        assertEquals(f.second,selected(session.state.value)); assertEquals(f.second,selected(session.identity())); assertNull(session.identity().pending)
    }

    @Test fun foreignOrStalePageCannotReplaceTheCurrentValidSelection() = runTest {
        val f = Fixture(); val session = ImportLibrarySession(f,LibraryIdentity(f.doc),this); advanceUntilIdle()
        choose(session,f.second); choose(session,f.foreign)
        assertEquals(f.second,selected(session.state.value)); assertEquals(f.doc,session.state.value.selectedId)
    }

    @Test fun openingAnotherDocumentDropsOnlyTheOldPageContext() = runTest {
        val f = Fixture(); val session = ImportLibrarySession(f,LibraryIdentity(f.doc),this); advanceUntilIdle(); choose(session,f.second)
        session.accept(LibraryEvent.Open(f.other)); advanceUntilIdle(); choose(session,f.second)
        assertNull(selected(session.state.value)); assertNull(selected(session.identity())); assertEquals(f.other,session.state.value.document!!.document.documentId)
    }

    @Test fun restoredPageMustStillBelongToTheCurrentOverviewAfterRemoval() = runTest {
        val f = Fixture()
        val identity = LibraryIdentity(f.doc,null,f.second)
        val session = ImportLibrarySession(f,identity,this); advanceUntilIdle(); assertEquals(f.second,selected(session.state.value))
        f.pages = f.pages.take(1); session.accept(LibraryEvent.Refresh); advanceUntilIdle()
        assertNull(selected(session.state.value)); assertNull(selected(session.identity())); assertEquals(listOf(f.first),session.state.value.document!!.pages.map { it.pageId })
    }

    @Test fun completingAnOlderMetadataReadCannotRollBackAMoreRecentValidPageChoice() = runTest {
        val f = Fixture(); val session = ImportLibrarySession(f,LibraryIdentity(f.doc),this); advanceUntilIdle()
        f.gate = CompletableDeferred(); session.accept(LibraryEvent.Refresh); runCurrent(); choose(session,f.second)
        f.gate!!.complete(Unit); advanceUntilIdle(); assertEquals(f.second,selected(session.state.value))
    }

    private fun choose(session: LibrarySession, page: PageId) {
        session.accept(LibraryEvent.SelectPage(page))
    }
    private fun selected(value: LibraryState) = value.selectedPage
    private fun selected(value: LibraryIdentity) = value.selectedPage

    private class Fixture : LibraryActions, SearchableLibraryActions, SearchablePageActions, SelectedAlbumRenameActions {
        val activation = LibraryActivation("00000000-0000-0000-0000-000000000007", 1)
        val doc = DocumentId("00000000-0000-0000-0000-000000000001"); val other = DocumentId("00000000-0000-0000-0000-000000000002")
        val first = PageId("00000000-0000-0000-0000-000000000003"); val second = PageId("00000000-0000-0000-0000-000000000004"); val foreign = PageId("00000000-0000-0000-0000-000000000005")
        private val source = SourceId("00000000-0000-0000-0000-000000000006")
        var pages = listOf(DocumentPage(first,source,1,0),DocumentPage(second,source,1,1))
        var gate: CompletableDeferred<Unit>? = null
        var startupGate: CompletableDeferred<Unit>? = null
        val loaded = mutableListOf<DocumentId>()
        val scopedLoads = mutableListOf<Pair<DocumentId, LibraryActivation>>()
        val scopedImportLookups = mutableListOf<Pair<DocumentId, LibraryActivation>>()
        var pendingBatch: ImportSessionId? = null
        override suspend fun startup(): RecoveryReport {
            startupGate?.await()
            return RecoveryReport(0, 0, 0, 0, 0, emptyList())
        }
        var selectedFolder = false
        var selectedWritable = false
        override var supportsSelectedPageSearch = false
        var nextPresentation: LibraryActivation? = null
        override suspend fun openLibrary() = LibraryStartup(startup(), nextPresentation ?: activation,
            selectedFolder = selectedFolder, selectedRecipeWritable = selectedWritable)
        var catalogUnavailable = false
        var refuseIssuedLoads = false
        var revision = 1L
        var renameWrites = 0
        var afterRename: () -> DocumentMutationResult = { error("Unexpected rename write") }
        var selectedRename: suspend (DocumentId, Long, String, LibraryActivation, SelectedAlbumRenameProgress) -> DocumentMutationResult =
            { _, _, _, _, _ -> error("Unexpected Selected rename write") }
        override suspend fun renameSelected(document: DocumentId, revision: Long, title: String, issuedAt: LibraryActivation,
            progress: SelectedAlbumRenameProgress): DocumentMutationResult {
            renameWrites++
            return selectedRename(document, revision, title, issuedAt, progress)
        }
        var find: (suspend (AlbumSearchQuery, AlbumPosition?) -> AlbumPage)? = null
        var textMatches: (suspend (String) -> HomePageSearchPage) = { HomePageSearchPage(emptyList(), null) }
        val searchChanges = MutableSharedFlow<Unit>()
        var initialSearchSignal = false
        override suspend fun rename(document: DocumentId, revision: Long, title: String): DocumentMutationResult {
            renameWrites++
            return afterRename()
        }
        override suspend fun list(after: DocumentId?, limit: Int): List<DocumentSummary> {
            check(!catalogUnavailable)
            return listOf(summary(doc), summary(other))
        }
        override suspend fun searchAlbums(query: AlbumSearchQuery, order: AlbumOrder, locale: Locale, after: AlbumPosition?, limit: Int,
            issuedAt: LibraryActivation?): AlbumPage {
            assertEquals(activation, issuedAt)
            find?.let { return it(query, after) }
            assertEquals("receipt", query.text)
            assertEquals(null, after)
            return page(other)
        }
        fun page(id: DocumentId, next: AlbumPosition? = null) = AlbumPage(listOf(summary(id)), next)
        override suspend fun searchPages(query: String, issuedAt: LibraryActivation?): HomePageSearchPage {
            assertEquals(activation, issuedAt)
            return textMatches(query)
        }
        override fun pageSearchChanges(query: String, issuedAt: LibraryActivation?) = searchChanges.onStart {
            assertEquals(activation, issuedAt)
            if (initialSearchSignal) emit(Unit)
        }
        override suspend fun load(id: DocumentId): DocumentOverview {
            loaded += id
            val snapshot = DocumentOverview(summary(id), if (id == doc) pages.toList() else emptyList())
            gate?.await()
            return snapshot
        }
        override suspend fun loadIssued(id: DocumentId, issuedAt: LibraryActivation): DocumentOverview {
            assertEquals(if (selectedWritable) nextPresentation ?: activation else activation, issuedAt)
            scopedLoads += id to issuedAt
            if (refuseIssuedLoads) throw RepositoryFailure(
                OperationError(OperationErrorCode.SOURCE_UNAVAILABLE, false, "library_activation_changed", null),
            )
            return load(id)
        }
        override suspend fun activeIssuedImport(id: DocumentId, issuedAt: LibraryActivation): PhotoImportRequest? {
            assertEquals(activation, issuedAt)
            scopedImportLookups += id to issuedAt
            return pendingBatch?.let { PhotoImportRequest.abandonmentOnly(it, issuedAt) }
        }
        var title = "Synthetic selection"
        private fun summary(id: DocumentId) = DocumentSummary(id, title, revision,
            if (id == doc) pages.size else 0, id == doc && pendingBatch != null)
        override suspend fun activeImport(id: DocumentId): ImportSessionId? = null
        override suspend fun create(title: String): DocumentId = error("Selection does not create documents")
        override suspend fun begin(document: DocumentSummary): PhotoImportRequest = error("Selection does not reserve imports")
        override suspend fun deliver(request: PhotoImportRequest, selection: LibraryPhotoResult): List<IngestResult> = error("Selection does not read providers")
        override suspend fun cancel(request: PhotoImportRequest) = error("Selection does not abandon imports")
    }
}
