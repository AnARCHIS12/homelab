package com.homelab.app.ui.adguard

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import com.homelab.app.MainDispatcherRule
import com.homelab.app.data.repository.AdGuardHomeRepository
import com.homelab.app.data.repository.ServicesRepository
import com.homelab.app.util.UiState
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AdGuardHomeViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = mockk<AdGuardHomeRepository>()

    private fun newViewModel(): AdGuardHomeViewModel {
        val servicesRepository = mockk<ServicesRepository>(relaxed = true)
        coEvery { servicesRepository.instancesByType } returns MutableStateFlow(emptyMap())
        return AdGuardHomeViewModel(
            repository = repository,
            servicesRepository = servicesRepository,
            savedStateHandle = SavedStateHandle(mapOf("instanceId" to "instance-1")),
            context = mockk<Context>(relaxed = true)
        )
    }

    @Test
    fun `dashboard shows an error instead of crashing when one parallel request fails`() = runTest {
        coEvery { repository.getStatus("instance-1") } throws IOException("unreachable")
        coEvery { repository.getStats("instance-1") } coAnswers { delay(1_000); error("never used") }

        val viewModel = newViewModel()
        viewModel.fetchDashboard(force = true)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value is UiState.Error)
    }

    @Test
    fun `rewrites show an error instead of crashing when one parallel request fails`() = runTest {
        coEvery { repository.getRewriteSettings("instance-1") } throws IOException("unreachable")
        coEvery { repository.getRewrites("instance-1") } coAnswers { delay(1_000); emptyList() }

        val viewModel = newViewModel()
        viewModel.fetchRewrites()
        advanceUntilIdle()

        assertTrue(viewModel.rewritesState.value is UiState.Error)
    }
}
