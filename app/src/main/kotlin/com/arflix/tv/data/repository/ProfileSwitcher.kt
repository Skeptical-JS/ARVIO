package com.arflix.tv.data.repository

import com.arflix.tv.data.model.Profile
import dagger.Lazy
import javax.inject.Inject
import javax.inject.Singleton

/** Opens a profile without the profile picker; the same steps as ProfileViewModel.selectProfile. */
@Singleton
class ProfileSwitcher @Inject constructor(
    private val profileRepository: ProfileRepository,
    private val profileManager: ProfileManager,
    private val traktRepository: Lazy<TraktRepository>,
    private val watchHistoryRepository: Lazy<WatchHistoryRepository>,
    private val watchlistRepository: Lazy<WatchlistRepository>,
    private val iptvRepository: Lazy<IptvRepository>,
) {
    /** Call off the main thread. */
    suspend fun switchTo(profile: Profile) {
        val changes = profileRepository.getActiveProfileId() != profile.id
        if (changes) {
            traktRepository.get().clearAllProfileCaches()
            watchHistoryRepository.get().clearProfileCaches()
            watchlistRepository.get().clearWatchlistCache()
            iptvRepository.get().invalidateCache()
        }
        profileManager.setCurrentProfileId(profile.id)
        profileManager.setCurrentProfileName(profile.name)
        traktRepository.get().activatePreloadedCache(profile.id)
        if (changes) profileRepository.setActiveProfile(profile.id)
    }
}
