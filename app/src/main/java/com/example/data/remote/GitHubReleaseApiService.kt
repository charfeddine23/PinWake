package com.example.data.remote

import com.example.data.remote.dto.GitHubReleaseDto
import retrofit2.http.GET
import retrofit2.http.Path

interface GitHubReleaseApiService {

    @GET("repos/{owner}/{repo}/releases/latest")
    suspend fun getLatestRelease(
        @Path("owner") owner: String = REPO_OWNER,
        @Path("repo") repo: String = REPO_NAME
    ): GitHubReleaseDto

    companion object {
        private const val BASE_URL = "https://api.github.com/"
        const val REPO_OWNER = "charfeddine23"
        const val REPO_NAME = "PinWake"
        const val REPO_RELEASES_URL = "https://github.com/$REPO_OWNER/$REPO_NAME/releases"

        fun create(): GitHubReleaseApiService = ApiClientFactory.createService(
            serviceClass = GitHubReleaseApiService::class.java,
            baseUrl = BASE_URL,
            connectTimeoutSec = 10L,
            readTimeoutSec = 20L,
            acceptHeader = "application/vnd.github+json"
        )
    }
}
