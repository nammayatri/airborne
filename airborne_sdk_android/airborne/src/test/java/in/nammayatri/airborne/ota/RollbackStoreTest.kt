// Copyright 2025 Juspay Technologies
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//    http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

package `in`.nammayatri.airborne.ota

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import `in`.nammayatri.airborne.TrackerCallback
import `in`.nammayatri.airborne.services.Workspace
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RollbackStoreTest {
    private val events = mutableListOf<String>()
    private lateinit var store: RollbackStore

    private val tracker = object : TrackerCallback() {
        override fun track(
            category: String,
            subCategory: String,
            level: String,
            label: String,
            key: String,
            value: JSONObject
        ) {
            events.add(key)
        }

        override fun trackException(
            category: String,
            subCategory: String,
            label: String,
            description: String,
            e: Throwable
        ) {
        }
    }

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val workspace = Workspace(ctx, "rollback-test", true)
        RollbackStore.clearPersistedState(workspace)
        store = RollbackStore(workspace, tracker)
    }

    // A push or background job starts the process without running the bundle.
    private fun backgroundProcessStart(version: String) = store.evaluateBoot(version, countAttempt = false)

    private fun foregroundLaunch(version: String): BootDecision {
        val decision = store.evaluateBoot(version, countAttempt = false)
        if (decision != BootDecision.ROLLED_BACK) store.recordTrialLaunch(version)
        return decision
    }

    @Test
    fun backgroundProcessStartsDoNotUseUpTheTrial() {
        store.beginTrial("96")

        repeat(10) { assertEquals(BootDecision.TRIAL, backgroundProcessStart("96")) }

        assertEquals(BootDecision.TRIAL, foregroundLaunch("96"))
        store.markSafe("96")
        assertFalse(store.isFailed("96"))
        assertEquals("96", store.safeVersion())
        assertEquals("", store.trialVersion())
    }

    @Test
    fun bundleThatNeverConfirmsIsRolledBackAfterTheLaunchBudget() {
        store.beginTrial("96")

        repeat(RollbackStore.MAX_TRIAL_BOOT_ATTEMPTS) {
            assertEquals(BootDecision.TRIAL, foregroundLaunch("96"))
        }

        assertEquals(BootDecision.ROLLED_BACK, foregroundLaunch("96"))
        assertTrue(store.isFailed("96"))
        assertTrue(events.contains("ota_bundle_rolled_back"))
    }

    @Test
    fun spentBudgetRollsBackEvenOnABackgroundStart() {
        store.beginTrial("96")
        repeat(RollbackStore.MAX_TRIAL_BOOT_ATTEMPTS) { foregroundLaunch("96") }

        assertEquals(BootDecision.ROLLED_BACK, backgroundProcessStart("96"))
        assertTrue(store.isFailed("96"))
    }

    @Test
    fun launchOfAConfirmedBundleIsNotCounted() {
        store.beginTrial("96")
        foregroundLaunch("96")
        store.markSafe("96")

        assertEquals(0, store.recordTrialLaunch("96"))
        repeat(5) { assertEquals(BootDecision.NORMAL, foregroundLaunch("96")) }
        assertFalse(store.isFailed("96"))
    }

    @Test
    fun launchOfADifferentVersionIsNotCounted() {
        store.beginTrial("96")

        assertEquals(0, store.recordTrialLaunch("94"))
        assertEquals(0, store.recordTrialLaunch(null))
        assertEquals(1, store.recordTrialLaunch("96"))
    }

    @Test
    fun legacyModeStillCountsEveryInit() {
        store.beginTrial("96")

        repeat(RollbackStore.MAX_TRIAL_BOOT_ATTEMPTS) {
            assertEquals(BootDecision.TRIAL, store.evaluateBoot("96"))
        }

        assertEquals(BootDecision.ROLLED_BACK, store.evaluateBoot("96"))
        assertTrue(store.isFailed("96"))
    }
}
