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
import `in`.nammayatri.airborne.HyperOTAServices
import `in`.nammayatri.airborne.TrackerCallback
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections

/**
 * Drives the real boot path: an OTA bundle on disk, [ApplicationManager.loadApplication]
 * once per simulated process start, and [ApplicationManager.recordBundleLaunch]
 * where a host hands the bundle to the runtime.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ApplicationManagerTrialLaunchTest {
    private val trialAttempts: MutableList<Int> = Collections.synchronizedList(mutableListOf())
    private val rolledBack: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private lateinit var services: HyperOTAServices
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
            when (key) {
                "ota_bundle_trial_boot" -> trialAttempts.add(value.getInt("attempt"))
                "ota_bundle_rolled_back" -> rolledBack.add(value.getString("failed_version"))
            }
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
        // The constructor wipes the workspace on a new build id, so the bundle is written after it.
        services = HyperOTAServices(ctx, "trial-launch-test", "build-1", "https://example.invalid/rc", tracker)
        RollbackStore.clearPersistedState(services.workspace)
        store = RollbackStore(services.workspace, tracker)
        installBundle(VERSION)
        store.beginTrial(VERSION)
    }

    private fun installBundle(version: String) {
        val ws = services.workspace
        val index = "index.android.bundle"
        val pkg = JSONObject()
            .put("name", "test")
            .put("version", version)
            .put("properties", JSONObject())
            .put("index", JSONObject().put("url", "https://example.invalid/$index").put("file_path", index))
            .put("important", JSONArray())
            .put("lazy", JSONArray())
        val config = JSONObject()
            .put("version", "1")
            .put("release_config_timeout", 1000L)
            .put("boot_timeout", 1000L)
            .put("properties", JSONObject())
        write("app/pkg.json", pkg.toString())
        write("app/config.json", config.toString())
        write("app/resources.json", "[]")
        write("app/rc_version.txt", "1")
        write("app/install_marker.txt", version)
        write("app/package/$index", "// bundle")
        assertTrue(ws.open("app/package/$index").exists())
    }

    private fun write(path: String, content: String) {
        val file = services.workspace.open(path)
        file.parentFile?.mkdirs()
        file.writeText(content)
    }

    // One process start: a fresh manager over the same on-disk workspace.
    private fun startProcess(countOnLoad: Boolean): ApplicationManager {
        val manager = services.createApplicationManager()
        manager.shouldUpdate = false
        manager.countTrialBootOnLoad = countOnLoad
        manager.loadApplication("test")
        manager.getIndexBundlePath()
        return manager
    }

    @Test
    fun processStartsWithoutALaunchDoNotCount() {
        repeat(5) { startProcess(countOnLoad = false) }

        assertTrue(trialAttempts.isEmpty())
        assertFalse(store.isFailed(VERSION))
        assertTrue(startProcess(countOnLoad = false).getIndexBundlePath().isNotEmpty())
    }

    @Test
    fun aLaunchCountsOncePerProcess() {
        val process = startProcess(countOnLoad = false)

        repeat(3) { process.recordBundleLaunch() }

        assertEquals(listOf(1), trialAttempts.toList())
    }

    @Test
    fun unconfirmedLaunchesRollTheBundleBack() {
        repeat(RollbackStore.MAX_TRIAL_BOOT_ATTEMPTS) { startProcess(countOnLoad = false).recordBundleLaunch() }
        assertFalse(store.isFailed(VERSION))

        val next = startProcess(countOnLoad = false)

        assertEquals(listOf(VERSION), rolledBack.toList())
        assertTrue(store.isFailed(VERSION))
        assertEquals("", next.getIndexBundlePath())
    }

    @Test
    fun confirmedBundleSurvivesLaterLaunches() {
        val first = startProcess(countOnLoad = false)
        first.recordBundleLaunch()
        first.markBundleSafe()

        repeat(5) { startProcess(countOnLoad = false).recordBundleLaunch() }

        assertEquals(listOf(1), trialAttempts.toList())
        assertFalse(store.isFailed(VERSION))
    }

    @Test
    fun legacyModeCountsOnLoadAndIgnoresRecordBundleLaunch() {
        val process = startProcess(countOnLoad = true)

        process.recordBundleLaunch()

        assertEquals(listOf(1), trialAttempts.toList())
    }

    private companion object {
        const val VERSION = "96"
    }
}
